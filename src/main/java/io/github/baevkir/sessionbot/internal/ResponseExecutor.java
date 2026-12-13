package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.MessageRef;
import io.github.baevkir.sessionbot.MessageSender;
import io.github.baevkir.sessionbot.MessageUnavailableException;
import io.github.baevkir.sessionbot.TelegramCallException;
import io.github.baevkir.sessionbot.i18n.BotLabels;
import io.github.baevkir.sessionbot.screen.Response;
import lombok.extern.slf4j.Slf4j;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.reactivestreams.Publisher;
import org.telegram.telegrambots.meta.api.objects.User;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * Carries out a command's {@link Response}. Its screens are rendered before the first call, so a bad one sends
 * nothing. The answer to the tap is emitted first, among the command's results, so the tap's claim applies to it;
 * the steps then run in order and emit nothing. A step that fails is logged and the next one runs.
 */
@Slf4j
public class ResponseExecutor {

    private final ScreenRenderer renderer;
    private final MessageScreenSender screens;
    private final MessageSender messageSender;
    private final BotLabels labels;

    public ResponseExecutor(ScreenRenderer renderer, MessageScreenSender screens, MessageSender messageSender,
                            BotLabels labels) {
        this.renderer = renderer;
        this.screens = screens;
        this.messageSender = messageSender;
        this.labels = labels;
    }

    public Flux<PartialBotApiMethod<?>> execute(Response response, CommandContext context) {
        return carryOut(response, context, screens, (step, shown) -> {
        });
    }

    /**
     * Carries out a response as a prompt of {@code conversation}: its text sends are shaped as the conversation's
     * prompts, and each message a step shows is recorded as a prompt before the next step runs. A message it sends is
     * deleted at the end, but the one that becomes the conversation's card; a message it edits is kept, unless the
     * conversation sent it.
     */
    public Flux<PartialBotApiMethod<?>> prompt(Response response, ConversationState conversation) {
        return carryOut(response, conversation, screens.forPrompt(conversation),
            (step, shown) -> record(step, shown, conversation));
    }

    private Flux<PartialBotApiMethod<?>> carryOut(Response response, CommandContext context,
                                                  MessageScreenSender sender,
                                                  BiConsumer<Response.Step, MessageScreenSender.Shown> outcome) {
        return Flux.defer(() -> {
            var viewer = context.getUser();
            var calls = response.steps().stream()
                .<Supplier<Flux<MessageScreenSender.Shown>>>map(step -> {
                    var call = call(step, context, viewer, sender);
                    return () -> Flux.from(call.get()).doOnNext(shown -> outcome.accept(step, shown));
                })
                .toList();
            var answer = response.answer().flatMap(given -> answer(given, context, viewer));
            return Flux.concat(
                Mono.justOrEmpty(answer),
                Flux.fromIterable(calls).concatMap(call -> run(call, context.getChatId())).thenMany(Flux.empty()));
        });
    }

    /** The answer to the update that completed the handler, when it is a tap. */
    private Optional<PartialBotApiMethod<?>> answer(Response.Answer answer, CommandContext context, User viewer) {
        var update = context.getCurrentUpdate().orElse(context.getCommandUpdate());
        var query = update == null ? null : update.getUpdate().getCallbackQuery();
        if (query == null) {
            log.debug("No tap to answer with '{}' in chat {}", answer.text(), context.getChatId());
            return Optional.empty();
        }
        return Optional.of(AnswerCallbackQuery.builder()
            .callbackQueryId(query.getId())
            .text(labels.resolve(answer.text(), viewer))
            .showAlert(answer.alert())
            .build());
    }

    /** The step's call, its screen rendered now; it emits where each screen it shows ended up. */
    private Supplier<Publisher<MessageScreenSender.Shown>> call(Response.Step step, CommandContext context, User viewer,
                                                                MessageScreenSender sender) {
        var chatId = context.getChatId();
        return switch (step) {
            case Response.OnCard onCard -> {
                var rendered = renderer.render(onCard.screen(), viewer).requireSingle();
                yield () -> sender.shownOnCard(context, rendered);
            }
            case Response.Send send -> {
                var rendered = sendable(renderer.render(send.screen(), viewer));
                yield context.isEphemeral()
                    ? () -> sender.sentEphemeral(context, rendered)
                    : () -> sender.sentScreen(chatId, rendered);
            }
            case Response.SendEphemeral send -> {
                var rendered = sendable(renderer.render(send.screen(), viewer));
                yield () -> sender.sentEphemeral(context, rendered);
            }
            case Response.OnCardEphemeral onCard -> {
                var rendered = renderer.render(onCard.screen(), viewer).requireSingle();
                yield () -> sender.shownOnCardEphemeral(context, rendered);
            }
            case Response.Edit edit -> {
                var rendered = renderer.render(edit.screen(), viewer).requireSingle();
                yield () -> sender.shownOn(context, MessageRef.chat(chatId, edit.messageId()), rendered);
            }
            case Response.Show show -> {
                var rendered = renderer.render(show.screen(), viewer).requireSingle();
                yield () -> sender.shownOn(context, show.card(), rendered);
            }
            case Response.DeleteCard ignored -> () -> deleteCard(context).then(Mono.empty());
            case Response.Delete delete -> () -> Flux.fromIterable(delete.messageIds())
                .concatMap(messageId -> remove(MessageRef.chat(chatId, messageId)))
                .then(Mono.empty());
            case Response.Remove remove -> () -> Flux.fromIterable(remove.messages())
                .concatMap(this::remove)
                .then(Mono.empty());
        };
    }

    /** Records what a prompt's step showed: an edit is kept, a card step's new message may move the card. */
    private static void record(Response.Step step, MessageScreenSender.Shown shown, ConversationState conversation) {
        if (shown.sent() == null) {
            conversation.addKeptPrompt(shown.ref());
        } else if (movesCard(step, shown, conversation)) {
            conversation.moveCard(shown.sent(), shown.cardRemoved());
        } else {
            conversation.addQuestionMessage(shown.sent());
        }
    }

    /**
     * Whether a card step's new message becomes the card: not one sent with a {@code ForceReply}, which no edit can
     * change, nor one member's copy of a public conversation's card.
     */
    private static boolean movesCard(Response.Step step, MessageScreenSender.Shown shown,
                                     ConversationState conversation) {
        if (shown.forcedReply()) {
            return false;
        }
        return switch (step) {
            case Response.OnCard ignored -> true;
            case Response.OnCardEphemeral ignored -> conversation.isEphemeral() || conversation.getCardRef().isEmpty()
                || !(shown.ref() instanceof MessageRef.Ephemeral);
            default -> false;
        };
    }

    /** A screen a send step can send: a caption or keyboard change is no message, so the response fails now. */
    private static ScreenRenderer.Rendered sendable(ScreenRenderer.Rendered rendered) {
        if (!rendered.sendable()) {
            throw new IllegalArgumentException(
                "Screen.caption and Screen.unchanged() only edit a message: show them on a card instead of sending");
        }
        return rendered;
    }

    private static Mono<Void> run(Supplier<Flux<MessageScreenSender.Shown>> call, String chatId) {
        return Flux.defer(call).then()
            .onErrorResume(error -> failed(error, "A response step in chat {} failed", chatId));
    }

    private Mono<Void> deleteCard(CommandContext context) {
        return ConversationState.cardRefOf(context)
            .map(this::remove)
            .orElseGet(() -> {
                log.debug("No card to delete in chat {}", context.getChatId());
                return Mono.empty();
            });
    }

    /**
     * Deletes the message; one Telegram refuses to delete (over 48 hours old) loses its keyboard instead, and so
     * does an inline-mode one, which cannot be deleted.
     */
    private Mono<Void> remove(MessageRef message) {
        var removed = message.delete().isEmpty()
            ? messageSender.edit(message.editKeyboard(null))
            : MessageDeletes.deleteOrKeep(messageSender, message).onErrorResume(MessageUnavailableException.class,
                refused -> messageSender.edit(message.editKeyboard(null)));
        return removed.onErrorResume(error -> failed(error, "Removing message {} failed", message));
    }

    /** Telegram's refusal is logged by the default {@link MessageSender} already; anything else is a warning here. */
    private static Mono<Void> failed(Throwable error, String format, Object subject) {
        if (error instanceof TelegramCallException) {
            log.debug(format, subject, error);
        } else {
            log.warn(format, subject, error);
        }
        return Mono.empty();
    }
}

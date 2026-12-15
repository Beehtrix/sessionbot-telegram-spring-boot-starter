package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.MessageKindMismatchException;
import io.github.baevkir.sessionbot.MessageRef;
import io.github.baevkir.sessionbot.MessageSender;
import io.github.baevkir.sessionbot.MessageUnavailableException;
import io.github.baevkir.sessionbot.TelegramCallException;
import io.github.baevkir.sessionbot.screen.Screen;
import io.github.baevkir.sessionbot.screen.ScreenSender;
import lombok.extern.slf4j.Slf4j;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ForceReplyKeyboard;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Shows rendered screens through {@link MessageSender}, so it works offline too. An edit goes through
 * {@code MessageSender.edit}, where an unchanged message is a success; one that is gone or cannot be edited sends
 * a new message instead. A card of another kind, or one no edit turns into the screen, is replaced: the new message
 * is sent, then the card is removed once dropping its keyboard proves it is the bot's own.
 */
@Slf4j
public class MessageScreenSender implements ScreenSender {

    private static final String PRIVATE_CHAT = "private";

    private final MessageSender messageSender;
    private final ScreenRenderer renderer;
    /** Shapes each single message before it is sent. */
    private final Consumer<PartialBotApiMethod<?>> sends;

    public MessageScreenSender(MessageSender messageSender, ScreenRenderer renderer) {
        this(messageSender, renderer, send -> {
        });
    }

    MessageScreenSender(MessageSender messageSender, ScreenRenderer renderer, Consumer<PartialBotApiMethod<?>> sends) {
        this.messageSender = messageSender;
        this.renderer = renderer;
        this.sends = sends;
    }

    @Override
    public Mono<Message> onCard(CommandContext context, Screen screen) {
        return Mono.defer(() -> onCard(context, renderer.render(screen, context.getUser())));
    }

    @Override
    public Mono<Message> send(String chatId, Screen screen, User viewer) {
        return Mono.defer(() -> send(chatId, renderer.render(screen, viewer)));
    }

    @Override
    public Mono<Message> show(String chatId, int messageId, Screen screen, User viewer) {
        return Mono.defer(() -> show(chatId, messageId, renderer.render(screen, viewer)));
    }

    @Override
    public Mono<MessageRef> show(MessageRef card, Screen screen, User viewer) {
        return Mono.defer(() -> show(card, renderer.render(screen, viewer)));
    }

    @Override
    public Mono<Void> edit(MessageRef card, Screen screen, User viewer) {
        return Mono.defer(() -> edited(card, renderer.render(screen, viewer)));
    }

    @Override
    public Mono<List<Message>> sendAlbum(String chatId, Screen album, User viewer) {
        return Mono.defer(() -> {
            var rendered = renderer.render(album, viewer);
            if (!rendered.isAlbum()) {
                return Mono.error(new IllegalArgumentException(
                    capitalized(ScreenRenderer.aKindOf(rendered.body())) + " screen is not an album"
                        + (rendered.sendable() ? ": send it with send" : "")));
            }
            return album(chatId, rendered);
        });
    }

    @Override
    public Mono<MessageRef> showOnCard(CommandContext context, Screen screen) {
        return Mono.defer(() -> showOnCard(context, renderer.render(screen, context.getUser())));
    }

    @Override
    public Mono<MessageRef> sendEphemeral(CommandContext context, Screen screen) {
        return Mono.defer(() -> sendEphemeral(context, renderer.render(screen, context.getUser())));
    }

    /** The same sender with each Telegram call bounded by {@code timeout}, an edit and the send it falls back to apart. */
    @Override
    public MessageScreenSender withTimeout(Duration timeout) {
        var timed = messageSender.withTimeout(timeout);
        if (timed == null) {
            timed = new TimedMessageSender(messageSender, timeout);
        }
        return timed == messageSender ? this : new MessageScreenSender(timed, renderer, sends);
    }

    /**
     * Edits the context's card and emits it as the context holds it, or nothing for an inline-mode card; when it
     * is gone or inaccessible, sends and emits the message sent.
     */
    public Mono<Message> onCard(CommandContext context, ScreenRenderer.Rendered rendered) {
        var card = ConversationState.cardMessageOf(context).filter(Message.class::isInstance).map(Message.class::cast);
        return shownOnCard(context, rendered).flatMap(shown -> Mono.justOrEmpty(
            shown.sent() != null ? Optional.of(shown.sent()) : card));
    }

    /** Sends the screen as a new message; an album emits its first message. */
    public Mono<Message> send(String chatId, ScreenRenderer.Rendered rendered) {
        return rendered.isAlbum()
            ? album(chatId, rendered).mapNotNull(MessageScreenSender::first)
            : Mono.defer(() -> messageSender.send(ScreenMethods.send(rendered, chatId)));
    }

    public Mono<Message> show(String chatId, int messageId, ScreenRenderer.Rendered rendered) {
        return shown(MessageRef.chat(chatId, messageId), rendered).mapNotNull(Shown::sent);
    }

    public Mono<MessageRef> show(MessageRef card, ScreenRenderer.Rendered rendered) {
        return shown(card, rendered).map(Shown::ref);
    }

    /**
     * As {@code show(card, rendered)}; in a private conversation a chat message that cannot show the screen is left
     * as it is and the screen sent privately, and a dice or poll for an ephemeral one is dropped with a WARN.
     */
    public Mono<MessageRef> show(CommandContext context, MessageRef card, ScreenRenderer.Rendered rendered) {
        return shownOn(context, card, rendered).map(Shown::ref);
    }

    public Mono<MessageRef> showOnCard(CommandContext context, ScreenRenderer.Rendered rendered) {
        return shownOnCard(context, rendered).map(Shown::ref);
    }

    /**
     * Sends the screen only to the member who acts; in a private chat, as a plain send. A dice, a poll or an album,
     * which Telegram sends to no single member, is dropped with a WARN anywhere else.
     */
    public Mono<MessageRef> sendEphemeral(CommandContext context, ScreenRenderer.Rendered rendered) {
        return sentEphemeral(context, rendered).next().map(Shown::ref);
    }

    /**
     * Shows the screen in place of the tapped card for the tapper only, when the update is a tap on the card the
     * conversation was opened from: an ephemeral card is edited, a public one replaced. Otherwise sends it as
     * {@code sendEphemeral} does; in a private chat, as {@code showOnCard}.
     */
    public Mono<MessageRef> showOnCardEphemeral(CommandContext context, ScreenRenderer.Rendered rendered) {
        return shownOnCardEphemeral(context, rendered).map(Shown::ref);
    }

    /** A sender whose single messages are shaped as prompts of {@code conversation}. */
    MessageScreenSender forPrompt(ConversationState conversation) {
        return new MessageScreenSender(messageSender, renderer, send -> GroupChats.asPromptOf(send, conversation));
    }

    /** The screen as a new message; an album as each of its messages. */
    Flux<Shown> sentScreen(String chatId, ScreenRenderer.Rendered rendered) {
        return Flux.defer(() -> rendered.isAlbum()
            ? album(chatId, rendered).flatMapIterable(messages -> messages).map(message -> Shown.sent(message, false))
            : sent(ScreenMethods.send(rendered, chatId)));
    }

    /** As {@code sendEphemeral}; an album sent in a private chat as each of its messages. */
    Flux<Shown> sentEphemeral(CommandContext context, ScreenRenderer.Rendered rendered) {
        return Flux.defer(() -> rendered.isAlbum()
            ? albumPrivately(context, rendered)
            : sentPrivately(context, rendered));
    }

    /** As {@code showOnCard}, on the conversation's card. */
    Mono<Shown> shownOnCard(CommandContext context, ScreenRenderer.Rendered rendered) {
        return Mono.defer(() -> {
            rendered.requireSingle();
            var inaccessible = ConversationState.cardMessageOf(context).filter(card -> !(card instanceof Message));
            if (inaccessible.isPresent() && rendered.sendable()) {
                return sentAnew(context, rendered);
            }
            return ConversationState.cardRefOf(context)
                .map(card -> context.isEphemeral() ? shownPrivately(card, context, rendered) : shown(card, rendered))
                .orElseGet(() -> sentAnew(context, rendered));
        });
    }

    /** As {@code showOnCardEphemeral}, on the conversation's card. */
    Mono<Shown> shownOnCardEphemeral(CommandContext context, ScreenRenderer.Rendered rendered) {
        return Mono.defer(() -> {
            rendered.requireSingle();
            if (inPrivateChat(context)) {
                return shownOnCard(context, rendered);
            }
            var acting = EphemeralSends.actingUpdate(context);
            var card = ConversationState.cardRefOf(context);
            if (card.isEmpty() || !card.equals(TappedMessages.refOf(acting))) {
                return sentPrivately(context, rendered);
            }
            if (card.get() instanceof MessageRef.Ephemeral) {
                return shownPrivately(card.get(), context, rendered);
            }
            Supplier<PartialBotApiMethod<Message>> fresh = () -> ScreenMethods.send(rendered, context.getChatId());
            var replacement = fresh.get();
            if (!EphemeralSends.deliverable(replacement)) {
                return dropped(context, rendered);
            }
            EphemeralSends.asReplacement(replacement, acting);
            return privately(replacement, true, fresh, context);
        });
    }

    /** As {@code show(context, card, rendered)}. */
    Mono<Shown> shownOn(CommandContext context, MessageRef card, ScreenRenderer.Rendered rendered) {
        if (context.isEphemeral() && card instanceof MessageRef.Chat) {
            return shownPrivately(card, context, rendered);
        }
        if (context.isEphemeral() && card instanceof MessageRef.Ephemeral) {
            return Mono.defer(() -> notPrivate(rendered, context) ? dropped(context, rendered) : shown(card, rendered));
        }
        return shown(card, rendered);
    }

    /** A new message with the screen; in a private conversation, only to its member. */
    private Mono<Shown> sentAnew(CommandContext context, ScreenRenderer.Rendered rendered) {
        return context.isEphemeral()
            ? sentPrivately(context, rendered)
            : sent(ScreenMethods.send(rendered, context.getChatId()));
    }

    /**
     * Edits the card; when it is gone or cannot be edited, sends the screen only to the member who acts. An
     * ephemeral card of another kind is removed after that send; a public one is left to the group.
     */
    private Mono<Shown> shownPrivately(MessageRef card, CommandContext context, ScreenRenderer.Rendered rendered) {
        return Mono.defer(() -> {
            var edit = ScreenMethods.edit(rendered.requireSingle(), card);
            if (edit.isEmpty()) {
                return replacedPrivately(card, context, rendered);
            }
            return quietSender().edit(edit.get())
                .thenReturn(Shown.edited(card))
                .onErrorResume(TelegramCallException.class, failure -> {
                    if (!(failure instanceof MessageUnavailableException refused) || !rendered.sendable()) {
                        return unrecovered(failure);
                    }
                    if (refused instanceof MessageKindMismatchException) {
                        return replacedPrivately(card, context, rendered);
                    }
                    log.debug("Card {} cannot be edited, sending the screen anew to its member only", card);
                    return sentPrivately(context, rendered);
                });
        });
    }

    private Mono<Shown> replacedPrivately(MessageRef card, CommandContext context, ScreenRenderer.Rendered rendered) {
        log.debug("Card {} cannot show the screen, sending it anew to its member only", card);
        var sent = sentPrivately(context, rendered);
        return card instanceof MessageRef.Ephemeral
            ? sent.flatMap(shown -> removed(card).thenReturn(shown.withCardRemoved()))
            : sent;
    }

    /**
     * The screen sent only to the member who acts, or sent plainly in a private chat; empty when refused, or for a
     * screen Telegram sends to no single member.
     */
    private Mono<Shown> sentPrivately(CommandContext context, ScreenRenderer.Rendered rendered) {
        return Mono.defer(() -> {
            Supplier<PartialBotApiMethod<Message>> fresh = () -> ScreenMethods.send(rendered, context.getChatId());
            var send = fresh.get();
            if (inPrivateChat(context)) {
                return sent(send);
            }
            if (!EphemeralSends.deliverable(send)) {
                return dropped(context, rendered);
            }
            return privately(send, EphemeralSends.asReply(send, context), fresh, context);
        });
    }

    /** An album sent plainly in a private chat; anywhere else dropped, since Telegram sends none to one member. */
    private Flux<Shown> albumPrivately(CommandContext context, ScreenRenderer.Rendered rendered) {
        if (inPrivateChat(context)) {
            return album(context.getChatId(), rendered).flatMapIterable(messages -> messages)
                .map(message -> Shown.sent(message, false));
        }
        return dropped(context, rendered).flux();
    }

    /** A screen Telegram sends to no single member (a dice, a poll, an album) is dropped, as it would post publicly. */
    private static Mono<Shown> dropped(CommandContext context, ScreenRenderer.Rendered rendered) {
        log.warn("Telegram sends no {} privately, so one was dropped in chat {}",
            ScreenRenderer.kindOf(rendered.body()), context.getChatId());
        return Mono.empty();
    }

    /**
     * Sends {@code send}, logging Telegram's refusals here once; a reply Telegram refuses is retried standalone, as a
     * new method from {@code fresh} since an upload is read once, and what it still refuses is not sent. A call
     * Telegram gave no answer to may have landed, so it is not sent again: it fails.
     */
    private Mono<Shown> privately(PartialBotApiMethod<Message> send, boolean replies,
                                  Supplier<PartialBotApiMethod<Message>> fresh, CommandContext context) {
        var attempt = sentQuietly(send);
        if (replies) {
            attempt = attempt.onErrorResume(TelegramCallException.class, refused -> {
                if (refused.getErrorCode() == null) {
                    return Mono.error(refused);
                }
                log.debug("A private screen's reply in chat {} was refused ({}); sending it standalone",
                    context.getChatId(), refused.getDescription());
                var standalone = fresh.get();
                EphemeralSends.asStandalone(standalone, context);
                return sentQuietly(standalone);
            });
        }
        return attempt.onErrorResume(TelegramCallException.class, refused -> {
            if (refused.getErrorCode() == null) {
                return unrecovered(refused);
            }
            log.warn("A private screen was not sent only to its member in chat {}: Telegram refused it ({})",
                context.getChatId(), refused.getDescription());
            return Mono.empty();
        });
    }

    /** A single message Telegram sends to no single member, as a dice or a poll; no edit makes one, so it is sent. */
    private static boolean notPrivate(ScreenRenderer.Rendered rendered, CommandContext context) {
        return rendered.sendable() && !rendered.isAlbum()
            && !EphemeralSends.deliverable(ScreenMethods.send(rendered, context.getChatId()));
    }

    /** A chat with one user, where a screen only they see is a plain message. */
    private static boolean inPrivateChat(CommandContext context) {
        var opening = context.getCommandUpdate();
        return opening == null || PRIVATE_CHAT.equals(opening.getChatType());
    }

    /**
     * Edits the card into the screen. A card of another kind, or a screen no edit makes, is replaced; a card that is
     * gone or cannot be edited gets a new message and is left as it is. A screen that only edits fails instead.
     */
    private Mono<Shown> shown(MessageRef card, ScreenRenderer.Rendered rendered) {
        return Mono.defer(() -> {
            var edit = ScreenMethods.edit(rendered.requireSingle(), card);
            if (edit.isEmpty()) {
                return replaced(card, rendered, null);
            }
            return quietSender().edit(edit.get())
                .thenReturn(Shown.edited(card))
                .onErrorResume(TelegramCallException.class, failure -> {
                    if (!(failure instanceof MessageUnavailableException refused) || !rendered.sendable()) {
                        return unrecovered(failure);
                    }
                    return refused instanceof MessageKindMismatchException
                        ? replaced(card, rendered, refused)
                        : sentInPlaceOf(card, rendered, refused);
                });
        });
    }

    /** Edits the card into the screen, never sending; a screen no edit makes fails before any call. */
    private Mono<Void> edited(MessageRef card, ScreenRenderer.Rendered rendered) {
        return Mono.defer(() -> messageSender.edit(ScreenMethods.edit(rendered.requireSingle(), card)
            .orElseThrow(() -> new IllegalArgumentException(capitalized(ScreenRenderer.aKindOf(rendered.body()))
                + " screen cannot be edited onto a message: show it, which replaces the message, or change only the "
                + "keyboard with Screen.unchanged()"))));
    }

    /**
     * Sends the screen where the card is, then removes the card. A failed send leaves the card; an inline one has no
     * chat to send to, so it fails with {@code mismatch}, or for a screen no edit makes, as one.
     */
    private Mono<Shown> replaced(MessageRef card, ScreenRenderer.Rendered rendered,
                                 MessageUnavailableException mismatch) {
        if (card instanceof MessageRef.Inline inline) {
            return mismatch != null ? unrecovered(mismatch) : Mono.error(new IllegalArgumentException("Inline message "
                + inline.inlineMessageId() + " cannot show " + ScreenRenderer.aKindOf(rendered.body()) + " screen"));
        }
        log.debug("Card {} cannot show the screen, replacing it", card);
        return sent(ScreenMethods.sendInPlaceOf(rendered, card))
            .flatMap(shown -> removed(card).thenReturn(shown.withCardRemoved()));
    }

    /**
     * Removes a replaced card: its keyboard is dropped first, which Telegram allows only on the bot's own messages,
     * so a refused drop leaves the card alone; a refused delete leaves it without its keyboard.
     */
    private Mono<Void> removed(MessageRef card) {
        return messageSender.edit(card.editKeyboard(null))
            .then(Mono.defer(() -> MessageDeletes.deleteOrKeep(messageSender, card))
                .onErrorResume(error -> notRemoved(card, "was not deleted; its keyboard is gone", error)))
            .onErrorResume(error -> notRemoved(card, "is left as it is: its keyboard could not be dropped", error));
    }

    /** Telegram's refusal is logged where it was refused; anything else is a warning here. */
    private static Mono<Void> notRemoved(MessageRef card, String outcome, Throwable error) {
        if (error instanceof TelegramCallException refused) {
            log.debug("Replaced card {} {} ({})", card, outcome, refused.getDescription());
        } else {
            log.warn("Replaced card {} {}", card, outcome, error);
        }
        return Mono.empty();
    }

    private Mono<Shown> sentInPlaceOf(MessageRef card, ScreenRenderer.Rendered rendered,
                                      MessageUnavailableException gone) {
        return switch (card) {
            case MessageRef.Chat chat -> {
                log.debug("Message {} in chat {} cannot be edited, sending the screen anew", chat.messageId(),
                    chat.chatId());
                yield sent(ScreenMethods.sendInPlaceOf(rendered, chat));
            }
            case MessageRef.Ephemeral ephemeral -> {
                log.debug("Ephemeral message {} in chat {} cannot be edited, sending the screen anew to user {}",
                    ephemeral.ephemeralMessageId(), ephemeral.chatId(), ephemeral.receiverUserId());
                yield sent(ScreenMethods.sendInPlaceOf(rendered, ephemeral));
            }
            case MessageRef.Inline inline -> {
                log.debug("Inline message {} cannot be edited and has no chat to send the screen to",
                    inline.inlineMessageId());
                yield unrecovered(gone);
            }
        };
    }

    /** The album's messages, its media group built anew for each call, as an upload is read once. */
    private Mono<List<Message>> album(String chatId, ScreenRenderer.Rendered rendered) {
        return Mono.defer(() -> messageSender.sendMediaGroup(ScreenMethods.sendAlbum(rendered, chatId)));
    }

    private static String capitalized(String phrase) {
        return Character.toUpperCase(phrase.charAt(0)) + phrase.substring(1);
    }

    private static Message first(List<Message> messages) {
        return messages.isEmpty() ? null : messages.getFirst();
    }

    private Mono<Shown> sent(PartialBotApiMethod<Message> send) {
        return Mono.defer(() -> {
            sends.accept(send);
            var forcedReply = forcesReply(send);
            return messageSender.send(send).map(message -> Shown.sent(message, forcedReply));
        });
    }

    private Mono<Shown> sentQuietly(PartialBotApiMethod<Message> send) {
        return Mono.defer(() -> {
            sends.accept(send);
            var forcedReply = forcesReply(send);
            return quietSender().send(send).map(message -> Shown.sent(message, forcedReply));
        });
    }

    /** Whether the send opens its member's reply field, which makes a message no one can edit. */
    private static boolean forcesReply(PartialBotApiMethod<Message> send) {
        return send instanceof SendMessage message && message.getReplyMarkup() instanceof ForceReplyKeyboard;
    }

    /** The sender for a call whose refusal this class may recover from, so it logs the refusal itself. */
    private MessageSender quietSender() {
        return ExecutorMessageSender.quietOf(messageSender);
    }

    /** A refusal nothing here recovers from, logged as the default {@link MessageSender} would have. */
    private static <T> Mono<T> unrecovered(TelegramCallException failure) {
        ExecutorMessageSender.report(log, failure, false);
        return Mono.error(failure);
    }

    /**
     * Where a screen ended up; {@code sent} is the message sent, {@code null} after an edit. {@code forcedReply} marks
     * a message sent with a {@code ForceReply}, which Telegram never lets the bot edit, and {@code cardRemoved} a
     * message sent in place of the card it then removed.
     */
    record Shown(MessageRef ref, Message sent, boolean forcedReply, boolean cardRemoved) {

        static Shown edited(MessageRef ref) {
            return new Shown(ref, null, false, false);
        }

        /** A message sent; its ref is {@code null} when Telegram's data makes none. */
        static Shown sent(Message message, boolean forcedReply) {
            return new Shown(ConversationState.refOf(message), message, forcedReply, false);
        }

        Shown withCardRemoved() {
            return new Shown(ref, sent, forcedReply, true);
        }
    }
}

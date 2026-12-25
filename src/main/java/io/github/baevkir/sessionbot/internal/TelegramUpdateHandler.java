package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.MessageExecutor;
import io.github.baevkir.sessionbot.MessageRef;
import io.github.baevkir.sessionbot.AuthInterceptor;
import io.github.baevkir.sessionbot.handler.ContactHandler;
import io.github.baevkir.sessionbot.handler.DocumentHandler;
import io.github.baevkir.sessionbot.error.BotAuthException;
import io.github.baevkir.sessionbot.error.BotCommandException;
import io.github.baevkir.sessionbot.error.Refusal;
import io.github.baevkir.sessionbot.guard.GuardContext;
import io.github.baevkir.sessionbot.guard.GuardDeniedHandler;
import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.UpdateWrapper;
import io.github.baevkir.sessionbot.handler.PhotoHandler;
import io.github.baevkir.sessionbot.handler.Reply;
import io.github.baevkir.sessionbot.handler.ReplyHandler;
import io.github.baevkir.sessionbot.handler.CommandOption;
import io.github.baevkir.sessionbot.handler.TextHandler;
import io.github.baevkir.sessionbot.handler.TextRoute;
import io.github.baevkir.sessionbot.handler.TextRouter;
import io.github.baevkir.sessionbot.handler.BotMembership;
import io.github.baevkir.sessionbot.handler.BotMembershipHandler;
import io.github.baevkir.sessionbot.handler.UpdateHandler;
import io.github.baevkir.sessionbot.i18n.BotLabels;
import io.github.baevkir.sessionbot.screen.Response;
import io.github.baevkir.sessionbot.screen.Screen;
import lombok.extern.slf4j.Slf4j;
import org.reactivestreams.Publisher;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.api.methods.ActionType;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.CallbackReplyMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendChatAction;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.ReplyParameters;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.util.concurrent.Queues;
import reactor.util.context.Context;
import reactor.util.context.ContextView;

import java.io.Serializable;
import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Per-chat fold/dispatch: folds a chat's {@link UpdateWrapper} stream into an evolving
 * {@link CommandContext}, one per member in a group, and dispatches the matched command, executing its emitted
 * prompts inline via {@link MessageExecutor} (so the {@code progress}-state {@code addQuestionMessage} coupling
 * sees the executed {@link Message}). Each context's results are collected, and a private chat's stream
 * completes once a command reaches {@link ContextState#close} — so the per-chat resources are
 * released promptly instead of lingering. An update that names no chat goes to {@link #handleFree} instead.
 */
@Slf4j
public class TelegramUpdateHandler {

    /** How long a tap may take before it is answered anyway, unless the auto-configuration says otherwise. */
    public static final Duration DEFAULT_CALLBACK_ANSWER_TIMEOUT = Duration.ofSeconds(3);

    /** How long a group member's conversation outlives their last update, unless the configuration says otherwise. */
    public static final Duration DEFAULT_CHAT_IDLE_TTL = Duration.ofMinutes(30);
    /** How long the reply showing a refusal to a typed message stays by default. */
    public static final Duration DEFAULT_REFUSAL_TTL = Duration.ofMinutes(1);

    /** Characters a routed command id may not carry, since they would change what its typed text means. */
    private static final String RESERVED_IN_COMMAND = CommandConstants.COMMAND_START + CommandConstants.ADDRESSEE_SEPARATOR
        + CommandConstants.COMMAND_PARAMETERS_SEPARATOR + CommandConstants.PARAMETER_SEPARATOR
        + CommandConstants.DYNAMIC_PARAMETERS_SEPARATOR;
    /** The longest refusal a tap gets as a toast; a longer one is an alert. */
    private static final int MAX_TOAST_LENGTH = 40;
    /** The longest text Telegram takes in a tap's answer. */
    private static final int MAX_ANSWER_LENGTH = 200;

    private final CommandsFactory commandsFactory;
    private final AuthInterceptor authInterceptor;
    private final MessageExecutor messageExecutor;
    private final DeletionTimers deletionTimers;
    private final CallbackAnswers callbackAnswers;
    private final List<DocumentHandler> documentHandlers;
    private final List<ContactHandler> contactHandlers;
    private final List<TextHandler> textHandlers;
    private final List<PhotoHandler> photoHandlers;
    private final List<String> permitCommands;
    private final GuardDeniedHandler guardDeniedHandler;
    private final String botUsername;
    private final List<ReplyHandler> replyHandlers;
    private final List<TextRouter> textRouters;
    private final List<UpdateHandler> updateHandlers;
    private final List<BotMembershipHandler> membershipHandlers;
    private final BotLabels labels;
    private final Duration chatIdleTtl;
    private final Clock clock;
    private final ResponseExecutor responses;
    private final Duration refusalTtl;

    public TelegramUpdateHandler(
        CommandsFactory commandsFactory,
        AuthInterceptor authInterceptor,
        MessageExecutor messageExecutor,
        List<DocumentHandler> documentHandlers,
        List<ContactHandler> contactHandlers,
        List<TextHandler> textHandlers,
        List<PhotoHandler> photoHandlers,
        List<String> permitCommands
    ) {
        this(commandsFactory, authInterceptor, messageExecutor, documentHandlers, contactHandlers, textHandlers,
            photoHandlers, permitCommands, new HelpGuardDeniedHandler(commandsFactory.getHelpCommand()), null);
    }

    public TelegramUpdateHandler(
        CommandsFactory commandsFactory,
        AuthInterceptor authInterceptor,
        MessageExecutor messageExecutor,
        List<DocumentHandler> documentHandlers,
        List<ContactHandler> contactHandlers,
        List<TextHandler> textHandlers,
        List<PhotoHandler> photoHandlers,
        List<String> permitCommands,
        GuardDeniedHandler guardDeniedHandler
    ) {
        this(commandsFactory, authInterceptor, messageExecutor, documentHandlers, contactHandlers, textHandlers,
            photoHandlers, permitCommands, guardDeniedHandler, null);
    }

    public TelegramUpdateHandler(
        CommandsFactory commandsFactory,
        AuthInterceptor authInterceptor,
        MessageExecutor messageExecutor,
        List<DocumentHandler> documentHandlers,
        List<ContactHandler> contactHandlers,
        List<TextHandler> textHandlers,
        List<PhotoHandler> photoHandlers,
        List<String> permitCommands,
        GuardDeniedHandler guardDeniedHandler,
        String botUsername
    ) {
        this(commandsFactory, authInterceptor, messageExecutor, documentHandlers, contactHandlers, textHandlers,
            photoHandlers, permitCommands, guardDeniedHandler, botUsername, List.of());
    }

    public TelegramUpdateHandler(
        CommandsFactory commandsFactory,
        AuthInterceptor authInterceptor,
        MessageExecutor messageExecutor,
        List<DocumentHandler> documentHandlers,
        List<ContactHandler> contactHandlers,
        List<TextHandler> textHandlers,
        List<PhotoHandler> photoHandlers,
        List<String> permitCommands,
        GuardDeniedHandler guardDeniedHandler,
        String botUsername,
        List<ReplyHandler> replyHandlers
    ) {
        this(commandsFactory, authInterceptor, messageExecutor, documentHandlers, contactHandlers, textHandlers,
            photoHandlers, permitCommands, guardDeniedHandler, botUsername, replyHandlers, List.of());
    }

    public TelegramUpdateHandler(
        CommandsFactory commandsFactory,
        AuthInterceptor authInterceptor,
        MessageExecutor messageExecutor,
        List<DocumentHandler> documentHandlers,
        List<ContactHandler> contactHandlers,
        List<TextHandler> textHandlers,
        List<PhotoHandler> photoHandlers,
        List<String> permitCommands,
        GuardDeniedHandler guardDeniedHandler,
        String botUsername,
        List<ReplyHandler> replyHandlers,
        List<TextRouter> textRouters
    ) {
        this(commandsFactory, authInterceptor, messageExecutor, documentHandlers, contactHandlers, textHandlers,
            photoHandlers, permitCommands, guardDeniedHandler, botUsername, replyHandlers, textRouters,
            new DeletionTimers(new ExecutorMessageSender(messageExecutor, false), Schedulers.parallel()));
    }

    public TelegramUpdateHandler(
        CommandsFactory commandsFactory,
        AuthInterceptor authInterceptor,
        MessageExecutor messageExecutor,
        List<DocumentHandler> documentHandlers,
        List<ContactHandler> contactHandlers,
        List<TextHandler> textHandlers,
        List<PhotoHandler> photoHandlers,
        List<String> permitCommands,
        GuardDeniedHandler guardDeniedHandler,
        String botUsername,
        List<ReplyHandler> replyHandlers,
        List<TextRouter> textRouters,
        DeletionTimers deletionTimers
    ) {
        this(commandsFactory, authInterceptor, messageExecutor, documentHandlers, contactHandlers, textHandlers,
            photoHandlers, permitCommands, guardDeniedHandler, botUsername, replyHandlers, textRouters, deletionTimers,
            new CallbackAnswers(messageExecutor, DEFAULT_CALLBACK_ANSWER_TIMEOUT, Schedulers.boundedElastic()));
    }

    public TelegramUpdateHandler(
        CommandsFactory commandsFactory,
        AuthInterceptor authInterceptor,
        MessageExecutor messageExecutor,
        List<DocumentHandler> documentHandlers,
        List<ContactHandler> contactHandlers,
        List<TextHandler> textHandlers,
        List<PhotoHandler> photoHandlers,
        List<String> permitCommands,
        GuardDeniedHandler guardDeniedHandler,
        String botUsername,
        List<ReplyHandler> replyHandlers,
        List<TextRouter> textRouters,
        DeletionTimers deletionTimers,
        CallbackAnswers callbackAnswers
    ) {
        this(commandsFactory, authInterceptor, messageExecutor, documentHandlers, contactHandlers, textHandlers,
            photoHandlers, permitCommands, guardDeniedHandler, botUsername, replyHandlers, textRouters, deletionTimers,
            callbackAnswers, List.of(), List.of());
    }

    public TelegramUpdateHandler(
        CommandsFactory commandsFactory,
        AuthInterceptor authInterceptor,
        MessageExecutor messageExecutor,
        List<DocumentHandler> documentHandlers,
        List<ContactHandler> contactHandlers,
        List<TextHandler> textHandlers,
        List<PhotoHandler> photoHandlers,
        List<String> permitCommands,
        GuardDeniedHandler guardDeniedHandler,
        String botUsername,
        List<ReplyHandler> replyHandlers,
        List<TextRouter> textRouters,
        DeletionTimers deletionTimers,
        CallbackAnswers callbackAnswers,
        List<UpdateHandler> updateHandlers,
        List<BotMembershipHandler> membershipHandlers
    ) {
        this(commandsFactory, authInterceptor, messageExecutor, documentHandlers, contactHandlers, textHandlers,
            photoHandlers, permitCommands, guardDeniedHandler, botUsername, replyHandlers, textRouters, deletionTimers,
            callbackAnswers, updateHandlers, membershipHandlers, null, DEFAULT_CHAT_IDLE_TTL, Clock.systemUTC());
    }

    /**
     * {@code labels} word the answers to taps in a group, {@code null} meaning {@code /help}'s; {@code chatIdleTtl} is
     * how long a group member's conversation outlives their last update.
     */
    public TelegramUpdateHandler(
        CommandsFactory commandsFactory,
        AuthInterceptor authInterceptor,
        MessageExecutor messageExecutor,
        List<DocumentHandler> documentHandlers,
        List<ContactHandler> contactHandlers,
        List<TextHandler> textHandlers,
        List<PhotoHandler> photoHandlers,
        List<String> permitCommands,
        GuardDeniedHandler guardDeniedHandler,
        String botUsername,
        List<ReplyHandler> replyHandlers,
        List<TextRouter> textRouters,
        DeletionTimers deletionTimers,
        CallbackAnswers callbackAnswers,
        List<UpdateHandler> updateHandlers,
        List<BotMembershipHandler> membershipHandlers,
        BotLabels labels,
        Duration chatIdleTtl,
        Clock clock
    ) {
        this(commandsFactory, authInterceptor, messageExecutor, documentHandlers, contactHandlers, textHandlers,
            photoHandlers, permitCommands, guardDeniedHandler, botUsername, replyHandlers, textRouters, deletionTimers,
            callbackAnswers, updateHandlers, membershipHandlers, labels, chatIdleTtl, clock, null);
    }

    /** {@code responses} carries out a {@link Screen} or a {@link Response} a bare handler returns; {@code null} refuses them. */
    public TelegramUpdateHandler(
        CommandsFactory commandsFactory,
        AuthInterceptor authInterceptor,
        MessageExecutor messageExecutor,
        List<DocumentHandler> documentHandlers,
        List<ContactHandler> contactHandlers,
        List<TextHandler> textHandlers,
        List<PhotoHandler> photoHandlers,
        List<String> permitCommands,
        GuardDeniedHandler guardDeniedHandler,
        String botUsername,
        List<ReplyHandler> replyHandlers,
        List<TextRouter> textRouters,
        DeletionTimers deletionTimers,
        CallbackAnswers callbackAnswers,
        List<UpdateHandler> updateHandlers,
        List<BotMembershipHandler> membershipHandlers,
        BotLabels labels,
        Duration chatIdleTtl,
        Clock clock,
        ResponseExecutor responses
    ) {
        this(commandsFactory, authInterceptor, messageExecutor, documentHandlers, contactHandlers, textHandlers,
            photoHandlers, permitCommands, guardDeniedHandler, botUsername, replyHandlers, textRouters, deletionTimers,
            callbackAnswers, updateHandlers, membershipHandlers, labels, chatIdleTtl, clock, responses,
            DEFAULT_REFUSAL_TTL);
    }

    /** {@code refusalTtl}: how long the reply showing a refusal to a typed message stays; zero keeps it. */
    public TelegramUpdateHandler(
        CommandsFactory commandsFactory,
        AuthInterceptor authInterceptor,
        MessageExecutor messageExecutor,
        List<DocumentHandler> documentHandlers,
        List<ContactHandler> contactHandlers,
        List<TextHandler> textHandlers,
        List<PhotoHandler> photoHandlers,
        List<String> permitCommands,
        GuardDeniedHandler guardDeniedHandler,
        String botUsername,
        List<ReplyHandler> replyHandlers,
        List<TextRouter> textRouters,
        DeletionTimers deletionTimers,
        CallbackAnswers callbackAnswers,
        List<UpdateHandler> updateHandlers,
        List<BotMembershipHandler> membershipHandlers,
        BotLabels labels,
        Duration chatIdleTtl,
        Clock clock,
        ResponseExecutor responses,
        Duration refusalTtl
    ) {
        this.commandsFactory = commandsFactory;
        this.authInterceptor = authInterceptor;
        this.messageExecutor = messageExecutor;
        this.documentHandlers = documentHandlers;
        this.contactHandlers = contactHandlers;
        this.textHandlers = textHandlers;
        this.photoHandlers = photoHandlers;
        this.permitCommands = permitCommands == null ? List.of() : List.copyOf(permitCommands);
        this.guardDeniedHandler = Objects.requireNonNull(guardDeniedHandler, "guardDeniedHandler");
        this.botUsername = botUsername == null || !botUsername.startsWith("@") ? botUsername : botUsername.substring(1);
        this.replyHandlers = replyHandlers == null ? List.of() : List.copyOf(replyHandlers);
        this.textRouters = textRouters == null ? List.of() : List.copyOf(textRouters);
        this.deletionTimers = Objects.requireNonNull(deletionTimers, "deletionTimers");
        this.callbackAnswers = Objects.requireNonNull(callbackAnswers, "callbackAnswers");
        this.updateHandlers = updateHandlers == null ? List.of() : List.copyOf(updateHandlers);
        this.membershipHandlers = membershipHandlers == null ? List.of() : List.copyOf(membershipHandlers);
        this.labels = labels;
        this.chatIdleTtl = Objects.requireNonNull(chatIdleTtl, "chatIdleTtl");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.responses = responses;
        this.refusalTtl = Objects.requireNonNull(refusalTtl, "refusalTtl");
    }

    /** A failed dispatch ends the chat's stream with its error. */
    public Flux<PartialBotApiMethod<?>> handleUpdates(Flux<UpdateWrapper> updates) {
        return handleUpdates(updates, Flux::error);
    }

    /**
     * A failed dispatch is answered in its conversation by {@code failed}: a method is executed, a {@link Refusal}
     * shown where its person looks, a {@code Response} carried out. In a group it ends only the member's
     * conversation; anywhere else it ends the chat's stream, as the conversation's close does.
     */
    public Flux<PartialBotApiMethod<?>> handleUpdates(
        Flux<UpdateWrapper> updates, Function<Throwable, ? extends Publisher<?>> failed) {
        Assert.notNull(updates, "Updates is null.");
        return Flux.defer(() -> {
            // What each member's next update folds into. It is read when that update's turn comes, after
            // the previous dispatch ended, because a routed text replaces it with its command.
            var conversations = new ChatConversations(clock, chatIdleTtl);
            return updates
                .filter(this::addressedToThisBot)
                // a tap's deadline counts from its arrival, while it waits for its turn; the prefetch lets
                // updates arrive here ahead of their turn, which is still taken strictly one at a time
                .map(callbackAnswers::arrived)
                .concatMap(pending -> Mono.defer(() -> handle(pending.update(), conversations, failed))
                    .doFinally(signal -> pending.settle())
                    .contextWrite(Context.of(CallbackAnswers.Pending.class, pending)), Queues.XS_BUFFER_SIZE)
                .takeUntil(DispatchOutcome::endsStream)
                .concatMapIterable(DispatchOutcome::results)
                .concatWith(Flux.defer(() -> abandoned(conversations)));
        });
    }

    /**
     * An update on the free path (an inline query, a payment, a tap on an inline message, …): the first
     * {@link UpdateHandler} that supports it, the sender admitted as in a chat. A tap is answered as a chat's tap is,
     * unless the handler answers it itself; errors reach the caller, the tap answered all the same.
     */
    public Flux<PartialBotApiMethod<?>> handleFree(UpdateWrapper update) {
        return handleFree(update, Flux::error);
    }

    /** As {@link #handleFree(UpdateWrapper)}, with a failure answered by {@code failed} as a chat's is. */
    public Flux<PartialBotApiMethod<?>> handleFree(
        UpdateWrapper update, Function<Throwable, ? extends Publisher<?>> failed) {
        var pending = callbackAnswers.arrived(update);
        return Flux.defer(() -> {
                var raw = update.getUpdate();
                var context = CommandContext.of(raw);
                return updateHandlerFor(raw)
                    .map(handler -> admittedQuietly(context, raw, handler))
                    .orElseGet(() -> {
                        log.debug("No handler for update {} ({})", raw.getUpdateId(), UpdateKinds.name(raw));
                        return Flux.empty();
                    });
            })
            .onErrorResume(error -> answeredFailure(error, CommandContext.of(update.getUpdate()), failed))
            .doFinally(signal -> pending.settle())
            .contextWrite(Context.of(CallbackAnswers.Pending.class, pending));
    }

    /**
     * Whether the update is worth taking in: a tap on a chat's message always is, and so is a message unless it is a
     * group's message not addressed to the bot; any other one only when a handler takes it. Asked for every update on
     * the intake thread, so a handler's {@code supports} is cheap.
     */
    public boolean wants(Update update) {
        var message = update.getMessage();
        if (update.hasMessage() && (!inGroup(message) || GroupChats.addressed(message, botUsername))
            || update.hasCallbackQuery() && update.getCallbackQuery().getMessage() != null) {
            return true;
        }
        if (update.hasMyChatMember() && !membershipHandlers.isEmpty()) {
            return true;
        }
        return updateHandlers.stream().anyMatch(handler -> supports(handler, update));
    }

    private Mono<DispatchOutcome> handle(
        UpdateWrapper update, ChatConversations conversations, Function<Throwable, ? extends Publisher<?>> failed) {
        if (isCloseTap(update)) {
            // the close button deletes its message and leaves the conversations as they were
            return closeTapped(update).thenReturn(new DispatchOutcome(false, List.of()));
        }
        if (!update.getUpdate().hasMessage() && !update.getUpdate().hasCallbackQuery()) {
            // an edit, a reaction, a membership change, …: handled in turn, never part of a conversation
            return dispatchOther(update)
                .collectList()
                .map(results -> new DispatchOutcome(false, results));
        }
        if (!GroupChats.isGroup(update.getChatType())) {
            // any chat but a group has one conversation, whoever sends: its close ends the chat's stream
            var context = folded(update, null, conversations);
            // a failed command ends the stream as its close would; a bare update's failure keeps those queued behind it
            return Flux.defer(() -> dispatch(context, continued -> conversations.put(null, continued)))
                .collectList()
                .map(results -> new DispatchOutcome(ContextState.close.equals(conversations.of(null).getState()),
                    results))
                .onErrorResume(error -> answeredFailure(error, context, failed)
                    .collectList()
                    .map(answers -> new DispatchOutcome(context.hasCommand(), answers)));
        }
        // a member idle past the TTL has lost their conversation by the time the chat's next update comes
        conversations.expire().forEach(this::deletePrompts);
        var member = update.getFrom();
        return switch (GroupChats.route(update, conversations, botUsername, commandsFactory::knows)) {
            case OPEN -> {
                replaceOpen(member, update, conversations);
                yield converse(member, folded(update, member, conversations), conversations, failed);
            }
            case CONTINUE -> converse(member, folded(update, member, conversations), conversations, failed);
            // a reply to a message of the bot that asked nothing: the member's own conversation stays as it was
            case BARE -> converse(member, ConversationState.forBareUpdate(update), conversations, failed);
            case NOT_YOURS -> refusedTap(update, labels()::notYours);
            case STALE -> refusedTap(update, labels()::staleAction);
            case IGNORE -> {
                log.debug("Ignoring update {} in chat {}: it is meant for another bot or member",
                    update.getUpdate().getUpdateId(), update.getChatId());
                yield Mono.just(new DispatchOutcome(false, List.of()));
            }
            case ELSEWHERE -> dispatchOther(update)
                .collectList()
                .map(results -> new DispatchOutcome(false, results));
        };
    }

    /** The update folded into the member's conversation, which it then is. */
    private ConversationState folded(UpdateWrapper update, User member, ChatConversations conversations) {
        var context = fold(conversations.of(member), update);
        conversations.put(member, context);
        return context;
    }

    /**
     * Dispatches a group member's context. A conversation that ends loses its prompts, and a failure ends only the
     * member's conversation; the stream goes on, since ending it would drop other members' queued updates.
     */
    private Mono<DispatchOutcome> converse(
        User member, ConversationState context, ChatConversations conversations,
        Function<Throwable, ? extends Publisher<?>> failed) {
        return Flux.defer(() -> dispatch(context, routed -> {
                replaceOpen(member, context.getCommandUpdate(), conversations);
                conversations.put(member, routed);
            }))
            .collectList()
            .map(results -> {
                if (ContextState.close.equals(conversations.of(member).getState())) {
                    end(member, conversations);
                }
                return new DispatchOutcome(false, results);
            })
            .onErrorResume(error -> {
                if (conversations.of(member) == context) {
                    end(member, conversations);
                }
                return answeredFailure(error, context, failed)
                    .collectList()
                    .map(answers -> new DispatchOutcome(false, answers));
            });
    }

    /**
     * The error handlers' answers to a failed dispatch, each shown in its conversation, and logged once they came: a
     * refusal at INFO, anything else at WARN with the error. A refusal in a private chat also deletes its prompts, as
     * a group's failure does: retrying from them cannot help. Showing them never fails the chat's stream.
     */
    private Flux<PartialBotApiMethod<?>> answeredFailure(Throwable error, CommandContext context,
                                                        Function<Throwable, ? extends Publisher<?>> failed) {
        return Flux.<Object>from(failed.apply(error))
            .collectList()
            .flatMapMany(answers -> {
                var resolved = answers.stream()
                    .map(answer -> answer instanceof Refusal refusal ? new ShownRefusal(refusalText(refusal, context))
                        : answer)
                    .toList();
                var refusedTexts = resolved.stream()
                    .filter(ShownRefusal.class::isInstance)
                    .map(answer -> ((ShownRefusal) answer).text())
                    .toList();
                var refused = !refusedTexts.isEmpty() || refusalIn(error).isPresent();
                logFailure(error, context, refusedTexts);
                var shown = Flux.fromIterable(resolved)
                    .concatMap(answer -> answer instanceof ShownRefusal refusal
                        ? refused(refusal.text(), context)
                        : executed(resolved(() -> Mono.just(answer), context), context))
                    .onErrorResume(failure -> {
                        log.warn("The answer to a failure in chat {} could not be shown", context.getChatId(), failure);
                        return Flux.empty();
                    });
                if (!refused || !(context instanceof ConversationState conversation) || conversation.inGroup()) {
                    return shown;
                }
                return shown.concatWith(Mono.fromRunnable(() -> deletePrompts(conversation)));
            });
    }

    /** A refusal, shown or handled by the app, at INFO without a stack trace; anything else at WARN with the error. */
    private void logFailure(Throwable error, CommandContext context, List<String> refusedTexts) {
        var texts = refusedTexts.isEmpty()
            ? refusalIn(error).map(refusal -> List.of(refusalText(refusal, context))).orElse(List.of())
            : refusedTexts;
        if (texts.isEmpty()) {
            log.warn("Dispatch for {} in chat {} failed", userName(context), context.getChatId(), error);
            return;
        }
        texts.forEach(text -> log.info("Refused {} in chat {}: {}", userName(context), context.getChatId(), text));
    }

    /**
     * Shows a refusal on the update it answers: on a tap a toast, an alert when it is longer, and a message that stays
     * until closed when it is too long for either; on a typed message a reply that deletes itself.
     */
    private Flux<PartialBotApiMethod<?>> refused(String text, CommandContext context) {
        var acting = context.getCurrentUpdate().orElse(context.getCommandUpdate());
        var tap = acting.getUpdate().getCallbackQuery();
        if (tap == null) {
            var typed = acting.getUpdate().getMessage();
            if (typed != null && !text.isEmpty()) {
                repliedTo(typed, text, context);
            }
            return Flux.empty();
        }
        if (text.length() > MAX_ANSWER_LENGTH) {
            if (tap.getMessage() == null) {
                log.warn("The refusal of tap {} is too long for an alert, and an inline message has no chat to show it "
                    + "in", tap.getId());
            } else {
                shownAsMessage(text, acting, null);
            }
            return Flux.empty();
        }
        var answer = AnswerCallbackQuery.builder()
            .callbackQueryId(tap.getId())
            .text(text.isEmpty() ? null : text)
            .showAlert(text.length() > MAX_TOAST_LENGTH ? Boolean.TRUE : null)
            .build();
        return executed(Mono.just(answer), context);
    }

    /**
     * Replies to a typed message with {@code text} and a close row, deleted after the refusal TTL. A private
     * conversation's reply goes only to its member, who {@code EphemeralSends} replies to itself.
     */
    private void repliedTo(Message typed, String text, CommandContext context) {
        var send = SendMessage.builder()
            .chatId(String.valueOf(typed.getChatId()))
            .businessConnectionId(typed.getBusinessConnectionId())
            .text(text)
            .replyParameters(context.isEphemeral() ? null : ReplyParameters.builder()
                .messageId(typed.getMessageId())
                .allowSendingWithoutReply(true)
                .build())
            .replyMarkup(closeKeyboard())
            .build();
        if (executeResult(send, context) instanceof Message reply && refusalTtl.isPositive()) {
            deletionTimers.schedule(MessageRef.of(reply), refusalTtl);
        }
    }

    /** The refusal's text as its viewer reads it, without markup; the generic error's when a label is missing. */
    private String refusalText(Refusal refusal, CommandContext context) {
        try {
            return labels().resolveLabels(refusal.text(), context.getUser()).plain();
        } catch (RuntimeException unresolved) {
            log.warn("The refusal {} in chat {} cannot be resolved, so the generic error is shown",
                refusal.getMessage(), context.getChatId(), unresolved);
            return labels().errorGeneric(context);
        }
    }

    /** The first refusal in the error's cause chain; a cause that loops back ends the chain. */
    private static Optional<Refusal> refusalIn(Throwable error) {
        var seen = new HashSet<Throwable>();
        for (var current = error; current != null && seen.add(current); current = current.getCause()) {
            if (current instanceof Refusal refusal) {
                return Optional.of(refusal);
            }
        }
        return Optional.empty();
    }

    /**
     * The member's open conversation, about to be replaced by a new one, loses its prompts, but the one the new
     * command was tapped on, which it may edit.
     */
    private void replaceOpen(User member, UpdateWrapper replacing, ChatConversations conversations) {
        var previous = conversations.of(member);
        if (previous.isOpen()) {
            GroupChats.promptDeletes(previous, replacing).forEach(this::executeResult);
        }
    }

    private void end(User member, ChatConversations conversations) {
        deletePrompts(conversations.of(member));
        conversations.remove(member);
    }

    /** Deletes a conversation's prompts one by one, so a refused delete is only logged. */
    private void deletePrompts(ConversationState conversation) {
        GroupChats.promptDeletes(conversation).forEach(this::executeResult);
    }

    /** The prompts of the group conversations still open when the chat's stream ends. */
    private Flux<PartialBotApiMethod<?>> abandoned(ChatConversations conversations) {
        var open = conversations.open().stream().filter(ConversationState::inGroup).toList();
        if (open.isEmpty()) {
            return Flux.empty();
        }
        // the stream may end on the bus's timer thread, where no blocking call belongs
        return Mono.fromRunnable(() -> open.forEach(this::deletePrompts))
            .subscribeOn(Schedulers.boundedElastic())
            .thenMany(Flux.empty());
    }

    /** Answers a group's tap that may not act, claiming the tap's answer. */
    private Mono<DispatchOutcome> refusedTap(UpdateWrapper update, Function<CommandContext, String> text) {
        var tap = update.getUpdate().getCallbackQuery();
        var answer = AnswerCallbackQuery.builder()
            .callbackQueryId(tap.getId())
            .text(text.apply(CommandContext.of(update.getUpdate())))
            .build();
        return executed(Mono.just(answer))
            .collectList()
            .map(results -> new DispatchOutcome(false, results));
    }

    private ConversationState fold(ConversationState context, UpdateWrapper update) {
        if (update.isCommand()) {
            return ConversationState.forCommand(update);
        }
        if (!context.hasCommand()) {
            // Each update outside a command gets its own context, so they never pile up in one.
            return ConversationState.forBareUpdate(update);
        }
        if (update.getDynamicParams().needRefreshContext()) {
            return context.refresh(update);
        }
        return context.addUpdate(update);
    }

    private static boolean isCloseTap(UpdateWrapper update) {
        var callback = update.getUpdate().getCallbackQuery();
        return callback != null && DeletionTimers.CLOSE_DATA.equals(callback.getData());
    }

    /**
     * Closes the message the close button sat on. A readable message is closed only when its keyboard really holds a
     * close button, since a client can send any callback data; an inaccessible one has no keyboard to check.
     */
    private Mono<Void> closeTapped(UpdateWrapper update) {
        return Mono.justOrEmpty(update.getCallbackMessage())
            .flatMap(tapped -> {
                InlineKeyboardMarkup keyboard = tapped instanceof Message message ? message.getReplyMarkup() : null;
                if (tapped instanceof Message && !holdsCloseButton(keyboard)) {
                    log.debug("Ignoring a close request on message {} without a close button", tapped.getMessageId());
                    return Mono.empty();
                }
                return Mono.fromCallable(() -> TappedMessages.refOf(update))
                    .flatMap(Mono::justOrEmpty)
                    .flatMap(ref -> deletionTimers.close(ref, keyboard))
                    .onErrorResume(IllegalArgumentException.class, refused -> {
                        log.warn("Cannot close message {} in chat {}", tapped.getMessageId(), tapped.getChatId(),
                            refused);
                        return Mono.empty();
                    });
            });
    }

    private static boolean holdsCloseButton(InlineKeyboardMarkup keyboard) {
        return keyboard != null && keyboard.getKeyboard().stream().flatMap(List::stream)
            .anyMatch(button -> DeletionTimers.CLOSE_DATA.equals(button.getCallbackData()));
    }

    /** In a group, {@code /order@OtherBot} is meant for another bot: leave it alone. */
    private boolean addressedToThisBot(UpdateWrapper update) {
        var addressee = update.getAddressee();
        if (botUsername == null || addressee.isEmpty() || addressee.get().equalsIgnoreCase(botUsername)) {
            return true;
        }
        log.debug("Ignoring /{} addressed to @{} in chat {}", update.getCommand(), addressee.get(), update.getChatId());
        return false;
    }

    /** {@code continueIn} takes the conversation the chat's next update folds into, when this step changes it. */
    private Flux<PartialBotApiMethod<?>> dispatch(ConversationState context, Consumer<ConversationState> continueIn) {
        if (!context.hasCommand()) {
            return dispatchOutsideCommand(context, continueIn).orElseGet(() -> help(context));
        }
        return dispatchCommand(context);
    }

    private Flux<PartialBotApiMethod<?>> dispatchCommand(ConversationState context) {
        log.debug("Dispatching command '{}' in chat {} (state={})", context.getCommand(), context.getChatId(), context.getState());
        Mono<Boolean> authorized = permitCommands.contains(context.getCommand())
                ? Mono.just(true)
                : authInterceptor.intercept(context);
        return authorized
            .<PartialBotApiMethod<?>>flatMapMany(allowed -> {
                if (!allowed) {
                    log.debug("Auth rejected for command '{}' in chat {} (user={})", context.getCommand(), context.getChatId(), userName(context));
                    return Flux.error(new BotAuthException(context, "User " + userName(context) + " is unauthorized to use bot."));
                }
                var command = commandsFactory.getCommand(context.getCommand());
                return CommandGuards.permits(command, GuardContext.of(context, command.getCommandIdentifier()))
                    .<PartialBotApiMethod<?>>flatMapMany(permitted -> {
                        if (!permitted) {
                            log.debug("Guard denied command '{}' in chat {}", context.getCommand(), context.getChatId());
                            context.close();
                            return Flux.<PartialBotApiMethod<?>>from(guardDeniedHandler.onDenied(context));
                        }
                        return Flux.<PartialBotApiMethod<?>>from(command.process(context));
                    });
            })
            .doOnEach(signal -> {
                if (!signal.isOnNext()) {
                    return;
                }
                var message = signal.get();
                if (message instanceof AnswerCallbackQuery answer && !mayAnswer(signal.getContextView(), answer)) {
                    answeredLate(signal.getContextView(), answer, "command's");
                    return;
                }
                var asking = ContextState.progress.equals(context.getState());
                if (asking) {
                    GroupChats.asPromptOf(message, context);
                }
                var result = executeResult(message, context);
                if (result instanceof Message resultMessage && asking) {
                    context.addQuestionMessage(resultMessage);
                }
            });
    }

    /**
     * Executes a method a step of {@code context} returned. In a private conversation a send to its chat goes only to
     * its member: one that cannot be ephemeral is not sent, nor one Telegram refuses to send privately.
     */
    private Serializable executeResult(PartialBotApiMethod<?> method, CommandContext context) {
        if (context != null && context.isEphemeral() && EphemeralSends.inChatOf(context, method)) {
            if (EphemeralSends.postsPublicly(method)) {
                log.warn("{} cannot be sent only to its member in chat {}, so it is not sent", method.getMethod(),
                    context.getChatId());
                return null;
            }
            if (EphemeralSends.deliverable(method)) {
                return sentPrivately(method, context);
            }
        }
        return executeResult(method);
    }

    /**
     * Sends as a reply only the member sees, or standalone when Telegram refuses that; never publicly. A call Telegram
     * gave no answer to may have landed, so it is not sent again.
     */
    private Serializable sentPrivately(PartialBotApiMethod<?> send, CommandContext context) {
        try {
            if (EphemeralSends.asReply(send, context)) {
                try {
                    return messageExecutor.executeOrThrow(send);
                } catch (TelegramApiRequestException refused) {
                    log.debug("The private reply {} in chat {} was refused ({}); sending it standalone",
                        send.getMethod(), context.getChatId(), refused.getApiResponse());
                    EphemeralSends.asStandalone(send, context);
                }
            }
            return messageExecutor.executeOrThrow(send);
        } catch (TelegramApiRequestException refused) {
            log.warn("{} was not sent only to its member in chat {}: Telegram refused it ({})", send.getMethod(),
                context.getChatId(), refused.getApiResponse());
            return null;
        } catch (TelegramApiException | RuntimeException failed) {
            log.warn("{} could not be sent only to its member in chat {}", send.getMethod(), context.getChatId(),
                failed);
            return null;
        }
    }

    /**
     * Executes a method a command or handler returned. A callback-only reply has no message for {@code execute} to
     * return, so it goes through {@code sendOrThrow}, and a refusal is logged as {@code execute} logs one.
     */
    @SuppressWarnings("unchecked")
    private Serializable executeResult(PartialBotApiMethod<?> method) {
        if (method instanceof CallbackReplyMethod reply && reply.isCallbackOnly()) {
            try {
                messageExecutor.sendOrThrow((PartialBotApiMethod<Message>) method);
            } catch (TelegramApiException | RuntimeException ex) {
                log.error("Cannot send the callback-only reply {}", method.getClass().getSimpleName(), ex);
            }
            return null;
        }
        return messageExecutor.execute(method);
    }

    /** Whether a command's own answer may go out: the tap it answers is claimed for it, unless already answered. */
    private static boolean mayAnswer(ContextView contextView, AnswerCallbackQuery answer) {
        return contextView.<CallbackAnswers.Pending>getOrEmpty(CallbackAnswers.Pending.class)
            .map(pending -> pending.claim(answer))
            .orElse(true);
    }

    /**
     * An answer that lost its tap's claim: shown as a message when the deadline answered the tap, unless late answers
     * are turned off; a second answer to a tap answered in time is dropped.
     */
    private void answeredLate(ContextView contextView, AnswerCallbackQuery answer, String whose) {
        var pending = contextView.<CallbackAnswers.Pending>get(CallbackAnswers.Pending.class);
        if (!pending.answeredAtDeadline()) {
            log.warn("Tap {} was answered already, so the {} second answer is not sent", answer.getCallbackQueryId(),
                whose);
            return;
        }
        var ttl = callbackAnswers.lateAnswerTtl();
        if (!ttl.isPositive()) {
            log.warn("Tap {} was answered at its deadline (sessionbot.telegram.callback-answer-timeout), "
                + "so the {} answer is not sent", answer.getCallbackQueryId(), whose);
            return;
        }
        showLate(answer, pending.update(), ttl);
    }

    /**
     * Shows the text of an answer that came after its tap's deadline as a message with a close button in the tap's
     * chat, outside a private chat to the tapper only: a toast's deletes itself after {@code ttl}, an alert's stays
     * until it is closed.
     */
    private void showLate(AnswerCallbackQuery answer, UpdateWrapper tap, Duration ttl) {
        var tapped = tap.getUpdate().getCallbackQuery().getMessage();
        if (answer.getUrl() != null || tapped == null) {
            log.warn("Tap {} was answered after its deadline (sessionbot.telegram.callback-answer-timeout), and its "
                + "answer cannot be shown as a message", answer.getCallbackQueryId());
            return;
        }
        if (!StringUtils.hasText(answer.getText())) {
            log.debug("Tap {} was answered after its deadline, with nothing to show", answer.getCallbackQueryId());
            return;
        }
        var alert = Boolean.TRUE.equals(answer.getShowAlert());
        if (shownAsMessage(answer.getText(), tap, alert ? null : ttl)) {
            log.debug("Tap {} was answered after its deadline; its answer is shown as a message",
                answer.getCallbackQueryId());
        }
    }

    /**
     * Shows {@code text} as a message with a close row in the tapped message's chat: plainly in a private chat, else
     * only to the tapper. It deletes itself after {@code ttl}, or stays until closed without one. Whether it was sent;
     * a refusal is logged where it is sent.
     */
    private boolean shownAsMessage(String text, UpdateWrapper tap, Duration ttl) {
        var tapped = tap.getUpdate().getCallbackQuery().getMessage();
        var businessConnectionId = tapped instanceof Message tappedMessage
            ? tappedMessage.getBusinessConnectionId()
            : null;
        var send = SendMessage.builder()
            .chatId(String.valueOf(tapped.getChatId()))
            .businessConnectionId(businessConnectionId)
            .text(text)
            .replyMarkup(closeKeyboard())
            .build();
        var shown = tapped.getChat().isUserChat()
            ? executeResult(send)
            : sentPrivately(send, CommandContext.of(tap.getUpdate()));
        if (!(shown instanceof Message message)) {
            return false;
        }
        if (ttl != null) {
            deletionTimers.schedule(MessageRef.of(message), ttl);
        }
        return true;
    }

    private InlineKeyboardMarkup closeKeyboard() {
        return InlineKeyboardMarkup.builder().keyboardRow(new InlineKeyboardRow(InlineKeyboardButton.builder()
            .text(labels().closeButton())
            .callbackData(DeletionTimers.CLOSE_DATA)
            .build())).build();
    }

    private Optional<Flux<PartialBotApiMethod<?>>> dispatchOutsideCommand(ConversationState context,
                                                                         Consumer<ConversationState> continueIn) {
        var update = context.getCommandUpdate();
        var contactDispatch = update.getContact()
            .flatMap(contact -> contactHandlers.stream()
                .filter(handler -> handler.supports(contact))
                .findFirst()
                .map(handler -> dispatchBare(context, "contact " + contact.getUserId(),
                    bareContext -> handler.handle(bareContext, contact))));
        if (contactDispatch.isPresent()) {
            return contactDispatch;
        }
        var documentDispatch = update.getDocument()
            .flatMap(document -> documentHandlers.stream()
                .filter(handler -> handler.supports(document))
                .findFirst()
                .map(handler -> dispatchBare(context, "document '" + document.getFileName() + "'",
                    bareContext -> handler.handle(bareContext, document))));
        if (documentDispatch.isPresent()) {
            return documentDispatch;
        }
        var photoDispatch = update.getPhotos()
            .flatMap(photos -> photoHandlers.stream()
                .filter(handler -> handler.supports(photos))
                .findFirst()
                .map(handler -> dispatchBare(context, "photo", bareContext -> handler.handle(bareContext, photos))));
        if (photoDispatch.isPresent()) {
            return photoDispatch;
        }
        if (update.getUpdate().hasMessage() && messageText(update).isEmpty()) {
            // a location, a sticker, a voice note: an UpdateHandler before /help
            var otherDispatch = updateHandlerFor(update.getUpdate())
                .map(handler -> handler.requiresAuthorization(update.getUpdate())
                    ? dispatchBare(context, UpdateKinds.name(update.getUpdate()),
                        bareContext -> handler.handle(bareContext, update.getUpdate()))
                    : unchecked(context, () -> handler.handle(context, update.getUpdate())));
            if (otherDispatch.isPresent()) {
                return otherDispatch;
            }
        }
        if (!replyHandlers.isEmpty() || !textRouters.isEmpty()) {
            return messageText(update).map(text -> dispatchText(context, text, continueIn));
        }
        return messageText(update)
            .flatMap(text -> textHandlers.stream()
                .filter(handler -> handler.supports(text))
                .findFirst()
                .map(handler -> dispatchBare(context, "text", bareContext -> handler.handle(bareContext, text))));
    }

    /** Reply handlers get the text first, then the text handlers, then the router; an unrouted one shows /help. */
    private Flux<PartialBotApiMethod<?>> dispatchText(ConversationState context, String text,
                                                     Consumer<ConversationState> continueIn) {
        Mono<Flux<PartialBotApiMethod<?>>> unclaimed = Mono.fromSupplier(() -> textHandlers.stream()
            .filter(handler -> handler.supports(text))
            .findFirst()
            .map(handler -> executed(resolved(() -> handler.handle(context, text), context), context))
            .orElseGet(() -> textRouters.isEmpty() ? help(context) : route(context, text, continueIn)));
        return authorizedBare(context, "text",
            () -> claimFrom(0, context, text)
                .map(reply -> executed(Flux.fromIterable(reply.messages()), context))
                .switchIfEmpty(unclaimed)
                .flatMapMany(messages -> messages));
    }

    /** Asks the reply handlers one at a time from {@code index}; the first claim ends the chain. */
    private Mono<Reply> claimFrom(int index, CommandContext context, String text) {
        if (index >= replyHandlers.size()) {
            return Mono.empty();
        }
        return Mono.defer(() -> replyHandlers.get(index).claim(context, text))
            .switchIfEmpty(Mono.defer(() -> claimFrom(index + 1, context, text)));
    }

    /** Runs the command the first router picks as if the sender had typed it; no valid pick shows /help. */
    private Flux<PartialBotApiMethod<?>> route(ConversationState context, String text,
                                              Consumer<ConversationState> continueIn) {
        return Mono.fromRunnable(() -> showTyping(context))
            .then(permittedOptions(context))
            .flatMap(options -> askRouter(context, text, options))
            .map(Optional::of)
            .defaultIfEmpty(Optional.empty())
            .flatMapMany(routed -> routed
                .map(update -> dispatchRouted(update, continueIn))
                .orElseGet(() -> help(context)));
    }

    /** The visible commands the sender's guards permit, described as their menu shows them. */
    private Mono<List<CommandOption>> permittedOptions(ConversationState context) {
        return Flux.fromIterable(commandsFactory.getCommands())
            .filter(Predicate.not(RegisteredCommand::hidden))
            .concatMap(command -> CommandGuards.permits(command, GuardContext.of(context, command.getCommandIdentifier()))
                .filter(Boolean::booleanValue)
                .map(permitted -> new CommandOption(command.getCommandIdentifier(), command.getDescription(context.getUser()))))
            .collectList();
    }

    private Mono<UpdateWrapper> askRouter(ConversationState context, String text, List<CommandOption> options) {
        return Mono.defer(() -> textRouters.getFirst().route(context, text, options))
            .onErrorResume(error -> {
                log.warn("Text router failed in chat {}; showing /help", context.getChatId(), error);
                return Mono.empty();
            })
            .flatMap(route -> Mono.justOrEmpty(routedUpdate(context, route)));
    }

    /** The text as the typed {@code /command argument} the route stands for; empty when it names no command here. */
    private Optional<UpdateWrapper> routedUpdate(ConversationState context, TextRoute route) {
        if (!namesACommand(route.command())) {
            log.debug("Text router chose '{}' in chat {}, which is no command of this bot; showing /help",
                route.command(), context.getChatId());
            return Optional.empty();
        }
        var argument = StringUtils.hasText(route.argument()) ? " " + route.argument() : "";
        return Optional.of(UpdateWrapper.typed(context.getCommandUpdate().getUpdate(),
            CommandConstants.COMMAND_START + route.command() + argument));
    }

    /** A registered command's id, with none of the characters that would make the typed text mean something else. */
    private boolean namesACommand(String command) {
        return StringUtils.hasText(command)
            && command.chars().noneMatch(character -> Character.isWhitespace(character) || RESERVED_IN_COMMAND.indexOf(character) >= 0)
            && commandsFactory.getCommands().stream().anyMatch(registered -> registered.getCommandIdentifier().equals(command));
    }

    /**
     * A routed command goes through the command path like a typed one. Its step never ends the chat's
     * stream, so texts queued behind it are kept; while it waits for input, the next update folds into it.
     */
    private Flux<PartialBotApiMethod<?>> dispatchRouted(UpdateWrapper routedUpdate, Consumer<ConversationState> continueIn) {
        var routed = ConversationState.forCommand(routedUpdate);
        log.debug("Routing text in chat {} to command '{}'", routed.getChatId(), routed.getCommand());
        return dispatchCommand(routed)
            .doOnComplete(() -> {
                if (!ContextState.close.equals(routed.getState())) {
                    continueIn.accept(routed);
                }
            });
    }

    private Flux<PartialBotApiMethod<?>> dispatchBare(ConversationState context, String description,
                                                     Function<CommandContext, Publisher<?>> handling) {
        return authorizedBare(context, description,
            () -> executed(resolved(() -> handling.apply(context), context), context));
    }

    /** Runs {@code step} once the {@link AuthInterceptor} admits the sender; its errors become command errors. */
    private Flux<PartialBotApiMethod<?>> authorizedBare(ConversationState context, String description,
                                                       Supplier<Flux<PartialBotApiMethod<?>>> step) {
        log.debug("Dispatching {} in chat {}", description, context.getChatId());
        return authInterceptor.intercept(context)
            .<PartialBotApiMethod<?>>flatMapMany(authorized -> {
                if (!authorized) {
                    return Flux.error(new BotAuthException(context, "User " + userName(context) + " is unauthorized to use bot."));
                }
                return step.get();
            })
            .onErrorMap(error -> error instanceof BotCommandException || error instanceof BotAuthException
                ? error
                : new BotCommandException(context, error));
    }

    /**
     * A chat's update that is neither a message nor a tap: a membership change goes to every membership handler,
     * anything else to the first {@link UpdateHandler} that supports it. A refused sender's update is dropped quietly.
     */
    private Flux<PartialBotApiMethod<?>> dispatchOther(UpdateWrapper update) {
        var raw = update.getUpdate();
        var context = ConversationState.forBareUpdate(update);
        if (raw.hasMyChatMember() && !membershipHandlers.isEmpty()) {
            var change = BotMembership.of(raw.getMyChatMember());
            return Flux.fromIterable(membershipHandlers)
                .concatMap(handler -> executed(resolved(() -> handler.changed(context, change), context), context)
                    .onErrorResume(error -> {
                        log.warn("{} failed on the bot's membership in chat {}", handler.getClass().getName(),
                            context.getChatId(), error);
                        return Flux.empty();
                    }));
        }
        // a failure must not end the chat's stream: that would throw away the conversation the update stayed out of
        return updateHandlerFor(raw)
            .map(handler -> admittedQuietly(context, raw, handler).onErrorResume(error -> {
                log.warn("{} failed on update {} ({}) in chat {}", handler.getClass().getName(), raw.getUpdateId(),
                    UpdateKinds.name(raw), context.getChatId(), error);
                return Flux.empty();
            }))
            .orElseGet(() -> {
                log.debug("No handler for update {} ({}) in chat {}", raw.getUpdateId(), UpdateKinds.name(raw),
                    context.getChatId());
                return Flux.empty();
            });
    }

    /** Handles once the AuthInterceptor admits the sender, when the handler asks for it; a refusal answers nothing. */
    private Flux<PartialBotApiMethod<?>> admittedQuietly(CommandContext context, Update raw, UpdateHandler handler) {
        var admitted = handler.requiresAuthorization(raw) && context.getUser() != null
            ? authInterceptor.intercept(context)
            : Mono.just(true);
        return admitted.flatMapMany(allowed -> {
            if (!allowed) {
                log.debug("Dropped update {} ({}): the AuthInterceptor refused {}", raw.getUpdateId(),
                    UpdateKinds.name(raw), userName(context));
                return Flux.empty();
            }
            return unchecked(context, () -> handler.handle(context, raw));
        });
    }

    /** A handler's results, executed; its errors become command errors, as the other bare handlers' do. */
    private Flux<PartialBotApiMethod<?>> unchecked(CommandContext context, Supplier<Publisher<?>> handling) {
        return executed(resolved(handling, context), context)
            .onErrorMap(error -> error instanceof BotCommandException ? error
                : new BotCommandException(context, error));
    }

    private Optional<UpdateHandler> updateHandlerFor(Update update) {
        return updateHandlers.stream().filter(handler -> supports(handler, update)).findFirst();
    }

    /** A handler whose {@code supports} throws does not support the update: one bug must not stop the intake or a chat. */
    private static boolean supports(UpdateHandler handler, Update update) {
        try {
            return handler.supports(update);
        } catch (RuntimeException ex) {
            log.warn("{}.supports failed on update {} ({})", handler.getClass().getName(), update.getUpdateId(),
                UpdateKinds.name(update), ex);
            return false;
        }
    }

    private Flux<PartialBotApiMethod<?>> help(ConversationState context) {
        return executed(commandsFactory.getHelpCommand().render(context), context);
    }

    /**
     * A handler's result as the Telegram methods to execute: methods as they are, screens and responses carried out.
     * The handler runs on subscription, and a null result fails like any other handler failure.
     */
    private Flux<PartialBotApiMethod<?>> resolved(Supplier<? extends Publisher<?>> handling, CommandContext context) {
        return Flux.defer(() -> {
            var result = Objects.requireNonNull(handling.get(), "A handler returned null");
            return Flux.from(InvocationResultResolver.of(result, response -> carriedOut(response, context)).resolve())
                .map(method -> (PartialBotApiMethod<?>) method);
        });
    }

    private Publisher<? extends PartialBotApiMethod<?>> carriedOut(Response response, CommandContext context) {
        if (responses == null) {
            return Flux.error(new IllegalStateException("A handler returned a Screen or a Response, but this "
                + "TelegramUpdateHandler has no ResponseExecutor"));
        }
        return responses.execute(response, context);
    }

    private Flux<PartialBotApiMethod<?>> executed(Publisher<? extends PartialBotApiMethod<?>> messages) {
        return executed(messages, null);
    }

    /**
     * Executes each method a step of {@code context} returned; an answer to the tap being handled goes out only if
     * it claims the tap (see dispatchCommand).
     */
    private Flux<PartialBotApiMethod<?>> executed(Publisher<? extends PartialBotApiMethod<?>> messages,
                                                 CommandContext context) {
        return Flux.<PartialBotApiMethod<?>>from(messages).doOnEach(signal -> {
            if (!signal.isOnNext()) {
                return;
            }
            var message = signal.get();
            if (message instanceof AnswerCallbackQuery answer && !mayAnswer(signal.getContextView(), answer)) {
                answeredLate(signal.getContextView(), answer, "handler's");
                return;
            }
            executeResult(message, context);
        });
    }

    private BotLabels labels() {
        return labels != null ? labels : commandsFactory.getHelpCommand().getLabels();
    }

    private static boolean inGroup(Message message) {
        return message.getChat() != null && GroupChats.isGroup(message.getChat().getType());
    }

    /** The "typing" action, which the whole chat sees, so a private conversation shows none. */
    private void showTyping(ConversationState context) {
        if (!context.isEphemeral()) {
            messageExecutor.execute(typing(context));
        }
    }

    private static SendChatAction typing(ConversationState context) {
        return SendChatAction.builder().chatId(context.getChatId()).action(ActionType.TYPING.toString()).build();
    }

    private static String userName(CommandContext context) {
        return context.getUser() != null ? context.getUser().getUserName() : "unknown";
    }

    /** The message text exactly as typed; a callback's data is not "text" and never reaches a handler. */
    private static Optional<String> messageText(UpdateWrapper update) {
        return Optional.ofNullable(update.getUpdate().getMessage())
            .map(Message::getText)
            .filter(StringUtils::hasText);
    }

    /**
     * The results an update's dispatch produced, and whether the chat's stream ends after them: a private chat's
     * does once its conversation closed, after all of that conversation's results (its clean-up included).
     */
    private record DispatchOutcome(boolean endsStream, List<PartialBotApiMethod<?>> results) {
    }

    /** A refusal an error handler answered with, its text resolved for its viewer. */
    private record ShownRefusal(String text) {
    }
}

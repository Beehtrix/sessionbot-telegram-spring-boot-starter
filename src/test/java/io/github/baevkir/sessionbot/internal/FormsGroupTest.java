package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.UpdateWrapper;
import io.github.baevkir.sessionbot.error.BotAuthErrorHandler;
import io.github.baevkir.sessionbot.error.BotCommandErrorHandler;
import io.github.baevkir.sessionbot.error.ErrorHandler;
import io.github.baevkir.sessionbot.fixtures.AdjustableClock;
import io.github.baevkir.sessionbot.fixtures.FixtureCommandConfig;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.botapimethods.BotApiMethod;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendChatAction;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteEphemeralMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditEphemeralMessageText;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.ApiResponse;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ForceReplyKeyboard;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import org.telegram.telegrambots.meta.generics.TelegramClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static io.github.baevkir.sessionbot.fixtures.Fixtures.alice;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.bob;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.groupEphemeralCommandUpdate;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.groupEphemeralReplyUpdate;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.groupEphemeralTapUpdate;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.groupMessageUpdate;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.groupReplyUpdate;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.groupTapUpdate;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.wrap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;

/** A {@code @Form} in a group, where a text prompt is a {@code ForceReply} one, and in a private conversation there. */
class FormsGroupTest {

    private static final String TITLE = "send: Please provide the field 'Title'. [reply]";
    private static final String ASSIGNEE = "send: Please provide the field 'Assignee'. [keyboard]";
    private static final String DUE = "send: Please provide the field 'Due'. (Format: DATE) [keyboard]";

    private final AdjustableClock clock = new AdjustableClock(Instant.parse("2026-12-16T10:00:00Z"));
    private final AtomicInteger nextMessageId = new AtomicInteger(500);
    private final AtomicInteger nextEphemeralId = new AtomicInteger(900);
    private final List<PartialBotApiMethod<?>> calls = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, Integer> sendsByText = new ConcurrentHashMap<>();
    private final Map<String, Integer> refusedSends = new ConcurrentHashMap<>();
    private final Set<PartialBotApiMethod<?>> refusedCalls = Collections.synchronizedSet(
        Collections.newSetFromMap(new IdentityHashMap<>()));
    private AnnotationConfigApplicationContext springContext;
    private TelegramClient telegramClient;

    @BeforeEach
    void setUp() throws Exception {
        springContext = new AnnotationConfigApplicationContext(FixtureCommandConfig.class);
        telegramClient = Mockito.mock(TelegramClient.class);
        Mockito.when(telegramClient.execute(any(BotApiMethod.class))).thenAnswer(invocation -> answer(invocation.getArgument(0)));
    }

    @AfterEach
    void tearDown() {
        springContext.close();
    }

    @Test
    void aTextFieldsValueIsSentAnewAndItsPromptDeleted() {
        assertThat(run(wrap(groupMessageUpdate(1, 100, alice(), "/task")),
            wrap(groupReplyUpdate(2, 101, alice(), "Buy milk", 500))))
            .containsExactly(TITLE, ASSIGNEE, DUE, "send: Title: Buy milk | Change=#at:0", "delete 500",
                "delete 501", "delete 502", "delete 503");
    }

    @Test
    void aChangeTapOnASentValueContinuesTheConversation() {
        assertThat(run(wrap(groupMessageUpdate(1, 100, alice(), "/task")),
            wrap(groupReplyUpdate(2, 101, alice(), "Buy milk", 500)),
            wrap(groupTapUpdate(3, 503, alice(), "#at:0"))))
            .containsExactly(TITLE, ASSIGNEE, DUE, "send: Title: Buy milk | Change=#at:0", "delete 500",
                TITLE, "delete 503", "delete 501", "delete 502", "delete 504");
    }

    @Test
    void aRefusedValueSendIsSentAgainNotEdited() {
        refuse("Title: Buy milk", 1);

        assertThat(run(wrap(groupMessageUpdate(1, 100, alice(), "/task")),
            wrap(groupReplyUpdate(2, 101, alice(), "Buy milk", 500)),
            wrap(groupTapUpdate(3, 501, alice(), "dad"))))
            .containsExactly(TITLE, ASSIGNEE, DUE, "send: Title: Buy milk | Change=#at:0 [refused]",
                "send: Title: Buy milk | Change=#at:0", "delete 500", "edit 501: Assignee: Dad | Change=#at:1",
                "delete 501", "delete 502", "delete 503");
    }

    @Test
    void aRefusedPromptAfterChangeIsSentAgain() {
        refuse("Please provide the field 'Title'.", 2);

        assertThat(run(wrap(groupMessageUpdate(1, 100, alice(), "/task")),
            wrap(groupReplyUpdate(2, 101, alice(), "Buy milk", 500)),
            wrap(groupTapUpdate(3, 503, alice(), "#at:0")),
            wrap(groupTapUpdate(4, 501, alice(), "dad"))))
            .containsExactly(TITLE, ASSIGNEE, DUE, "send: Title: Buy milk | Change=#at:0", "delete 500",
                TITLE + " [refused]", TITLE, "delete 503", "edit 501: Assignee: Dad | Change=#at:1",
                "delete 501", "delete 502", "delete 504");
    }

    @Test
    void aFieldWithButtonsIsEditedIntoItsValue() {
        assertThat(run(wrap(groupMessageUpdate(1, 100, alice(), "/task")),
            wrap(groupTapUpdate(2, 501, alice(), "dad"))))
            .containsExactly(TITLE, ASSIGNEE, DUE, "edit 501: Assignee: Dad | Change=#at:1",
                "delete 500", "delete 501", "delete 502");
    }

    @Test
    void aTapOnAnotherMembersFormIsNotTheirs() {
        assertThat(run(wrap(groupMessageUpdate(1, 100, alice(), "/task")),
            wrap(groupTapUpdate(2, 501, bob(), "dad"))))
            .containsExactly(TITLE, ASSIGNEE, DUE, "toast: This question is for another member",
                "delete 500", "delete 501", "delete 502");
    }

    @Test
    void aPrivateFormAsksEachFieldPrivately() {
        assertThat(run(wrap(groupEphemeralCommandUpdate(1, 7001, alice(), "/task")),
            wrap(groupEphemeralTapUpdate(2, 901, alice(), "dad")),
            wrap(groupEphemeralReplyUpdate(3, 7002, alice(), "Buy milk", 900))))
            .containsExactly(TITLE + " [to 7]", ASSIGNEE + " [to 7]", DUE + " [to 7]",
                "edit ephemeral 901: Assignee: Dad | Change=#at:1",
                "send: Title: Buy milk | Change=#at:0 [to 7]", "delete ephemeral 900",
                "delete ephemeral 901", "delete ephemeral 902", "delete ephemeral 903");
    }

    /**
     * Runs the updates as the group's stream and describes the calls Telegram got, but typing and silent tap answers;
     * the stream then ends, which deletes the open conversation's prompts.
     */
    private List<String> run(UpdateWrapper... updates) {
        handler().handleUpdates(Flux.just(updates)).collectList().block(Duration.ofSeconds(5));
        synchronized (calls) {
            return calls.stream()
                .map(call -> Optional.ofNullable(describe(call))
                    .map(described -> refusedCalls.contains(call) ? described + " [refused]" : described)
                    .orElse(null))
                .filter(Objects::nonNull)
                .toList();
        }
    }

    private TelegramUpdateHandler handler() {
        var labels = Fixtures.labels(Locale.ENGLISH);
        List<RegisteredCommand> commands = List.of(new DispatcherBotCommand(new FormsTest.TaskCommand(), springContext));
        var commandsFactory = new CommandsFactory(new HelpCommand(commands, labels), commands);
        commandsFactory.start();
        var errorHandlerFactory = new ErrorHandlerFactory(List.<ErrorHandler<?>>of(
            new BotCommandErrorHandler(labels), new BotAuthErrorHandler(labels)));
        errorHandlerFactory.init();
        var executor = new TelegramClientMessageExecutor(telegramClient, errorHandlerFactory);
        return new TelegramUpdateHandler(commandsFactory, context -> Mono.just(true), executor,
            List.of(), List.of(), List.of(), List.of(), List.of(),
            new HelpGuardDeniedHandler(commandsFactory.getHelpCommand()), Fixtures.BOT_USERNAME, List.of(), List.of(),
            new DeletionTimers(new ExecutorMessageSender(executor), Schedulers.parallel()),
            new CallbackAnswers(executor, Duration.ofSeconds(3), Schedulers.parallel()),
            List.of(), List.of(), labels, Duration.ofMinutes(30), clock);
    }

    /** Telegram refuses the {@code occurrence}-th send of {@code text}, as when the group's rate limit is reached. */
    private void refuse(String text, int occurrence) {
        refusedSends.put(text, occurrence);
    }

    /**
     * Telegram's answer: a sent or edited message carrying its inline keyboard, {@code true} for anything else, or the
     * refusal of a send {@link #refuse} names.
     */
    private Serializable answer(BotApiMethod<?> method) throws TelegramApiRequestException {
        calls.add(method);
        if (method instanceof SendMessage send) {
            var occurrence = sendsByText.merge(send.getText(), 1, Integer::sum);
            if (occurrence.equals(refusedSends.get(send.getText()))) {
                refusedCalls.add(send);
                throw new TelegramApiRequestException("Error executing", ApiResponse.builder()
                    .ok(false).errorCode(429).errorDescription("Too Many Requests: retry after 5").build());
            }
            var parameters = send.getEphemeralMessageParameters();
            var message = parameters == null
                ? Fixtures.groupMessage(nextMessageId.getAndIncrement(), Fixtures.bot(), send.getText())
                : Fixtures.groupEphemeralMessage(nextEphemeralId.getAndIncrement(), Fixtures.bot(),
                    Fixtures.user(parameters.getReceiverUserId(), "member"), send.getText());
            if (send.getReplyMarkup() instanceof InlineKeyboardMarkup keyboard) {
                message.setReplyMarkup(keyboard);
            }
            return message;
        }
        if (method instanceof EditMessageText edit) {
            var message = Fixtures.groupMessage(edit.getMessageId(), Fixtures.bot(), edit.getText());
            message.setReplyMarkup(edit.getReplyMarkup());
            return message;
        }
        return Boolean.TRUE;
    }

    private static String describe(PartialBotApiMethod<?> call) {
        return switch (call) {
            case SendMessage send -> "send: " + send.getText().replaceAll("Format: \\d{4}-\\d{2}-\\d{2}", "Format: DATE")
                + markup(send) + (send.getEphemeralMessageParameters() == null ? ""
                    : " [to " + send.getEphemeralMessageParameters().getReceiverUserId() + "]");
            case EditMessageText edit -> "edit " + edit.getMessageId() + ": " + edit.getText() + buttons(edit.getReplyMarkup());
            case EditEphemeralMessageText edit -> "edit ephemeral " + edit.getEphemeralMessageId() + ": " + edit.getText()
                + buttons(edit.getReplyMarkup());
            case DeleteMessage delete -> "delete " + delete.getMessageId();
            case DeleteEphemeralMessage delete -> "delete ephemeral " + delete.getEphemeralMessageId();
            case AnswerCallbackQuery answer -> answer.getText() == null ? null : "toast: " + answer.getText();
            case SendChatAction ignored -> null;
            default -> call.getClass().getSimpleName();
        };
    }

    /** A {@code ForceReply} as {@code [reply]}, a lone button as its text and data, a bigger keyboard as {@code [keyboard]}. */
    private static String markup(SendMessage send) {
        return switch (send.getReplyMarkup()) {
            case ForceReplyKeyboard ignored -> " [reply]";
            case InlineKeyboardMarkup keyboard when keyboard.getKeyboard().stream().mapToInt(List::size).sum() == 1 ->
                buttons(keyboard);
            case InlineKeyboardMarkup ignored -> " [keyboard]";
            case null, default -> "";
        };
    }

    private static String buttons(InlineKeyboardMarkup keyboard) {
        if (keyboard == null) {
            return "";
        }
        return " | " + keyboard.getKeyboard().stream()
            .flatMap(List::stream)
            .map(button -> button.getText() + "=" + button.getCallbackData())
            .collect(Collectors.joining(", "));
    }
}

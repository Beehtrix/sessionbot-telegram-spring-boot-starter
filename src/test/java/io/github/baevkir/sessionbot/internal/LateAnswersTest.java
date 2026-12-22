package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.AuthInterceptor;
import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.MessageExecutor;
import io.github.baevkir.sessionbot.MessageRef;
import io.github.baevkir.sessionbot.UpdateWrapper;
import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.error.BotAuthErrorHandler;
import io.github.baevkir.sessionbot.error.BotCommandErrorHandler;
import io.github.baevkir.sessionbot.error.ErrorHandler;
import io.github.baevkir.sessionbot.fixtures.FixtureCommandConfig;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.handler.UpdateHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;
import org.reactivestreams.Publisher;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.botapimethods.BotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.ApiResponse;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import org.telegram.telegrambots.meta.generics.TelegramClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@SuppressWarnings("removal")
@ExtendWith(OutputCaptureExtension.class)
class LateAnswersTest {

    private static final AuthInterceptor ALLOW = context -> Mono.just(true);

    private final AtomicInteger nextMessageId = new AtomicInteger(500);
    private final AtomicInteger nextEphemeralId = new AtomicInteger(900);
    /** Every message Telegram was asked to send, refused ones included. */
    private final List<SendMessage> sends = new CopyOnWriteArrayList<>();
    /** Every tap answer Telegram got. */
    private final List<AnswerCallbackQuery> answers = new CopyOnWriteArrayList<>();
    private final List<Message> sent = new CopyOnWriteArrayList<>();
    private Predicate<SendMessage> refused = send -> false;
    private AnnotationConfigApplicationContext springContext;
    private MessageExecutor executor;
    private DeletionTimers timers;
    private CommandsFactory commandsFactory;

    @BeforeEach
    void setUp() throws Exception {
        springContext = new AnnotationConfigApplicationContext();
        springContext.register(FixtureCommandConfig.class);
        springContext.registerBean(LateCommand.class, LateCommand::new);
        springContext.refresh();
        List<RegisteredCommand> commands =
            List.of(new DispatcherBotCommand(springContext.getBean(LateCommand.class), springContext));
        commandsFactory = new CommandsFactory(new HelpCommand(commands, Fixtures.labels(Locale.ENGLISH)), commands);
        commandsFactory.start();
        var errorHandlers = new ErrorHandlerFactory(List.<ErrorHandler<?>>of(
            new BotCommandErrorHandler(Fixtures.labels(Locale.ENGLISH)),
            new BotAuthErrorHandler(Fixtures.labels(Locale.ENGLISH))));
        errorHandlers.init();
        var telegramClient = Mockito.mock(TelegramClient.class);
        Mockito.when(telegramClient.execute(any(BotApiMethod.class))).thenAnswer(invocation -> {
            if (invocation.getArgument(0) instanceof AnswerCallbackQuery answer) {
                answers.add(answer);
                return Boolean.TRUE;
            }
            if (!(invocation.getArgument(0) instanceof SendMessage send)) {
                return Boolean.TRUE;
            }
            sends.add(send);
            if (refused.test(send)) {
                throw new TelegramApiRequestException("Error executing", ApiResponse.builder()
                    .ok(false).errorCode(400).errorDescription("Bad Request: BOT_NOT_ADMIN").build());
            }
            var parameters = send.getEphemeralMessageParameters();
            var message = parameters != null
                ? Fixtures.groupEphemeralMessage(nextEphemeralId.getAndIncrement(), Fixtures.bot(),
                    Fixtures.user(parameters.getReceiverUserId(), "member"), send.getText())
                : Fixtures.message(Long.parseLong(send.getChatId()), nextMessageId.getAndIncrement(), send.getText());
            sent.add(message);
            return message;
        });
        executor = new TelegramClientMessageExecutor(telegramClient, errorHandlers);
        timers = Mockito.spy(new DeletionTimers(new ExecutorMessageSender(executor), Schedulers.parallel()));
    }

    @AfterEach
    void tearDown() {
        timers.shutdown();
        springContext.close();
    }

    @Test
    void aLateToastIsShownAsAMessageThatDeletesItself() {
        run(handler(Duration.ZERO, Duration.ofMinutes(1), List.of()), "/late?toast");

        assertThat(sends).singleElement().satisfies(send -> {
            assertThat(send.getChatId()).isEqualTo(String.valueOf(Fixtures.CHAT_ID));
            assertThat(send.getText()).isEqualTo("Saved");
            assertThat(send.getParseMode()).isNull();
            var keyboard = (InlineKeyboardMarkup) send.getReplyMarkup();
            assertThat(keyboard.getKeyboard()).singleElement()
                .satisfies(row -> assertThat(row).singleElement()
                    .satisfies(button -> assertThat(button.getCallbackData()).isEqualTo(DeletionTimers.CLOSE_DATA)));
        });
        verify(timers).schedule(MessageRef.of(sent.getFirst()), Duration.ofMinutes(1));
    }

    @Test
    void aLateAlertStaysUntilClosed() {
        run(handler(Duration.ZERO, Duration.ofMinutes(1), List.of()), "/late?alert");

        assertThat(sends).extracting(SendMessage::getText).containsExactly("Careful");
        verify(timers, never()).schedule(any(), any());
    }

    @Test
    void aLateAnswerWithoutTextShowsNothing() {
        run(handler(Duration.ZERO, Duration.ofMinutes(1), List.of()), "/late?empty");

        assertThat(sends).isEmpty();
    }

    @Test
    void aLateUrlAnswerIsDropped() {
        run(handler(Duration.ZERO, Duration.ofMinutes(1), List.of()), "/late?url");

        assertThat(sends).isEmpty();
    }

    @Test
    void aLateUrlAnswerWithoutTextIsDroppedWithAWarning(CapturedOutput output) {
        run(handler(Duration.ZERO, Duration.ofMinutes(1), List.of()), "/late?game");

        assertThat(sends).isEmpty();
        assertThat(output.getAll().lines())
            .anyMatch(line -> line.contains("WARN") && line.contains("cannot be shown as a message"));
    }

    @Test
    void aSecondAnswerInTimeIsNotShownAsAMessage() {
        run(handler(Duration.ofSeconds(30), Duration.ofMinutes(1), List.of()), "/late?twice");

        assertThat(answers).extracting(AnswerCallbackQuery::getText).containsExactly("First");
        assertThat(sends).isEmpty();
    }

    @Test
    void aLateToastInABusinessChatKeepsItsConnection() {
        var tap = Fixtures.callbackUpdate(1, Fixtures.CHAT_ID, 100, "/late?toast");
        tap.getCallbackQuery().setMessage(Fixtures.businessMessage(Fixtures.CHAT_ID, 100, "biz-1"));

        handler(Duration.ZERO, Duration.ofMinutes(1), List.of()).handleUpdates(Flux.just(Fixtures.wrap(tap)))
            .collectList().block(Duration.ofSeconds(5));

        assertThat(sends).singleElement()
            .satisfies(send -> assertThat(send.getBusinessConnectionId()).isEqualTo("biz-1"));
    }

    @Test
    void aZeroTtlKeepsTheLateAnswerDropped() {
        run(handler(Duration.ZERO, Duration.ZERO, List.of()), "/late?toast");

        assertThat(sends).isEmpty();
    }

    @Test
    void anAnswerInTimeIsNotShownAsAMessage() {
        run(handler(Duration.ofSeconds(30), Duration.ofMinutes(1), List.of()), "/late?toast");

        assertThat(answers).extracting(AnswerCallbackQuery::getText).containsExactly("Saved");
        assertThat(sends).isEmpty();
    }

    @Test
    void aLateAnswerToAnInlineTapIsDropped() {
        UpdateHandler taps = new UpdateHandler() {
            @Override
            public boolean supports(Update update) {
                return update.hasCallbackQuery();
            }

            @Override
            public Publisher<?> handle(CommandContext context, Update update) {
                return Mono.delay(Duration.ofMillis(300)).thenReturn(AnswerCallbackQuery.builder()
                    .callbackQueryId(update.getCallbackQuery().getId()).text("Saved").build());
            }
        };

        StepVerifier.create(handler(Duration.ZERO, Duration.ofMinutes(1), List.of(taps))
                .handleFree(Fixtures.wrap(Fixtures.inlineTapUpdate(1, "inline-1", "x"))))
            .thenConsumeWhile(result -> true)
            .verifyComplete();
        assertThat(sends).isEmpty();
    }

    @Test
    void aLateToastInAGroupGoesOnlyToTheTapper() {
        runInGroup(handler(Duration.ZERO, Duration.ofMinutes(1), List.of()));

        assertThat(sends).singleElement().satisfies(send -> {
            assertThat(send.getEphemeralMessageParameters().getReceiverUserId()).isEqualTo(Fixtures.alice().getId());
            assertThat(send.getEphemeralMessageParameters().getCallbackQueryId()).isEqualTo("cb-1");
        });
        assertThat(MessageRef.of(sent.getFirst())).isInstanceOf(MessageRef.Ephemeral.class);
        verify(timers).schedule(MessageRef.of(sent.getFirst()), Duration.ofMinutes(1));
    }

    @Test
    void aLateToastInAPrivateGroupConversationGoesToTheTapper() {
        var tap = Fixtures.groupEphemeralTapUpdate(1, 7001, Fixtures.alice(), "/late?toast");

        handler(Duration.ZERO, Duration.ofMinutes(1), List.of()).handleUpdates(Flux.just(Fixtures.wrap(tap)))
            .collectList().block(Duration.ofSeconds(5));

        assertThat(sends).singleElement().satisfies(send -> {
            assertThat(send.getEphemeralMessageParameters().getReceiverUserId()).isEqualTo(Fixtures.alice().getId());
            assertThat(send.getEphemeralMessageParameters().getCallbackQueryId()).isEqualTo("cb-1");
        });
    }

    @Test
    void aRefusedPrivateReplyIsSentStandalone() {
        refused = send -> send.getEphemeralMessageParameters() != null
            && send.getEphemeralMessageParameters().getCallbackQueryId() != null;

        runInGroup(handler(Duration.ZERO, Duration.ofMinutes(1), List.of()));

        assertThat(sends).hasSize(2).last().satisfies(send -> {
            assertThat(send.getEphemeralMessageParameters().getReceiverUserId()).isEqualTo(Fixtures.alice().getId());
            assertThat(send.getEphemeralMessageParameters().getCallbackQueryId()).isNull();
        });
    }

    @Test
    void aLateToastTelegramRefusesIsDroppedQuietly() {
        refused = send -> send.getEphemeralMessageParameters() != null;

        StepVerifier.create(handler(Duration.ZERO, Duration.ofMinutes(1), List.of()).handleUpdates(groupTap()))
            .thenConsumeWhile(result -> true)
            .verifyComplete();
        assertThat(sends).isNotEmpty()
            .allSatisfy(send -> assertThat(send.getEphemeralMessageParameters()).isNotNull());
    }

    private TelegramUpdateHandler handler(Duration answerTimeout, Duration lateAnswerTtl,
                                          List<UpdateHandler> updateHandlers) {
        return new TelegramUpdateHandler(commandsFactory, ALLOW, executor,
            List.of(), List.of(), List.of(), List.of(), List.of(),
            new HelpGuardDeniedHandler(commandsFactory.getHelpCommand()), Fixtures.BOT_USERNAME, List.of(), List.of(),
            timers, new CallbackAnswers(executor, answerTimeout, lateAnswerTtl, Schedulers.parallel()),
            updateHandlers, List.of(), Fixtures.labels(Locale.ENGLISH), Duration.ofMinutes(30), Clock.systemUTC());
    }

    private static void run(TelegramUpdateHandler handler, String wire) {
        handler.handleUpdates(Flux.just(Fixtures.buttonCommandWrapper(wire))).collectList()
            .block(Duration.ofSeconds(5));
    }

    /** Alice's tap on {@code /late?toast} in the group; a group's stream ends with its updates. */
    private static void runInGroup(TelegramUpdateHandler handler) {
        handler.handleUpdates(groupTap()).collectList().block(Duration.ofSeconds(5));
    }

    private static Flux<UpdateWrapper> groupTap() {
        return Flux.just(Fixtures.wrap(Fixtures.groupTapUpdate(1, 300, Fixtures.alice(), "/late?toast")));
    }

    @BotCommand(value = "late", hidden = true)
    public static class LateCommand {

        @CommandMethod(arguments = "toast")
        public Mono<AnswerCallbackQuery> toast(CommandContext context) {
            return late(answer(context).text("Saved"));
        }

        @CommandMethod(arguments = "alert")
        public Mono<AnswerCallbackQuery> alert(CommandContext context) {
            return late(answer(context).text("Careful").showAlert(true));
        }

        @CommandMethod(arguments = "empty")
        public Mono<AnswerCallbackQuery> empty(CommandContext context) {
            return late(answer(context));
        }

        @CommandMethod(arguments = "game")
        public Mono<AnswerCallbackQuery> game(CommandContext context) {
            return late(answer(context).url("https://example.org/game"));
        }

        @CommandMethod(arguments = "twice")
        public Flux<AnswerCallbackQuery> twice(CommandContext context) {
            return Flux.just(answer(context).text("First").build(), answer(context).text("Second").build());
        }

        @CommandMethod(arguments = "url")
        public Mono<AnswerCallbackQuery> url(CommandContext context) {
            return late(answer(context).text("Play").url("https://example.org/game"));
        }

        private static AnswerCallbackQuery.AnswerCallbackQueryBuilder<?, ?> answer(CommandContext context) {
            var tap = context.getCurrentUpdate().orElse(context.getCommandUpdate());
            return AnswerCallbackQuery.builder().callbackQueryId(tap.getUpdate().getCallbackQuery().getId());
        }

        private static Mono<AnswerCallbackQuery> late(AnswerCallbackQuery.AnswerCallbackQueryBuilder<?, ?> answer) {
            return Mono.delay(Duration.ofMillis(300)).thenReturn(answer.build());
        }
    }
}

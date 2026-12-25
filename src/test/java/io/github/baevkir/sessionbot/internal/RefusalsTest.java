package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.AuthInterceptor;
import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.MessageExecutor;
import io.github.baevkir.sessionbot.MessageRef;
import io.github.baevkir.sessionbot.UpdateWrapper;
import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.error.BotAuthErrorHandler;
import io.github.baevkir.sessionbot.error.BotCommandErrorHandler;
import io.github.baevkir.sessionbot.error.ErrorHandler;
import io.github.baevkir.sessionbot.error.Refusal;
import io.github.baevkir.sessionbot.fixtures.FixtureCommandConfig;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.handler.TextHandler;
import io.github.baevkir.sessionbot.handler.UpdateHandler;
import io.github.baevkir.sessionbot.screen.Response;
import io.github.baevkir.sessionbot.screen.Screen;
import io.github.baevkir.sessionbot.text.Text;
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
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.generics.TelegramClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** A refusal shown where the person looks, and a failure answered in its conversation. */
@SuppressWarnings("removal")
@ExtendWith(OutputCaptureExtension.class)
class RefusalsTest {

    private static final AuthInterceptor ALLOW = context -> Mono.just(true);
    private static final String ADULTS_ONLY = "Only an adult of this family can be a parent.";

    private final AtomicInteger nextMessageId = new AtomicInteger(500);
    /** Every message Telegram was asked to send. */
    private final List<SendMessage> sends = new CopyOnWriteArrayList<>();
    /** Every tap answer Telegram got. */
    private final List<AnswerCallbackQuery> answers = new CopyOnWriteArrayList<>();
    /** Every other call Telegram got. */
    private final List<BotApiMethod<?>> calls = new CopyOnWriteArrayList<>();
    private final List<Message> sent = new CopyOnWriteArrayList<>();
    private AnnotationConfigApplicationContext springContext;
    private MessageExecutor executor;
    private DeletionTimers timers;
    private CommandsFactory commandsFactory;
    private ErrorHandlerFactory errorHandlers;
    private ResponseExecutor responses;

    @BeforeEach
    void setUp() throws Exception {
        springContext = new AnnotationConfigApplicationContext();
        springContext.register(FixtureCommandConfig.class);
        springContext.registerBean(RefusingCommand.class, RefusingCommand::new);
        springContext.refresh();
        List<RegisteredCommand> commands =
            List.of(new DispatcherBotCommand(springContext.getBean(RefusingCommand.class), springContext));
        var labels = Fixtures.labels(Locale.ENGLISH);
        commandsFactory = new CommandsFactory(new HelpCommand(commands, labels), commands);
        commandsFactory.start();
        errorHandlers = new ErrorHandlerFactory(List.<ErrorHandler<?>>of(
            new BotCommandErrorHandler(labels), new BotAuthErrorHandler(labels), new MappedHandler(),
            new GoneHandler(), new BrokenAnswerHandler()));
        errorHandlers.init();
        var telegramClient = Mockito.mock(TelegramClient.class);
        Mockito.when(telegramClient.execute(any(BotApiMethod.class))).thenAnswer(invocation -> {
            if (invocation.getArgument(0) instanceof AnswerCallbackQuery answer) {
                answers.add(answer);
                return Boolean.TRUE;
            }
            if (!(invocation.getArgument(0) instanceof SendMessage send)) {
                calls.add(invocation.getArgument(0));
                return Boolean.TRUE;
            }
            sends.add(send);
            var message = Fixtures.message(Long.parseLong(send.getChatId()), nextMessageId.getAndIncrement(),
                send.getText());
            sent.add(message);
            return message;
        });
        executor = new TelegramClientMessageExecutor(telegramClient, errorHandlers);
        var sender = new ExecutorMessageSender(executor);
        timers = Mockito.spy(new DeletionTimers(sender, Schedulers.parallel()));
        var renderer = new ScreenRenderer(labels, type -> true);
        responses = new ResponseExecutor(renderer, new MessageScreenSender(sender, renderer), sender, labels);
    }

    @AfterEach
    void tearDown() {
        timers.shutdown();
        springContext.close();
    }

    @Test
    void aShortRefusalOnATapIsAToast() {
        run(handler(), tap("/deny?briefly"));

        assertThat(answers).singleElement().satisfies(answer -> {
            assertThat(answer.getText()).isEqualTo("No");
            assertThat(answer.getShowAlert()).isNotEqualTo(Boolean.TRUE);
        });
        assertThat(sends).isEmpty();
    }

    @Test
    void aLongerRefusalOnATapIsAnAlert() {
        run(handler(), tap("/deny?alert"));

        assertThat(answers).singleElement().satisfies(answer -> {
            assertThat(answer.getText()).isEqualTo(ADULTS_ONLY);
            assertThat(answer.getShowAlert()).isTrue();
        });
    }

    @Test
    void aRefusalOverTwoHundredUnitsIsAMessageThatStays() {
        run(handler(), tap("/deny?huge"));

        assertThat(sends).singleElement().satisfies(send -> {
            assertThat(send.getText()).isEqualTo("x".repeat(201));
            var keyboard = (InlineKeyboardMarkup) send.getReplyMarkup();
            assertThat(keyboard.getKeyboard()).singleElement()
                .satisfies(row -> assertThat(row).singleElement()
                    .satisfies(button -> assertThat(button.getCallbackData()).isEqualTo(DeletionTimers.CLOSE_DATA)));
        });
        verify(timers, never()).schedule(any(), any());
        assertThat(answers).singleElement().satisfies(answer -> assertThat(answer.getText()).isNull());
    }

    @Test
    void aLabelRefusalIsResolvedInTheViewersLanguage() {
        run(handler(), tap("/deny?label"));

        assertThat(answers).singleElement().satisfies(answer -> assertThat(answer.getText())
            .isEqualTo(Fixtures.labels(Locale.ENGLISH).staleAction(Fixtures.contextFor("/deny"))));
    }

    @Test
    void aRefusalIsLoggedAtInfoWithoutAStackTrace(CapturedOutput output) {
        run(handler(), tap("/deny?briefly"));

        assertThat(output.getAll().lines()).anyMatch(line -> line.contains("INFO") && line.contains("No"));
        assertThat(output.getAll().lines()).noneMatch(line -> line.contains("WARN"));
        assertThat(output.getAll().lines()).noneMatch(line -> line.startsWith("\tat "));
    }

    @Test
    void anErrorHandlerMayAnswerWithARefusal() {
        run(handler(), tap("/deny?mapped"));

        assertThat(answers).extracting(AnswerCallbackQuery::getText).containsExactly("Mapped");
    }

    @Test
    void anErrorHandlerMayAnswerWithAResponse() {
        run(handler(), tap("/deny?gone"));

        assertThat(answers).singleElement().satisfies(answer -> {
            assertThat(answer.getText()).isEqualTo("Gone");
            assertThat(answer.getShowAlert()).isTrue();
        });
    }

    @Test
    void aRefusalAfterTheDeadlineIsShownAsAMessage() {
        run(handler(Duration.ZERO), tap("/deny?slow"));

        assertThat(sends).extracting(SendMessage::getText).containsExactly("No");
        verify(timers).schedule(MessageRef.of(sent.getFirst()), Duration.ofMinutes(1));
    }

    @Test
    void aRefusalKeepsTheTappedCard() {
        run(handler(), tap("/deny?briefly"));

        assertThat(calls).noneMatch(DeleteMessage.class::isInstance);
    }

    @Test
    void aRefusalInAPrivateChatDeletesTheConversationsPrompts() {
        run(handler(), typed(1, 10, "/deny ask"), typed(2, 11, "Bob"));

        var prompt = sent.getFirst().getMessageId();
        assertThat(calls).filteredOn(DeleteMessage.class::isInstance).map(DeleteMessage.class::cast)
            .extracting(DeleteMessage::getMessageId).containsExactly(prompt);
    }

    @Test
    void anyOtherFailureInAPrivateChatKeepsItsPrompts() {
        run(handler(), typed(1, 10, "/deny ask"), typed(2, 11, "crash"));

        assertThat(sends).extracting(SendMessage::getText)
            .contains(Fixtures.labels(Locale.ENGLISH).errorGeneric(Fixtures.contextFor("/deny")));
        assertThat(calls).noneMatch(DeleteMessage.class::isInstance);
    }

    @Test
    void aPrivateChatsFailureEndsItsStreamWithoutAnError() {
        StepVerifier.create(handler().handleUpdates(Flux.just(tap("/deny?mapped")), errorHandlers::handle))
            .thenConsumeWhile(any -> true)
            .verifyComplete();
    }

    @Test
    void aRefusalOnAGroupTapAnswersTheTapper() {
        run(handler(), Fixtures.wrap(Fixtures.groupTapUpdate(1, 777, Fixtures.alice(), "/deny?briefly")));

        assertThat(answers).extracting(AnswerCallbackQuery::getText).containsExactly("No");
    }

    @Test
    void aRefusalOfATypedCommandIsAReplyThatDeletesItself() {
        run(handler(), typed(1, 10, "/deny briefly"));

        assertThat(sends).singleElement().satisfies(send -> {
            assertThat(send.getChatId()).isEqualTo(String.valueOf(Fixtures.CHAT_ID));
            assertThat(send.getText()).isEqualTo("No");
            assertThat(send.getReplyParameters().getMessageId()).isEqualTo(10);
            assertThat(send.getReplyParameters().getAllowSendingWithoutReply()).isTrue();
            var keyboard = (InlineKeyboardMarkup) send.getReplyMarkup();
            assertThat(keyboard.getKeyboard()).singleElement()
                .satisfies(row -> assertThat(row).singleElement()
                    .satisfies(button -> assertThat(button.getCallbackData()).isEqualTo(DeletionTimers.CLOSE_DATA)));
        });
        verify(timers).schedule(MessageRef.of(sent.getFirst()), Duration.ofMinutes(1));
    }

    @Test
    void aZeroRefusalTtlKeepsTheReply() {
        run(handler(Duration.ofSeconds(30), Duration.ZERO, List.of()), typed(1, 10, "/deny briefly"));

        assertThat(sends).extracting(SendMessage::getText).containsExactly("No");
        verify(timers, never()).schedule(any(), any());
    }

    @Test
    void aRefusalInAPrivateGroupConversationGoesOnlyToTheMember() {
        run(handler(), Fixtures.wrap(Fixtures.groupEphemeralCommandUpdate(1, 7001, Fixtures.alice(), "/deny briefly")));

        assertThat(sends).singleElement().satisfies(send -> {
            assertThat(send.getText()).isEqualTo("No");
            assertThat(send.getEphemeralMessageParameters().getReceiverUserId()).isEqualTo(Fixtures.alice().getId());
            assertThat(send.getReplyParameters().getEphemeralMessageId()).isEqualTo(7001);
            assertThat(send.getReplyParameters().getMessageId()).isNull();
        });
    }

    @Test
    void aTextHandlersRefusalIsAReply() {
        TextHandler notNow = (context, text) -> Mono.error(new Refusal("Not now"));

        run(handler(Duration.ofSeconds(30), Duration.ofMinutes(1), List.of(notNow)), typed(1, 12, "hello"));

        assertThat(sends).singleElement().satisfies(send -> {
            assertThat(send.getText()).isEqualTo("Not now");
            assertThat(send.getReplyParameters().getMessageId()).isEqualTo(12);
        });
    }

    @Test
    void anEmptyRefusalShowsNothing() {
        run(handler(), typed(1, 10, "/deny empty"));
        run(handler(), tap("/deny?empty"));

        assertThat(sends).isEmpty();
        assertThat(answers).singleElement().satisfies(answer -> assertThat(answer.getText()).isNull());
    }

    @Test
    void aRefusalOnAnInlineTapIsItsAnswer() {
        var tap = Fixtures.wrap(Fixtures.inlineTapUpdate(1, "inline-1", "x"));

        withInlineRefusal("No").handleFree(tap, errorHandlers::handle).collectList().block(Duration.ofSeconds(5));

        assertThat(answers).extracting(AnswerCallbackQuery::getText).containsExactly("No");
    }

    @Test
    void aLongRefusalOnAnInlineTapIsDroppedWithAWarning(CapturedOutput output) {
        var tap = Fixtures.wrap(Fixtures.inlineTapUpdate(1, "inline-1", "x"));

        withInlineRefusal("x".repeat(201)).handleFree(tap, errorHandlers::handle).collectList()
            .block(Duration.ofSeconds(5));

        assertThat(sends).isEmpty();
        assertThat(output.getAll().lines()).anyMatch(line -> line.contains("WARN") && line.contains("too long"));
        assertThat(answers).singleElement().satisfies(answer -> assertThat(answer.getText()).isNull());
    }

    @Test
    void aRefusalThrownByTheAuthInterceptorInAPrivateChatIsShown() {
        AuthInterceptor membersOnly = context -> {
            throw new Refusal("Members only");
        };

        run(handler(membersOnly, Duration.ofSeconds(30), Duration.ofMinutes(1), List.of()),
            typed(1, 10, "/deny briefly"));

        assertThat(sends).extracting(SendMessage::getText).containsExactly("Members only");
    }

    @Test
    void aRefusalWithAMissingLabelShowsTheGenericErrorAndKeepsTheGroupGoing(CapturedOutput output) {
        run(handler(), Fixtures.wrap(Fixtures.groupTapUpdate(1, 777, Fixtures.alice(), "/deny?missing")),
            Fixtures.wrap(Fixtures.groupTapUpdate(2, 778, Fixtures.bob(), "/deny?briefly")));

        assertThat(answers).extracting(AnswerCallbackQuery::getText).containsExactly(
            Fixtures.labels(Locale.ENGLISH).errorGeneric(Fixtures.contextFor("/deny")), "No");
        assertThat(output.getAll().lines()).anyMatch(line -> line.contains("WARN") && line.contains("no.such.key"));
    }

    @Test
    void aFailureAnswerThatFailsKeepsTheGroupGoing() {
        run(handler(), Fixtures.wrap(Fixtures.groupTapUpdate(1, 777, Fixtures.alice(), "/deny?broken")),
            Fixtures.wrap(Fixtures.groupTapUpdate(2, 778, Fixtures.bob(), "/deny?briefly")));

        assertThat(answers).extracting(AnswerCallbackQuery::getText).contains("No");
    }

    @Test
    void aRefusedTextKeepsTheTextsQueuedBehindIt() {
        TextHandler echo = (context, text) -> "hello".equals(text)
            ? Mono.error(new Refusal("Not now"))
            : Mono.just(SendMessage.builder().chatId(context.getChatId()).text("echo " + text).build());

        run(handler(Duration.ofSeconds(30), Duration.ofMinutes(1), List.of(echo)), typed(1, 12, "hello"),
            typed(2, 13, "world"));

        assertThat(sends).extracting(SendMessage::getText).containsExactly("Not now", "echo world");
    }

    @Test
    void aRefusalTheAppHandlesIsLoggedAtInfo(CapturedOutput output) {
        var quiet = new ErrorHandlerFactory(List.<ErrorHandler<?>>of(
            new BotCommandErrorHandler(Fixtures.labels(Locale.ENGLISH)), new QuietRefusals()));
        quiet.init();

        handler().handleUpdates(Flux.just(tap("/deny?briefly")), quiet::handle).collectList()
            .block(Duration.ofSeconds(5));

        assertThat(output.getAll().lines()).anyMatch(line -> line.contains("INFO") && line.contains("No"));
        assertThat(output.getAll().lines()).noneMatch(line -> line.contains("WARN"));
        assertThat(output.getAll().lines()).noneMatch(line -> line.startsWith("\tat "));
    }

    @Test
    void aRefusalAfterAPromptDeletesThePromptAndKeepsTheCard() {
        run(handler(), tap("/deny?ask"), typed(2, 11, "Bob"));

        var prompt = sent.getFirst().getMessageId();
        assertThat(calls).filteredOn(DeleteMessage.class::isInstance).map(DeleteMessage.class::cast)
            .extracting(DeleteMessage::getMessageId).containsExactly(prompt);
    }

    /** A handler of inline taps that refuses each with {@code text}. */
    private TelegramUpdateHandler withInlineRefusal(String text) {
        var refusing = new UpdateHandler() {
            @Override
            public boolean supports(Update update) {
                return update.hasCallbackQuery();
            }

            @Override
            public Publisher<?> handle(CommandContext context, Update update) {
                return Mono.error(new Refusal(text));
            }
        };
        return new TelegramUpdateHandler(commandsFactory, ALLOW, executor,
            List.of(), List.of(), List.of(), List.of(), List.of(),
            new HelpGuardDeniedHandler(commandsFactory.getHelpCommand()), Fixtures.BOT_USERNAME, List.of(), List.of(),
            timers, new CallbackAnswers(executor, Duration.ofSeconds(30), Duration.ofMinutes(1), Schedulers.parallel()),
            List.of(refusing), List.of(), Fixtures.labels(Locale.ENGLISH), Duration.ofMinutes(30), Clock.systemUTC(),
            responses, Duration.ofMinutes(1));
    }

    private TelegramUpdateHandler handler() {
        return handler(Duration.ofSeconds(30));
    }

    private TelegramUpdateHandler handler(Duration answerTimeout) {
        return handler(answerTimeout, Duration.ofMinutes(1), List.of());
    }

    private TelegramUpdateHandler handler(Duration answerTimeout, Duration refusalTtl, List<TextHandler> textHandlers) {
        return handler(ALLOW, answerTimeout, refusalTtl, textHandlers);
    }

    private TelegramUpdateHandler handler(AuthInterceptor authInterceptor, Duration answerTimeout,
                                          Duration refusalTtl, List<TextHandler> textHandlers) {
        return new TelegramUpdateHandler(commandsFactory, authInterceptor, executor,
            List.of(), List.of(), textHandlers, List.of(), List.of(),
            new HelpGuardDeniedHandler(commandsFactory.getHelpCommand()), Fixtures.BOT_USERNAME, List.of(), List.of(),
            timers, new CallbackAnswers(executor, answerTimeout, Duration.ofMinutes(1), Schedulers.parallel()),
            List.of(), List.of(), Fixtures.labels(Locale.ENGLISH), Duration.ofMinutes(30), Clock.systemUTC(),
            responses, refusalTtl);
    }

    private void run(TelegramUpdateHandler handler, UpdateWrapper... updates) {
        handler.handleUpdates(Flux.just(updates), errorHandlers::handle).collectList().block(Duration.ofSeconds(5));
    }

    /** A tap on the card, message 100 of the private chat. */
    private static UpdateWrapper tap(String wire) {
        return Fixtures.buttonCommandWrapper(wire);
    }

    private static UpdateWrapper typed(int updateId, int messageId, String text) {
        return Fixtures.wrap(Fixtures.messageUpdate(updateId, Fixtures.CHAT_ID, messageId, text));
    }

    static class MappedHandler implements ErrorHandler<IllegalStateException> {
        @Override
        public Mono<Refusal> handle(IllegalStateException exception) {
            return Mono.just(new Refusal("Mapped"));
        }
    }

    static class BrokenAnswerHandler implements ErrorHandler<ArithmeticException> {
        @Override
        public Mono<Response> handle(ArithmeticException exception) {
            return Mono.just(Response.onCard(Screen.of(Text.of(""))));
        }
    }

    static class QuietRefusals implements ErrorHandler<Refusal> {
        @Override
        public Mono<SendMessage> handle(Refusal exception) {
            return Mono.empty();
        }
    }

    static class GoneHandler implements ErrorHandler<NoSuchElementException> {
        @Override
        public Mono<Response> handle(NoSuchElementException exception) {
            return Mono.just(Response.empty().alert("Gone"));
        }
    }

    @BotCommand(value = "deny", hidden = true)
    public static class RefusingCommand {

        @CommandMethod(arguments = "briefly")
        public Mono<SendMessage> briefly() {
            return Mono.error(new Refusal("No"));
        }

        @CommandMethod(arguments = "alert")
        public Mono<SendMessage> alert() {
            return Mono.error(new Refusal(ADULTS_ONLY));
        }

        @CommandMethod(arguments = "empty")
        public Mono<SendMessage> empty() {
            return Mono.error(new Refusal(""));
        }

        @CommandMethod(arguments = "huge")
        public Mono<SendMessage> huge() {
            return Mono.error(new Refusal("x".repeat(201)));
        }

        @CommandMethod(arguments = "label")
        public Mono<SendMessage> label() {
            return Mono.error(new Refusal(Text.t("action.stale")));
        }

        @CommandMethod(arguments = "missing")
        public Mono<SendMessage> missing() {
            return Mono.error(new Refusal(Text.t("no.such.key")));
        }

        @CommandMethod(arguments = "broken")
        public Mono<SendMessage> broken() {
            return Mono.error(new ArithmeticException("broken"));
        }

        @CommandMethod(arguments = "mapped")
        public Mono<SendMessage> mapped() {
            return Mono.error(new IllegalStateException("taken"));
        }

        @CommandMethod(arguments = "gone")
        public Mono<SendMessage> gone() {
            return Mono.error(new NoSuchElementException("gone"));
        }

        @CommandMethod(arguments = "slow")
        public Mono<SendMessage> slow() {
            return Mono.delay(Duration.ofMillis(300)).then(Mono.error(new Refusal("No")));
        }

        @CommandMethod(arguments = "ask&{name}")
        public Mono<SendMessage> ask(@Parameter("name") String name, CommandContext context) {
            if ("crash".equals(name)) {
                return Mono.error(new RuntimeException("boom"));
            }
            if ("Bob".equals(name)) {
                return Mono.error(new Refusal("Not Bob"));
            }
            return Mono.just(SendMessage.builder().chatId(context.getChatId()).text("Hi " + name).build());
        }
    }
}

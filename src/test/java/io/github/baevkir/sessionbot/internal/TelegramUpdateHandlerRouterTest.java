package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.AuthInterceptor;
import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.MessageExecutor;
import io.github.baevkir.sessionbot.UpdateWrapper;
import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.error.BotAuthException;
import io.github.baevkir.sessionbot.fixtures.FixtureCommandConfig;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.guard.CommandGuard;
import io.github.baevkir.sessionbot.guard.GuardContext;
import io.github.baevkir.sessionbot.guard.GuardDeniedHandler;
import io.github.baevkir.sessionbot.guard.Guarded;
import io.github.baevkir.sessionbot.handler.CommandOption;
import io.github.baevkir.sessionbot.handler.Reply;
import io.github.baevkir.sessionbot.handler.ReplyHandler;
import io.github.baevkir.sessionbot.handler.TextHandler;
import io.github.baevkir.sessionbot.handler.TextRoute;
import io.github.baevkir.sessionbot.handler.TextRouter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.reactivestreams.Publisher;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendChatAction;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.io.Serializable;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings("removal")
class TelegramUpdateHandlerRouterTest {

    private static final AuthInterceptor ALLOW = context -> Mono.just(true);
    private static final AuthInterceptor DENY = context -> Mono.just(false);
    private static final GuardDeniedHandler DENIED = context -> Mono.just(say(context, "denied"));

    private AnnotationConfigApplicationContext springContext;
    private CommandsFactory commandsFactory;
    private RecordingExecutor executor;
    private TextEchoCommand echo;
    private SecretCommand secret;
    private GuardedCommand guarded;

    @BeforeEach
    void setUp() {
        springContext = new AnnotationConfigApplicationContext();
        springContext.register(FixtureCommandConfig.class);
        springContext.registerBean(DenyGuard.class);
        springContext.refresh();

        echo = new TextEchoCommand();
        secret = new SecretCommand();
        guarded = new GuardedCommand();
        List<RegisteredCommand> commands = List.of(
            new DispatcherBotCommand(echo, springContext),
            new DispatcherBotCommand(secret, springContext),
            new DispatcherBotCommand(guarded, springContext));
        commandsFactory = new CommandsFactory(new HelpCommand(commands, Fixtures.labels(Locale.ENGLISH)), commands);
        commandsFactory.start();
        executor = new RecordingExecutor();
    }

    @AfterEach
    void tearDown() {
        springContext.close();
    }

    @Test
    void aRoutedTextRunsItsCommandWithTheArgument() {
        var seen = new CopyOnWriteArrayList<String>();
        TextRouter router = (context, text, options) -> {
            seen.add(text);
            return Mono.just(new TextRoute("echo", "hello"));
        };

        StepVerifier.create(handler(router).handleUpdates(typed("скажи hello")).map(TelegramUpdateHandlerRouterTest::text))
            .expectNext("echo: hello")
            .verifyComplete();

        assertThat(seen).containsExactly("скажи hello");
        assertThat(echo.received).containsExactly("hello");
        var command = echo.commandUpdates.getFirst();
        assertThat(command.getMessageId()).contains(100);
        assertThat(command.getFrom().getUserName()).isEqualTo("tester");
    }

    @Test
    void aRoutedCommandWithoutItsArgumentAsksAndTheNextTextAnswers() {
        var calls = new AtomicInteger();
        TextRouter router = (context, text, options) -> {
            calls.incrementAndGet();
            return Mono.just(new TextRoute("echo", null));
        };

        StepVerifier.create(handler(router).handleUpdates(typed("запиши щось", "hi")))
            .assertNext(prompt -> assertThat(text(prompt)).isEqualTo("Please provide the field 'words'."))
            .assertNext(answer -> assertThat(text(answer)).isEqualTo("echo: hi"))
            .assertNext(cleanup -> assertThat(((DeleteMessage) cleanup).getMessageId()).isEqualTo(RecordingExecutor.FIRST_SENT_ID))
            .assertNext(cleanup -> assertThat(((DeleteMessage) cleanup).getMessageId()).isEqualTo(101))
            .verifyComplete();

        assertThat(echo.received).containsExactly("hi");
        assertThat(calls).hasValue(1);
    }

    @Test
    void aRoutedArgumentKeepsWireCharactersVerbatim() {
        var handler = handler(routingTo(new TextRoute("echo", "кава & молоко #2?")));

        StepVerifier.create(handler.handleUpdates(typed("кава з молоком")).map(TelegramUpdateHandlerRouterTest::text))
            .expectNext("echo: кава & молоко #2?")
            .verifyComplete();

        assertThat(echo.received).containsExactly("кава & молоко #2?");
    }

    @Test
    void twoTextsInARowAreRoutedInOrder() {
        var seen = new CopyOnWriteArrayList<String>();
        TextRouter slowFirst = (context, text, options) -> {
            seen.add(text);
            return Mono.delay(Duration.ofMillis("a".equals(text) ? 100 : 10)).thenReturn(new TextRoute("echo", text));
        };

        StepVerifier.create(handler(slowFirst).handleUpdates(typed("a", "b")).map(TelegramUpdateHandlerRouterTest::text))
            .expectNext("echo: a")
            .expectNext("echo: b")
            .verifyComplete();

        assertThat(seen).containsExactly("a", "b");
        assertThat(echo.received).containsExactly("a", "b");
    }

    @Test
    void aGuardDeniesARoutedCommand() {
        var handler = handler(routingTo(new TextRoute("guarded", null)));

        StepVerifier.create(handler.handleUpdates(typed("адмінка")).map(TelegramUpdateHandlerRouterTest::text))
            .expectNext("denied")
            .verifyComplete();

        assertThat(guarded.ran).isFalse();
    }

    @Test
    void aHiddenCommandCanBeRouted() {
        var handler = handler(routingTo(new TextRoute("secret", null)));

        StepVerifier.create(handler.handleUpdates(typed("таємниця")).map(TelegramUpdateHandlerRouterTest::text))
            .expectNext("secret")
            .verifyComplete();

        assertThat(secret.ran).isTrue();
    }

    @Test
    void anEmptyRouteShowsHelp() {
        var handler = handler((context, text, options) -> Mono.empty());

        StepVerifier.create(handler.handleUpdates(typed("привіт")).map(TelegramUpdateHandlerRouterTest::text))
            .assertNext(sent -> assertThat(sent).contains("Help"))
            .verifyComplete();

        assertThat(echo.received).isEmpty();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"nope", "echo x", "echo?a", "echo&a", "echo#a", "echo@bot", "/echo", " echo"})
    void anUnknownOrMalformedCommandShowsHelp(String command) {
        var handler = handler(routingTo(new TextRoute(command, null)));

        StepVerifier.create(handler.handleUpdates(typed("щось")).map(TelegramUpdateHandlerRouterTest::text))
            .assertNext(sent -> assertThat(sent).contains("Help"))
            .verifyComplete();

        assertThat(echo.received).isEmpty();
        assertThat(executor.sentTexts()).noneMatch(sent -> sent.contains("Please provide"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"error", "throw", "null"})
    void aRouterErrorShowsHelp(String failure) {
        TextRouter failing = (context, text, options) -> switch (failure) {
            case "error" -> Mono.error(new IllegalStateException("model down"));
            case "throw" -> throw new IllegalStateException("model down");
            default -> null;
        };

        StepVerifier.create(handler(failing).handleUpdates(typed("борщ")).map(TelegramUpdateHandlerRouterTest::text))
            .assertNext(sent -> assertThat(sent).contains("Help"))
            .verifyComplete();

        assertThat(echo.received).isEmpty();
    }

    @Test
    void theRouterRunsOnlyAfterReplyAndTextHandlersDecline() {
        var routed = new CopyOnWriteArrayList<String>();
        TextRouter router = (context, text, options) -> {
            routed.add(text);
            return Mono.empty();
        };
        ReplyHandler claiming = (context, text) -> Mono.just(Reply.of(say(context, "claimed")));
        ReplyHandler declining = (context, text) -> Mono.empty();
        TextHandler matching = (context, text) -> Mono.just(say(context, "handled"));
        TextHandler unsupported = new TextHandler() {
            @Override
            public boolean supports(String text) {
                return false;
            }

            @Override
            public Publisher<PartialBotApiMethod<?>> handle(CommandContext context, String text) {
                return Flux.empty();
            }
        };

        StepVerifier.create(handler(ALLOW, List.of(matching), List.of(claiming), List.of(router))
                .handleUpdates(typed("перший")).map(TelegramUpdateHandlerRouterTest::text))
            .expectNext("claimed")
            .verifyComplete();
        StepVerifier.create(handler(ALLOW, List.of(matching), List.of(declining), List.of(router))
                .handleUpdates(typed("другий")).map(TelegramUpdateHandlerRouterTest::text))
            .expectNext("handled")
            .verifyComplete();
        StepVerifier.create(handler(ALLOW, List.of(matching), List.of(), List.of(router))
                .handleUpdates(typed("третій")).map(TelegramUpdateHandlerRouterTest::text))
            .expectNext("handled")
            .verifyComplete();
        assertThat(routed).isEmpty();

        StepVerifier.create(handler(ALLOW, List.of(unsupported), List.of(declining), List.of(router))
                .handleUpdates(typed("четвертий")).map(TelegramUpdateHandlerRouterTest::text))
            .assertNext(sent -> assertThat(sent).contains("Help"))
            .verifyComplete();
        assertThat(routed).containsExactly("четвертий");
    }

    @Test
    void theRouterIsOfferedThePermittedVisibleCommands() {
        var offered = new AtomicReference<List<CommandOption>>();
        TextRouter capturing = (context, text, options) -> {
            offered.set(options);
            return Mono.empty();
        };

        StepVerifier.create(handler(capturing).handleUpdates(typed("що ти вмієш?")))
            .expectNextCount(1)
            .verifyComplete();

        assertThat(offered.get()).containsExactly(
            new CommandOption("help", "Get the list of available commands."),
            new CommandOption("echo", "Repeat the words"));
    }

    @Test
    void anUnauthorizedTextNeverReachesTheRouter() {
        var invoked = new AtomicBoolean();
        TextRouter spy = (context, text, options) -> {
            invoked.set(true);
            return Mono.empty();
        };

        StepVerifier.create(handler(DENY, List.of(), List.of(), List.of(spy)).handleUpdates(typed("борщ")))
            .verifyError(BotAuthException.class);

        assertThat(invoked).isFalse();
        assertThat(executor.executed).noneMatch(SendChatAction.class::isInstance);
    }

    @Test
    void aRoutedCommandPassesTheCommandPathAuth() {
        AuthInterceptor refusingEcho = context -> Mono.just(!"echo".equals(context.getCommand()));
        var routed = new AtomicBoolean();
        TextRouter router = (context, text, options) -> {
            routed.set(true);
            return Mono.just(new TextRoute("echo", "hello"));
        };

        StepVerifier.create(handler(refusingEcho, List.of(), List.of(), List.of(router)).handleUpdates(typed("скажи hello")))
            .verifyError(BotAuthException.class);

        assertThat(routed).isTrue();
        assertThat(echo.received).isEmpty();
    }

    @Test
    void typingIsSentBeforeTheRouterRuns() {
        var executedBeforeRouting = new CopyOnWriteArrayList<PartialBotApiMethod<?>>();
        TextRouter router = (context, text, options) -> {
            executedBeforeRouting.addAll(executor.executed);
            return Mono.just(new TextRoute("echo", "hello"));
        };

        StepVerifier.create(handler(router).handleUpdates(typed("скажи hello")).map(TelegramUpdateHandlerRouterTest::text))
            .expectNext("echo: hello")
            .verifyComplete();

        assertThat(executedBeforeRouting).singleElement().isInstanceOfSatisfying(SendChatAction.class, action -> {
            assertThat(action.getChatId()).isEqualTo(String.valueOf(Fixtures.CHAT_ID));
            assertThat(action.getAction()).isEqualTo("typing");
        });
        assertThat(executor.executed).filteredOn(SendChatAction.class::isInstance).hasSize(1);
    }

    @Test
    void withoutARouterAnUnmatchedTextShowsHelpAsBefore() {
        var handler = new TelegramUpdateHandler(commandsFactory, DENY, executor,
            List.of(), List.of(), List.of(), List.of(), List.of());

        StepVerifier.create(handler.handleUpdates(typed("привіт")).map(TelegramUpdateHandlerRouterTest::text))
            .assertNext(sent -> assertThat(sent).contains("Help"))
            .verifyComplete();

        assertThat(executor.executed).noneMatch(SendChatAction.class::isInstance);
    }

    private TelegramUpdateHandler handler(TextRouter router) {
        return handler(ALLOW, List.of(), List.of(), List.of(router));
    }

    private TelegramUpdateHandler handler(AuthInterceptor auth, List<TextHandler> textHandlers,
                                          List<ReplyHandler> replyHandlers, List<TextRouter> routers) {
        return new TelegramUpdateHandler(commandsFactory, auth, executor,
            List.of(), List.of(), textHandlers, List.of(), List.of(), DENIED, null, replyHandlers, routers);
    }

    private static TextRouter routingTo(TextRoute route) {
        return (context, text, options) -> Mono.just(route);
    }

    private static Flux<UpdateWrapper> typed(String... texts) {
        var updates = new ArrayList<UpdateWrapper>();
        for (int i = 0; i < texts.length; i++) {
            updates.add(Fixtures.wrap(Fixtures.messageUpdate(i + 1, Fixtures.CHAT_ID, 100 + i, texts[i])));
        }
        return Flux.fromIterable(updates);
    }

    private static SendMessage say(CommandContext context, String text) {
        return SendMessage.builder().chatId(context.getChatId()).text(text).build();
    }

    private static String text(PartialBotApiMethod<?> message) {
        return ((SendMessage) message).getText();
    }

    public static class DenyGuard implements CommandGuard {
        @Override
        public Mono<Boolean> permits(GuardContext context) {
            return Mono.just(false);
        }
    }

    @BotCommand(value = "echo", description = "Repeat the words")
    public static class TextEchoCommand {
        private final List<String> received = new CopyOnWriteArrayList<>();
        private final List<UpdateWrapper> commandUpdates = new CopyOnWriteArrayList<>();

        @CommandMethod(arguments = "{text}")
        public SendMessage echo(@Parameter(value = "text", displayName = "words") String text, UpdateWrapper command) {
            received.add(text);
            commandUpdates.add(command);
            return SendMessage.builder().chatId(command.getChatId()).text("echo: " + text).build();
        }
    }

    @BotCommand(value = "secret", description = "Hidden fixture", hidden = true)
    public static class SecretCommand {
        private final AtomicBoolean ran = new AtomicBoolean();

        @CommandMethod
        public SendMessage run(CommandContext context) {
            ran.set(true);
            return say(context, "secret");
        }
    }

    @Guarded(DenyGuard.class)
    @BotCommand(value = "guarded", description = "Guarded fixture")
    public static class GuardedCommand {
        private final AtomicBoolean ran = new AtomicBoolean();

        @CommandMethod
        public SendMessage run(CommandContext context) {
            ran.set(true);
            return say(context, "guarded");
        }
    }

    /** Records every method it is given; a sent message comes back with an id counting up from {@link #FIRST_SENT_ID}. */
    private static final class RecordingExecutor implements MessageExecutor {
        static final int FIRST_SENT_ID = 901;

        private final List<PartialBotApiMethod<?>> executed = new CopyOnWriteArrayList<>();
        private final AtomicInteger nextSentId = new AtomicInteger(FIRST_SENT_ID);

        @Override
        @SuppressWarnings("unchecked")
        public <T extends Serializable> T execute(PartialBotApiMethod<T> message) {
            executed.add(message);
            if (message instanceof SendMessage sent) {
                return (T) Fixtures.message(Fixtures.CHAT_ID, nextSentId.getAndIncrement(), sent.getText());
            }
            return null;
        }

        List<String> sentTexts() {
            return executed.stream()
                .filter(SendMessage.class::isInstance)
                .map(message -> ((SendMessage) message).getText())
                .toList();
        }
    }
}

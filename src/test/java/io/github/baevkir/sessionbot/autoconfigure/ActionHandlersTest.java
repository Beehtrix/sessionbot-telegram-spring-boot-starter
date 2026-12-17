package io.github.baevkir.sessionbot.autoconfigure;

import io.github.baevkir.sessionbot.AuthInterceptor;
import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CallbackAction;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.annotation.OnCallback;
import io.github.baevkir.sessionbot.fixtures.BoardActions;
import io.github.baevkir.sessionbot.fixtures.OpenBoard;
import io.github.baevkir.sessionbot.fixtures.RenameList;
import io.github.baevkir.sessionbot.internal.ActionCommand;
import io.github.baevkir.sessionbot.internal.BotRegistration;
import io.github.baevkir.sessionbot.internal.CommandsFactory;
import io.github.baevkir.sessionbot.internal.ConversationState;
import io.github.baevkir.sessionbot.internal.TelegramUpdateHandler;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.telegram.telegrambots.longpolling.TelegramBotsLongPollingApplication;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.generics.TelegramClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.baevkir.sessionbot.fixtures.Fixtures.CHAT_ID;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.buttonCommandWrapper;
import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings("removal")
class ActionHandlersTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(SessionBotAutoConfiguration.class));

    private final ApplicationContextRunner activeRunner = runner
        .withPropertyValues(
            "sessionbot.telegram.token=test-token",
            "sessionbot.telegram.bot-username=test-bot")
        .withBean(TelegramClient.class, () -> Mockito.mock(TelegramClient.class))
        .withBean(TelegramBotsLongPollingApplication.class, () -> Mockito.mock(TelegramBotsLongPollingApplication.class));

    @Test
    void registersAHandlerAsAHiddenCommand() {
        activeRunner.withBean(BoardActions.class).run(context -> {
            assertThat(context).hasNotFailed();
            var commands = context.getBean(CommandsFactory.class);
            assertThat(commands.getCommand("sb")).isInstanceOf(ActionCommand.class);
            assertThat(commands.getCommands()).noneMatch(command -> command.getCommandIdentifier().equals("sb"));
        });
    }

    @Test
    void aProxiedHandlerIsFoundAndRunsItsAdvice() {
        var adviceCalls = new AtomicInteger();
        activeRunner.withBean("boardActions", BoardActions.class, () -> (BoardActions) proxied(new BoardActions(), adviceCalls))
            .run(context -> {
                assertThat(context).hasNotFailed();
                var command = context.getBean(CommandsFactory.class).getCommand("sb");
                var conversation = ConversationState.forCommand(buttonCommandWrapper("/sb?42"));
                assertThat(texts(Flux.from(command.process(conversation)))).containsExactly("open:42:tester");
                assertThat(adviceCalls).hasValue(1);
            });
    }

    @Test
    void permitCommandsTakeAnActionKey() {
        activeRunner.withPropertyValues("sessionbot.telegram.permit-commands=sb")
            .withBean(AuthInterceptor.class, () -> context -> Mono.just(false))
            .withBean(BoardActions.class)
            .run(context -> {
                var handler = context.getBean(TelegramUpdateHandler.class);
                var results = handler.handleUpdates(Flux.just(buttonCommandWrapper("/sb?42")));
                assertThat(texts(results)).containsExactly("open:42:tester");
            });
    }

    @Test
    void twoHandlersForOneRecordFail() {
        activeRunner.withBean(BoardActions.class).withBean(SecondOpen.class)
            .run(context -> assertFails(context, "OpenBoard", "BoardActions.open", "SecondOpen.show"));
    }

    @Test
    void aHandlerWithoutAnActionFails() {
        activeRunner.withBean(NoAction.class).run(context -> assertFails(context, "exactly one", "NoAction.orphan"));
    }

    @Test
    void aHandlerWithTwoActionsFails() {
        activeRunner.withBean(TwoActions.class).run(context -> assertFails(context, "exactly one", "TwoActions.both"));
    }

    @Test
    void anActionKeyTakenByACommandFails() {
        activeRunner.withBean(BoardActions.class).withBean(SbCommand.class)
            .run(context -> assertFails(context, "OpenBoard (handled by BoardActions.open)", "/sb"));
    }

    @Test
    void anActionKeyedHelpFails() {
        activeRunner.withBean(HelpActions.class).run(context -> assertFails(context, "HelpAction", "/help"));
    }

    @Test
    void anInvalidKeyFails() {
        activeRunner.withBean(SpacedActions.class).run(context -> assertFails(context, "SpacedAction", "SpacedActions.misspaced"));
    }

    @Test
    void anUnsupportedComponentFails() {
        activeRunner.withBean(InstantActions.class).run(context -> assertFails(context, "Instant", "InstantActions.at"));
    }

    @Test
    void withoutATokenNothingIsChecked() {
        runner.withBean(SpacedActions.class).run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void theAppsOwnPollingApplicationIsLeftAlone() {
        activeRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(BotRegistration.class);
        });
    }

    private static Object proxied(Object target, AtomicInteger adviceCalls) {
        var factory = new ProxyFactory(target);
        factory.setProxyTargetClass(true);
        factory.addAdvice((MethodInterceptor) invocation -> {
            adviceCalls.incrementAndGet();
            return invocation.proceed();
        });
        return factory.getProxy();
    }

    private static List<String> texts(Flux<? extends PartialBotApiMethod<?>> results) {
        return results.filter(SendMessage.class::isInstance)
            .map(message -> ((SendMessage) message).getText())
            .collectList()
            .block(Duration.ofSeconds(5));
    }

    /** The startup failure's messages, the wrapping ones and their causes, hold every fragment. */
    private static void assertFails(AssertableApplicationContext context, String... fragments) {
        assertThat(context).hasFailed();
        var messages = new StringBuilder();
        for (Throwable cause = context.getStartupFailure(); cause != null; cause = cause.getCause()) {
            messages.append(cause.getMessage()).append('\n');
        }
        assertThat(messages.toString()).contains(fragments);
    }

    public static class SecondOpen {

        @OnCallback
        public SendMessage show(OpenBoard action) {
            return reply("show");
        }
    }

    public static class NoAction {

        @OnCallback
        public SendMessage orphan(String text) {
            return reply("orphan");
        }
    }

    public static class TwoActions {

        @OnCallback
        public SendMessage both(OpenBoard open, RenameList rename) {
            return reply("both");
        }
    }

    @BotCommand(value = "sb", description = "Sb")
    public static class SbCommand {

        @CommandMethod
        public SendMessage run() {
            return reply("command");
        }
    }

    @CallbackAction("help")
    record HelpAction(long id) {
    }

    public static class HelpActions {

        @OnCallback
        public SendMessage help(HelpAction action) {
            return reply("help");
        }
    }

    @CallbackAction("s b")
    record SpacedAction(long id) {
    }

    public static class SpacedActions {

        @OnCallback
        public SendMessage misspaced(SpacedAction action) {
            return reply("spaced");
        }
    }

    @CallbackAction("in")
    record InstantAction(Instant at) {
    }

    public static class InstantActions {

        @OnCallback
        public SendMessage at(InstantAction action) {
            return reply("instant");
        }
    }

    private static SendMessage reply(String text) {
        return SendMessage.builder().chatId(CHAT_ID + "").text(text).build();
    }
}

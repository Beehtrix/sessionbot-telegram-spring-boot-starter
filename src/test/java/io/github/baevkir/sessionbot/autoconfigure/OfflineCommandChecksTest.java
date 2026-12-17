package io.github.baevkir.sessionbot.autoconfigure;

import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CallbackAction;
import io.github.baevkir.sessionbot.annotation.CommandFallback;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.annotation.OnCallback;
import io.github.baevkir.sessionbot.annotation.OnCommand;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.annotation.Rendering;
import io.github.baevkir.sessionbot.annotation.RenderingOption;
import io.github.baevkir.sessionbot.fixtures.BoardActions;
import io.github.baevkir.sessionbot.guard.CommandGuard;
import io.github.baevkir.sessionbot.guard.GuardContext;
import io.github.baevkir.sessionbot.guard.Guarded;
import io.github.baevkir.sessionbot.i18n.BotLabels;
import io.github.baevkir.sessionbot.internal.CommandChecks;
import io.github.baevkir.sessionbot.internal.CommandsFactory;
import io.github.baevkir.sessionbot.internal.HelpCommand;
import io.github.baevkir.sessionbot.render.OptionsProvider;
import io.github.baevkir.sessionbot.render.ParameterOption;
import io.github.baevkir.sessionbot.screen.Button;
import io.github.baevkir.sessionbot.screen.Screen;
import io.github.baevkir.sessionbot.screen.ScreenSender;
import io.github.baevkir.sessionbot.text.Text;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.reactivestreams.Publisher;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SuppressWarnings("removal")
class OfflineCommandChecksTest {

    private final ApplicationContextRunner offline = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(SessionBotAutoConfiguration.class,
            SessionBotOfflineAutoConfiguration.class));

    @DisplayName("a sound bot starts offline, with no command registry of its own")
    @Test
    void aSoundBotStarts() {
        offline.withBean(OrderCommand.class).withBean(BoardActions.class).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(CommandsFactory.class);
            assertThat(context).doesNotHaveBean(HelpCommand.class);
        });
    }

    @DisplayName("a @Parameter without its placeholder fails offline as online")
    @Test
    void aBadTemplateFails() {
        offline.withBean(UnplacedCommand.class)
            .run(context -> assertFails(context, "Command 'unplaced', method buy", "product"));
    }

    @DisplayName("an @OnCommand template without a @Parameter's placeholder fails offline as online")
    @Test
    void aBadOnCommandTemplateFailsWithoutAToken() {
        offline.withBean(UnplacedOnCommand.class).run(context -> assertFails(context, "{product}"));
    }

    @DisplayName("two commands with one identifier fail offline")
    @Test
    void aDuplicateIdentifierFails() {
        offline.withBean("firstOrder", OrderCommand.class).withBean("secondOrder", SecondOrderCommand.class)
            .run(context -> assertFails(context, "Two commands share the identifier 'order'"));
    }

    @DisplayName("a command named help fails offline")
    @Test
    void aHelpCommandFails() {
        offline.withBean(HelpClashCommand.class)
            .run(context -> assertFails(context, "Command 'help' clashes with the built-in /help command"));
    }

    @DisplayName("a parameter with both options and a provider fails offline")
    @Test
    void bothOptionsAndAProviderFail() {
        offline.withBean(BothSourcesCommand.class)
            .run(context -> assertFails(context, "Command 'both'", "'choice'", "has both options and a"));
    }

    @DisplayName("a @CommandFallback with a @Parameter fails offline")
    @Test
    void aFallbackWithAParameterFails() {
        offline.withBean(AskingFallbackCommand.class)
            .run(context -> assertFails(context, "Command 'asking', method stale", "note"));
    }

    @DisplayName("a misdeclared @OnCallback method fails offline")
    @Test
    void aMisdeclaredHandlerFails() {
        offline.withBean(ActionHandlersTest.NoAction.class)
            .run(context -> assertFails(context, "exactly one", "NoAction.orphan"));
    }

    @DisplayName("an action key taken by a command fails offline")
    @Test
    void anActionKeyTakenByACommandFails() {
        offline.withBean(BoardActions.class).withBean(ActionHandlersTest.SbCommand.class)
            .run(context -> assertFails(context, "OpenBoard (handled by BoardActions.open)", "/sb"));
    }

    @DisplayName("a misdeclared @OnCommand method fails offline")
    @Test
    void aMisdeclaredCommandMethodFailsWithoutAToken() {
        offline.withBean(OnCommandHandlersTest.Undescribed.class)
            .run(context -> assertFails(context, "Undescribed.undescribed (@OnCommand /undescribed)",
                "needs a description"));
    }

    @DisplayName("a visible @BotCommand without a description fails offline")
    @Test
    void anUndescribedCommandFailsWithoutAToken() {
        offline.withBean(UndescribedCommand.class)
            .run(context -> assertFails(context, "UndescribedCommand (@BotCommand /undescribed)",
                "needs a description"));
    }

    @DisplayName("a guarded @OnCommand needs no guard bean offline")
    @Test
    void aGuardedCommandMethodNeedsNoGuardBeanWithoutAToken() {
        offline.withBean(OnCommandHandlersTest.GuardedCommands.class)
            .run(context -> assertThat(context).hasNotFailed());
    }

    @DisplayName("a guard or an options provider with no bean is left to the online start")
    @Test
    void missingBeansAreLeftToTheOnlineStart() {
        offline.withBean(GuardedCommand.class).withBean(ProvidedCommand.class).withBean(GuardedActions.class)
            .run(context -> assertThat(context).hasNotFailed());
    }

    @DisplayName("a mocked command is checked as the class it mocks")
    @Test
    void aMockedCommandIsChecked() {
        offline.withBean(OrderCommand.class, () -> Mockito.mock(OrderCommand.class))
            .run(context -> assertThat(context).hasNotFailed());
        offline.withBean(UnplacedCommand.class, () -> Mockito.mock(UnplacedCommand.class))
            .run(context -> assertFails(context, "Command 'unplaced', method buy"));
    }

    @DisplayName("a button whose action a handler takes renders offline")
    @Test
    void aHandledActionRendersOffline() {
        offline.withBean(HandledActions.class).run(context -> {
            assertThat(context).hasNotFailed();
            context.getBean(ScreenSender.class)
                .send("1", Screen.of(Text.of("x")).row(Button.of("Go", new Handled())), null).block();
        });
    }

    @DisplayName("a button whose action no handler takes fails offline as online")
    @Test
    void anUnhandledActionFailsOfflineAsOnline() {
        offline.withBean(HandledActions.class).run(context -> {
            assertThat(context).hasNotFailed();
            assertThatThrownBy(() -> context.getBean(ScreenSender.class)
                .send("1", Screen.of(Text.of("x")).row(Button.of("Go", new Unhandled())), null).block())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("No @OnCallback method handles Unhandled");
        });
    }

    @DisplayName("an action is unhandled until the checks have run")
    @Test
    void anActionIsUnhandledBeforeTheChecksRun() {
        offline.withBean(HandledActions.class).run(context -> {
            var checks = new CommandChecks(context, context.getBean(BotLabels.class));
            assertThat(checks.handlesAction(Handled.class)).isFalse();
            checks.afterSingletonsInstantiated();
            assertThat(checks.handlesAction(Handled.class)).isTrue();
            assertThat(checks.handlesAction(Unhandled.class)).isFalse();
        });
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

    private static SendMessage reply(String text) {
        return SendMessage.builder().chatId("42").text(text).build();
    }

    public static class UnplacedOnCommand {

        @OnCommand(value = "x", description = "X", arguments = "buy")
        public SendMessage buy(@Parameter("product") String product) {
            return reply(product);
        }
    }

    @BotCommand(value = "order", description = "Order")
    public static class OrderCommand {

        @CommandMethod(arguments = "buy&{product}")
        public SendMessage buy(@Parameter("product") String product) {
            return reply(product);
        }
    }

    @BotCommand(value = "order", description = "Order")
    public static class SecondOrderCommand {

        @CommandMethod
        public SendMessage run() {
            return reply("second");
        }
    }

    @BotCommand(value = "help", description = "Help")
    public static class HelpClashCommand {

        @CommandMethod
        public SendMessage run() {
            return reply("help");
        }
    }

    @BotCommand("undescribed")
    public static class UndescribedCommand {

        @CommandMethod
        public SendMessage run() {
            return reply("run");
        }
    }

    @BotCommand(value = "unplaced", description = "Unplaced")
    public static class UnplacedCommand {

        @CommandMethod(arguments = "buy")
        public SendMessage buy(@Parameter("product") String product) {
            return reply(product);
        }
    }

    @BotCommand(value = "asking", description = "Asking")
    public static class AskingFallbackCommand {

        @CommandFallback
        public SendMessage stale(@Parameter("note") String note) {
            return reply(note);
        }
    }

    @BotCommand(value = "both", description = "Both")
    public static class BothSourcesCommand {

        @CommandMethod(arguments = "pick&{choice}")
        public SendMessage pick(@Parameter(value = "choice", rendering = @Rendering(options = {@RenderingOption("a")},
            optionsProvider = AbsentOptions.class)) String choice) {
            return reply(choice);
        }
    }

    @Guarded(AbsentGuard.class)
    @BotCommand(value = "guarded", description = "Guarded")
    public static class GuardedCommand {

        @CommandMethod
        public SendMessage run() {
            return reply("guarded");
        }
    }

    @BotCommand(value = "provided", description = "Provided")
    public static class ProvidedCommand {

        @CommandMethod(arguments = "pick&{choice}")
        public SendMessage pick(
            @Parameter(value = "choice", rendering = @Rendering(optionsProvider = AbsentOptions.class)) String choice) {
            return reply(choice);
        }
    }

    @CallbackAction("hd")
    record Handled() {
    }

    @CallbackAction("un")
    record Unhandled() {
    }

    public static class HandledActions {

        @OnCallback
        public SendMessage handle(Handled action) {
            return reply("handled");
        }
    }

    @CallbackAction("pk")
    record PickAction(long id) {
    }

    @Guarded(AbsentGuard.class)
    public static class GuardedActions {

        @OnCallback
        public SendMessage pick(PickAction action, @Parameter(value = "plan",
            rendering = @Rendering(optionsProvider = AbsentOptions.class)) String plan) {
            return reply(plan);
        }
    }

    public static class AbsentGuard implements CommandGuard {

        @Override
        public Mono<Boolean> permits(GuardContext context) {
            return Mono.just(true);
        }
    }

    public static class AbsentOptions implements OptionsProvider {

        @Override
        public Publisher<ParameterOption> options(CommandContext context) {
            return Flux.empty();
        }
    }
}

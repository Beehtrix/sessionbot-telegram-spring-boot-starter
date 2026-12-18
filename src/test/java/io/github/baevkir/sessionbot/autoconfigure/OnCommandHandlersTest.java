package io.github.baevkir.sessionbot.autoconfigure;

import io.github.baevkir.sessionbot.AuthInterceptor;
import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CommandFallback;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.annotation.OnCallback;
import io.github.baevkir.sessionbot.annotation.OnCommand;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.fixtures.BoardActions;
import io.github.baevkir.sessionbot.fixtures.TrainingCommands;
import io.github.baevkir.sessionbot.guard.CommandGuard;
import io.github.baevkir.sessionbot.guard.GuardContext;
import io.github.baevkir.sessionbot.guard.Guarded;
import io.github.baevkir.sessionbot.internal.CommandsFactory;
import io.github.baevkir.sessionbot.internal.ConversationState;
import io.github.baevkir.sessionbot.internal.MethodCommand;
import io.github.baevkir.sessionbot.internal.RegisteredCommand;
import io.github.baevkir.sessionbot.internal.TelegramUpdateHandler;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.PriorityOrdered;
import org.springframework.core.annotation.Order;
import org.telegram.telegrambots.longpolling.TelegramBotsLongPollingApplication;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.commands.SetMyCommands;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.generics.TelegramClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.baevkir.sessionbot.fixtures.Fixtures.CHAT_ID;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.buttonCommandWrapper;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.commandWrapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

@SuppressWarnings("removal")
class OnCommandHandlersTest {

    private final ApplicationContextRunner activeRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(SessionBotAutoConfiguration.class))
        .withPropertyValues(
            "sessionbot.telegram.token=test-token",
            "sessionbot.telegram.bot-username=test-bot")
        .withBean(TelegramClient.class, () -> Mockito.mock(TelegramClient.class))
        .withBean(TelegramBotsLongPollingApplication.class,
            () -> Mockito.mock(TelegramBotsLongPollingApplication.class));

    @Test
    void registersACommandMethod() {
        activeRunner.withBean(TrainingCommands.class).run(context -> {
            assertThat(context).hasNotFailed();
            var commands = context.getBean(CommandsFactory.class);
            assertThat(commands.getCommand("today")).isInstanceOf(MethodCommand.class);
            assertThat(identifiers(commands)).contains("today", "start", "secret");
        });
    }

    @Test
    void bothKindsFollowTheBeanOrder() {
        activeRunner.withBean(DeclaredOrder.class).withBean(OrderBotCommand.class).withBean(SecondBean.class)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(identifiers(context.getBean(CommandsFactory.class)))
                    .containsExactly("help", "zeta", "alpha", "mid", "order", "beta");
            });
    }

    @Test
    void helpAndTheDefaultMenuFollowTheOrder() {
        activeRunner.withBean(DeclaredOrder.class).withBean(OrderBotCommand.class).withBean(SecondBean.class)
            .run(context -> {
                assertThat(context).hasNotFailed();
                var handler = context.getBean(TelegramUpdateHandler.class);
                assertThat(texts(handler.handleUpdates(Flux.just(commandWrapper("/help")))))
                    .singleElement().asString()
                    .containsSubsequence("/zeta", "/alpha", "/mid", "/order", "/beta");
                var sent = ArgumentCaptor.forClass(SetMyCommands.class);
                verify(context.getBean(TelegramClient.class)).execute(sent.capture());
                assertThat(sent.getValue().getCommands()).extracting(command -> command.getCommand())
                    .containsExactly("help", "zeta", "alpha", "mid", "order", "beta");
            });
    }

    @Test
    void anOrderOnTheClassComesFirst() {
        activeRunner.withBean(DeclaredOrder.class).withBean(OrderedBotCommand.class).withBean(OrderedCommands.class)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(identifiers(context.getBean(CommandsFactory.class)))
                    .containsExactly("help", "first", "second", "zeta", "alpha", "mid");
            });
    }

    @Test
    void anOrderedInstanceTakesItsPlace() {
        activeRunner.withBean(DeclaredOrder.class).withBean(OrderedInstance.class).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(identifiers(context.getBean(CommandsFactory.class)))
                .containsExactly("help", "early", "zeta", "alpha", "mid");
        });
    }

    @Test
    void anOrderOnTheBeanMethodPlacesItsBean() {
        activeRunner.withBean(DeclaredOrder.class).withUserConfiguration(OrderedBeanConfiguration.class)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(identifiers(context.getBean(CommandsFactory.class)))
                    .containsExactly("help", "beta", "zeta", "alpha", "mid");
            });
    }

    /** The way an app moves a bean it does not own, a starter's. */
    @Test
    void anOrderOnTheDefinitionPlacesItsBean() {
        activeRunner.withBean(DeclaredOrder.class).withBean("secondBean", SecondBean.class, SecondBean::new)
            .withInitializer(context -> context.addBeanFactoryPostProcessor(beanFactory -> beanFactory
                .getBeanDefinition("secondBean").setAttribute(AbstractBeanDefinition.ORDER_ATTRIBUTE, 1)))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(identifiers(context.getBean(CommandsFactory.class)))
                    .containsExactly("help", "beta", "zeta", "alpha", "mid");
            });
    }

    @Test
    void aPriorityOrderedBeanComesBeforeOrderedOnes() {
        activeRunner.withBean(OrderedCommands.class).withBean(PriorityInstance.class).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(identifiers(context.getBean(CommandsFactory.class))).containsExactly("help", "urgent", "first");
        });
    }

    @Test
    void aBotCommandClassListsItsOwnCommandFirst() {
        activeRunner.withBean(DeclaredOrder.class).withBean(CommandWithMethod.class).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(identifiers(context.getBean(CommandsFactory.class)))
                .containsExactly("help", "zeta", "alpha", "mid", "kit", "extra");
        });
    }

    @Test
    void aProxiedOrderedBeanKeepsItsPlace() {
        activeRunner.withBean(DeclaredOrder.class)
            .withBean("orderedCommands", OrderedCommands.class,
                () -> (OrderedCommands) proxied(new OrderedCommands(), new AtomicInteger()))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(identifiers(context.getBean(CommandsFactory.class)))
                    .containsExactly("help", "first", "zeta", "alpha", "mid");
            });
    }

    /** A singleton registered without a definition comes after the beans that have one. */
    @Test
    void aSingletonWithoutADefinitionIsListed() {
        activeRunner
            .withInitializer(context -> context.getBeanFactory().registerSingleton("manualSecond", new SecondBean()))
            .withBean(DeclaredOrder.class)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(identifiers(context.getBean(CommandsFactory.class)))
                    .containsExactly("help", "zeta", "alpha", "mid", "beta");
            });
    }

    @Test
    void botCommandsAloneKeepTheirOrder() {
        activeRunner.withBean(OrderBotCommand.class).withBean(LegacyCommand.class).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(identifiers(context.getBean(CommandsFactory.class))).containsExactly("help", "order", "legacy");
        });
    }

    /** Their names and counts give both one place; the command name orders them, as no JVM keeps their order. */
    @Test
    void overloadsInOnePlaceAreOrderedByCommandName() {
        activeRunner.withBean(Overloads.class).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(identifiers(context.getBean(CommandsFactory.class))).containsExactly("help", "aa", "zz");
        });
    }

    @Test
    void anOverriddenCommandMethodKeepsItsCommand() {
        activeRunner.withBean(OverridingCommands.class).run(context -> {
            assertThat(context).hasNotFailed();
            var command = context.getBean(CommandsFactory.class).getCommand("base");
            assertThat(command).isInstanceOf(MethodCommand.class);
            var conversation = ConversationState.forCommand(commandWrapper("/base"));
            assertThat(texts(Flux.from(command.process(conversation)))).containsExactly("overridden");
        });
    }

    @Test
    void helpListsACommandMethod() {
        activeRunner.withBean(TrainingCommands.class).run(context -> {
            var handler = context.getBean(TelegramUpdateHandler.class);
            assertThat(texts(handler.handleUpdates(Flux.just(commandWrapper("/help")))))
                .singleElement().asString()
                .contains("/today", "Today's training")
                .doesNotContain("/secret");
        });
    }

    @Test
    void aProxiedBeanIsFoundAndRunsItsAdvice() {
        var adviceCalls = new AtomicInteger();
        activeRunner.withBean("trainingCommands", TrainingCommands.class,
                () -> (TrainingCommands) proxied(new TrainingCommands(), adviceCalls))
            .run(context -> {
                assertThat(context).hasNotFailed();
                var command = context.getBean(CommandsFactory.class).getCommand("today");
                var conversation = ConversationState.forCommand(commandWrapper("/today"));
                assertThat(texts(Flux.from(command.process(conversation)))).containsExactly("today:tester");
                assertThat(adviceCalls).hasValue(1);
            });
    }

    @Test
    void permitCommandsTakeACommandMethodsName() {
        activeRunner.withPropertyValues("sessionbot.telegram.permit-commands=today")
            .withBean(AuthInterceptor.class, () -> context -> Mono.just(false))
            .withBean(TrainingCommands.class)
            .run(context -> {
                var handler = context.getBean(TelegramUpdateHandler.class);
                assertThat(texts(handler.handleUpdates(Flux.just(commandWrapper("/today")))))
                    .containsExactly("today:tester");
            });
    }

    @Test
    void aGuardOnTheBeanGuardsItsCommands() {
        activeRunner.withBean(DenyGuard.class).withBean(GuardedCommands.class).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(CommandsFactory.class).getCommand("vip")).isInstanceOf(MethodCommand.class);
            var handler = context.getBean(TelegramUpdateHandler.class);
            assertThat(texts(handler.handleUpdates(Flux.just(commandWrapper("/vip")))))
                .noneMatch(text -> text.equals("vip"));
            assertThat(texts(handler.handleUpdates(Flux.just(commandWrapper("/help")))))
                .singleElement().asString().doesNotContain("/vip");
        });
    }

    @Test
    void aCommandMethodOnABotCommandClassRegistersBesideIt() {
        activeRunner.withBean(CommandWithMethod.class).run(context -> {
            assertThat(context).hasNotFailed();
            var commands = context.getBean(CommandsFactory.class);
            assertThat(commands.getCommand("kit")).isNotInstanceOf(MethodCommand.class);
            assertThat(commands.getCommand("extra")).isInstanceOf(MethodCommand.class);
        });
    }

    @Test
    void aNameTakenByABotCommandFails() {
        activeRunner.withBean(OrderBotCommand.class).withBean(OrderMethod.class)
            .run(context -> assertFails(context, "OrderMethod.order (@OnCommand /order)",
                "taken by the command /order"));
    }

    @Test
    void aNameTakenInAnotherBeanFails() {
        activeRunner.withBean(TrainingCommands.class).withBean(OtherToday.class)
            .run(context -> assertFails(context, "TrainingCommands.today", "OtherToday.today"));
    }

    @Test
    void aHelpNameFails() {
        activeRunner.withBean(HelpMethod.class)
            .run(context -> assertFails(context, "HelpMethod.help (@OnCommand /help)", "/help"));
    }

    @Test
    void anActionKeyTakenByACommandMethodFails() {
        activeRunner.withBean(BoardActions.class).withBean(SbMethod.class)
            .run(context -> assertFails(context, "OpenBoard (handled by BoardActions.open)",
                "the key 'sb' is taken by the command /sb"));
    }

    /** The runner's own polling application bean replaces BotRegistration, so the menu does not need it. */
    @Test
    void theDefaultMenuListsCommandMethods() {
        activeRunner.withBean(TrainingCommands.class).run(context -> {
            assertThat(context).hasNotFailed();
            var sent = ArgumentCaptor.forClass(SetMyCommands.class);
            verify(context.getBean(TelegramClient.class)).execute(sent.capture());
            assertThat(sent.getValue().getCommands()).extracting(command -> command.getCommand())
                .containsExactly("help", "today", "train", "start", "count", "plan");
        });
    }

    @Test
    void aNamedFallbackIsFoundOnTheBean() {
        activeRunner.withBean(OrderWithFallback.class).run(context -> {
            assertThat(context).hasNotFailed();
            var command = context.getBean(CommandsFactory.class).getCommand("order");
            var conversation = ConversationState.forCommand(buttonCommandWrapper("/order?sell&x"));
            assertThat(texts(Flux.from(command.process(conversation)))).containsExactly("stale:sell&x");
        });
    }

    @Test
    void aNamedFallbackRunsThroughTheProxy() {
        var adviceCalls = new AtomicInteger();
        activeRunner.withBean("orderWithFallback", OrderWithFallback.class,
                () -> (OrderWithFallback) proxied(new OrderWithFallback(), adviceCalls))
            .run(context -> {
                assertThat(context).hasNotFailed();
                var command = context.getBean(CommandsFactory.class).getCommand("order");
                var conversation = ConversationState.forCommand(buttonCommandWrapper("/order?sell&x"));
                assertThat(texts(Flux.from(command.process(conversation)))).containsExactly("stale:sell&x");
                assertThat(adviceCalls).hasValue(1);
            });
    }

    @Test
    void aFallbackNamingNoCommandOfItsBeanFails() {
        activeRunner.withBean(MisnamedFallback.class).run(context -> assertFails(context,
            "(@CommandFallback /orders)", "its bean declares no @OnCommand /orders"));
    }

    @Test
    void twoFallbacksForOneCommandFail() {
        activeRunner.withBean(TwoFallbacks.class)
            .run(context -> assertFails(context, "are both the @CommandFallback of /order"));
    }

    @Test
    void aNamelessFallbackOnACommandMethodBeanFails() {
        activeRunner.withBean(NamelessFallback.class)
            .run(context -> assertFails(context, "name the @OnCommand it falls back for"));
    }

    @Test
    void aFallbackThatIsAlsoAnOnCallbackFails() {
        activeRunner.withBean(FallbackAndCallback.class).run(context -> assertFails(context,
            "(@CommandFallback /order)", "it is also a @OnCallback"));
    }

    @Test
    void aCommandThatIsAlsoANamelessFallbackFailsOnItsRole() {
        activeRunner.withBean(CommandAndNamelessFallback.class).run(context -> assertFails(context,
            "(@OnCommand /list)", "it is also a @CommandFallback; a method has one role"));
    }

    @Test
    void aNamedFallbackThatIsAlsoACommandMethodFails() {
        activeRunner.withBean(FallbackAndCommandMethod.class).run(context -> assertFails(context,
            "(@CommandFallback /order)", "it is also a @CommandMethod"));
    }

    @Test
    void aNamedFallbackTakingAParameterFails() {
        activeRunner.withBean(FallbackWithParameter.class)
            .run(context -> assertFails(context, "the @CommandFallback takes no @Parameter"));
    }

    @Test
    void aBotCommandFallbackNamedForAnotherCommandFails() {
        activeRunner.withBean(LegacyWithOtherFallback.class).run(context -> assertFails(context,
            "(@CommandFallback /other)", "its bean declares no @OnCommand /other"));
    }

    @Test
    void aBotCommandMayNameItsOwnFallback() {
        activeRunner.withBean(LegacyCommand.class).run(context -> {
            assertThat(context).hasNotFailed();
            var command = context.getBean(CommandsFactory.class).getCommand("legacy");
            var conversation = ConversationState.forCommand(buttonCommandWrapper("/legacy?old"));
            assertThat(texts(Flux.from(command.process(conversation)))).containsExactly("stale");
        });
    }

    private static List<String> identifiers(CommandsFactory commands) {
        return commands.getCommands().stream().map(RegisteredCommand::getCommandIdentifier).toList();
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

    private static SendMessage reply(String text) {
        return SendMessage.builder().chatId(CHAT_ID).text(text).build();
    }

    @BotCommand(value = "order", description = "Order")
    public static class OrderBotCommand {

        @CommandMethod
        public SendMessage order() {
            return reply("order");
        }
    }

    public static class DeclaredOrder {

        @OnCommand(value = "zeta", description = "Zeta")
        public SendMessage zeta() {
            return reply("zeta");
        }

        @OnCommand(value = "alpha", description = "Alpha")
        public SendMessage alpha() {
            return reply("alpha");
        }

        @OnCommand(value = "mid", description = "Mid")
        public SendMessage mid() {
            return reply("mid");
        }
    }

    public static class Overloads {

        @OnCommand(value = "zz", description = "Zz")
        public SendMessage pick(@Parameter("word") String word) {
            return reply("zz");
        }

        @OnCommand(value = "aa", description = "Aa")
        public SendMessage pick(@Parameter("number") Long number) {
            return reply("aa");
        }
    }

    public static class BaseCommands {

        @OnCommand(value = "base", description = "Base")
        public SendMessage base() {
            return reply("base");
        }
    }

    public static class OverridingCommands extends BaseCommands {

        @Override
        public SendMessage base() {
            return reply("overridden");
        }
    }

    public static class SecondBean {

        @OnCommand(value = "beta", description = "Beta")
        public SendMessage beta() {
            return reply("beta");
        }
    }

    @Order(1)
    public static class OrderedCommands {

        @OnCommand(value = "first", description = "First")
        public SendMessage first() {
            return reply("first");
        }
    }

    @Order(2)
    @BotCommand(value = "second", description = "Second")
    public static class OrderedBotCommand {

        @CommandMethod
        public SendMessage second() {
            return reply("second");
        }
    }

    public static class OrderedInstance implements Ordered {

        @Override
        public int getOrder() {
            return 0;
        }

        @OnCommand(value = "early", description = "Early")
        public SendMessage early() {
            return reply("early");
        }
    }

    public static class PriorityInstance implements PriorityOrdered {

        @Override
        public int getOrder() {
            return 100;
        }

        @OnCommand(value = "urgent", description = "Urgent")
        public SendMessage urgent() {
            return reply("urgent");
        }
    }

    @Configuration(proxyBeanMethods = false)
    public static class OrderedBeanConfiguration {

        @Bean
        @Order(1)
        public SecondBean orderedSecondBean() {
            return new SecondBean();
        }
    }

    public static class DenyGuard implements CommandGuard {

        @Override
        public Mono<Boolean> permits(GuardContext context) {
            return Mono.just(false);
        }
    }

    @Guarded(DenyGuard.class)
    public static class GuardedCommands {

        @OnCommand(value = "vip", description = "VIP")
        public SendMessage vip() {
            return reply("vip");
        }
    }

    @BotCommand(value = "kit", description = "Kit")
    public static class CommandWithMethod {

        @CommandMethod
        public SendMessage kit() {
            return reply("kit");
        }

        @OnCommand(value = "extra", description = "Extra")
        public SendMessage extra() {
            return reply("extra");
        }
    }

    public static class OrderMethod {

        @OnCommand(value = "order", description = "Order")
        public SendMessage order() {
            return reply("order");
        }
    }

    public static class OtherToday {

        @OnCommand(value = "today", description = "Today")
        public SendMessage today() {
            return reply("today");
        }
    }

    public static class HelpMethod {

        @OnCommand(value = "help", description = "Help")
        public SendMessage help() {
            return reply("help");
        }
    }

    public static class SbMethod {

        @OnCommand(value = "sb", description = "Sb")
        public SendMessage sb() {
            return reply("sb");
        }
    }

    public static class OrderWithFallback {

        @OnCommand(value = "order", description = "Orders", arguments = "buy&{product}")
        public SendMessage buy(@Parameter("product") String product) {
            return reply("buy:" + product);
        }

        @CommandFallback("order")
        public SendMessage stale(CommandContext context) {
            return reply("stale:" + String.join("&", context.getAnswers()));
        }
    }

    public static class MisnamedFallback {

        @OnCommand(value = "order", description = "Orders")
        public SendMessage order() {
            return reply("order");
        }

        @CommandFallback("orders")
        public SendMessage stale() {
            return reply("stale");
        }
    }

    public static class TwoFallbacks {

        @OnCommand(value = "order", description = "Orders")
        public SendMessage order() {
            return reply("order");
        }

        @CommandFallback("order")
        public SendMessage first() {
            return reply("first");
        }

        @CommandFallback("order")
        public SendMessage second() {
            return reply("second");
        }
    }

    public static class NamelessFallback {

        @OnCommand(value = "order", description = "Orders")
        public SendMessage order() {
            return reply("order");
        }

        @CommandFallback
        public SendMessage stale() {
            return reply("stale");
        }
    }

    public static class FallbackAndCallback {

        @OnCommand(value = "order", description = "Orders")
        public SendMessage order() {
            return reply("order");
        }

        @CommandFallback("order")
        @OnCallback
        public SendMessage stale() {
            return reply("stale");
        }
    }

    @BotCommand(value = "legacy", description = "Legacy")
    public static class LegacyCommand {

        @CommandMethod(arguments = "go")
        public SendMessage go() {
            return reply("go");
        }

        @CommandFallback("legacy")
        public SendMessage stale() {
            return reply("stale");
        }
    }

    public static class CommandAndNamelessFallback {

        @OnCommand(value = "list", description = "List")
        @CommandFallback
        public SendMessage list() {
            return reply("list");
        }
    }

    public static class FallbackAndCommandMethod {

        @OnCommand(value = "order", description = "Orders")
        public SendMessage order() {
            return reply("order");
        }

        @CommandFallback("order")
        @CommandMethod
        public SendMessage stale() {
            return reply("stale");
        }
    }

    public static class FallbackWithParameter {

        @OnCommand(value = "order", description = "Orders")
        public SendMessage order() {
            return reply("order");
        }

        @CommandFallback("order")
        public SendMessage stale(@Parameter("item") String item) {
            return reply("stale:" + item);
        }
    }

    @BotCommand(value = "legacy", description = "Legacy")
    public static class LegacyWithOtherFallback {

        @CommandMethod(arguments = "go")
        public SendMessage go() {
            return reply("go");
        }

        @CommandFallback("other")
        public SendMessage stale() {
            return reply("stale");
        }
    }

    /** A visible command without a description, for the offline checks. */
    public static class Undescribed {

        @OnCommand("undescribed")
        public SendMessage undescribed() {
            return reply("undescribed");
        }
    }
}

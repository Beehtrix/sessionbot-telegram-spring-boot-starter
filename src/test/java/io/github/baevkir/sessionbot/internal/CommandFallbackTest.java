package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CommandFallback;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.fixtures.FixtureCommandConfig;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.fixtures.OrderCommand.Delivery;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.User;
import reactor.core.publisher.Flux;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SuppressWarnings("removal")
class CommandFallbackTest {

    private AnnotationConfigApplicationContext context;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext(FixtureCommandConfig.class);
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @DisplayName("a tap no template matches goes to the fallback, however many answers it has")
    @Test
    void anUnmatchedTapGoesToTheFallback() {
        var matcher = MethodMatcher.create(new AdminCommand());

        assertThat(methodName(matcher, "/admin?member&5")).contains("stale");
        assertThat(methodName(matcher, "/admin?module&5&mcp&on&extra")).contains("stale");
    }

    @DisplayName("a template that matches wins over the fallback")
    @Test
    void aTemplateWinsOverTheFallback() {
        var matcher = MethodMatcher.create(new AdminCommand());

        assertThat(methodName(matcher, "/admin?rename&Family")).contains("rename");
        assertThat(methodName(matcher, "/admin?rename")).contains("rename");
        assertThat(methodName(matcher, "/admin")).contains("roster");
    }

    @DisplayName("a call without answers goes to the fallback when no method takes none")
    @Test
    void noAnswersGoToTheFallbackWithoutADefaultMethod() {
        assertThat(methodName(MethodMatcher.create(new NoDefaultCommand()), "/nodefault")).contains("stale");
    }

    @DisplayName("the fallback runs with what a command method takes and closes the conversation")
    @Test
    void theFallbackRunsAndClosesTheConversation() {
        var tap = Fixtures.buttonCommandWrapper("/admin?member&5");
        var conversation = ConversationState.forCommand(tap);

        var texts = Flux.from(new DispatcherBotCommand(new AdminCommand(), context).process(conversation))
            .ofType(SendMessage.class).map(SendMessage::getText).collectList().block();

        assertThat(texts).containsExactly("stale:[member, 5]:" + tap.getFrom().getId());
        assertThat(conversation.getState()).isEqualTo(ContextState.close);
    }

    @DisplayName("a fallback named after its own @BotCommand is that command's fallback")
    @Test
    void aFallbackNamedForItsOwnBotCommandIsItsFallback() {
        assertThat(methodName(MethodMatcher.create(new NamedOwnFallback()), "/named?old")).contains("stale");
    }

    @DisplayName("a proxied command's fallback runs through the proxy")
    @Test
    void aProxiedFallbackRunsThroughTheProxy() {
        var adviceCalls = new AtomicInteger();
        var factory = new ProxyFactory(new AdminCommand());
        factory.setProxyTargetClass(true);
        MethodInterceptor counting = invocation -> {
            adviceCalls.incrementAndGet();
            return invocation.proceed();
        };
        factory.addAdvice(counting);

        var result = new CommandsDispatcher(factory.getProxy(), context)
            .invoke(ConversationState.forCommand(Fixtures.buttonCommandWrapper("/admin?member&5")));

        assertThat(result.hasErrors()).isFalse();
        assertThat(Flux.from(result.getInvocation()).ofType(SendMessage.class).map(SendMessage::getText).blockFirst())
            .startsWith("stale:");
        assertThat(adviceCalls).hasValue(1);
    }

    @DisplayName("two fallbacks in one command fail startup")
    @Test
    void twoFallbacksFail() {
        assertThatThrownBy(() -> new CommandsDispatcher(new TwoFallbacks(), context))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("TwoFallbacks")
            .hasMessageContaining("first")
            .hasMessageContaining("second");
    }

    @DisplayName("a method that is both a command method and the fallback fails startup")
    @Test
    void aFallbackThatIsACommandMethodFails() {
        assertThatThrownBy(() -> new CommandsDispatcher(new BothAnnotations(), context))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("BothAnnotations")
            .hasMessageContaining("run");
    }

    @DisplayName("a fallback with a @Parameter fails startup")
    @Test
    void aFallbackWithAParameterFails() {
        assertThatThrownBy(() -> new CommandsDispatcher(new AskingFallback(), context))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Command 'asking', method stale")
            .hasMessageContaining("note");
    }

    @DisplayName("a fallback taking a parameter record fails startup")
    @Test
    void aFallbackTakingARecordFails() {
        assertThatThrownBy(() -> new CommandsDispatcher(new RecordFallback(), context))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Command 'recorded', method stale")
            .hasMessageContaining("@CommandFallback")
            .hasMessageContaining("Delivery");
    }

    @DisplayName("a fallback taking a record without components fails startup too")
    @Test
    void aFallbackTakingAnEmptyRecordFails() {
        assertThatThrownBy(() -> new CommandsDispatcher(new EmptyRecordFallback(), context))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Command 'empty', method stale")
            .hasMessageContaining("Nothing");
    }

    private static Optional<String> methodName(MethodMatcher matcher, String wire) {
        return matcher.getMatchingMethod(ConversationState.forCommand(Fixtures.buttonCommandWrapper(wire)))
            .map(method -> method.getMethod().getName());
    }

    private static SendMessage reply(String text) {
        return SendMessage.builder().chatId(Fixtures.CHAT_ID + "").text(text).build();
    }

    @BotCommand(value = "admin", description = "Admin")
    public static class AdminCommand {

        @CommandMethod
        public SendMessage roster() {
            return reply("roster");
        }

        @CommandMethod(arguments = "rename&{name}")
        public SendMessage rename(@Parameter("name") String name) {
            return reply("rename:" + name);
        }

        @CommandFallback
        public SendMessage stale(CommandContext context, User from) {
            return reply("stale:" + context.getAnswers() + ":" + from.getId());
        }
    }

    @BotCommand(value = "named", description = "Named")
    public static class NamedOwnFallback {

        @CommandMethod(arguments = "go")
        public SendMessage go() {
            return reply("go");
        }

        @CommandFallback("named")
        public SendMessage stale() {
            return reply("stale");
        }
    }

    @BotCommand(value = "nodefault", description = "Nodefault")
    public static class NoDefaultCommand {

        @CommandMethod(arguments = "show")
        public SendMessage show() {
            return reply("show");
        }

        @CommandFallback
        public SendMessage stale() {
            return reply("stale");
        }
    }

    @BotCommand(value = "two", description = "Two")
    public static class TwoFallbacks {

        @CommandFallback
        public SendMessage first() {
            return reply("first");
        }

        @CommandFallback
        public SendMessage second() {
            return reply("second");
        }
    }

    @BotCommand(value = "both", description = "Both")
    public static class BothAnnotations {

        @CommandMethod
        @CommandFallback
        public SendMessage run() {
            return reply("run");
        }
    }

    @BotCommand(value = "asking", description = "Asking")
    public static class AskingFallback {

        @CommandFallback
        public SendMessage stale(@Parameter("note") String note) {
            return reply(note);
        }
    }

    @BotCommand(value = "recorded", description = "Recorded")
    public static class RecordFallback {

        @CommandFallback
        public SendMessage stale(Delivery delivery) {
            return reply(delivery.street());
        }
    }

    @BotCommand(value = "empty", description = "Empty")
    public static class EmptyRecordFallback {

        @CommandFallback
        public SendMessage stale(Nothing nothing) {
            return reply("stale");
        }
    }

    public record Nothing() {
    }
}

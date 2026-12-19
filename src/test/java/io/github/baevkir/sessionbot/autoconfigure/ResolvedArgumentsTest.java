package io.github.baevkir.sessionbot.autoconfigure;

import io.github.baevkir.sessionbot.ArgumentResolver;
import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.annotation.OnCommand;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.annotation.Resolved;
import io.github.baevkir.sessionbot.internal.ArgumentResolvers;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.telegram.telegrambots.longpolling.TelegramBotsLongPollingApplication;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.generics.TelegramClient;
import reactor.core.publisher.Mono;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.baevkir.sessionbot.fixtures.Fixtures.CHAT_ID;
import static org.assertj.core.api.Assertions.assertThat;

class ResolvedArgumentsTest {

    private final ApplicationContextRunner activeRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(SessionBotAutoConfiguration.class))
        .withPropertyValues(
            "sessionbot.telegram.token=test-token",
            "sessionbot.telegram.bot-username=test-bot")
        .withBean(TelegramClient.class, () -> Mockito.mock(TelegramClient.class))
        .withBean(TelegramBotsLongPollingApplication.class,
            () -> Mockito.mock(TelegramBotsLongPollingApplication.class));

    private final ApplicationContextRunner offline = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(SessionBotAutoConfiguration.class,
            SessionBotOfflineAutoConfiguration.class));

    @Test
    void aComponentResolverIsFound() {
        activeRunner.withBean(CallerArgument.class).withBean(CallerCommands.class).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ArgumentResolvers.class).resolves(Caller.class)).isTrue();
        });
    }

    @Test
    void aLambdaBeanResolverIsFound() {
        activeRunner.withUserConfiguration(LambdaResolverConfiguration.class).withBean(CallerCommands.class)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(ArgumentResolvers.class).resolves(Caller.class)).isTrue();
            });
    }

    @Test
    void twoResolversOfOneTypeFail() {
        for (var runner : new ApplicationContextRunner[] {activeRunner, offline}) {
            runner.withBean("callerArgument", CallerArgument.class)
                .withBean("secondCallerArgument", SecondCallerArgument.class)
                .run(context -> assertFails(context, "Caller", "callerArgument", "secondCallerArgument"));
        }
    }

    @Test
    void aResolverWithoutItsTypeFails() {
        offline.withUserConfiguration(RawResolverConfiguration.class)
            .run(context -> assertFails(context, "rawResolver", "the type it resolves"));
    }

    @Test
    void aResolverForAnInjectedTypeFails() {
        offline.withBean("userArgument", UserArgument.class)
            .run(context -> assertFails(context, "userArgument", "User"));
    }

    @Test
    void resolvedWithParameterFails() {
        offline.withBean(ResolvedWithParameter.class)
            .run(context -> assertFails(context, "bad", "caller", "@Resolved", "@Parameter"));
    }

    @Test
    void aResolvedInjectedTypeFails() {
        offline.withBean(ResolvedUser.class)
            .run(context -> assertFails(context, "from", "the library injects"));
    }

    @Test
    void aResolvedRawOptionalFails() {
        offline.withBean(ResolvedRawOptional.class)
            .run(context -> assertFails(context, "caller", "Optional"));
    }

    @Test
    void aResolvedRecordComponentFails() {
        offline.withBean(ResolvedComponent.class)
            .run(context -> assertFails(context, "caller", "Order", "take it as a parameter of the method"));
    }

    @Test
    void aResolvedParameterWithoutAResolverFailsOnline() {
        activeRunner.withBean(CallerCommands.class)
            .run(context -> assertFails(context, "whoami", "Caller", "ArgumentResolver"));
    }

    @Test
    void aResolvedParameterWithoutAResolverStartsOffline() {
        offline.withBean(CallerCommands.class).run(context -> assertThat(context).hasNotFailed());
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

    public record Caller(String name) {
    }

    public static class CallerArgument implements ArgumentResolver<Caller> {

        final AtomicInteger calls = new AtomicInteger();

        @Override
        public Mono<Caller> resolve(CommandContext context) {
            return Mono.fromSupplier(() -> {
                calls.incrementAndGet();
                return new Caller(context.getUser().getUserName());
            });
        }
    }

    public static class SecondCallerArgument implements ArgumentResolver<Caller> {

        @Override
        public Mono<Caller> resolve(CommandContext context) {
            return Mono.just(new Caller("second"));
        }
    }

    public static class UserArgument implements ArgumentResolver<User> {

        @Override
        public Mono<User> resolve(CommandContext context) {
            return Mono.justOrEmpty(context.getUser());
        }
    }

    @Configuration(proxyBeanMethods = false)
    public static class LambdaResolverConfiguration {

        @Bean
        public ArgumentResolver<Caller> callerArgument() {
            return context -> Mono.just(new Caller("lambda"));
        }
    }

    @Configuration(proxyBeanMethods = false)
    public static class RawResolverConfiguration {

        @Bean
        @SuppressWarnings("rawtypes")
        public ArgumentResolver rawResolver() {
            return context -> Mono.empty();
        }
    }

    public static class CallerCommands {

        @OnCommand(value = "whoami", description = "Who am I")
        public SendMessage whoami(@Resolved Caller caller) {
            return reply(caller.name());
        }
    }

    public static class ResolvedWithParameter {

        @OnCommand(value = "bad", description = "Bad")
        public SendMessage bad(@Resolved @Parameter("caller") Caller caller) {
            return reply("bad");
        }
    }

    public static class ResolvedUser {

        @OnCommand(value = "bad", description = "Bad")
        public SendMessage bad(@Resolved User from) {
            return reply("bad");
        }
    }

    public static class ResolvedRawOptional {

        @OnCommand(value = "bad", description = "Bad")
        public SendMessage bad(@Resolved @SuppressWarnings("rawtypes") Optional caller) {
            return reply("bad");
        }
    }

    public record Order(@Resolved Caller caller, @Parameter("item") String item) {
    }

    public static class ResolvedComponent {

        @OnCommand(value = "bad", description = "Bad")
        public SendMessage bad(Order order) {
            return reply("bad");
        }
    }
}

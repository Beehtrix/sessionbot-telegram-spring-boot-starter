package io.github.baevkir.sessionbot.autoconfigure;

import io.github.baevkir.sessionbot.ArgumentResolver;
import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.UpdateWrapper;
import io.github.baevkir.sessionbot.annotation.CallbackAction;
import io.github.baevkir.sessionbot.annotation.CommandFallback;
import io.github.baevkir.sessionbot.annotation.OnCallback;
import io.github.baevkir.sessionbot.annotation.OnCommand;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.annotation.Resolved;
import io.github.baevkir.sessionbot.error.BotCommandException;
import io.github.baevkir.sessionbot.internal.ArgumentResolvers;
import io.github.baevkir.sessionbot.internal.CommandsFactory;
import io.github.baevkir.sessionbot.internal.ConversationState;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.context.annotation.ScopedProxyMode;
import org.telegram.telegrambots.longpolling.TelegramBotsLongPollingApplication;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.generics.TelegramClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.baevkir.sessionbot.fixtures.Fixtures.CHAT_ID;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.buttonCommandWrapper;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.commandWrapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
    void aScopedResolverIsFound() {
        activeRunner.withUserConfiguration(ScopedResolverConfiguration.class).withBean(CallerCommands.class)
            .run(context ->
                assertThat(texts(results(context, "whoami", commandWrapper("/whoami")))).containsExactly("tester"));
    }

    @Test
    void aFactoryBeanResolverIsFound() {
        activeRunner.withUserConfiguration(FactoryBeanResolverConfiguration.class).withBean(CallerCommands.class)
            .run(context ->
                assertThat(texts(results(context, "whoami", commandWrapper("/whoami")))).containsExactly("tester"));
    }

    @Test
    void aResolverOfAGenericTypeFails() {
        offline.withUserConfiguration(GenericResolverConfiguration.class)
            .run(context -> assertFails(context, "namesArgument", "List", "generic"));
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
    void aResolvedGenericTypeFails() {
        offline.withBean(ResolvedGeneric.class)
            .run(context -> assertFails(context, "bad", "numbers", "List", "generic"));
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

    @Test
    void aCommandMethodGetsTheResolvedValue() {
        activeRunner.withBean(CallerArgument.class).withBean(CallerCommands.class).run(context ->
            assertThat(texts(results(context, "whoami", commandWrapper("/whoami")))).containsExactly("tester"));
    }

    @Test
    void aPrimitiveGetsTheValueOfItsBoxedType() {
        activeRunner.withUserConfiguration(CountResolverConfiguration.class).withBean(CountCommands.class)
            .run(context ->
                assertThat(texts(results(context, "count", commandWrapper("/count")))).containsExactly("7"));
    }

    @Test
    void anActionHandlerGetsTheResolvedValue() {
        activeRunner.withBean(CallerArgument.class).withBean(ResolvedHandlers.class).run(context ->
            assertThat(texts(results(context, "rv", buttonCommandWrapper("/rv?7")))).containsExactly("7:tester"));
    }

    @Test
    void aFallbackGetsTheResolvedValue() {
        activeRunner.withBean(CallerArgument.class).withBean(ResolvedHandlers.class).run(context ->
            assertThat(texts(results(context, "pick", buttonCommandWrapper("/pick?old"))))
                .containsExactly("stale:tester"));
    }

    @Test
    void twoParametersOfOneTypeResolveOnce() {
        activeRunner.withBean(CallerArgument.class).withBean(ResolvedHandlers.class).run(context -> {
            assertThat(texts(results(context, "twice", commandWrapper("/twice")))).containsExactly("tester:tester");
            assertThat(context.getBean(CallerArgument.class).calls).hasValue(1);
        });
    }

    @Test
    void anAskingStepDoesNotResolve() {
        activeRunner.withBean(CallerArgument.class).withBean(ResolvedHandlers.class).run(context -> {
            var calls = context.getBean(CallerArgument.class).calls;
            texts(results(context, "greet", commandWrapper("/greet")));
            assertThat(calls).hasValue(0);
            assertThat(texts(results(context, "greet", commandWrapper("/greet?Bob")))).containsExactly("Bob:tester");
            assertThat(calls).hasValue(1);
        });
    }

    @Test
    void anEmptyResultFailsTheUpdate() {
        activeRunner.withBean(EmptyGuestArgument.class).withBean(GuestCommands.class).run(context ->
            assertThatThrownBy(() -> texts(results(context, "guest", commandWrapper("/guest"))))
                .isInstanceOf(BotCommandException.class)
                .cause().hasMessageContaining("Guest").hasMessageContaining("gave no value"));
    }

    @Test
    void anOptionalTakesAnEmptyResult() {
        activeRunner.withBean(EmptyGuestArgument.class).withBean(GuestCommands.class).run(context ->
            assertThat(texts(results(context, "maybe", commandWrapper("/maybe")))).containsExactly("none"));
    }

    @Test
    void aResolverErrorFailsTheUpdate() {
        activeRunner.withBean(BrokenArgument.class).withBean(BrokenCommands.class).run(context ->
            assertThatThrownBy(() -> texts(results(context, "broken", commandWrapper("/broken"))))
                .isInstanceOf(BotCommandException.class)
                .hasRootCauseMessage("db down"));
    }

    private static Flux<? extends PartialBotApiMethod<?>> results(AssertableApplicationContext context, String command,
                                                                   UpdateWrapper update) {
        var registered = context.getBean(CommandsFactory.class).getCommand(command);
        return Flux.from(registered.process(ConversationState.forCommand(update)));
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

    public record Guest(String name) {
    }

    public static class EmptyGuestArgument implements ArgumentResolver<Guest> {

        @Override
        public Mono<Guest> resolve(CommandContext context) {
            return Mono.empty();
        }
    }

    public record Broken(String name) {
    }

    public static class BrokenArgument implements ArgumentResolver<Broken> {

        @Override
        public Mono<Broken> resolve(CommandContext context) {
            return Mono.error(new IllegalStateException("db down"));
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
    public static class ScopedResolverConfiguration {

        @Bean
        @Scope(value = "prototype", proxyMode = ScopedProxyMode.TARGET_CLASS)
        public CallerArgument callerArgument() {
            return new CallerArgument();
        }
    }

    @Configuration(proxyBeanMethods = false)
    public static class FactoryBeanResolverConfiguration {

        @Bean
        public CallerArgumentFactory callerArgument() {
            return new CallerArgumentFactory();
        }
    }

    public static class CallerArgumentFactory implements FactoryBean<CallerArgument> {

        @Override
        public CallerArgument getObject() {
            return new CallerArgument();
        }

        @Override
        public Class<?> getObjectType() {
            return CallerArgument.class;
        }
    }

    @Configuration(proxyBeanMethods = false)
    public static class GenericResolverConfiguration {

        @Bean
        public ArgumentResolver<List<String>> namesArgument() {
            return context -> Mono.just(List.of("tester"));
        }
    }

    @Configuration(proxyBeanMethods = false)
    public static class CountResolverConfiguration {

        @Bean
        public ArgumentResolver<Integer> countArgument() {
            return context -> Mono.just(7);
        }
    }

    public static class CountCommands {

        @OnCommand(value = "count", description = "Count")
        public SendMessage count(@Resolved int count) {
            return reply(String.valueOf(count));
        }
    }

    public static class ResolvedGeneric {

        @OnCommand(value = "bad", description = "Bad")
        public SendMessage bad(@Resolved List<Integer> numbers) {
            return reply(String.valueOf(numbers));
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

    @CallbackAction("rv")
    public record Reveal(String id) {
    }

    public static class ResolvedHandlers {

        @OnCallback
        public SendMessage reveal(Reveal action, @Resolved Caller caller) {
            return reply(action.id() + ":" + caller.name());
        }

        @OnCommand(value = "pick", description = "Pick", arguments = "go")
        public SendMessage go() {
            return reply("go");
        }

        @CommandFallback("pick")
        public SendMessage stale(@Resolved Caller caller) {
            return reply("stale:" + caller.name());
        }

        @OnCommand(value = "twice", description = "Twice")
        public SendMessage twice(@Resolved Caller caller, @Resolved Optional<Caller> again) {
            return reply(caller.name() + ":" + again.map(Caller::name).orElse("none"));
        }

        @OnCommand(value = "greet", description = "Greet")
        public SendMessage greet(@Parameter("name") String name, @Resolved Caller caller) {
            return reply(name + ":" + caller.name());
        }
    }

    public static class GuestCommands {

        @OnCommand(value = "guest", description = "Guest")
        public SendMessage guest(@Resolved Guest guest) {
            return reply(guest.name());
        }

        @OnCommand(value = "maybe", description = "Maybe")
        public SendMessage maybe(@Resolved Optional<Guest> guest) {
            return reply(guest.map(Guest::name).orElse("none"));
        }
    }

    public static class BrokenCommands {

        @OnCommand(value = "broken", description = "Broken")
        public SendMessage broken(@Resolved Broken broken) {
            return reply(broken.name());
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

package io.github.baevkir.sessionbot.autoconfigure;

import io.github.baevkir.sessionbot.internal.CommandsSessionBot;
import io.github.baevkir.sessionbot.AuthInterceptor;
import io.github.baevkir.sessionbot.FileDownloader;
import io.github.baevkir.sessionbot.SelfDeletingMessages;
import io.github.baevkir.sessionbot.MessageSender;
import io.github.baevkir.sessionbot.internal.DeletionTimers;
import io.github.baevkir.sessionbot.internal.TimedSelfDeletingMessages;
import io.github.baevkir.sessionbot.internal.ExecutorMessageSender;
import io.github.baevkir.sessionbot.internal.CommandsFactory;
import io.github.baevkir.sessionbot.internal.HelpCommand;
import io.github.baevkir.sessionbot.render.ParameterRenderer;
import io.github.baevkir.sessionbot.render.ParameterRequest;
import io.github.baevkir.sessionbot.error.BotAuthErrorHandler;
import io.github.baevkir.sessionbot.error.BotCommandErrorHandler;
import io.github.baevkir.sessionbot.internal.ErrorHandlerFactory;
import io.github.baevkir.sessionbot.guard.GuardDeniedHandler;
import io.github.baevkir.sessionbot.menu.CommandMenuService;
import io.github.baevkir.sessionbot.error.ErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import io.github.baevkir.sessionbot.internal.MessageScreenSender;
import io.github.baevkir.sessionbot.screen.ScreenSender;
import org.telegram.telegrambots.longpolling.TelegramBotsLongPollingApplication;
import org.telegram.telegrambots.meta.generics.TelegramClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import io.github.baevkir.sessionbot.GetUpdatesFactory;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import java.util.function.Function;
import org.telegram.telegrambots.meta.api.methods.updates.GetUpdates;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import io.github.baevkir.sessionbot.handler.UpdateHandler;
import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.screen.Screen;
import io.github.baevkir.sessionbot.text.Text;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import reactor.test.StepVerifier;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.handler.Reply;
import io.github.baevkir.sessionbot.handler.ReplyHandler;
import io.github.baevkir.sessionbot.handler.TextRouter;
import io.github.baevkir.sessionbot.internal.TelegramUpdateHandler;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings("removal")
class SessionBotAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(SessionBotAutoConfiguration.class));

    // Required properties present plus mocked client + long-polling app so the context
    // builds without real network: registerBot never runs and the startup SetMyCommands
    // call hits the mocked client.
    private final ApplicationContextRunner activeRunner = runner
            .withPropertyValues(
                    "sessionbot.telegram.token=test-token",
                    "sessionbot.telegram.bot-username=test-bot")
            .withBean(TelegramClient.class, () -> Mockito.mock(TelegramClient.class))
            .withBean(TelegramBotsLongPollingApplication.class,
                    () -> Mockito.mock(TelegramBotsLongPollingApplication.class));

    @Test
    void backsOffWhenTelegramPropertiesAbsent() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(CommandsSessionBot.class);
        });
    }

    @Test
    void activatesWhenTelegramPropertiesPresent() {
        activeRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(CommandsSessionBot.class);
            assertThat(context).hasSingleBean(HelpCommand.class);
            assertThat(context).hasSingleBean(CommandsFactory.class);
            assertThat(context).hasSingleBean(AuthInterceptor.class);
            assertThat(context).hasSingleBean(ErrorHandlerFactory.class);
            assertThat(context).hasSingleBean(BotCommandErrorHandler.class);
            assertThat(context).hasSingleBean(BotAuthErrorHandler.class);
            assertThat(context).hasSingleBean(FileDownloader.class);
            assertThat(context).hasBean("defaultParameterRenderer");
            assertThat(context).hasBean("textParameterRenderer");
            assertThat(context).hasBean("booleanParameterRenderer");
            assertThat(context).hasBean("dateParameterRenderer");
            assertThat(context).hasBean("timeParameterRenderer");
            assertThat(context.getBeansOfType(ParameterRenderer.class)).hasSize(5);
        });
    }

    @Test
    void allowsDownstreamToOverrideConditionalBeans() {
        AuthInterceptor custom = request -> Mono.just(false);
        activeRunner.withBean(AuthInterceptor.class, () -> custom).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(AuthInterceptor.class);
            assertThat(context.getBean(AuthInterceptor.class)).isSameAs(custom);
        });
    }

    @Test
    void aBadTemplateFailsStartup() {
        activeRunner.withBean(UnplacedCommand.class).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                .hasMessageContaining("Command 'unplaced', method buy")
                .hasMessageContaining("product");
        });
    }

    @Test
    void allowedUpdatesReachGetUpdates() {
        activeRunner.withPropertyValues("sessionbot.telegram.allowed-updates=message,callback_query,chat_member")
            .run(context -> assertThat(getUpdates(context).create(0).getAllowedUpdates())
                .containsExactly("message", "callback_query", "chat_member"));
    }

    @Test
    void noAllowedUpdatesIsAnEmptyList() {
        activeRunner.run(context -> assertThat(getUpdates(context).create(0).getAllowedUpdates()).isEmpty());
    }

    @Test
    void anUnknownUpdateNameFailsStartup() {
        activeRunner.withPropertyValues("sessionbot.telegram.allowed-updates=message,mesage").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("mesage");
        });
    }

    @Test
    void anAppsGetUpdatesWins() {
        GetUpdatesFactory own = lastUpdateId -> GetUpdates.builder().offset(lastUpdateId + 1).limit(1).build();
        activeRunner.withBean(GetUpdatesFactory.class, () -> own)
            .run(context -> assertThat(context.getBean(GetUpdatesFactory.class)).isSameAs(own));
    }

    @Test
    void noFunctionBeanIsExposed() {
        activeRunner.run(context -> assertThat(context.getBeansOfType(Function.class)).isEmpty());
    }

    private static GetUpdatesFactory getUpdates(AssertableApplicationContext context) {
        return context.getBean(GetUpdatesFactory.class)::create;
    }

    @Test
    void anUpdateHandlerBeanIsWired() {
        UpdateHandler edits = new UpdateHandler() {
            @Override
            public boolean supports(Update update) {
                return update.hasEditedMessage();
            }

            @Override
            public Mono<SendMessage> handle(CommandContext context, Update update) {
                return Mono.empty();
            }
        };
        activeRunner.withBean(UpdateHandler.class, () -> edits).run(context ->
            assertThat(context.getBean(TelegramUpdateHandler.class)
                .wants(Fixtures.editedMessageUpdate(1, Fixtures.CHAT_ID, 100, "x"))).isTrue());
    }

    @Test
    void aCommandTakingTheScreenSenderStarts() {
        activeRunner.withBean(ListsCommand.class).run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void anAppBeanNamedLikeAnInternalOneStarts() {
        activeRunner.withBean("screenRenderer", Object.class, Object::new)
            .withBean("responseExecutor", Object.class, Object::new)
            .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void registersAScreenSender() {
        activeRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ScreenSender.class)).isInstanceOf(MessageScreenSender.class);
        });
    }

    @Test
    void registersAMessageSender() {
        activeRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(MessageSender.class);
            assertThat(context.getBean(MessageSender.class)).isInstanceOf(ExecutorMessageSender.class);
        });
    }

    @Test
    void aMessageSenderOfTheAppWins() {
        MessageSender appSender = Mockito.mock(MessageSender.class);
        activeRunner.withBean(MessageSender.class, () -> appSender).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(MessageSender.class);
            assertThat(context.getBean(MessageSender.class)).isSameAs(appSender);
        });
    }

    @Test
    void registersSelfDeletingMessages() {
        activeRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(SelfDeletingMessages.class);
            assertThat(context.getBean(SelfDeletingMessages.class)).isInstanceOf(TimedSelfDeletingMessages.class);
            assertThat(context).hasSingleBean(DeletionTimers.class);
        });
    }

    @Test
    void aSelfDeletingMessagesOfTheAppWins() {
        SelfDeletingMessages appSelfDeleting = Mockito.mock(SelfDeletingMessages.class);
        activeRunner.withBean(SelfDeletingMessages.class, () -> appSelfDeleting).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SelfDeletingMessages.class)).isSameAs(appSelfDeleting);
        });
    }

    @Test
    void aClosingContextLooksUpNoLabel() {
        var lookups = new java.util.concurrent.atomic.AtomicInteger();
        var beforeClose = new java.util.concurrent.atomic.AtomicInteger();
        io.github.baevkir.sessionbot.i18n.LocaleProvider counting = user -> {
            lookups.incrementAndGet();
            return java.util.Locale.ENGLISH;
        };
        activeRunner.withBean(io.github.baevkir.sessionbot.i18n.LocaleProvider.class, () -> counting)
            .run(context -> {
                assertThat(context).hasNotFailed();
                beforeClose.set(lookups.get());
            });

        assertThat(lookups.get()).isEqualTo(beforeClose.get());
    }

    @Test
    void allowsDownstreamToOverrideDefaultParameterRenderer() {
        ParameterRenderer custom = request -> Mono.empty();
        activeRunner.withBean("defaultParameterRenderer", ParameterRenderer.class, () -> custom).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean("defaultParameterRenderer", ParameterRenderer.class)).isSameAs(custom);
        });
    }

    @Test
    void registersADefaultGuardDeniedHandler() {
        activeRunner.run(context -> assertThat(context).hasSingleBean(GuardDeniedHandler.class));
    }

    @Test
    void allowsDownstreamToOverrideTheGuardDeniedHandler() {
        GuardDeniedHandler custom = context -> Mono.empty();
        activeRunner.withBean(GuardDeniedHandler.class, () -> custom).run(context ->
            assertThat(context.getBean(GuardDeniedHandler.class)).isSameAs(custom));
    }

    @Test
    void registersACommandMenuService() {
        activeRunner.run(context -> assertThat(context).hasSingleBean(CommandMenuService.class));
    }

    @Test
    void aReplyHandlerBeanIsTheOneTheDispatcherAsks() {
        AtomicReference<String> claimed = new AtomicReference<>();
        ReplyHandler handler = (context, text) -> {
            claimed.set(text);
            return Mono.just(Reply.silent());
        };
        activeRunner.withBean(ReplyHandler.class, () -> handler).run(context -> {
            TelegramUpdateHandler dispatcher = context.getBean(TelegramUpdateHandler.class);

            StepVerifier.create(dispatcher.handleUpdates(Flux.just(
                    Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "відповідь")))))
                .verifyComplete();

            assertThat(claimed.get()).isEqualTo("відповідь");
        });
    }

    @Test
    void aTextRouterBeanIsWiredIntoTheHandler() {
        AtomicReference<String> routed = new AtomicReference<>();
        TextRouter router = (context, text, options) -> {
            routed.set(text);
            return Mono.empty();
        };
        activeRunner.withBean(TextRouter.class, () -> router).run(context -> {
            TelegramUpdateHandler dispatcher = context.getBean(TelegramUpdateHandler.class);

            StepVerifier.create(dispatcher.handleUpdates(Flux.just(
                    Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "запиши борщ")))))
                .expectNextCount(1)
                .verifyComplete();

            assertThat(routed.get()).isEqualTo("запиши борщ");
        });
    }

    @Test
    void callbackAnswerTimeoutBinds() {
        activeRunner.run(context -> assertThat(context.getBean(SessionBotProperties.class).getCallbackAnswerTimeout())
                .isEqualTo(Duration.ofSeconds(3)));
        activeRunner.withPropertyValues("sessionbot.telegram.callback-answer-timeout=5s")
                .run(context -> assertThat(context.getBean(SessionBotProperties.class).getCallbackAnswerTimeout())
                        .isEqualTo(Duration.ofSeconds(5)));
    }

    @Test
    void lateAnswerTtlBinds() {
        activeRunner.run(context -> assertThat(context.getBean(SessionBotProperties.class).getLateAnswerTtl())
                .isEqualTo(Duration.ofMinutes(1)));
        activeRunner.withPropertyValues("sessionbot.telegram.late-answer-ttl=30s")
                .run(context -> assertThat(context.getBean(SessionBotProperties.class).getLateAnswerTtl())
                        .isEqualTo(Duration.ofSeconds(30)));
    }

    @Test
    void registrationMaxBackoffBinds() {
        activeRunner.run(context -> assertThat(context.getBean(SessionBotProperties.class).getRegistrationMaxBackoff())
                .isEqualTo(Duration.ofMinutes(5)));
        activeRunner.withPropertyValues("sessionbot.telegram.registration-max-backoff=30s")
                .run(context -> assertThat(context.getBean(SessionBotProperties.class).getRegistrationMaxBackoff())
                        .isEqualTo(Duration.ofSeconds(30)));
    }

    @Test
    void refusalTtlBinds() {
        activeRunner.run(context -> assertThat(context.getBean(SessionBotProperties.class).getRefusalTtl())
                .isEqualTo(Duration.ofMinutes(1)));
        activeRunner.withPropertyValues("sessionbot.telegram.refusal-ttl=30s")
                .run(context -> assertThat(context.getBean(SessionBotProperties.class).getRefusalTtl())
                        .isEqualTo(Duration.ofSeconds(30)));
    }

    @Test
    void timeZoneAndQuickAnswersBind() {
        activeRunner.run(context -> {
            var properties = context.getBean(SessionBotProperties.class);
            assertThat(properties.getTimeZone()).isEqualTo(ZoneId.systemDefault());
            assertThat(properties.isQuickAnswers()).isTrue();
        });
        activeRunner.withPropertyValues("sessionbot.telegram.time-zone=Europe/Kyiv", "sessionbot.telegram.quick-answers=false")
                .run(context -> {
                    var properties = context.getBean(SessionBotProperties.class);
                    assertThat(properties.getTimeZone()).isEqualTo(ZoneId.of("Europe/Kyiv"));
                    assertThat(properties.isQuickAnswers()).isFalse();
                });
    }

    @Test
    void anUnknownTimeZoneFailsStartup() {
        activeRunner.withPropertyValues("sessionbot.telegram.time-zone=Mars/Base").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("sessionbot.telegram.time-zone");
        });
    }

    @Test
    void theQuickAnswersSwitchReachesTheDateRenderer() {
        activeRunner.withPropertyValues("sessionbot.telegram.quick-answers=false").run(context -> {
            var request = ParameterRequest.builder().context(Fixtures.contextFor("/order"))
                    .index(0).text("Date").parameterType(LocalDate.class).required(true).build();

            var prompt = (SendMessage) Mono.from(context.getBean("dateParameterRenderer", ParameterRenderer.class)
                    .render(request)).block();

            var rows = ((InlineKeyboardMarkup) prompt.getReplyMarkup()).getKeyboard();
            assertThat(rows.getFirst().getFirst().getText()).matches("\\p{L}+ \\d{4}");
        });
    }

    @Test
    void theQuickAnswersSwitchReachesTheTimeRenderer() {
        activeRunner.withPropertyValues("sessionbot.telegram.quick-answers=false").run(context -> {
            var request = ParameterRequest.builder().context(Fixtures.contextFor("/order"))
                    .index(0).text("Time").parameterType(LocalTime.class).required(true).build();

            var prompt = (SendMessage) Mono.from(context.getBean("timeParameterRenderer", ParameterRenderer.class)
                    .render(request)).block();

            var rows = ((InlineKeyboardMarkup) prompt.getReplyMarkup()).getKeyboard();
            assertThat(rows.getFirst().getFirst().getText()).isEqualTo("00");
        });
    }

    @Test
    void theTimeZoneReachesTheDateRenderer() {
        var furthestBehind = LocalDate.parse(firstQuickAnswer("Etc/GMT+12", "dateParameterRenderer", LocalDate.class));
        var furthestAhead = LocalDate.parse(firstQuickAnswer("Etc/GMT-14", "dateParameterRenderer", LocalDate.class));

        assertThat(furthestAhead).isAfter(furthestBehind);
    }

    @Test
    void theTimeZoneReachesTheTimeRenderer() {
        var furthestBehind = LocalTime.parse(firstQuickAnswer("Etc/GMT+12", "timeParameterRenderer", LocalTime.class));
        var furthestAhead = LocalTime.parse(firstQuickAnswer("Etc/GMT-14", "timeParameterRenderer", LocalTime.class));

        // the zones are 26 hours apart, two on the clock face, give or take a minute between the renders
        assertThat(Math.floorMod(Duration.between(furthestBehind, furthestAhead).toMinutes(), 24 * 60)).isBetween(120, 121);
    }

    private String firstQuickAnswer(String timeZone, String rendererName, Class<?> parameterType) {
        AtomicReference<String> answer = new AtomicReference<>();
        activeRunner.withPropertyValues("sessionbot.telegram.time-zone=" + timeZone).run(context -> {
            var request = ParameterRequest.builder().context(Fixtures.contextFor("/order"))
                    .index(0).text("When").parameterType(parameterType).required(true).build();

            var prompt = (SendMessage) Mono.from(context.getBean(rendererName, ParameterRenderer.class)
                    .render(request)).block();

            var rows = ((InlineKeyboardMarkup) prompt.getReplyMarkup()).getKeyboard();
            answer.set(rows.getFirst().getFirst().getCallbackData());
        });
        return answer.get();
    }

    @Test
    void anErrorHandlerMayDependOnABeanThatSends() {
        activeRunner.withUserConfiguration(PopupsConfiguration.class)
                .run(context -> assertThat(context).hasNotFailed().hasSingleBean(PopupErrorHandler.class));
    }

    @Test
    void aCommandMayDependOnABeanThatSetsMenus() {
        activeRunner.withUserConfiguration(MenusConfiguration.class)
                .run(context -> assertThat(context).hasNotFailed().hasSingleBean(MenuCommand.class));
    }

    @BotCommand(value = "lists", description = "Lists")
    public static class ListsCommand {

        private final ScreenSender screens;

        public ListsCommand(ScreenSender screens) {
            this.screens = screens;
        }

        @CommandMethod
        public Mono<Message> show(CommandContext context) {
            return screens.onCard(context, Screen.of(Text.of("Lists")));
        }
    }

    @BotCommand(value = "unplaced", description = "Unplaced")
    public static class UnplacedCommand {

        @CommandMethod(arguments = "buy")
        public Mono<Message> buy(@Parameter("product") String product) {
            return Mono.empty();
        }
    }

    /** An app bean that sends, and an error handler that replies through it. */
    @Configuration(proxyBeanMethods = false)
    static class PopupsConfiguration {

        @Bean
        Popups popups(MessageSender messageSender, SelfDeletingMessages selfDeletingMessages) {
            return new Popups(messageSender, selfDeletingMessages);
        }

        @Bean
        PopupErrorHandler popupErrorHandler(Popups popups) {
            return new PopupErrorHandler(popups);
        }
    }

    record Popups(MessageSender messageSender, SelfDeletingMessages selfDeletingMessages) {
    }

    record PopupErrorHandler(Popups popups) implements ErrorHandler<IllegalStateException> {

        @Override
        public Mono<? extends PartialBotApiMethod<?>> handle(IllegalStateException exception) {
            return Mono.empty();
        }
    }

    /** An app bean that sets menus, and a command that uses it. */
    @Configuration(proxyBeanMethods = false)
    static class MenusConfiguration {

        @Bean
        MenuReconciler menuReconciler(CommandMenuService menus) {
            return new MenuReconciler(menus);
        }

        @Bean
        MenuCommand menuCommand(MenuReconciler reconciler) {
            return new MenuCommand(reconciler);
        }
    }

    record MenuReconciler(CommandMenuService menus) {
    }

    @BotCommand(value = "menu", description = "Menu")
    public static class MenuCommand {

        private final MenuReconciler reconciler;

        public MenuCommand(MenuReconciler reconciler) {
            this.reconciler = reconciler;
        }

        @CommandMethod
        public Mono<Message> show() {
            return Mono.empty();
        }
    }
}

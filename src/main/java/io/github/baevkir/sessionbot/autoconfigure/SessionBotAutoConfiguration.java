package io.github.baevkir.sessionbot.autoconfigure;

import io.github.baevkir.sessionbot.render.BooleanParameterRenderer;
import io.github.baevkir.sessionbot.render.CompositeParameterRenderer;
import io.github.baevkir.sessionbot.render.DateParameterRenderer;
import io.github.baevkir.sessionbot.render.ParameterRenderer;
import io.github.baevkir.sessionbot.render.TextParameterRenderer;
import io.github.baevkir.sessionbot.render.TimeParameterRenderer;
import io.github.baevkir.sessionbot.internal.ArgumentResolvers;
import io.github.baevkir.sessionbot.internal.HandlerMethods;
import io.github.baevkir.sessionbot.internal.BotRegistration;
import io.github.baevkir.sessionbot.internal.CallbackAnswers;
import io.github.baevkir.sessionbot.internal.MessageScreenSender;
import io.github.baevkir.sessionbot.internal.ResponseExecutor;
import io.github.baevkir.sessionbot.internal.ScreenRenderer;
import io.github.baevkir.sessionbot.screen.ScreenSender;
import io.github.baevkir.sessionbot.internal.CommandsSessionBot;
import io.github.baevkir.sessionbot.internal.DefaultMenu;
import io.github.baevkir.sessionbot.FileDownloader;
import io.github.baevkir.sessionbot.GetUpdatesFactory;
import io.github.baevkir.sessionbot.InboundUpdateBus;
import io.github.baevkir.sessionbot.MessageExecutor;
import io.github.baevkir.sessionbot.SelfDeletingMessages;
import io.github.baevkir.sessionbot.MessageSender;
import io.github.baevkir.sessionbot.OutboundMessageBus;
import io.github.baevkir.sessionbot.internal.SinkInboundUpdateBus;
import io.github.baevkir.sessionbot.internal.SinkOutboundMessageBus;
import io.github.baevkir.sessionbot.internal.TelegramClientMessageExecutor;
import io.github.baevkir.sessionbot.internal.TelegramFileDownloader;
import io.github.baevkir.sessionbot.internal.TelegramUpdateHandler;
import io.github.baevkir.sessionbot.AuthInterceptor;
import io.github.baevkir.sessionbot.internal.CommandsFactory;
import io.github.baevkir.sessionbot.internal.HelpCommand;
import io.github.baevkir.sessionbot.internal.RegisteredCommand;
import io.github.baevkir.sessionbot.internal.DispatcherBotCommand;
import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.handler.ContactHandler;
import io.github.baevkir.sessionbot.handler.DocumentHandler;
import io.github.baevkir.sessionbot.error.BotAuthErrorHandler;
import io.github.baevkir.sessionbot.error.BotCommandErrorHandler;
import io.github.baevkir.sessionbot.error.ErrorHandler;
import io.github.baevkir.sessionbot.internal.ErrorHandlerFactory;
import io.github.baevkir.sessionbot.internal.DeletionTimers;
import io.github.baevkir.sessionbot.internal.ExecutorMessageSender;
import io.github.baevkir.sessionbot.internal.TimedSelfDeletingMessages;
import io.github.baevkir.sessionbot.guard.GuardDeniedHandler;
import io.github.baevkir.sessionbot.internal.HelpGuardDeniedHandler;
import io.github.baevkir.sessionbot.i18n.BotLabels;
import io.github.baevkir.sessionbot.i18n.ConfiguredLocaleProvider;
import io.github.baevkir.sessionbot.i18n.LocaleProvider;
import io.github.baevkir.sessionbot.menu.CommandMenuService;
import io.github.baevkir.sessionbot.handler.PhotoHandler;
import io.github.baevkir.sessionbot.handler.ReplyHandler;
import io.github.baevkir.sessionbot.handler.TextHandler;
import io.github.baevkir.sessionbot.handler.TextRouter;
import io.github.baevkir.sessionbot.handler.UpdateHandler;
import io.github.baevkir.sessionbot.handler.BotMembershipHandler;
import okhttp3.OkHttpClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.telegram.telegrambots.client.okhttp.OkHttpTelegramClient;
import org.telegram.telegrambots.longpolling.TelegramBotsLongPollingApplication;
import org.telegram.telegrambots.longpolling.util.DefaultGetUpdatesGenerator;
import io.github.baevkir.sessionbot.internal.UpdateKinds;
import org.telegram.telegrambots.meta.generics.TelegramClient;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Auto-configuration for the session bot. Activates when {@code sessionbot.telegram.token}
 * and {@code bot-username} are set, wiring the bot, its {@link TelegramClient} and
 * long-polling registration, command dispatch, parameter renderers, auth and error
 * handling. Most beans are {@code @ConditionalOnMissingBean} so a consuming app can override
 * any of them by declaring its own. Without the two properties {@link SessionBotOfflineAutoConfiguration}
 * applies instead.
 */
@AutoConfiguration
@ConditionalOnSessionBot
@EnableConfigurationProperties(SessionBotProperties.class)
public class SessionBotAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public TelegramClient telegramClient(SessionBotProperties properties) {
        return new OkHttpTelegramClient(properties.getToken());
    }

    @Bean
    @ConditionalOnMissingBean
    public FileDownloader fileDownloader(SessionBotProperties properties) {
        OkHttpClient files = TelegramFileDownloader.httpClient(properties.getFileTimeout());
        return new TelegramFileDownloader(new OkHttpTelegramClient(files, properties.getToken()),
                files.connectionPool()::evictAll);
    }

    @Bean
    @ConditionalOnMissingBean
    public MessageExecutor messageExecutor(TelegramClient telegramClient, ErrorHandlerFactory errorHandler) {
        return new TelegramClientMessageExecutor(telegramClient, errorHandler);
    }

    @Bean
    @ConditionalOnMissingBean
    public MessageSender messageSender(MessageExecutor messageExecutor) {
        return new ExecutorMessageSender(messageExecutor);
    }

    @Bean
    public DeletionTimers deletionTimers(MessageSender messageSender) {
        return new DeletionTimers(messageSender, Schedulers.parallel());
    }

    @Bean
    @ConditionalOnMissingBean
    public SelfDeletingMessages selfDeletingMessages(MessageSender messageSender, DeletionTimers deletionTimers,
                                                     BotLabels botLabels, ScreenRenderer screenRenderer) {
        return new TimedSelfDeletingMessages(messageSender, deletionTimers, botLabels, screenRenderer);
    }

    @Bean
    @ConditionalOnMissingBean
    public OutboundMessageBus outboundMessageBus() {
        return new SinkOutboundMessageBus();
    }

    @Bean
    @ConditionalOnMissingBean
    public GuardDeniedHandler guardDeniedHandler(HelpCommand helpCommand) {
        return new HelpGuardDeniedHandler(helpCommand);
    }

    /** The commands are looked up on first use, so that a command may depend on this service. */
    @Bean
    @ConditionalOnMissingBean
    public CommandMenuService commandMenuService(ObjectProvider<CommandsFactory> commandsFactory,
                                                 MessageExecutor messageExecutor) {
        return new CommandMenuService(commandsFactory::getObject, messageExecutor);
    }

    @Bean
    @ConditionalOnMissingBean
    public TelegramUpdateHandler telegramUpdateHandler(
            CommandsFactory commandsFactory,
            AuthInterceptor authInterceptor,
            MessageExecutor messageExecutor,
            ObjectProvider<DocumentHandler> documentHandlers,
            ObjectProvider<ContactHandler> contactHandlers,
            ObjectProvider<TextHandler> textHandlers,
            ObjectProvider<PhotoHandler> photoHandlers,
            SessionBotProperties properties,
            GuardDeniedHandler guardDeniedHandler,
            ObjectProvider<ReplyHandler> replyHandlers,
            ObjectProvider<TextRouter> textRouters,
            DeletionTimers deletionTimers,
            ObjectProvider<UpdateHandler> updateHandlers,
            ObjectProvider<BotMembershipHandler> membershipHandlers,
            BotLabels botLabels,
            ResponseExecutor responseExecutor) {
        return new TelegramUpdateHandler(commandsFactory, authInterceptor, messageExecutor,
            documentHandlers.orderedStream().toList(),
            contactHandlers.orderedStream().toList(),
            textHandlers.orderedStream().toList(),
            photoHandlers.orderedStream().toList(),
            properties.getPermitCommands(),
            guardDeniedHandler,
            properties.getBotUsername(),
            replyHandlers.orderedStream().toList(),
            textRouters.orderedStream().toList(),
            deletionTimers,
            new CallbackAnswers(messageExecutor, properties.getCallbackAnswerTimeout(), properties.getLateAnswerTtl(),
                Schedulers.boundedElastic()),
            updateHandlers.orderedStream().toList(),
            membershipHandlers.orderedStream().toList(),
            botLabels,
            properties.getChatIdleTtl(),
            Clock.systemUTC(),
            responseExecutor,
            properties.getRefusalTtl());
    }

    @Bean
    @ConditionalOnMissingBean
    public InboundUpdateBus inboundUpdateBus(SessionBotProperties properties) {
        return new SinkInboundUpdateBus(properties.getChatIdleTtl());
    }

    @Bean
    public CommandsSessionBot bot(
            ErrorHandlerFactory errorHandler,
            MessageExecutor messageExecutor,
            OutboundMessageBus outboundMessageBus,
            TelegramUpdateHandler telegramUpdateHandler,
            InboundUpdateBus inboundUpdateBus,
            SessionBotProperties properties) {
        return new CommandsSessionBot(errorHandler, messageExecutor,
            outboundMessageBus, telegramUpdateHandler, inboundUpdateBus, properties.getMaxConcurrentChats());
    }

    /** Sent once the context has started, so it lists the {@code @OnCommand} methods. */
    @Bean
    public DefaultMenu sessionbotDefaultMenu(CommandsFactory commandsFactory, MessageExecutor messageExecutor) {
        return new DefaultMenu(commandsFactory, messageExecutor);
    }


    @Bean
    @SuppressWarnings("removal")
    public List<RegisteredCommand> reactiveBotCommand(ApplicationContext applicationContext) {
        return applicationContext.getBeansWithAnnotation(BotCommand.class)
                .values()
                .stream()
                .map(handler -> new DispatcherBotCommand(handler, applicationContext))
                .collect(Collectors.toList());
    }

    @Bean
    public HelpCommand helpCommand(List<RegisteredCommand> botCommands, BotLabels botLabels) {
        return new HelpCommand(botCommands, botLabels);
    }

    /** The app's argument resolvers, found and checked once. */
    @Bean
    public ArgumentResolvers sessionbotArgumentResolvers(ApplicationContext applicationContext) {
        return new ArgumentResolvers(applicationContext);
    }

    @Bean
    public CommandsFactory commandsFactory(HelpCommand helpCommand) {
        return new CommandsFactory(helpCommand, helpCommand.getBotCommands());
    }

    /** The registry is looked up when a screen is rendered, so a command may take a {@code ScreenSender}. */
    @Bean
    public ScreenRenderer sessionbotScreenRenderer(BotLabels botLabels, ObjectProvider<CommandsFactory> commandsFactory) {
        return new ScreenRenderer(botLabels, actionType -> commandsFactory.getObject().handlesAction(actionType));
    }

    @Bean
    @ConditionalOnMissingBean
    public ScreenSender screenSender(MessageSender messageSender, ScreenRenderer screenRenderer) {
        return new MessageScreenSender(messageSender, screenRenderer);
    }

    /** Over the library's own screen sender, so an app's {@code ScreenSender} bean does not change how responses run. */
    @Bean
    public ResponseExecutor sessionbotResponseExecutor(ScreenRenderer screenRenderer, MessageSender messageSender, BotLabels botLabels) {
        return new ResponseExecutor(screenRenderer, new MessageScreenSender(messageSender, screenRenderer), messageSender,
            botLabels);
    }

    @Bean
    @ConditionalOnMissingBean
    public GetUpdatesFactory getUpdatesFactory(SessionBotProperties properties) {
        var generator = new DefaultGetUpdatesGenerator(UpdateKinds.checkedNames(properties.getAllowedUpdates()));
        return generator::apply;
    }

    @Bean
    public HandlerMethods handlerMethods(ApplicationContext applicationContext, CommandsFactory commandsFactory) {
        return new HandlerMethods(applicationContext, commandsFactory);
    }

    @Bean
    @ConditionalOnMissingBean(name = "defaultParameterRenderer")
    public ParameterRenderer defaultParameterRenderer(ParameterRenderer textParameterRenderer, ParameterRenderer dateParameterRenderer,
                                                      ParameterRenderer booleanParameterRenderer, ParameterRenderer timeParameterRenderer) {
        return new CompositeParameterRenderer(textParameterRenderer, dateParameterRenderer, booleanParameterRenderer, timeParameterRenderer);
    }

    @Bean
    @ConditionalOnMissingBean(name = "textParameterRenderer")
    public ParameterRenderer textParameterRenderer(BotLabels botLabels) {
        return new TextParameterRenderer(botLabels);
    }

    @Bean
    @ConditionalOnMissingBean(name = "booleanParameterRenderer")
    public ParameterRenderer booleanParameterRenderer(BotLabels botLabels) {
        return new BooleanParameterRenderer(botLabels);
    }

    @Bean
    @ConditionalOnMissingBean(name = "dateParameterRenderer")
    public ParameterRenderer dateParameterRenderer(BotLabels botLabels, SessionBotProperties properties) {
        return new DateParameterRenderer(botLabels, Clock.system(properties.getTimeZone()), properties.isQuickAnswers());
    }

    @Bean
    @ConditionalOnMissingBean(name = "timeParameterRenderer")
    public ParameterRenderer timeParameterRenderer(BotLabels botLabels, SessionBotProperties properties) {
        return new TimeParameterRenderer(botLabels, Clock.system(properties.getTimeZone()), properties.isQuickAnswers());
    }

    /** The handlers are looked up on first use, so that a handler may depend on a bean that sends. */
    @Bean
    public ErrorHandlerFactory errorHandlerFactory(ObjectProvider<ErrorHandler<?>> errorHandlers) {
        return new ErrorHandlerFactory(() -> errorHandlers.orderedStream().toList());
    }

    @Bean
    @ConditionalOnMissingBean(name = "botCommandErrorHandler")
    public BotCommandErrorHandler botCommandErrorHandler(BotLabels botLabels) {
        return new BotCommandErrorHandler(botLabels);
    }

    @Bean
    @ConditionalOnMissingBean(name = "botAuthErrorHandler")
    public BotAuthErrorHandler botAuthErrorHandler(BotLabels botLabels) {
        return new BotAuthErrorHandler(botLabels);
    }


    @Bean
    @ConditionalOnMissingBean
    public AuthInterceptor authInterceptor() {
        return request -> Mono.just(true);
    }

    @Bean
    @ConditionalOnMissingBean(name = "sessionbotLabelsMessageSource")
    public MessageSource sessionbotLabelsMessageSource(
            @Qualifier("messageSource") ObjectProvider<MessageSource> appMessageSource) {
        return labelsMessageSource(appMessageSource);
    }

    @Bean
    @ConditionalOnMissingBean
    public LocaleProvider localeProvider(SessionBotProperties properties) {
        return new ConfiguredLocaleProvider(Locale.forLanguageTag(properties.getLanguage()));
    }

    @Bean
    @ConditionalOnMissingBean
    public BotLabels botLabels(
            @Qualifier("sessionbotLabelsMessageSource") MessageSource sessionbotLabelsMessageSource,
            LocaleProvider localeProvider) {
        return new BotLabels(sessionbotLabelsMessageSource, localeProvider);
    }

    /** The library's label bundles, falling back to the application's {@code messageSource}; shared with the offline twin. */
    static MessageSource labelsMessageSource(ObjectProvider<MessageSource> appMessageSource) {
        var labels = new ResourceBundleMessageSource();
        labels.setBasenames("sessionbot-labels-override", "sessionbot-labels");
        labels.setDefaultEncoding("UTF-8");
        labels.setFallbackToSystemLocale(false);
        labels.setUseCodeAsDefaultMessage(false);
        appMessageSource.ifAvailable(labels::setParentMessageSource);
        return labels;
    }

    /**
     * The library's own long-polling application, unless the app declares one and registers the bot itself.
     * The bot is registered once the context has started, after the {@code @OnCallback} handlers.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnMissingBean(TelegramBotsLongPollingApplication.class)
    static class LongPollingConfiguration {

        @Bean(destroyMethod = "close")
        public TelegramBotsLongPollingApplication telegramBotsApplication() {
            return new TelegramBotsLongPollingApplication();
        }

        @Bean
        public BotRegistration botRegistration(TelegramBotsLongPollingApplication telegramBotsApplication,
                                               CommandsSessionBot bot, SessionBotProperties properties,
                                               GetUpdatesFactory getUpdates, DefaultMenu defaultMenu) {
            return new BotRegistration(telegramBotsApplication, properties.getToken(), bot, getUpdates,
                defaultMenu::send, properties.getRegistrationMaxBackoff());
        }
    }
}

package io.github.baevkir.sessionbot.autoconfigure;

import io.github.baevkir.sessionbot.SelfDeletingMessages;
import io.github.baevkir.sessionbot.FileDownloader;
import io.github.baevkir.sessionbot.MessageExecutor;
import io.github.baevkir.sessionbot.MessageSender;
import io.github.baevkir.sessionbot.OutboundMessageBus;
import io.github.baevkir.sessionbot.i18n.BotLabels;
import io.github.baevkir.sessionbot.i18n.ConfiguredLocaleProvider;
import io.github.baevkir.sessionbot.i18n.LocaleProvider;
import io.github.baevkir.sessionbot.internal.ArgumentResolvers;
import io.github.baevkir.sessionbot.internal.CommandChecks;
import io.github.baevkir.sessionbot.internal.DeletionTimers;
import io.github.baevkir.sessionbot.internal.MessageScreenSender;
import io.github.baevkir.sessionbot.internal.OfflineCommandMenuService;
import io.github.baevkir.sessionbot.internal.OfflineFileDownloader;
import io.github.baevkir.sessionbot.internal.OfflineMessageExecutor;
import io.github.baevkir.sessionbot.internal.OfflineMessageSender;
import io.github.baevkir.sessionbot.internal.OfflineOutboundMessageBus;
import io.github.baevkir.sessionbot.internal.ScreenRenderer;
import io.github.baevkir.sessionbot.internal.TimedSelfDeletingMessages;
import io.github.baevkir.sessionbot.menu.CommandMenuService;
import io.github.baevkir.sessionbot.screen.ScreenSender;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.NoneNestedConditions;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import reactor.core.scheduler.Schedulers;

import java.util.Locale;

/**
 * The beans an application injects to talk to Telegram, in a form that sends nothing, for a context without
 * {@code sessionbot.telegram.token} or {@code bot-username}: a test, a local run. It applies exactly when
 * {@link SessionBotAutoConfiguration} does not; the bot is not started and no command is dispatched.
 */
@Slf4j
@AutoConfiguration
@Conditional(SessionBotOfflineAutoConfiguration.TelegramNotConfigured.class)
@EnableConfigurationProperties(SessionBotProperties.class)
public class SessionBotOfflineAutoConfiguration {

    public SessionBotOfflineAutoConfiguration() {
        log.warn("sessionbot.telegram.token or bot-username is not set: the bot is not started and nothing is sent to Telegram");
    }

    @Bean
    @ConditionalOnMissingBean
    public MessageExecutor messageExecutor() {
        return new OfflineMessageExecutor();
    }

    @Bean
    @ConditionalOnMissingBean
    public MessageSender messageSender() {
        return new OfflineMessageSender();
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
        return new OfflineOutboundMessageBus();
    }

    @Bean
    @ConditionalOnMissingBean
    public CommandMenuService commandMenuService() {
        return new OfflineCommandMenuService();
    }

    @Bean
    @ConditionalOnMissingBean
    public FileDownloader fileDownloader() {
        return new OfflineFileDownloader();
    }

    @Bean
    @ConditionalOnMissingBean(name = "sessionbotLabelsMessageSource")
    public MessageSource sessionbotLabelsMessageSource(
            @Qualifier("messageSource") ObjectProvider<MessageSource> appMessageSource) {
        return SessionBotAutoConfiguration.labelsMessageSource(appMessageSource);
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

    /** The app's argument resolvers, found and checked once. */
    @Bean
    public ArgumentResolvers sessionbotArgumentResolvers(ApplicationContext applicationContext) {
        return new ArgumentResolvers(applicationContext);
    }

    /** The checks the bot runs on its commands at startup, but for the guards and options providers. */
    @Bean
    public CommandChecks sessionbotCommandChecks(ApplicationContext applicationContext, BotLabels botLabels) {
        return new CommandChecks(applicationContext, botLabels);
    }

    /** Refuses a button whose action no {@code @OnCallback} method takes, as online, by the registry the checks built. */
    @Bean
    public ScreenRenderer sessionbotScreenRenderer(BotLabels botLabels, ObjectProvider<CommandChecks> commandChecks) {
        return new ScreenRenderer(botLabels, actionType -> commandChecks.getObject().handlesAction(actionType));
    }

    @Bean
    @ConditionalOnMissingBean
    public ScreenSender screenSender(MessageSender messageSender, ScreenRenderer screenRenderer) {
        return new MessageScreenSender(messageSender, screenRenderer);
    }

    /** Matches when the properties that start the bot are not both set. */
    static class TelegramNotConfigured extends NoneNestedConditions {

        TelegramNotConfigured() {
            super(ConfigurationPhase.PARSE_CONFIGURATION);
        }

        @ConditionalOnSessionBot
        static class TelegramConfigured {
        }
    }
}

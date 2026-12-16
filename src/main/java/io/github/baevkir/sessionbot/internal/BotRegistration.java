package io.github.baevkir.sessionbot.internal;

import lombok.extern.slf4j.Slf4j;
import io.github.baevkir.sessionbot.GetUpdatesFactory;
import org.springframework.context.SmartLifecycle;
import org.telegram.telegrambots.longpolling.TelegramBotsLongPollingApplication;
import org.telegram.telegrambots.longpolling.interfaces.LongPollingUpdateConsumer;
import org.telegram.telegrambots.meta.TelegramUrl;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import reactor.core.Disposable;
import reactor.core.Disposables;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

/**
 * Registers the bot for long polling once the context has started, after the {@code @OnCommand} and
 * {@code @OnCallback} methods are registered, so the first update finds every command and action. It
 * unregisters the bot when the context stops, before any bean is destroyed, so no update arrives after the
 * bot's pipeline is gone. When Telegram cannot be reached at start, the context still starts and registration
 * is retried in the background with a growing wait; an answer that the token is wrong still fails the start.
 */
@Slf4j
public class BotRegistration implements SmartLifecycle {

    static final Duration INITIAL_RETRY_BACKOFF = Duration.ofSeconds(5);

    private final TelegramBotsLongPollingApplication application;
    private final String token;
    private final LongPollingUpdateConsumer bot;
    private final GetUpdatesFactory getUpdates;
    private final LongPollingUpdateConsumer consumer;
    private final Runnable onRecovered;
    private final Scheduler scheduler;
    private final Duration maxBackoff;
    private final Object lock = new Object();
    private Disposable retry;
    private volatile boolean running;
    private volatile boolean registered;
    private volatile boolean forgetting;

    public BotRegistration(TelegramBotsLongPollingApplication application, String token, LongPollingUpdateConsumer bot,
                           GetUpdatesFactory getUpdates) {
        this(application, token, bot, getUpdates, () -> { }, Duration.ofMinutes(5));
    }

    /**
     * @param onRecovered runs once a retry registers the bot after an unreachable start, so the default command
     *                    menu can be sent then
     * @param maxBackoff  the longest wait between registration attempts while Telegram is unreachable
     */
    public BotRegistration(TelegramBotsLongPollingApplication application, String token, LongPollingUpdateConsumer bot,
                           GetUpdatesFactory getUpdates, Runnable onRecovered, Duration maxBackoff) {
        this(application, token, bot, getUpdates, onRecovered, maxBackoff, Schedulers.boundedElastic());
    }

    BotRegistration(TelegramBotsLongPollingApplication application, String token, LongPollingUpdateConsumer bot,
                    GetUpdatesFactory getUpdates, Runnable onRecovered, Duration maxBackoff, Scheduler scheduler) {
        this.application = application;
        this.token = token;
        this.bot = bot;
        this.getUpdates = getUpdates;
        this.onRecovered = onRecovered;
        this.maxBackoff = maxBackoff;
        this.scheduler = scheduler;
        this.consumer = new LongPollingUpdateConsumer() {
            @Override
            public void consume(List<Update> updates) {
                bot.consume(updates);
            }

            @Override
            public void close() {
                if (forgetting) {
                    return;
                }
                try {
                    bot.close();
                } catch (Exception ex) {
                    log.warn("The bot's update consumer could not be closed", ex);
                }
            }
        };
    }

    @Override
    public void start() {
        synchronized (lock) {
            if (running) {
                return;
            }
            running = true;
        }
        try {
            register();
        } catch (TelegramApiException ex) {
            if (!unreachable(ex)) {
                synchronized (lock) {
                    running = false;
                }
                throw new IllegalStateException("The bot could not be registered for long polling", ex);
            }
            Duration delay = firstDelay();
            log.warn("The bot could not be registered for long polling; retrying in {}", delay, ex);
            scheduleRetry(delay);
        } catch (RuntimeException ex) {
            synchronized (lock) {
                running = false;
            }
            throw ex;
        }
    }

    @Override
    public void stop() {
        Disposable pending;
        boolean unregister;
        synchronized (lock) {
            running = false;
            pending = retry;
            retry = null;
            unregister = registered;
            registered = false;
        }
        if (pending != null) {
            pending.dispose();
        }
        if (unregister) {
            unregisterQuietly();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /**
     * Registers with telegrambots; a session it kept for a failed attempt is removed so a retry can register.
     *
     * @return false when the context stopped while the registration was in flight
     */
    private boolean register() throws TelegramApiException {
        try {
            application.registerBot(token, () -> TelegramUrl.DEFAULT_URL, getUpdates::create, consumer);
        } catch (TelegramApiException ex) {
            if (unreachable(ex)) {
                forgetFailedRegistration();
            }
            throw ex;
        }
        boolean stillRunning;
        synchronized (lock) {
            stillRunning = running;
            if (stillRunning) {
                registered = true;
                retry = null;
            }
        }
        if (!stillRunning) {
            unregisterQuietly();
            return false;
        }
        return true;
    }

    /**
     * telegrambots keeps the bot session it made before {@code start()} failed, so a second {@code registerBot}
     * with the same token is refused as already registered. Removing it closes the session and its consumer, so
     * the real consumer is not closed here.
     */
    private void forgetFailedRegistration() {
        forgetting = true;
        try {
            application.unregisterBot(token);
        } catch (TelegramApiException ex) {
            log.debug("The failed registration left no session to remove", ex);
        } finally {
            forgetting = false;
        }
    }

    private void scheduleRetry(Duration delay) {
        Disposable.Swap handle = Disposables.swap();
        synchronized (lock) {
            if (!running) {
                handle.dispose();
                return;
            }
            retry = handle;
        }
        handle.update(Mono.delay(delay, scheduler)
            .then(Mono.fromRunnable(() -> retry(delay)))
            .subscribe());
    }

    private void retry(Duration waited) {
        synchronized (lock) {
            if (!running) {
                return;
            }
            retry = null;
        }
        try {
            if (register()) {
                log.info("The bot is registered for long polling");
                try {
                    onRecovered.run();
                } catch (RuntimeException ex) {
                    log.error("The bot's start hook failed after registration", ex);
                }
            }
        } catch (TelegramApiException ex) {
            if (!unreachable(ex)) {
                log.error("The bot could not be registered for long polling", ex);
                synchronized (lock) {
                    running = false;
                    retry = null;
                }
                return;
            }
            Duration next = nextDelay(waited);
            log.debug("The bot could not be registered for long polling; retrying in {}", next, ex);
            scheduleRetry(next);
        } catch (RuntimeException ex) {
            log.error("The bot could not be registered for long polling", ex);
            synchronized (lock) {
                running = false;
                retry = null;
            }
        }
    }

    private void unregisterQuietly() {
        try {
            application.unregisterBot(token);
        } catch (TelegramApiException ex) {
            log.warn("The bot could not be unregistered from long polling", ex);
        }
    }

    private Duration firstDelay() {
        return INITIAL_RETRY_BACKOFF.compareTo(maxBackoff) > 0 ? maxBackoff : INITIAL_RETRY_BACKOFF;
    }

    private Duration nextDelay(Duration waited) {
        Duration doubled = waited.multipliedBy(2);
        return doubled.compareTo(maxBackoff) > 0 ? maxBackoff : doubled;
    }

    /** No response: a network error in the cause chain, or a request Telegram answered with error code -1. */
    static boolean unreachable(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof IOException) {
                return true;
            }
            if (cause instanceof TelegramApiRequestException answer && answer.getErrorCode() != null
                && answer.getErrorCode() == -1) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }
}

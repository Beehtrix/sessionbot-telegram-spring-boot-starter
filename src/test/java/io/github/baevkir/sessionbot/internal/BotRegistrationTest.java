package io.github.baevkir.sessionbot.internal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.telegram.telegrambots.longpolling.TelegramBotsLongPollingApplication;
import org.telegram.telegrambots.longpolling.exceptions.TelegramApiErrorResponseException;
import org.telegram.telegrambots.longpolling.interfaces.LongPollingUpdateConsumer;
import io.github.baevkir.sessionbot.GetUpdatesFactory;
import org.mockito.ArgumentCaptor;
import org.telegram.telegrambots.meta.api.methods.updates.GetUpdates;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import reactor.test.scheduler.VirtualTimeScheduler;

import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class BotRegistrationTest {

    private final TelegramBotsLongPollingApplication application = mock(TelegramBotsLongPollingApplication.class);
    private final LongPollingUpdateConsumer bot = mock(LongPollingUpdateConsumer.class);
    private final GetUpdatesFactory getUpdates = lastUpdateId -> GetUpdates.builder().offset(lastUpdateId + 1).build();
    private VirtualTimeScheduler scheduler;
    private BotRegistration registration;

    private static TelegramApiException noAnswer() {
        return new TelegramApiErrorResponseException("Unable to execute deleteWebhook method",
            new UnknownHostException("api.telegram.org"));
    }

    @Test
    void startRegistersTheBot() throws TelegramApiException {
        var registration = new BotRegistration(application, "token", bot, getUpdates);
        assertThat(registration.isRunning()).isFalse();

        registration.start();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Function<Integer, GetUpdates>> generator = ArgumentCaptor.forClass(Function.class);
        var consumer = ArgumentCaptor.forClass(LongPollingUpdateConsumer.class);
        verify(application).registerBot(eq("token"), any(), generator.capture(), consumer.capture());
        assertThat(generator.getValue().apply(41).getOffset()).isEqualTo(42);
        var updates = List.of(new Update());
        consumer.getValue().consume(updates);
        verify(bot).consume(updates);
        assertThat(registration.isRunning()).isTrue();
        registration.stop();
        assertThat(registration.isRunning()).isFalse();
    }

    @Test
    void stopUnregistersTheBotBeforeTheBeansAreDestroyed() throws TelegramApiException {
        var registration = new BotRegistration(application, "token", bot, getUpdates);
        registration.start();

        registration.stop();

        verify(application).unregisterBot("token");
        assertThat(registration.isRunning()).isFalse();
    }

    @Test
    void aRefusedUnregistrationStillStops() throws TelegramApiException {
        doThrow(new TelegramApiException("gone")).when(application).unregisterBot("token");
        var registration = new BotRegistration(application, "token", bot, getUpdates);
        registration.start();

        registration.stop();

        assertThat(registration.isRunning()).isFalse();
    }

    @Test
    void aRefusedRegistrationFailsStartup() throws TelegramApiException {
        when(application.registerBot(eq("token"), any(), any(), any()))
            .thenThrow(new TelegramApiException("refused"));
        var registration = new BotRegistration(application, "token", bot, getUpdates);

        assertThatThrownBy(registration::start)
            .isInstanceOf(IllegalStateException.class)
            .hasCauseInstanceOf(TelegramApiException.class);
        assertThat(registration.isRunning()).isFalse();
    }

    @Test
    void anUnreachableStartDoesNotFailTheContext() throws TelegramApiException {
        when(application.registerBot(eq("token"), any(), any(), any())).thenThrow(noAnswer());
        var registration = new BotRegistration(application, "token", bot, getUpdates);

        registration.start();

        assertThat(registration.isRunning()).isTrue();
        registration.stop();
    }

    @Test
    void aRejectedTokenStillFailsStartup() throws TelegramApiException {
        when(application.registerBot(eq("token"), any(), any(), any()))
            .thenThrow(new TelegramApiErrorResponseException(401, "Unauthorized"));
        scheduler = VirtualTimeScheduler.create();
        registration = new BotRegistration(application, "token", bot, getUpdates, () -> { }, Duration.ofMinutes(5),
            scheduler);

        assertThatThrownBy(registration::start)
            .isInstanceOf(IllegalStateException.class)
            .hasCauseInstanceOf(TelegramApiErrorResponseException.class);
        assertThat(registration.isRunning()).isFalse();
        verify(application, never()).unregisterBot("token");
    }

    @Test
    void anUnreachableStartRetriesRegistrationInTheBackground(CapturedOutput output) throws Exception {
        scheduler = VirtualTimeScheduler.create();
        var calls = new AtomicInteger();
        doAnswer(invocation -> {
            if (calls.incrementAndGet() < 3) {
                throw noAnswer();
            }
            return null;
        }).when(application).registerBot(eq("token"), any(), any(), any());
        var recovered = new AtomicInteger();
        registration = new BotRegistration(application, "token", bot, getUpdates, recovered::incrementAndGet,
            Duration.ofMinutes(5), scheduler);

        registration.start();

        assertThat(registration.isRunning()).isTrue();
        assertThat(calls.get()).isEqualTo(1);
        verify(application, times(1)).unregisterBot("token");

        scheduler.advanceTimeBy(Duration.ofSeconds(4));
        assertThat(calls.get()).isEqualTo(1);
        scheduler.advanceTimeBy(Duration.ofSeconds(1));
        assertThat(calls.get()).isEqualTo(2);
        verify(application, times(2)).unregisterBot("token");
        assertThat(recovered.get()).isZero();

        scheduler.advanceTimeBy(Duration.ofSeconds(9));
        assertThat(calls.get()).isEqualTo(2);
        scheduler.advanceTimeBy(Duration.ofSeconds(1));
        assertThat(calls.get()).isEqualTo(3);
        assertThat(recovered.get()).isEqualTo(1);
        assertThat(registration.isRunning()).isTrue();
        assertThat(output.getOut().lines().filter(line -> line.contains("WARN")
            && line.contains("The bot could not be registered for long polling; retrying in"))).hasSize(1);
        assertThat(output.getOut().lines().filter(line -> line.contains("INFO")
            && line.contains("The bot is registered for long polling"))).hasSize(1);

        registration.stop();
        assertThat(registration.isRunning()).isFalse();
        verify(application, times(3)).unregisterBot("token");
    }

    @Test
    void aTimeoutRetriesRegistration() throws TelegramApiException {
        scheduler = VirtualTimeScheduler.create();
        var calls = new AtomicInteger();
        doAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                throw new TelegramApiException("Unable to execute deleteWebhook method",
                    new SocketTimeoutException("timeout"));
            }
            return null;
        }).when(application).registerBot(eq("token"), any(), any(), any());
        registration = new BotRegistration(application, "token", bot, getUpdates, () -> { }, Duration.ofMinutes(5),
            scheduler);

        registration.start();
        scheduler.advanceTimeBy(Duration.ofSeconds(5));

        assertThat(calls.get()).isEqualTo(2);
        assertThat(registration.isRunning()).isTrue();
    }

    @Test
    void theRetryBackoffDoublesUpToTheCap() throws TelegramApiException {
        scheduler = VirtualTimeScheduler.create();
        var calls = new AtomicInteger();
        doAnswer(invocation -> {
            calls.incrementAndGet();
            throw noAnswer();
        }).when(application).registerBot(eq("token"), any(), any(), any());
        registration = new BotRegistration(application, "token", bot, getUpdates, () -> { }, Duration.ofSeconds(20),
            scheduler);

        registration.start();
        assertThat(calls.get()).isEqualTo(1);

        scheduler.advanceTimeBy(Duration.ofSeconds(5));
        assertThat(calls.get()).isEqualTo(2);
        scheduler.advanceTimeBy(Duration.ofSeconds(10));
        assertThat(calls.get()).isEqualTo(3);
        scheduler.advanceTimeBy(Duration.ofSeconds(19));
        assertThat(calls.get()).isEqualTo(3);
        scheduler.advanceTimeBy(Duration.ofSeconds(1));
        assertThat(calls.get()).isEqualTo(4);
        scheduler.advanceTimeBy(Duration.ofSeconds(20));
        assertThat(calls.get()).isEqualTo(5);
        registration.stop();
    }

    @Test
    void stopCancelsAPendingRetryWithoutUnregisteringTheBot() throws Exception {
        scheduler = VirtualTimeScheduler.create();
        var calls = new AtomicInteger();
        doAnswer(invocation -> {
            calls.incrementAndGet();
            throw noAnswer();
        }).when(application).registerBot(eq("token"), any(), any(), any());
        registration = new BotRegistration(application, "token", bot, getUpdates, () -> { }, Duration.ofMinutes(5),
            scheduler);

        registration.start();
        assertThat(registration.isRunning()).isTrue();
        verify(application, times(1)).unregisterBot("token");

        registration.stop();
        scheduler.advanceTimeBy(Duration.ofHours(1));

        assertThat(calls.get()).isEqualTo(1);
        assertThat(registration.isRunning()).isFalse();
        verify(application, times(1)).unregisterBot("token");
        verify(bot, never()).close();
    }
}

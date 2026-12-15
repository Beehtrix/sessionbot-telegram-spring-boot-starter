package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.MessageRef;
import io.github.baevkir.sessionbot.TelegramCallException;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.screen.Screen;
import io.github.baevkir.sessionbot.screen.ScreenSender;
import io.github.baevkir.sessionbot.text.Text;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class TimedScreenSenderTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final Duration JUST_BEFORE = TIMEOUT.minusMillis(1);

    private final Screen screen = Screen.of(Text.of("card"));
    private final CommandContext context = CommandContext.of(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "x"));
    private final ScreenSender hanging = mock(ScreenSender.class, invocation -> Mono.never());

    @DisplayName("a call with no answer in time fails as one Telegram never answered")
    @Test
    void aCallWithNoAnswerInTimeFails() {
        StepVerifier.withVirtualTime(() -> new TimedScreenSender(hanging, TIMEOUT).send("42", screen, null))
            .expectSubscription()
            .expectNoEvent(JUST_BEFORE)
            .thenAwait(Duration.ofMillis(1))
            .expectErrorSatisfies(error -> {
                assertThat(error).isExactlyInstanceOf(TelegramCallException.class)
                    .hasCauseInstanceOf(TimeoutException.class);
                var failure = (TelegramCallException) error;
                assertThat(failure.getChatId()).isEqualTo("42");
                assertThat(failure.getErrorCode()).isNull();
                assertThat(failure.getMethod()).isNull();
            })
            .verify();
    }

    @DisplayName("every method is bounded")
    @Test
    void everyMethodIsBounded() {
        var chatRef = MessageRef.chat("42", 7);
        List<Function<ScreenSender, Mono<?>>> calls = List.of(
            sender -> sender.onCard(context, screen),
            sender -> sender.send("42", screen, null),
            sender -> sender.show("42", 7, screen, null),
            sender -> sender.show(chatRef, screen, null),
            sender -> sender.edit(chatRef, screen, null),
            sender -> sender.edit("42", 7, screen, null),
            sender -> sender.sendEphemeral(context, screen),
            sender -> sender.sendAlbum("42", screen, null),
            sender -> sender.showOnCard(context, screen));

        for (var call : calls) {
            StepVerifier.withVirtualTime(() -> call.apply(new TimedScreenSender(hanging, TIMEOUT)))
                .expectSubscription()
                .thenAwait(TIMEOUT)
                .expectError(TelegramCallException.class)
                .verify();
        }
    }

    @DisplayName("an answer in time goes through")
    @Test
    void anAnswerInTimeGoesThrough() {
        var sent = Fixtures.message(42, 500, "card");
        var delegate = mock(ScreenSender.class);
        when(delegate.send("42", screen, null)).thenReturn(Mono.defer(() -> Mono.just(sent).delayElement(JUST_BEFORE)));

        StepVerifier.withVirtualTime(() -> new TimedScreenSender(delegate, TIMEOUT).send("42", screen, null))
            .thenAwait(JUST_BEFORE)
            .expectNext(sent)
            .verifyComplete();
    }

    @DisplayName("a refusal goes through unchanged")
    @Test
    void aRefusalGoesThroughUnchanged() {
        var refusal = new TelegramCallException(null, "42", 400, "Bad Request: chat not found", null, null);
        var delegate = mock(ScreenSender.class);
        when(delegate.send("42", screen, null)).thenReturn(Mono.error(refusal));

        StepVerifier.create(new TimedScreenSender(delegate, TIMEOUT).send("42", screen, null))
            .expectErrorSatisfies(error -> assertThat(error).isSameAs(refusal))
            .verify();
    }

    @DisplayName("a new timeout replaces the old one rather than nesting in it")
    @Test
    void withTimeoutReplacesTheBound() {
        StepVerifier.withVirtualTime(() -> new TimedScreenSender(hanging, TIMEOUT).withTimeout(Duration.ofSeconds(1))
                .send("42", screen, null))
            .expectSubscription()
            .expectNoEvent(Duration.ofMillis(999))
            .thenAwait(Duration.ofMillis(1))
            .expectError(TelegramCallException.class)
            .verify();
    }

    @DisplayName("a timeout must be positive")
    @Test
    void aTimeoutMustBePositive() {
        assertThatThrownBy(() -> new TimedScreenSender(hanging, Duration.ZERO))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TimedScreenSender(hanging, Duration.ofSeconds(-1)))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @DisplayName("a call with no answer is logged once")
    @Test
    void theTimeoutIsLoggedOnce(CapturedOutput output) {
        StepVerifier.withVirtualTime(() -> new TimedScreenSender(hanging, TIMEOUT).send("42", screen, null))
            .thenAwait(TIMEOUT)
            .expectError(TelegramCallException.class)
            .verify();

        assertThat(output.getOut().lines().filter(line -> line.contains("no answer within PT10S")).count())
            .isEqualTo(1);
        assertThat(output.getOut()).contains("WARN");
    }
}

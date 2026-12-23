package io.github.baevkir.sessionbot.error;

import reactor.core.publisher.Mono;

/**
 * Answers an error of type {@code T}, found through the cause chain of the error a command or handler failed with:
 * with a Telegram method to execute, a {@link Refusal} to show where the person looks, or a
 * {@code io.github.baevkir.sessionbot.screen.Response} to carry out in the conversation.
 */
public interface ErrorHandler<T extends Throwable> {
    Mono<?> handle(T exception);
}

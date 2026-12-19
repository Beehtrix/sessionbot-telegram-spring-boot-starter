package io.github.baevkir.sessionbot;

import io.github.baevkir.sessionbot.annotation.Resolved;
import reactor.core.publisher.Mono;

/**
 * Resolves an argument of the app's own type for a {@link Resolved} parameter, once per invocation of the method that
 * takes it. The type is the bean's {@code T}; one resolver per type.
 */
public interface ArgumentResolver<T> {

    Mono<T> resolve(CommandContext context);
}

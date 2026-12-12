package io.github.baevkir.sessionbot.render;

import io.github.baevkir.sessionbot.screen.Response;
import reactor.core.publisher.Mono;

/**
 * Prompts for a single missing command argument with a screen: every message its response shows is the prompt, and
 * a screen shown on the card keeps the card.
 */
@FunctionalInterface
public interface ScreenParameterRenderer {
    Mono<Response> render(ParameterRequest request);
}

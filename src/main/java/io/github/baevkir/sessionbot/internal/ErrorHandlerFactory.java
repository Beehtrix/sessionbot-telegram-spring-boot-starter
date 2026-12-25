package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.error.ErrorHandler;
import io.github.baevkir.sessionbot.error.Refusal;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.core.GenericTypeResolver;
import org.springframework.util.function.SingletonSupplier;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Routes a thrown error to an {@link ErrorHandler}, walking the cause chain from the root outward.
 * For each error in the chain the most specific handler wins: one registered for the error's own
 * class, else for its nearest superclass. Logs and swallows the error when no handler matches.
 */
@Slf4j
public class ErrorHandlerFactory implements SmartInitializingSingleton {
    private final SingletonSupplier<Map<Class<Throwable>, ErrorHandler<Throwable>>> errorHandlerMap;

    public ErrorHandlerFactory(List<ErrorHandler<?>> errorHandlers) {
        this(() -> errorHandlers);
    }

    /** Looks the handlers up on first use, so that a handler may depend on a bean that sends. */
    public ErrorHandlerFactory(Supplier<List<ErrorHandler<?>>> errorHandlers) {
        this.errorHandlerMap = SingletonSupplier.of(() -> byType(errorHandlers.get()));
    }

    /** Once every singleton exists, so that a handler with no resolvable type is reported at startup. */
    @Override
    public void afterSingletonsInstantiated() {
        init();
    }

    /** Looks the handlers up now, unless that is done already. */
    public void init() {
        errorHandlerMap.obtain();
    }

    /**
     * The answer of the handler for the first error in the chain that has one. A {@link Refusal} is taken only by a
     * handler for {@code Refusal} or a subclass, else it answers itself: a catch-all handler must not hide it.
     */
    public Mono<?> handle(Throwable exception) {
        for (Throwable currentError : causeChain(exception).reversed()) {
            ErrorHandler<Throwable> errorHandler = findHandler(currentError.getClass());
            if (currentError instanceof Refusal refusal && !takesRefusals(errorHandler)) {
                log.debug("Answering with the refusal itself");
                return Mono.just(refusal);
            }
            if (errorHandler != null) {
                log.debug("Handling {} with {}", currentError.getClass().getSimpleName(), errorHandler.getClass().getSimpleName());
                return errorHandler.handle(currentError);
            }
        }
        log.error("Error during chat bot command", exception);
        return Mono.empty();
    }

    private boolean takesRefusals(ErrorHandler<Throwable> errorHandler) {
        return errorHandler != null && errorHandlerMap.obtain().entrySet().stream()
            .anyMatch(entry -> entry.getValue() == errorHandler && Refusal.class.isAssignableFrom(entry.getKey()));
    }

    @SuppressWarnings("unchecked")
    private static Map<Class<Throwable>, ErrorHandler<Throwable>> byType(List<ErrorHandler<?>> errorHandlers) {
        var handlers = new HashMap<Class<Throwable>, ErrorHandler<Throwable>>();
        errorHandlers.forEach(errorHandler -> {
            Class<?> type = GenericTypeResolver.resolveTypeArgument(errorHandler.getClass(), ErrorHandler.class);
            if (type == null) {
                log.warn("Cannot resolve exception type for handler {}; skipping registration", errorHandler.getClass().getName());
                return;
            }
            handlers.put((Class<Throwable>) type, (ErrorHandler<Throwable>) errorHandler);
        });
        return handlers;
    }

    /** {@code exception} and its causes, outermost first; a cause that loops back ends the chain. */
    private static List<Throwable> causeChain(Throwable exception) {
        var chain = new ArrayList<Throwable>();
        for (var current = exception; current != null && !chain.contains(current); current = current.getCause()) {
            chain.add(current);
        }
        return chain;
    }

    private ErrorHandler<Throwable> findHandler(Class<?> errorType) {
        for (Class<?> type = errorType; type != null; type = type.getSuperclass()) {
            var errorHandler = errorHandlerMap.obtain().get(type);
            if (errorHandler != null) {
                return errorHandler;
            }
        }
        return null;
    }
}

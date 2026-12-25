package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.ChatUpdateStream;
import io.github.baevkir.sessionbot.InboundUpdateBus;
import io.github.baevkir.sessionbot.MessageExecutor;
import io.github.baevkir.sessionbot.UpdateWrapper;
import io.github.baevkir.sessionbot.OutboundMessageBus;
import lombok.extern.slf4j.Slf4j;
import org.telegram.telegrambots.longpolling.util.DefaultLongPollingUpdateConsumer;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.objects.Update;
import reactor.core.Disposable;
import reactor.core.Disposables;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

/**
 * Reactive long-polling coordinator. Incoming updates are pushed to an {@link InboundUpdateBus},
 * whose per-chat {@link ChatUpdateStream}s are dispatched through a {@link TelegramUpdateHandler};
 * out-of-band messages from the {@link OutboundMessageBus} are executed through a {@link MessageExecutor};
 * updates that name no chat are handled on their own. Three independent subscriptions are disposed on
 * shutdown. The default command menu is {@link DefaultMenu}'s.
 */
@Slf4j
public class CommandsSessionBot extends DefaultLongPollingUpdateConsumer {

    private final ErrorHandlerFactory errorHandler;
    private final MessageExecutor messageExecutor;
    private final OutboundMessageBus outboundMessageBus;
    private final TelegramUpdateHandler updateHandler;
    private final InboundUpdateBus inboundUpdateBus;
    private final int maxConcurrentChats;
    private final Disposable.Composite subscriptions = Disposables.composite();

    public CommandsSessionBot(
        ErrorHandlerFactory errorHandler,
        MessageExecutor messageExecutor,
        OutboundMessageBus outboundMessageBus,
        TelegramUpdateHandler updateHandler,
        InboundUpdateBus inboundUpdateBus,
        int maxConcurrentChats
    ) {
        this.errorHandler = errorHandler;
        this.messageExecutor = messageExecutor;
        this.outboundMessageBus = outboundMessageBus;
        this.updateHandler = updateHandler;
        this.inboundUpdateBus = inboundUpdateBus;
        this.maxConcurrentChats = maxConcurrentChats;
    }

    @PostConstruct
    public void init() {
        subscriptions.add(
            inboundUpdateBus.updates()
                .flatMap(this::handleChat, maxConcurrentChats)
                .subscribe(
                    ignored -> { },
                    error -> log.error("Bot pipeline terminated unexpectedly", error)));

        subscriptions.add(
            inboundUpdateBus.freeUpdates()
                .flatMap(this::handleFree, maxConcurrentChats)
                .subscribe(
                    ignored -> { },
                    error -> log.error("Bot pipeline terminated unexpectedly", error)));

        subscriptions.add(
            outboundMessageBus.messages()
                .publishOn(Schedulers.boundedElastic())
                .subscribe(
                    messageExecutor::execute,
                    error -> log.error("Bot pipeline terminated unexpectedly", error)));
    }

    @PreDestroy
    public void shutdown() {
        if (!subscriptions.isDisposed()) {
            subscriptions.dispose();
        }
    }

    /**
     * Runs on this bot's own intake thread, one update at a time. An update no handler wants never reaches the bus, so
     * it opens no chat stream; one the bus refuses is dropped, not rethrown.
     */
    @Override
    public void consume(Update update) {
        log.debug("Received update id={}", update.getUpdateId());
        if (!updateHandler.wants(update)) {
            log.debug("Dropped update {} ({}): no handler takes it", update.getUpdateId(), UpdateKinds.name(update));
            return;
        }
        try {
            if (UpdateKinds.inChatQueue(update)) {
                inboundUpdateBus.emit(update);
            } else {
                inboundUpdateBus.emitFree(update);
            }
        } catch (RuntimeException ex) {
            log.warn("Dropped update {}: the inbound bus refused it", update.getUpdateId(), ex);
        }
    }

    /** On its own, never behind a chat's dispatch; a failure goes to the error handlers, as a chat's does. */
    private Flux<PartialBotApiMethod<?>> handleFree(UpdateWrapper update) {
        return Flux.defer(() -> updateHandler.handleFree(update, errorHandler::handle))
            .subscribeOn(Schedulers.boundedElastic())
            .onErrorResume(error -> {
                log.warn("Handling update {} failed", update.getUpdate().getUpdateId(), error);
                return methodAnswer(error).doOnNext(messageExecutor::execute);
            });
    }

    private Flux<PartialBotApiMethod<?>> handleChat(ChatUpdateStream stream) {
        var updates = stream.updates().publishOn(Schedulers.boundedElastic());
        return updateHandler.handleUpdates(updates, errorHandler::handle)
            .onErrorResume(error -> {
                log.warn("Handling pipeline error in chat {}", stream.chatId(), error);
                return methodAnswer(error).doOnNext(messageExecutor::execute);
            });
    }

    /** The error handlers' answer when it is a method; anything else needs a conversation to be shown in. */
    private Mono<PartialBotApiMethod<?>> methodAnswer(Throwable error) {
        return errorHandler.handle(error).<PartialBotApiMethod<?>>flatMap(answer -> {
            if (answer instanceof PartialBotApiMethod<?> method) {
                return Mono.<PartialBotApiMethod<?>>just(method);
            }
            log.warn("{} cannot be shown outside a conversation, so it is not sent", answer.getClass().getSimpleName());
            return Mono.empty();
        });
    }
}

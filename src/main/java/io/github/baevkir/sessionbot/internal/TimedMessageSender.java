package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.MessageRef;
import io.github.baevkir.sessionbot.MessageSender;
import io.github.baevkir.sessionbot.SentMessage;
import io.github.baevkir.sessionbot.TelegramCallException;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.event.Level;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendMediaGroup;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import reactor.core.publisher.Mono;

import java.io.Serializable;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeoutException;

/** A {@link MessageSender} whose every call fails once it has waited {@code timeout} for Telegram's answer. */
@Slf4j
public final class TimedMessageSender implements MessageSender {

    private final MessageSender sender;
    private final Duration timeout;
    private final boolean quiet;

    public TimedMessageSender(MessageSender sender, Duration timeout) {
        this(sender, timeout, false);
    }

    /** With a {@code quiet} sender, a call with no answer in time is logged at DEBUG. */
    TimedMessageSender(MessageSender sender, Duration timeout, boolean quiet) {
        this.sender = Objects.requireNonNull(sender, "sender");
        this.timeout = requirePositive(timeout);
        this.quiet = quiet;
    }

    @Override
    public Mono<Message> send(PartialBotApiMethod<Message> method) {
        return timed(sender.send(method), method, TelegramCallClassifier.chatIdOf(method));
    }

    @Override
    public Mono<SentMessage> sendWithResult(PartialBotApiMethod<Message> method) {
        return timed(sender.sendWithResult(method), method, TelegramCallClassifier.chatIdOf(method));
    }

    @Override
    public Mono<List<Message>> sendMediaGroup(SendMediaGroup group) {
        return timed(sender.sendMediaGroup(group), group, group.getChatId());
    }

    @Override
    public Mono<Void> edit(PartialBotApiMethod<? extends Serializable> edit) {
        return timed(sender.edit(edit), edit, TelegramCallClassifier.chatIdOf(edit));
    }

    @Override
    public Mono<Void> delete(String chatId, Integer messageId) {
        var delete = messageId == null ? null : DeleteMessage.builder().chatId(chatId).messageId(messageId).build();
        return timed(sender.delete(chatId, messageId), delete, chatId);
    }

    @Override
    public Mono<Void> delete(String chatId, Collection<Integer> messageIds) {
        return timed(sender.delete(chatId, messageIds), null, chatId);
    }

    @Override
    public Mono<Void> delete(MessageRef ref) {
        var delete = ref.delete().orElse(null);
        return timed(sender.delete(ref), delete, delete == null ? null : TelegramCallClassifier.chatIdOf(delete));
    }

    @Override
    public <T extends Serializable> Mono<T> execute(PartialBotApiMethod<T> method) {
        return timed(sender.execute(method), method, TelegramCallClassifier.chatIdOf(method));
    }

    /** The same sender bounded by {@code timeout} instead of this one's. */
    @Override
    public MessageSender withTimeout(Duration timeout) {
        return new TimedMessageSender(sender, timeout, quiet);
    }

    @Override
    public MessageSender quiet() {
        return quiet ? this : new TimedMessageSender(ExecutorMessageSender.quietOf(sender), timeout, true);
    }

    static Duration requirePositive(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("A timeout must be positive, not " + timeout);
        }
        return timeout;
    }

    private <T> Mono<T> timed(Mono<T> call, PartialBotApiMethod<?> method, String chatId) {
        return call.timeout(timeout, Mono.defer(() -> Mono.error(timedOut(method, chatId))));
    }

    private TelegramCallException timedOut(PartialBotApiMethod<?> method, String chatId) {
        var failure = new TelegramCallException(method, chatId, null, null, null,
            new TimeoutException("No answer within " + timeout));
        log.atLevel(quiet ? Level.DEBUG : Level.WARN).log("{}: no answer within {}", failure.getMessage(), timeout);
        return failure;
    }
}

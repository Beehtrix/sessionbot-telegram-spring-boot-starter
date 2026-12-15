package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.MessageRef;
import io.github.baevkir.sessionbot.TelegramCallException;
import io.github.baevkir.sessionbot.screen.Screen;
import io.github.baevkir.sessionbot.screen.ScreenSender;
import lombok.extern.slf4j.Slf4j;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeoutException;

/** A {@link ScreenSender} whose every call fails once it has waited {@code timeout} for an answer. */
@Slf4j
public final class TimedScreenSender implements ScreenSender {

    private final ScreenSender sender;
    private final Duration timeout;

    public TimedScreenSender(ScreenSender sender, Duration timeout) {
        this.sender = Objects.requireNonNull(sender, "sender");
        this.timeout = TimedMessageSender.requirePositive(timeout);
    }

    @Override
    public Mono<Message> onCard(CommandContext context, Screen screen) {
        return timed(sender.onCard(context, screen), context.getChatId());
    }

    @Override
    public Mono<Message> send(String chatId, Screen screen, User viewer) {
        return timed(sender.send(chatId, screen, viewer), chatId);
    }

    @Override
    public Mono<Message> show(String chatId, int messageId, Screen screen, User viewer) {
        return timed(sender.show(chatId, messageId, screen, viewer), chatId);
    }

    @Override
    public Mono<MessageRef> show(MessageRef card, Screen screen, User viewer) {
        return timed(sender.show(card, screen, viewer), chatIdOf(card));
    }

    @Override
    public Mono<Void> edit(MessageRef card, Screen screen, User viewer) {
        return timed(sender.edit(card, screen, viewer), chatIdOf(card));
    }

    @Override
    public Mono<Void> edit(String chatId, int messageId, Screen screen, User viewer) {
        return timed(sender.edit(chatId, messageId, screen, viewer), chatId);
    }

    @Override
    public Mono<MessageRef> sendEphemeral(CommandContext context, Screen screen) {
        return timed(sender.sendEphemeral(context, screen), context.getChatId());
    }

    @Override
    public Mono<List<Message>> sendAlbum(String chatId, Screen album, User viewer) {
        return timed(sender.sendAlbum(chatId, album, viewer), chatId);
    }

    @Override
    public Mono<MessageRef> showOnCard(CommandContext context, Screen screen) {
        return timed(sender.showOnCard(context, screen), context.getChatId());
    }

    /** The same sender bounded by {@code timeout} instead of this one's. */
    @Override
    public ScreenSender withTimeout(Duration timeout) {
        return new TimedScreenSender(sender, timeout);
    }

    private static String chatIdOf(MessageRef ref) {
        return switch (ref) {
            case MessageRef.Chat chat -> chat.chatId();
            case MessageRef.Ephemeral ephemeral -> ephemeral.chatId();
            case MessageRef.Inline inline -> null;
        };
    }

    private <T> Mono<T> timed(Mono<T> call, String chatId) {
        return call.timeout(timeout, Mono.defer(() -> Mono.error(timedOut(chatId))));
    }

    private TelegramCallException timedOut(String chatId) {
        var failure = new TelegramCallException(null, chatId, null, null, null,
            new TimeoutException("No answer within " + timeout));
        log.warn("{}: no answer within {}", failure.getMessage(), timeout);
        return failure;
    }
}

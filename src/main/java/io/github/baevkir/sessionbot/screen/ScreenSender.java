package io.github.baevkir.sessionbot.screen;

import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.MessageRef;
import io.github.baevkir.sessionbot.internal.TimedScreenSender;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;

/**
 * Shows a screen from app code, when the caller needs the message it ended up in or is outside a command. Each
 * {@code Mono} is cold. It fails with a {@code TelegramCallException} left after the fallbacks, or with an
 * {@code IllegalArgumentException} when the screen does not render. {@code viewer} picks the locale; {@code null}
 * is the bot-wide one.
 */
public interface ScreenSender {

    /**
     * Edits the card the context was opened from, else sends a new message, as {@code Response.onCard} does;
     * emits the card as the context holds it (its id is right, its text and keyboard are the earlier ones), or
     * the message sent in its place. A card of another kind, such as a photo for a text screen, is deleted once
     * the new message is sent.
     */
    Mono<Message> onCard(CommandContext context, Screen screen);

    /** Sends the screen as a new message and emits it; an album emits its first message. */
    Mono<Message> send(String chatId, Screen screen, User viewer);

    /**
     * Edits the message, completing empty; when it is gone or cannot be edited, sends a new one and emits it, and
     * when it is of another kind, deletes it after that.
     */
    Mono<Message> show(String chatId, int messageId, Screen screen, User viewer);

    /**
     * Edits the message, of any kind, and emits its ref; when it is gone or cannot be edited, sends a new one where
     * it was (an ephemeral one to its receiver only) and emits that one's ref. A message of another kind, such as a
     * photo for a text screen, is deleted once the new one is sent. An inline-mode message has nowhere to send to,
     * so it fails. The default handles only a chat message without a business connection.
     */
    default Mono<MessageRef> show(MessageRef card, Screen screen, User viewer) {
        if (card instanceof MessageRef.Chat chat && chat.businessConnectionId() == null) {
            return show(chat.chatId(), chat.messageId(), screen, viewer).map(MessageRef::of).defaultIfEmpty(card);
        }
        return Mono.error(new UnsupportedOperationException(
            getClass().getSimpleName() + " cannot show a screen on " + card));
    }

    /**
     * Edits the message, of any kind, and completes empty, an unchanged one too. It never sends one in its place: a
     * message that is gone or cannot be edited fails with a {@code MessageUnavailableException}, and a screen no edit
     * makes, such as a sticker, with an {@code IllegalArgumentException} before any call. The default cannot edit.
     */
    default Mono<Void> edit(MessageRef card, Screen screen, User viewer) {
        return Mono.error(new UnsupportedOperationException(
            getClass().getSimpleName() + " cannot edit a screen; the starter's ScreenSender can"));
    }

    /** As {@link #edit(MessageRef, Screen, User)}, for a chat message. */
    default Mono<Void> edit(String chatId, int messageId, Screen screen, User viewer) {
        return edit(MessageRef.chat(chatId, messageId), screen, viewer);
    }

    /**
     * Sends the screen only to the member who acts in {@code context}, as {@code Response.sendEphemeral} does, and
     * emits the ref of the message sent; completes empty when Telegram refuses to send it privately.
     */
    default Mono<MessageRef> sendEphemeral(CommandContext context, Screen screen) {
        return Mono.error(new UnsupportedOperationException(
            getClass().getSimpleName() + " cannot send a private screen; the starter's ScreenSender can"));
    }

    /**
     * Sends an album and emits its messages, one per item, so each can be shown a screen of its own later. An album
     * is only sent: shown on a card or edited onto one, it fails with an {@code IllegalArgumentException}. The
     * default cannot.
     */
    default Mono<List<Message>> sendAlbum(String chatId, Screen album, User viewer) {
        return Mono.error(new UnsupportedOperationException(
            getClass().getSimpleName() + " cannot send an album; the starter's ScreenSender can"));
    }

    /** As {@link #onCard}, for a card of any kind, emitting the ref of the message the screen ended up in. */
    default Mono<MessageRef> showOnCard(CommandContext context, Screen screen) {
        return onCard(context, screen).map(MessageRef::of);
    }

    /**
     * The same sender with each call bounded by {@code timeout}: one with no answer in time fails with a plain
     * {@code TelegramCallException} and may still have landed. A sender the library wrote bounds each Telegram call
     * instead.
     */
    default ScreenSender withTimeout(Duration timeout) {
        return new TimedScreenSender(this, timeout);
    }
}

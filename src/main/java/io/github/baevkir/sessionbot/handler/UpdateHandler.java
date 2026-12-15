package io.github.baevkir.sessionbot.handler;

import io.github.baevkir.sessionbot.CommandContext;
import org.reactivestreams.Publisher;
import org.telegram.telegrambots.meta.api.objects.Update;

/**
 * Handles any update the starter does not handle itself: an edit, a reaction, an inline query, a payment, a join
 * request, a sticker or location sent outside a command, and so on. The first bean (in bean order) whose
 * {@link #supports} matches wins. An update waiting in its chat's queue never becomes part of the chat's conversation.
 */
public interface UpdateHandler {

    boolean supports(Update update);

    /**
     * {@code context.getChatId()} is the update's chat, {@code null} when it names none; {@code getUser()} who acted.
     * Emits Telegram methods, Screens (run as {@code Response.onCard}: on a tap on an inline message they edit that
     * message, otherwise they send a new one) or Responses; any other element is skipped.
     */
    Publisher<?> handle(CommandContext context, Update update);

    /**
     * Whether the {@code AuthInterceptor} must admit the update's sender first. Return {@code false} for updates from
     * strangers by nature, such as a join request, a new member or a first payment. An update with no sender (a channel
     * post, an anonymous reaction) is never checked: the handler decides whom to serve.
     */
    default boolean requiresAuthorization(Update update) {
        return true;
    }
}

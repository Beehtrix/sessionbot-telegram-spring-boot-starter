package io.github.baevkir.sessionbot.handler;

import io.github.baevkir.sessionbot.CommandContext;
import org.reactivestreams.Publisher;

/**
 * Learns that the bot's own membership changed: a user blocked or unblocked it, or it was added to or removed from a
 * group or channel. Every bean gets each change, in bean order, without the {@code AuthInterceptor}: it is a fact
 * about the bot, and nothing is answered to the user.
 */
public interface BotMembershipHandler {

    /** Emits Telegram methods, Screens (shown as a new message) or Responses; any other element is skipped. */
    Publisher<?> changed(CommandContext context, BotMembership change);
}

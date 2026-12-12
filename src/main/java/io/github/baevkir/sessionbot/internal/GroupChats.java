package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.MessageRef;
import io.github.baevkir.sessionbot.UpdateWrapper;
import lombok.extern.slf4j.Slf4j;
import org.telegram.telegrambots.meta.api.methods.botapimethods.BotApiMethod;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.ReplyParameters;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ForceReplyKeyboard;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/** What a group chat's updates say about whom they are meant for. */
@Slf4j
final class GroupChats {

    private GroupChats() {
    }

    static boolean isGroup(String chatType) {
        return "group".equals(chatType) || "supergroup".equals(chatType);
    }

    /**
     * Whether the message replies to a message of this bot, named {@code botUsername}. In a forum topic every message
     * replies to the topic's creation, which is no reply to the bot even when the bot created the topic.
     */
    static boolean repliesToBot(Message message, String botUsername) {
        var repliedTo = message.getReplyToMessage();
        if (botUsername == null || repliedTo == null || repliedTo.getFrom() == null
            || repliedTo.hasForumTopicCreated()) {
            return false;
        }
        var author = repliedTo.getFrom();
        return Boolean.TRUE.equals(author.getIsBot()) && botUsername.equalsIgnoreCase(author.getUserName());
    }

    /** Whether a group message may be meant for the bot: a command, or a reply to the bot. */
    static boolean addressed(Message message, String botUsername) {
        return message.hasText() && message.getText().startsWith("/") || repliesToBot(message, botUsername);
    }

    /** Where a group's message or tap goes, given its members' conversations. */
    static Route route(UpdateWrapper update, ChatConversations conversations, String botUsername,
                       Predicate<String> knownCommand) {
        var member = update.getFrom();
        if (update.getUpdate().hasCallbackQuery()) {
            var owner = tappedPrompt(update).flatMap(conversations::askedBy);
            if (owner.isPresent() && !sameMember(owner.get().getUser(), member)) {
                return Route.NOT_YOURS;
            }
            if (update.isCommand()) {
                return Route.OPEN;
            }
            return owner.isPresent() ? Route.CONTINUE : Route.STALE;
        }
        if (update.isCommand()) {
            // a command that names no bot may be meant for another one
            var forNoBot = update.getAddressee().isEmpty();
            return forNoBot && !knownCommand.test(update.getCommand()) ? Route.IGNORE : Route.OPEN;
        }
        var message = update.getUpdate().getMessage();
        var repliedTo = message.getReplyToMessage();
        if (repliedTo != null) {
            var owner = repliedToRef(repliedTo).flatMap(conversations::askedBy);
            if (owner.isPresent()) {
                return sameMember(owner.get().getUser(), member) ? Route.CONTINUE : Route.IGNORE;
            }
        }
        return repliesToBot(message, botUsername) ? Route.BARE : Route.ELSEWHERE;
    }

    /**
     * Makes a prompt open the reply field for its member: a {@code ForceReply} when it has no markup, replying to the
     * member's latest message in the conversation when it replies to nothing. An ephemeral prompt is left as it is.
     */
    static void asGroupPrompt(SendMessage prompt, ConversationState conversation) {
        if (prompt.getEphemeralMessageParameters() != null) {
            return;
        }
        asPrompt(prompt);
        if (prompt.getReplyParameters() == null && prompt.getReplyToMessageId() == null) {
            latestMessageId(conversation).ifPresent(messageId -> prompt.setReplyParameters(ReplyParameters.builder()
                .messageId(messageId)
                .allowSendingWithoutReply(true)
                .build()));
        }
    }

    /**
     * Shapes a text prompt of the conversation: privately as {@code asPrompt}, in a group as {@code asGroupPrompt};
     * any other send, or one in a private chat, is left as it is.
     */
    static void asPromptOf(PartialBotApiMethod<?> send, ConversationState conversation) {
        if (!(send instanceof SendMessage prompt)) {
            return;
        }
        if (conversation.isEphemeral()) {
            asPrompt(prompt);
        } else if (conversation.inGroup()) {
            asGroupPrompt(prompt, conversation);
        }
    }

    /** Makes a prompt open its member's reply field: a selective {@code ForceReply} when it has no markup. */
    static void asPrompt(SendMessage prompt) {
        if (prompt.getReplyMarkup() == null) {
            prompt.setReplyMarkup(ForceReplyKeyboard.builder().forceReply(true).selective(true).build());
        }
    }

    /** The deletes of the conversation's prompts. */
    static List<BotApiMethod<Boolean>> promptDeletes(ConversationState conversation) {
        return deletes(prompts(conversation));
    }

    /** The deletes of the conversation's prompts but the one the replacing tap was on: its command may edit it. */
    static List<BotApiMethod<Boolean>> promptDeletes(ConversationState conversation, UpdateWrapper replacing) {
        var prompts = prompts(conversation);
        tappedPrompt(replacing).ifPresent(prompts::remove);
        return deletes(prompts);
    }

    /** The replied-to message's ref; empty for one Telegram's data cannot make, such as an ephemeral id alone. */
    static Optional<MessageRef> repliedToRef(Message repliedTo) {
        try {
            return Optional.of(MessageRef.of(repliedTo));
        } catch (IllegalArgumentException unknown) {
            return Optional.empty();
        }
    }

    /** The tapped message's ref; empty when it has none, or one Telegram's data cannot make. */
    static Optional<MessageRef> tappedPrompt(UpdateWrapper update) {
        try {
            return TappedMessages.refOf(update);
        } catch (IllegalArgumentException unknown) {
            return Optional.empty();
        }
    }

    /** The id of the member's latest message in the conversation: a typed answer, else the typed command. */
    private static Optional<Integer> latestMessageId(ConversationState conversation) {
        return conversation.getUpdates().reversed().stream()
            .map(UpdateWrapper::getMessageId)
            .flatMap(Optional::stream)
            .findFirst()
            .or(() -> conversation.getCommandUpdate().getMessageId());
    }

    private static boolean sameMember(User owner, User member) {
        return owner != null && member != null && owner.getId().equals(member.getId());
    }

    /**
     * The conversation's prompts, each once, since a prompt edited in place is recorded again; a kept prompt, and one
     * whose ref Telegram's data cannot make, are left out, so they stay in the chat.
     */
    private static Set<MessageRef> prompts(ConversationState conversation) {
        var prompts = new LinkedHashSet<MessageRef>();
        for (var question : conversation.getQuestionMessages()) {
            try {
                prompts.add(MessageRef.of(question));
            } catch (IllegalArgumentException refused) {
                log.warn("A prompt of the conversation in chat {} is left in place", conversation.getChatId(), refused);
            }
        }
        prompts.removeIf(conversation::isKept);
        return prompts;
    }

    private static List<BotApiMethod<Boolean>> deletes(Set<MessageRef> prompts) {
        var deletes = new ArrayList<BotApiMethod<Boolean>>();
        prompts.forEach(prompt -> prompt.delete().ifPresent(deletes::add));
        return deletes;
    }

    /** Where a group's update goes. */
    enum Route {
        /** A command: a new conversation for the sender, replacing their own. */
        OPEN,
        /** An answer to the sender's own prompt. */
        CONTINUE,
        /** A reply to a message of the bot that is no open prompt: handled as an update outside any command. */
        BARE,
        /** A tap on another member's prompt. */
        NOT_YOURS,
        /** An answer tap on a message no open conversation asked. */
        STALE,
        /** A command for another bot, or a reply to another member's prompt. */
        IGNORE,
        /** Not addressed to the bot: only the update handlers see it. */
        ELSEWHERE
    }
}

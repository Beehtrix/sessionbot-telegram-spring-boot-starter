package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.MessageRef;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.internal.GroupChats.Route;
import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.ephemeral.EphemeralMessageParameters;
import org.telegram.telegrambots.meta.api.objects.forum.ForumTopicCreated;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ForceReplyKeyboard;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

class GroupChatsTest {

    private static final Predicate<String> KNOWN = Set.of("order", "help")::contains;

    @Test
    void groupsAreGroupAndSupergroup() {
        assertThat(GroupChats.isGroup("group")).isTrue();
        assertThat(GroupChats.isGroup("supergroup")).isTrue();
        assertThat(GroupChats.isGroup("private")).isFalse();
        assertThat(GroupChats.isGroup("channel")).isFalse();
        assertThat(GroupChats.isGroup(null)).isFalse();
    }

    @Test
    void aReplyToTheBotMatchesItsUsernameInAnyCase() {
        var reply = Fixtures.groupReplyUpdate(1, 101, Fixtures.alice(), "book", 500).getMessage();
        reply.getReplyToMessage().getFrom().setUserName("testbot");

        assertThat(GroupChats.repliesToBot(reply, "TestBot")).isTrue();
    }

    @Test
    void aReplyToAHumanNamedLikeTheBotIsNoReplyToIt() {
        var reply = Fixtures.groupReplyUpdate(1, 101, Fixtures.alice(), "book", 500).getMessage();
        reply.getReplyToMessage().getFrom().setIsBot(false);

        assertThat(GroupChats.repliesToBot(reply, "TestBot")).isFalse();
    }

    @Test
    void withoutABotUsernameNothingRepliesToTheBot() {
        var reply = Fixtures.groupReplyUpdate(1, 101, Fixtures.alice(), "book", 500).getMessage();

        assertThat(GroupChats.repliesToBot(reply, null)).isFalse();
    }

    @Test
    void aMessageInAForumTopicTheBotCreatedIsNoReplyToIt() {
        var message = Fixtures.groupReplyUpdate(1, 101, Fixtures.alice(), "hi all", 600).getMessage();
        message.getReplyToMessage().setForumTopicCreated(
            ForumTopicCreated.builder().name("Orders").iconColor(0x6FB9F0).build());

        assertThat(GroupChats.repliesToBot(message, "TestBot")).isFalse();
    }

    @Test
    void aMessageThatRepliesToNothingIsNoReplyToTheBot() {
        assertThat(GroupChats.repliesToBot(Fixtures.groupMessage(100, Fixtures.alice(), "hi"), "TestBot")).isFalse();
    }

    @Test
    void commandsAndRepliesToTheBotAreAddressed() {
        assertThat(GroupChats.addressed(Fixtures.groupMessage(100, Fixtures.alice(), "/order"), "TestBot")).isTrue();
        assertThat(GroupChats.addressed(Fixtures.groupMessage(100, Fixtures.alice(), "lol"), "TestBot")).isFalse();
        assertThat(GroupChats.addressed(
            Fixtures.groupReplyUpdate(1, 101, Fixtures.alice(), "hi", 600).getMessage(), "TestBot")).isTrue();
    }

    @Test
    void aMessageWithoutTextIsAddressedOnlyAsAReply() {
        assertThat(GroupChats.addressed(Fixtures.groupMessage(100, Fixtures.alice(), null), "TestBot")).isFalse();
    }

    @Test
    void aTapOnAnotherMembersPromptIsNotYours() {
        assertThat(route(Fixtures.groupTapUpdate(1, 501, Fixtures.alice(), "x"))).isEqualTo(Route.NOT_YOURS);
        assertThat(route(Fixtures.groupTapUpdate(2, 501, Fixtures.alice(), "/order?buy"))).isEqualTo(Route.NOT_YOURS);
    }

    @Test
    void aCommandTapElsewhereOpensAConversation() {
        assertThat(route(Fixtures.groupTapUpdate(1, 600, Fixtures.alice(), "/order?buy"))).isEqualTo(Route.OPEN);
    }

    @Test
    void aTapOnTheTappersOwnPromptContinues() {
        assertThat(route(Fixtures.groupTapUpdate(1, 500, Fixtures.alice(), "x"))).isEqualTo(Route.CONTINUE);
    }

    @Test
    void anAnswerTapNobodyAskedForIsStale() {
        assertThat(route(Fixtures.groupTapUpdate(1, 600, Fixtures.alice(), "x"))).isEqualTo(Route.STALE);
    }

    @Test
    void aTapWhoseRefCannotBeBuiltIsStale() {
        var tap = Fixtures.groupTapUpdate(1, 600, Fixtures.alice(), "x");
        ((Message) tap.getCallbackQuery().getMessage()).setReceiverUser(Fixtures.bob());

        assertThat(route(tap)).isEqualTo(Route.STALE);
    }

    @Test
    void aKnownCommandOpensAndAnUnknownOneForNoBotIsIgnored() {
        assertThat(route(Fixtures.groupMessageUpdate(1, 100, Fixtures.alice(), "/order?buy"))).isEqualTo(Route.OPEN);
        assertThat(route(Fixtures.groupMessageUpdate(2, 101, Fixtures.alice(), "/nosuch"))).isEqualTo(Route.IGNORE);
        assertThat(route(Fixtures.groupMessageUpdate(3, 102, Fixtures.alice(), "/nosuch@TestBot")))
            .isEqualTo(Route.OPEN);
    }

    @Test
    void aReplyToTheMembersPromptContinuesAndToAnothersIsIgnored() {
        assertThat(route(Fixtures.groupReplyUpdate(1, 100, Fixtures.alice(), "book", 500))).isEqualTo(Route.CONTINUE);
        assertThat(route(Fixtures.groupReplyUpdate(2, 101, Fixtures.alice(), "book", 501))).isEqualTo(Route.IGNORE);
    }

    @Test
    void aReplyToAnyOtherBotMessageIsBare() {
        assertThat(route(Fixtures.groupReplyUpdate(1, 100, Fixtures.alice(), "hello", 600))).isEqualTo(Route.BARE);
    }

    @Test
    void chatterAndServiceMessagesGoElsewhere() {
        var joined = Fixtures.groupMessageUpdate(2, 101, Fixtures.alice(), null);
        joined.getMessage().setNewChatMembers(List.of(Fixtures.bob()));

        assertThat(route(Fixtures.groupMessageUpdate(1, 100, Fixtures.alice(), "lol"))).isEqualTo(Route.ELSEWHERE);
        assertThat(route(joined)).isEqualTo(Route.ELSEWHERE);
    }

    @Test
    void aReplyToTheMembersEphemeralPromptContinuesIt() {
        assertThat(privateRoute(Fixtures.groupEphemeralReplyUpdate(3, 7003, Fixtures.alice(), "book", 900)))
            .isEqualTo(Route.CONTINUE);
    }

    @Test
    void aReplyToAnotherMembersEphemeralPromptIsNoAnswer() {
        var update = Fixtures.groupEphemeralReplyUpdate(3, 7004, Fixtures.bob(), "pen", 900);
        update.getMessage().getReplyToMessage().setReceiverUser(Fixtures.alice());

        assertThat(privateRoute(update)).isEqualTo(Route.IGNORE);
    }

    @Test
    void aReplyToTheSameEphemeralIdOfAnotherReceiverMatchesNoPrompt() {
        assertThat(privateRoute(Fixtures.groupEphemeralReplyUpdate(3, 7004, Fixtures.bob(), "pen", 900)))
            .isEqualTo(Route.BARE);
    }

    @Test
    void aReplyToAnEphemeralMessageWithoutReceiverMatchesNoPrompt() {
        var update = Fixtures.groupEphemeralReplyUpdate(3, 7003, Fixtures.alice(), "book", 900);
        update.getMessage().getReplyToMessage().setReceiverUser(null);

        assertThat(privateRoute(update)).isEqualTo(Route.BARE);
    }

    @Test
    void aPromptWithoutMarkupForcesAReplyFromItsMember() {
        var conversation = ConversationState.forCommand(
            Fixtures.wrap(Fixtures.groupMessageUpdate(1, 100, Fixtures.alice(), "/order?buy")));
        var prompt = prompt();

        GroupChats.asGroupPrompt(prompt, conversation);

        assertThat(prompt.getReplyMarkup()).isInstanceOfSatisfying(ForceReplyKeyboard.class, keyboard -> {
            assertThat(keyboard.getForceReply()).isTrue();
            assertThat(keyboard.getSelective()).isTrue();
        });
        assertThat(prompt.getReplyParameters().getMessageId()).isEqualTo(100);
        assertThat(prompt.getReplyParameters().getAllowSendingWithoutReply()).isTrue();
    }

    @Test
    void thePromptRepliesToTheMembersLatestMessage() {
        var conversation = ConversationState.forCommand(
                Fixtures.wrap(Fixtures.groupMessageUpdate(1, 100, Fixtures.alice(), "/order?buy")))
            .addUpdate(Fixtures.wrap(Fixtures.groupReplyUpdate(2, 103, Fixtures.alice(), "x", 500)));
        var prompt = prompt();

        GroupChats.asGroupPrompt(prompt, conversation);

        assertThat(prompt.getReplyParameters().getMessageId()).isEqualTo(103);
    }

    @Test
    void aGroupPromptNeverRepliesToAnEphemeralMessage() {
        var conversation = ConversationState.forCommand(
                Fixtures.wrap(Fixtures.groupMessageUpdate(1, 100, Fixtures.alice(), "/order?buy")))
            .addUpdate(Fixtures.wrap(Fixtures.groupEphemeralReplyUpdate(2, 7002, Fixtures.alice(), "x", 950)));
        var prompt = prompt();

        GroupChats.asGroupPrompt(prompt, conversation);

        assertThat(prompt.getReplyParameters().getMessageId()).isEqualTo(100);
    }

    @Test
    void aConversationOpenedByATapHasNoReplyTarget() {
        var conversation = ConversationState.forCommand(
                Fixtures.wrap(Fixtures.groupTapUpdate(1, 600, Fixtures.alice(), "/order?buy")))
            .addUpdate(Fixtures.wrap(Fixtures.groupTapUpdate(2, 500, Fixtures.alice(), "x")));
        var prompt = prompt();

        GroupChats.asGroupPrompt(prompt, conversation);

        assertThat(prompt.getReplyMarkup()).isInstanceOf(ForceReplyKeyboard.class);
        assertThat(prompt.getReplyParameters()).isNull();
    }

    @Test
    void aPromptKeepsItsOwnKeyboardAndReplyTarget() {
        var conversation = ConversationState.forCommand(
            Fixtures.wrap(Fixtures.groupMessageUpdate(1, 100, Fixtures.alice(), "/order?size")));
        var keyboard = InlineKeyboardMarkup.builder()
            .keyboardRow(new InlineKeyboardRow(InlineKeyboardButton.builder().text("Small").callbackData("s").build()))
            .build();
        var prompt = prompt();
        prompt.setReplyMarkup(keyboard);
        prompt.setReplyToMessageId(42);

        GroupChats.asGroupPrompt(prompt, conversation);

        assertThat(prompt.getReplyMarkup()).isSameAs(keyboard);
        assertThat(prompt.getReplyToMessageId()).isEqualTo(42);
        assertThat(prompt.getReplyParameters()).isNull();
    }

    @Test
    void anEphemeralPromptIsLeftAlone() {
        var conversation = ConversationState.forCommand(
            Fixtures.wrap(Fixtures.groupMessageUpdate(1, 100, Fixtures.alice(), "/order?buy")));
        var prompt = prompt();
        prompt.setEphemeralMessageParameters(EphemeralMessageParameters.builder().receiverUserId(7L).build());

        GroupChats.asGroupPrompt(prompt, conversation);

        assertThat(prompt.getReplyMarkup()).isNull();
        assertThat(prompt.getReplyParameters()).isNull();
    }

    @Test
    void aPromptOpensTheReplyField() {
        var prompt = prompt();

        GroupChats.asPrompt(prompt);

        assertThat(prompt.getReplyMarkup()).isInstanceOfSatisfying(ForceReplyKeyboard.class, keyboard -> {
            assertThat(keyboard.getForceReply()).isTrue();
            assertThat(keyboard.getSelective()).isTrue();
        });
        assertThat(prompt.getReplyParameters()).isNull();
    }

    @Test
    void aPromptKeepsItsKeyboard() {
        var keyboard = InlineKeyboardMarkup.builder()
            .keyboardRow(new InlineKeyboardRow(InlineKeyboardButton.builder().text("Small").callbackData("s").build()))
            .build();
        var prompt = prompt();
        prompt.setReplyMarkup(keyboard);

        GroupChats.asPrompt(prompt);

        assertThat(prompt.getReplyMarkup()).isSameAs(keyboard);
    }

    @Test
    void aPromptEditedInPlaceIsDeletedOnce() {
        var conversation = waiting(Fixtures.alice(), 100, 500)
            .addQuestionMessage(Fixtures.groupMessage(500, Fixtures.bot(), "May"))
            .addQuestionMessage(Fixtures.groupMessage(500, Fixtures.bot(), "June"));

        assertThat(GroupChats.promptDeletes(conversation))
            .singleElement()
            .isInstanceOfSatisfying(DeleteMessage.class, delete -> assertThat(delete.getMessageId()).isEqualTo(500));
    }

    @Test
    void promptDeletesLeaveKeptPrompts() {
        var conversation = waiting(Fixtures.alice(), 100, 200)
            .addKeptPrompt(MessageRef.chat(String.valueOf(Fixtures.GROUP_ID), 300));

        assertThat(GroupChats.promptDeletes(conversation))
            .singleElement()
            .isInstanceOfSatisfying(DeleteMessage.class, delete -> assertThat(delete.getMessageId()).isEqualTo(200));
    }

    @Test
    void asPromptOfAnEphemeralConversationIsAForceReplyOnly() {
        var conversation = waitingPrivately(Fixtures.alice(), 7001, 900);
        var prompt = prompt();

        GroupChats.asPromptOf(prompt, conversation);

        assertThat(prompt.getReplyMarkup()).isInstanceOf(ForceReplyKeyboard.class);
        assertThat(prompt.getReplyParameters()).isNull();
    }

    @Test
    void asPromptOfAPrivateChatLeavesTheSendAlone() {
        var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/order"));
        var prompt = prompt();

        GroupChats.asPromptOf(prompt, conversation);

        assertThat(prompt.getReplyMarkup()).isNull();
        assertThat(prompt.getReplyParameters()).isNull();
    }

    private static SendMessage prompt() {
        return SendMessage.builder().chatId(Fixtures.GROUP_ID).text("product?").build();
    }

    /** Routes {@code update} while alice waits for an answer to prompt 500 and bob to prompt 501. */
    private static Route route(Update update) {
        var conversations = new ChatConversations(Clock.systemUTC(), Duration.ofMinutes(30));
        conversations.put(Fixtures.alice(), waiting(Fixtures.alice(), 100, 500));
        conversations.put(Fixtures.bob(), waiting(Fixtures.bob(), 101, 501));
        return GroupChats.route(Fixtures.wrap(update), conversations, "TestBot", KNOWN);
    }

    /** Routes {@code update} while alice waits for an answer to her private prompt 900 and bob to his 901. */
    private static Route privateRoute(Update update) {
        var conversations = new ChatConversations(Clock.systemUTC(), Duration.ofMinutes(30));
        conversations.put(Fixtures.alice(), waitingPrivately(Fixtures.alice(), 7001, 900));
        conversations.put(Fixtures.bob(), waitingPrivately(Fixtures.bob(), 7002, 901));
        return GroupChats.route(Fixtures.wrap(update), conversations, "TestBot", KNOWN);
    }

    private static ConversationState waitingPrivately(User member, int ephemeralMessageId, int promptId) {
        var command = Fixtures.wrap(Fixtures.groupEphemeralCommandUpdate(1, ephemeralMessageId, member, "/order?buy"));
        return ConversationState.forCommand(command)
            .startProgress()
            .addQuestionMessage(Fixtures.groupEphemeralMessage(promptId, Fixtures.bot(), member, "product?"));
    }

    private static ConversationState waiting(User member, int messageId, int promptId) {
        var command = Fixtures.wrap(Fixtures.groupMessageUpdate(1, messageId, member, "/order?buy"));
        return ConversationState.forCommand(command)
            .startProgress()
            .addQuestionMessage(Fixtures.groupMessage(promptId, Fixtures.bot(), "product?"));
    }
}

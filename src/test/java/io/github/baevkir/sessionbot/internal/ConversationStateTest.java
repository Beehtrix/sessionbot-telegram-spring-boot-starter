package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.MessageRef;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.internal.ConversationState.Prompt;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.objects.message.MaybeInaccessibleMessage;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConversationStateTest {

    @Nested
    @DisplayName("creation guards")
    class Guards {

        @Test
        void forCommandRejectsNonCommandUpdate() {
            var answer = Fixtures.answerWrapper(2, 100, "buy&book");
            assertThatThrownBy(() -> ConversationState.forCommand(answer))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Context should be created only for command.");
        }

        @Test
        void forBareUpdateRejectsCommandUpdate() {
            assertThatThrownBy(() -> ConversationState.forBareUpdate(Fixtures.commandWrapper("/order")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A command opens a command context");
        }

        @Test
        void addUpdateRejectsCommandUpdate() {
            var context = ConversationState.forCommand(Fixtures.commandWrapper("/order"));
            var command = Fixtures.commandWrapper("/order");
            assertThatThrownBy(() -> context.addUpdate(command))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Command should create new context");
        }
    }

    @Nested
    @DisplayName("in a group")
    class InAGroup {

        @Test
        void aSupergroupCommandIsInAGroup() {
            var group = ConversationState.forCommand(
                Fixtures.wrap(Fixtures.groupMessageUpdate(1, 100, Fixtures.alice(), "/order")));
            var direct = ConversationState.forCommand(Fixtures.wrap(Fixtures.messageUpdate(1, 4242L, 100, "/order")));

            assertThat(group.inGroup()).isTrue();
            assertThat(direct.inGroup()).isFalse();
            assertThat(ConversationState.empty().inGroup()).isFalse();
        }

        @Test
        void aCommandConversationIsOpenUntilItCloses() {
            var conversation = ConversationState.forCommand(
                Fixtures.wrap(Fixtures.groupMessageUpdate(1, 100, Fixtures.alice(), "/order")));
            var bare = ConversationState.forBareUpdate(
                Fixtures.wrap(Fixtures.groupMessageUpdate(1, 100, Fixtures.alice(), "hello")));

            assertThat(conversation.isOpen()).isTrue();
            assertThat(conversation.startProgress().isOpen()).isTrue();
            assertThat(conversation.close().isOpen()).isFalse();
            assertThat(bare.isOpen()).isFalse();
        }

        @Test
        void aQuestionIsMatchedByItsRef() {
            var conversation = ConversationState.forCommand(
                    Fixtures.wrap(Fixtures.groupMessageUpdate(1, 100, Fixtures.alice(), "/order?buy")))
                .addQuestionMessage(Fixtures.groupMessage(500, Fixtures.bot(), "product?"));

            assertThat(conversation.asked(MessageRef.chat(String.valueOf(Fixtures.GROUP_ID), 500))).isTrue();
            assertThat(conversation.asked(MessageRef.chat(String.valueOf(Fixtures.GROUP_ID), 501))).isFalse();
        }

        @Test
        void aQuestionWithoutARefNeverMatches() {
            var question = Fixtures.groupMessage(500, Fixtures.bot(), "product?");
            question.setReceiverUser(Fixtures.alice());
            var conversation = ConversationState.forCommand(
                    Fixtures.wrap(Fixtures.groupMessageUpdate(1, 100, Fixtures.alice(), "/order?buy")))
                .addQuestionMessage(question);

            assertThat(conversation.asked(MessageRef.chat(String.valueOf(Fixtures.GROUP_ID), 500))).isFalse();
        }
    }

    @Nested
    @DisplayName("ephemeral")
    class Ephemeral {

        @Test
        void aGroupConversationOpenedByAnEphemeralCommandIsEphemeral() {
            var conversation = ConversationState.forCommand(
                Fixtures.wrap(Fixtures.groupEphemeralCommandUpdate(1, 7001, Fixtures.alice(), "/order?buy")));

            assertThat(conversation.isEphemeral()).isTrue();
        }

        @Test
        void aGroupConversationOpenedByATapOnAnEphemeralMessageIsEphemeral() {
            var conversation = ConversationState.forCommand(
                Fixtures.wrap(Fixtures.groupEphemeralTapUpdate(1, 900, Fixtures.alice(), "/order?buy")));

            assertThat(conversation.isEphemeral()).isTrue();
        }

        @Test
        void aConversationOpenedByAPublicCommandIsNot() {
            var conversation = ConversationState.forCommand(
                Fixtures.wrap(Fixtures.groupMessageUpdate(1, 100, Fixtures.alice(), "/order?buy")));

            assertThat(conversation.isEphemeral()).isFalse();
            assertThat(ConversationState.empty().isEphemeral()).isFalse();
        }

        @Test
        void aRefreshedEphemeralConversationStaysEphemeral() {
            var conversation = ConversationState.forCommand(
                    Fixtures.wrap(Fixtures.groupEphemeralCommandUpdate(1, 7001, Fixtures.alice(), "/order?buy")))
                .refresh(Fixtures.wrap(Fixtures.groupEphemeralTapUpdate(2, 900, Fixtures.alice(), "#refreshContext")));

            assertThat(conversation.isEphemeral()).isTrue();
        }

        @Test
        void anEphemeralMessageInAPrivateChatOpensNoEphemeralConversation() {
            var conversation = ConversationState.forCommand(
                Fixtures.wrap(Fixtures.privateEphemeralMessageUpdate(1, 7001, "/order?buy")));

            assertThat(conversation.isEphemeral()).isFalse();
        }
    }

    @Nested
    @DisplayName("answers by position")
    class Positions {

        @Test
        void aTapOnAnOlderPromptAnswersItsPosition() {
            var conversation = noteConversation().addUpdate(Fixtures.answerWrapper(3, 1001, "changed"));

            assertThat(conversation.getAnswers()).containsExactly("note", "changed");
        }

        @Test
        void aReplyToAnOlderPromptAnswersItsPosition() {
            var conversation = noteConversation()
                .addUpdate(Fixtures.wrap(Fixtures.replyUpdate(3, Fixtures.CHAT_ID, 102, "changed", 1001)));

            assertThat(conversation.getAnswers()).containsExactly("note", "changed");
        }

        @Test
        void typedTextAnswersTheLatestPrompt() {
            var conversation = noteConversation()
                .addUpdate(Fixtures.wrap(Fixtures.messageUpdate(3, Fixtures.CHAT_ID, 102, "second")));

            assertThat(conversation.getAnswers()).containsExactly("note", "first", "second");
        }

        @Test
        void aTapOnAMessageThatIsNoPromptAnswersTheLatestPrompt() {
            var conversation = noteConversation().addUpdate(Fixtures.answerWrapper(3, 555, "second"));

            assertThat(conversation.getAnswers()).containsExactly("note", "first", "second");
        }

        @Test
        void anAtComesBeforeThePrompt() {
            var conversation = noteConversation().addUpdate(Fixtures.answerWrapper(3, 1001, "v#at:2"));

            assertThat(conversation.getAnswers()).containsExactly("note", "first", "v");
        }

        @Test
        void anEditedPromptDoesNotBecomeTheLatest() {
            var conversation = noteConversation()
                .asking(new AskedParameter("required", 1))
                .addQuestionMessage(Fixtures.message(Fixtures.CHAT_ID, 1001, "edited"))
                .addUpdate(Fixtures.wrap(Fixtures.messageUpdate(3, Fixtures.CHAT_ID, 102, "second")));

            assertThat(conversation.getAnswers()).containsExactly("note", "first", "second");
            assertThat(conversation.latestPrompt().map(ConversationState.Prompt::asked))
                .contains(new AskedParameter("optional", 2));
        }

        @Test
        void gapsAreNullAndTrailingGapsTrimmed() {
            var conversation = noteConversation().write(4, List.of("x"));

            assertThat(conversation.getAnswers()).containsExactly("note", "first", null, null, "x");
            assertThat(conversation.clearAnswer(4).getAnswers()).containsExactly("note", "first");
        }

        @Test
        void anOpeningTapsPositionShiftsItsAnswers() {
            var conversation = ConversationState.forCommand(Fixtures.buttonCommandWrapper("/order?pen#at:1"));

            assertThat(conversation.getAnswers()).containsExactly(null, "pen");
        }

        @Test
        void withoutAPositionedPromptAnswersFillTheFirstGap() {
            var conversation = ConversationState.forCommand(Fixtures.buttonCommandWrapper("/order?pen#at:1"))
                .addUpdate(Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "buy")));

            assertThat(conversation.getAnswers()).containsExactly("buy", "pen");
        }

        @Test
        void fillAnswersFillsGapsBelowTheCount() {
            var conversation = ConversationState.forCommand(Fixtures.buttonCommandWrapper("/mv?7#at:1"))
                .fillAnswers(2, "null");

            assertThat(conversation.getAnswers()).containsExactly("null", "7");
        }

        @Test
        void aRefreshKeepsThePrompts() {
            var conversation = noteConversation().refresh(Fixtures.answerWrapper(3, 1001, "#refreshContext"));

            assertThat(conversation.answeredPrompt().map(ConversationState.Prompt::asked))
                .contains(new AskedParameter("required", 1));
        }

        @Test
        void ephemeralPromptsAreToldApart() {
            var conversation = ConversationState.forCommand(
                    Fixtures.wrap(Fixtures.groupEphemeralCommandUpdate(1, 7001, Fixtures.alice(), "/order?pair")))
                .asking(new AskedParameter("left", 1))
                .addQuestionMessage(Fixtures.groupEphemeralMessage(7, Fixtures.bot(), Fixtures.alice(), "left?"))
                .asking(new AskedParameter("right", 2))
                .addQuestionMessage(Fixtures.groupEphemeralMessage(8, Fixtures.bot(), Fixtures.alice(), "right?"))
                .addUpdate(Fixtures.wrap(Fixtures.groupEphemeralTapUpdate(2, 7, Fixtures.alice(), "x")));

            assertThat(conversation.answeredPrompt().map(ConversationState.Prompt::asked))
                .contains(new AskedParameter("left", 1));
        }

        /** {@code /order?note} that asked {@code required} (prompt 1001), got "first", then asked {@code optional} (1002). */
        private static ConversationState noteConversation() {
            var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/order?note"))
                .asking(new AskedParameter("required", 1))
                .addQuestionMessage(Fixtures.message(Fixtures.CHAT_ID, 1001, "q"))
                .addUpdate(Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "first")));
            return conversation.write(1, conversation.getPendingArguments())
                .asking(new AskedParameter("optional", 2))
                .addQuestionMessage(Fixtures.message(Fixtures.CHAT_ID, 1002, "q"));
        }
    }

    @Test
    @DisplayName("empty() has no command and no chat; forCommand() is open")
    void emptyAndCommandState() {
        var empty = ConversationState.empty();
        assertThat(empty.hasCommand()).isFalse();
        assertThat(empty.getChatId()).isNull();
        assertThat(empty.getUser()).isNull();
        assertThat(empty.getDynamicParams().isEmpty()).isTrue();

        var context = ConversationState.forCommand(Fixtures.commandWrapper("/order"));
        assertThat(context.hasCommand()).isTrue();
        assertThat(context.getState()).isEqualTo(ContextState.open);
        assertThat(context.getCommand()).isEqualTo("order");
    }

    @Test
    @DisplayName("getAnswers merges command answers and pending arguments")
    void answersMerge() {
        var context = ConversationState.forCommand(Fixtures.commandWrapper("/order?buy"));
        assertThat(context.getAnswers()).containsExactly("buy");

        context.addUpdate(Fixtures.answerWrapper(2, 100, "book"));
        assertThat(context.getAnswers()).containsExactly("buy", "book");
        assertThat(context.getPendingArguments()).containsExactly("book");
    }

    @Test
    @DisplayName("lifecycle open -> progress -> close")
    void lifecycle() {
        var context = ConversationState.forCommand(Fixtures.commandWrapper("/order"));
        assertThat(context.getState()).isEqualTo(ContextState.open);
        context.startProgress();
        assertThat(context.getState()).isEqualTo(ContextState.progress);
        context.close();
        assertThat(context.getState()).isEqualTo(ContextState.close);
    }

    @Test
    @DisplayName("write puts the pending answers in once, then getPendingArguments is empty")
    void writeUsesUpThePendingAnswers() {
        var context = ConversationState.forCommand(Fixtures.commandWrapper("/order?buy"));
        context.addUpdate(Fixtures.answerWrapper(2, 100, "book"));
        assertThat(context.getPendingArguments()).containsExactly("book");

        context.write(1, context.getPendingArguments());

        assertThat(context.getPendingArguments()).isEmpty();
        assertThat(context.getAnswers()).containsExactly("buy", "book");
    }

    @Test
    @DisplayName("addUpdate after a write starts a fresh pending batch for the new update")
    void addUpdateAfterAWriteStartsNewPendingBatch() {
        var context = ConversationState.forCommand(Fixtures.commandWrapper("/order?buy"));
        context.addUpdate(Fixtures.answerWrapper(2, 100, "book"));
        context.write(1, context.getPendingArguments());

        context.addUpdate(Fixtures.answerWrapper(3, 101, "pen"));

        assertThat(context.getPendingArguments()).containsExactly("pen");
        assertThat(context.getAnswers()).containsExactly("buy", "book", "pen");
    }

    @Test
    @DisplayName("refreshContext rebuild keeps command answers and re-applies the latest update")
    void refreshRebuildSemantics() {
        var command = Fixtures.commandWrapper("/order?buy");
        var refreshUpdate = Fixtures.answerWrapper(2, 100, "book#refreshContext");
        var rebuilt = ConversationState.forCommand(command).refresh(refreshUpdate);

        assertThat(rebuilt.getCommand()).isEqualTo("order");
        assertThat(rebuilt.getAnswers()).containsExactly("buy", "book");
        assertThat(rebuilt.getDynamicParams().needRefreshContext()).isTrue();
    }

    @Test
    @DisplayName("getDynamicParams reads the current update, falling back to the command update")
    void dynamicParamsFallback() {
        var context = ConversationState.forCommand(Fixtures.buttonCommandWrapper("/order#approved"));
        assertThat(context.getDynamicParams().hasParam("approved")).isTrue();

        context.addUpdate(Fixtures.answerWrapper(2, 100, "book#initiator:alice"));
        assertThat(context.getDynamicParams().getParam("initiator")).isEqualTo("alice");
    }

    @Test
    @DisplayName("addQuestionMessage rejects null and records the message")
    void questionMessages() {
        var context = ConversationState.forCommand(Fixtures.commandWrapper("/order"));
        assertThatThrownBy(() -> context.addQuestionMessage(null))
            .isInstanceOf(NullPointerException.class)
            .hasMessage("Message is null");
        var message = Fixtures.message(Fixtures.CHAT_ID, 555, "question");
        context.addQuestionMessage(message);
        assertThat(context.getQuestionMessages()).containsExactly(message);
    }

    @Test
    @DisplayName("a bare state carries its update as both opening and current update")
    void bareState() {
        var update = Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "hello"));
        var context = ConversationState.forBareUpdate(update);

        assertThat(context.hasCommand()).isFalse();
        assertThat(context.getCommandUpdate()).isSameAs(update);
        assertThat(context.getCurrentUpdate()).containsSame(update);
        assertThat(context.getChatId()).isEqualTo(String.valueOf(Fixtures.CHAT_ID));
    }

    @Test
    @DisplayName("clearAnswers drops every answer, the pending ones too")
    void clearAnswersDropsThePendingOnesToo() {
        var context = ConversationState.forCommand(Fixtures.commandWrapper("/order?size&xl&a"))
            .addUpdate(Fixtures.answerWrapper(2, 101, "b"));

        context.clearAnswers();

        assertThat(context.getAnswers()).isEmpty();
        assertThat(context.getPendingArguments()).isEmpty();
    }

    @Test
    @DisplayName("refresh starts again from the opening command but keeps what the close cleans up")
    void refreshKeepsWhatTheCloseCleansUp() {
        var typed = Fixtures.answerWrapper(2, 101, "a");
        var refreshTap = Fixtures.answerWrapper(3, 1001, "#refreshContext");
        var context = ConversationState.forCommand(Fixtures.commandWrapper("/order?size&xl"))
            .addUpdate(typed)
            .addQuestionMessage(Fixtures.message(Fixtures.CHAT_ID, 1001, "ask"));

        var refreshed = context.refresh(refreshTap);

        assertThat(refreshed.getAnswers()).containsExactly("size", "xl");
        assertThat(refreshed.getQuestionMessages()).extracting(message -> message.getMessageId()).containsExactly(1001);
        assertThat(refreshed.getUpdates()).containsExactly(typed, refreshTap);
        assertThat(refreshed.getCurrentUpdate()).containsSame(refreshTap);
    }

    @Test
    void fillAnswersPadsTheCommittedAnswers() {
        assertThat(Fixtures.contextFor("/x?a").fillAnswers(3, "null").getAnswers()).containsExactly("a", "null", "null");
        assertThat(Fixtures.contextFor("/x?a").fillAnswers(1, "null").getAnswers()).containsExactly("a");
    }

    @Test
    void fillAnswersGoesBeforeThePendingAnswers() {
        var conversation = Fixtures.contextFor("/x?a").addUpdate(Fixtures.answerWrapper(2, 100, "b"));
        assertThat(conversation.fillAnswers(2, "null").getAnswers()).containsExactly("a", "null", "b");
    }

    @Nested
    @DisplayName("kept prompts and the card")
    class Cards {

        private static final long CHAT_ID = Fixtures.CHAT_ID;
        private static final String CHAT = String.valueOf(CHAT_ID);

        @Test
        void aKeptPromptIsAskedAndIsTheLatest() {
            var conversation = ConversationState.forCommand(Fixtures.buttonCommandWrapper("/task"));
            conversation.asking(new AskedParameter("due", 0)).addKeptPrompt(MessageRef.chat(CHAT, 100));

            assertThat(conversation.asked(MessageRef.chat(CHAT, 100))).isTrue();
            assertThat(conversation.isKept(MessageRef.chat(CHAT, 100))).isTrue();
            assertThat(conversation.latestPrompt()).map(Prompt::asked).contains(new AskedParameter("due", 0));
            assertThat(conversation.getQuestionMessages()).isEmpty();
        }

        @Test
        void anEditedSentPromptIsNotKept() {
            var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/task"));
            conversation.asking(new AskedParameter("due", 0))
                .addQuestionMessage(Fixtures.message(CHAT_ID, 200, "Due?"));
            conversation.addKeptPrompt(MessageRef.chat(CHAT, 200));

            assertThat(conversation.isKept(MessageRef.chat(CHAT, 200))).isFalse();
            assertThat(conversation.getQuestionMessages()).extracting(Message::getMessageId).containsExactly(200);
        }

        @Test
        void theOpeningCardIsTheCardUntilAPromptMovesIt() {
            var conversation = ConversationState.forCommand(Fixtures.buttonCommandWrapper("/task"));
            assertThat(conversation.getCardRef()).contains(MessageRef.chat(CHAT, 100));

            conversation.asking(new AskedParameter("due", 0)).moveCard(Fixtures.message(CHAT_ID, 500, "Due?"), false);

            assertThat(conversation.getCardRef()).contains(MessageRef.chat(CHAT, 500));
            assertThat(conversation.getCardMessage()).map(MaybeInaccessibleMessage::getMessageId).contains(500);
            assertThat(conversation.getOpeningCallbackMessageRef()).contains(MessageRef.chat(CHAT, 100));
            assertThat(conversation.isKept(MessageRef.chat(CHAT, 500))).isTrue();
            assertThat(conversation.asked(MessageRef.chat(CHAT, 500))).isTrue();
        }

        @Test
        void aTypedCommandHasNoCardUntilAPromptMovesOne() {
            assertThat(ConversationState.forCommand(Fixtures.commandWrapper("/task")).getCardRef()).isEmpty();
        }

        @Test
        void aRefreshKeepsTheCardAndTheKeptPrompts() {
            var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/task"));
            conversation.asking(new AskedParameter("due", 0)).moveCard(Fixtures.message(CHAT_ID, 500, "Due?"), false);
            conversation.addKeptPrompt(MessageRef.chat(CHAT, 300));

            var refreshed = conversation.refresh(Fixtures.answerWrapper(2, 500, "#refreshContext"));

            assertThat(refreshed.getCardRef()).contains(MessageRef.chat(CHAT, 500));
            assertThat(refreshed.isKept(MessageRef.chat(CHAT, 300))).isTrue();
        }

        @Test
        void aTapOnAKeptPromptAnswersItsPosition() {
            var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/task?a"));
            conversation.asking(new AskedParameter("due", 1)).addKeptPrompt(MessageRef.chat(CHAT, 100));
            conversation.addUpdate(Fixtures.answerWrapper(2, 100, "x"));

            assertThat(conversation.getAnswers()).containsExactly("a", "x");
        }
    }

    @Nested
    @DisplayName("the messages showing a form's fields")
    class FormFields {

        private static final long CHAT_ID = Fixtures.CHAT_ID;
        private static final String CHAT = String.valueOf(CHAT_ID);

        @Test
        void aMessageRecordedWhileAskingAFieldShowsIt() {
            var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/task"));
            conversation.asking(new AskedParameter("title", 0)).addQuestionMessage(Fixtures.message(CHAT_ID, 500, "Title?"));
            conversation.addQuestionMessage(Fixtures.message(CHAT_ID, 500, "Title: milk"));

            assertThat(conversation.shownMessage("title")).map(Message::getText).contains("Title: milk");
            assertThat(conversation.shownMessage("due")).isEmpty();
        }

        @Test
        void aValueIsKeptByItsMessageUntilItShowsThePromptAgain() {
            var ref = MessageRef.chat(CHAT, 500);
            var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/task")).showsValue(ref, "dad");

            assertThat(conversation.shownValue(ref)).contains("dad");
            assertThat(conversation.showsPrompt(ref).shownValue(ref)).isEmpty();
        }

        @Test
        void aDeletedMessageIsNoPromptAndShowsNothing() {
            var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/task"));
            conversation.asking(new AskedParameter("title", 0)).addQuestionMessage(Fixtures.message(CHAT_ID, 500, "Title?"));
            var ref = MessageRef.chat(CHAT, 500);
            conversation.showsValue(ref, "milk");

            conversation.markDeleted(ref);

            assertThat(conversation.asked(ref)).isFalse();
            assertThat(conversation.getQuestionMessages()).isEmpty();
            assertThat(conversation.shownMessage("title")).isEmpty();
            assertThat(conversation.shownValue(ref)).isEmpty();
            assertThat(conversation.isDeleted(ref)).isTrue();
        }

        @Test
        void aRefreshKeepsTheDeletedMessagesAndShowsTheFormAnew() {
            var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/task"));
            conversation.showsForm(List.of(new AskedParameter("title", 0)))
                .asking(new AskedParameter("title", 0))
                .addQuestionMessage(Fixtures.message(CHAT_ID, 500, "Title?"));
            conversation.showsValue(MessageRef.chat(CHAT, 500), "milk");
            conversation.markDeleted(MessageRef.chat(CHAT, 400));

            var refreshed = conversation.refresh(Fixtures.answerWrapper(2, 500, "#refreshContext"));

            assertThat(refreshed.isDeleted(MessageRef.chat(CHAT, 400))).isTrue();
            assertThat(refreshed.shownMessage("title")).isEmpty();
            assertThat(refreshed.shownValue(MessageRef.chat(CHAT, 500))).isEmpty();
            assertThat(refreshed.getFormFields()).isEmpty();
            assertThat(conversation.getFormFields()).containsExactly(new AskedParameter("title", 0));
        }

        @Test
        void theAnswersBeforePlacementPutATypedMessageInTheFirstOpenTextField() {
            var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/task"));
            var picker = Fixtures.message(CHAT_ID, 500, "Assignee?");
            picker.setReplyMarkup(InlineKeyboardMarkup.builder()
                .keyboardRow(new InlineKeyboardRow(InlineKeyboardButton.builder().text("Dad").callbackData("dad").build()))
                .build());
            conversation.showsForm(List.of(new AskedParameter("assignee", 0), new AskedParameter("title", 1)))
                .asking(new AskedParameter("title", 1))
                .addQuestionMessage(Fixtures.message(CHAT_ID, 501, "Title?"));
            // the picker is the latest prompt, which a typed message would answer without a form
            conversation.asking(new AskedParameter("assignee", 0)).addQuestionMessage(picker);

            conversation.addUpdate(Fixtures.wrap(Fixtures.messageUpdate(2, CHAT_ID, 102, "milk")));

            assertThat(conversation.getAnswers()).containsExactly(null, "milk");
        }
    }
}

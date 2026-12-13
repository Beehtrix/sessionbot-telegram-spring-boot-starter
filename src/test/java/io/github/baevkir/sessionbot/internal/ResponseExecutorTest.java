package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.ChatUnavailableException;
import io.github.baevkir.sessionbot.MessageRef;
import io.github.baevkir.sessionbot.MessageSender;
import io.github.baevkir.sessionbot.MessageUnavailableException;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.screen.Button;
import io.github.baevkir.sessionbot.screen.Media;
import io.github.baevkir.sessionbot.screen.Response;
import io.github.baevkir.sessionbot.screen.Screen;
import io.github.baevkir.sessionbot.text.Text;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditEphemeralMessageReplyMarkup;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditEphemeralMessageText;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageMedia;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageReplyMarkup;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ForceReplyKeyboard;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.Locale;

import static io.github.baevkir.sessionbot.fixtures.Fixtures.CHAT_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class ResponseExecutorTest {

    private static final String CHAT = String.valueOf(CHAT_ID);
    private static final String GROUP = String.valueOf(Fixtures.GROUP_ID);

    private final Screen screen = Screen.of(Text.of("Card"));
    private MessageSender sender;
    private ResponseExecutor executor;

    @BeforeEach
    void setUp() {
        sender = mock(MessageSender.class);
        when(sender.send(any())).thenReturn(Mono.just(Fixtures.message(CHAT_ID, 101, "Card")));
        when(sender.edit(any())).thenReturn(Mono.empty());
        when(sender.delete(anyString(), anyInt())).thenReturn(Mono.empty());
        var labels = Fixtures.labels(Locale.ENGLISH);
        var renderer = new ScreenRenderer(labels, type -> true);
        executor = new ResponseExecutor(renderer, new MessageScreenSender(sender, renderer), sender, labels);
    }

    @Test
    void stepsRunInOrder() {
        StepVerifier.create(executor.execute(Response.send(screen).then(Response.deleteCard()), tap())).verifyComplete();

        var order = inOrder(sender);
        order.verify(sender).send(any());
        order.verify(sender).delete(CHAT, 100);
    }

    @Test
    void aPhotoOnTheCardEditsItsMedia() {
        StepVerifier.create(executor.execute(Response.onCard(Screen.photo(Media.id("chart"))), tap())).verifyComplete();

        verify(sender).edit(any(EditMessageMedia.class));
        verify(sender, never()).send(any());
    }

    @Test
    void aSendOfACaptionScreenFailsBeforeAnyStep() {
        StepVerifier.create(executor.execute(Response.send(Screen.caption(Text.of("c"))).toast("x"), tap()))
            .expectError(IllegalArgumentException.class)
            .verify();
        StepVerifier.create(executor.execute(Response.sendEphemeral(Screen.unchanged()), tap()))
            .expectError(IllegalArgumentException.class)
            .verify();

        verifyNoInteractions(sender);
    }

    @Test
    void anAlbumOnACardFailsTheResponseBeforeAnyStep() {
        var album = Screen.album(Screen.photo(Media.id("a")), Screen.photo(Media.id("b")));
        var responses = List.of(Response.send(screen).then(Response.onCard(album)), Response.onCardEphemeral(album),
            Response.edit(5, album), Response.edit(MessageRef.chat(CHAT, 5), album));

        for (var response : responses) {
            StepVerifier.create(executor.execute(response.toast("x"), tap()))
                .expectError(IllegalArgumentException.class)
                .verify();
        }

        verifyNoInteractions(sender);
    }

    @Test
    void anAlbumIsSentToThePrivateChat() {
        var album = Screen.album(Screen.photo(Media.id("a")), Screen.photo(Media.id("b")));
        var messages = List.of(Fixtures.message(CHAT_ID, 11, ""), Fixtures.message(CHAT_ID, 12, ""));
        when(sender.sendMediaGroup(any())).thenReturn(Mono.just(messages));

        StepVerifier.create(executor.execute(Response.send(album), tap())).verifyComplete();
        StepVerifier.create(executor.execute(Response.sendEphemeral(album), tap())).verifyComplete();

        verify(sender, times(2)).sendMediaGroup(argThat(group -> CHAT.equals(group.getChatId())));
        verify(sender, never()).send(any());
    }

    @Test
    void aPrivateConversationsAlbumIsDroppedWithAWarning(CapturedOutput output) {
        var album = Screen.album(Screen.photo(Media.id("a")), Screen.photo(Media.id("b")));

        StepVerifier.create(executor.execute(Response.send(album), tappedPrivately())).verifyComplete();

        verify(sender, never()).sendMediaGroup(any());
        verify(sender, never()).send(any());
        assertThat(output).contains("WARN").contains("Telegram sends no album privately")
            .contains(String.valueOf(Fixtures.GROUP_ID));
    }

    @Test
    void theToastIsEmittedFirst() {
        StepVerifier.create(executor.execute(Response.onCard(screen).toast("Saved"), tap()))
            .assertNext(method -> {
                assertThat(method).isInstanceOfSatisfying(AnswerCallbackQuery.class, answer -> {
                    assertThat(answer.getCallbackQueryId()).isEqualTo("cb-1");
                    assertThat(answer.getText()).isEqualTo("Saved");
                    assertThat(answer.getShowAlert()).isFalse();
                });
                verify(sender, never()).edit(any());
            })
            .verifyComplete();
        verify(sender).edit(any());
    }

    @Test
    void anAlertIsShownAsOne() {
        StepVerifier.create(executor.execute(Response.empty().alert("{button.close:Close}"), tap()))
            .assertNext(method -> assertThat(method).isInstanceOfSatisfying(AnswerCallbackQuery.class, answer -> {
                assertThat(answer.getText()).isEqualTo("Close");
                assertThat(answer.getShowAlert()).isTrue();
            }))
            .verifyComplete();
    }

    @Test
    void aToastWithoutATapIsDropped() {
        var typedReply = tap().addUpdate(Fixtures.wrap(Fixtures.messageUpdate(2, CHAT_ID, 101, "milk")));

        StepVerifier.create(executor.execute(Response.send(screen).toast("Saved"), typedReply)).verifyComplete();

        verify(sender).send(any());
    }

    @Test
    void aFailedStepLetsTheRestRun() {
        when(sender.send(any())).thenReturn(Mono.error(
            new ChatUnavailableException(null, CHAT, 403, "Forbidden: bot was blocked by the user", null, null)));

        StepVerifier.create(executor.execute(Response.send(screen).then(Response.delete(List.of(5, 6))), tap()))
            .verifyComplete();

        verify(sender).delete(CHAT, 5);
        verify(sender).delete(CHAT, 6);
    }

    @Test
    void aFailureThatIsNotTelegramsIsAWarning(CapturedOutput output) {
        when(sender.send(any())).thenReturn(null);

        StepVerifier.create(executor.execute(Response.send(screen).then(Response.delete(List.of(5))), tap()))
            .verifyComplete();

        assertThat(output).contains("WARN " + ResponseExecutor.class.getName());
        verify(sender).delete(CHAT, 5);
    }

    @Test
    void aRefusedDeleteDropsTheKeyboard() {
        when(sender.delete(CHAT, 5)).thenReturn(Mono.error(
            new MessageUnavailableException(null, CHAT, 400, "Bad Request: message can't be deleted", null, null)));

        StepVerifier.create(executor.execute(Response.delete(List.of(5)), tap())).verifyComplete();

        var edit = ArgumentCaptor.forClass(EditMessageReplyMarkup.class);
        verify(sender).edit(edit.capture());
        assertThat(edit.getValue().getMessageId()).isEqualTo(5);
        assertThat(edit.getValue().getChatId()).isEqualTo(CHAT);
        assertThat(edit.getValue().getReplyMarkup()).isNull();
    }

    @Test
    void aBadScreenSendsNothing() {
        var tooLong = Screen.of(Text.of("x".repeat(4097)));

        StepVerifier.create(executor.execute(Response.send(screen).then(Response.send(tooLong)).toast("t"), tap()))
            .expectError(IllegalArgumentException.class)
            .verify();

        verifyNoInteractions(sender);
    }

    @Test
    void deleteCardWithoutACardDoesNothing() {
        StepVerifier.create(executor.execute(Response.deleteCard(), Fixtures.contextFor("/x"))).verifyComplete();

        verifyNoInteractions(sender);
    }

    @Test
    void aShowStepEditsItsRef() {
        StepVerifier.create(executor.execute(Response.edit(MessageRef.ephemeral(CHAT, 8L, 9), screen), tap()))
            .verifyComplete();

        var edit = ArgumentCaptor.forClass(EditEphemeralMessageText.class);
        verify(sender).edit(edit.capture());
        assertThat(edit.getValue().getEphemeralMessageId()).isEqualTo(9);
        assertThat(edit.getValue().getReceiverUserId()).isEqualTo(8L);
    }

    @Test
    void aRemoveStepDeletesEachRefInOrder() {
        var first = MessageRef.chat(CHAT, 5);
        var second = MessageRef.ephemeral(CHAT, 8L, 9);
        when(sender.delete(second)).thenReturn(Mono.empty());

        StepVerifier.create(executor.execute(Response.delete(first, second), tap())).verifyComplete();

        var order = inOrder(sender);
        order.verify(sender).delete(CHAT, 5);
        order.verify(sender).delete(second);
    }

    @Test
    void aRemoveTelegramRefusesLosesItsKeyboardInstead() {
        var ref = MessageRef.ephemeral(CHAT, 8L, 9);
        when(sender.delete(ref)).thenReturn(Mono.error(refused()));

        StepVerifier.create(executor.execute(Response.delete(ref), tap())).verifyComplete();

        var edit = ArgumentCaptor.forClass(EditEphemeralMessageReplyMarkup.class);
        verify(sender).edit(edit.capture());
        assertThat(edit.getValue()).usingRecursiveComparison().isEqualTo(ref.editKeyboard(null));
    }

    @Test
    void removingAnInlineMessageOnlyDropsItsKeyboard() {
        StepVerifier.create(executor.execute(Response.delete(MessageRef.inline("inl-1")), tap())).verifyComplete();

        var edit = ArgumentCaptor.forClass(EditMessageReplyMarkup.class);
        verify(sender).edit(edit.capture());
        assertThat(edit.getValue().getInlineMessageId()).isEqualTo("inl-1");
        assertThat(edit.getValue().getReplyMarkup()).isNull();
        verify(sender, never()).delete(any(MessageRef.class));
    }

    @Test
    void deleteCardOfAnEphemeralCardDeletesItWithItsOwnMethod() {
        var tap = Fixtures.wrap(Fixtures.ephemeralTapUpdate(1, CHAT_ID, 9, Fixtures.user(8L, "member"), "/x"));
        when(sender.delete(MessageRef.ephemeral(CHAT, 8L, 9))).thenReturn(Mono.empty());

        StepVerifier.create(executor.execute(Response.deleteCard(), ConversationState.forCommand(tap)))
            .verifyComplete();

        verify(sender).delete(MessageRef.ephemeral(CHAT, 8L, 9));
    }

    @Test
    void aRefusedBusinessDeleteDropsTheKeyboardThroughItsConnection() {
        var ref = new MessageRef.Chat(CHAT, 5, "bc-1");
        when(sender.delete(ref)).thenReturn(Mono.error(refused()));

        StepVerifier.create(executor.execute(Response.delete(ref), tap())).verifyComplete();

        var edit = ArgumentCaptor.forClass(EditMessageReplyMarkup.class);
        verify(sender).edit(edit.capture());
        assertThat(edit.getValue().getBusinessConnectionId()).isEqualTo("bc-1");
        assertThat(edit.getValue().getMessageId()).isEqualTo(5);
    }

    @Test
    void aFailedRemoveLogsTheMessageItWasFor(CapturedOutput output) {
        when(sender.edit(any())).thenReturn(Mono.error(new IllegalStateException("boom")));

        StepVerifier.create(executor.execute(Response.delete(MessageRef.inline("inl-1")), tap())).verifyComplete();

        assertThat(output).contains("inl-1");
    }

    @Test
    void aSendInAnEphemeralConversationIsPrivate() {
        var conversation = ConversationState.forCommand(
            Fixtures.wrap(Fixtures.groupEphemeralCommandUpdate(1, 7001, Fixtures.alice(), "/x")));

        StepVerifier.create(executor.execute(Response.send(screen), conversation)).verifyComplete();

        var sent = sent();
        assertThat(sent.getEphemeralMessageParameters().getReceiverUserId()).isEqualTo(7L);
        assertThat(sent.getReplyParameters().getEphemeralMessageId()).isEqualTo(7001);
    }

    @Test
    void aSendEphemeralStepIsPrivate() {
        var tap = ConversationState.forCommand(Fixtures.wrap(Fixtures.groupTapUpdate(1, 500, Fixtures.alice(), "/x")));

        StepVerifier.create(executor.execute(Response.sendEphemeral(screen), tap)).verifyComplete();

        var sent = sent();
        assertThat(sent.getEphemeralMessageParameters().getReceiverUserId()).isEqualTo(7L);
        assertThat(sent.getEphemeralMessageParameters().getCallbackQueryId()).isEqualTo("cb-1");
        assertThat(sent.getEphemeralMessageParameters().getReplaceCallbackQueryMessage()).isNull();
    }

    @Test
    void anOnCardEphemeralStepReplacesThePublicCardForTheTapper() {
        var tap = ConversationState.forCommand(Fixtures.wrap(Fixtures.groupTapUpdate(1, 500, Fixtures.alice(), "/x")));

        StepVerifier.create(executor.execute(Response.onCardEphemeral(screen), tap)).verifyComplete();

        assertThat(sent().getEphemeralMessageParameters().getReplaceCallbackQueryMessage()).isTrue();
        verify(sender, never()).edit(any());
    }

    @Test
    void anEditOfAGoneMessageInAPrivateConversationIsSentPrivately() {
        when(sender.edit(any())).thenReturn(Mono.error(gone()));

        StepVerifier.create(executor.execute(Response.edit(0, screen), tappedPrivately())).verifyComplete();

        var sent = sent();
        assertThat(sent.getEphemeralMessageParameters().getReceiverUserId()).isEqualTo(7L);
        assertThat(sent.getEphemeralMessageParameters().getCallbackQueryId()).isEqualTo("cb-1");
    }

    @Test
    void aGoneMessageShownInAPrivateConversationIsSentPrivately() {
        when(sender.edit(any())).thenReturn(Mono.error(gone()));
        var card = MessageRef.chat(String.valueOf(Fixtures.GROUP_ID), 5);

        StepVerifier.create(executor.execute(Response.edit(card, screen), tappedPrivately())).verifyComplete();

        assertThat(sent().getEphemeralMessageParameters().getReceiverUserId()).isEqualTo(7L);
    }

    private SendMessage sent() {
        var send = ArgumentCaptor.forClass(SendMessage.class);
        verify(sender).send(send.capture());
        return send.getValue();
    }

    private static MessageUnavailableException refused() {
        return new MessageUnavailableException(null, CHAT, 400, "Bad Request: message can't be deleted", null, null);
    }

    /** A private conversation alice opened by tapping her ephemeral card 900. */
    private static ConversationState tappedPrivately() {
        return ConversationState.forCommand(
            Fixtures.wrap(Fixtures.groupEphemeralTapUpdate(1, 900, Fixtures.alice(), "/x")));
    }

    private static MessageUnavailableException gone() {
        return new MessageUnavailableException(null, String.valueOf(Fixtures.GROUP_ID), 400,
            "Bad Request: message to edit not found", null, null);
    }

    private static ConversationState tap() {
        return ConversationState.forCommand(Fixtures.buttonCommandWrapper("/x"));
    }

    @Nested
    class Prompts {

        @Test
        void aSentPromptIsRecordedForDeletion() {
            var conversation = asking(ConversationState.forCommand(Fixtures.commandWrapper("/task")));
            when(sender.send(any())).thenReturn(Mono.just(Fixtures.message(CHAT_ID, 200, "Due?")));

            executor.prompt(Response.send(Screen.of(Text.of("Due?"))), conversation).blockLast();

            assertThat(conversation.getQuestionMessages()).extracting(Message::getMessageId).containsExactly(200);
            assertThat(conversation.isKept(MessageRef.chat(CHAT, 200))).isFalse();
            assertThat(conversation.asked(MessageRef.chat(CHAT, 200))).isTrue();
        }

        @Test
        void aCardShownByAPromptIsAKeptPrompt() {
            var conversation = asking(tap());

            executor.prompt(Response.onCard(Screen.of(Text.of("Due?"))), conversation).blockLast();

            assertThat(conversation.isKept(MessageRef.chat(CHAT, 100))).isTrue();
            assertThat(conversation.asked(MessageRef.chat(CHAT, 100))).isTrue();
            verify(sender, never()).send(any());
        }

        @Test
        void aCardPromptWithoutACardMovesTheCardToItsMessage() {
            var conversation = asking(ConversationState.forCommand(Fixtures.commandWrapper("/task")));
            when(sender.send(any())).thenReturn(Mono.just(Fixtures.message(CHAT_ID, 500, "Due?")));

            executor.prompt(Response.onCard(Screen.of(Text.of("Due?"))), conversation).blockLast();

            assertThat(conversation.getCardRef()).contains(MessageRef.chat(CHAT, 500));
            assertThat(conversation.isKept(MessageRef.chat(CHAT, 500))).isTrue();
        }

        @Test
        void aCardThatCannotShowThePromptIsReplacedByTheNewCard() {
            var conversation = asking(tap());
            when(sender.send(any())).thenReturn(Mono.just(Fixtures.message(CHAT_ID, 501, "")));

            executor.prompt(Response.onCard(Screen.contact("+100", "Ann")), conversation).blockLast();

            assertThat(conversation.getCardRef()).contains(MessageRef.chat(CHAT, 501));
            assertThat(conversation.isKept(MessageRef.chat(CHAT, 501))).isTrue();
        }

        @Test
        void theCommandsOwnResultShowsOnTheMovedCard() {
            var conversation = asking(ConversationState.forCommand(Fixtures.commandWrapper("/task")));
            conversation.moveCard(Fixtures.message(CHAT_ID, 500, "Due?"), false);

            executor.execute(Response.onCard(Screen.of(Text.of("Done"))), conversation).blockLast();

            var edit = ArgumentCaptor.forClass(EditMessageText.class);
            verify(sender).edit(edit.capture());
            assertThat(edit.getValue().getMessageId()).isEqualTo(500);
        }

        @Test
        void deleteCardDeletesTheMovedCard() {
            var conversation = asking(tap());
            conversation.moveCard(Fixtures.message(CHAT_ID, 500, "Due?"), false);

            executor.execute(Response.deleteCard(), conversation).blockLast();

            verify(sender).delete(CHAT, 500);
        }

        @Test
        void aPromptEditingASentPromptLeavesItDeletable() {
            var conversation = asking(ConversationState.forCommand(Fixtures.commandWrapper("/task")));
            conversation.addQuestionMessage(Fixtures.message(CHAT_ID, 200, "May"));

            executor.prompt(Response.edit(200, Screen.of(Text.of("June"))), conversation).blockLast();

            assertThat(conversation.isKept(MessageRef.chat(CHAT, 200))).isFalse();
            assertThat(conversation.getQuestionMessages()).extracting(Message::getMessageId).containsExactly(200);
        }

        @Test
        void anEditOfAnotherMessageIsAKeptPrompt() {
            var conversation = asking(ConversationState.forCommand(Fixtures.commandWrapper("/task")));

            executor.prompt(Response.edit(300, Screen.of(Text.of("Due?"))), conversation).blockLast();

            assertThat(conversation.isKept(MessageRef.chat(CHAT, 300))).isTrue();
            assertThat(conversation.asked(MessageRef.chat(CHAT, 300))).isTrue();
        }

        @Test
        void everyMessageOfAnAlbumPromptIsDeletable() {
            var conversation = asking(ConversationState.forCommand(Fixtures.commandWrapper("/task")));
            when(sender.sendMediaGroup(any())).thenReturn(Mono.just(List.of(
                Fixtures.message(CHAT_ID, 201, ""), Fixtures.message(CHAT_ID, 202, ""))));

            var album = Screen.album(Screen.photo(Media.id("first")), Screen.photo(Media.id("second")));
            executor.prompt(Response.send(album), conversation).blockLast();

            assertThat(conversation.getQuestionMessages()).extracting(Message::getMessageId).containsExactly(201, 202);
        }

        @Test
        void aGroupPromptWithoutButtonsIsAForceReplyToTheMember() {
            var conversation = asking(inGroup());

            executor.prompt(Response.send(Screen.of(Text.of("Due?"))), conversation).blockLast();

            var send = sent();
            assertThat(send.getReplyMarkup()).isInstanceOf(ForceReplyKeyboard.class);
            assertThat(send.getReplyParameters().getMessageId()).isEqualTo(10);
        }

        @Test
        void aCommandsOwnSendIsNotShaped() {
            var conversation = asking(inGroup());

            executor.execute(Response.send(Screen.of(Text.of("Done"))), conversation).blockLast();

            var send = sent();
            assertThat(send.getReplyMarkup()).isNull();
            assertThat(send.getReplyParameters()).isNull();
            assertThat(conversation.getQuestionMessages()).isEmpty();
        }

        @Test
        void aMembersPrivateCopyOfThePublicCardIsAPromptNotTheCard() {
            var conversation = asking(ConversationState.forCommand(
                Fixtures.wrap(Fixtures.groupTapUpdate(1, 100, Fixtures.alice(), "/task"))));
            var copy = Fixtures.groupEphemeralMessage(700, Fixtures.bot(), Fixtures.alice(), "Due?");
            when(sender.send(any())).thenReturn(Mono.just(copy));

            executor.prompt(Response.onCardEphemeral(Screen.of(Text.of("Due?"))), conversation).blockLast();

            assertThat(conversation.getCardRef()).contains(MessageRef.chat(GROUP, 100));
            assertThat(conversation.getQuestionMessages()).containsExactly(copy);
            assertThat(conversation.isKept(MessageRef.of(copy))).isFalse();
        }

        @Test
        void aCardPromptThatOpensTheReplyFieldIsNotTheCard() {
            var conversation = asking(inGroup());
            when(sender.send(any())).thenReturn(Mono.just(Fixtures.groupMessage(500, Fixtures.bot(), "Due?")));

            executor.prompt(Response.onCard(Screen.of(Text.of("Due?"))), conversation).blockLast();

            assertThat(sent().getReplyMarkup()).isInstanceOf(ForceReplyKeyboard.class);
            assertThat(conversation.getCardRef()).isEmpty();
            assertThat(conversation.getQuestionMessages()).extracting(Message::getMessageId).containsExactly(500);
            assertThat(conversation.asked(MessageRef.chat(GROUP, 500))).isTrue();
        }

        @Test
        void aCardMovedAgainLeavesThePreviousOneToBeDeleted() {
            var conversation = asking(ConversationState.forCommand(
                Fixtures.wrap(Fixtures.groupEphemeralCommandUpdate(1, 10, Fixtures.alice(), "/task"))));
            var first = Fixtures.groupEphemeralMessage(701, Fixtures.bot(), Fixtures.alice(), "Due?");
            conversation.moveCard(first, false);
            var second = Fixtures.groupEphemeralMessage(702, Fixtures.bot(), Fixtures.alice(), "Due?");
            when(sender.send(any())).thenReturn(Mono.just(second));

            var calendar = Screen.of(Text.of("Due?")).row(Button.data("Today", "today"));
            executor.prompt(Response.onCardEphemeral(calendar), conversation).blockLast();

            assertThat(conversation.getCardRef()).contains(MessageRef.of(second));
            assertThat(conversation.isKept(MessageRef.of(first))).isFalse();
            assertThat(conversation.getQuestionMessages()).containsExactly(first);
        }

        @Test
        void aMovedCardTheNextPromptReplacesIsNotDeletedAgain() {
            var conversation = asking(ConversationState.forCommand(Fixtures.commandWrapper("/task")));
            conversation.moveCard(Fixtures.message(CHAT_ID, 500, "Due?"), false);
            when(sender.send(any())).thenReturn(Mono.just(Fixtures.message(CHAT_ID, 501, "")));

            executor.prompt(Response.onCard(Screen.contact("+100", "Ann")), conversation).blockLast();

            verify(sender).delete(CHAT, 500);
            assertThat(conversation.getCardRef()).contains(MessageRef.chat(CHAT, 501));
            assertThat(conversation.getQuestionMessages()).isEmpty();
        }

        @Test
        void aBareSentMessageDoesNotFailTheStep() {
            var conversation = asking(ConversationState.forCommand(Fixtures.commandWrapper("/task")));
            var bare = Message.builder().messageId(200).build();
            when(sender.send(any())).thenReturn(Mono.just(bare));

            executor.prompt(Response.send(Screen.of(Text.of("Due?"))), conversation).blockLast();

            assertThat(conversation.getQuestionMessages()).containsExactly(bare);
        }

        private static ConversationState asking(ConversationState conversation) {
            return conversation.asking(new AskedParameter("due", 0)).startProgress();
        }

        /** A group conversation alice opened with her message 10. */
        private static ConversationState inGroup() {
            return ConversationState.forCommand(
                Fixtures.wrap(Fixtures.groupMessageUpdate(1, 10, Fixtures.alice(), "/task")));
        }
    }
}

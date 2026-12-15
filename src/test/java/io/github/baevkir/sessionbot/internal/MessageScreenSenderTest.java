package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.ChatUnavailableException;
import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.MessageExecutor;
import io.github.baevkir.sessionbot.MessageKindMismatchException;
import io.github.baevkir.sessionbot.MessageRef;
import io.github.baevkir.sessionbot.MessageSender;
import io.github.baevkir.sessionbot.MessageUnavailableException;
import io.github.baevkir.sessionbot.TelegramCallException;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.screen.Button;
import io.github.baevkir.sessionbot.screen.Media;
import io.github.baevkir.sessionbot.screen.Screen;
import io.github.baevkir.sessionbot.screen.ScreenSender;
import io.github.baevkir.sessionbot.testing.TelegramFailures;
import io.github.baevkir.sessionbot.testing.TelegramResponses;
import io.github.baevkir.sessionbot.text.Text;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.telegram.telegrambots.meta.api.methods.ParseMode;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.polls.SendPoll;
import org.telegram.telegrambots.meta.api.methods.send.CallbackReplyMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendDice;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.methods.send.SendSticker;
import org.telegram.telegrambots.meta.api.methods.send.SendVenue;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditEphemeralMessageReplyMarkup;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditEphemeralMessageText;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageCaption;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageLiveLocation;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageMedia;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageReplyMarkup;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.chat.Chat;
import org.telegram.telegrambots.meta.api.objects.message.InaccessibleMessage;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ForceReplyKeyboard;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.io.Serializable;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static io.github.baevkir.sessionbot.fixtures.Fixtures.CHAT_ID;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.GROUP_ID;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.alice;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.groupEphemeralCommandUpdate;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.groupEphemeralTapUpdate;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.groupTapUpdate;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.wrap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MessageScreenSenderTest {

    private static final String CHAT = String.valueOf(CHAT_ID);
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final Duration JUST_BEFORE = TIMEOUT.minusMillis(1);

    private final Screen screen = Screen.of(Text.of("Card")).row(Button.data("Go", "/go"));
    private final ScreenRenderer renderer = new ScreenRenderer(Fixtures.labels(Locale.ENGLISH), type -> true);
    /** Each send's form at the moment it was sent, as {@link #form} writes it. */
    private final List<String> sendForms = new ArrayList<>();
    /** Each edit, in the order it was made. */
    private final List<PartialBotApiMethod<?>> edits = new ArrayList<>();
    private final Screen photo = Screen.photo(Media.id("chart"), Text.of("Chart")).row(Button.data("Go", "/go"));
    private final Screen sticker = Screen.sticker(Media.id("sticker")).row(Button.data("Go", "/go"));
    private final Screen album = Screen.album(Screen.photo(Media.id("a")), Screen.photo(Media.id("b")));
    private final MessageRef card = MessageRef.chat(CHAT, 5);
    private MessageSender sender;
    private MessageScreenSender screens;

    @BeforeEach
    void setUp() {
        sender = mock(MessageSender.class);
        screens = new MessageScreenSender(sender, renderer);
    }

    @Test
    void aTimedSenderOverAPlainMockSendsAndEdits() {
        var plain = mock(MessageSender.class);
        var sent = Fixtures.message(CHAT_ID, 500, "Card");
        when(plain.send(any())).thenReturn(Mono.just(sent));
        when(plain.edit(any())).thenReturn(Mono.error(gone()));
        var timed = new MessageScreenSender(plain, renderer).withTimeout(TIMEOUT);

        StepVerifier.create(timed.onCard(ConversationState.forCommand(Fixtures.buttonCommandWrapper("/card")), screen))
            .expectNext(sent)
            .verifyComplete();
        StepVerifier.create(timed.send(CHAT, screen, null)).expectNext(sent).verifyComplete();
    }

    @Test
    void aTimedSenderBoundsEachCall() {
        sendsAnswer(send -> Mono.never());

        StepVerifier.withVirtualTime(() -> screens.withTimeout(TIMEOUT).send(CHAT, screen, null))
            .expectSubscription()
            .expectNoEvent(JUST_BEFORE)
            .thenAwait(Duration.ofMillis(1))
            .expectErrorSatisfies(error -> assertThat(error).isExactlyInstanceOf(TelegramCallException.class))
            .verify();
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void aTimedOutEditFailsWithoutSending(CapturedOutput output) {
        editsAnswer(edit -> Mono.never());

        StepVerifier.withVirtualTime(() -> screens.withTimeout(TIMEOUT).show(card, screen, null))
            .expectSubscription()
            .thenAwait(TIMEOUT)
            .expectErrorSatisfies(error -> assertThat(error).isExactlyInstanceOf(TelegramCallException.class))
            .verify();

        verify(sender, never()).send(any());
        assertThat(output.getAll().lines().filter(line -> line.contains("WARN")).count()).isEqualTo(1);
    }

    @Test
    void anEditAndItsFallbackSendAreBoundedApart() {
        var sent = Fixtures.message(CHAT_ID, 500, "Card");
        editsAnswer(edit -> Mono.delay(JUST_BEFORE).then(Mono.error(gone())));
        sendsAnswer(send -> Mono.delay(JUST_BEFORE).thenReturn(sent));

        StepVerifier.withVirtualTime(() -> screens.withTimeout(TIMEOUT).onCard(ConversationState.forCommand(Fixtures.buttonCommandWrapper("/card")), screen))
            .expectSubscription()
            .thenAwait(JUST_BEFORE.multipliedBy(2))
            .expectNext(sent)
            .verifyComplete();
    }

    @Test
    void aPromptSenderKeepsItsShapingWhenTimed() {
        sendsAnswer(send -> Mono.just(Fixtures.message(CHAT_ID, 500, "Q")));
        var conversation = ConversationState.forCommand(Fixtures.wrap(
            groupEphemeralCommandUpdate(1, 7001, alice(), "/order?buy")));

        StepVerifier.create(screens.forPrompt(conversation).withTimeout(TIMEOUT)
                .sentScreen(CHAT, renderer.render(Screen.of(Text.of("Product?")), null)))
            .expectNextCount(1)
            .verifyComplete();

        var sentMethod = ArgumentCaptor.forClass(PartialBotApiMethod.class);
        verify(sender).send(sentMethod.capture());
        assertThat(sentMethod.getValue()).isInstanceOfSatisfying(SendMessage.class,
            message -> assertThat(message.getReplyMarkup()).isInstanceOf(ForceReplyKeyboard.class));
    }

    @Test
    void sendEphemeralAnswersThroughTheTap() {
        sendsAnswer(send -> Mono.just(ephemeralCard(901)));

        StepVerifier.create(screens.sendEphemeral(tappedInPrivate(), screen))
            .expectNext(MessageRef.ephemeral(String.valueOf(GROUP_ID), 7L, 901))
            .verifyComplete();
        assertThat(sendForms).containsExactly("to 7 via cb-2");
    }

    @Test
    void sendEphemeralRepliesToTheMembersEphemeralMessage() {
        sendsAnswer(send -> Mono.just(ephemeralCard(901)));

        StepVerifier.create(screens.sendEphemeral(askedInPrivate(), screen)).expectNextCount(1).verifyComplete();
        assertThat(sendForms).containsExactly("to 7 replying 7001");
    }

    @Test
    void sendEphemeralFallsBackToAStandaloneMessage() {
        var calls = new AtomicInteger();
        sendsAnswer(send -> calls.getAndIncrement() == 0
            ? Mono.error(refusedPrivately())
            : Mono.just(ephemeralCard(901)));

        StepVerifier.create(screens.sendEphemeral(askedInPrivate(), screen))
            .expectNext(MessageRef.ephemeral(String.valueOf(GROUP_ID), 7L, 901))
            .verifyComplete();
        assertThat(sendForms).containsExactly("to 7 replying 7001", "to 7");
    }

    @Test
    void sendEphemeralNobodyCanDeliverSendsNothingPublic() {
        sendsAnswer(send -> Mono.error(refusedPrivately()));

        StepVerifier.create(screens.sendEphemeral(askedInPrivate(), screen)).verifyComplete();
        assertThat(sendForms).containsExactly("to 7 replying 7001", "to 7");
    }

    @Test
    void sendEphemeralInAPrivateChatIsAPlainSend() {
        sendsAnswer(send -> Mono.just(Fixtures.message(CHAT_ID, 101, "Card")));

        StepVerifier.create(screens.sendEphemeral(ConversationState.forCommand(Fixtures.commandWrapper("/x")), screen))
            .expectNext(MessageRef.chat(CHAT, 101))
            .verifyComplete();
        assertThat(sendForms).containsExactly("public");
    }

    @Test
    void sendEphemeralInAChannelIsNeverAPlainSend() {
        sendsAnswer(send -> Mono.just(ephemeralCard(901)));

        StepVerifier.create(screens.sendEphemeral(ConversationState.forCommand(wrap(channelTap())), screen))
            .expectNextCount(1)
            .verifyComplete();
        assertThat(sendForms).containsExactly("to 7 via cb-1");
    }

    @Test
    void aPrivateScreenTelegramGaveNoAnswerToIsNotSentAgain() {
        sendsAnswer(send -> Mono.error(unanswered()));

        StepVerifier.create(screens.sendEphemeral(askedInPrivate(), screen))
            .expectError(TelegramCallException.class)
            .verify();
        assertThat(sendForms).containsExactly("to 7 replying 7001");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void aDroppedPrivateScreenIsOneLineWithTelegramsReason(CapturedOutput output) {
        sendsAnswer(send -> Mono.error(refusedPrivately()));

        StepVerifier.create(screens.sendEphemeral(askedInPrivate(), screen)).verifyComplete();

        assertThat(output).contains("BOT_NOT_ADMIN").doesNotContain("\tat ");
    }

    @Test
    void onCardEphemeralReplacesAPublicCardForTheTapper() {
        sendsAnswer(send -> Mono.just(ephemeralCard(901)));
        var tap = ConversationState.forCommand(wrap(groupTapUpdate(1, 500, alice(), "/x")));

        StepVerifier.create(screens.showOnCardEphemeral(tap, renderer.render(screen, alice())))
            .expectNext(MessageRef.ephemeral(String.valueOf(GROUP_ID), 7L, 901))
            .verifyComplete();
        assertThat(sendForms).containsExactly("to 7 via cb-1 replacing");
        verify(sender, never()).edit(any());
    }

    @Test
    void onCardEphemeralEditsAnEphemeralCard() {
        when(sender.edit(any())).thenReturn(Mono.empty());
        var tap = ConversationState.forCommand(wrap(groupEphemeralTapUpdate(1, 900, alice(), "/x")));

        StepVerifier.create(screens.showOnCardEphemeral(tap, renderer.render(screen, alice())))
            .expectNext(MessageRef.ephemeral(String.valueOf(GROUP_ID), 7L, 900))
            .verifyComplete();
        var edit = ArgumentCaptor.forClass(EditEphemeralMessageText.class);
        verify(sender).edit(edit.capture());
        assertThat(edit.getValue().getEphemeralMessageId()).isEqualTo(900);
        verify(sender, never()).send(any());
    }

    @Test
    void onCardEphemeralOnALaterTapSendsPrivately() {
        sendsAnswer(send -> Mono.just(ephemeralCard(901)));
        var later = ConversationState.forCommand(wrap(groupTapUpdate(1, 500, alice(), "/x")))
            .addUpdate(wrap(groupEphemeralTapUpdate(2, 900, alice(), "go")));

        StepVerifier.create(screens.showOnCardEphemeral(later, renderer.render(screen, alice())))
            .expectNextCount(1)
            .verifyComplete();
        assertThat(sendForms).containsExactly("to 7 via cb-2");
    }

    @Test
    void onCardEphemeralInAPrivateChatIsOnCard() {
        when(sender.edit(any())).thenReturn(Mono.empty());
        var tap = ConversationState.forCommand(Fixtures.buttonCommandWrapper("/card"));

        StepVerifier.create(screens.showOnCardEphemeral(tap, renderer.render(screen, null)))
            .expectNext(MessageRef.chat(CHAT, 100))
            .verifyComplete();
        verify(sender).edit(any(EditMessageText.class));
    }

    @Test
    void onCardInAnEphemeralConversationWithoutACardSendsPrivately() {
        sendsAnswer(send -> Mono.just(ephemeralCard(901)));

        StepVerifier.create(screens.showOnCard(askedInPrivate(), screen)).expectNextCount(1).verifyComplete();
        assertThat(sendForms).containsExactly("to 7 replying 7001");
    }

    @Test
    void anEphemeralCardThatCannotBeEditedIsSentAnewPrivately() {
        when(sender.edit(any())).thenReturn(Mono.error(gone()));
        sendsAnswer(send -> Mono.just(ephemeralCard(901)));
        var tap = ConversationState.forCommand(wrap(groupEphemeralTapUpdate(1, 900, alice(), "/x")));

        StepVerifier.create(screens.showOnCard(tap, screen))
            .expectNext(MessageRef.ephemeral(String.valueOf(GROUP_ID), 7L, 901))
            .verifyComplete();
        assertThat(sendForms).containsExactly("to 7 via cb-1");
    }

    @Test
    void onCardEditsTheCard() {
        when(sender.edit(any())).thenReturn(Mono.empty());
        var tap = ConversationState.forCommand(Fixtures.buttonCommandWrapper("/card"));

        StepVerifier.create(screens.onCard(tap, screen))
            .assertNext(card -> assertThat(card.getMessageId()).isEqualTo(100))
            .verifyComplete();

        var edit = ArgumentCaptor.forClass(EditMessageText.class);
        verify(sender).edit(edit.capture());
        assertThat(edit.getValue().getChatId()).isEqualTo(CHAT);
        assertThat(edit.getValue().getMessageId()).isEqualTo(100);
        assertThat(edit.getValue().getText()).isEqualTo("Card");
        assertThat(edit.getValue().getParseMode()).isEqualTo(ParseMode.HTML);
        assertThat(edit.getValue().getReplyMarkup().getKeyboard().getFirst().getFirst().getCallbackData()).isEqualTo("/go");
        verify(sender, never()).send(any());
    }

    @Test
    void aGoneCardIsSentAnew() {
        when(sender.edit(any())).thenReturn(Mono.error(
            new MessageUnavailableException(null, CHAT, 400, "Bad Request: message to edit not found", null, null)));
        var sent = Fixtures.message(CHAT_ID, 101, "Card");
        when(sender.send(any())).thenReturn(Mono.just(sent));
        var tap = ConversationState.forCommand(Fixtures.buttonCommandWrapper("/card"));

        StepVerifier.create(screens.onCard(tap, screen)).expectNext(sent).verifyComplete();
    }

    @Test
    void anInaccessibleCardIsSentWithoutAnEdit() {
        var sent = Fixtures.message(CHAT_ID, 101, "Card");
        when(sender.send(any())).thenReturn(Mono.just(sent));

        StepVerifier.create(screens.onCard(ConversationState.forCommand(inaccessibleTap()), screen))
            .expectNext(sent)
            .verifyComplete();

        verify(sender, never()).edit(any());
    }

    @Test
    void withoutACardItSends() {
        var sent = Fixtures.message(CHAT_ID, 101, "Card");
        when(sender.send(any())).thenReturn(Mono.just(sent));

        StepVerifier.create(screens.onCard(Fixtures.contextFor("/card"), screen)).expectNext(sent).verifyComplete();

        var message = ArgumentCaptor.forClass(SendMessage.class);
        verify(sender).send(message.capture());
        assertThat(message.getValue().getChatId()).isEqualTo(CHAT);
        assertThat(message.getValue().getParseMode()).isEqualTo(ParseMode.HTML);
        verify(sender, never()).edit(any());
    }

    @Test
    void aSilentScreenIsSentWithoutSound() {
        when(sender.send(any())).thenReturn(Mono.just(Fixtures.message(CHAT_ID, 101, "Card")));

        StepVerifier.create(screens.send(CHAT, screen.silent(), null)).expectNextCount(1).verifyComplete();

        assertThat(sentMessage().getDisableNotification()).isTrue();
    }

    @Test
    void aScreenThatIsNotSilentLeavesTheSoundAlone() {
        when(sender.send(any())).thenReturn(Mono.just(Fixtures.message(CHAT_ID, 101, "Card")));

        StepVerifier.create(screens.send(CHAT, screen, null)).expectNextCount(1).verifyComplete();

        assertThat(sentMessage().getDisableNotification()).isNull();
    }

    @Test
    void aSilentScreenSentInPlaceOfAGoneCardIsSilent() {
        when(sender.edit(any())).thenReturn(Mono.error(gone()));
        when(sender.send(any())).thenReturn(Mono.just(Fixtures.message(CHAT_ID, 101, "Card")));
        var tap = ConversationState.forCommand(Fixtures.buttonCommandWrapper("/card"));

        StepVerifier.create(screens.onCard(tap, screen.silent())).expectNextCount(1).verifyComplete();

        assertThat(sentMessage().getDisableNotification()).isTrue();
    }

    @Test
    void aSilentScreenSentOnlyToItsMemberIsSilent() {
        sendsAnswer(send -> Mono.just(ephemeralCard(901)));

        StepVerifier.create(screens.sendEphemeral(tappedInPrivate(), screen.silent()))
            .expectNextCount(1)
            .verifyComplete();

        assertThat(sentMessage().getDisableNotification()).isTrue();
    }

    @Test
    void aFailureFailsTheMono() {
        when(sender.send(any())).thenReturn(Mono.error(
            new ChatUnavailableException(null, CHAT, 403, "Forbidden: bot was blocked by the user", null, null)));

        StepVerifier.create(screens.send(CHAT, screen, null)).expectError(ChatUnavailableException.class).verify();
    }

    @Test
    void showCompletesAfterAnEdit() {
        when(sender.edit(any())).thenReturn(Mono.empty());

        StepVerifier.create(screens.show(CHAT, 7, screen, null)).verifyComplete();

        verify(sender, never()).send(any());
    }

    @Test
    void aBadScreenFailsTheMono() {
        StepVerifier.create(screens.send(CHAT, Screen.of(Text.of()), null))
            .expectError(IllegalArgumentException.class)
            .verify();
        verify(sender, never()).send(any());
    }

    @Test
    void showOnAChatRefEditsItAndEmitsIt() {
        when(sender.edit(any())).thenReturn(Mono.empty());

        StepVerifier.create(screens.show(MessageRef.chat(CHAT, 5), screen, null))
            .expectNext(MessageRef.chat(CHAT, 5))
            .verifyComplete();

        var edit = ArgumentCaptor.forClass(EditMessageText.class);
        verify(sender).edit(edit.capture());
        assertThat(edit.getValue().getMessageId()).isEqualTo(5);
        verify(sender, never()).send(any());
    }

    @Test
    void showOnAnEphemeralRefEditsItWithItsOwnMethod() {
        when(sender.edit(any())).thenReturn(Mono.empty());

        StepVerifier.create(screens.show(MessageRef.ephemeral(CHAT, 8L, 9), screen, null))
            .expectNext(MessageRef.ephemeral(CHAT, 8L, 9))
            .verifyComplete();

        var edit = ArgumentCaptor.forClass(EditEphemeralMessageText.class);
        verify(sender).edit(edit.capture());
        assertThat(edit.getValue().getReceiverUserId()).isEqualTo(8L);
        assertThat(edit.getValue().getEphemeralMessageId()).isEqualTo(9);
    }

    @Test
    void aGoneEphemeralCardIsSentAnewToItsReceiverOnly() {
        when(sender.edit(any())).thenReturn(Mono.error(gone()));
        when(sender.send(any())).thenReturn(Mono.just(Fixtures.ephemeralMessage(CHAT_ID, 10, member())));

        StepVerifier.create(screens.show(MessageRef.ephemeral(CHAT, 8L, 9), screen, null))
            .expectNext(MessageRef.ephemeral(CHAT, 8L, 10))
            .verifyComplete();

        assertThat(sentMessage().getEphemeralMessageParameters().getReceiverUserId()).isEqualTo(8L);
    }

    @Test
    void aGoneInlineCardFailsWithoutSending() {
        when(sender.edit(any())).thenReturn(Mono.error(gone()));

        StepVerifier.create(screens.show(MessageRef.inline("inl-1"), screen, null))
            .expectError(MessageUnavailableException.class)
            .verify();

        verify(sender, never()).send(any());
    }

    @Test
    void aGoneBusinessCardIsSentAnewThroughItsConnection() {
        when(sender.edit(any())).thenReturn(Mono.error(gone()));
        when(sender.send(any())).thenReturn(Mono.just(Fixtures.businessMessage(CHAT_ID, 6, "bc-1")));

        StepVerifier.create(screens.show(new MessageRef.Chat(CHAT, 5, "bc-1"), screen, null))
            .expectNext(new MessageRef.Chat(CHAT, 6, "bc-1"))
            .verifyComplete();

        assertThat(sentMessage().getBusinessConnectionId()).isEqualTo("bc-1");
    }

    @Test
    void showOnCardEditsAnInlineCard() {
        when(sender.edit(any())).thenReturn(Mono.empty());

        StepVerifier.create(screens.showOnCard(CommandContext.of(Fixtures.inlineTapUpdate(1, "inl-1", "/go")), screen))
            .expectNext(MessageRef.inline("inl-1"))
            .verifyComplete();

        var edit = ArgumentCaptor.forClass(EditMessageText.class);
        verify(sender).edit(edit.capture());
        assertThat(edit.getValue().getInlineMessageId()).isEqualTo("inl-1");
    }

    @Test
    void showOnCardSendsAnewForAnInaccessibleCard() {
        when(sender.send(any())).thenReturn(Mono.just(Fixtures.message(CHAT_ID, 101, "Card")));

        StepVerifier.create(screens.showOnCard(ConversationState.forCommand(inaccessibleTap()), screen))
            .expectNext(MessageRef.chat(CHAT, 101))
            .verifyComplete();

        verify(sender, times(1)).send(any());
        verify(sender, never()).edit(any());
    }

    @Test
    void aCaptionOrUnchangedScreenOnAnInaccessibleCardFailsWithTheCardsRefusal() {
        editsAnswer(edit -> Mono.error(gone()));

        StepVerifier.create(screens.showOnCard(ConversationState.forCommand(inaccessibleTap()),
                Screen.caption(Text.of("Stale"))))
            .expectError(MessageUnavailableException.class)
            .verify();
        StepVerifier.create(screens.onCard(ConversationState.forCommand(inaccessibleTap()), Screen.unchanged()))
            .expectError(MessageUnavailableException.class)
            .verify();

        assertThat(edits).hasExactlyElementsOfTypes(EditMessageCaption.class, EditMessageReplyMarkup.class);
        assertThat(((EditMessageCaption) edits.getFirst()).getMessageId()).isEqualTo(100);
        verify(sender, never()).send(any());
    }

    @Test
    void onCardOnAnInlineCardEmitsNothingAfterTheEdit() {
        when(sender.edit(any())).thenReturn(Mono.empty());

        StepVerifier.create(screens.onCard(CommandContext.of(Fixtures.inlineTapUpdate(1, "inl-1", "/go")), screen))
            .verifyComplete();

        verify(sender).edit(any());
    }

    @Test
    void onCardOnAGoneEphemeralCardNeverSendsPublicly() {
        when(sender.edit(any())).thenReturn(Mono.error(gone()));
        var sent = Fixtures.ephemeralMessage(CHAT_ID, 10, member());
        when(sender.send(any())).thenReturn(Mono.just(sent));
        var update = Fixtures.ephemeralTapUpdate(1, CHAT_ID, 9, member(), "/card");
        update.getCallbackQuery().setFrom(member());

        StepVerifier.create(screens.onCard(ConversationState.forCommand(Fixtures.wrap(update)), screen))
            .expectNext(sent)
            .verifyComplete();

        assertThat(sentMessage().getEphemeralMessageParameters().getReceiverUserId()).isEqualTo(8L);
    }

    @Test
    void aPhotoOnATextCardIsEditedInPlace() {
        editsAnswer(edit -> Mono.empty());

        StepVerifier.create(screens.show(card, photo, null)).expectNext(card).verifyComplete();

        assertThat(edits).singleElement().isInstanceOfSatisfying(EditMessageMedia.class, edit -> {
            assertThat(edit.getMessageId()).isEqualTo(5);
            assertThat(edit.getMedia().getMedia()).isEqualTo("chart");
            assertThat(edit.getMedia().getCaption()).isEqualTo("Chart");
            assertThat(edit.getReplyMarkup().getKeyboard().getFirst().getFirst().getCallbackData()).isEqualTo("/go");
        });
        verify(sender, never()).send(any());
    }

    @Test
    void aTextOnAPhotoCardReplacesIt() {
        cardIsOfAnotherKind();
        sendsAnswer(send -> Mono.just(Fixtures.message(CHAT_ID, 6, "Card")));
        when(sender.delete(anyString(), anyInt())).thenReturn(Mono.empty());

        StepVerifier.create(screens.show(card, screen, null)).expectNext(MessageRef.chat(CHAT, 6)).verifyComplete();

        var order = inOrder(sender);
        order.verify(sender).edit(any(EditMessageText.class));
        order.verify(sender).send(any(SendMessage.class));
        order.verify(sender).edit(any(EditMessageReplyMarkup.class));
        order.verify(sender).delete(CHAT, 5);
        assertThat(((EditMessageReplyMarkup) edits.getLast()).getReplyMarkup()).isNull();
    }

    @Test
    void anUploadRefusedAsAKindMismatchIsReadAgainForTheReplacement() {
        var uploads = new ArrayList<byte[]>();
        when(sender.edit(any())).thenAnswer(invocation -> {
            if (invocation.getArgument(0) instanceof EditMessageMedia edit) {
                uploads.add(edit.getMedia().getNewMediaStream().readAllBytes());
                return Mono.error(TelegramFailures.kindMismatch(edit));
            }
            return Mono.empty();
        });
        when(sender.send(any())).thenAnswer(invocation -> {
            SendPhoto send = invocation.getArgument(0);
            uploads.add(send.getPhoto().getNewMediaStream().readAllBytes());
            return Mono.just(Fixtures.message(CHAT_ID, 6, ""));
        });
        when(sender.delete(anyString(), anyInt())).thenReturn(Mono.empty());

        StepVerifier.create(screens.show(card, Screen.photo(Media.bytes("chart.png", new byte[] {1, 2, 3})), null))
            .expectNext(MessageRef.chat(CHAT, 6))
            .verifyComplete();

        assertThat(uploads).hasSize(2).allSatisfy(upload -> assertThat(upload).containsExactly(1, 2, 3));
    }

    @Test
    void onCardOfATextOnAPhotoCardEmitsTheNewMessage() {
        cardIsOfAnotherKind();
        var sent = Fixtures.message(CHAT_ID, 101, "Card");
        sendsAnswer(send -> Mono.just(sent));
        when(sender.delete(anyString(), anyInt())).thenReturn(Mono.empty());

        var context = ConversationState.forCommand(Fixtures.buttonCommandWrapper("/card"));

        StepVerifier.create(screens.onCard(context, screen)).expectNext(sent).verifyComplete();

        verify(sender).delete(CHAT, 100);
    }

    @Test
    void aStickerReplacesTheCardWithoutTryingAnEdit() {
        editsAnswer(edit -> Mono.empty());
        sendsAnswer(send -> Mono.just(Fixtures.message(CHAT_ID, 6, "")));
        when(sender.delete(anyString(), anyInt())).thenReturn(Mono.empty());

        StepVerifier.create(screens.show(card, sticker, null)).expectNext(MessageRef.chat(CHAT, 6)).verifyComplete();

        assertThat(edits).singleElement().isInstanceOf(EditMessageReplyMarkup.class);
        verify(sender).send(any(SendSticker.class));
        verify(sender).delete(CHAT, 5);
    }

    @Test
    void aWrongIdNeverDeletesAMembersMessage() {
        editsAnswer(edit -> Mono.error(TelegramFailures.refused(edit, 400, "Bad Request: message can't be edited")));
        sendsAnswer(send -> Mono.just(Fixtures.message(CHAT_ID, 6, "")));

        StepVerifier.create(screens.show(card, sticker, null)).expectNext(MessageRef.chat(CHAT, 6)).verifyComplete();

        verifyNothingDeleted();
    }

    @Test
    void aCardThatCannotBeDeletedLosesOnlyItsKeyboard() {
        editsAnswer(edit -> Mono.empty());
        sendsAnswer(send -> Mono.just(Fixtures.message(CHAT_ID, 6, "")));
        when(sender.delete(anyString(), anyInt())).thenReturn(Mono.error(TelegramFailures.refused(
            card.delete().orElseThrow(), 400, "Bad Request: message can't be deleted for everyone")));

        StepVerifier.create(screens.show(card, sticker, null)).expectNext(MessageRef.chat(CHAT, 6)).verifyComplete();

        assertThat(edits).singleElement().isInstanceOf(EditMessageReplyMarkup.class);
    }

    @Test
    void anAppSendersFailedKeyboardDropStillEmitsTheNewMessage() {
        editsAnswer(edit -> Mono.error(new IllegalStateException("The app's sender is down")));
        sendsAnswer(send -> Mono.just(Fixtures.message(CHAT_ID, 6, "")));

        StepVerifier.create(screens.show(card, sticker, null)).expectNext(MessageRef.chat(CHAT, 6)).verifyComplete();

        verifyNothingDeleted();
    }

    @Test
    void anAppSendersFailedDeleteStillEmitsTheNewMessage() {
        editsAnswer(edit -> Mono.empty());
        sendsAnswer(send -> Mono.just(Fixtures.message(CHAT_ID, 6, "")));
        when(sender.delete(anyString(), anyInt())).thenReturn(Mono.error(new IllegalStateException("Down")));

        StepVerifier.create(screens.show(card, sticker, null)).expectNext(MessageRef.chat(CHAT, 6)).verifyComplete();
    }

    @Test
    void aFailedReplacementSendLeavesTheCard() {
        editsAnswer(edit -> Mono.empty());
        sendsAnswer(send -> Mono.error(TelegramFailures.chatGone(send)));

        StepVerifier.create(screens.show(card, sticker, null)).expectError(ChatUnavailableException.class).verify();

        assertThat(edits).isEmpty();
        verifyNothingDeleted();
    }

    @Test
    void aGoneTextCardGetsANewMessageAndNoDelete() {
        editsAnswer(edit -> Mono.error(gone()));
        sendsAnswer(send -> Mono.just(Fixtures.message(CHAT_ID, 6, "Card")));

        StepVerifier.create(screens.show(card, screen, null)).expectNext(MessageRef.chat(CHAT, 6)).verifyComplete();

        assertThat(edits).singleElement().isInstanceOf(EditMessageText.class);
        verifyNothingDeleted();
    }

    @Test
    void aCaptionOrUnchangedScreenOnAGoneCardFailsAndSendsNothing() {
        editsAnswer(edit -> Mono.error(gone()));

        StepVerifier.create(screens.show(card, Screen.caption(Text.of("Stale")), null))
            .expectError(MessageUnavailableException.class)
            .verify();
        StepVerifier.create(screens.show(card, Screen.unchanged(), null))
            .expectError(MessageUnavailableException.class)
            .verify();

        assertThat(edits).hasExactlyElementsOfTypes(EditMessageCaption.class, EditMessageReplyMarkup.class);
        verify(sender, never()).send(any());
    }

    @Test
    void aCaptionOnATextCardFailsAndRemovesNothing() {
        cardIsOfAnotherKind();

        StepVerifier.create(screens.show(card, Screen.caption(Text.of("Stale")), null))
            .expectError(MessageKindMismatchException.class)
            .verify();

        verify(sender, never()).send(any());
        verifyNothingDeleted();
    }

    @Test
    void sendAlbumEmitsEveryMessage() {
        var messages = List.of(Fixtures.message(CHAT_ID, 11, ""), Fixtures.message(CHAT_ID, 12, ""));
        when(sender.sendMediaGroup(any())).thenReturn(Mono.just(messages));

        StepVerifier.create(screens.sendAlbum(CHAT, album, null)).expectNext(messages).verifyComplete();

        verify(sender).sendMediaGroup(
            argThat(group -> group.getChatId().equals(CHAT) && group.getMedias().size() == 2));
    }

    @Test
    void sendAlbumOfASingleScreenFails() {
        StepVerifier.create(screens.sendAlbum(CHAT, Screen.audio(Media.id("a")), null))
            .expectErrorSatisfies(error -> assertThat(error).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("An audio screen is not an album: send it with send"))
            .verify();
        StepVerifier.create(screens.sendAlbum(CHAT, Screen.caption(Text.of("c")), null))
            .expectErrorSatisfies(error -> assertThat(error).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A caption-only screen is not an album"))
            .verify();

        verify(sender, never()).sendMediaGroup(any());
        verify(sender, never()).send(any());
    }

    @Test
    void sendOfAnAlbumEmitsTheFirstMessage() {
        var messages = List.of(Fixtures.message(CHAT_ID, 11, ""), Fixtures.message(CHAT_ID, 12, ""));
        when(sender.sendMediaGroup(any())).thenReturn(Mono.just(messages));

        StepVerifier.create(screens.send(CHAT, album, null)).expectNext(messages.getFirst()).verifyComplete();

        verify(sender, never()).send(any());
    }

    @Test
    void anAlbumOnACardFails() {
        var tapped = ConversationState.forCommand(Fixtures.buttonCommandWrapper("/card"));
        var typed = ConversationState.forCommand(Fixtures.commandWrapper("/x"));
        List<Mono<?>> calls = List.of(screens.onCard(tapped, album), screens.onCard(typed, album),
            screens.show(CHAT, 5, album, null), screens.show(card, album, null), screens.edit(card, album, null),
            screens.showOnCard(tapped, album), screens.showOnCardEphemeral(tappedInPrivate(), render(album)),
            screens.show(askedInPrivate(), card, render(album)));

        for (var call : calls) {
            StepVerifier.create(call)
                .expectErrorSatisfies(error -> assertThat(error).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("album"))
                .verify();
        }

        verify(sender, never()).send(any());
        verify(sender, never()).edit(any());
        verify(sender, never()).sendMediaGroup(any());
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void aPrivateAlbumInAGroupIsDroppedWithAWarning(CapturedOutput output) {
        StepVerifier.create(screens.sendEphemeral(askedInPrivate(), album)).verifyComplete();
        StepVerifier.create(screens.sendEphemeral(tappedInPrivate(), render(album))).verifyComplete();

        verify(sender, never()).sendMediaGroup(any());
        verify(sender, never()).send(any());
        assertThat(output).contains("WARN").contains("Telegram sends no album privately");
    }

    @Test
    void aPrivateAlbumInAPrivateChatIsSent() {
        var messages = List.of(Fixtures.message(CHAT_ID, 11, ""), Fixtures.message(CHAT_ID, 12, ""));
        when(sender.sendMediaGroup(any())).thenReturn(Mono.just(messages));

        StepVerifier.create(screens.sendEphemeral(ConversationState.forCommand(Fixtures.commandWrapper("/x")), album))
            .expectNext(MessageRef.chat(CHAT, 11))
            .verifyComplete();
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void aDiceOrPollSentPrivatelyInAGroupIsDroppedWithAWarning(CapturedOutput output) {
        var dice = Screen.dice();
        var poll = Screen.poll("Lunch?", List.of("Pizza", "Soup"));
        var tap = ConversationState.forCommand(wrap(groupTapUpdate(1, 500, alice(), "/x")));

        StepVerifier.create(screens.sendEphemeral(askedInPrivate(), dice)).verifyComplete();
        StepVerifier.create(screens.sendEphemeral(tappedInPrivate(), render(poll))).verifyComplete();
        StepVerifier.create(screens.showOnCardEphemeral(tap, renderer.render(dice, alice()))).verifyComplete();

        verify(sender, never()).send(any());
        assertThat(output).contains("WARN").contains("Telegram sends no dice privately")
            .contains("Telegram sends no poll privately");
    }

    @Test
    void aDiceOrPollSentPrivatelyInAPrivateChatIsSent() {
        when(sender.send(any())).thenReturn(Mono.just(Fixtures.message(CHAT_ID, 11, "")));
        var privateChat = ConversationState.forCommand(Fixtures.commandWrapper("/x"));

        StepVerifier.create(screens.sendEphemeral(privateChat, Screen.dice()))
            .expectNext(MessageRef.chat(CHAT, 11))
            .verifyComplete();
        StepVerifier.create(screens.sendEphemeral(privateChat, Screen.poll("Lunch?", List.of("Pizza", "Soup"))))
            .expectNext(MessageRef.chat(CHAT, 11))
            .verifyComplete();

        verify(sender).send(any(SendDice.class));
        verify(sender).send(any(SendPoll.class));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void aPollOnAnEphemeralRefInAPrivateConversationIsDroppedWithAWarning(CapturedOutput output) {
        var ephemeral = MessageRef.ephemeral(String.valueOf(GROUP_ID), 7L, 900);
        var poll = render(Screen.poll("Lunch?", List.of("Pizza", "Soup")));

        StepVerifier.create(screens.show(askedInPrivate(), ephemeral, poll)).verifyComplete();

        verify(sender, never()).send(any());
        verify(sender, never()).edit(any());
        verifyNothingDeleted();
        assertThat(output).contains("WARN").contains("Telegram sends no poll privately");
    }

    @Test
    void aDiceOnAPrivateConversationsEphemeralCardKeepsTheCard() {
        var tap = ConversationState.forCommand(wrap(groupEphemeralTapUpdate(1, 900, alice(), "/x")));

        StepVerifier.create(screens.showOnCard(tap, renderer.render(Screen.dice(), alice()))).verifyComplete();

        verify(sender, never()).send(any());
        verify(sender, never()).edit(any());
        verifyNothingDeleted();
    }

    @Test
    void aDiceCannotReplaceAnEphemeralCard() {
        StepVerifier.create(screens.show(MessageRef.ephemeral(CHAT, 8L, 9), Screen.dice(), null))
            .expectErrorSatisfies(error -> assertThat(error).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Telegram sends no dice privately"))
            .verify();

        verify(sender, never()).send(any());
        verify(sender, never()).edit(any());
        verifyNothingDeleted();
    }

    @Test
    void editOfALiveLocationOnAnEphemeralCardFailsBeforeAnyCall() {
        var live = Screen.liveLocation(50.45, 30.52, Duration.ofHours(1));

        StepVerifier.create(screens.edit(MessageRef.ephemeral(CHAT, 8L, 9), live, null))
            .expectErrorSatisfies(error -> assertThat(error).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("A live location screen cannot be edited"))
            .verify();

        verify(sender, never()).edit(any());
        verify(sender, never()).send(any());
    }

    @Test
    void aVenueReplacesATextCard() {
        editsAnswer(edit -> Mono.empty());
        sendsAnswer(send -> Mono.just(Fixtures.message(CHAT_ID, 6, "")));
        when(sender.delete(anyString(), anyInt())).thenReturn(Mono.empty());

        StepVerifier.create(screens.show(card, Screen.venue(50.45, 30.52, "Office", "Main st. 1"), null))
            .expectNext(MessageRef.chat(CHAT, 6))
            .verifyComplete();

        assertThat(edits).singleElement().isInstanceOf(EditMessageReplyMarkup.class);
        verify(sender).send(any(SendVenue.class));
        verify(sender).delete(CHAT, 5);
    }

    @Test
    void aLiveLocationMovesTheCardInPlace() {
        editsAnswer(edit -> Mono.empty());

        StepVerifier.create(screens.show(card, Screen.liveLocation(50.45, 30.52, Duration.ofHours(1)), null))
            .expectNext(card)
            .verifyComplete();

        assertThat(edits).singleElement().isInstanceOf(EditMessageLiveLocation.class);
        verify(sender, never()).send(any());
    }

    @Test
    void editOfAStickerScreenFailsBeforeAnyCall() {
        StepVerifier.create(screens.edit(card, sticker, null))
            .expectErrorSatisfies(error -> assertThat(error).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("show")
                .hasMessageContaining("Screen.unchanged()"))
            .verify();

        verify(sender, never()).edit(any());
        verify(sender, never()).send(any());
    }

    @Test
    void editOfACardOfAnotherKindFailsWithTheMismatch() {
        cardIsOfAnotherKind();

        StepVerifier.create(screens.edit(card, screen, null)).expectError(MessageKindMismatchException.class).verify();

        verify(sender, never()).send(any());
        verifyNothingDeleted();
    }

    @Test
    void aPrivatePhotoRetriedStandaloneUploadsTheBytesAgain() {
        var uploads = new ArrayList<byte[]>();
        when(sender.send(any())).thenAnswer(invocation -> {
            SendPhoto send = invocation.getArgument(0);
            uploads.add(send.getPhoto().getNewMediaStream().readAllBytes());
            return uploads.size() == 1 ? Mono.error(refusedPrivately()) : Mono.just(ephemeralCard(901));
        });

        StepVerifier.create(screens.sendEphemeral(askedInPrivate(),
                Screen.photo(Media.bytes("chart.png", new byte[] {1, 2, 3}))))
            .expectNextCount(1)
            .verifyComplete();

        assertThat(uploads).hasSize(2).allSatisfy(upload -> assertThat(upload).containsExactly(1, 2, 3));
    }

    @Test
    void aPublicCardInAPrivateConversationIsKept() {
        cardIsOfAnotherKind();
        sendsAnswer(send -> Mono.just(ephemeralCard(901)));
        var publicCard = MessageRef.chat(String.valueOf(GROUP_ID), 300);

        StepVerifier.create(screens.show(askedInPrivate(), publicCard, renderer.render(screen, alice())))
            .expectNext(MessageRef.ephemeral(String.valueOf(GROUP_ID), 7L, 901))
            .verifyComplete();

        assertThat(sendForms).containsExactly("to 7 replying 7001");
        assertThat(edits).singleElement().isInstanceOf(EditMessageText.class);
        verifyNothingDeleted();
    }

    @Test
    void anEphemeralCardOfAnotherKindIsReplacedPrivatelyAndRemoved() {
        cardIsOfAnotherKind();
        sendsAnswer(send -> Mono.just(ephemeralCard(901)));
        when(sender.delete(any(MessageRef.class))).thenReturn(Mono.empty());
        var tap = ConversationState.forCommand(wrap(groupEphemeralTapUpdate(1, 900, alice(), "/x")));

        StepVerifier.create(screens.showOnCard(tap, screen))
            .expectNext(MessageRef.ephemeral(String.valueOf(GROUP_ID), 7L, 901))
            .verifyComplete();

        assertThat(sendForms).containsExactly("to 7 via cb-1");
        assertThat(edits.getLast()).isInstanceOf(EditEphemeralMessageReplyMarkup.class);
        verify(sender).delete(MessageRef.ephemeral(String.valueOf(GROUP_ID), 7L, 900));
    }

    @DisplayName("edit puts the screen on the message and completes")
    @Test
    void editPutsTheScreenOnTheMessage() {
        when(sender.edit(any())).thenReturn(Mono.empty());

        StepVerifier.create(screens.edit(CHAT, 7, screen, null)).verifyComplete();

        var edit = ArgumentCaptor.forClass(EditMessageText.class);
        verify(sender).edit(edit.capture());
        assertThat(edit.getValue().getChatId()).isEqualTo(CHAT);
        assertThat(edit.getValue().getMessageId()).isEqualTo(7);
        assertThat(edit.getValue().getText()).isEqualTo("Card");
        assertThat(edit.getValue().getParseMode()).isEqualTo(ParseMode.HTML);
        assertThat(edit.getValue().getReplyMarkup().getKeyboard().getFirst().getFirst().getCallbackData())
            .isEqualTo("/go");
    }

    @DisplayName("edit of a message that is gone fails and sends nothing in its place")
    @Test
    void editOfAGoneMessageFailsAndSendsNothing() {
        when(sender.edit(any())).thenReturn(Mono.error(gone()));

        StepVerifier.create(screens.edit(CHAT, 7, screen, null))
            .expectError(MessageUnavailableException.class)
            .verify();

        verify(sender, never()).send(any());
    }

    @DisplayName("edit of an unchanged message completes, as MessageSender.edit does")
    @Test
    void editOfAnUnchangedMessageCompletes() throws Exception {
        var executor = mock(MessageExecutor.class);
        doThrow(TelegramResponses.notModified()).when(executor).executeOrThrow(any());
        var executorScreens = new MessageScreenSender(new ExecutorMessageSender(executor), renderer);

        StepVerifier.create(executorScreens.edit(CHAT, 7, screen, null)).verifyComplete();
    }

    @DisplayName("edit of an ephemeral message uses its own method")
    @Test
    void editOfAnEphemeralMessageUsesItsOwnMethod() {
        when(sender.edit(any())).thenReturn(Mono.empty());

        StepVerifier.create(screens.edit(MessageRef.ephemeral(CHAT, 8L, 9), screen, null)).verifyComplete();

        var edit = ArgumentCaptor.forClass(EditEphemeralMessageText.class);
        verify(sender).edit(edit.capture());
        assertThat(edit.getValue().getReceiverUserId()).isEqualTo(8L);
        assertThat(edit.getValue().getEphemeralMessageId()).isEqualTo(9);
    }

    @DisplayName("edit of a screen that does not render fails before any call")
    @Test
    void editOfABadScreenFailsBeforeAnyCall() {
        StepVerifier.create(screens.edit(CHAT, 7, Screen.of(Text.of()), null))
            .expectError(IllegalArgumentException.class)
            .verify();

        verify(sender, never()).edit(any());
    }

    @DisplayName("edit is cold: nothing is called until it is subscribed")
    @Test
    void editIsCold() {
        screens.edit(CHAT, 7, screen, null);

        verify(sender, never()).edit(any());
    }

    @DisplayName("a custom ScreenSender that does not edit says so")
    @Test
    void aCustomScreenSenderDoesNotEdit() {
        ScreenSender custom = new ScreenSender() {
            @Override
            public Mono<Message> onCard(CommandContext context, Screen shown) {
                return Mono.empty();
            }

            @Override
            public Mono<Message> send(String chatId, Screen shown, User viewer) {
                return Mono.empty();
            }

            @Override
            public Mono<Message> show(String chatId, int messageId, Screen shown, User viewer) {
                return Mono.empty();
            }
        };

        StepVerifier.create(custom.edit(CHAT, 5, screen, null))
            .expectError(UnsupportedOperationException.class)
            .verify();
        StepVerifier.create(custom.edit(MessageRef.chat(CHAT, 5), screen, null))
            .expectError(UnsupportedOperationException.class)
            .verify();
    }

    @Test
    void aCustomScreenSenderShowsOnAChatRefThroughItsOldShow() {
        ScreenSender custom = new ScreenSender() {
            @Override
            public Mono<Message> onCard(CommandContext context, Screen shown) {
                return Mono.empty();
            }

            @Override
            public Mono<Message> send(String chatId, Screen shown, User viewer) {
                return Mono.empty();
            }

            @Override
            public Mono<Message> show(String chatId, int messageId, Screen shown, User viewer) {
                return Mono.empty();
            }
        };

        StepVerifier.create(custom.show(MessageRef.chat(CHAT, 5), screen, null))
            .expectNext(MessageRef.chat(CHAT, 5))
            .verifyComplete();
        StepVerifier.create(custom.show(MessageRef.inline("inl-1"), screen, null))
            .expectError(UnsupportedOperationException.class)
            .verify();
    }

    private void sendsAnswer(Function<PartialBotApiMethod<Message>, Mono<Message>> answer) {
        when(sender.send(any())).thenAnswer(invocation -> {
            PartialBotApiMethod<Message> send = invocation.getArgument(0);
            sendForms.add(form(send));
            return answer.apply(send);
        });
    }

    private void editsAnswer(Function<PartialBotApiMethod<? extends Serializable>, Mono<Void>> answer) {
        when(sender.edit(any())).thenAnswer(invocation -> {
            PartialBotApiMethod<? extends Serializable> edit = invocation.getArgument(0);
            edits.add(edit);
            return answer.apply(edit);
        });
    }

    private void verifyNothingDeleted() {
        verify(sender, never()).delete(anyString(), anyInt());
        verify(sender, never()).delete(any(MessageRef.class));
    }

    /** A card of another kind: an edit of its content is refused, its keyboard is dropped. */
    private void cardIsOfAnotherKind() {
        editsAnswer(edit -> edit instanceof EditMessageReplyMarkup || edit instanceof EditEphemeralMessageReplyMarkup
            ? Mono.empty()
            : Mono.error(TelegramFailures.kindMismatch(edit)));
    }

    private ScreenRenderer.Rendered render(Screen shown) {
        return renderer.render(shown, null);
    }

    /** "public", or "to" the receiver, "via" the tap, "replacing" the tapped card, "replying" to an ephemeral id. */
    private static String form(PartialBotApiMethod<?> method) {
        var parameters = ((CallbackReplyMethod) method).getEphemeralMessageParameters();
        if (parameters == null) {
            return "public";
        }
        var send = (SendMessage) method;
        var form = new StringBuilder("to " + parameters.getReceiverUserId());
        if (parameters.getCallbackQueryId() != null) {
            form.append(" via ").append(parameters.getCallbackQueryId());
        }
        if (Boolean.TRUE.equals(parameters.getReplaceCallbackQueryMessage())) {
            form.append(" replacing");
        }
        if (send.getReplyParameters() != null && send.getReplyParameters().getEphemeralMessageId() != null) {
            form.append(" replying ").append(send.getReplyParameters().getEphemeralMessageId());
        }
        return form.toString();
    }

    /** A private conversation whose latest update is alice's tap on her prompt 900. */
    private static ConversationState tappedInPrivate() {
        return askedInPrivate().addUpdate(wrap(groupEphemeralTapUpdate(2, 900, alice(), "go")));
    }

    /** A private conversation alice opened with the ephemeral command 7001. */
    private static ConversationState askedInPrivate() {
        return ConversationState.forCommand(wrap(groupEphemeralCommandUpdate(1, 7001, alice(), "/x")));
    }

    private static Message ephemeralCard(int ephemeralMessageId) {
        return Fixtures.groupEphemeralMessage(ephemeralMessageId, Fixtures.bot(), alice(), "Card");
    }

    /** A call that got no answer from Telegram, so it may have been delivered. */
    private static TelegramCallException unanswered() {
        return new TelegramCallException(null, String.valueOf(GROUP_ID), null, null, null,
            new IOException("timeout"));
    }

    /** alice's tap on a button under a channel post. */
    private static Update channelTap() {
        var callback = new CallbackQuery();
        callback.setId("cb-1");
        callback.setData("/x");
        callback.setFrom(alice());
        callback.setMessage(Message.builder()
            .messageId(300)
            .chat(Chat.builder().id(-100777L).type("channel").build())
            .date(0)
            .text("post")
            .build());
        var update = new Update();
        update.setUpdateId(1);
        update.setCallbackQuery(callback);
        return update;
    }

    private static TelegramCallException refusedPrivately() {
        return new TelegramCallException(null, String.valueOf(GROUP_ID), 400, "Bad Request: BOT_NOT_ADMIN", null,
            null);
    }

    private static MessageUnavailableException gone() {
        return new MessageUnavailableException(null, CHAT, 400, "Bad Request: message to edit not found", null, null);
    }

    private static User member() {
        return Fixtures.user(8L, "member");
    }

    private SendMessage sentMessage() {
        var message = ArgumentCaptor.forClass(SendMessage.class);
        verify(sender).send(message.capture());
        return message.getValue();
    }

    private static io.github.baevkir.sessionbot.UpdateWrapper inaccessibleTap() {
        var callback = new CallbackQuery();
        callback.setId("cb-1");
        callback.setData("/card");
        callback.setFrom(Fixtures.user("tester"));
        callback.setMessage(InaccessibleMessage.builder()
            .chat(Chat.builder().id(CHAT_ID).type("private").build())
            .messageId(100)
            .date(0)
            .build());
        var update = new Update();
        update.setUpdateId(1);
        update.setCallbackQuery(callback);
        return Fixtures.wrap(update);
    }
}

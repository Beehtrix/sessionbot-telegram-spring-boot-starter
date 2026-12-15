package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.AuthInterceptor;
import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.MessageExecutor;
import io.github.baevkir.sessionbot.MessageSender;
import io.github.baevkir.sessionbot.error.BotCommandException;
import io.github.baevkir.sessionbot.fixtures.FixtureCommandConfig;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.handler.BotMembershipHandler;
import io.github.baevkir.sessionbot.handler.ContactHandler;
import io.github.baevkir.sessionbot.handler.DocumentHandler;
import io.github.baevkir.sessionbot.handler.PhotoHandler;
import io.github.baevkir.sessionbot.handler.TextHandler;
import io.github.baevkir.sessionbot.handler.UpdateHandler;
import io.github.baevkir.sessionbot.i18n.BotLabels;
import io.github.baevkir.sessionbot.screen.Response;
import io.github.baevkir.sessionbot.screen.Screen;
import io.github.baevkir.sessionbot.text.Text;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.Contact;
import org.telegram.telegrambots.meta.api.objects.Document;
import org.telegram.telegrambots.meta.api.objects.photo.PhotoSize;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A bare handler returning a screen or a response, end to end through the update handler. */
class HandlerScreensTest {

    private static final long CHAT = 42L;
    private static final Screen CARD = Screen.of(Text.of("Card"));

    private AnnotationConfigApplicationContext springContext;
    private MessageSender sender;
    private MessageExecutor executor;
    private CommandsFactory commandsFactory;
    private ResponseExecutor responses;

    @BeforeEach
    void setUp() {
        sender = mock(MessageSender.class);
        when(sender.send(any())).thenReturn(Mono.just(new Message()));
        when(sender.edit(any())).thenReturn(Mono.empty());
        when(sender.delete(anyString(), anyInt())).thenReturn(Mono.empty());
        executor = mock(MessageExecutor.class);
        springContext = new AnnotationConfigApplicationContext();
        springContext.register(FixtureCommandConfig.class);
        springContext.refresh();
        var labels = springContext.getBean(BotLabels.class);
        var renderer = new ScreenRenderer(labels, type -> true);
        responses = new ResponseExecutor(renderer, new MessageScreenSender(sender, renderer), sender, labels);
        commandsFactory = new CommandsFactory(new HelpCommand(List.of(), labels), List.of());
        commandsFactory.start();
    }

    @AfterEach
    void tearDown() {
        springContext.close();
    }

    @Test
    void aTextHandlerReturningAScreenSendsIt() {
        TextHandler text = (context, value) -> Mono.just(CARD);

        run(withText(text), Fixtures.messageUpdate(1, CHAT, 10, "hello"));

        assertSentCard();
    }

    @Test
    void aTextHandlerReturningAResponseCarriesItOut() {
        TextHandler text = (context, value) -> Mono.just(Response.send(CARD).then(Response.delete(List.of(7))));

        run(withText(text), Fixtures.messageUpdate(1, CHAT, 10, "hello"));

        InOrder order = inOrder(sender);
        order.verify(sender).send(any());
        order.verify(sender).delete(String.valueOf(CHAT), 7);
    }

    @Test
    void aPhotoHandlerReturningAScreenSendsIt() {
        PhotoHandler photo = new PhotoHandler() {
            @Override
            public boolean supports(List<PhotoSize> photos) {
                return true;
            }

            @Override
            public Mono<Screen> handle(CommandContext context, List<PhotoSize> photos) {
                return Mono.just(CARD);
            }
        };

        run(handler(List.of(), List.of(), List.of(), List.of(photo), responses),
            Fixtures.photoUpdate(1, CHAT, 10, null, null));

        assertSentCard();
    }

    @Test
    void aDocumentHandlerReturningAScreenSendsIt() {
        DocumentHandler document = new DocumentHandler() {
            @Override
            public boolean supports(Document file) {
                return true;
            }

            @Override
            public Mono<Screen> handle(CommandContext context, Document file) {
                return Mono.just(CARD);
            }
        };

        run(handler(List.of(document), List.of(), List.of(), List.of(), responses),
            Fixtures.documentUpdate(1, CHAT, 10, "a.txt"));

        assertSentCard();
    }

    @Test
    void aContactHandlerReturningAScreenSendsIt() {
        ContactHandler contact = new ContactHandler() {
            @Override
            public boolean supports(Contact shared) {
                return true;
            }

            @Override
            public Mono<Screen> handle(CommandContext context, Contact shared) {
                return Mono.just(CARD);
            }
        };

        run(handler(List.of(), List.of(contact), List.of(), List.of(), responses),
            Fixtures.contactUpdate(1, CHAT, 10, 99L));

        assertSentCard();
    }

    @Test
    void aMixedResultRunsInOrder() {
        TextHandler text = (context, value) -> Flux.just(
            SendMessage.builder().chatId(CHAT).text("first").build(), Screen.of(Text.of("second")));
        var order = inOrder(executor, sender);

        run(withText(text), Fixtures.messageUpdate(1, CHAT, 10, "hello"));

        var first = ArgumentCaptor.forClass(SendMessage.class);
        order.verify(executor).execute(first.capture());
        assertThat(first.getValue().getText()).isEqualTo("first");
        var second = ArgumentCaptor.forClass(SendMessage.class);
        order.verify(sender).send(second.capture());
        assertThat(second.getValue().getText()).isEqualTo("second");
    }

    @Test
    void anElementOfAnotherKindIsSkipped() {
        TextHandler text = (context, value) -> Flux.just("plain string", CARD);

        run(withText(text), Fixtures.messageUpdate(1, CHAT, 10, "hello"));

        assertSentCard();
    }

    @Test
    void aHandlerReturningMethodsStillWorks() {
        TextHandler text = (context, value) -> Flux.just(SendMessage.builder().chatId(CHAT).text("old").build());

        run(withText(text), Fixtures.messageUpdate(1, CHAT, 10, "hello"));

        var sent = ArgumentCaptor.forClass(SendMessage.class);
        verify(executor).execute(sent.capture());
        assertThat(sent.getValue().getText()).isEqualTo("old");
        verify(sender, never()).send(any());
    }

    @Test
    void aScreenWithoutAResponseExecutorFailsClearly() {
        TextHandler text = (context, value) -> Mono.just(CARD);
        var old = new TelegramUpdateHandler(commandsFactory, allow(), executor, List.of(), List.of(), List.of(text),
            List.of(), List.of());

        var failure = new ArrayList<Throwable>();
        old.handleUpdates(Flux.just(Fixtures.wrap(Fixtures.messageUpdate(1, CHAT, 10, "hello"))))
            .collectList().onErrorResume(error -> {
                failure.add(error);
                return Mono.empty();
            }).block(Duration.ofSeconds(5));

        assertThat(failure).singleElement().satisfies(error -> {
            Throwable cause = error;
            while (cause.getCause() != null && !(cause instanceof IllegalStateException)) {
                cause = cause.getCause();
            }
            assertThat(cause).isInstanceOf(IllegalStateException.class).hasMessageContaining("ResponseExecutor");
        });
    }

    @Test
    void anUpdateHandlerReturningAScreenSendsIt() {
        UpdateHandler located = updateHandler(true, Mono.just(CARD));

        run(withOthers(List.of(located), List.of()), Fixtures.locationUpdate(1, CHAT, 10));

        assertSentCard();
    }

    @Test
    void anUnauthorizedUpdateHandlerReturningAScreenSendsIt() {
        UpdateHandler located = updateHandler(false, Mono.just(CARD));

        run(withOthers(List.of(located), List.of()), Fixtures.locationUpdate(1, CHAT, 10));

        assertSentCard();
    }

    @Test
    void anUpdateHandlerOnTheOtherPathReturningAScreenSendsIt() {
        UpdateHandler joined = updateHandler(false, Mono.just(CARD));

        run(withOthers(List.of(joined), List.of()), Fixtures.joinRequestUpdate(1, CHAT));

        assertSentCard();
    }

    @Test
    void anUpdateHandlerOnTheFreePathReturningAScreenSendsIt() {
        UpdateHandler joined = updateHandler(false, Mono.just(CARD));

        withOthers(List.of(joined), List.of()).handleFree(Fixtures.wrap(Fixtures.joinRequestUpdate(1, CHAT)))
            .collectList().block(Duration.ofSeconds(5));

        assertSentCard();
    }

    @Test
    void aMembershipHandlerReturningAScreenSendsIt() {
        BotMembershipHandler membership = (context, change) -> Mono.just(CARD);

        run(withOthers(List.of(), List.of(membership)),
            Fixtures.myChatMemberUpdate(1, CHAT, "private", "member", "kicked"));

        assertSentCard();
    }

    @Test
    void aFailingUpdateHandlerIsStillDropped() {
        UpdateHandler failing = updateHandler(false, Mono.error(new IllegalStateException("boom")));

        var emitted = withOthers(List.of(failing), List.of())
            .handleUpdates(Flux.just(Fixtures.wrap(Fixtures.joinRequestUpdate(1, CHAT))))
            .collectList().block(Duration.ofSeconds(5));

        assertThat(emitted).isEmpty();
        verify(sender, never()).send(any());
    }

    @Test
    void anUpdateHandlerReturningAScreenOnAnInlineTapEditsThatMessage() {
        UpdateHandler taps = updateHandler(false, Mono.just(CARD));

        withOthers(List.of(taps), List.of()).handleFree(Fixtures.wrap(Fixtures.inlineTapUpdate(1, "inline-1", "x")))
            .collectList().block(Duration.ofSeconds(5));

        var edit = ArgumentCaptor.forClass(EditMessageText.class);
        verify(sender).edit(edit.capture());
        assertThat(edit.getValue().getInlineMessageId()).isEqualTo("inline-1");
        assertThat(edit.getValue().getText()).isEqualTo("Card");
        verify(sender, never()).send(any());
    }

    @Test
    void aToastFromAnUpdateHandlerOnAnInlineTapAnswersTheTap() {
        UpdateHandler taps = updateHandler(false, Mono.just(Response.empty().toast("Done")));

        var emitted = withOthers(List.of(taps), List.of()).handleFree(
            Fixtures.wrap(Fixtures.inlineTapUpdate(1, "inline-1", "x"))).collectList().block(Duration.ofSeconds(5));

        var executed = ArgumentCaptor.forClass(PartialBotApiMethod.class);
        verify(executor, atLeast(0)).execute(executed.capture());
        assertThat(executed.getAllValues()).filteredOn(AnswerCallbackQuery.class::isInstance)
            .singleElement().satisfies(answer -> assertThat(((AnswerCallbackQuery) answer).getText()).isEqualTo("Done"));
        assertThat(emitted).hasSize(1);
        verify(sender, never()).send(any());
    }

    @Test
    void aTextHandlerReturningNullFailsAsAHandlerError() {
        TextHandler text = (context, value) -> null;
        var failure = new ArrayList<Throwable>();

        withText(text).handleUpdates(Flux.just(Fixtures.wrap(Fixtures.messageUpdate(1, CHAT, 10, "hello"))))
            .collectList().onErrorResume(error -> {
                failure.add(error);
                return Mono.empty();
            }).block(Duration.ofSeconds(5));

        assertThat(failure).singleElement().satisfies(error -> {
            assertThat(error).isInstanceOf(BotCommandException.class);
            assertThat(error.getCause()).isInstanceOf(NullPointerException.class);
        });
    }

    @Test
    void anUpdateHandlerReturningNullOnAnotherUpdateIsLoggedAndDropped() {
        UpdateHandler nothing = updateHandler(false, null);

        var emitted = withOthers(List.of(nothing), List.of())
            .handleUpdates(Flux.just(Fixtures.wrap(Fixtures.joinRequestUpdate(1, CHAT))))
            .collectList().block(Duration.ofSeconds(5));

        assertThat(emitted).isEmpty();
        verify(sender, never()).send(any());
    }

    private static UpdateHandler updateHandler(boolean authorized, Mono<?> result) {
        return new UpdateHandler() {
            @Override
            public boolean supports(Update update) {
                return true;
            }

            @Override
            public Mono<?> handle(CommandContext context, Update update) {
                return result;
            }

            @Override
            public boolean requiresAuthorization(Update update) {
                return authorized;
            }
        };
    }

    private TelegramUpdateHandler withOthers(List<UpdateHandler> updates, List<BotMembershipHandler> memberships) {
        return new TelegramUpdateHandler(commandsFactory, allow(), executor, List.of(), List.of(), List.of(),
            List.of(), List.of(), new HelpGuardDeniedHandler(commandsFactory.getHelpCommand()), null, List.of(),
            List.of(), new DeletionTimers(sender, Schedulers.parallel()),
            new CallbackAnswers(executor, Duration.ofSeconds(30), Schedulers.parallel()),
            updates, memberships, null, TelegramUpdateHandler.DEFAULT_CHAT_IDLE_TTL, Clock.systemUTC(), responses);
    }

    private void assertSentCard() {
        var send = ArgumentCaptor.forClass(SendMessage.class);
        verify(sender).send(send.capture());
        assertThat(send.getValue().getText()).isEqualTo("Card");
        assertThat(send.getValue().getChatId()).isEqualTo(String.valueOf(CHAT));
        verify(sender, never()).edit(any(EditMessageText.class));
    }

    private TelegramUpdateHandler withText(TextHandler text) {
        return handler(List.of(), List.of(), List.of(text), List.of(), responses);
    }

    private TelegramUpdateHandler handler(List<DocumentHandler> documents, List<ContactHandler> contacts,
                                          List<TextHandler> texts, List<PhotoHandler> photos,
                                          ResponseExecutor responseExecutor) {
        return new TelegramUpdateHandler(commandsFactory, allow(), executor, documents, contacts, texts, photos,
            List.of(), new HelpGuardDeniedHandler(commandsFactory.getHelpCommand()), null, List.of(), List.of(),
            new DeletionTimers(sender, Schedulers.parallel()),
            new CallbackAnswers(executor, Duration.ofSeconds(30), Schedulers.parallel()),
            List.of(), List.of(), null, TelegramUpdateHandler.DEFAULT_CHAT_IDLE_TTL, Clock.systemUTC(),
            responseExecutor);
    }

    private static AuthInterceptor allow() {
        return context -> Mono.just(true);
    }

    private static void run(TelegramUpdateHandler handler, Update update) {
        handler.handleUpdates(Flux.just(Fixtures.wrap(update))).collectList().block(Duration.ofSeconds(5));
    }
}

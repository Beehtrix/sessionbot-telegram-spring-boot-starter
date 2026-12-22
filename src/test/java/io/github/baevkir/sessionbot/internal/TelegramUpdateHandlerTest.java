package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.AuthInterceptor;
import io.github.baevkir.sessionbot.CommandBuilder;
import io.github.baevkir.sessionbot.MessageExecutor;
import io.github.baevkir.sessionbot.MessageRef;
import io.github.baevkir.sessionbot.UpdateWrapper;
import io.github.baevkir.sessionbot.handler.ContactHandler;
import io.github.baevkir.sessionbot.handler.DocumentHandler;
import io.github.baevkir.sessionbot.error.BotAuthException;
import io.github.baevkir.sessionbot.error.BotCommandException;
import io.github.baevkir.sessionbot.error.BotAuthErrorHandler;
import io.github.baevkir.sessionbot.error.BotCommandErrorHandler;
import io.github.baevkir.sessionbot.error.ErrorHandler;
import io.github.baevkir.sessionbot.fixtures.EchoCommand;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.fixtures.FixtureCommandConfig;
import io.github.baevkir.sessionbot.fixtures.OrderCommand;
import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.handler.PhotoHandler;
import io.github.baevkir.sessionbot.handler.Reply;
import io.github.baevkir.sessionbot.handler.ReplyHandler;
import io.github.baevkir.sessionbot.handler.TextHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import java.util.function.Function;
import org.telegram.telegrambots.meta.api.methods.AnswerInlineQuery;
import java.util.function.Predicate;
import io.github.baevkir.sessionbot.handler.BotMembershipHandler;
import io.github.baevkir.sessionbot.handler.UpdateHandler;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.reactivestreams.Publisher;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.telegram.telegrambots.meta.api.methods.botapimethods.BotApiMethod;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.CallbackReplyMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteEphemeralMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.ephemeral.EphemeralMessageParameters;
import org.telegram.telegrambots.meta.api.objects.message.InaccessibleMessage;
import org.telegram.telegrambots.meta.api.objects.message.SendMessageResult;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.Contact;
import org.telegram.telegrambots.meta.api.objects.Document;
import org.telegram.telegrambots.meta.api.objects.photo.PhotoSize;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.chat.Chat;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.generics.TelegramClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.core.scheduler.Scheduler;
import reactor.core.publisher.SignalType;
import reactor.test.StepVerifier;
import reactor.test.scheduler.VirtualTimeScheduler;

import java.io.Serializable;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

@ExtendWith(OutputCaptureExtension.class)
class TelegramUpdateHandlerTest {

    private static final AuthInterceptor ALLOW = ctx -> Mono.just(true);
    private static final AuthInterceptor DENY = ctx -> Mono.just(false);

    private AnnotationConfigApplicationContext springContext;
    private TelegramClient telegramClient;
    private CommandsFactory commandsFactory;
    private ErrorHandlerFactory errorHandlerFactory;

    @BeforeEach
    void setUp() throws Exception {
        springContext = new AnnotationConfigApplicationContext(FixtureCommandConfig.class);

        List<RegisteredCommand> commands = List.of(
            new DispatcherBotCommand(springContext.getBean(OrderCommand.class), springContext),
            new DispatcherBotCommand(springContext.getBean(EchoCommand.class), springContext));
        var helpCommand = new HelpCommand(commands, testLabels());
        commandsFactory = new CommandsFactory(helpCommand, commands);
        commandsFactory.start();

        errorHandlerFactory = new ErrorHandlerFactory(
            List.<ErrorHandler<?>>of(new BotCommandErrorHandler(Fixtures.labels(Locale.ENGLISH)), new BotAuthErrorHandler(Fixtures.labels(Locale.ENGLISH))));
        errorHandlerFactory.init();

        telegramClient = Mockito.mock(TelegramClient.class);
        Mockito.when(telegramClient.execute(any(BotApiMethod.class)))
            .thenReturn(Fixtures.message(Fixtures.CHAT_ID, 999, "sent"));
    }

    @AfterEach
    void tearDown() {
        springContext.close();
    }

    private TelegramUpdateHandler handler(AuthInterceptor auth) {
        return handler(auth, List.of());
    }

    private TelegramUpdateHandler handlerWith(AuthInterceptor auth, List<UpdateHandler> updateHandlers,
                                              List<BotMembershipHandler> membershipHandlers) {
        var executor = new TelegramClientMessageExecutor(telegramClient, errorHandlerFactory);
        return new TelegramUpdateHandler(commandsFactory, auth, executor,
            List.of(), List.of(), List.of(), List.of(), List.of(),
            new HelpGuardDeniedHandler(commandsFactory.getHelpCommand()), null, List.of(), List.of(),
            new DeletionTimers(new ExecutorMessageSender(executor), Schedulers.parallel()),
            new CallbackAnswers(executor, Duration.ofSeconds(3), Schedulers.parallel()),
            updateHandlers, membershipHandlers);
    }

    /** Supports what {@code supported} accepts; records what it handles and replies {@code reply}. */
    private static UpdateHandler recording(Predicate<Update> supported, List<Update> handled, String reply, boolean authorized) {
        return new UpdateHandler() {
            @Override
            public boolean supports(Update update) {
                return supported.test(update);
            }

            @Override
            public Publisher<? extends PartialBotApiMethod<?>> handle(CommandContext context, Update update) {
                handled.add(update);
                return reply == null ? Mono.empty() : Mono.just(SendMessage.builder().chatId(Fixtures.CHAT_ID + "").text(reply).build());
            }

            @Override
            public boolean requiresAuthorization(Update update) {
                return authorized;
            }
        };
    }

    private static UpdateHandler handlerReturning(Predicate<Update> supported,
                                                  Function<Update, Publisher<? extends PartialBotApiMethod<?>>> reply) {
        return new UpdateHandler() {
            @Override
            public boolean supports(Update update) {
                return supported.test(update);
            }

            @Override
            public Publisher<? extends PartialBotApiMethod<?>> handle(CommandContext context, Update update) {
                return reply.apply(update);
            }
        };
    }

    /** Every AnswerCallbackQuery the Telegram client was asked to execute. */
    @SuppressWarnings("unchecked")
    private List<AnswerCallbackQuery> tapAnswers() throws Exception {
        var executed = ArgumentCaptor.forClass(BotApiMethod.class);
        verify(telegramClient, Mockito.atLeast(0)).execute(executed.capture());
        return executed.getAllValues().stream()
            .filter(AnswerCallbackQuery.class::isInstance)
            .map(AnswerCallbackQuery.class::cast)
            .toList();
    }

    private TelegramUpdateHandler handler(AuthInterceptor auth, List<DocumentHandler> documentHandlers) {
        return handler(auth, documentHandlers, List.of());
    }

    private TelegramUpdateHandler handler(AuthInterceptor auth, List<DocumentHandler> documentHandlers,
                                          List<TextHandler> textHandlers) {
        return handler(auth, documentHandlers, List.of(), textHandlers);
    }

    private TelegramUpdateHandler handler(AuthInterceptor auth, List<DocumentHandler> documentHandlers,
                                          List<ContactHandler> contactHandlers, List<TextHandler> textHandlers) {
        return handler(auth, documentHandlers, contactHandlers, textHandlers, List.of());
    }

    private TelegramUpdateHandler handler(AuthInterceptor auth, List<DocumentHandler> documentHandlers,
                                          List<ContactHandler> contactHandlers, List<TextHandler> textHandlers,
                                          List<PhotoHandler> photoHandlers) {
        return new TelegramUpdateHandler(
            commandsFactory, auth,
            new TelegramClientMessageExecutor(telegramClient, errorHandlerFactory),
            documentHandlers, contactHandlers, textHandlers, photoHandlers, List.of());
    }

    private TelegramUpdateHandler handlerAnsweringOn(Scheduler scheduler) {
        var executor = new TelegramClientMessageExecutor(telegramClient, errorHandlerFactory);
        return new TelegramUpdateHandler(commandsFactory, ALLOW, executor,
            List.of(), List.of(), List.of(), List.of(), List.of(),
            new HelpGuardDeniedHandler(commandsFactory.getHelpCommand()), null, List.of(), List.of(),
            new DeletionTimers(new ExecutorMessageSender(executor), Schedulers.parallel()),
            new CallbackAnswers(executor, Duration.ofSeconds(3), scheduler));
    }

    private TelegramUpdateHandler handlerFor(String botUsername) {
        return new TelegramUpdateHandler(
            commandsFactory, ALLOW,
            new TelegramClientMessageExecutor(telegramClient, errorHandlerFactory),
            List.of(), List.of(), List.of(), List.of(), List.of(),
            new HelpGuardDeniedHandler(commandsFactory.getHelpCommand()), botUsername);
    }

    private TelegramUpdateHandler handlerWithReplies(AuthInterceptor auth, List<TextHandler> textHandlers,
                                                     List<ReplyHandler> replyHandlers) {
        return new TelegramUpdateHandler(
            commandsFactory, auth,
            new TelegramClientMessageExecutor(telegramClient, errorHandlerFactory),
            List.of(), List.of(), textHandlers, List.of(), List.of(),
            new HelpGuardDeniedHandler(commandsFactory.getHelpCommand()), null, replyHandlers);
    }

    /** A tap on a real close button: the tapped message's keyboard holds it. */
    private static UpdateWrapper closeTap(int updateId, int messageId) {
        var update = Fixtures.callbackUpdate(updateId, Fixtures.CHAT_ID, messageId, DeletionTimers.CLOSE_DATA);
        var close = InlineKeyboardButton.builder().text("Close").callbackData(DeletionTimers.CLOSE_DATA).build();
        ((Message) update.getCallbackQuery().getMessage())
            .setReplyMarkup(InlineKeyboardMarkup.builder().keyboardRow(new InlineKeyboardRow(close)).build());
        return Fixtures.wrap(update);
    }

    @SuppressWarnings("unchecked")
    private List<BotApiMethod<?>> executed() throws Exception {
        ArgumentCaptor<BotApiMethod> calls = ArgumentCaptor.forClass(BotApiMethod.class);
        verify(telegramClient, Mockito.atLeast(0)).execute(calls.capture());
        return calls.getAllValues().stream().<BotApiMethod<?>>map(call -> call).toList();
    }

    private List<AnswerCallbackQuery> answers() throws Exception {
        return executed().stream()
            .filter(AnswerCallbackQuery.class::isInstance)
            .map(AnswerCallbackQuery.class::cast)
            .toList();
    }

    private List<Integer> deletedIds() throws Exception {
        return executed().stream()
            .filter(DeleteMessage.class::isInstance)
            .map(call -> ((DeleteMessage) call).getMessageId())
            .toList();
    }

    /** A command that prompts for a word, then the tap that answers it. */
    private static Flux<UpdateWrapper> promptThenAnswer() {
        return Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/echo?sentAfter")),
            Fixtures.wrap(Fixtures.callbackUpdate(2, Fixtures.CHAT_ID, 101, "hi")));
    }

    private static DeleteEphemeralMessage ephemeralDelete() {
        return DeleteEphemeralMessage.builder()
            .chatId(String.valueOf(Fixtures.CHAT_ID))
            .receiverUserId(8L)
            .ephemeralMessageId(9)
            .build();
    }

    private static SendMessage callbackOnlyReply() {
        return SendMessage.builder()
            .chatId(String.valueOf(Fixtures.CHAT_ID))
            .text("only you")
            .ephemeralMessageParameters(EphemeralMessageParameters.builder().callbackQueryId("cb-1").build())
            .build();
    }

    private static Flux<String> texts(Flux<PartialBotApiMethod<?>> sent) {
        return sent.filter(SendMessage.class::isInstance).map(message -> ((SendMessage) message).getText());
    }

    private static SendMessage say(CommandContext context, String text) {
        return SendMessage.builder().chatId(context.getChatId()).text(text).build();
    }

    private static Flux<UpdateWrapper> typed(String... texts) {
        var updates = new ArrayList<UpdateWrapper>();
        for (int i = 0; i < texts.length; i++) {
            updates.add(Fixtures.wrap(Fixtures.messageUpdate(i + 1, Fixtures.CHAT_ID, 100 + i, texts[i])));
        }
        return Flux.fromIterable(updates);
    }

    private static TextHandler echoText(AtomicReference<String> received) {
        return (context, text) -> {
            received.set(text);
            return Mono.just(SendMessage.builder().chatId(context.getChatId()).text("got: " + text).build());
        };
    }

    @DisplayName("command update completes and emits its SendMessage response")
    @Test
    void commandStartsFreshContext() {
        var handler = handler(ALLOW);
        var updates = Flux.just(Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy&book")));

        StepVerifier.create(handler.handleUpdates(updates))
            .assertNext(m -> {
                assertThat(m).isInstanceOf(SendMessage.class);
                assertThat(((SendMessage) m).getText()).isEqualTo("buy:book");
            })
            .verifyComplete();
    }

    @DisplayName("completed command executes its response against the client")
    @Test
    void completedCommandExecutesItsResponse() throws Exception {
        var handler = handler(ALLOW);
        var updates = Flux.just(Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy&book")));

        StepVerifier.create(handler.handleUpdates(updates)).expectNextCount(1).verifyComplete();

        var executed = ArgumentCaptor.forClass(BotApiMethod.class);
        verify(telegramClient, atLeastOnce()).execute(executed.capture());
        assertThat(executed.getAllValues())
            .anyMatch(m -> m instanceof SendMessage && "buy:book".equals(((SendMessage) m).getText()));
    }

    @DisplayName("a command returning the Message a send emits sends no error reply")
    @Test
    void aCommandReturningAMessageSendsNoErrorReply() {
        var handler = handler(ALLOW);
        var updates = Flux.just(Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/echo?sent")));

        StepVerifier.create(handler.handleUpdates(updates).filter(SendMessage.class::isInstance))
            .verifyComplete();
    }

    @DisplayName("a command returning a Message after a prompt still cleans the prompt up")
    @Test
    void aCommandReturningAMessageCleansUpItsPrompt() {
        var handler = handler(ALLOW);
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/echo?sentAfter")),
            Fixtures.wrap(Fixtures.callbackUpdate(2, Fixtures.CHAT_ID, 101, "hi")));

        StepVerifier.create(handler.handleUpdates(updates).collectList())
            .assertNext(sent -> {
                assertThat(sent).filteredOn(SendMessage.class::isInstance).hasSize(1);
                assertThat(sent).filteredOn(DeleteMessage.class::isInstance).isNotEmpty();
            })
            .verifyComplete();
    }

    @Test
    void anEphemeralMessageInAPrivateChatIsNeverDeletedAsMessageZero() throws Exception {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy")),
            Fixtures.wrap(Fixtures.privateEphemeralMessageUpdate(2, 7001, "book")));

        StepVerifier.create(handler(ALLOW).handleUpdates(updates).filter(SendMessage.class::isInstance)
                .map(sent -> ((SendMessage) sent).getText()))
            .expectNextMatches(text -> text.contains("product"))
            .expectNext("buy:book")
            .verifyComplete();

        assertThat(deletedIds()).contains(999).doesNotContain(0);
    }

    @DisplayName("a command opened from a card sees that card after a prompt, and the card is not deleted")
    @Test
    void aCommandOpenedFromACardSeesItAfterAPrompt() throws Exception {
        var handler = handler(ALLOW);
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.callbackUpdate(1, Fixtures.CHAT_ID, 100, "/echo?card")),
            Fixtures.wrap(Fixtures.callbackUpdate(2, Fixtures.CHAT_ID, 999, "hi")));

        StepVerifier.create(handler.handleUpdates(updates).filter(SendMessage.class::isInstance)
                .map(sent -> ((SendMessage) sent).getText()))
            .expectNextMatches(text -> text.contains("word"))
            .expectNext("card:100")
            .verifyComplete();

        assertThat(deletedIds()).contains(999).doesNotContain(100);
    }

    @DisplayName("a typed answer outside the options is asked again, and a tap on an option runs the command")
    @Test
    void aTypedAnswerOutsideTheOptionsIsAskedAgain() {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?size")),
            Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "xl")),
            Fixtures.wrap(Fixtures.callbackUpdate(3, Fixtures.CHAT_ID, 999, "s")));

        StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("size"))
            .expectNextMatches(text -> text.contains("choose one of the options"))
            .expectNext("size:s")
            .verifyComplete();
    }

    @DisplayName("parameters declared in another order than their placeholders are asked in the template's order")
    @Test
    void parametersAreAskedInTheTemplatesOrder() {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?name")),
            Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "Smith")),
            Fixtures.wrap(Fixtures.messageUpdate(3, Fixtures.CHAT_ID, 102, "Anna")));

        StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("'last'"))
            .expectNextMatches(text -> text.contains("'first'"))
            .expectNext("name:Anna/Smith")
            .verifyComplete();
    }

    @DisplayName("a skipped parameter declared in another order is followed by the next placeholder's")
    @Test
    void aSkippedParameterOfAnotherOrderIsFollowedByTheNextOne() {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?pack")),
            Fixtures.wrap(Fixtures.callbackUpdate(2, Fixtures.CHAT_ID, 999, CommandBuilder.create().skipAnswer(1).build())),
            Fixtures.wrap(Fixtures.messageUpdate(3, Fixtures.CHAT_ID, 101, "5")));

        StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("'label'"))
            .expectNextMatches(text -> text.contains("'weight'"))
            .expectNext("pack:-/5")
            .verifyComplete();
    }

    @DisplayName("an invalid answer to a parameter declared in another order is asked again for that parameter")
    @Test
    void anInvalidAnswerOfAnotherOrderIsAskedAgainForItsOwnParameter() {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?pack")),
            Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "tag")),
            Fixtures.wrap(Fixtures.messageUpdate(3, Fixtures.CHAT_ID, 102, "abc")),
            Fixtures.wrap(Fixtures.messageUpdate(4, Fixtures.CHAT_ID, 103, "5")));

        StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("'label'"))
            .expectNextMatches(text -> text.contains("'weight'"))
            .expectNextMatches(text -> text.contains("valid value for the field 'weight'"))
            .expectNext("pack:tag/5")
            .verifyComplete();
    }

    @DisplayName("a record's components are asked in turn and the record is built from the answers")
    @Test
    void aRecordsComponentsAreAskedInTurn() {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?deliver")),
            Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "Main")),
            Fixtures.wrap(Fixtures.messageUpdate(3, Fixtures.CHAT_ID, 102, "12")));

        StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("'street'"))
            .expectNextMatches(text -> text.contains("'house'"))
            .expectNext("deliver:Main/12")
            .verifyComplete();
    }

    @DisplayName("a component's answer that does not convert is asked again for that component")
    @Test
    void anUnconvertibleComponentIsAskedAgain() {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?deliver&Main")),
            Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "abc")),
            Fixtures.wrap(Fixtures.messageUpdate(3, Fixtures.CHAT_ID, 102, "12")));

        StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("'house'"))
            .expectNextMatches(text -> text.contains("Please enter a valid value for the field 'house'"))
            .expectNext("deliver:Main/12")
            .verifyComplete();
    }

    @DisplayName("a skipped optional component is null in the record")
    @Test
    void aSkippedOptionalComponentIsNull() {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?deliver&Main")),
            Fixtures.wrap(Fixtures.callbackUpdate(2, Fixtures.CHAT_ID, 999, CommandBuilder.create().skipAnswer(2).build())));

        StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("'house'"))
            .expectNext("deliver:Main/null")
            .verifyComplete();
    }

    @DisplayName("an answer outside the options in the opening command is asked again")
    @Test
    void anInvalidAnswerInTheOpeningCommandIsAskedAgain() {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?size&xl")),
            Fixtures.wrap(Fixtures.callbackUpdate(2, Fixtures.CHAT_ID, 999, "m")));

        StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("choose one of the options"))
            .expectNext("size:m")
            .verifyComplete();
    }

    @DisplayName("an edit during a conversation reaches its handler and is not read as the answer")
    @Test
    void anEditDoesNotTouchTheConversation() {
        var handled = new ArrayList<Update>();
        var edits = recording(Update::hasEditedMessage, handled, "edited", true);
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy")),
            Fixtures.wrap(Fixtures.editedMessageUpdate(2, Fixtures.CHAT_ID, 100, "/order?sell")),
            Fixtures.wrap(Fixtures.messageUpdate(3, Fixtures.CHAT_ID, 101, "book")));

        StepVerifier.create(texts(handlerWith(ALLOW, List.of(edits), List.of()).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("product"))
            .expectNext("edited")
            .expectNext("buy:book")
            .verifyComplete();
        assertThat(handled).extracting(Update::getUpdateId).containsExactly(2);
    }

    @DisplayName("an UpdateHandler that fails during a conversation leaves the conversation as it was")
    @Test
    void aFailingUpdateHandlerKeepsTheConversation() {
        var failing = handlerReturning(Update::hasEditedMessage, update -> Mono.error(new IllegalStateException("boom")));
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy")),
            Fixtures.wrap(Fixtures.editedMessageUpdate(2, Fixtures.CHAT_ID, 100, "/order?sell")),
            Fixtures.wrap(Fixtures.messageUpdate(3, Fixtures.CHAT_ID, 101, "book")));

        StepVerifier.create(texts(handlerWith(ALLOW, List.of(failing), List.of()).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("product"))
            .expectNext("buy:book")
            .verifyComplete();
    }

    @DisplayName("a callback-only reply a handler returns is sent through executeWithResult")
    @Test
    void aCallbackOnlyReplyAHandlerReturnsIsSent() throws Exception {
        var reply = callbackOnlyReply();
        Mockito.when(telegramClient.executeWithResult(any(CallbackReplyMethod.class)))
            .thenReturn(SendMessageResult.callbackSuccess());
        var replying = handlerReturning(Update::hasEditedMessage, update -> Mono.just(reply));
        var updates = Flux.just(Fixtures.wrap(Fixtures.editedMessageUpdate(1, Fixtures.CHAT_ID, 100, "x")));

        StepVerifier.create(handlerWith(ALLOW, List.of(replying), List.of()).handleUpdates(updates))
            .thenConsumeWhile(sent -> true)
            .verifyComplete();

        verify(telegramClient).executeWithResult(reply);
    }

    @DisplayName("a callback-only reply Telegram refuses is logged, and the chat goes on")
    @Test
    void aFailingCallbackOnlyReplyIsLoggedAndTheChatGoesOn() throws Exception {
        Mockito.when(telegramClient.executeWithResult(any(CallbackReplyMethod.class)))
            .thenThrow(new TelegramApiException("refused"));
        var replying = handlerReturning(Update::hasEditedMessage, update -> Mono.just(callbackOnlyReply()));
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.editedMessageUpdate(1, Fixtures.CHAT_ID, 100, "x")),
            Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "/order?buy")));

        StepVerifier.create(texts(handlerWith(ALLOW, List.of(replying), List.of()).handleUpdates(updates)))
            .expectNext("only you")
            .expectNextMatches(text -> text.contains("product"))
            .verifyComplete();
    }

    @DisplayName("an UpdateHandler that throws while building its reply is a command error, as other handlers' are")
    @Test
    void aThrowingHandleIsACommandError() {
        UpdateHandler throwing = new UpdateHandler() {
            @Override
            public boolean supports(Update update) {
                return update.hasMessage() && update.getMessage().hasLocation();
            }

            @Override
            public Publisher<? extends PartialBotApiMethod<?>> handle(CommandContext context, Update update) {
                throw new IllegalStateException("boom");
            }

            @Override
            public boolean requiresAuthorization(Update update) {
                return false;
            }
        };

        StepVerifier.create(handlerWith(ALLOW, List.of(throwing), List.of())
                .handleUpdates(Flux.just(Fixtures.wrap(Fixtures.locationUpdate(1, Fixtures.CHAT_ID, 100)))))
            .expectError(BotCommandException.class)
            .verify();
    }

    @DisplayName("a handler whose supports throws is skipped: the update is not wanted, a sticker still gets /help")
    @Test
    void aThrowingSupportsIsSkipped() {
        UpdateHandler broken = handlerReturning(update -> update.getEditedMessage().hasText(), update -> Mono.empty());
        var handler = handlerWith(ALLOW, List.of(broken), List.of());

        assertThat(handler.wants(Fixtures.inlineQueryUpdate(1, "milk"))).isFalse();
        StepVerifier.create(texts(handler.handleUpdates(Flux.just(Fixtures.wrap(Fixtures.locationUpdate(2, Fixtures.CHAT_ID, 100))))))
            .expectNextMatches(text -> text.contains("Help"))
            .verifyComplete();
    }

    @DisplayName("an edit nobody handles leaves the conversation as it was")
    @Test
    void anUnwantedEditIsIgnored() {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy")),
            Fixtures.wrap(Fixtures.editedMessageUpdate(2, Fixtures.CHAT_ID, 100, "/order?sell")),
            Fixtures.wrap(Fixtures.messageUpdate(3, Fixtures.CHAT_ID, 101, "book")));

        StepVerifier.create(texts(handlerWith(ALLOW, List.of(), List.of()).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("product"))
            .expectNext("buy:book")
            .verifyComplete();
    }

    @DisplayName("a message with no text reaches an UpdateHandler before /help, and /help without one")
    @Test
    void aLocationReachesAnUpdateHandlerBeforeHelp() {
        var handled = new ArrayList<Update>();
        var locations = recording(update -> update.hasMessage() && update.getMessage().hasLocation(), handled, "located", true);
        var location = Flux.just(Fixtures.wrap(Fixtures.locationUpdate(1, Fixtures.CHAT_ID, 100)));

        StepVerifier.create(texts(handlerWith(ALLOW, List.of(locations), List.of()).handleUpdates(location)))
            .expectNext("located")
            .verifyComplete();
        StepVerifier.create(texts(handlerWith(ALLOW, List.of(), List.of())
                .handleUpdates(Flux.just(Fixtures.wrap(Fixtures.locationUpdate(1, Fixtures.CHAT_ID, 100))))))
            .expectNextMatches(text -> text.contains("Help"))
            .verifyComplete();
    }

    @DisplayName("a message an UpdateHandler takes from a refused sender gets the unauthorized reply, as a document does")
    @Test
    void aRefusedLocationGetsTheUnauthorizedReply() {
        var locations = recording(update -> update.hasMessage() && update.getMessage().hasLocation(), new ArrayList<>(), "located", true);

        StepVerifier.create(handlerWith(DENY, List.of(locations), List.of())
                .handleUpdates(Flux.just(Fixtures.wrap(Fixtures.locationUpdate(1, Fixtures.CHAT_ID, 100)))))
            .expectErrorMessage("User tester is unauthorized to use bot.")
            .verify();
    }

    @DisplayName("a reaction from a refused sender is dropped with no reply")
    @Test
    void aRefusedReactionIsDroppedSilently() {
        var handled = new ArrayList<Update>();
        var reactions = recording(Update::hasMessageReaction, handled, "reacted", true);

        StepVerifier.create(handlerWith(DENY, List.of(reactions), List.of())
                .handleUpdates(Flux.just(Fixtures.wrap(Fixtures.reactionUpdate(1, Fixtures.CHAT_ID, 100)))))
            .verifyComplete();
        assertThat(handled).isEmpty();
    }

    @DisplayName("a handler that does not require authorization serves a stranger")
    @Test
    void aHandlerCanServeStrangers() {
        var joins = recording(Update::hasChatJoinRequest, new ArrayList<>(), "welcome", false);

        StepVerifier.create(texts(handlerWith(DENY, List.of(joins), List.of())
                .handleUpdates(Flux.just(Fixtures.wrap(Fixtures.joinRequestUpdate(1, Fixtures.CHAT_ID))))))
            .expectNext("welcome")
            .verifyComplete();
    }

    @DisplayName("every BotMembershipHandler learns that the bot was blocked, with no AuthInterceptor")
    @Test
    void membershipGoesToEveryMembershipHandler() {
        var changes = new ArrayList<String>();
        BotMembershipHandler first = (context, change) -> Mono.fromRunnable(() -> changes.add("first:" + change.change()));
        BotMembershipHandler second = (context, change) -> Mono.fromRunnable(() -> changes.add("second:" + change.change()));
        var blocked = Fixtures.myChatMemberUpdate(1, Fixtures.CHAT_ID, "private", "member", "kicked");

        StepVerifier.create(handlerWith(DENY, List.of(), List.of(first, second)).handleUpdates(Flux.just(Fixtures.wrap(blocked))))
            .verifyComplete();
        assertThat(changes).containsExactly("first:BLOCKED", "second:BLOCKED");
    }

    @DisplayName("with no BotMembershipHandler, a membership change goes to an UpdateHandler that supports it")
    @Test
    void membershipFallsBackToUpdateHandlers() {
        var handled = new ArrayList<Update>();
        var members = recording(Update::hasMyChatMember, handled, null, true);
        var blocked = Fixtures.myChatMemberUpdate(1, Fixtures.CHAT_ID, "private", "member", "kicked");

        StepVerifier.create(handlerWith(ALLOW, List.of(members), List.of()).handleUpdates(Flux.just(Fixtures.wrap(blocked))))
            .verifyComplete();
        assertThat(handled).hasSize(1);
    }

    @DisplayName("an update is wanted when the starter handles its kind or a handler takes it")
    @Test
    void wantsOnlyWhatAHandlerTakes() {
        var edit = Fixtures.editedMessageUpdate(1, Fixtures.CHAT_ID, 100, "x");
        var membership = Fixtures.myChatMemberUpdate(2, Fixtures.CHAT_ID, "private", "member", "kicked");
        var bare = handlerWith(ALLOW, List.of(), List.of());
        var editing = handlerWith(ALLOW, List.of(recording(Update::hasEditedMessage, new ArrayList<>(), null, true)), List.of());
        BotMembershipHandler membershipHandler = (context, change) -> Mono.empty();

        assertThat(bare.wants(Fixtures.messageUpdate(3, Fixtures.CHAT_ID, 100, "hi"))).isTrue();
        assertThat(bare.wants(Fixtures.callbackUpdate(4, Fixtures.CHAT_ID, 100, "/x"))).isTrue();
        assertThat(bare.wants(edit)).isFalse();
        assertThat(editing.wants(edit)).isTrue();
        assertThat(bare.wants(membership)).isFalse();
        assertThat(handlerWith(ALLOW, List.of(), List.of(membershipHandler)).wants(membership)).isTrue();
    }

    @DisplayName("an inline query reaches its handler on the free path, and its answer is sent")
    @Test
    void anInlineQueryReachesItsHandler() throws Exception {
        UpdateHandler inline = handlerReturning(Update::hasInlineQuery,
            update -> Mono.just(AnswerInlineQuery.builder().inlineQueryId(update.getInlineQuery().getId()).results(List.of()).build()));

        StepVerifier.create(handlerWith(ALLOW, List.of(inline), List.of()).handleFree(Fixtures.wrap(Fixtures.inlineQueryUpdate(1, "milk"))))
            .expectNextMatches(AnswerInlineQuery.class::isInstance)
            .verifyComplete();
        verify(telegramClient).execute(any(AnswerInlineQuery.class));
    }

    @DisplayName("a tap on an inline message is answered once handled, like a chat's tap")
    @Test
    void anInlineTapIsAnsweredAutomatically() throws Exception {
        UpdateHandler taps = handlerReturning(Update::hasCallbackQuery, update -> Mono.empty());

        StepVerifier.create(handlerWith(ALLOW, List.of(taps), List.of()).handleFree(Fixtures.wrap(Fixtures.inlineTapUpdate(1, "inline-1", "x"))))
            .verifyComplete();

        assertThat(tapAnswers()).singleElement().satisfies(answer -> {
            assertThat(answer.getCallbackQueryId()).isEqualTo("cb-1");
            assertThat(answer.getText()).isNull();
        });
    }

    @DisplayName("a handler's own answer to an inline tap claims it: the tap is answered once")
    @Test
    void anInlineTapsOwnAnswerClaimsIt() throws Exception {
        UpdateHandler taps = handlerReturning(Update::hasCallbackQuery,
            update -> Mono.just(AnswerCallbackQuery.builder().callbackQueryId(update.getCallbackQuery().getId()).text("ok").build()));

        StepVerifier.create(handlerWith(ALLOW, List.of(taps), List.of()).handleFree(Fixtures.wrap(Fixtures.inlineTapUpdate(1, "inline-1", "x"))))
            .expectNextCount(1)
            .verifyComplete();

        assertThat(tapAnswers()).singleElement().satisfies(answer -> assertThat(answer.getText()).isEqualTo("ok"));
    }

    @DisplayName("an inline tap whose handler fails is still answered, so its spinner stops")
    @Test
    void aFailedInlineTapIsStillAnswered() throws Exception {
        UpdateHandler taps = handlerReturning(Update::hasCallbackQuery, update -> Mono.error(new IllegalStateException("boom")));

        StepVerifier.create(handlerWith(ALLOW, List.of(taps), List.of()).handleFree(Fixtures.wrap(Fixtures.inlineTapUpdate(1, "inline-1", "x"))))
            .expectError()
            .verify();

        assertThat(tapAnswers()).singleElement().satisfies(answer -> assertThat(answer.getCallbackQueryId()).isEqualTo("cb-1"));
    }

    @DisplayName("an inline query from a refused sender is dropped with no reply")
    @Test
    void aRefusedInlineQueryIsDropped() throws Exception {
        var handled = new ArrayList<Update>();
        var inline = recording(Update::hasInlineQuery, handled, "answered", true);

        StepVerifier.create(handlerWith(DENY, List.of(inline), List.of()).handleFree(Fixtures.wrap(Fixtures.inlineQueryUpdate(1, "milk"))))
            .verifyComplete();
        assertThat(handled).isEmpty();
    }

    @DisplayName("a typed answer that does not convert to its parameter's type is asked again with a hint")
    @Test
    void aTypedAnswerThatDoesNotConvertIsAskedAgain() {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?qty")),
            Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "abc")),
            Fixtures.wrap(Fixtures.messageUpdate(3, Fixtures.CHAT_ID, 102, "5")));

        StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("count"))
            .expectNextMatches(text -> text.contains("Please enter a valid value") && text.contains("count"))
            .expectNext("qty:5")
            .verifyComplete();
    }

    @DisplayName("a tapped answer that does not convert is a warning with its cause: the button's value is the bot's own")
    @Test
    void aTappedAnswerThatDoesNotConvertIsAWarning(CapturedOutput output) {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?qty")),
            Fixtures.wrap(Fixtures.callbackUpdate(2, Fixtures.CHAT_ID, 999, "abc")));

        texts(handler(ALLOW).handleUpdates(updates)).collectList().block();

        assertThat(output).contains("WARN").contains("not a valid `java.lang.Long` value");
    }

    @DisplayName("a typed answer that does not convert is the person's typo, not a warning")
    @Test
    void aTypedAnswerThatDoesNotConvertIsNoWarning(CapturedOutput output) {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?qty")),
            Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "abc")));

        texts(handler(ALLOW).handleUpdates(updates)).collectList().block();

        assertThat(output).doesNotContain("not a valid `java.lang.Long` value");
    }

    @DisplayName("an answer in the opening command that does not convert is asked again")
    @Test
    void anOpeningAnswerThatDoesNotConvertIsAskedAgain() {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?schedule&2026-13-45")),
            Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "2026-06-02")));

        StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("Please enter a valid value"))
            .expectNext("date:2026-06-02")
            .verifyComplete();
    }

    @DisplayName("the null marker on a required parameter is still a missing answer, not an invalid one")
    @Test
    void theNullMarkerStaysMissing() {
        var updates = Flux.just(Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?qty&null")));

        StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("Please provide the field") && !text.contains("valid value"))
            .verifyComplete();
    }

    @DisplayName("any answer converts to a String, so a string parameter is never asked again")
    @Test
    void aStringAnswerIsNeverInvalid() {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy")),
            Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "!!!")));

        StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("product"))
            .expectNext("buy:!!!")
            .verifyComplete();
    }

    @DisplayName("a wrong enum constant is asked again instead of failing the command")
    @Test
    void aWrongEnumConstantIsAskedAgain() {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?color&PURPLE")),
            Fixtures.wrap(Fixtures.callbackUpdate(2, Fixtures.CHAT_ID, 999, "GREEN")));

        StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("choose one of the options"))
            .expectNext("color:GREEN")
            .verifyComplete();
    }

    @DisplayName("an answer to a provider's parameter is checked against the provider's options")
    @Test
    void aProviderRestrictedAnswerIsCheckedAgainstTheProvider() {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?plan&p9")),
            Fixtures.wrap(Fixtures.callbackUpdate(2, Fixtures.CHAT_ID, 999, "p2")));

        StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("choose one of the options"))
            .expectNext("plan:p2")
            .verifyComplete();
    }

    @DisplayName("an enum whose constants Jackson names differently accepts those names")
    @Test
    void anEnumWithJsonPropertyAcceptsItsJsonValue() {
        var updates = Flux.just(Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?tone&warm")));

        StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
            .expectNext("tone:WARM")
            .verifyComplete();
    }

    @DisplayName("the null marker is not an answer to a required parameter that accepts only options")
    @Test
    void aNullMarkerForARequiredChoiceIsAskedAgain() {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?size")),
            Fixtures.wrap(Fixtures.callbackUpdate(2, Fixtures.CHAT_ID, 999, "null")),
            Fixtures.wrap(Fixtures.callbackUpdate(3, Fixtures.CHAT_ID, 999, "s")));

        StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("size"))
            .expectNextMatches(text -> text.contains("choose one of the options"))
            .expectNext("size:s")
            .verifyComplete();
    }

    @DisplayName("a provider that fails reaches the command's error handling with the conversation")
    @Test
    void aFailingProviderFailsAsACommandError() {
        var updates = Flux.just(Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?broken")));

        StepVerifier.create(handler(ALLOW).handleUpdates(updates))
            .expectErrorMatches(error -> error instanceof BotCommandException command
                && command.getContext() != null && error.getCause() instanceof IllegalStateException)
            .verify();
    }

    @DisplayName("a provider with no options leaves the parameter unanswerable: no buttons, every answer asked again")
    @Test
    void anEmptyProviderRejectsEveryAnswer() {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?empty")),
            Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "anything")));

        StepVerifier.create(handler(ALLOW).handleUpdates(updates).filter(SendMessage.class::isInstance).cast(SendMessage.class))
            .assertNext(prompt -> assertThat(prompt.getReplyMarkup()).isNull())
            .assertNext(prompt -> assertThat(prompt.getText()).contains("choose one of the options"))
            .verifyComplete();
    }

    @DisplayName("options without onlyOptions still accept free text")
    @Test
    void plainOptionsStillAcceptFreeText() {
        var updates = Flux.just(Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?tip&7")));

        StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
            .expectNext("tip:7")
            .verifyComplete();
    }

    @DisplayName("a skipped optional parameter that accepts only options is not rejected")
    @Test
    void aSkippedOptionalRestrictedParameterIsNotRejected() {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?gift")),
            Fixtures.wrap(Fixtures.callbackUpdate(2, Fixtures.CHAT_ID, 999, CommandBuilder.create().skipAnswer(1).build())));

        StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("wrap"))
            .expectNext("gift:null")
            .verifyComplete();
    }

    @DisplayName("a tap is answered once, after its dispatch")
    @Test
    void aTapIsAnsweredAfterItsDispatch() throws Exception {
        var updates = Flux.just(Fixtures.wrap(Fixtures.callbackUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy&book")));

        StepVerifier.create(handler(ALLOW).handleUpdates(updates)).expectNextCount(1).verifyComplete();

        assertThat(answers()).singleElement().satisfies(answer -> assertThat(answer.getCallbackQueryId()).isEqualTo("cb-1"));
        assertThat(executed().getLast()).isInstanceOf(AnswerCallbackQuery.class);
    }

    @DisplayName("a typed command owes no answer")
    @Test
    void aTypedCommandIsNotAnswered() throws Exception {
        var updates = Flux.just(Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy&book")));

        StepVerifier.create(handler(ALLOW).handleUpdates(updates)).expectNextCount(1).verifyComplete();

        assertThat(answers()).isEmpty();
    }

    @DisplayName("a close tap is answered")
    @Test
    void aCloseTapIsAnswered() throws Exception {
        StepVerifier.create(handler(ALLOW).handleUpdates(Flux.just(closeTap(1, 300)))).verifyComplete();

        // the close's delete runs on another thread, and the tap is answered there once the stream completed
        verify(telegramClient, timeout(2000)).execute(any(AnswerCallbackQuery.class));
    }

    @DisplayName("a tap whose dispatch fails is still answered, and the error goes on")
    @Test
    void aTapThatFailsIsStillAnswered() throws Exception {
        var updates = Flux.just(Fixtures.wrap(Fixtures.callbackUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy&book")));

        StepVerifier.create(handler(DENY).handleUpdates(updates)).expectError(BotAuthException.class).verify();

        assertThat(answers()).hasSize(1);
    }

    @DisplayName("a command that answers the tap itself is not answered again")
    @Test
    void aCommandThatAnswersTheTapIsNotAnsweredAgain() throws Exception {
        var updates = Flux.just(Fixtures.wrap(Fixtures.callbackUpdate(1, Fixtures.CHAT_ID, 100, "/echo?toast")));

        StepVerifier.create(handler(ALLOW).handleUpdates(updates)).expectNextCount(1).verifyComplete();

        assertThat(answers()).singleElement().satisfies(answer -> assertThat(answer.getText()).isEqualTo("Saved"));
    }

    @DisplayName("a tap waiting behind a slow dispatch is answered at its deadline from arrival")
    @Test
    void aTapWaitingBehindASlowDispatchIsAnsweredAtItsDeadline() throws Exception {
        var scheduler = VirtualTimeScheduler.create();
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.callbackUpdate(1, Fixtures.CHAT_ID, 100, "/echo?hang")),
            Fixtures.wrap(Fixtures.callbackUpdate(2, Fixtures.CHAT_ID, 101, "/order?buy&book")));

        var subscription = handlerAnsweringOn(scheduler).handleUpdates(updates).subscribe();
        scheduler.advanceTimeBy(Duration.ofSeconds(3));
        subscription.dispose();

        assertThat(answers()).extracting(AnswerCallbackQuery::getCallbackQueryId).containsExactlyInAnyOrder("cb-1", "cb-2");
    }

    @DisplayName("a tap dropped behind an update that closes the chat's stream is still answered at its deadline")
    @Test
    void aTapDroppedBehindAClosingUpdateIsAnsweredAtItsDeadline() throws Exception {
        var scheduler = VirtualTimeScheduler.getOrSet();
        try {
            var updates = Flux.just(
                Fixtures.wrap(Fixtures.callbackUpdate(1, Fixtures.CHAT_ID, 100, "/echo?later")),
                Fixtures.wrap(Fixtures.callbackUpdate(2, Fixtures.CHAT_ID, 101, "/order?buy&milk")));

            handlerAnsweringOn(scheduler).handleUpdates(updates).subscribe();
            scheduler.advanceTimeBy(Duration.ofSeconds(3));
        } finally {
            VirtualTimeScheduler.reset();
        }

        assertThat(answers()).extracting(AnswerCallbackQuery::getCallbackQueryId).containsExactly("cb-1", "cb-2");
    }

    @DisplayName("a command that answers a later tap of its conversation answers that tap, once")
    @Test
    void aToastFromALaterTapAnswersThatTap() throws Exception {
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.callbackUpdate(1, Fixtures.CHAT_ID, 100, "/echo?toastAfter")),
            Fixtures.wrap(Fixtures.callbackUpdate(2, Fixtures.CHAT_ID, 999, "hi")));

        StepVerifier.create(handler(ALLOW).handleUpdates(updates)).thenConsumeWhile(sent -> true).verifyComplete();

        assertThat(answers()).extracting(AnswerCallbackQuery::getCallbackQueryId, AnswerCallbackQuery::getText)
            .containsExactly(tuple("cb-1", null), tuple("cb-2", "Saved hi"));
    }

    @DisplayName("with late answers off, a command's answer that comes after the deadline answered the tap is not sent")
    @Test
    void aCommandsLateAnswerIsNotSentWhenLateAnswersAreOff(CapturedOutput output) throws Exception {
        var scheduler = VirtualTimeScheduler.getOrSet();
        try {
            var executor = new TelegramClientMessageExecutor(telegramClient, errorHandlerFactory);
            var handler = new TelegramUpdateHandler(commandsFactory, ALLOW, executor,
                List.of(), List.of(), List.of(), List.of(), List.of(),
                new HelpGuardDeniedHandler(commandsFactory.getHelpCommand()), null, List.of(), List.of(),
                new DeletionTimers(new ExecutorMessageSender(executor), Schedulers.parallel()),
                new CallbackAnswers(executor, Duration.ofSeconds(1), Duration.ZERO, scheduler));
            var updates = Flux.just(Fixtures.wrap(Fixtures.callbackUpdate(1, Fixtures.CHAT_ID, 100, "/echo?toastLater")));

            handler.handleUpdates(updates).subscribe();
            scheduler.advanceTimeBy(Duration.ofSeconds(3));
        } finally {
            VirtualTimeScheduler.reset();
        }

        assertThat(answers()).singleElement().satisfies(answer -> assertThat(answer.getText()).isNull());
        assertThat(output.getAll().lines())
            .anyMatch(line -> line.contains("WARN") && line.contains("callback-answer-timeout"));
    }

    @DisplayName("a handler built with an old constructor does not warn about executeOrThrow")
    @Test
    void theOldConstructorLogsNoExecuteOrThrowWarning(CapturedOutput output) {
        MessageExecutor executor = new MessageExecutor() {
            @Override
            public <T extends Serializable> T execute(PartialBotApiMethod<T> message) {
                return null;
            }
        };

        new TelegramUpdateHandler(commandsFactory, ALLOW, executor, List.of(), List.of(), List.of(), List.of(), List.of());

        assertThat(output).doesNotContain("does not override executeOrThrow");
    }

    @DisplayName("a close tap during a command deletes the tapped message and keeps the conversation")
    @Test
    void aCloseTapDuringACommandKeepsTheConversation() throws Exception {
        var handler = handler(ALLOW);
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy")),
            closeTap(2, 300),
            Fixtures.wrap(Fixtures.callbackUpdate(3, Fixtures.CHAT_ID, 101, "book")));

        StepVerifier.create(handler.handleUpdates(updates).filter(SendMessage.class::isInstance)
                .map(method -> ((SendMessage) method).getText()))
            .expectNextMatches(text -> text.contains("product"))
            .expectNext("buy:book")
            .verifyComplete();

        assertThat(deletedIds()).contains(300);
    }

    @DisplayName("a close tap outside a command deletes the tapped message and does nothing else")
    @Test
    void aCloseTapOutsideACommandDoesNothingElse() throws Exception {
        var handler = handler(ALLOW);

        StepVerifier.create(handler.handleUpdates(Flux.just(closeTap(1, 300)))).verifyComplete();

        assertThat(deletedIds()).containsExactly(300);
        assertThat(executed()).noneMatch(SendMessage.class::isInstance);
    }

    @DisplayName("a close tap needs no authorization")
    @Test
    void aCloseTapNeedsNoAuthorization() throws Exception {
        var handler = handler(DENY);

        StepVerifier.create(handler.handleUpdates(Flux.just(closeTap(1, 300)))).verifyComplete();

        assertThat(deletedIds()).containsExactly(300);
        assertThat(executed()).noneMatch(SendMessage.class::isInstance);
    }

    @DisplayName("a close tap cancels a pending delete of its message")
    @Test
    void aCloseTapCancelsAPendingDelete() {
        var executor = new TelegramClientMessageExecutor(telegramClient, errorHandlerFactory);
        var timers = new DeletionTimers(new ExecutorMessageSender(executor), VirtualTimeScheduler.create());
        timers.schedule(MessageRef.chat(String.valueOf(Fixtures.CHAT_ID), 300), Duration.ofMinutes(5));
        var handler = new TelegramUpdateHandler(commandsFactory, ALLOW, executor,
            List.of(), List.of(), List.of(), List.of(), List.of(),
            new HelpGuardDeniedHandler(commandsFactory.getHelpCommand()), null, List.of(), List.of(), timers);

        StepVerifier.create(handler.handleUpdates(Flux.just(closeTap(1, 300)))).verifyComplete();

        assertThat(timers.pendingCount()).isZero();
    }

    @DisplayName("a close request on a message without a close button deletes nothing")
    @Test
    void aCloseRequestOnAMessageWithoutACloseButtonDeletesNothing() throws Exception {
        var handler = handler(ALLOW);
        var forged = Fixtures.wrap(Fixtures.callbackUpdate(1, Fixtures.CHAT_ID, 300, DeletionTimers.CLOSE_DATA));

        StepVerifier.create(handler.handleUpdates(Flux.just(forged))).verifyComplete();

        assertThat(deletedIds()).isEmpty();
        assertThat(executed()).noneMatch(SendMessage.class::isInstance);
    }

    @DisplayName("a close tap on an ephemeral message deletes it with DeleteEphemeralMessage")
    @Test
    void aCloseTapOnAnEphemeralMessageDeletesItWithDeleteEphemeralMessage() throws Exception {
        var update = Fixtures.ephemeralTapUpdate(1, Fixtures.CHAT_ID, 9, Fixtures.user(8L, "member"),
            DeletionTimers.CLOSE_DATA);
        var close = InlineKeyboardButton.builder().text("Close").callbackData(DeletionTimers.CLOSE_DATA).build();
        ((Message) update.getCallbackQuery().getMessage())
            .setReplyMarkup(InlineKeyboardMarkup.builder().keyboardRow(new InlineKeyboardRow(close)).build());

        StepVerifier.create(handler(ALLOW).handleUpdates(Flux.just(Fixtures.wrap(update)))).verifyComplete();

        assertThat(executed()).filteredOn(DeleteEphemeralMessage.class::isInstance).singleElement()
            .usingRecursiveComparison().isEqualTo(ephemeralDelete());
        assertThat(deletedIds()).isEmpty();
    }

    @DisplayName("an ephemeral prompt is deleted with its own method once the command completes")
    @Test
    void anEphemeralPromptIsDeletedWithItsOwnMethodOnceTheCommandCompletes() throws Exception {
        Mockito.when(telegramClient.execute(any(BotApiMethod.class)))
            .thenReturn(Fixtures.ephemeralMessage(Fixtures.CHAT_ID, 9, Fixtures.user(8L, "member")));

        StepVerifier.create(handler(ALLOW).handleUpdates(promptThenAnswer())).thenConsumeWhile(sent -> true)
            .verifyComplete();

        assertThat(executed()).filteredOn(DeleteEphemeralMessage.class::isInstance).singleElement()
            .usingRecursiveComparison().isEqualTo(ephemeralDelete());
        assertThat(deletedIds()).containsExactly(101);
    }

    @DisplayName("a prompt whose ref is refused is skipped in the clean-up, and the rest is deleted")
    @Test
    void aPromptWhoseRefIsRefusedIsSkippedInTheCleanUp() throws Exception {
        Mockito.when(telegramClient.execute(any(BotApiMethod.class)))
            .thenReturn(Fixtures.ephemeralMessage(Fixtures.CHAT_ID, 9, null));

        StepVerifier.create(handler(ALLOW).handleUpdates(promptThenAnswer())).thenConsumeWhile(sent -> true)
            .verifyComplete();

        assertThat(deletedIds()).containsExactly(101);
        assertThat(executed()).noneMatch(DeleteEphemeralMessage.class::isInstance);
    }

    @DisplayName("a close tap on an inaccessible message still deletes it")
    @Test
    void aCloseTapOnAnInaccessibleMessageStillDeletesIt() throws Exception {
        var handler = handler(ALLOW);
        var update = Fixtures.callbackUpdate(1, Fixtures.CHAT_ID, 300, DeletionTimers.CLOSE_DATA);
        update.getCallbackQuery().setMessage(InaccessibleMessage.builder()
            .chat(Chat.builder().id(Fixtures.CHAT_ID).type("private").build())
            .messageId(300)
            .date(0)
            .build());

        StepVerifier.create(handler.handleUpdates(Flux.just(Fixtures.wrap(update)))).verifyComplete();

        assertThat(deletedIds()).containsExactly(300);
    }

    @DisplayName("non-command answer appends to the in-progress context and completes it")
    @Test
    void nonCommandAppendsToContext() {
        var handler = handler(ALLOW);
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy")),
            Fixtures.wrap(Fixtures.callbackUpdate(2, Fixtures.CHAT_ID, 101, "book")));

        StepVerifier.create(handler.handleUpdates(updates).filter(m -> m instanceof SendMessage)
                .map(m -> ((SendMessage) m).getText()))
            .expectNextMatches(text -> text.contains("product"))
            .expectNext("buy:book")
            .verifyComplete();
    }

    @DisplayName("I1: CommandContext.getAnswers() inside the command method has no duplicate for the just-arrived answer")
    @Test
    void commandContextAnswersAreNotDuplicated() {
        var handler = handler(ALLOW);
        var order = springContext.getBean(OrderCommand.class);
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy")),
            Fixtures.wrap(Fixtures.callbackUpdate(2, Fixtures.CHAT_ID, 101, "book")));

        StepVerifier.create(handler.handleUpdates(updates).filter(m -> m instanceof SendMessage)
                .map(m -> ((SendMessage) m).getText()))
            .expectNextMatches(text -> text.contains("product"))
            .expectNext("buy:book")
            .verifyComplete();

        assertThat(order.capturedContextAnswers()).containsExactly("buy", "book");
    }

    @DisplayName("per-chat updates process in arrival order under concatMap")
    @Test
    void perChatOrderingIsPreserved() {
        var handler = handler(ALLOW);
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy")),
            Fixtures.wrap(Fixtures.callbackUpdate(2, Fixtures.CHAT_ID, 101, "book")));

        StepVerifier.create(handler.handleUpdates(updates)
                .filter(m -> m instanceof SendMessage)
                .map(m -> ((SendMessage) m).getText()))
            .expectNextMatches(text -> text.contains("product"))
            .expectNext("buy:book")
            .verifyComplete();
    }

    @DisplayName("empty context routes to HelpCommand")
    @Test
    void emptyContextUsesHelp() {
        var handler = handler(ALLOW);
        var updates = Flux.just(Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "book")));

        StepVerifier.create(handler.handleUpdates(updates))
            .assertNext(m -> {
                assertThat(m).isInstanceOf(SendMessage.class);
                assertThat(((SendMessage) m).getText()).contains("Help");
            })
            .verifyComplete();
    }

    @DisplayName("auth rejection with a missing user surfaces BotAuthException, not NPE")
    @Test
    void authRejectWithMissingUserDoesNotNpe() {
        var handler = handler(DENY);
        var update = new org.telegram.telegrambots.meta.api.objects.Update();
        update.setUpdateId(1);
        update.setMessage(org.telegram.telegrambots.meta.api.objects.message.Message.builder()
            .messageId(100)
            .chat(org.telegram.telegrambots.meta.api.objects.chat.Chat.builder().id(Fixtures.CHAT_ID).type("private").build())
            .text("/order?buy&book")
            .build()); // no .from(...)
        var updates = Flux.just(Fixtures.wrap(update));

        StepVerifier.create(handler.handleUpdates(updates))
            .expectError(BotAuthException.class)
            .verify();
    }

    @DisplayName("refreshContext rebuilds the context from the original command")
    @Test
    void refreshContextRebuild() {
        var handler = handler(ALLOW);
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy")),
            Fixtures.wrap(Fixtures.callbackUpdate(2, Fixtures.CHAT_ID, 101, "book#refreshContext")));

        StepVerifier.create(handler.handleUpdates(updates)
                .filter(m -> m instanceof SendMessage)
                .map(m -> ((SendMessage) m).getText()))
            .expectNextMatches(text -> text.contains("product"))
            .expectNext("buy:book")
            .verifyComplete();
    }

    @DisplayName("a refreshed command still deletes the prompts and answers from before the refresh")
    @Test
    void aRefreshedCommandDeletesWhatCameBeforeTheRefresh() throws Exception {
        var ids = new AtomicInteger(1000);
        Mockito.when(telegramClient.execute(any(BotApiMethod.class))).thenAnswer(call -> call.getArgument(0) instanceof SendMessage
            ? Fixtures.message(Fixtures.CHAT_ID, ids.incrementAndGet(), "sent")
            : Boolean.TRUE);
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?note")),
            Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "first")),
            Fixtures.wrap(Fixtures.callbackUpdate(3, Fixtures.CHAT_ID, 1002, CommandBuilder.create().refreshContext().build())),
            Fixtures.wrap(Fixtures.callbackUpdate(4, Fixtures.CHAT_ID, 1003, CommandBuilder.create().refreshContext().build())),
            Fixtures.wrap(Fixtures.messageUpdate(5, Fixtures.CHAT_ID, 102, "second")),
            Fixtures.wrap(Fixtures.callbackUpdate(6, Fixtures.CHAT_ID, 1005, CommandBuilder.create().skipAnswer(2).build())));

        StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
            .expectNextCount(5)
            .expectNext("note:second/null")
            .verifyComplete();

        assertThat(deletedIds()).containsExactlyInAnyOrder(1001, 1002, 1003, 1004, 1005, 101, 102);
    }

    @DisplayName("auth rejection surfaces BotAuthException")
    @Test
    void authRejectSurfacesError() {
        var handler = handler(DENY);
        var updates = Flux.just(Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy&book")));

        StepVerifier.create(handler.handleUpdates(updates))
            .expectError(BotAuthException.class)
            .verify();
    }

    @DisplayName("progress state records the question message via addQuestionMessage side effect")
    @Test
    void progressRecordsQuestionMessage() throws Exception {
        var handler = handler(ALLOW);
        var updates = Flux.just(Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy")));

        StepVerifier.create(handler.handleUpdates(updates))
            .assertNext(m -> {
                assertThat(m).isInstanceOf(SendMessage.class);
                assertThat(((SendMessage) m).getText()).contains("product");
            })
            .verifyComplete();

        verify(telegramClient, timeout(2000)).execute(any(BotApiMethod.class));
    }

    private static io.github.baevkir.sessionbot.i18n.BotLabels testLabels() {
        var ms = new org.springframework.context.support.ResourceBundleMessageSource();
        ms.setBasenames("sessionbot-labels");
        ms.setDefaultEncoding("UTF-8");
        ms.setFallbackToSystemLocale(false);
        return new io.github.baevkir.sessionbot.i18n.BotLabels(ms, new io.github.baevkir.sessionbot.i18n.ConfiguredLocaleProvider(java.util.Locale.ENGLISH));
    }

    @DisplayName("stream completes after a command closes; a following command is not processed by the same stream")
    @Test
    void completesAfterCommandClose() {
        var handler = handler(ALLOW);
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy&book")),
            Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "/order?buy&pen")));

        StepVerifier.create(handler.handleUpdates(updates)
                .filter(m -> m instanceof SendMessage)
                .map(m -> ((SendMessage) m).getText()))
            .expectNext("buy:book")   // first command's close result
            .verifyComplete();        // stream completed after the close -> "buy:pen" not processed here
    }

    @DisplayName("bare document routes to the matching document handler")
    @Test
    void documentRoutesToMatchingHandler() {
        DocumentHandler csvHandler = new DocumentHandler() {
            @Override public boolean supports(Document document) { return "data.csv".equals(document.getFileName()); }
            @Override public Publisher<PartialBotApiMethod<?>> handle(CommandContext context, Document document) {
                return Mono.just(SendMessage.builder().chatId(context.getChatId()).text("imported " + document.getFileName()).build());
            }
        };
        var handler = handler(ALLOW, List.of(csvHandler));
        var updates = Flux.just(Fixtures.wrap(Fixtures.documentUpdate(1, Fixtures.CHAT_ID, 100, "data.csv")));

        StepVerifier.create(handler.handleUpdates(updates))
            .assertNext(sent -> assertThat(((SendMessage) sent).getText()).isEqualTo("imported data.csv"))
            .verifyComplete();
    }

    @DisplayName("bare document with no matching handler falls back to help")
    @Test
    void documentWithoutHandlerFallsBackToHelp() {
        var handler = handler(ALLOW, List.of());
        var updates = Flux.just(Fixtures.wrap(Fixtures.documentUpdate(1, Fixtures.CHAT_ID, 100, "data.csv")));

        StepVerifier.create(handler.handleUpdates(updates))
            .assertNext(sent -> assertThat(sent).isInstanceOf(SendMessage.class))
            .verifyComplete();
    }

    @DisplayName("document during an active command flow never reaches document handlers")
    @Test
    void documentMidCommandDoesNotDispatchHandlers() {
        var invoked = new AtomicBoolean(false);
        DocumentHandler spyHandler = new DocumentHandler() {
            @Override public boolean supports(Document document) { invoked.set(true); return true; }
            @Override public Publisher<PartialBotApiMethod<?>> handle(CommandContext context, Document document) {
                invoked.set(true); return Mono.empty();
            }
        };
        var handler = handler(ALLOW, List.of(spyHandler));
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order")),
            Fixtures.wrap(Fixtures.documentUpdate(2, Fixtures.CHAT_ID, 101, "data.csv")));

        StepVerifier.create(handler.handleUpdates(updates))
            .thenConsumeWhile(message -> true)
            .verifyComplete();
        assertThat(invoked).isFalse();
    }

    @DisplayName("document dispatch is auth-gated")
    @Test
    void documentDeniedByAuthErrors() {
        DocumentHandler csvHandler = new DocumentHandler() {
            @Override public boolean supports(Document document) { return true; }
            @Override public Publisher<PartialBotApiMethod<?>> handle(CommandContext context, Document document) {
                return Mono.just(SendMessage.builder().chatId(context.getChatId()).text("never").build());
            }
        };
        var handler = handler(DENY, List.of(csvHandler));
        var updates = Flux.just(Fixtures.wrap(Fixtures.documentUpdate(1, Fixtures.CHAT_ID, 100, "data.csv")));

        StepVerifier.create(handler.handleUpdates(updates))
            .verifyError(BotAuthException.class);
    }

    @DisplayName("bare contact routes to the matching contact handler")
    @Test
    void contactRoutesToMatchingHandler() {
        ContactHandler familyHandler = new ContactHandler() {
            @Override public boolean supports(Contact contact) { return contact.getUserId() == 555L; }
            @Override public Publisher<PartialBotApiMethod<?>> handle(CommandContext context, Contact contact) {
                return Mono.just(SendMessage.builder().chatId(context.getChatId()).text("invited " + contact.getUserId()).build());
            }
        };
        var handler = handler(ALLOW, List.of(), List.of(familyHandler), List.of());
        var updates = Flux.just(Fixtures.wrap(Fixtures.contactUpdate(1, Fixtures.CHAT_ID, 100, 555L)));

        StepVerifier.create(handler.handleUpdates(updates))
            .assertNext(sent -> assertThat(((SendMessage) sent).getText()).isEqualTo("invited 555"))
            .verifyComplete();
    }

    @DisplayName("bare contact with no matching handler falls back to help")
    @Test
    void contactWithoutHandlerFallsBackToHelp() {
        ContactHandler nonMatching = new ContactHandler() {
            @Override public boolean supports(Contact contact) { return false; }
            @Override public Publisher<PartialBotApiMethod<?>> handle(CommandContext context, Contact contact) {
                return Mono.just(SendMessage.builder().chatId(context.getChatId()).text("never").build());
            }
        };
        var handler = handler(ALLOW, List.of(), List.of(nonMatching), List.of());
        var updates = Flux.just(Fixtures.wrap(Fixtures.contactUpdate(1, Fixtures.CHAT_ID, 100, 555L)));

        StepVerifier.create(handler.handleUpdates(updates))
            .assertNext(sent -> assertThat(sent).isInstanceOf(SendMessage.class))
            .verifyComplete();
    }

    @DisplayName("contact routing is tried before document routing")
    @Test
    void contactRoutedBeforeDocument() {
        var documentHandlerInvoked = new AtomicBoolean(false);
        DocumentHandler documentHandler = new DocumentHandler() {
            @Override public boolean supports(Document document) { return true; }
            @Override public Publisher<PartialBotApiMethod<?>> handle(CommandContext context, Document document) {
                documentHandlerInvoked.set(true);
                return Mono.just(SendMessage.builder().chatId(context.getChatId()).text("document").build());
            }
        };
        ContactHandler contactHandler = new ContactHandler() {
            @Override public boolean supports(Contact contact) { return true; }
            @Override public Publisher<PartialBotApiMethod<?>> handle(CommandContext context, Contact contact) {
                return Mono.just(SendMessage.builder().chatId(context.getChatId()).text("contact").build());
            }
        };
        var handler = handler(ALLOW, List.of(documentHandler), List.of(contactHandler), List.of());

        var document = new Document();
        document.setFileId("file-1");
        document.setFileUniqueId("ufile-1");
        document.setFileName("data.csv");
        var contact = new Contact();
        contact.setUserId(555L);
        var message = Message.builder()
            .messageId(100)
            .chat(Chat.builder().id(Fixtures.CHAT_ID).type("private").build())
            .from(Fixtures.user("tester"))
            .document(document)
            .contact(contact)
            .build();
        var update = new Update();
        update.setUpdateId(1);
        update.setMessage(message);
        var updates = Flux.just(Fixtures.wrap(update));

        StepVerifier.create(handler.handleUpdates(updates))
            .assertNext(sent -> assertThat(((SendMessage) sent).getText()).isEqualTo("contact"))
            .verifyComplete();
        assertThat(documentHandlerInvoked).isFalse();
    }

    @DisplayName("bare photo routes to the matching photo handler")
    @Test
    void routesABarePhotoToAMatchingPhotoHandler() {
        var received = new AtomicReference<String>();
        PhotoHandler photoHandler = new PhotoHandler() {
            @Override public boolean supports(List<PhotoSize> photos) { return !photos.isEmpty(); }
            @Override public Publisher<PartialBotApiMethod<?>> handle(CommandContext context, List<PhotoSize> photos) {
                received.set(context.getCommandUpdate().getCaption().orElse("") + "|"
                    + context.getCommandUpdate().getMediaGroupId().orElse(""));
                return Mono.just(SendMessage.builder().chatId(context.getChatId()).text("photos " + photos.size()).build());
            }
        };
        var handler = handler(ALLOW, List.of(), List.of(), List.of(), List.of(photoHandler));
        var updates = Flux.just(Fixtures.wrap(Fixtures.photoUpdate(1, Fixtures.CHAT_ID, 100, "борщ", "g1")));

        StepVerifier.create(handler.handleUpdates(updates))
            .assertNext(sent -> assertThat(((SendMessage) sent).getText()).isEqualTo("photos 2"))
            .verifyComplete();
        assertThat(received.get()).isEqualTo("борщ|g1");
    }

    @DisplayName("bare photo with no matching handler falls back to help")
    @Test
    void aPhotoWithoutAHandlerFallsBackToHelp() {
        var handler = handler(ALLOW);
        var updates = Flux.just(Fixtures.wrap(Fixtures.photoUpdate(1, Fixtures.CHAT_ID, 100, null, null)));

        StepVerifier.create(handler.handleUpdates(updates))
            .assertNext(sent -> assertThat(sent).isInstanceOf(SendMessage.class))
            .verifyComplete();
    }

    @DisplayName("photo during an active command flow never reaches photo handlers")
    @Test
    void aPhotoIsNeverDispatchedMidCommand() {
        var invoked = new AtomicBoolean(false);
        PhotoHandler spyHandler = new PhotoHandler() {
            @Override public boolean supports(List<PhotoSize> photos) { invoked.set(true); return true; }
            @Override public Publisher<PartialBotApiMethod<?>> handle(CommandContext context, List<PhotoSize> photos) {
                invoked.set(true); return Mono.empty();
            }
        };
        var handler = handler(ALLOW, List.of(), List.of(), List.of(), List.of(spyHandler));
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order")),
            Fixtures.wrap(Fixtures.photoUpdate(2, Fixtures.CHAT_ID, 101, null, null)));

        StepVerifier.create(handler.handleUpdates(updates))
            .thenConsumeWhile(message -> true)
            .verifyComplete();
        assertThat(invoked).isFalse();
    }

    @DisplayName("photo dispatch is auth-gated")
    @Test
    void photoHandlingIsAuthGated() {
        PhotoHandler photoHandler = new PhotoHandler() {
            @Override public boolean supports(List<PhotoSize> photos) { return true; }
            @Override public Publisher<PartialBotApiMethod<?>> handle(CommandContext context, List<PhotoSize> photos) {
                return Mono.just(SendMessage.builder().chatId(context.getChatId()).text("never").build());
            }
        };
        var handler = handler(DENY, List.of(), List.of(), List.of(), List.of(photoHandler));
        var updates = Flux.just(Fixtures.wrap(Fixtures.photoUpdate(1, Fixtures.CHAT_ID, 100, null, null)));

        StepVerifier.create(handler.handleUpdates(updates))
            .verifyError(BotAuthException.class);
    }

    @DisplayName("document routing is tried before photo routing")
    @Test
    void aDocumentIsRoutedBeforeAPhoto() {
        var photoHandlerInvoked = new AtomicBoolean(false);
        PhotoHandler photoHandler = new PhotoHandler() {
            @Override public boolean supports(List<PhotoSize> photos) { return true; }
            @Override public Publisher<PartialBotApiMethod<?>> handle(CommandContext context, List<PhotoSize> photos) {
                photoHandlerInvoked.set(true);
                return Mono.just(SendMessage.builder().chatId(context.getChatId()).text("photo").build());
            }
        };
        DocumentHandler documentHandler = new DocumentHandler() {
            @Override public boolean supports(Document document) { return true; }
            @Override public Publisher<PartialBotApiMethod<?>> handle(CommandContext context, Document document) {
                return Mono.just(SendMessage.builder().chatId(context.getChatId()).text("document").build());
            }
        };
        var handler = handler(ALLOW, List.of(documentHandler), List.of(), List.of(), List.of(photoHandler));

        var document = new Document();
        document.setFileId("file-1");
        document.setFileUniqueId("ufile-1");
        document.setFileName("data.csv");
        var message = Message.builder()
            .messageId(100)
            .chat(Chat.builder().id(Fixtures.CHAT_ID).type("private").build())
            .from(Fixtures.user("tester"))
            .document(document)
            .photo(List.of(PhotoSize.builder().fileId("p").fileUniqueId("up").width(1).height(1).build()))
            .build();
        var update = new Update();
        update.setUpdateId(1);
        update.setMessage(message);

        StepVerifier.create(handler.handleUpdates(Flux.just(Fixtures.wrap(update))))
            .assertNext(sent -> assertThat(((SendMessage) sent).getText()).isEqualTo("document"))
            .verifyComplete();
        assertThat(photoHandlerInvoked).isFalse();
    }

    @DisplayName("bare text routes to the text handler verbatim, & and # included")
    @Test
    void bareTextRoutesToTheTextHandlerVerbatim() {
        var received = new AtomicReference<String>();
        var handler = handler(ALLOW, List.of(), List.of(echoText(received)));
        var updates = Flux.just(Fixtures.wrap(
            Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "Пилосос & підлога #кухня")));

        StepVerifier.create(handler.handleUpdates(updates))
            .assertNext(sent -> assertThat(((SendMessage) sent).getText()).isEqualTo("got: Пилосос & підлога #кухня"))
            .verifyComplete();
        assertThat(received.get()).isEqualTo("Пилосос & підлога #кухня");
    }

    @DisplayName("the first text handler that supports the text wins")
    @Test
    void firstSupportingTextHandlerWins() {
        var declining = new TextHandler() {
            @Override
            public boolean supports(String text) {
                return !text.startsWith("buy");
            }

            @Override
            public Publisher<PartialBotApiMethod<?>> handle(CommandContext context, String text) {
                return Flux.just(SendMessage.builder().chatId(context.getChatId()).text("declining").build());
            }
        };
        TextHandler shopping = (context, text) -> Flux.just(SendMessage.builder().chatId(context.getChatId()).text("shopping").build());
        var handler = handler(ALLOW, List.of(), List.of(declining, shopping));

        StepVerifier.create(handler.handleUpdates(Flux.just(Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "buy milk")))))
            .assertNext(sent -> assertThat(((SendMessage) sent).getText()).isEqualTo("shopping"))
            .verifyComplete();
    }

    @DisplayName("a command still wins over a registered text handler")
    @Test
    void commandWinsOverTextHandler() {
        var received = new AtomicReference<String>();
        var handler = handler(ALLOW, List.of(), List.of(echoText(received)));
        var updates = Flux.just(Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy&book")));

        StepVerifier.create(handler.handleUpdates(updates)
                .filter(message -> message instanceof SendMessage)
                .map(message -> ((SendMessage) message).getText()))
            .expectNext("buy:book")
            .verifyComplete();
        assertThat(received.get()).isNull();
    }

    @DisplayName("text typed while a command waits for an answer goes to the command, not the handler")
    @Test
    void textMidCommandAnswersTheCommand() {
        var received = new AtomicReference<String>();
        var handler = handler(ALLOW, List.of(), List.of(echoText(received)));
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy")),
            Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "book")));

        StepVerifier.create(handler.handleUpdates(updates)
                .filter(message -> message instanceof SendMessage)
                .map(message -> ((SendMessage) message).getText()))
            .expectNextMatches(text -> text.contains("product"))
            .expectNext("buy:book")
            .verifyComplete();
        assertThat(received.get()).isNull();
    }

    @DisplayName("text dispatch is auth-gated")
    @Test
    void textDeniedByAuthErrors() {
        var received = new AtomicReference<String>();
        var handler = handler(DENY, List.of(), List.of(echoText(received)));
        var updates = Flux.just(Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "Винести сміття")));

        StepVerifier.create(handler.handleUpdates(updates))
            .verifyError(BotAuthException.class);
        assertThat(received.get()).isNull();
    }

    @DisplayName("/help completes the chat's stream at once instead of holding it until the idle TTL")
    @Test
    void helpCompletesTheChatStream() {
        var handler = handler(ALLOW, List.of(), List.of());
        var updates = Flux.concat(
            Flux.just(Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/help"))),
            Flux.<UpdateWrapper>never());

        StepVerifier.create(handler.handleUpdates(updates))
            .expectNextCount(1)
            .expectComplete()
            .verify(Duration.ofSeconds(5));
    }

    @DisplayName("consecutive bare updates are each dispatched and do not complete the chat's stream")
    @Test
    void consecutiveBareUpdatesAreAllDispatched() {
        var received = new CopyOnWriteArrayList<String>();
        TextHandler collecting = (context, text) -> {
            received.add(text);
            return Flux.<PartialBotApiMethod<?>>just(SendMessage.builder().chatId(context.getChatId()).text("got " + text).build());
        };
        var handler = handler(ALLOW, List.of(), List.of(collecting));
        var updates = Flux.concat(
            Flux.just(
                Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "first")),
                Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "second")),
                Fixtures.wrap(Fixtures.messageUpdate(3, Fixtures.CHAT_ID, 102, "third"))),
            Flux.<UpdateWrapper>never());

        StepVerifier.create(handler.handleUpdates(updates))
            .expectNextCount(3)
            .expectNoEvent(Duration.ofMillis(200))
            .thenCancel()
            .verify(Duration.ofSeconds(5));
        assertThat(received).containsExactly("first", "second", "third");
    }

    @DisplayName("unhandled bare update fallback to help does not close the conversation")
    @Test
    void unhandledBareUpdateFallsBackToHelpWithoutClosing() {
        var handler = handler(ALLOW, List.of(), List.of());
        var updates = Flux.concat(
            Flux.just(
                Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "hello")),
                Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "again"))),
            Flux.<UpdateWrapper>never());

        StepVerifier.create(handler.handleUpdates(updates))
            .expectNextCount(2)
            .expectNoEvent(Duration.ofMillis(200))
            .thenCancel()
            .verify(Duration.ofSeconds(5));
    }

    @DisplayName("a group command addressed to this bot runs, whatever the case of the name")
    @ParameterizedTest
    @ValueSource(strings = {"/order@MyBot?buy&book", "/order@mybot?buy&book", "/order@MYBOT?buy&book", "/order@?buy&book", "/order?buy&book"})
    void commandAddressedToThisBotRuns(String text) {
        var handler = handlerFor("MyBot");

        StepVerifier.create(handler.handleUpdates(Flux.just(Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, text))))
                .filter(message -> message instanceof SendMessage)
                .map(message -> ((SendMessage) message).getText()))
            .expectNext("buy:book")
            .verifyComplete();
    }

    @DisplayName("M4: a bot-username configured with a leading @ still matches its own addressed commands")
    @Test
    void botUsernameWithLeadingAtIsNormalized() {
        var handler = handlerFor("@MyBot");

        StepVerifier.create(handler.handleUpdates(Flux.just(Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order@MyBot?buy&book"))))
                .filter(message -> message instanceof SendMessage)
                .map(message -> ((SendMessage) message).getText()))
            .expectNext("buy:book")
            .verifyComplete();
    }

    @DisplayName("a group command addressed to another bot is ignored: no reply, no /help")
    @Test
    void commandAddressedToAnotherBotIsIgnored() {
        var handler = handlerFor("MyBot");

        StepVerifier.create(handler.handleUpdates(Flux.just(
                Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order@OtherBot?buy&book")))))
            .verifyComplete();
    }

    @DisplayName("M8: an in-progress conversation survives a command ignored as addressed to another bot")
    @Test
    void inProgressConversationSurvivesAnIgnoredCommand() {
        var handler = handlerFor("MyBot");
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy")),
            Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "/order@OtherBot")),
            Fixtures.wrap(Fixtures.callbackUpdate(3, Fixtures.CHAT_ID, 102, "book")));

        StepVerifier.create(handler.handleUpdates(updates)
                .filter(message -> message instanceof SendMessage)
                .map(message -> ((SendMessage) message).getText()))
            .expectNextMatches(text -> text.contains("product"))
            .expectNext("buy:book")
            .verifyComplete();
    }

    @DisplayName("a claimed text sends the reply verbatim and never reaches the text handlers")
    @Test
    void aClaimedTextSendsTheReplyAndSkipsTextHandlers() throws Exception {
        var received = new AtomicReference<String>();
        ReplyHandler claiming = (context, text) -> Mono.just(Reply.of(say(context, "claimed: " + text)));
        var handler = handlerWithReplies(ALLOW, List.of(echoText(received)), List.of(claiming));

        StepVerifier.create(handler.handleUpdates(typed("борщ & хліб #1")))
            .assertNext(sent -> assertThat(((SendMessage) sent).getText()).isEqualTo("claimed: борщ & хліб #1"))
            .verifyComplete();
        assertThat(received.get()).isNull();
        verify(telegramClient, Mockito.times(1)).execute(any(BotApiMethod.class));
    }

    @DisplayName("a silent reply sends nothing and skips the text handlers and /help")
    @Test
    void aSilentReplySendsNothingAndSkipsTextHandlersAndHelp() throws Exception {
        var received = new AtomicReference<String>();
        ReplyHandler silent = (context, text) -> Mono.just(Reply.silent());
        var handler = handlerWithReplies(ALLOW, List.of(echoText(received)), List.of(silent));

        StepVerifier.create(handler.handleUpdates(typed("борщ")))
            .verifyComplete();
        assertThat(received.get()).isNull();
        verify(telegramClient, never()).execute(any(BotApiMethod.class));
    }

    @DisplayName("an unclaimed text goes on to the text handler")
    @Test
    void anUnclaimedTextGoesToTheTextHandler() {
        var received = new AtomicReference<String>();
        ReplyHandler declining = (context, text) -> Mono.empty();
        var handler = handlerWithReplies(ALLOW, List.of(echoText(received)), List.of(declining));

        StepVerifier.create(handler.handleUpdates(typed("молоко")))
            .assertNext(sent -> assertThat(((SendMessage) sent).getText()).isEqualTo("got: молоко"))
            .verifyComplete();
        assertThat(received.get()).isEqualTo("молоко");
    }

    @DisplayName("an unclaimed text with no text handler falls back to /help, executed once")
    @Test
    void anUnclaimedTextWithNoTextHandlerFallsBackToHelp() throws Exception {
        ReplyHandler declining = (context, text) -> Mono.empty();
        var handler = handlerWithReplies(ALLOW, List.of(), List.of(declining));

        StepVerifier.create(handler.handleUpdates(typed("молоко")))
            .assertNext(sent -> assertThat(((SendMessage) sent).getText()).contains("Help"))
            .verifyComplete();
        verify(telegramClient, Mockito.times(1)).execute(any(BotApiMethod.class));
    }

    @DisplayName("reply handlers are asked in order and none after the winner")
    @Test
    void replyHandlersAreAskedInOrderAndNoneAfterTheWinner() {
        var asked = new CopyOnWriteArrayList<String>();
        ReplyHandler first = (context, text) -> {
            asked.add("first");
            return Mono.delay(Duration.ofMillis(30)).then(Mono.empty());
        };
        ReplyHandler second = (context, text) -> {
            asked.add("second");
            return Mono.delay(Duration.ofMillis(30)).thenReturn(Reply.of(say(context, "second")));
        };
        ReplyHandler third = (context, text) -> {
            asked.add("third");
            return Mono.just(Reply.of(say(context, "third")));
        };
        var handler = handlerWithReplies(ALLOW, List.of(), List.of(first, second, third));

        StepVerifier.create(handler.handleUpdates(typed("молоко")))
            .assertNext(sent -> assertThat(((SendMessage) sent).getText()).isEqualTo("second"))
            .verifyComplete();
        assertThat(asked).containsExactly("first", "second");
    }

    @DisplayName("a captioned photo never reaches a reply handler")
    @Test
    void aCaptionedPhotoNeverReachesAReplyHandler() {
        var invoked = new AtomicBoolean();
        ReplyHandler spy = (context, text) -> {
            invoked.set(true);
            return Mono.empty();
        };
        var handler = handlerWithReplies(ALLOW, List.of(), List.of(spy));

        StepVerifier.create(handler.handleUpdates(Flux.just(
                Fixtures.wrap(Fixtures.photoUpdate(1, Fixtures.CHAT_ID, 100, "борщ", null)))))
            .expectNextCount(1)
            .verifyComplete();
        assertThat(invoked).isFalse();
    }

    @DisplayName("text typed during a command never reaches a reply handler")
    @Test
    void textTypedDuringACommandNeverReachesAReplyHandler() {
        var invoked = new AtomicBoolean();
        ReplyHandler spy = (context, text) -> {
            invoked.set(true);
            return Mono.empty();
        };
        var handler = handlerWithReplies(ALLOW, List.of(), List.of(spy));
        var updates = Flux.just(
            Fixtures.wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy")),
            Fixtures.wrap(Fixtures.messageUpdate(2, Fixtures.CHAT_ID, 101, "book")));

        StepVerifier.create(handler.handleUpdates(updates)
                .filter(message -> message instanceof SendMessage)
                .map(message -> ((SendMessage) message).getText()))
            .expectNextMatches(text -> text.contains("product"))
            .expectNext("buy:book")
            .verifyComplete();
        assertThat(invoked).isFalse();
    }

    @DisplayName("a refused sender gets the auth error and no claim")
    @Test
    void aRefusedSenderGetsTheAuthErrorAndNoClaim() {
        var invoked = new AtomicBoolean();
        var received = new AtomicReference<String>();
        ReplyHandler spy = (context, text) -> {
            invoked.set(true);
            return Mono.empty();
        };
        var handler = handlerWithReplies(DENY, List.of(echoText(received)), List.of(spy));

        StepVerifier.create(handler.handleUpdates(typed("борщ")))
            .verifyError(BotAuthException.class);
        assertThat(invoked).isFalse();
        assertThat(received.get()).isNull();
    }

    @DisplayName("the interceptor runs once when the text falls through to a text handler")
    @Test
    void theInterceptorRunsOnceWhenTheTextFallsThrough() {
        var calls = new AtomicInteger();
        AuthInterceptor counting = context -> {
            calls.incrementAndGet();
            return Mono.just(true);
        };
        ReplyHandler declining = (context, text) -> Mono.empty();
        var handler = handlerWithReplies(counting, List.of(echoText(new AtomicReference<>())), List.of(declining));

        StepVerifier.create(handler.handleUpdates(typed("молоко")))
            .assertNext(sent -> assertThat(((SendMessage) sent).getText()).isEqualTo("got: молоко"))
            .verifyComplete();
        assertThat(calls.get()).isEqualTo(1);
    }

    @DisplayName("without reply handlers a refused sender's unsupported text still gets /help")
    @Test
    void withoutReplyHandlersARefusedSendersUnsupportedTextStillGetsHelp() {
        TextHandler unsupported = new TextHandler() {
            @Override
            public boolean supports(String text) {
                return false;
            }

            @Override
            public Publisher<PartialBotApiMethod<?>> handle(CommandContext context, String text) {
                return Flux.empty();
            }
        };
        var handler = handlerWithReplies(DENY, List.of(unsupported), List.of());

        StepVerifier.create(handler.handleUpdates(typed("борщ")))
            .assertNext(sent -> assertThat(((SendMessage) sent).getText()).contains("Help"))
            .verifyComplete();
    }

    @DisplayName("a failed claim surfaces as a command error and does not fall through")
    @Test
    void aFailedClaimSurfacesAsACommandErrorAndDoesNotFallThrough() {
        var received = new AtomicReference<String>();
        ReplyHandler failing = (context, text) -> Mono.error(new IllegalStateException("boom"));
        var laterAsked = new AtomicBoolean();
        ReplyHandler later = (context, text) -> {
            laterAsked.set(true);
            return Mono.empty();
        };
        var handler = handlerWithReplies(ALLOW, List.of(echoText(received)), List.of(failing, later));

        StepVerifier.create(handler.handleUpdates(typed("борщ")))
            .verifyError(BotCommandException.class);
        assertThat(received.get()).isNull();
        assertThat(laterAsked).isFalse();
    }

    @DisplayName("a claim that throws surfaces as a command error")
    @Test
    void aClaimThatThrowsSurfacesAsACommandError() {
        ReplyHandler throwing = (context, text) -> {
            throw new IllegalStateException("boom");
        };
        var handler = handlerWithReplies(ALLOW, List.of(), List.of(throwing));

        StepVerifier.create(handler.handleUpdates(typed("борщ")))
            .verifyError(BotCommandException.class);
    }

    @DisplayName("a claim that returns null surfaces as a command error")
    @Test
    void aClaimThatReturnsNullSurfacesAsACommandError() {
        ReplyHandler nulling = (context, text) -> null;
        var handler = handlerWithReplies(ALLOW, List.of(), List.of(nulling));

        StepVerifier.create(handler.handleUpdates(typed("борщ")))
            .verifyError(BotCommandException.class);
    }

    @DisplayName("two texts are claimed in arrival order")
    @Test
    void twoTextsAreClaimedInArrivalOrder() {
        ReplyHandler slow = (context, text) ->
            Mono.delay(Duration.ofMillis("перший".equals(text) ? 100 : 10)).thenReturn(Reply.of(say(context, text)));
        var handler = handlerWithReplies(ALLOW, List.of(), List.of(slow));

        StepVerifier.create(handler.handleUpdates(typed("перший", "другий"))
                .map(message -> ((SendMessage) message).getText()))
            .expectNext("перший")
            .expectNext("другий")
            .verifyComplete();
    }

    @DisplayName("the winning claim completes and is not cancelled")
    @Test
    void theWinningClaimCompletesAndIsNotCancelled() {
        var seen = new AtomicReference<SignalType>();
        ReplyHandler winner = (context, text) -> Mono.just(Reply.silent()).doFinally(seen::set);
        ReplyHandler later = (context, text) -> Mono.just(Reply.of(say(context, "later")));
        var handler = handlerWithReplies(ALLOW, List.of(), List.of(winner, later));

        StepVerifier.create(handler.handleUpdates(typed("борщ")))
            .verifyComplete();
        assertThat(seen.get()).isEqualTo(SignalType.ON_COMPLETE);
    }

    @Nested
    @DisplayName("answers by position")
    class AnswersByPosition {

        @BeforeEach
        void promptsGetIdsFrom1001() throws Exception {
            var ids = new AtomicInteger(1000);
            Mockito.when(telegramClient.execute(any(BotApiMethod.class))).thenAnswer(call ->
                call.getArgument(0) instanceof SendMessage
                    ? Fixtures.message(Fixtures.CHAT_ID, ids.incrementAndGet(), "sent")
                    : Boolean.TRUE);
        }

        @Test
        void aTapOnAnOlderPromptChangesItsAnswer() {
            var updates = Flux.just(
                typedAt(1, "/order?note"),
                typedAt(2, "first"),
                tapOn(3, 1001, "changed"),
                typedAt(4, "second"));

            StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
                .expectNextMatches(asks("required"))
                .expectNextMatches(asks("optional"))
                .expectNextMatches(asks("optional"))
                .expectNext("note:changed/second")
                .verifyComplete();
        }

        @Test
        void aReplyToAnOlderPromptChangesItsAnswer() {
            var updates = Flux.just(
                typedAt(1, "/order?note"),
                typedAt(2, "first"),
                Fixtures.wrap(Fixtures.replyUpdate(3, Fixtures.CHAT_ID, 103, "changed", 1001)),
                typedAt(4, "second"));

            StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
                .expectNextMatches(asks("required"))
                .expectNextMatches(asks("optional"))
                .expectNextMatches(asks("optional"))
                .expectNext("note:changed/second")
                .verifyComplete();
        }

        @Test
        void anAtButtonAnswersItsPosition() {
            var updates = Flux.just(
                typedAt(1, "/order?note"),
                tapOn(2, 555, CommandBuilder.create().at(2).addAnswer("later").build()),
                typedAt(3, "first"));

            StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
                .expectNextMatches(asks("required"))
                .expectNextMatches(asks("required"))
                .expectNext("note:first/later")
                .verifyComplete();
        }

        @Test
        void anAtButtonWithoutAnAnswerAsksItsPositionAgain() {
            var updates = Flux.just(
                typedAt(1, "/order?note&first"),
                tapOn(2, 555, CommandBuilder.create().at(1).build()),
                typedAt(3, "changed"),
                typedAt(4, "second"));

            StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
                .expectNextMatches(asks("optional"))
                .expectNextMatches(asks("required"))
                .expectNextMatches(asks("optional"))
                .expectNext("note:changed/second")
                .verifyComplete();
        }

        @Test
        void aTapWithoutAnswersOnAnOlderPromptAsksItsParameter() {
            var updates = Flux.just(
                typedAt(1, "/order?note"),
                typedAt(2, "first"),
                tapOn(3, 1001, CommandBuilder.create().addParam("page", "2").build()),
                typedAt(4, "changed"),
                typedAt(5, "second"));

            StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
                .expectNextMatches(asks("required"))
                .expectNextMatches(asks("optional"))
                .expectNextMatches(asks("required"))
                .expectNextMatches(asks("optional"))
                .expectNext("note:changed/second")
                .verifyComplete();
        }

        @Test
        void aRejectedAnswerIsAskedAloneKeepingTheOthers() {
            var updates = Flux.just(typedAt(1, "/order?book&nope&3"), typedAt(2, "p1"));

            StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
                .expectNextMatches(text -> text.contains("choose one of the options for the field 'plan'"))
                .expectNext("book:p1/3")
                .verifyComplete();
        }

        @Test
        void anAtBeyondTheTemplatesIsIgnored() {
            var updates = Flux.just(
                typedAt(1, "/order?note"),
                tapOn(2, 555, CommandBuilder.create().at(9).addAnswer("x").build()),
                typedAt(3, "first"),
                typedAt(4, "second"));

            StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
                .expectNextMatches(asks("required"))
                .expectNextMatches(asks("required"))
                .expectNextMatches(asks("optional"))
                .expectNext("note:first/second")
                .verifyComplete();
        }

        @Test
        void anOpeningTapsPositionLeavesAGapTheNextAnswerFills() {
            var updates = Flux.just(tapOn(1, 555, "/order?pen#at:1"), typedAt(2, "buy"));

            StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
                .expectNextMatches(text -> text.contains("are not supported for command order"))
                .expectNext("buy:pen")
                .verifyComplete();
        }

        @Test
        void aSkipOnAnOlderPromptSkipsItsOwnParameter() {
            var updates = Flux.just(
                typedAt(1, "/order?pack"),
                typedAt(2, "box"),
                tapOn(3, 1001, CommandBuilder.create().skipAnswer(1).build()),
                typedAt(4, "5"));

            StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
                .expectNextMatches(asks("label"))
                .expectNextMatches(asks("weight"))
                .expectNextMatches(asks("weight"))
                .expectNext("pack:-/5")
                .verifyComplete();
        }

        @Test
        void aRecordComponentChangesThroughItsOlderPrompt() {
            var updates = Flux.just(
                typedAt(1, "/order?deliver"),
                typedAt(2, "Main"),
                tapOn(3, 1001, "Elm"),
                typedAt(4, "12"));

            StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
                .expectNextMatches(asks("street"))
                .expectNextMatches(asks("house"))
                .expectNextMatches(asks("house"))
                .expectNext("deliver:Elm/12")
                .verifyComplete();
        }

        @Test
        void aPromptOfTheOldBranchIsStale() {
            var updates = Flux.just(
                typedAt(1, "/order?note&first"),
                tapOn(2, 555, CommandBuilder.create().at(0).addAnswer("buy").build()),
                tapOn(3, 1001, "x"),
                typedAt(4, "pen"));

            StepVerifier.create(texts(handler(ALLOW).handleUpdates(updates)))
                .expectNextMatches(asks("optional"))
                .expectNextMatches(asks("product"))
                .expectNextMatches(asks("product"))
                .expectNext("buy:pen")
                .verifyComplete();
        }

        private static UpdateWrapper typedAt(int updateId, String text) {
            return Fixtures.wrap(Fixtures.messageUpdate(updateId, Fixtures.CHAT_ID, 100 + updateId, text));
        }

        private static UpdateWrapper tapOn(int updateId, int messageId, String data) {
            return Fixtures.wrap(Fixtures.callbackUpdate(updateId, Fixtures.CHAT_ID, messageId, data));
        }

        private static Predicate<String> asks(String field) {
            return text -> text.contains("'" + field + "'");
        }
    }
}

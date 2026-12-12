package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.AuthInterceptor;
import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.UpdateWrapper;
import io.github.baevkir.sessionbot.error.BotAuthErrorHandler;
import io.github.baevkir.sessionbot.error.BotCommandErrorHandler;
import io.github.baevkir.sessionbot.error.ErrorHandler;
import io.github.baevkir.sessionbot.fixtures.AdjustableClock;
import io.github.baevkir.sessionbot.fixtures.EchoCommand;
import io.github.baevkir.sessionbot.fixtures.FixtureCommandConfig;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.fixtures.OrderCommand;
import io.github.baevkir.sessionbot.handler.TextHandler;
import io.github.baevkir.sessionbot.handler.UpdateHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.reactivestreams.Publisher;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.methods.botapimethods.BotApiMethod;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ForceReplyKeyboard;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.generics.TelegramClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;
import reactor.test.publisher.TestPublisher;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.baevkir.sessionbot.fixtures.Fixtures.alice;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.bob;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.groupMessageUpdate;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.groupReplyUpdate;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.groupTapUpdate;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.wrap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;

class TelegramUpdateHandlerGroupTest {

    private static final AuthInterceptor ALLOW = context -> Mono.just(true);

    private final AdjustableClock clock = new AdjustableClock(Instant.parse("2026-12-06T10:00:00Z"));
    private final AtomicInteger nextMessageId = new AtomicInteger(500);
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
        commandsFactory = new CommandsFactory(new HelpCommand(commands, Fixtures.labels(Locale.ENGLISH)), commands);
        commandsFactory.start();
        errorHandlerFactory = new ErrorHandlerFactory(List.<ErrorHandler<?>>of(
            new BotCommandErrorHandler(Fixtures.labels(Locale.ENGLISH)),
            new BotAuthErrorHandler(Fixtures.labels(Locale.ENGLISH))));
        errorHandlerFactory.init();
        telegramClient = Mockito.mock(TelegramClient.class);
        Mockito.when(telegramClient.execute(any(BotApiMethod.class))).thenAnswer(invocation -> {
            if (invocation.getArgument(0) instanceof SendMessage sent) {
                return Fixtures.groupMessage(nextMessageId.getAndIncrement(), Fixtures.bot(), sent.getText());
            }
            return Boolean.TRUE;
        });
    }

    @AfterEach
    void tearDown() {
        springContext.close();
    }

    @Test
    void twoMembersRunTheSameCommandAtOnce() {
        var updates = Flux.just(
            wrap(groupMessageUpdate(1, 100, alice(), "/order?buy")),
            wrap(groupMessageUpdate(2, 101, bob(), "/order?buy")),
            wrap(groupReplyUpdate(3, 102, alice(), "book", 500)),
            wrap(groupReplyUpdate(4, 103, bob(), "pen", 501)));

        StepVerifier.create(texts(handler().handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("product"))
            .expectNextMatches(text -> text.contains("product"))
            .expectNext("buy:book", "buy:pen")
            .verifyComplete();
    }

    @Test
    void aClosedConversationDoesNotEndTheGroupsStream() {
        var updates = Flux.just(
            wrap(groupMessageUpdate(1, 100, alice(), "/order?buy&book")),
            wrap(groupMessageUpdate(2, 101, bob(), "/order?buy&pen")));

        StepVerifier.create(texts(handler().handleUpdates(updates)))
            .expectNext("buy:book", "buy:pen")
            .verifyComplete();
    }

    @Test
    void aMembersNewCommandReplacesOnlyTheirOwnConversation() {
        var updates = Flux.just(
            wrap(groupMessageUpdate(1, 100, alice(), "/order?buy")),
            wrap(groupMessageUpdate(2, 101, bob(), "/order?qty")),
            wrap(groupMessageUpdate(3, 102, bob(), "/order?buy")),
            wrap(groupReplyUpdate(4, 103, alice(), "book", 500)),
            wrap(groupReplyUpdate(5, 104, bob(), "pen", 502)));

        StepVerifier.create(texts(handler().handleUpdates(updates)))
            .expectNextCount(3)
            .expectNext("buy:book", "buy:pen")
            .verifyComplete();
    }

    @Test
    void aTapOnAnotherMembersPromptIsAnsweredAndChangesNothing() throws Exception {
        var updates = Flux.just(
            wrap(groupMessageUpdate(1, 100, alice(), "/order?size")),
            wrap(groupTapUpdate(2, 500, bob(), "m")),
            wrap(groupTapUpdate(3, 500, alice(), "m")));

        StepVerifier.create(texts(handler().handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("size"))
            .expectNext("size:m")
            .verifyComplete();
        assertThat(tapAnswers()).filteredOn(answer -> "cb-2".equals(answer.getCallbackQueryId()))
            .extracting(AnswerCallbackQuery::getText)
            .containsExactly("This question is for another member");
    }

    @Test
    void anOutOfDateAnswerTapGetsTheStaleToastAndNoHelp() throws Exception {
        StepVerifier.create(handler().handleUpdates(Flux.just(wrap(groupTapUpdate(1, 777, bob(), "m")))))
            .thenConsumeWhile(sent -> true)
            .verifyComplete();

        assertThat(tapAnswers()).extracting(AnswerCallbackQuery::getText).containsExactly("This button is out of date");
        assertThat(executed()).noneMatch(SendMessage.class::isInstance);
    }

    @Test
    void chatterIsNeitherAnAnswerNorHelp() {
        var updates = Flux.just(
            wrap(groupMessageUpdate(1, 100, alice(), "/order?buy")),
            wrap(groupMessageUpdate(2, 101, alice(), "lol")),
            wrap(groupReplyUpdate(3, 102, alice(), "book", 500)));

        StepVerifier.create(texts(handler().handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("product"))
            .expectNext("buy:book")
            .verifyComplete();
    }

    @Test
    void chatterReachesOnlyTheUpdateHandlers() throws Exception {
        var seen = new ArrayList<String>();
        UpdateHandler chatter = new UpdateHandler() {
            @Override
            public boolean supports(Update update) {
                return update.hasMessage() && "lol".equals(update.getMessage().getText());
            }

            @Override
            public Publisher<? extends PartialBotApiMethod<?>> handle(CommandContext context, Update update) {
                seen.add(update.getMessage().getText());
                return Flux.empty();
            }
        };

        StepVerifier.create(handler(List.of(), List.of(chatter))
                .handleUpdates(Flux.just(wrap(groupMessageUpdate(1, 100, alice(), "lol")))))
            .verifyComplete();

        assertThat(seen).containsExactly("lol");
        assertThat(executed()).noneMatch(SendMessage.class::isInstance);
    }

    @Test
    void aServiceMessageGetsNoHelp() throws Exception {
        var joined = groupMessageUpdate(1, 100, alice(), null);
        joined.getMessage().setNewChatMembers(List.of(bob()));

        StepVerifier.create(handler().handleUpdates(Flux.just(wrap(joined)))).verifyComplete();

        assertThat(executed()).noneMatch(SendMessage.class::isInstance);
    }

    @Test
    void theBotDoesNotWantChatterNoHandlerTakes() {
        UpdateHandler anything = new UpdateHandler() {
            @Override
            public boolean supports(Update update) {
                return update.hasMessage();
            }

            @Override
            public Publisher<? extends PartialBotApiMethod<?>> handle(CommandContext context, Update update) {
                return Flux.empty();
            }
        };

        assertThat(handler().wants(groupMessageUpdate(1, 100, alice(), "lol"))).isFalse();
        assertThat(handler(List.of(), List.of(anything)).wants(groupMessageUpdate(1, 100, alice(), "lol"))).isTrue();
        assertThat(handler().wants(groupMessageUpdate(1, 100, alice(), "/order"))).isTrue();
        assertThat(handler().wants(groupReplyUpdate(1, 100, alice(), "book", 500))).isTrue();
        assertThat(handler().wants(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "lol"))).isTrue();
    }

    @Test
    void anUnknownCommandForNoBotIsIgnored() {
        StepVerifier.create(texts(handler().handleUpdates(
                Flux.just(wrap(groupMessageUpdate(1, 100, alice(), "/nosuch"))))))
            .verifyComplete();
        StepVerifier.create(texts(handler().handleUpdates(
                Flux.just(wrap(groupMessageUpdate(1, 100, alice(), "/nosuch@TestBot"))))))
            .expectNextCount(1)
            .verifyComplete();
    }

    @Test
    void aReplyToAnotherBotMessageIsBareAndKeepsTheConversation() {
        TextHandler greeter = new TextHandler() {
            @Override
            public boolean supports(String text) {
                return "hello".equals(text);
            }

            @Override
            public Publisher<? extends PartialBotApiMethod<?>> handle(CommandContext context, String text) {
                return Mono.just(SendMessage.builder().chatId(context.getChatId()).text("hi there").build());
            }
        };
        var updates = Flux.just(
            wrap(groupMessageUpdate(1, 100, alice(), "/order?buy")),
            wrap(groupReplyUpdate(2, 101, alice(), "hello", 600)),
            wrap(groupReplyUpdate(3, 102, alice(), "book", 500)));

        StepVerifier.create(texts(handler(List.of(greeter), List.of()).handleUpdates(updates)))
            .expectNextMatches(text -> text.contains("product"))
            .expectNext("hi there", "buy:book")
            .verifyComplete();
    }

    @Test
    void twoMembersOpeningTheSameCardGetTheirOwnConversations() {
        var updates = Flux.just(
            wrap(groupTapUpdate(1, 600, alice(), "/order?buy")),
            wrap(groupTapUpdate(2, 600, bob(), "/order?buy")),
            wrap(groupReplyUpdate(3, 102, alice(), "book", 500)),
            wrap(groupReplyUpdate(4, 103, bob(), "pen", 501)));

        StepVerifier.create(texts(handler().handleUpdates(updates)))
            .expectNextCount(2)
            .expectNext("buy:book", "buy:pen")
            .verifyComplete();
    }

    @Test
    void aGroupPromptIsSentAsAReplyWithForceReply() throws Exception {
        StepVerifier.create(handler().handleUpdates(Flux.just(wrap(groupMessageUpdate(1, 100, alice(), "/order?buy")))))
            .thenConsumeWhile(sent -> true)
            .verifyComplete();

        var prompt = sentMessages().getFirst();
        assertThat(prompt.getReplyMarkup()).isInstanceOfSatisfying(ForceReplyKeyboard.class,
            keyboard -> assertThat(keyboard.getSelective()).isTrue());
        assertThat(prompt.getReplyParameters().getMessageId()).isEqualTo(100);
    }

    @Test
    void aPrivatePromptIsSentAsToday() throws Exception {
        var update = wrap(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order?buy"));

        StepVerifier.create(handler().handleUpdates(Flux.just(update))).thenConsumeWhile(sent -> true).verifyComplete();

        var prompt = sentMessages().getFirst();
        assertThat(prompt.getReplyMarkup()).isNull();
        assertThat(prompt.getReplyParameters()).isNull();
    }

    @Test
    void aReplyToAnOlderOwnPromptChangesItsAnswer() throws Exception {
        var updates = Flux.just(
            wrap(groupMessageUpdate(1, 100, alice(), "/order?note")),
            wrap(groupReplyUpdate(2, 101, alice(), "first", 500)),
            wrap(groupReplyUpdate(3, 102, alice(), "changed", 500)),
            wrap(groupReplyUpdate(4, 103, alice(), "second", 502)));

        StepVerifier.create(handler().handleUpdates(updates)).thenConsumeWhile(sent -> true).verifyComplete();

        assertThat(sentMessages().getLast().getText()).isEqualTo("note:changed/second");
    }

    @Test
    void aCompletedConversationDeletesOnlyItsPromptsOnce() throws Exception {
        var updates = Flux.just(
            wrap(groupMessageUpdate(1, 100, alice(), "/order?buy")),
            wrap(groupReplyUpdate(2, 101, alice(), "book", 500)));

        StepVerifier.create(handler().handleUpdates(updates)).thenConsumeWhile(sent -> true).verifyComplete();

        assertThat(deletedIds()).containsExactly(500);
    }

    @Test
    void aReplacedConversationLosesItsPrompts() {
        var updates = TestPublisher.<UpdateWrapper>create();

        StepVerifier.create(handler().handleUpdates(updates.flux()))
            .then(() -> updates.next(
                wrap(groupMessageUpdate(1, 100, alice(), "/order?buy")),
                wrap(groupMessageUpdate(2, 101, bob(), "/order?buy")),
                wrap(groupMessageUpdate(3, 102, alice(), "/order?qty"))))
            .then(() -> assertThat(deletedIdsNow()).containsExactly(500))
            .then(updates::complete)
            .thenConsumeWhile(sent -> true)
            .verifyComplete();
    }

    @Test
    void aCommandTappedOnTheMembersOwnPromptKeepsThatMessageForTheNewCommand() {
        var updates = TestPublisher.<UpdateWrapper>create();

        StepVerifier.create(handler().handleUpdates(updates.flux()))
            .then(() -> updates.next(
                wrap(groupMessageUpdate(1, 100, alice(), "/order?buy")),
                wrap(groupTapUpdate(2, 500, alice(), "/order?qty"))))
            .then(() -> assertThat(deletedIdsNow()).doesNotContain(500))
            .then(updates::complete)
            .thenConsumeWhile(sent -> true)
            .verifyComplete();
    }

    @Test
    void aFailedDispatchEndsOnlyThatMembersConversation() throws Exception {
        var alicesChecks = new AtomicInteger();
        AuthInterceptor refusingAlicesAnswer = context -> Mono.just(
            !(context.getUser().getId().equals(alice().getId()) && alicesChecks.incrementAndGet() == 2));
        var updates = Flux.just(
            wrap(groupMessageUpdate(1, 100, alice(), "/order?buy")),
            wrap(groupMessageUpdate(2, 101, bob(), "/order?buy")),
            wrap(groupReplyUpdate(3, 102, alice(), "book", 500)),
            wrap(groupReplyUpdate(4, 103, bob(), "pen", 501)));
        var failed = SendMessage.builder().chatId(Fixtures.GROUP_ID).text("failed").build();

        StepVerifier.create(texts(handler(refusingAlicesAnswer, List.of(), List.of())
                .handleUpdates(updates, error -> Mono.just(failed))))
            .expectNextCount(2)
            .expectNext("failed", "buy:pen")
            .verifyComplete();
        assertThat(deletedIds()).containsExactly(500, 501);
    }

    @Test
    void aCheckThatThrowsEndsOnlyThatMembersConversation() throws Exception {
        var alicesChecks = new AtomicInteger();
        AuthInterceptor throwingOnAlicesAnswer = context -> {
            if (alice().getId().equals(context.getUser().getId()) && alicesChecks.incrementAndGet() == 2) {
                throw new IllegalStateException("the user store is down");
            }
            return Mono.just(true);
        };
        var updates = Flux.just(
            wrap(groupMessageUpdate(1, 100, alice(), "/order?buy")),
            wrap(groupMessageUpdate(2, 101, bob(), "/order?buy")),
            wrap(groupReplyUpdate(3, 102, alice(), "book", 500)),
            wrap(groupReplyUpdate(4, 103, bob(), "pen", 501)));
        var failed = SendMessage.builder().chatId(Fixtures.GROUP_ID).text("failed").build();

        StepVerifier.create(texts(handler(throwingOnAlicesAnswer, List.of(), List.of())
                .handleUpdates(updates, error -> Mono.just(failed))))
            .expectNextCount(2)
            .expectNext("failed", "buy:pen")
            .verifyComplete();
        assertThat(deletedIds()).containsExactly(500, 501);
    }

    @Test
    void anExpiredConversationLosesItsPromptsAtTheNextUpdate() throws Exception {
        var updates = TestPublisher.<UpdateWrapper>create();

        StepVerifier.create(texts(handler().handleUpdates(updates.flux())))
            .then(() -> updates.next(wrap(groupMessageUpdate(1, 100, alice(), "/order?buy"))))
            .expectNextMatches(text -> text.contains("product"))
            .then(() -> clock.advance(Duration.ofMinutes(31)))
            .then(() -> updates.next(wrap(groupMessageUpdate(2, 101, bob(), "/order?buy"))))
            .expectNextMatches(text -> text.contains("product"))
            .then(() -> updates.next(wrap(groupReplyUpdate(3, 102, alice(), "book", 500))))
            .expectNextMatches(text -> !text.contains("buy:"))
            .then(updates::complete)
            .verifyComplete();

        var calls = executed();
        var aliceDeleted = calls.indexOf(calls.stream()
            .filter(call -> call instanceof DeleteMessage delete && delete.getMessageId() == 500)
            .findFirst().orElseThrow());
        var bobAsked = calls.indexOf(sentMessages().get(1));
        assertThat(aliceDeleted).isLessThan(bobAsked);
    }

    @Test
    void theEndOfAGroupsStreamDeletesItsOpenPrompts() throws Exception {
        StepVerifier.create(handler().handleUpdates(Flux.just(wrap(groupMessageUpdate(1, 100, alice(), "/order?buy")))))
            .thenConsumeWhile(sent -> true)
            .verifyComplete();

        assertThat(deletedIds()).containsExactly(500);
    }

    @Test
    void anotherMembersTapOnACardPromptIsNotTheirs() throws Exception {
        var executor = new TelegramClientMessageExecutor(telegramClient, errorHandlerFactory);
        try (var tasks = new AnnotationConfigApplicationContext()) {
            tasks.register(FixtureCommandConfig.class);
            tasks.registerBean(ScreenPromptsTest.TaskCommand.class, ScreenPromptsTest.TaskCommand::new);
            tasks.registerBean("dueRenderer", ScreenPromptsTest.DueRenderer.class, ScreenPromptsTest.DueRenderer::new);
            tasks.registerBean(ResponseExecutor.class,
                () -> ScreenPromptsTest.responseExecutor(tasks, new ExecutorMessageSender(executor)));
            tasks.refresh();
            List<RegisteredCommand> commands = List.of(
                new DispatcherBotCommand(tasks.getBean(ScreenPromptsTest.TaskCommand.class), tasks));
            commandsFactory = new CommandsFactory(new HelpCommand(commands, Fixtures.labels(Locale.ENGLISH)), commands);
            commandsFactory.start();
            var updates = Flux.just(
                wrap(groupTapUpdate(1, 100, alice(), "/task")),
                wrap(groupTapUpdate(2, 100, bob(), "today")));

            StepVerifier.create(handler().handleUpdates(updates)).thenConsumeWhile(sent -> true).verifyComplete();
        }

        assertThat(tapAnswers()).filteredOn(answer -> "cb-2".equals(answer.getCallbackQueryId()))
            .extracting(AnswerCallbackQuery::getText)
            .containsExactly("This question is for another member");
        assertThat(executed()).filteredOn(EditMessageText.class::isInstance)
            .extracting(edit -> ((EditMessageText) edit).getText())
            .isNotEmpty()
            .doesNotContain("Due today");
    }

    @Test
    void aRefusedPromptDeleteAffectsNoOtherMember() throws Exception {
        Mockito.when(telegramClient.execute(any(DeleteMessage.class)))
            .thenThrow(new TelegramApiException("message can't be deleted"));
        var updates = Flux.just(
            wrap(groupMessageUpdate(1, 100, alice(), "/order?buy")),
            wrap(groupMessageUpdate(2, 101, alice(), "/order?qty")),
            wrap(groupMessageUpdate(3, 102, bob(), "/order?buy&pen")));

        StepVerifier.create(texts(handler().handleUpdates(updates)))
            .expectNextCount(2)
            .expectNext("buy:pen")
            .verifyComplete();
    }

    private TelegramUpdateHandler handler() {
        return handler(List.of(), List.of());
    }

    private TelegramUpdateHandler handler(List<TextHandler> textHandlers, List<UpdateHandler> updateHandlers) {
        return handler(ALLOW, textHandlers, updateHandlers);
    }

    private TelegramUpdateHandler handler(AuthInterceptor auth, List<TextHandler> textHandlers,
                                          List<UpdateHandler> updateHandlers) {
        var executor = new TelegramClientMessageExecutor(telegramClient, errorHandlerFactory);
        return new TelegramUpdateHandler(commandsFactory, auth, executor,
            List.of(), List.of(), textHandlers, List.of(), List.of(),
            new HelpGuardDeniedHandler(commandsFactory.getHelpCommand()), Fixtures.BOT_USERNAME, List.of(), List.of(),
            new DeletionTimers(new ExecutorMessageSender(executor), Schedulers.parallel()),
            new CallbackAnswers(executor, Duration.ofSeconds(3), Schedulers.parallel()),
            updateHandlers, List.of(), Fixtures.labels(Locale.ENGLISH), Duration.ofMinutes(30), clock);
    }

    private List<BotApiMethod<?>> executed() throws Exception {
        ArgumentCaptor<BotApiMethod<?>> calls = ArgumentCaptor.captor();
        verify(telegramClient, Mockito.atLeast(0)).execute(calls.capture());
        return calls.getAllValues();
    }

    private List<Integer> deletedIds() throws Exception {
        return executed().stream()
            .filter(DeleteMessage.class::isInstance)
            .map(call -> ((DeleteMessage) call).getMessageId())
            .toList();
    }

    private List<Integer> deletedIdsNow() {
        try {
            return deletedIds();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private List<SendMessage> sentMessages() throws Exception {
        return executed().stream()
            .filter(SendMessage.class::isInstance)
            .map(SendMessage.class::cast)
            .toList();
    }

    private List<AnswerCallbackQuery> tapAnswers() throws Exception {
        return executed().stream()
            .filter(AnswerCallbackQuery.class::isInstance)
            .map(AnswerCallbackQuery.class::cast)
            .toList();
    }

    private static Flux<String> texts(Flux<PartialBotApiMethod<?>> sent) {
        return sent.filter(SendMessage.class::isInstance).map(message -> ((SendMessage) message).getText());
    }

}

package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.CommandBuilder;
import io.github.baevkir.sessionbot.MessageExecutor;
import io.github.baevkir.sessionbot.MessageSender;
import io.github.baevkir.sessionbot.UpdateWrapper;
import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.annotation.Rendering;
import io.github.baevkir.sessionbot.error.BotCommandException;
import io.github.baevkir.sessionbot.fixtures.FixtureCommandConfig;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.i18n.BotLabels;
import io.github.baevkir.sessionbot.render.ParameterRequest;
import io.github.baevkir.sessionbot.render.ScreenParameterRenderer;
import io.github.baevkir.sessionbot.screen.Button;
import io.github.baevkir.sessionbot.screen.Response;
import io.github.baevkir.sessionbot.screen.Screen;
import io.github.baevkir.sessionbot.text.Text;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Parameters prompted for with a screen, end to end through the update handler in a private chat. */
@SuppressWarnings("removal")
class ScreenPromptsTest {

    private AnnotationConfigApplicationContext springContext;
    private MessageSender sender;
    private MessageExecutor executor;

    @BeforeEach
    void setUp() {
        sender = mock(MessageSender.class);
        when(sender.edit(any())).thenReturn(Mono.empty());
        executor = mock(MessageExecutor.class);
        springContext = new AnnotationConfigApplicationContext();
        springContext.register(FixtureCommandConfig.class);
        springContext.registerBean(TaskCommand.class, TaskCommand::new);
        springContext.registerBean(CountCommand.class, CountCommand::new);
        springContext.registerBean(SentCommand.class, SentCommand::new);
        springContext.registerBean(BrokenCommand.class, BrokenCommand::new);
        springContext.registerBean("dueRenderer", DueRenderer.class, DueRenderer::new);
        springContext.registerBean(SentRenderer.class, SentRenderer::new);
        springContext.registerBean("brokenRenderer", ScreenParameterRenderer.class,
            () -> request -> Mono.just(Response.send(Screen.of(Text.of("")))));
        springContext.registerBean(ResponseExecutor.class, () -> responseExecutor(springContext, sender));
        springContext.refresh();
    }

    @AfterEach
    void tearDown() {
        springContext.close();
    }

    @Test
    void aScreenPromptShowsOnTheCardTheConversationWasOpenedFrom() {
        run(Fixtures.buttonCommandWrapper("/task"));

        assertThat(edits()).singleElement().satisfies(edit -> {
            assertThat(edit.getMessageId()).isEqualTo(100);
            assertThat(edit.getText()).contains("due");
        });
        verify(sender, never()).send(any());
    }

    @Test
    void anAnswerTappedOnTheCardRunsTheCommandOnTheSameCard() {
        run(Fixtures.buttonCommandWrapper("/task"), Fixtures.answerWrapper(2, 100, "today"));

        assertThat(edits().getLast().getMessageId()).isEqualTo(100);
        assertThat(edits().getLast().getText()).isEqualTo("Due today");
        assertThat(deletedIds()).doesNotContain(100);
    }

    @Test
    void aTypedCommandsCardPromptBecomesTheCard() {
        when(sender.send(any())).thenReturn(Mono.just(Fixtures.message(Fixtures.CHAT_ID, 500, "due?")));

        run(Fixtures.commandWrapper("/task"), Fixtures.answerWrapper(2, 500, "today"));

        assertThat(edits()).singleElement().satisfies(edit -> {
            assertThat(edit.getMessageId()).isEqualTo(500);
            assertThat(edit.getText()).isEqualTo("Due today");
        });
        assertThat(deletedIds()).doesNotContain(500);
    }

    @Test
    void aPromptSentAsANewMessageIsDeletedAtTheEnd() {
        when(sender.send(any())).thenReturn(Mono.just(Fixtures.message(Fixtures.CHAT_ID, 501, "due?")));

        run(Fixtures.buttonCommandWrapper("/sent"), Fixtures.answerWrapper(2, 501, "today"));

        assertThat(deletedIds()).contains(501);
        assertThat(edits().getLast().getText()).isEqualTo("Due today");
    }

    @Test
    void aRejectedAnswerIsAskedAgainOnTheCard() {
        run(Fixtures.buttonCommandWrapper("/count"), Fixtures.answerWrapper(2, 100, "abc"));

        assertThat(edits()).hasSize(2).allSatisfy(edit -> assertThat(edit.getMessageId()).isEqualTo(100));
        assertThat(edits().getLast().getText()).contains("Please enter a valid value");
    }

    @Test
    void aScreenPromptThatFailsToRenderIsTheCommandsError() {
        var command = new DispatcherBotCommand(springContext.getBean(BrokenCommand.class), springContext);
        var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/broken"));

        assertThatThrownBy(() -> Flux.from(command.process(conversation)).blockLast())
            .isInstanceOf(BotCommandException.class)
            .hasRootCauseMessage("The screen's text is empty: Telegram sends no empty message");
    }

    /** A response executor over {@code sender}, as the auto-configuration builds one. */
    static ResponseExecutor responseExecutor(AnnotationConfigApplicationContext springContext, MessageSender sender) {
        var labels = springContext.getBean(BotLabels.class);
        var renderer = new ScreenRenderer(labels, type -> true);
        return new ResponseExecutor(renderer, new MessageScreenSender(sender, renderer), sender, labels);
    }

    /** The prompt the renderers show: the request's text and a button answering "today". */
    static Screen prompt(ParameterRequest request) {
        return Screen.of(Text.trusted(request.getText()))
            .row(Button.data("Today", CommandBuilder.create().addAnswer("today").build()));
    }

    private void run(UpdateWrapper... updates) {
        handler().handleUpdates(Flux.just(updates)).collectList().block(Duration.ofSeconds(5));
    }

    private TelegramUpdateHandler handler() {
        List<RegisteredCommand> commands = List.of(
            new DispatcherBotCommand(springContext.getBean(TaskCommand.class), springContext),
            new DispatcherBotCommand(springContext.getBean(CountCommand.class), springContext),
            new DispatcherBotCommand(springContext.getBean(SentCommand.class), springContext));
        var commandsFactory = new CommandsFactory(
            new HelpCommand(commands, springContext.getBean(BotLabels.class)), commands);
        commandsFactory.start();
        return new TelegramUpdateHandler(commandsFactory, context -> Mono.just(true), executor,
            List.of(), List.of(), List.of(), List.of(), List.of(),
            new HelpGuardDeniedHandler(commandsFactory.getHelpCommand()), null, List.of(), List.of(),
            new DeletionTimers(sender, Schedulers.parallel()),
            new CallbackAnswers(executor, Duration.ofSeconds(30), Schedulers.parallel()));
    }

    private List<EditMessageText> edits() {
        var edit = ArgumentCaptor.forClass(EditMessageText.class);
        verify(sender, atLeast(0)).edit(edit.capture());
        return edit.getAllValues();
    }

    /** The ids of every message the executor deleted. */
    private List<Integer> deletedIds() {
        return mockingDetails(executor).getInvocations().stream()
            .map(invocation -> invocation.getArguments())
            .filter(arguments -> arguments.length == 1 && arguments[0] instanceof DeleteMessage)
            .map(arguments -> ((DeleteMessage) arguments[0]).getMessageId())
            .toList();
    }

    @BotCommand(value = "task", hidden = true)
    public static class TaskCommand {

        @CommandMethod(arguments = "{due}")
        public Response due(@Parameter(value = "due", rendering = @Rendering(name = "dueRenderer")) String due) {
            return Response.onCard(Screen.of(Text.of("Due " + due)));
        }
    }

    @BotCommand(value = "count", hidden = true)
    public static class CountCommand {

        @CommandMethod(arguments = "{count}")
        public Response count(@Parameter(value = "count", rendering = @Rendering(name = "dueRenderer")) Integer count) {
            return Response.onCard(Screen.of(Text.of("Count " + count)));
        }
    }

    @BotCommand(value = "sent", hidden = true)
    public static class SentCommand {

        @CommandMethod(arguments = "{due}")
        public Response due(@Parameter(value = "due", rendering = @Rendering(type = SentRenderer.class)) String due) {
            return Response.onCard(Screen.of(Text.of("Due " + due)));
        }
    }

    @BotCommand(value = "broken", hidden = true)
    public static class BrokenCommand {

        @CommandMethod(arguments = "{due}")
        public Response due(@Parameter(value = "due", rendering = @Rendering(name = "brokenRenderer")) String due) {
            return Response.empty();
        }
    }

    /** Asks on the card. */
    public static class DueRenderer implements ScreenParameterRenderer {

        @Override
        public Mono<Response> render(ParameterRequest request) {
            return Mono.just(Response.onCard(prompt(request)));
        }
    }

    /** Asks with a new message. */
    public static class SentRenderer implements ScreenParameterRenderer {

        @Override
        public Mono<Response> render(ParameterRequest request) {
            return Mono.just(Response.send(prompt(request)));
        }
    }
}

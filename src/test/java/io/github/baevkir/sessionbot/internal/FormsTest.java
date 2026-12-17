package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.CommandBuilder;
import io.github.baevkir.sessionbot.UpdateWrapper;
import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.annotation.Form;
import io.github.baevkir.sessionbot.annotation.OnCommand;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.annotation.Rendering;
import io.github.baevkir.sessionbot.annotation.RenderingOption;
import io.github.baevkir.sessionbot.error.BotAuthErrorHandler;
import io.github.baevkir.sessionbot.error.BotCommandErrorHandler;
import io.github.baevkir.sessionbot.error.BotCommandException;
import io.github.baevkir.sessionbot.error.ErrorHandler;
import io.github.baevkir.sessionbot.fixtures.FixtureCommandConfig;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.i18n.BotLabels;
import io.github.baevkir.sessionbot.render.ScreenParameterRenderer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.botapimethods.BotApiMethod;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendChatAction;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageReplyMarkup;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.ApiResponse;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import org.telegram.telegrambots.meta.generics.TelegramClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.Serializable;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A {@code @Form} record asked all at once, end to end through the update handler in a private chat. */
@SuppressWarnings("removal")
class FormsTest {

    private static final String TITLE = "send: Please provide the field 'Title'.";
    private static final String ASSIGNEE = "send: Please provide the field 'Assignee'.";
    private static final String DUE = "send: Please provide the field 'Due'. (Format: DATE)";

    private final AtomicInteger nextMessageId = new AtomicInteger(1001);
    private final List<PartialBotApiMethod<?>> calls = Collections.synchronizedList(new ArrayList<>());
    private final Set<Integer> refusedEdits = new HashSet<>();
    private AnnotationConfigApplicationContext springContext;
    private TelegramClient telegramClient;

    @BeforeEach
    void setUp() throws Exception {
        springContext = new AnnotationConfigApplicationContext();
        springContext.register(FixtureCommandConfig.class);
        springContext.registerBean(OnTaskCommands.class, OnTaskCommands::new);
        springContext.refresh();
        telegramClient = mock(TelegramClient.class);
        when(telegramClient.execute(any(BotApiMethod.class))).thenAnswer(invocation -> answer(invocation.getArgument(0)));
    }

    @AfterEach
    void tearDown() {
        springContext.close();
    }

    @Test
    void aFormAsksEveryMissingFieldAtOnce() {
        assertThat(run(Fixtures.commandWrapper("/task"))).containsExactly(TITLE, ASSIGNEE, DUE);
    }

    @Test
    void aFieldTheCommandAnsweredIsNotShown() {
        assertThat(run(Fixtures.commandWrapper("/task?Milk"))).containsExactly(ASSIGNEE, DUE);
    }

    @Test
    void aCommandWithoutFormAsksOneAtATime() {
        assertThat(run(Fixtures.commandWrapper("/plain"))).containsExactly(TITLE);
    }

    @Test
    void aTappedAnswerTurnsItsPromptIntoItsValue() {
        assertThat(run(Fixtures.commandWrapper("/task"), tap(2, 1002, "dad")))
            .containsExactly(TITLE, ASSIGNEE, DUE, "edit 1002: Assignee: Dad | Change=#at:1");
    }

    @Test
    void aTypedMessageGoesToTheFirstOpenTextField() {
        assertThat(run(Fixtures.commandWrapper("/task"), typed(2, "Buy milk")))
            .containsExactly(TITLE, ASSIGNEE, DUE, "edit 1001: Title: Buy milk | Change=#at:0");
    }

    @Test
    void withNoTextFieldOpenATypedMessageGoesToTheFirstOpenField() {
        assertThat(run(Fixtures.commandWrapper("/task"), reply(2, 1001, "Buy milk"), typed(3, "dad")))
            .containsExactly(TITLE, ASSIGNEE, DUE, "edit 1001: Title: Buy milk | Change=#at:0",
                "edit 1002: Assignee: Dad | Change=#at:1");
    }

    @Test
    void aRepliedAnswerShowsAsGiven() {
        assertThat(run(Fixtures.commandWrapper("/task"), reply(2, 1001, "a<b")))
            .containsExactly(TITLE, ASSIGNEE, DUE, "edit 1001: Title: a&lt;b | Change=#at:0");
    }

    @Test
    void aSkippedFieldShowsADash() {
        assertThat(run(Fixtures.commandWrapper("/task"), tap(2, 1003, "#skip:2")))
            .containsExactly(TITLE, ASSIGNEE, DUE, "edit 1003: Due: — | Change=#at:2");
    }

    @Test
    void aReplyToAValueChangesIt() {
        assertThat(run(Fixtures.commandWrapper("/task"), tap(2, 1002, "dad"), reply(3, 1002, "mom")))
            .containsExactly(TITLE, ASSIGNEE, DUE, "edit 1002: Assignee: Dad | Change=#at:1",
                "edit 1002: Assignee: Mom | Change=#at:1");
    }

    @Test
    void aSkipBeforeAnyAnswerLeavesTheOtherFieldsOpen() {
        assertThat(run(Fixtures.commandWrapper("/task"), tap(2, 1003, "#skip:2"), reply(3, 1002, "dad")))
            .containsExactly(TITLE, ASSIGNEE, DUE, "edit 1003: Due: — | Change=#at:2",
                "edit 1002: Assignee: Dad | Change=#at:1");
    }

    @Test
    void aFieldSkippedBeforeTheLastAnswerStaysSkipped() {
        assertThat(run(Fixtures.commandWrapper("/task"), tap(2, 1003, "#skip:2"), reply(3, 1001, "Milk"),
            tap(4, 1002, "dad")))
            .contains("send: task:Milk/dad/null");
    }

    @Test
    void aSkippedOptionalChoiceIsNullOnceTheFormRuns() {
        assertThat(run(Fixtures.commandWrapper("/sized"), tap(2, 1001, "#skip:0"), reply(3, 1002, "hi")))
            .contains("send: sized:null/hi");
    }

    @Test
    void aSkippedOptionalTextIsNullOnceTheFormRuns() {
        assertThat(run(Fixtures.commandWrapper("/maybe"), tap(2, 1001, "#skip:0"), reply(3, 1002, "x")))
            .contains("send: maybe:null/x");
    }

    @Test
    void aTypedAnswerAfterLeavingTheFormGoesToTheBranchsQuestion() {
        assertThat(run(Fixtures.commandWrapper("/mixed?new"), tap(2, 1001, "list#at:0"), typed(3, "abc")))
            .contains("send: list:abc");
    }

    @Test
    void aBooleanFieldShowsYesOrNo() {
        assertThat(run(Fixtures.commandWrapper("/confirm"), tap(2, 1001, "true")))
            .containsExactly("send: Please provide the field 'Urgent'.", "send: Please provide the field 'Note'.",
                "edit 1001: Urgent: Yes | Change=#at:0");
    }

    @Test
    void skipInAFormSkipsItsOwnFieldOnly() {
        assertThat(run(Fixtures.commandWrapper("/maybe"), tap(2, 1002, "#skip:1")))
            .containsExactly("send: Please provide the field 'First'.", "send: Please provide the field 'Second'.",
                "edit 1002: Second: — | Change=#at:1");
    }

    @Test
    void theFormRunsOnceEveryFieldIsAnsweredOrSkipped() {
        var described = run(Fixtures.commandWrapper("/task"), reply(2, 1001, "Buy milk"), tap(3, 1002, "dad"),
            tap(4, 1003, "#skip:2"));

        assertThat(described).contains("send: task:Buy milk/dad/null");
        assertThat(described.subList(described.indexOf("send: task:Buy milk/dad/null") + 1, described.size()))
            .containsExactlyInAnyOrder("delete 1001", "delete 1002", "delete 1003", "delete 102");
    }

    @Test
    void aFormWhoseFieldsAreAllAnsweredRunsAtOnce() {
        assertThat(run(Fixtures.commandWrapper("/task?Milk&dad&2026-12-24")))
            .containsExactly("send: task:Milk/dad/2026-12-24");
    }

    @Test
    void aParameterBetweenTheFieldsIsAskedAfterTheForm() {
        assertThat(run(Fixtures.commandWrapper("/note"), reply(2, 1001, "Buy milk"), reply(3, 1002, "dad")))
            .containsExactly(TITLE, ASSIGNEE, "edit 1001: Title: Buy milk | Change=#at:0",
                "edit 1002: Assignee: dad | Change=#at:2", "send: Please provide the field 'Note'.");
    }

    @Test
    void aParameterBeforeTheFormIsAskedFirst() {
        assertThat(run(Fixtures.commandWrapper("/first"), reply(2, 1001, "hi")))
            .containsExactly("send: Please provide the field 'Note'.", TITLE, ASSIGNEE);
    }

    @Test
    void twoFormsAreAskedOneAfterTheOther() {
        assertThat(run(Fixtures.commandWrapper("/two"), reply(2, 1001, "x"), reply(3, 1002, "y")))
            .containsExactly("send: Please provide the field 'A'.", "send: Please provide the field 'B'.",
                "edit 1001: A: x | Change=#at:0", "edit 1002: B: y | Change=#at:1",
                "send: Please provide the field 'C'.", "send: Please provide the field 'D'.");
    }

    @Test
    void aValueShowsTheOptionsLabel() {
        assertThat(run(Fixtures.commandWrapper("/choice"), tap(2, 1001, "SMALL"), tap(3, 1002, "y")))
            .containsExactly("send: Please provide the field 'Size'.", "send: Please provide the field 'Sure'.",
                "send: Please provide the field 'Note'.", "edit 1001: Size: Small | Change=#at:0",
                "edit 1002: Sure: Yes | Change=#at:1");
    }

    @Test
    void aRefusedValueEditStillCountsTheAnswer() {
        refusedEdits.add(1002);

        assertThat(run(Fixtures.commandWrapper("/task"), tap(2, 1002, "dad"), reply(3, 1001, "Buy milk"),
            tap(4, 1003, "#skip:2")))
            .contains("send: task:Buy milk/dad/null");
    }

    @Test
    void aFormBehindALiteralShowsItsFields() {
        assertThat(run(Fixtures.commandWrapper("/drop?deliver"), reply(2, 1001, "Main"), reply(3, 1002, "home")))
            .startsWith("send: Please provide the field 'Street'.", "send: Please provide the field 'Note'.")
            .contains("send: drop:Main/home");
    }

    @Test
    void anOnCommandMethodAsksItsFormAtOnce() {
        assertThat(run(Fixtures.commandWrapper("/ontask"))).containsExactly(TITLE, ASSIGNEE, DUE);
    }

    @Test
    void changeAsksTheFieldAgainAtTheBottom() {
        var described = run(Fixtures.commandWrapper("/task"), tap(2, 1002, "dad"), tap(3, 1002, "#at:1"),
            reply(4, 1001, "Buy milk"), tap(5, 1003, "#skip:2"), tap(6, 1004, "mom"));

        assertThat(described.subList(0, 9)).containsExactly(TITLE, ASSIGNEE, DUE,
            "edit 1002: Assignee: Dad | Change=#at:1", ASSIGNEE, "delete 1002",
            "edit 1001: Title: Buy milk | Change=#at:0", "edit 1003: Due: — | Change=#at:2",
            "send: task:Buy milk/mom/null");
    }

    @Test
    void aCalendarPageTurnRendersOnlyItsField() {
        var nextMonth = CommandBuilder.create()
            .addParam("date-renderer-date", "2027-01-01")
            .addParam("date-renderer-continue")
            .build();

        assertThat(run(Fixtures.commandWrapper("/task"), tap(2, 1003, nextMonth)))
            .containsExactly(TITLE, ASSIGNEE, DUE, "keyboard 1003");
    }

    @Test
    void aRejectedAnswerIsAskedAgainForItsFieldAtTheBottom() {
        assertThat(run(Fixtures.commandWrapper("/task"), reply(2, 1002, "zzz")))
            .containsExactly(TITLE, ASSIGNEE, DUE,
                "send: Please choose one of the options for the field 'Assignee'.", "delete 1002");
    }

    @Test
    void aRejectedReplyToAValueReplacesTheValue() {
        assertThat(run(Fixtures.commandWrapper("/task"), tap(2, 1002, "dad"), reply(3, 1002, "zzz")))
            .containsExactly(TITLE, ASSIGNEE, DUE, "edit 1002: Assignee: Dad | Change=#at:1",
                "send: Please choose one of the options for the field 'Assignee'.", "delete 1002");
    }

    @Test
    void aMessageDeletedDuringTheFormIsNotDeletedAgain() {
        var described = run(Fixtures.commandWrapper("/task"), tap(2, 1002, "dad"), tap(3, 1002, "#at:1"),
            reply(4, 1001, "Buy milk"), tap(5, 1003, "#skip:2"), tap(6, 1004, "mom"));

        assertThat(described).containsOnlyOnce("delete 1002");
        assertThat(described.subList(described.indexOf("send: task:Buy milk/mom/null") + 1, described.size()))
            .containsExactlyInAnyOrder("delete 1001", "delete 1003", "delete 1004", "delete 104");
    }

    @Test
    void aRefreshShowsTheFormAnew() {
        var described = run(Fixtures.commandWrapper("/task?Milk"), tap(2, 1001, "#refreshContext"),
            tap(3, 1003, "dad"), tap(4, 1004, "#skip:2"));

        assertThat(described.subList(0, 6)).containsExactly(ASSIGNEE, DUE, ASSIGNEE, DUE,
            "edit 1003: Assignee: Dad | Change=#at:1", "send: task:Milk/dad/null");
        assertThat(described.subList(6, described.size()))
            .containsExactlyInAnyOrder("delete 1001", "delete 1002", "delete 1003", "delete 1004");
    }

    @Test
    void aScreenRendererFoundOnlyWhenAskedFailsTheCommand() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(FixtureCommandConfig.class);
            context.registerBean("dueScreen", ScreenParameterRenderer.class, () -> request -> Mono.empty());
            context.refresh();
            var command = new DispatcherBotCommand(new ScreenFieldCommand(), context, false);
            var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/screenfield"));

            assertThatThrownBy(() -> Flux.from(command.process(conversation)).blockLast())
                .isInstanceOf(BotCommandException.class)
                .hasRootCauseMessage("Command 'screenfield': the form field 'due' has a ScreenParameterRenderer, "
                    + "which a form cannot show");
        }
    }

    /** Runs the updates as one chat's stream and describes the calls Telegram got, but tap answers and typing. */
    private List<String> run(UpdateWrapper... updates) {
        handler().handleUpdates(Flux.just(updates)).collectList().block(Duration.ofSeconds(5));
        synchronized (calls) {
            return calls.stream()
                .filter(call -> !(call instanceof AnswerCallbackQuery) && !(call instanceof SendChatAction))
                .map(FormsTest::describe)
                .toList();
        }
    }

    private TelegramUpdateHandler handler() {
        var labels = springContext.getBean(BotLabels.class);
        List<RegisteredCommand> commands = new ArrayList<>(List.of(
            command(new TaskCommand()), command(new PlainCommand()), command(new NoteCommand()),
            command(new FirstCommand()), command(new TwoFormsCommand()), command(new MaybeCommand()),
            command(new ChoiceCommand()), command(new SizedCommand()), command(new MixedCommand()),
            command(new ConfirmCommand())));
        try {
            commands.add(new MethodCommand(springContext.getBean(OnTaskCommands.class), "ontask",
                List.of(OnTaskCommands.class.getMethod("create", NewTask.class, String.class)), springContext, true));
            commands.add(new MethodCommand(new DropCommands(), "drop",
                List.of(DropCommands.class.getMethod("drop", DropForm.class, String.class)), springContext, true));
        } catch (NoSuchMethodException ex) {
            throw new IllegalStateException(ex);
        }
        var commandsFactory = new CommandsFactory(new HelpCommand(commands, labels), commands);
        commandsFactory.start();
        var errorHandlerFactory = new ErrorHandlerFactory(List.<ErrorHandler<?>>of(
            new BotCommandErrorHandler(Fixtures.labels(Locale.ENGLISH)),
            new BotAuthErrorHandler(Fixtures.labels(Locale.ENGLISH))));
        errorHandlerFactory.init();
        var executor = new TelegramClientMessageExecutor(telegramClient, errorHandlerFactory);
        return new TelegramUpdateHandler(commandsFactory, context -> Mono.just(true), executor,
            List.of(), List.of(), List.of(), List.of(), List.of(),
            new HelpGuardDeniedHandler(commandsFactory.getHelpCommand()), null, List.of(), List.of(),
            new DeletionTimers(new ExecutorMessageSender(executor), Schedulers.parallel()),
            new CallbackAnswers(executor, Duration.ofSeconds(30), Schedulers.parallel()));
    }

    private DispatcherBotCommand command(Object bean) {
        return new DispatcherBotCommand(bean, springContext);
    }

    /** Telegram's answer: a sent or edited message carrying its inline keyboard, {@code true} for anything else. */
    private Serializable answer(BotApiMethod<?> method) throws TelegramApiRequestException {
        calls.add(method);
        if (method instanceof SendMessage send) {
            var message = Fixtures.message(Fixtures.CHAT_ID, nextMessageId.getAndIncrement(), send.getText());
            if (send.getReplyMarkup() instanceof InlineKeyboardMarkup keyboard) {
                message.setReplyMarkup(keyboard);
            }
            return message;
        }
        if (method instanceof EditMessageText edit) {
            if (refusedEdits.contains(edit.getMessageId())) {
                throw new TelegramApiRequestException("Error executing", ApiResponse.builder()
                    .ok(false).errorCode(400).errorDescription("Bad Request: message can't be edited").build());
            }
            var message = Fixtures.message(Fixtures.CHAT_ID, edit.getMessageId(), edit.getText());
            message.setReplyMarkup(edit.getReplyMarkup());
            return message;
        }
        if (method instanceof EditMessageReplyMarkup edit) {
            var message = Fixtures.message(Fixtures.CHAT_ID, edit.getMessageId(), "picking");
            message.setReplyMarkup(edit.getReplyMarkup());
            return message;
        }
        return Boolean.TRUE;
    }

    private static String describe(PartialBotApiMethod<?> call) {
        return switch (call) {
            case SendMessage send -> "send: " + send.getText().replaceAll("Format: \\d{4}-\\d{2}-\\d{2}", "Format: DATE");
            case EditMessageText edit -> "edit " + edit.getMessageId() + ": " + edit.getText() + buttons(edit.getReplyMarkup());
            case EditMessageReplyMarkup edit -> "keyboard " + edit.getMessageId();
            case DeleteMessage delete -> "delete " + delete.getMessageId();
            default -> call.getClass().getSimpleName();
        };
    }

    private static String buttons(InlineKeyboardMarkup keyboard) {
        if (keyboard == null) {
            return "";
        }
        return " | " + keyboard.getKeyboard().stream()
            .flatMap(List::stream)
            .map(button -> button.getText() + "=" + button.getCallbackData())
            .collect(Collectors.joining(", "));
    }

    static UpdateWrapper tap(int updateId, int messageId, String data) {
        return Fixtures.answerWrapper(updateId, messageId, data);
    }

    static UpdateWrapper reply(int updateId, int repliedToMessageId, String text) {
        return Fixtures.wrap(Fixtures.replyUpdate(updateId, Fixtures.CHAT_ID, 100 + updateId, text, repliedToMessageId));
    }

    static UpdateWrapper typed(int updateId, String text) {
        return Fixtures.wrap(Fixtures.messageUpdate(updateId, Fixtures.CHAT_ID, 100 + updateId, text));
    }

    private static SendMessage sent(String chatId, String text) {
        return SendMessage.builder().chatId(chatId).text(text).build();
    }

    @Form
    public record NewTask(@Parameter(displayName = "Title") String title,
                          @Parameter(displayName = "Assignee", rendering = @Rendering(options = {
                              @RenderingOption(value = "mom", displayValue = "Mom"),
                              @RenderingOption(value = "dad", displayValue = "Dad")}, onlyOptions = true)) String assignee,
                          @Parameter(displayName = "Due", required = false) LocalDate due) {
    }

    public record PlainTask(@Parameter(displayName = "Title") String title,
                            @Parameter(displayName = "Assignee") String assignee) {
    }

    @Form
    public record Pair(@Parameter(displayName = "Title") String title,
                       @Parameter(displayName = "Assignee") String assignee) {
    }

    @Form
    public record FirstHalf(@Parameter(displayName = "A") String alpha, @Parameter(displayName = "B") String beta) {
    }

    @Form
    public record SecondHalf(@Parameter(displayName = "C") String gamma, @Parameter(displayName = "D") String delta) {
    }

    @Form
    public record Maybe(@Parameter(displayName = "First", required = false) String first,
                        @Parameter(displayName = "Second", required = false) String second) {
    }

    @Form
    public record Choice(@Parameter(displayName = "Size") Size size,
                         @Parameter(displayName = "Sure", rendering = @Rendering(options =
                             @RenderingOption(value = "y", displayValue = "{button.yes}"))) String sure,
                         @Parameter(displayName = "Note") String note) {
    }

    @Form
    public record SizedNote(@Parameter(displayName = "Size", required = false) Size size,
                            @Parameter(displayName = "Note") String note) {
    }

    @Form
    public record Confirmation(@Parameter(displayName = "Urgent") Boolean urgent,
                               @Parameter(displayName = "Note") String note) {
    }

    @Form
    public record ScreenField(@Parameter(rendering = @Rendering(name = "dueScreen")) String due) {
    }

    public enum Size {
        SMALL("Small"), LARGE("Large");

        private final String label;

        Size(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    @BotCommand(value = "task", description = "Task")
    public static class TaskCommand {

        @CommandMethod(arguments = "{title}&{assignee}&{due}")
        public SendMessage create(NewTask task, String chatId) {
            return sent(chatId, "task:" + task.title() + "/" + task.assignee() + "/" + task.due());
        }
    }

    @BotCommand(value = "plain", description = "Plain")
    public static class PlainCommand {

        @CommandMethod(arguments = "{title}&{assignee}")
        public SendMessage create(PlainTask task, String chatId) {
            return sent(chatId, "plain:" + task.title());
        }
    }

    @BotCommand(value = "note", description = "Note")
    public static class NoteCommand {

        @CommandMethod(arguments = "{title}&{note}&{assignee}")
        public SendMessage create(Pair pair, @Parameter(value = "note", displayName = "Note") String note,
                                  String chatId) {
            return sent(chatId, "note:" + pair.title() + "/" + note);
        }
    }

    @BotCommand(value = "first", description = "First")
    public static class FirstCommand {

        @CommandMethod(arguments = "{note}&{title}&{assignee}")
        public SendMessage create(@Parameter(value = "note", displayName = "Note") String note, Pair pair,
                                  String chatId) {
            return sent(chatId, "first:" + note + "/" + pair.title());
        }
    }

    @BotCommand(value = "two", description = "Two")
    public static class TwoFormsCommand {

        @CommandMethod(arguments = "{alpha}&{beta}&{gamma}&{delta}")
        public SendMessage create(FirstHalf first, SecondHalf second, String chatId) {
            return sent(chatId, "two:" + first.alpha() + second.delta());
        }
    }

    @BotCommand(value = "maybe", description = "Maybe")
    public static class MaybeCommand {

        @CommandMethod(arguments = "{first}&{second}")
        public SendMessage create(Maybe maybe, String chatId) {
            return sent(chatId, "maybe:" + maybe.first() + "/" + maybe.second());
        }
    }

    @BotCommand(value = "choice", description = "Choice")
    public static class ChoiceCommand {

        @CommandMethod(arguments = "{size}&{sure}&{note}")
        public SendMessage create(Choice choice, String chatId) {
            return sent(chatId, "choice:" + choice.size());
        }
    }

    @BotCommand(value = "sized", description = "Sized")
    public static class SizedCommand {

        @CommandMethod(arguments = "{size}&{note}")
        public SendMessage create(SizedNote sized, String chatId) {
            return sent(chatId, "sized:" + sized.size() + "/" + sized.note());
        }
    }

    @BotCommand(value = "mixed", description = "Mixed")
    public static class MixedCommand {

        @CommandMethod(arguments = "new&{title}&{assignee}")
        public SendMessage create(Pair pair, String chatId) {
            return sent(chatId, "new:" + pair.title());
        }

        @CommandMethod(arguments = "list&{filter}")
        public SendMessage list(@Parameter(value = "filter", displayName = "Filter") String filter, String chatId) {
            return sent(chatId, "list:" + filter);
        }
    }

    @BotCommand(value = "confirm", description = "Confirm")
    public static class ConfirmCommand {

        @CommandMethod(arguments = "{urgent}&{note}")
        public SendMessage create(Confirmation confirmation, String chatId) {
            return sent(chatId, "confirm:" + confirmation.urgent());
        }
    }

    @BotCommand(value = "screenfield", hidden = true)
    public static class ScreenFieldCommand {

        @CommandMethod(arguments = "{due}")
        public SendMessage create(ScreenField field, String chatId) {
            return sent(chatId, "due:" + field.due());
        }
    }

    public static class OnTaskCommands {

        @OnCommand(value = "ontask", description = "On task")
        public SendMessage create(NewTask task, String chatId) {
            return sent(chatId, "ontask:" + task.title());
        }
    }

    @Form
    public record DropForm(@Parameter(displayName = "Street") String street,
                           @Parameter(displayName = "Note") String note) {
    }

    public static class DropCommands {

        @OnCommand(value = "drop", description = "Drop", arguments = "deliver&{street}&{note}")
        public SendMessage drop(DropForm form, String chatId) {
            return sent(chatId, "drop:" + form.street() + "/" + form.note());
        }
    }
}

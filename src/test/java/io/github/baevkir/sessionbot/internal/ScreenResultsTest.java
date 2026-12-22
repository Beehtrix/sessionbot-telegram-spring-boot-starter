package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.MessageExecutor;
import io.github.baevkir.sessionbot.MessageSender;
import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.fixtures.FixtureCommandConfig;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.i18n.BotLabels;
import io.github.baevkir.sessionbot.screen.Response;
import io.github.baevkir.sessionbot.screen.Screen;
import io.github.baevkir.sessionbot.text.Text;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A command returning a screen or a response, end to end through the update handler. */
@SuppressWarnings("removal")
class ScreenResultsTest {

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
        springContext.registerBean(CardCommand.class, CardCommand::new);
        springContext.registerBean(ResponseExecutor.class, () -> {
            var labels = springContext.getBean(BotLabels.class);
            var renderer = new ScreenRenderer(labels, type -> true);
            return new ResponseExecutor(renderer, new MessageScreenSender(sender, renderer), sender, labels);
        });
        springContext.refresh();
    }

    @AfterEach
    void tearDown() {
        springContext.close();
    }

    @Test
    void aCommandReturningAScreenEditsTheCard() {
        run(handler(Duration.ofSeconds(30)), "/card");

        var edit = ArgumentCaptor.forClass(EditMessageText.class);
        verify(sender).edit(edit.capture());
        assertThat(edit.getValue().getMessageId()).isEqualTo(100);
        assertThat(edit.getValue().getText()).isEqualTo("Card");
    }

    @Test
    void theToastClaimsTheTap() {
        run(handler(Duration.ofSeconds(30)), "/card?toast");

        assertThat(answers()).singleElement().satisfies(answer -> {
            assertThat(answer.getCallbackQueryId()).isEqualTo("cb-1");
            assertThat(answer.getText()).isEqualTo("Saved");
        });
        verify(sender, atLeastOnce()).edit(any());
    }

    @Test
    void aToastAfterTheDeadlineIsShownAsAMessage() {
        run(handler(Duration.ZERO), "/card?late");

        assertThat(answers()).singleElement().satisfies(answer -> assertThat(answer.getText()).isNull());
        assertThat(mockingDetails(executor).getInvocations()).anySatisfy(invocation ->
            assertThat(invocation.getArguments()).singleElement().isInstanceOfSatisfying(SendMessage.class,
                send -> assertThat(send.getText()).isEqualTo("Late")));
    }

    private TelegramUpdateHandler handler(Duration answerTimeout) {
        List<RegisteredCommand> commands = List.of(new DispatcherBotCommand(springContext.getBean(CardCommand.class), springContext));
        var commandsFactory = new CommandsFactory(new HelpCommand(commands, springContext.getBean(BotLabels.class)), commands);
        commandsFactory.start();
        return new TelegramUpdateHandler(commandsFactory, context -> Mono.just(true), executor,
            List.of(), List.of(), List.of(), List.of(), List.of(),
            new HelpGuardDeniedHandler(commandsFactory.getHelpCommand()), null, List.of(), List.of(),
            new DeletionTimers(sender, Schedulers.parallel()),
            new CallbackAnswers(executor, answerTimeout, Schedulers.parallel()));
    }

    private static void run(TelegramUpdateHandler handler, String wire) {
        handler.handleUpdates(Flux.just(Fixtures.buttonCommandWrapper(wire))).collectList().block(Duration.ofSeconds(5));
    }

    /** Every AnswerCallbackQuery the executor got, through execute or executeOrThrow. */
    private List<AnswerCallbackQuery> answers() {
        return mockingDetails(executor).getInvocations().stream()
            .map(invocation -> invocation.getArguments())
            .filter(arguments -> arguments.length == 1 && arguments[0] instanceof AnswerCallbackQuery)
            .map(arguments -> (AnswerCallbackQuery) arguments[0])
            .toList();
    }

    @BotCommand(value = "card", hidden = true)
    public static class CardCommand {

        private static final Screen CARD = Screen.of(Text.of("Card"));

        @CommandMethod
        public Screen show() {
            return CARD;
        }

        @CommandMethod(arguments = "toast")
        public Response toast() {
            return Response.onCard(CARD).toast("Saved");
        }

        @CommandMethod(arguments = "late")
        public Mono<Response> late() {
            return Mono.delay(Duration.ofMillis(300)).thenReturn(Response.empty().toast("Late"));
        }
    }
}

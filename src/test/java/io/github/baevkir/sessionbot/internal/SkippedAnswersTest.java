package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.fixtures.FixtureCommandConfig;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import reactor.core.publisher.Flux;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** A skipped optional parameter stays skipped, and {@code null}, on the steps after its Skip. */
@SuppressWarnings("removal")
class SkippedAnswersTest {

    private AnnotationConfigApplicationContext springContext;

    @BeforeEach
    void setUp() {
        springContext = new AnnotationConfigApplicationContext(FixtureCommandConfig.class);
    }

    @AfterEach
    void tearDown() {
        springContext.close();
    }

    @Test
    void aSkippedOptionalDateIsNotAskedAgainOnceALaterAnswerComes() {
        assertThat(skipThenAnswer(new DueCommand(), "/due")).containsExactly("due:null/hi");
    }

    @Test
    void aSkippedOptionalChoiceDoesNotFailALaterStep() {
        assertThat(skipThenAnswer(new SizeCommand(), "/size")).containsExactly("size:null/hi");
    }

    @Test
    void aSkippedOptionalTextIsNullOnALaterStep() {
        assertThat(skipThenAnswer(new LabelCommand(), "/label")).containsExactly("label:null/hi");
    }

    /** Opens the command, taps Skip on its first prompt, replies "hi" to the second; the texts of that last step. */
    private List<String> skipThenAnswer(Object bean, String commandText) {
        var command = new DispatcherBotCommand(bean, springContext);
        var conversation = ConversationState.forCommand(Fixtures.commandWrapper(commandText));
        step(command, conversation, 1001);
        conversation.addUpdate(Fixtures.answerWrapper(2, 1001, "#skip:0"));
        step(command, conversation, 1002);
        conversation.addUpdate(Fixtures.wrap(Fixtures.replyUpdate(3, Fixtures.CHAT_ID, 103, "hi", 1002)));
        return step(command, conversation, 1003);
    }

    /** Runs one step and records the prompt it sent, as the update handler does, under {@code promptId}. */
    private static List<String> step(DispatcherBotCommand command, ConversationState conversation, int promptId) {
        var texts = Flux.from(command.process(conversation))
            .ofType(SendMessage.class)
            .map(SendMessage::getText)
            .collectList()
            .block();
        if (conversation.getState() == ContextState.progress) {
            conversation.addQuestionMessage(Fixtures.message(Fixtures.CHAT_ID, promptId, "prompt"));
        }
        return texts;
    }

    private static SendMessage sent(String chatId, String text) {
        return SendMessage.builder().chatId(chatId).text(text).build();
    }

    public enum Size { SMALL, LARGE }

    @BotCommand(value = "due", description = "Due")
    public static class DueCommand {

        @CommandMethod(arguments = "{due}&{note}")
        public SendMessage run(@Parameter(value = "due", required = false) LocalDate due,
                               @Parameter("note") String note, String chatId) {
            return sent(chatId, "due:" + due + "/" + note);
        }
    }

    @BotCommand(value = "size", description = "Size")
    public static class SizeCommand {

        @CommandMethod(arguments = "{size}&{note}")
        public SendMessage run(@Parameter(value = "size", required = false) Size size,
                               @Parameter("note") String note, String chatId) {
            return sent(chatId, "size:" + size + "/" + note);
        }
    }

    @BotCommand(value = "label", description = "Label")
    public static class LabelCommand {

        @CommandMethod(arguments = "{label}&{note}")
        public SendMessage run(@Parameter(value = "label", required = false) String label,
                               @Parameter("note") String note, String chatId) {
            return sent(chatId, "label:" + label + "/" + note);
        }
    }
}

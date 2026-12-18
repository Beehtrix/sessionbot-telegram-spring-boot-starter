package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.MessageRef;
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
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** What a conversation deletes when its command has run, with kept prompts among its prompts. */
@SuppressWarnings("removal")
class KeptMessagesTest {

    private static final String CHAT = String.valueOf(Fixtures.CHAT_ID);

    private AnnotationConfigApplicationContext context;
    private DispatcherBotCommand command;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext(FixtureCommandConfig.class);
        command = new DispatcherBotCommand(new KeepCommand(), context);
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    void aKeptPromptIsNotDeletedWhenTheCommandEnds() {
        var conversation = waiting(ConversationState.forCommand(Fixtures.buttonCommandWrapper("/keep")));
        conversation.addKeptPrompt(MessageRef.chat(CHAT, 100));
        conversation.addUpdate(Fixtures.answerWrapper(2, 100, "today"));

        assertThat(deletedIds(conversation)).doesNotContain(100);
    }

    @Test
    void aSentPromptIsStillDeletedWhenTheCommandEnds() {
        var conversation = waiting(ConversationState.forCommand(Fixtures.commandWrapper("/keep")));
        conversation.addQuestionMessage(Fixtures.message(Fixtures.CHAT_ID, 200, "Due?"));
        conversation.addUpdate(Fixtures.answerWrapper(2, 200, "today"));

        assertThat(deletedIds(conversation)).contains(200);
    }

    @Test
    void anUntouchedOpeningCardTappedLaterIsDeletedAsBefore() {
        var conversation = waiting(ConversationState.forCommand(Fixtures.buttonCommandWrapper("/keep")));
        conversation.addQuestionMessage(Fixtures.message(Fixtures.CHAT_ID, 200, "Due?"));
        conversation.addUpdate(Fixtures.answerWrapper(2, 100, "today"));

        assertThat(deletedIds(conversation)).contains(100, 200);
    }

    private static ConversationState waiting(ConversationState conversation) {
        return conversation.asking(new AskedParameter("due", 0)).startProgress();
    }

    private List<Integer> deletedIds(ConversationState conversation) {
        var results = Flux.from(command.process(conversation)).collectList().block();
        assertThat(conversation.getState()).isEqualTo(ContextState.close);
        return results.stream()
            .filter(DeleteMessage.class::isInstance)
            .map(delete -> ((DeleteMessage) delete).getMessageId())
            .toList();
    }

    @BotCommand(value = "keep", description = "Keep")
    public static class KeepCommand {

        @CommandMethod(arguments = "{due}")
        public SendMessage due(@Parameter("due") String due, String chatId) {
            return SendMessage.builder().chatId(chatId).text(due).build();
        }
    }
}

package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.UpdateWrapper;
import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.annotation.Rendering;
import io.github.baevkir.sessionbot.annotation.RenderingOption;
import io.github.baevkir.sessionbot.fixtures.FixtureCommandConfig;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Answers placed by position in commands whose templates differ in length, step by step. */
@SuppressWarnings("removal")
class AnswerPositionsTest {

    private AnnotationConfigApplicationContext context;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext(FixtureCommandConfig.class);
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    void aCorrectedLastAnswerReachesTheMethodThatAskedIt() {
        var shop = command(new ShopCommand());
        var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/shop?xl"));

        assertThat(step(shop, conversation, 1001)).singleElement().asString().contains("choose one of the options");
        conversation.addUpdate(typed(2, "m"));
        assertThat(step(shop, conversation, 1002)).containsExactly("size:m");
    }

    @Test
    void aCorrectedAnswerReachesTheLongerOverload() {
        var cart = command(new CartCommand());
        var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/cart?book&abc"));

        assertThat(step(cart, conversation, 1001)).singleElement().asString().contains("'count'");
        conversation.addUpdate(typed(2, "3"));
        assertThat(step(cart, conversation, 1002)).containsExactly("many:bookx3");
    }

    @Test
    void anOpeningPositionPastEveryTemplateIsIgnored() {
        var wizard = command(new WizardCommand());
        var conversation = ConversationState.forCommand(Fixtures.buttonCommandWrapper("/wiz?x#at:9"));

        assertThat(step(wizard, conversation, 1001)).singleElement().asString().contains("'first'");
        assertThat(conversation.getAnswers()).isEmpty();
    }

    @Test
    void anOpeningPositionAtTheEndOfTheIntRangeKeepsNoAnswer() {
        var conversation = ConversationState.forCommand(Fixtures.buttonCommandWrapper("/wiz?x#at:2147483647"));

        assertThat(conversation.getAnswers()).isEmpty();
    }

    @Test
    void aLaterTapsPositionAtTheEndOfTheIntRangeIsLeftOutOfTheAnswers() {
        var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/wiz?a"));
        conversation.addUpdate(Fixtures.answerWrapper(2, 555, "x#at:2147483647"));

        assertThat(conversation.getAnswers()).containsExactly("a");
    }

    @Test
    void aPositionPastTheMatchedMethodIsIgnored() {
        var trip = command(new TripCommand());
        var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/trip"));

        assertThat(step(trip, conversation, 1001)).singleElement().asString().contains("'date'");
        conversation.addUpdate(Fixtures.answerWrapper(2, 555, "x#at:4"));
        assertThat(step(trip, conversation, 1002)).singleElement().asString().contains("'date'");
        conversation.addUpdate(typed(3, "2026-12-24"));
        assertThat(step(trip, conversation, 1003)).singleElement().asString().contains("'note'");
        conversation.addUpdate(typed(4, "hello"));
        assertThat(step(trip, conversation, 1004)).containsExactly("trip:2026-12-24/hello");
    }

    @Test
    void aSkipPastTheMatchedMethodLeavesNoAnswer() {
        var trip = command(new TripCommand());
        var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/trip"));

        step(trip, conversation, 1001);
        conversation.addUpdate(Fixtures.answerWrapper(2, 555, "#skip:4"));
        step(trip, conversation, 1002);
        conversation.addUpdate(typed(3, "2026-12-24"));
        assertThat(step(trip, conversation, 1003)).singleElement().asString().contains("'note'");
        conversation.addUpdate(typed(4, "hello"));
        assertThat(step(trip, conversation, 1004)).containsExactly("trip:2026-12-24/hello");
    }

    @Test
    void aRefreshWithAnAnswerStartsFromTheOpeningCommand() {
        var wizard = command(new WizardCommand());
        var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/wiz"));
        step(wizard, conversation, 1001);
        conversation.addUpdate(typed(2, "a"));
        step(wizard, conversation, 1002);
        conversation.addUpdate(typed(3, "b"));
        step(wizard, conversation, 1003);

        var refreshed = conversation.refresh(Fixtures.answerWrapper(4, 1003, "z#refreshContext"));
        assertThat(step(wizard, refreshed, 1004)).singleElement().asString().contains("'second'");
        refreshed.addUpdate(typed(5, "y"));
        step(wizard, refreshed, 1005);
        refreshed.addUpdate(typed(6, "w"));
        assertThat(step(wizard, refreshed, 1006)).containsExactly("wiz:z/y/w");
    }

    @Test
    void theUnsupportedOptionsTextLeavesOutTheGaps() {
        var trip = command(new TripCommand());
        var conversation = ConversationState.forCommand(Fixtures.buttonCommandWrapper("/trip?x#at:2"));

        assertThat(step(trip, conversation, 1001)).singleElement().asString()
            .contains("x are not supported").doesNotContain("null");
    }

    @Test
    void aSkipClearsItsAnswerBeforeTheStepRuns() {
        var optional = command(new OptionalCommand());
        var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/opt?zz&keep&done"));

        assertThat(step(optional, conversation, 1001)).singleElement().asString()
            .contains("choose one of the options");
        conversation.addUpdate(Fixtures.answerWrapper(2, 1001, "#skip:1"));
        assertThat(step(optional, conversation, 1002)).containsExactly("opt:null/null/done");
    }

    private DispatcherBotCommand command(Object bean) {
        return new DispatcherBotCommand(bean, context);
    }

    /** Runs one step and, when it asks something, records its prompt as message {@code promptId}. */
    private static List<String> step(DispatcherBotCommand command, ConversationState conversation, int promptId) {
        var texts = Flux.from(command.process(conversation))
            .ofType(SendMessage.class)
            .map(SendMessage::getText)
            .collectList()
            .block();
        if (conversation.getState() == ContextState.progress) {
            conversation.addQuestionMessage(Fixtures.message(Fixtures.CHAT_ID, promptId, "q"));
        }
        return texts;
    }

    private static UpdateWrapper typed(int updateId, String text) {
        return Fixtures.wrap(Fixtures.messageUpdate(updateId, Fixtures.CHAT_ID, 100 + updateId, text));
    }

    @BotCommand(value = "shop", description = "Shop")
    public static class ShopCommand {

        @CommandMethod
        public SendMessage menu(String chatId) {
            return reply(chatId, "menu");
        }

        @CommandMethod(arguments = "{size}")
        public SendMessage size(@Parameter(value = "size", rendering = @Rendering(options = {
            @RenderingOption(value = "s", displayValue = "Small"),
            @RenderingOption(value = "m", displayValue = "Medium")}, onlyOptions = true)) String size, String chatId) {
            return reply(chatId, "size:" + size);
        }
    }

    @BotCommand(value = "cart", description = "Cart")
    public static class CartCommand {

        @CommandMethod(arguments = "{product}")
        public SendMessage one(@Parameter("product") String product, String chatId) {
            return reply(chatId, "one:" + product);
        }

        @CommandMethod(arguments = "{product}&{count}")
        public SendMessage many(@Parameter("product") String product, @Parameter("count") Long count, String chatId) {
            return reply(chatId, "many:" + product + "x" + count);
        }
    }

    @BotCommand(value = "wiz", description = "Wiz")
    public static class WizardCommand {

        @CommandMethod(arguments = "{first}&{second}&{third}")
        public SendMessage run(@Parameter("first") String first, @Parameter("second") String second,
                               @Parameter("third") String third, String chatId) {
            return reply(chatId, "wiz:" + first + "/" + second + "/" + third);
        }
    }

    @BotCommand(value = "trip", description = "Trip")
    public static class TripCommand {

        @CommandMethod(arguments = "{date}&{note}")
        public SendMessage plan(@Parameter("date") String date, @Parameter("note") String note, String chatId) {
            return reply(chatId, "trip:" + date + "/" + note);
        }

        @CommandMethod(arguments = "far&{first}&{second}&{third}&{fourth}")
        public SendMessage far(@Parameter("first") String first, @Parameter("second") String second,
                               @Parameter("third") String third, @Parameter("fourth") String fourth, String chatId) {
            return reply(chatId, "far");
        }
    }

    @BotCommand(value = "opt", description = "Opt")
    public static class OptionalCommand {

        @CommandMethod(arguments = "{first}&{second}&{third}")
        public SendMessage run(@Parameter(value = "first", required = false, rendering = @Rendering(options = {
            @RenderingOption(value = "x", displayValue = "X"),
            @RenderingOption(value = "y", displayValue = "Y")}, onlyOptions = true)) String first,
                               @Parameter(value = "second", required = false) String second,
                               @Parameter("third") String third, String chatId) {
            return reply(chatId, "opt:" + first + "/" + second + "/" + third);
        }
    }

    private static SendMessage reply(String chatId, String text) {
        return SendMessage.builder().chatId(chatId).text(text).build();
    }
}

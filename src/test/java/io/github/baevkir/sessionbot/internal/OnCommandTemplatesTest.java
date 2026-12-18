package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.CommandBuilder;
import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.annotation.CommandFallback;
import io.github.baevkir.sessionbot.annotation.OnCommand;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.fixtures.FixtureCommandConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import reactor.core.publisher.Flux;

import java.util.Arrays;
import java.util.List;

import static io.github.baevkir.sessionbot.fixtures.Fixtures.CHAT_ID;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.answerWrapper;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.buttonCommandWrapper;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.commandWrapper;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.messageUpdate;
import static io.github.baevkir.sessionbot.fixtures.Fixtures.wrap;
import static org.assertj.core.api.Assertions.assertThat;

/** {@code @OnCommand} methods with templates: branches picked by a literal, beside methods without one. */
class OnCommandTemplatesTest {

    private AnnotationConfigApplicationContext context;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        context.register(FixtureCommandConfig.class);
        context.refresh();
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    void aLiteralPicksItsBranch() {
        var conversation = ConversationState.forCommand(buttonCommandWrapper("/order?buy&milk"));
        assertThat(texts(process(order(), conversation))).containsExactly("buy:milk");
    }

    @Test
    void aBranchAsksItsMissingParameter() {
        var command = order();
        var conversation = ConversationState.forCommand(buttonCommandWrapper("/order?buy"));
        assertThat(texts(process(command, conversation))).noneMatch(text -> text.startsWith("buy:"));
        assertThat(conversation.getState()).isEqualTo(ContextState.progress);

        conversation.addUpdate(wrap(messageUpdate(2, CHAT_ID, 101, "milk")));
        assertThat(texts(process(command, conversation))).containsExactly("buy:milk");
    }

    @Test
    void aTypedBranchAsksItsParameter() {
        var command = order();
        var conversation = ConversationState.forCommand(commandWrapper("/order buy"));
        assertThat(texts(process(command, conversation))).noneMatch(text -> text.startsWith("buy:"));
        assertThat(conversation.getState()).isEqualTo(ContextState.progress);

        conversation.addUpdate(wrap(messageUpdate(2, CHAT_ID, 101, "milk")));
        assertThat(texts(process(command, conversation))).containsExactly("buy:milk");
    }

    @Test
    void theCommandAloneRunsTheMethodWithoutAnswers() {
        var conversation = ConversationState.forCommand(commandWrapper("/order"));
        assertThat(texts(process(order(), conversation))).containsExactly("menu");
    }

    @Test
    void aRecordBranchIsBuilt() {
        var conversation = ConversationState.forCommand(buttonCommandWrapper("/order?deliver&Main&home"));
        assertThat(texts(process(order(), conversation))).containsExactly("deliver:Main/home");
    }

    @Test
    void aMethodWithoutArgumentsKeepsItsGeneratedTemplate() {
        var conversation = ConversationState.forCommand(buttonCommandWrapper("/order?hello"));
        assertThat(texts(process(order(), conversation))).containsExactly("note:hello");
    }

    @Test
    void answersNoTemplateMatchesStartTheCommandAfresh() {
        var unknown = ConversationState.forCommand(buttonCommandWrapper("/order?sell&x"));
        assertThat(texts(process(order(), unknown))).containsExactly("menu");

        var tooMany = ConversationState.forCommand(buttonCommandWrapper("/order?buy&milk&extra"));
        assertThat(texts(process(order(), tooMany))).containsExactly("menu");
    }

    @Test
    void aLiteralOnlyCommandTakesTheBranchTypedAfterItsPrompt() {
        var command = command(new ShipCommands(), "ship");
        var conversation = ConversationState.forCommand(commandWrapper("/ship"));
        process(command, conversation);
        assertThat(conversation.getState()).isEqualTo(ContextState.progress);

        conversation.addUpdate(wrap(messageUpdate(2, CHAT_ID, 101, "slow")));
        assertThat(texts(process(command, conversation))).containsExactly("slow");
    }

    @Test
    void aBranchTypedAfterAWrongOneIsTaken() {
        var command = command(new ShipCommands(), "ship");
        var conversation = ConversationState.forCommand(commandWrapper("/ship"));
        process(command, conversation);
        conversation.addUpdate(wrap(messageUpdate(2, CHAT_ID, 101, "medium")));
        assertThat(texts(process(command, conversation))).noneMatch(text -> text.equals("slow"));
        assertThat(conversation.getState()).isEqualTo(ContextState.progress);

        conversation.addUpdate(wrap(messageUpdate(3, CHAT_ID, 102, "slow")));
        assertThat(texts(process(command, conversation))).containsExactly("slow");
    }

    @Test
    void aTypedBranchWithItsValueIsOneAnswer() {
        var conversation = ConversationState.forCommand(commandWrapper("/order buy milk"));
        assertThat(texts(process(order(), conversation))).containsExactly("note:buy milk");
    }

    @Test
    void aChangedLiteralMovesToItsBranch() {
        var command = order();
        var conversation = ConversationState.forCommand(buttonCommandWrapper("/order?buy"));
        process(command, conversation);

        conversation.addUpdate(answerWrapper(2, 1001, CommandBuilder.create().addAnswer("deliver").at(0).build()));
        assertThat(texts(process(command, conversation)))
            .noneMatch(text -> text.startsWith("buy:") || text.startsWith("deliver:"));
        assertThat(conversation.getState()).isEqualTo(ContextState.progress);

        conversation.addUpdate(wrap(messageUpdate(3, CHAT_ID, 101, "Main")));
        assertThat(texts(process(command, conversation)))
            .noneMatch(text -> text.startsWith("buy:") || text.startsWith("deliver:"));
        assertThat(conversation.getState()).isEqualTo(ContextState.progress);

        conversation.addUpdate(wrap(messageUpdate(4, CHAT_ID, 102, "home")));
        assertThat(texts(process(command, conversation))).containsExactly("deliver:Main/home");
    }

    @Test
    void anOldButtonGoesToTheNamedFallback() {
        var conversation = ConversationState.forCommand(buttonCommandWrapper("/order?sell&x"));
        assertThat(texts(process(command(new OrderWithFallback(), "order"), conversation)))
            .containsExactly("stale:sell&x");
    }

    @Test
    void aMatchingTemplateWinsOverTheFallback() {
        var conversation = ConversationState.forCommand(buttonCommandWrapper("/order?buy&milk"));
        assertThat(texts(process(command(new OrderWithFallback(), "order"), conversation)))
            .containsExactly("buy:milk");
    }

    private MethodCommand order() {
        return command(new OrderCommands(), "order");
    }

    private MethodCommand command(Object bean, String name) {
        var methods = Arrays.stream(bean.getClass().getMethods())
            .filter(method -> method.isAnnotationPresent(OnCommand.class)
                && method.getAnnotation(OnCommand.class).value().equals(name))
            .toList();
        var fallback = Arrays.stream(bean.getClass().getMethods())
            .filter(method -> method.isAnnotationPresent(CommandFallback.class)
                && method.getAnnotation(CommandFallback.class).value().equals(name))
            .findFirst()
            .orElse(null);
        return new MethodCommand(bean, name, methods, fallback, context, true);
    }

    private static List<PartialBotApiMethod<?>> process(MethodCommand command, ConversationState conversation) {
        return Flux.from(command.process(conversation)).<PartialBotApiMethod<?>>map(method -> method)
            .collectList()
            .block();
    }

    private static List<String> texts(List<PartialBotApiMethod<?>> results) {
        return results.stream()
            .filter(SendMessage.class::isInstance)
            .map(message -> ((SendMessage) message).getText())
            .toList();
    }

    private static SendMessage reply(String chatId, String text) {
        return SendMessage.builder().chatId(chatId).text(text).build();
    }

    public record Delivery(String street, String note) {
    }

    public static class OrderCommands {

        @OnCommand(value = "order", description = "Orders")
        public SendMessage menu(String chatId) {
            return reply(chatId, "menu");
        }

        @OnCommand(value = "order", arguments = "buy&{product}")
        public SendMessage buy(@Parameter("product") String product, String chatId) {
            return reply(chatId, "buy:" + product);
        }

        @OnCommand(value = "order", arguments = "deliver&{street}&{note}")
        public SendMessage deliver(Delivery delivery, String chatId) {
            return reply(chatId, "deliver:" + delivery.street() + "/" + delivery.note());
        }

        @OnCommand("order")
        public SendMessage note(@Parameter("text") String text, String chatId) {
            return reply(chatId, "note:" + text);
        }
    }

    public static class OrderWithFallback {

        @OnCommand(value = "order", description = "Orders", arguments = "buy&{product}")
        public SendMessage buy(@Parameter("product") String product, String chatId) {
            return reply(chatId, "buy:" + product);
        }

        @CommandFallback("order")
        public SendMessage stale(CommandContext context, String chatId) {
            return reply(chatId, "stale:" + String.join("&", context.getAnswers()));
        }
    }

    /** Only literal templates, and no method for no answers. */
    public static class ShipCommands {

        @OnCommand(value = "ship", description = "Ship", arguments = "fast&{id}")
        public SendMessage fast(@Parameter("id") String id, String chatId) {
            return reply(chatId, "fast:" + id);
        }

        @OnCommand(value = "ship", arguments = "slow")
        public SendMessage slow(String chatId) {
            return reply(chatId, "slow");
        }
    }
}

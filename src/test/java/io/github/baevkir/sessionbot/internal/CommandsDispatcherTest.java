package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.CommandBuilder;
import io.github.baevkir.sessionbot.error.BotCommandException;
import io.github.baevkir.sessionbot.fixtures.BadInjectionCommand;
import io.github.baevkir.sessionbot.fixtures.EchoCommand;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.fixtures.FixtureCommandConfig;
import io.github.baevkir.sessionbot.fixtures.OrderCommand;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import java.math.BigDecimal;
import java.io.IOException;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.annotation.BotCommand;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.core.JsonParser;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import reactor.test.StepVerifier;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings("removal")
class CommandsDispatcherTest {

    private AnnotationConfigApplicationContext context;
    private CommandsDispatcher orderDispatcher;
    private CommandsDispatcher echoDispatcher;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext(FixtureCommandConfig.class);
        orderDispatcher = new CommandsDispatcher(context.getBean(OrderCommand.class), context);
        echoDispatcher = new CommandsDispatcher(context.getBean(EchoCommand.class), context);
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    private static ConversationState ctx(String wire) {
        return ConversationState.forCommand(Fixtures.commandWrapper(wire));
    }

    @Nested
    @DisplayName("Jackson parameter binding")
    class Binding {

        @Test
        void bindsString() {
            var result = orderDispatcher.invoke(ctx("/order?buy&book"));
            assertThat(result.hasErrors()).isFalse();
            assertThat(result.getInvocationArgument()).isNull();
            StepVerifier.create(result.getInvocation())
                .assertNext(m -> assertThat(((SendMessage) m).getText()).isEqualTo("buy:book"))
                .verifyComplete();
        }

        @Test
        void bindsLong() {
            var result = orderDispatcher.invoke(ctx("/order?qty&5"));
            assertThat(result.hasErrors()).isFalse();
            StepVerifier.create(result.getInvocation())
                .assertNext(m -> assertThat(((SendMessage) m).getText()).isEqualTo("qty:5"))
                .verifyComplete();
        }

        @Test
        void bindsLocalDateViaJavaTimeModule() {
            var result = orderDispatcher.invoke(ctx("/order?schedule&2026-06-02"));
            assertThat(result.hasErrors()).isFalse();
            StepVerifier.create(result.getInvocation())
                .assertNext(m -> assertThat(((SendMessage) m).getText()).isEqualTo("date:2026-06-02"))
                .verifyComplete();
        }
    }

    @Nested
    @DisplayName("optional parameter handling")
    class Optional {

        @Test
        void missingRequiredRendersPrompt() {
            // "note&{required}&{optional}" with no required answer -> renderer prompt, no invocation.
            var result = orderDispatcher.invoke(ctx("/order?note"));
            assertThat(result.getInvocation()).isNull();
            assertThat(result.getInvocationArgument()).isNotNull();
            StepVerifier.create(result.getInvocationArgument())
                .assertNext(m -> assertThat(((SendMessage) m).getText()).contains("required"))
                .verifyComplete();
        }

        @Test
        void optionalSkippedWhenSkipAnswerSet() {
            // required supplied; optional missing but skipAnswer allows skipping index 2.
            var context = ConversationState.forCommand(Fixtures.commandWrapper("/order?note&hello"))
                .addUpdate(Fixtures.answerWrapper(2, 100, "#skip:2"));
            var result = orderDispatcher.invoke(context);
            assertThat(result.hasErrors()).isFalse();
            assertThat(result.getInvocationArgument()).isNull();
            StepVerifier.create(result.getInvocation())
                .assertNext(m -> assertThat(((SendMessage) m).getText()).isEqualTo("note:hello/null"))
                .verifyComplete();
        }

        @Test
        @DisplayName("the NULL_ANSWER sentinel decodes to a null (absent) argument, not the literal text \"null\"")
        void nullAnswerSentinelDecodesToNull() {
            // note&{required}&{optional}; optional supplied as the NULL_ANSWER sentinel -> decoded as null.
            // A null-decoded answer collapses to an empty Optional in getArgument, so the optional is
            // treated as absent and re-prompted (rather than binding the literal string "null").
            var result = orderDispatcher.invoke(ctx("/order?note&hello&" + io.github.baevkir.sessionbot.internal.CommandConstants.NULL_ANSWER));
            assertThat(result.hasErrors()).isFalse();
            assertThat(result.getInvocation()).isNull();
            StepVerifier.create(result.getInvocationArgument())
                .assertNext(m -> assertThat(((SendMessage) m).getText()).contains("optional"))
                .verifyComplete();
        }
    }

    @Nested
    @DisplayName("auto-injection")
    class AutoInjection {

        @Test
        void updateWrapperCommand() {
            var result = echoDispatcher.invoke(ctx("/echo?wrapCommand"));
            StepVerifier.create(result.getInvocation())
                .assertNext(m -> assertThat(((SendMessage) m).getText()).isEqualTo("command:echo"))
                .verifyComplete();
        }

        @Test
        void updateWrapperUpdateIsNullWithoutCurrentUpdate() {
            // No follow-up update added, so current update is absent -> null UpdateWrapper.
            var result = echoDispatcher.invoke(ctx("/echo?wrapUpdate"));
            StepVerifier.create(result.getInvocation())
                .assertNext(m -> assertThat(((SendMessage) m).getText()).isEqualTo("update-wrapper:true"))
                .verifyComplete();
        }

        @Test
        void rawUpdateIsNullWithoutCurrentUpdate() {
            var result = echoDispatcher.invoke(ctx("/echo?rawUpdate"));
            StepVerifier.create(result.getInvocation())
                .assertNext(m -> assertThat(((SendMessage) m).getText()).isEqualTo("raw-update:true"))
                .verifyComplete();
        }

        @Test
        void userFrom() {
            var result = echoDispatcher.invoke(ctx("/echo?fromUser"));
            StepVerifier.create(result.getInvocation())
                .assertNext(m -> assertThat(((SendMessage) m).getText()).isEqualTo("from:tester"))
                .verifyComplete();
        }

        @Test
        void chatIdString() {
            var result = echoDispatcher.invoke(ctx("/echo?chat"));
            StepVerifier.create(result.getInvocation())
                .assertNext(m -> assertThat(((SendMessage) m).getText()).isEqualTo("chat:" + Fixtures.CHAT_ID))
                .verifyComplete();
        }

        @Test
        void dynamicParameters() {
            var result = echoDispatcher.invoke(ConversationState.forCommand(Fixtures.buttonCommandWrapper("/echo?dyn#approved")));
            StepVerifier.create(result.getInvocation())
                .assertNext(m -> assertThat(((SendMessage) m).getText()).isEqualTo("dyn:true"))
                .verifyComplete();
        }

        @Test
        void commandContext() {
            var result = echoDispatcher.invoke(ctx("/echo?ctx"));
            StepVerifier.create(result.getInvocation())
                .assertNext(m -> assertThat(((SendMessage) m).getText()).isEqualTo("ctx:echo"))
                .verifyComplete();
        }
    }

    @Nested
    @DisplayName("no method match")
    class NoMatch {

        @Test
        void rendersDefaultPromptAndNoInvocation() {
            var result = orderDispatcher.invoke(ctx("/order?unsupported"));
            assertThat(result.getInvocation()).isNull();
            assertThat(result.getInvocationArgument()).isNotNull();
            StepVerifier.create(result.getInvocationArgument())
                .assertNext(m -> assertThat(((SendMessage) m).getText()).contains("order"))
                .verifyComplete();
        }
    }

    @Nested
    @DisplayName("results that are not Telegram methods")
    class NonMethodResults {

        @Test
        @DisplayName("a command returning the Message a send emits completes without an error")
        void aReturnedMessageIsSkipped() {
            var result = echoDispatcher.invoke(ctx("/echo?sent"));

            assertThat(result.hasErrors()).isFalse();
            StepVerifier.create(result.getInvocation()).verifyComplete();
        }
    }

    @Nested
    @DisplayName("invocation errors route to BotCommandException")
    class ErrorRouting {

        @Test
        void invocationErrorIsWrappedAsBotCommandException() {
            // qty binds a Long; a non-numeric answer makes Jackson conversion fail synchronously
            // inside invoke(), which the catch block wraps as a BotCommandException carrying the context.
            var result = orderDispatcher.invoke(ctx("/order?qty&not-a-number"));
            assertThat(result.hasErrors()).isTrue();
            assertThat(result.getInvocationError())
                .isInstanceOf(io.github.baevkir.sessionbot.error.BotCommandException.class);
        }

        @Test
        void routedThroughErrorHandlerFactoryProducesSendMessage() {
            var factory = new io.github.baevkir.sessionbot.internal.ErrorHandlerFactory(
                java.util.List.<io.github.baevkir.sessionbot.error.ErrorHandler<?>>of(
                    new io.github.baevkir.sessionbot.error.BotCommandErrorHandler(Fixtures.labels(java.util.Locale.ENGLISH)),
                    new io.github.baevkir.sessionbot.error.BotAuthErrorHandler(Fixtures.labels(java.util.Locale.ENGLISH))));
            factory.init();
            var ex = new io.github.baevkir.sessionbot.error.BotCommandException(
                ctx("/order?unsupported"),
                new IllegalStateException("Cannot find command method for order with arguments [unsupported]"));
            StepVerifier.create(factory.handle(ex))
                .assertNext(m -> assertThat(m).isInstanceOf(SendMessage.class))
                .verifyComplete();
        }
    }

    @Nested
    @DisplayName("unsupported auto-injection parameter")
    class UnsupportedInjection {

        @Test
        void unmatchedParameterYieldsClearBotCommandException() {
            var dispatcher = new CommandsDispatcher(new io.github.baevkir.sessionbot.fixtures.BadInjectionCommand(), context);
            var result = dispatcher.invoke(ctx("/badinject?go"));
            assertThat(result.hasErrors()).isTrue();
            assertThat(result.getInvocationError())
                .isInstanceOf(io.github.baevkir.sessionbot.error.BotCommandException.class);
            assertThat(result.getInvocationError().getCause())
                .hasMessageContaining("when");
        }

        @Test
        void anUnresolvableParameterFailsBeforeAMissingOneIsAsked() {
            var dispatcher = new CommandsDispatcher(new BadInjectionCommand(), context);
            var result = dispatcher.invoke(ctx("/badinject?later"));
            assertThat(result.getInvocationArgument()).isNull();
            assertThat(result.getInvocationError()).isInstanceOf(BotCommandException.class);
            assertThat(result.getInvocationError().getCause()).hasMessageContaining("when");
        }
    }

    @Nested
    @DisplayName("parameter records")
    class ParameterRecords {

        @Test
        void recordsBesideAParameterAreBuiltInPlace() {
            var result = orderDispatcher.invoke(ctx("/order?send&DHL&Ann&Main&5"));
            assertThat(result.hasErrors()).isFalse();
            StepVerifier.create(result.getInvocation())
                .assertNext(message -> assertThat(((SendMessage) message).getText()).isEqualTo("send:DHL/Ann/Main/5"))
                .verifyComplete();
        }

        @Test
        void aRecordsConstructorFailureIsTheCommandsError() {
            var dispatcher = new CommandsDispatcher(new OrderCommand(), context);
            var result = dispatcher.invoke(ctx("/order?deliver&Main&0"));
            assertThat(result.getInvocationArgument()).isNull();
            assertThat(result.getInvocationError()).isInstanceOf(BotCommandException.class);
            assertThat(result.getInvocationError().getCause())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("house must be positive");
        }
    }

    @Nested
    @DisplayName("options")
    class Options {

        @Test
        @DisplayName("an enum parameter is offered its constants")
        void anEnumParameterIsOfferedItsConstants() {
            var result = orderDispatcher.invoke(ctx("/order?color"));

            StepVerifier.create(result.getInvocationArgument())
                .assertNext(prompt -> assertThat(buttonTexts(prompt)).containsExactly("RED", "GREEN"))
                .verifyComplete();
        }

        @Test
        @DisplayName("a provider's parameter is offered its options")
        void aProviderParameterIsOfferedItsOptions() {
            var result = orderDispatcher.invoke(ctx("/order?plan"));

            StepVerifier.create(result.getInvocationArgument())
                .assertNext(prompt -> assertThat(buttonTexts(prompt)).containsExactly("Plan 1", "Plan 2"))
                .verifyComplete();
        }
    }

    private static List<String> buttonTexts(PartialBotApiMethod<?> prompt) {
        var keyboard = (InlineKeyboardMarkup) ((SendMessage) prompt).getReplyMarkup();
        return keyboard.getKeyboard().stream().flatMap(List::stream).map(InlineKeyboardButton::getText).toList();
    }

    @Test
    void anAnswerItsDeserializerRejectsIsAskedAgain() {
        var dispatcher = new CommandsDispatcher(new AmountCommand(), context);

        StepVerifier.create(dispatcher.rejectedAnswer(ctx("/amount?abc")))
            .assertNext(rejected -> assertThat(rejected.parameter().getName()).isEqualTo("amount"))
            .verifyComplete();
    }

    @Test
    void aCommandMarkedEphemeralIsEphemeral() {
        assertThat(new CommandsDispatcher(new SecretCommand(), context).isEphemeral()).isTrue();
        assertThat(orderDispatcher.isEphemeral()).isFalse();
    }

    @BotCommand(value = "secret", description = "Secret", ephemeral = true)
    public static class SecretCommand {

        @CommandMethod
        public SendMessage show() {
            return SendMessage.builder().chatId("1").text("secret").build();
        }
    }

    @BotCommand(value = "amount", description = "Amount")
    public static class AmountCommand {

        @CommandMethod(arguments = "{amount}")
        public SendMessage pay(@Parameter("amount") Amount amount) {
            return SendMessage.builder().chatId("1").text("paid " + amount.value()).build();
        }
    }

    /** Read by a deserializer that throws an {@code IllegalStateException}, which Jackson does not wrap, on a bad answer. */
    @JsonDeserialize(using = AmountDeserializer.class)
    public record Amount(BigDecimal value) {
    }

    public static class AmountDeserializer extends JsonDeserializer<Amount> {

        @Override
        public Amount deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            var text = parser.getText();
            if (!text.matches("\\d+")) {
                throw new IllegalStateException("Not an amount: " + text);
            }
            return new Amount(new BigDecimal(text));
        }
    }

    @Nested
    @DisplayName("changing a fork's literal")
    class Forks {

        @Test
        void aForkCarriesAnswersByName() {
            assertThat(placed("/order?book&p1&3", CommandBuilder.create().at(0).addAnswer("plan").build()))
                .containsExactly("plan", "p1");
        }

        @Test
        void aForkDropsWhatTheNewBranchHasNot() {
            assertThat(placed("/order?note&first", CommandBuilder.create().at(0).addAnswer("buy").build()))
                .containsExactly("buy");
        }

        @Test
        void aForkWithoutAMatchingMethodKeepsOnlyThePrefix() {
            assertThat(placed("/order?note&first", CommandBuilder.create().at(0).addAnswer("nothing").build()))
                .containsExactly("nothing");
        }

        @Test
        void theSameLiteralIsNoFork() {
            assertThat(placed("/order?note&first", CommandBuilder.create().at(0).addAnswer("note").build()))
                .containsExactly("note", "first");
        }

        private List<String> placed(String opening, String wire) {
            var conversation = Fixtures.contextFor(opening);
            conversation.addUpdate(Fixtures.answerWrapper(2, 555, wire));
            orderDispatcher.place(conversation);
            return conversation.getAnswers();
        }
    }
}

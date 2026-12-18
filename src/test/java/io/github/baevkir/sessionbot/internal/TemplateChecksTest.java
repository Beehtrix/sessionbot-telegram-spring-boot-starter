package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.fixtures.OrderCommand.Delivery;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SuppressWarnings("removal")
class TemplateChecksTest {

    @Test
    void aPlaceholderReadAnotherWayPasses() {
        assertThatCode(() -> check("unbound", new Unbound())).doesNotThrowAnyException();
    }

    @Test
    void aParameterWithoutAPlaceholderFails() {
        assertThatThrownBy(() -> check("unplaced", new Unplaced()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Command 'unplaced', method buy")
            .hasMessageContaining("product");
        assertThatThrownBy(() -> check("default", new DefaultWithParameter()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("method run")
            .hasMessageContaining("note");
    }

    @Test
    void aComponentWithoutAPlaceholderFails() {
        assertThatThrownBy(() -> check("partial", new PartialRecord()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Command 'partial', method buy")
            .hasMessageContaining("house");
    }

    @Test
    void theSameShapeFails() {
        assertThatThrownBy(() -> check("shape", new SameShape()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Command 'shape', methods")
            .hasMessageContaining("first")
            .hasMessageContaining("second")
            .hasMessageContaining("{a}&{b}")
            .hasMessageContaining("{c}&{d}");
    }

    @Test
    void crossedLiteralsTie() {
        assertThatThrownBy(() -> check("crossed", new Crossed()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("x&y");
    }

    @Test
    void aDefaultMethodDoesNotTie() {
        assertThatCode(() -> check("default", new DefaultAndOne())).doesNotThrowAnyException();
        assertThatThrownBy(() -> check("default", new DefaultAndTwo())).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aHigherScoringMethodSettlesTheTie() {
        assertThatCode(() -> check("settings", new Settled())).doesNotThrowAnyException();
    }

    @Test
    void aShorterHigherScoringMethodSettlesOnlyItsOwnLength() {
        assertThatThrownBy(() -> check("partly", new PartlySettled()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("…&…");
    }

    @Test
    void differentScoresDoNotTie() {
        assertThatCode(() -> check("scores", new DifferentScores())).doesNotThrowAnyException();
    }

    @Test
    void distinctLiteralsPass() {
        assertThatCode(() -> check("literals", new DistinctLiterals())).doesNotThrowAnyException();
    }

    private static void check(String commandId, Object command) {
        TemplateChecks.check(commandId, MethodMatcher.create(command).getMethods());
    }

    /** A slot read through {@code CommandContext.getAnswers()}, not a {@code @Parameter}. */
    @BotCommand(value = "unbound", description = "Unbound")
    static class Unbound {

        @CommandMethod(arguments = "{listId}&delete")
        public void delete(CommandContext context) {
        }
    }

    @BotCommand(value = "partial", description = "Partial")
    static class PartialRecord {

        @CommandMethod(arguments = "buy&{street}")
        public void buy(Delivery delivery) {
        }
    }

    @BotCommand(value = "unplaced", description = "Unplaced")
    static class Unplaced {

        @CommandMethod(arguments = "buy")
        public void buy(@Parameter("product") String product) {
        }
    }

    @BotCommand(value = "default", description = "Default")
    static class DefaultWithParameter {

        @CommandMethod
        public void run(@Parameter("note") String note) {
        }
    }

    @BotCommand(value = "shape", description = "Shape")
    static class SameShape {

        @CommandMethod(arguments = "{a}&{b}")
        public void first(@Parameter("a") String one, @Parameter("b") String two) {
        }

        @CommandMethod(arguments = "{c}&{d}")
        public void second(@Parameter("c") String one, @Parameter("d") String two) {
        }
    }

    @BotCommand(value = "crossed", description = "Crossed")
    static class Crossed {

        @CommandMethod(arguments = "x&{a}")
        public void first(@Parameter("a") String value) {
        }

        @CommandMethod(arguments = "{b}&y")
        public void second(@Parameter("b") String value) {
        }
    }

    @BotCommand(value = "default", description = "Default")
    static class DefaultAndOne {

        @CommandMethod
        public void run() {
        }

        @CommandMethod(arguments = "{a}")
        public void one(@Parameter("a") String value) {
        }
    }

    @BotCommand(value = "default", description = "Default")
    static class DefaultAndTwo {

        @CommandMethod
        public void run() {
        }

        @CommandMethod(arguments = "{a}")
        public void one(@Parameter("a") String value) {
        }

        @CommandMethod(arguments = "{b}")
        public void other(@Parameter("b") String value) {
        }
    }

    @BotCommand(value = "settings", description = "Settings")
    static class Settled {

        @CommandMethod(arguments = "lang&{code}")
        public void setLanguage(@Parameter("code") String code) {
        }

        @CommandMethod(arguments = "{section}&reset")
        public void reset(@Parameter("section") String section) {
        }

        @CommandMethod(arguments = "lang&reset")
        public void resetLanguage() {
        }
    }

    @BotCommand(value = "partly", description = "Partly")
    static class PartlySettled {

        @CommandMethod(arguments = "{a}&{b}")
        public void first(@Parameter("a") String one, @Parameter("b") String two) {
        }

        @CommandMethod(arguments = "{c}&{d}")
        public void second(@Parameter("c") String one, @Parameter("d") String two) {
        }

        @CommandMethod(arguments = "{e}")
        public void single(@Parameter("e") String value) {
        }
    }

    @BotCommand(value = "scores", description = "Scores")
    static class DifferentScores {

        @CommandMethod(arguments = "buy&{p}")
        public void buy(@Parameter("p") String value) {
        }

        @CommandMethod(arguments = "{q}&{r}")
        public void pair(@Parameter("q") String one, @Parameter("r") String two) {
        }

        @CommandMethod(arguments = "{s}")
        public void single(@Parameter("s") String value) {
        }
    }

    @BotCommand(value = "literals", description = "Literals")
    static class DistinctLiterals {

        @CommandMethod(arguments = "buy&{p}")
        public void buy(@Parameter("p") String value) {
        }

        @CommandMethod(arguments = "sell&{p}")
        public void sell(@Parameter("p") String value) {
        }
    }
}

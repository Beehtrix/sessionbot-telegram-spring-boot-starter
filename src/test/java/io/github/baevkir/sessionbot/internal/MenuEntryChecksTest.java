package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.fixtures.FixtureCommandConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The startup checks that keep a visible {@code @BotCommand} out of the way of Telegram's menu. */
class MenuEntryChecksTest {
    private static final String CHARACTERS_64 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String CHARACTERS_256 = CHARACTERS_64 + CHARACTERS_64 + CHARACTERS_64 + CHARACTERS_64;
    private static final String EMOJI_4 = "😀😀😀😀";
    private static final String EMOJI_16 = EMOJI_4 + EMOJI_4 + EMOJI_4 + EMOJI_4;
    private static final String EMOJI_64 = EMOJI_16 + EMOJI_16 + EMOJI_16 + EMOJI_16;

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
    void aVisibleCommandWithoutADescriptionFails() {
        assertFails(new NoDescription(), "NoDescription (@BotCommand /list)", "needs a description", "hidden = true");
    }

    @Test
    void aBlankDescriptionIsNone() {
        assertFails(new BlankDescription(), "BlankDescription (@BotCommand /list)", "needs a description");
    }

    @Test
    void theChecksRunWithoutResolvingBeans() {
        assertThatThrownBy(() -> new CommandsDispatcher(new NoDescription(), context, false))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("needs a description");
    }

    @Test
    void aHiddenCommandNeedsNoDescription() {
        assertPasses(new HiddenNoDescription());
    }

    @Test
    void aVisibleNameTheMenuRefusesFails() {
        assertFails(new CapitalName(), "CapitalName (@BotCommand /Train)", "1 to 32 lowercase", "hidden = true");
    }

    @Test
    void aHiddenNameNeedNotFitTheMenu() {
        assertPasses(new HiddenCapitalName());
    }

    @Test
    void aDescriptionOverTheMenuLimitFails() {
        assertFails(new LongDescription(), "LongDescription (@BotCommand /list)", "257 characters", "at most 256");
    }

    @Test
    void aDescriptionAtTheMenuLimitPasses() {
        assertPasses(new LimitDescription());
    }

    @Test
    void aDescriptionCountsCharactersNotCodeUnits() {
        assertPasses(new EmojiDescription());
    }

    @Test
    void aLabelIsNotMeasured() {
        assertPasses(new LongLabel());
    }

    private void assertFails(Object command, String... fragments) {
        assertThatThrownBy(() -> new CommandsDispatcher(command, context))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContainingAll(fragments);
    }

    private void assertPasses(Object command) {
        assertThatCode(() -> new CommandsDispatcher(command, context)).doesNotThrowAnyException();
    }

    @BotCommand("list")
    public static class NoDescription {
        @CommandMethod
        public SendMessage list() {
            return null;
        }
    }

    @BotCommand(value = "list", description = "  ")
    public static class BlankDescription {
        @CommandMethod
        public SendMessage list() {
            return null;
        }
    }

    @BotCommand(value = "list", hidden = true)
    public static class HiddenNoDescription {
        @CommandMethod
        public SendMessage list() {
            return null;
        }
    }

    @BotCommand(value = "Train", description = "Trains")
    public static class CapitalName {
        @CommandMethod
        public SendMessage train() {
            return null;
        }
    }

    @BotCommand(value = "Train", hidden = true)
    public static class HiddenCapitalName {
        @CommandMethod
        public SendMessage train() {
            return null;
        }
    }

    @BotCommand(value = "list", description = CHARACTERS_256 + "!")
    public static class LongDescription {
        @CommandMethod
        public SendMessage list() {
            return null;
        }
    }

    @BotCommand(value = "list", description = CHARACTERS_256)
    public static class LimitDescription {
        @CommandMethod
        public SendMessage list() {
            return null;
        }
    }

    /** 256 emoji: 512 UTF-16 code units, which Telegram takes. */
    @BotCommand(value = "list", description = EMOJI_64 + EMOJI_64 + EMOJI_64 + EMOJI_64)
    public static class EmojiDescription {
        @CommandMethod
        public SendMessage list() {
            return null;
        }
    }

    @BotCommand(value = "list", description = "{" + CHARACTERS_256 + "}")
    public static class LongLabel {
        @CommandMethod
        public SendMessage list() {
            return null;
        }
    }
}

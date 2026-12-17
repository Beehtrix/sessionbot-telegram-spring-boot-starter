package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.fixtures.FixtureCommandConfig;
import io.github.baevkir.sessionbot.i18n.BotLabels;
import io.github.baevkir.sessionbot.i18n.LocaleProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.User;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The startup checks that keep a visible {@code @BotCommand} out of the way of Telegram's menu. */
@SuppressWarnings("removal")
class MenuEntryChecksTest {
    private static final String CHARACTERS_64 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String CHARACTERS_256 = CHARACTERS_64 + CHARACTERS_64 + CHARACTERS_64 + CHARACTERS_64;
    private static final String EMOJI = "\uD83D\uDE00";
    private static final String EMOJI_4 = "😀😀😀😀";
    private static final String EMOJI_16 = EMOJI_4 + EMOJI_4 + EMOJI_4 + EMOJI_4;
    private static final String EMOJI_64 = EMOJI_16 + EMOJI_16 + EMOJI_16 + EMOJI_16;
    private static final String NAME_32 = "list_of_thirty_two_characters_xx";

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

    @Test
    void aLabelWithADefaultIsNotMeasured() {
        assertPasses(new LongLabelWithDefault());
    }

    @Test
    void aBraceThatOpensNoLabelIsMeasured() {
        assertFails(new BracedDescription(), "BracedDescription (@BotCommand /list)", "264 characters");
    }

    @Test
    void aDescriptionOf257EmojiFails() {
        assertFails(new EmojiOverLimit(), "EmojiOverLimit (@BotCommand /list)", "257 characters");
    }

    @Test
    void aNameOf32CharactersPasses() {
        assertPasses(new LongestName());
    }

    @Test
    void aNameOf33CharactersFails() {
        assertFails(new TooLongName(), "TooLongName (@BotCommand /" + NAME_32 + "x)", "1 to 32 lowercase");
    }

    @Test
    void aHyphenatedNameFails() {
        assertFails(new HyphenatedName(), "HyphenatedName (@BotCommand /my-list)", "1 to 32 lowercase");
    }

    @ParameterizedTest
    @MethodSource("longTexts")
    void aLabelIsWhatBotLabelsResolves(String text) {
        var messages = mock(MessageSource.class);
        when(messages.getMessage(any(), any(), any(), any())).thenReturn("resolved");
        var resolved = new BotLabels(messages, mock(LocaleProvider.class)).resolve(text, (User) null);

        assertThat(MenuEntryChecks.descriptionProblem(text).isEmpty()).isEqualTo(resolved.equals("resolved"));
    }

    private static Stream<String> longTexts() {
        return Stream.of(
            "{" + CHARACTERS_256 + "}",
            "  {" + CHARACTERS_256 + "}  ",
            "{menu." + CHARACTERS_256 + ":Default}",
            "{a} and " + CHARACTERS_256,
            "{" + CHARACTERS_256 + "} and {b}",
            "{key:x}y" + CHARACTERS_256 + "}",
            CHARACTERS_256 + "}",
            "{" + CHARACTERS_256,
            CHARACTERS_256 + "!");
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

    @BotCommand(value = "list", description = "{menu.list:" + CHARACTERS_256 + "}")
    public static class LongLabelWithDefault {
        @CommandMethod
        public SendMessage list() {
            return null;
        }
    }

    @BotCommand(value = "list", description = "{a} and " + CHARACTERS_256)
    public static class BracedDescription {
        @CommandMethod
        public SendMessage list() {
            return null;
        }
    }

    @BotCommand(value = "list", description = EMOJI_64 + EMOJI_64 + EMOJI_64 + EMOJI_64 + EMOJI)
    public static class EmojiOverLimit {
        @CommandMethod
        public SendMessage list() {
            return null;
        }
    }

    @BotCommand(value = NAME_32, description = "Lists")
    public static class LongestName {
        @CommandMethod
        public SendMessage list() {
            return null;
        }
    }

    @BotCommand(value = NAME_32 + "x", description = "Lists")
    public static class TooLongName {
        @CommandMethod
        public SendMessage list() {
            return null;
        }
    }

    @BotCommand(value = "my-list", description = "Lists")
    public static class HyphenatedName {
        @CommandMethod
        public SendMessage list() {
            return null;
        }
    }
}

package io.github.baevkir.sessionbot.internal;

import org.springframework.util.StringUtils;

import java.util.Optional;
import java.util.regex.Pattern;

/** Telegram's rules for a command in the menu, which it refuses whole for one entry it does not take. */
final class MenuEntryChecks {
    private static final Pattern MENU_NAME = Pattern.compile("[a-z0-9_]{1,32}");
    private static final int MAX_DESCRIPTION = 256;

    private MenuEntryChecks() {
    }

    /** Why Telegram refuses the name in the menu; empty when it takes it. */
    static Optional<String> nameProblem(String name) {
        if (MENU_NAME.matcher(name).matches()) {
            return Optional.empty();
        }
        return Optional.of("a command in the menu needs a name of 1 to 32 lowercase Latin letters, digits or "
            + "underscores; rename it, or make it hidden = true");
    }

    /** Why Telegram refuses the description in the menu; empty when it takes it, or when a label gives it. */
    static Optional<String> descriptionProblem(String description) {
        if (!StringUtils.hasText(description)) {
            return Optional.of("a command in the menu needs a description; give one, or make it hidden = true");
        }
        var length = description.codePointCount(0, description.length());
        if (length > MAX_DESCRIPTION && !isLabel(description)) {
            return Optional.of("its description has " + length + " characters, and the menu takes at most "
                + MAX_DESCRIPTION + "; shorten it, or make it hidden = true");
        }
        return Optional.empty();
    }

    /** A {@code {key}} or {@code {key:default}} label, as {@code BotLabels.resolve} reads one: resolved per language. */
    private static boolean isLabel(String description) {
        var trimmed = description.trim();
        return trimmed.startsWith("{") && trimmed.indexOf('}') == trimmed.length() - 1;
    }
}

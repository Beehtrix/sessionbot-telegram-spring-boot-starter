package io.github.baevkir.sessionbot.text;

import io.github.baevkir.sessionbot.text.TextNodes.Concat;
import io.github.baevkir.sessionbot.text.TextNodes.Element;
import io.github.baevkir.sessionbot.text.TextNodes.Joined;
import io.github.baevkir.sessionbot.text.TextNodes.Label;
import io.github.baevkir.sessionbot.text.TextNodes.Plain;
import io.github.baevkir.sessionbot.text.TextNodes.Trusted;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Message text composed from components and rendered to Telegram HTML
 * ({@code import static io.github.baevkir.sessionbot.text.Text.*}). A part is an {@code Object}: a
 * string is always text and is escaped, a {@code Text} is kept, {@code null} is skipped, a collection
 * gives its elements as parts and any other value is its {@code String.valueOf}, escaped. Texts built
 * from the same parts are equal.
 */
public sealed interface Text permits Plain, Trusted, Concat, Joined, Element, Label {

    /** The parts one after another. */
    static Text of(Object... parts) {
        return new Concat(TextNodes.texts(parts));
    }

    /** The parts one after another; the same as {@link #of}, read as one line inside {@link #lines}. */
    static Text line(Object... parts) {
        return of(parts);
    }

    /** The parts on separate lines; an empty part leaves no empty line. */
    static Text lines(Object... parts) {
        return new Joined(TextNodes.texts(parts), "\n");
    }

    /** The parts separated by a blank line; an empty part leaves no empty line. */
    static Text paragraphs(Object... parts) {
        return new Joined(TextNodes.texts(parts), "\n\n");
    }

    /** The supplied part when the condition holds, else nothing; the supplier is called only then. */
    static Text when(boolean condition, Supplier<?> part) {
        return condition ? TextNodes.text(part.get()) : of();
    }

    /** A part for every item, on separate lines; a {@code null} collection is nothing. */
    static <T> Text each(Iterable<T> items, Function<? super T, ?> part) {
        var parts = new ArrayList<Text>();
        if (items != null) {
            for (var item : items) {
                parts.add(TextNodes.text(part.apply(item)));
            }
        }
        return new Joined(List.copyOf(parts), "\n");
    }

    static Text bold(Object... parts) {
        return new Element("b", "", of(parts));
    }

    static Text italic(Object... parts) {
        return new Element("i", "", of(parts));
    }

    static Text underline(Object... parts) {
        return new Element("u", "", of(parts));
    }

    static Text strikethrough(Object... parts) {
        return new Element("s", "", of(parts));
    }

    static Text spoiler(Object... parts) {
        return new Element("tg-spoiler", "", of(parts));
    }

    static Text blockquote(Object... parts) {
        return new Element("blockquote", "", of(parts));
    }

    /** Inline code. A plain string: Telegram lets nothing nest inside it. */
    static Text code(String value) {
        return new Element("code", "", plain(value));
    }

    /** A preformatted block. A plain string: Telegram lets nothing nest inside it. */
    static Text pre(String value) {
        return new Element("pre", "", plain(value));
    }

    /** A preformatted block highlighted as the language; a {@code null} language is {@link #pre(String)}. */
    static Text pre(String value, String language) {
        if (language == null) {
            return pre(value);
        }
        var attributes = " class=\"language-" + TextNodes.attribute(language) + "\"";
        return new Element("pre", "", new Element("code", attributes, plain(value)));
    }

    static Text link(Object label, String url) {
        return new Element("a", " href=\"" + TextNodes.attribute(url) + "\"", TextNodes.text(label));
    }

    /** A link to a Telegram user by id, which works without a username. */
    static Text mention(Object label, long userId) {
        return link(label, "tg://user?id=" + userId);
    }

    /**
     * HTML the app vouches for, kept unescaped. It exists for migrating presenters that already build
     * HTML; new text is better composed from the other factories, which escape by construction.
     */
    static Text trusted(String html) {
        return new Trusted(Objects.requireNonNullElse(html, ""));
    }

    /**
     * A label from the app's message bundle, resolved in the viewer's locale by
     * {@code BotLabels.html(text, user)}. Its pattern is trusted HTML. Its arguments are escaped, except
     * a number or a {@code java.util.Date}, passed as is for the pattern to format, and a {@code Text},
     * rendered; {@code null} is empty.
     */
    static Text t(String key, Object... args) {
        var arguments = args == null ? List.of() : Arrays.stream(args).toList();
        return new Label(Objects.requireNonNull(key, "key"), arguments);
    }

    /** The Telegram HTML of this text, for a message sent with {@code ParseMode.HTML}; a label must be resolved first. */
    default String html() {
        return TextNodes.html(this);
    }

    /** The visible length, without tags, in UTF-16 units as Telegram counts a message's limit. */
    default int length() {
        return TextNodes.length(this);
    }

    /** The text as Telegram shows it, without markup, for a toast or an alert; a label must be resolved first. */
    default String plain() {
        return TextNodes.plain(this);
    }

    /** This text with every label replaced by the HTML that {@code messages} gives for its key and prepared arguments. */
    default Text resolve(BiFunction<String, Object[], String> messages) {
        return TextNodes.resolve(this, messages);
    }

    private static Plain plain(String value) {
        return new Plain(Objects.requireNonNullElse(value, ""));
    }
}

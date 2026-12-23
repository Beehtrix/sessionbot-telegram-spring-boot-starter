package io.github.baevkir.sessionbot.text;

import io.github.baevkir.sessionbot.TelegramHtml;

import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.function.BiFunction;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The nodes a {@link Text} is built from, and how they render. An element with no content renders nothing. */
final class TextNodes {

    private static final Pattern TAG = Pattern.compile("<[^>]*>");
    private static final Pattern ENTITY = Pattern.compile("&(?:lt|gt|amp|quot|#(\\d{1,7})|#[xX]([0-9a-fA-F]{1,6}));");

    private TextNodes() {
    }

    static Text text(Object part) {
        return switch (part) {
            case null -> Text.of();
            case Text text -> text;
            case Collection<?> collection -> new Concat(texts(collection.toArray()));
            default -> new Plain(String.valueOf(part));
        };
    }

    /** The parts as texts: {@code null} skipped, a collection's elements in its place. */
    static List<Text> texts(Object[] parts) {
        if (parts == null) {
            return List.of();
        }
        return Arrays.stream(parts).flatMap(TextNodes::elements).map(TextNodes::text).toList();
    }

    /** A value for a double-quoted attribute: {@code & < > "} escaped. */
    static String attribute(String value) {
        return TelegramHtml.escape(value).replace("\"", "&quot;");
    }

    static String html(Text text) {
        return switch (text) {
            case Plain plain -> TelegramHtml.escape(plain.value());
            case Trusted trusted -> trusted.markup();
            case Concat concat -> concat.parts().stream().map(TextNodes::html).collect(Collectors.joining());
            case Joined joined -> shown(joined).stream().map(TextNodes::html).collect(Collectors.joining(joined.separator()));
            case Element element -> isEmpty(element.body()) ? ""
                : "<" + element.tag() + element.attributes() + ">" + html(element.body()) + "</" + element.tag() + ">";
            case Label label -> throw unresolved(label);
        };
    }

    static int length(Text text) {
        return switch (text) {
            case Plain plain -> plain.value().length();
            case Trusted trusted -> visibleLength(trusted.markup());
            case Concat concat -> concat.parts().stream().mapToInt(TextNodes::length).sum();
            case Joined joined -> {
                var shown = shown(joined);
                yield shown.stream().mapToInt(TextNodes::length).sum()
                    + Math.max(0, shown.size() - 1) * joined.separator().length();
            }
            case Element element -> length(element.body());
            case Label label -> throw unresolved(label);
        };
    }

    static String plain(Text text) {
        return switch (text) {
            case Plain plain -> plain.value();
            case Trusted trusted -> visibleText(trusted.markup());
            case Concat concat -> concat.parts().stream().map(TextNodes::plain).collect(Collectors.joining());
            case Joined joined -> shown(joined).stream().map(TextNodes::plain).collect(Collectors.joining(joined.separator()));
            case Element element -> plain(element.body());
            case Label label -> throw unresolved(label);
        };
    }

    static boolean isEmpty(Text text) {
        return switch (text) {
            case Plain plain -> plain.value().isEmpty();
            case Trusted trusted -> trusted.markup().isEmpty();
            case Concat concat -> concat.parts().stream().allMatch(TextNodes::isEmpty);
            case Joined joined -> joined.parts().stream().allMatch(TextNodes::isEmpty);
            case Element element -> isEmpty(element.body());
            case Label ignored -> false;
        };
    }

    static Text resolve(Text text, BiFunction<String, Object[], String> messages) {
        return switch (text) {
            case Plain plain -> plain;
            case Trusted trusted -> trusted;
            case Concat concat -> new Concat(resolve(concat.parts(), messages));
            case Joined joined -> new Joined(resolve(joined.parts(), messages), joined.separator());
            case Element element -> new Element(element.tag(), element.attributes(), resolve(element.body(), messages));
            case Label label -> Text.trusted(messages.apply(label.key(),
                label.arguments().stream().map(argument -> argument(argument, messages)).toArray()));
        };
    }

    private static Stream<Object> elements(Object part) {
        return switch (part) {
            case null -> Stream.empty();
            case Collection<?> collection -> collection.stream().flatMap(TextNodes::elements);
            default -> Stream.of(part);
        };
    }

    private static IllegalStateException unresolved(Label label) {
        return new IllegalStateException("The label '" + label.key()
            + "' is not resolved: render the text with BotLabels.html(text, user)");
    }

    private static List<Text> shown(Joined joined) {
        return joined.parts().stream().filter(part -> !isEmpty(part)).toList();
    }

    private static int visibleLength(String html) {
        return visibleText(html).length();
    }

    /** Telegram shows tags as nothing and an entity it decodes as its character; any other {@code &…;} stays literal. */
    private static String visibleText(String html) {
        var visible = TAG.matcher(html).replaceAll("");
        return ENTITY.matcher(visible).replaceAll(entity -> Matcher.quoteReplacement(decoded(entity)));
    }

    private static String decoded(MatchResult entity) {
        var decimal = entity.group(1);
        var hexadecimal = entity.group(2);
        if (decimal == null && hexadecimal == null) {
            return switch (entity.group()) {
                case "&lt;" -> "<";
                case "&gt;" -> ">";
                case "&amp;" -> "&";
                default -> "\"";
            };
        }
        var codePoint = decimal != null ? Integer.parseInt(decimal) : Integer.parseInt(hexadecimal, 16);
        return Character.isValidCodePoint(codePoint) ? Character.toString(codePoint) : entity.group();
    }

    private static List<Text> resolve(List<Text> parts, BiFunction<String, Object[], String> messages) {
        return parts.stream().map(part -> resolve(part, messages)).toList();
    }

    /** A number or a date stays as is for the pattern to format; text is escaped, since the pattern is HTML. */
    private static Object argument(Object argument, BiFunction<String, Object[], String> messages) {
        return switch (argument) {
            case null -> "";
            case Text text -> html(resolve(text, messages));
            case Number number -> number;
            case Date date -> date;
            default -> TelegramHtml.escape(String.valueOf(argument));
        };
    }

    /** Text shown as is, escaped when rendered. */
    record Plain(String value) implements Text {
    }

    /** HTML kept unescaped. */
    record Trusted(String markup) implements Text {
    }

    /** Parts one after another. */
    record Concat(List<Text> parts) implements Text {
    }

    /** The parts that are not empty, with the separator between them. */
    record Joined(List<Text> parts, String separator) implements Text {
    }

    /** {@code <tag attributes>body</tag>}; the attributes are rendered already, with a leading space. */
    record Element(String tag, String attributes, Text body) implements Text {
    }

    /** A label from the app's message bundle, unresolved; the arguments may hold {@code null}. */
    record Label(String key, List<Object> arguments) implements Text {
    }
}

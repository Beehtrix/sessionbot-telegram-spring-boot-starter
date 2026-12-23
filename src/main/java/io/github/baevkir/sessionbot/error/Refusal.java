package io.github.baevkir.sessionbot.error;

import io.github.baevkir.sessionbot.text.Text;

import java.util.Objects;

/**
 * A command's or handler's refusal (not allowed, gone, already done), shown where the person looks: a toast or an
 * alert on a tap, a reply that deletes itself on a typed message. It is no failure, so it has no stack trace.
 */
public class Refusal extends RuntimeException {

    private final Text text;

    /** A refusal of plain text. */
    public Refusal(String text) {
        this(Text.of(Objects.requireNonNull(text, "text")));
    }

    /** A refusal whose labels, such as {@code Text.t("refusal.adultOnly")}, are resolved in the viewer's language. */
    public Refusal(Text text) {
        super(messageOf(Objects.requireNonNull(text, "text")), null, false, false);
        this.text = text;
    }

    public Text text() {
        return text;
    }

    /** For logs: the text as shown, or the text itself while a label in it is unresolved. */
    private static String messageOf(Text text) {
        try {
            return text.plain();
        } catch (IllegalStateException unresolved) {
            return text.toString();
        }
    }
}

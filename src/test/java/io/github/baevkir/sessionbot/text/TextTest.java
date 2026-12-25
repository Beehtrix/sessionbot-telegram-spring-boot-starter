package io.github.baevkir.sessionbot.text;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Supplier;

import static io.github.baevkir.sessionbot.text.Text.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TextTest {

    @Test
    void aStringIsEscaped() {
        assertThat(of("a < b & c > d").html()).isEqualTo("a &lt; b &amp; c &gt; d");
    }

    @Test
    void anEntityInAStringIsEscapedAgain() {
        assertThat(of("&amp;").html()).isEqualTo("&amp;amp;");
    }

    @Test
    void aNullPartIsSkipped() {
        assertThat(of("a", null, "b").html()).isEqualTo("ab");
    }

    @Test
    void anyOtherValueIsItsString() {
        assertThat(of("n=", 42, " ", Thread.State.NEW).html()).isEqualTo("n=42 NEW");
        assertThat(of(new StringBuilder("x<y")).html()).isEqualTo("x&lt;y");
    }

    @Test
    void aCollectionPartIsItsElements() {
        assertThat(lines(List.of(bold("a"), bold("b")), "c").html()).isEqualTo("<b>a</b>\n<b>b</b>\nc");
        assertThat(of("x", Arrays.asList("a", null, List.of("<b>"))).html()).isEqualTo("xa&lt;b&gt;");
        assertThat(when(true, () -> List.of("a", "b")).html()).isEqualTo("ab");
    }

    @Test
    void formattingNests() {
        assertThat(bold("a ", italic("b")).html()).isEqualTo("<b>a <i>b</i></b>");
    }

    @Test
    void everyTag() {
        assertThat(of(underline("u"), strikethrough("s"), spoiler("p"), blockquote("q")).html())
            .isEqualTo("<u>u</u><s>s</s><tg-spoiler>p</tg-spoiler><blockquote>q</blockquote>");
    }

    @Test
    void codeAndPre() {
        assertThat(code("x<y").html()).isEqualTo("<code>x&lt;y</code>");
        assertThat(pre("x").html()).isEqualTo("<pre>x</pre>");
        assertThat(pre("x", "java").html()).isEqualTo("<pre><code class=\"language-java\">x</code></pre>");
    }

    @Test
    void linkEscapesItsUrl() {
        assertThat(link("Site & co", "https://e.com/?a=1&b=\"2\"").html())
            .isEqualTo("<a href=\"https://e.com/?a=1&amp;b=&quot;2&quot;\">Site &amp; co</a>");
    }

    @Test
    void mentionLinksToTheUser() {
        assertThat(mention("Kyrylo", 42L).html()).isEqualTo("<a href=\"tg://user?id=42\">Kyrylo</a>");
    }

    @Test
    void anEmptyPartLeavesNoEmptyLine() {
        assertThat(lines("a", null, "", when(false, () -> "x"), each(List.of(), item -> item), "b").html())
            .isEqualTo("a\nb");
    }

    @Test
    void paragraphsAreSeparatedByABlankLine() {
        assertThat(paragraphs("a", null, "b").html()).isEqualTo("a\n\nb");
    }

    @Test
    void eachIsLines() {
        assertThat(each(List.of("x", "y"), item -> line("• ", item)).html()).isEqualTo("• x\n• y");
    }

    @Test
    void eachOverNullIsEmpty() {
        assertThat(each(null, item -> item).html()).isEmpty();
    }

    @Test
    void whenTrue() {
        assertThat(when(true, () -> bold("x")).html()).isEqualTo("<b>x</b>");
    }

    @Test
    void whenFalseDoesNotCallTheSupplier() {
        Supplier<Object> failing = () -> {
            throw new AssertionError("called");
        };
        assertThat(when(false, failing).html()).isEmpty();
    }

    @Test
    void trustedIsKept() {
        assertThat(trusted("<b>ok</b>").html()).isEqualTo("<b>ok</b>");
    }

    @Test
    void lengthIsVisibleText() {
        assertThat(of("a < b").length()).isEqualTo(5);
        assertThat(lines(bold("ab"), "c").length()).isEqualTo(4);
        assertThat(link("ab", "https://e.com").length()).isEqualTo(2);
    }

    @Test
    void lengthOfTrustedHtml() {
        assertThat(trusted("a&lt;b&#128512;").length()).isEqualTo(5);
        assertThat(trusted("<a href=\"x\">a&amp;b</a>&#x1F600;&quot;").length()).isEqualTo(6);
    }

    @Test
    void lengthCountsUtf16Units() {
        assertThat(of("😀").length()).isEqualTo(2);
    }

    @Test
    void equalityIsStructural() {
        assertThat(of("a", bold("b"))).isEqualTo(of("a", bold("b")));
        assertThat(of("a", bold("b"))).isNotEqualTo(of("a", italic("b")));
    }

    @Test
    void nothingIsEmpty() {
        assertThat(of().html()).isEmpty();
    }

    @Test
    void aLabelMustBeResolvedBeforeRendering() {
        var label = t("family.card");
        assertThatThrownBy(label::html).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("family.card").hasMessageContaining("BotLabels.html");
        assertThatThrownBy(label::length).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("family.card");
    }

    @Test
    void aNestedLabelMustBeResolvedToo() {
        assertThatThrownBy(() -> lines(each(List.of(1), item -> t("k"))).html())
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void resolvePreparesTheArguments() {
        var recorded = new ArrayList<Object>();
        BiFunction<String, Object[], String> messages = (key, arguments) -> {
            recorded.addAll(Arrays.asList(arguments));
            return "<b>ok</b>";
        };
        assertThat(of("» ", t("greet", "<Ann>", 3, bold("x"), null)).resolve(messages).html())
            .isEqualTo("» <b>ok</b>");
        assertThat(recorded).containsExactly("&lt;Ann&gt;", 3, "<b>x</b>", "");
        assertThat(recorded.get(1)).isInstanceOf(Integer.class);
    }

    @Test
    void aNullLabelArgumentIsEmpty() {
        var recorded = new ArrayList<Object>();
        t("greet", (Object) null).resolve((key, arguments) -> {
            recorded.addAll(Arrays.asList(arguments));
            return "";
        });
        assertThat(recorded).containsExactly("");
    }

    @Test
    void aLabelInsideAnArgumentIsResolvedFirst() {
        BiFunction<String, Object[], String> messages = (key, arguments) ->
            key.equals("inner") ? "<i>in</i>" : "o:" + arguments[0];
        assertThat(t("outer", t("inner")).resolve(messages).html()).isEqualTo("o:<i>in</i>");
    }

    @Test
    void resolveKeepsTheRest() {
        var text = lines(of("a", bold("b")), link("c", "https://e.com"), trusted("<i>d</i>"));
        assertThat(text.resolve((key, arguments) -> "x")).isEqualTo(text);
    }

    @Test
    void plainDropsTagsAndDecodesEntities() {
        assertThat(of(bold("a & b"), " ", trusted("<i>x</i>&lt;&#33;")).plain()).isEqualTo("a & b x<!");
    }

    @Test
    void plainKeepsTheSeparators() {
        assertThat(lines(bold("a"), "b").plain()).isEqualTo("a\nb");
    }

    @Test
    void plainOfAnUnresolvedLabelFails() {
        assertThatThrownBy(() -> t("key").plain()).isInstanceOf(IllegalStateException.class);
    }
}

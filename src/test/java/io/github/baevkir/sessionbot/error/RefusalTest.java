package io.github.baevkir.sessionbot.error;

import io.github.baevkir.sessionbot.text.Text;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RefusalTest {

    @Test
    void aRefusalHasNoStackTrace() {
        var refusal = new Refusal("No");

        assertThat(refusal.getStackTrace()).isEmpty();
        assertThat(refusal.getMessage()).isEqualTo("No");
        assertThat(refusal.text().plain()).isEqualTo("No");
    }

    @Test
    void aRefusalOfALabelKeepsIt() {
        assertThat(new Refusal(Text.t("refusal.adultOnly")).text()).isEqualTo(Text.t("refusal.adultOnly"));
    }

    @Test
    void aRefusalOfALabelNamesOnlyItsKey() {
        assertThat(new Refusal(Text.t("refusal.adultOnly", "Bob")).getMessage()).isEqualTo("{refusal.adultOnly}");
    }

    @Test
    void aRefusalNeedsAText() {
        assertThatThrownBy(() -> new Refusal((String) null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Refusal((Text) null)).isInstanceOf(NullPointerException.class);
    }
}

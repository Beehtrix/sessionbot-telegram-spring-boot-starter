package io.github.baevkir.sessionbot.annotation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** {@code @BotCommand} and {@code @CommandMethod} are deprecated for removal; their replacements are not. */
@SuppressWarnings("removal")
class DeprecationsTest {

    @Test
    void botCommandAndCommandMethodAreDeprecatedForRemoval() {
        List.of(BotCommand.class, CommandMethod.class).forEach(annotation -> {
            var deprecated = annotation.getAnnotation(Deprecated.class);
            assertThat(deprecated).as(annotation.getSimpleName()).isNotNull();
            assertThat(deprecated.since()).isEqualTo("0.11.0");
            assertThat(deprecated.forRemoval()).isTrue();
        });
    }

    @Test
    void onCommandAndCommandFallbackAreNotDeprecated() {
        assertThat(OnCommand.class.getAnnotation(Deprecated.class)).isNull();
        assertThat(CommandFallback.class.getAnnotation(Deprecated.class)).isNull();
    }
}

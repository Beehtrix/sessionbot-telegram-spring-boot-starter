package io.github.baevkir.sessionbot.annotation;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.stereotype.Component;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings("removal")
class BotCommandTest {

    @Test
    void theCommandIdIsExplicitlyTheComponentName() {
        assertThat(MergedAnnotations.from(PingCommand.class).get(Component.class).getString("value")).isEqualTo("ping");
    }

    @Test
    void theBeanIsNamedAfterTheCommand() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(PingCommand.class);
            context.refresh();

            assertThat(context.getBean("ping")).isInstanceOf(PingCommand.class);
        }
    }

    @BotCommand(value = "ping", description = "Ping")
    static class PingCommand {
    }
}

package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.annotation.Form;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.annotation.Rendering;
import io.github.baevkir.sessionbot.fixtures.FixtureCommandConfig;
import io.github.baevkir.sessionbot.render.ScreenParameterRenderer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanNotOfRequiredTypeException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The startup checks of the renderers a command's parameters name. */
@SuppressWarnings("removal")
class RendererChecksTest {

    @Test
    void aRenderingTypeThatIsNoRendererFailsStartup() {
        try (var context = new AnnotationConfigApplicationContext(FixtureCommandConfig.class)) {
            assertThatThrownBy(() -> new CommandsDispatcher(new WrongTypeCommand(), context))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Command 'wrong', method due")
                .hasMessageContaining("parameter 'due'")
                .hasMessageContaining("java.lang.String");
        }
    }

    @Test
    void aDefaultParameterRendererThatIsNoParameterRendererFailsStartup() {
        try (var context = screenDefaultRenderer()) {
            assertThatThrownBy(() -> new CommandsDispatcher(new PlainCommand(), context))
                .isInstanceOf(BeanNotOfRequiredTypeException.class);
        }
    }

    @Test
    void withoutResolvingBeansTheDefaultRendererIsNotLookedUp() {
        try (var context = screenDefaultRenderer()) {
            assertThatCode(() -> new CommandsDispatcher(new PlainCommand(), context, false)).doesNotThrowAnyException();
        }
    }

    @Test
    void aFormFieldWithAScreenRendererTypeFailsStartup() {
        try (var context = new AnnotationConfigApplicationContext(FixtureCommandConfig.class)) {
            assertThatThrownBy(() -> new CommandsDispatcher(new ScreenTypeFormCommand(), context, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContainingAll("Command 'screentype', method take", "form field 'due'",
                    "ScreenParameterRenderer");
        }
    }

    @Test
    void aFormFieldWithAScreenRendererBeanFailsStartup() {
        try (var context = screenRendererNamed("dueScreen")) {
            assertThatThrownBy(() -> new CommandsDispatcher(new ScreenBeanFormCommand(), context))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContainingAll("Command 'screenbean', method take", "form field 'due'", "dueScreen");
        }
    }

    @Test
    void withoutResolvingBeansAFormFieldsRendererBeanIsNotLookedUp() {
        try (var context = screenRendererNamed("dueScreen")) {
            assertThatCode(() -> new CommandsDispatcher(new ScreenBeanFormCommand(), context, false))
                .doesNotThrowAnyException();
        }
    }

    @Test
    void aFormFieldNamingNoBeanIsLeftToTheAsk() {
        try (var context = new AnnotationConfigApplicationContext(FixtureCommandConfig.class)) {
            assertThatCode(() -> new CommandsDispatcher(new MissingBeanFormCommand(), context))
                .doesNotThrowAnyException();
        }
    }

    private static AnnotationConfigApplicationContext screenRendererNamed(String name) {
        var context = new AnnotationConfigApplicationContext();
        context.register(FixtureCommandConfig.class);
        context.registerBean(name, ScreenParameterRenderer.class, () -> request -> Mono.empty());
        context.refresh();
        return context;
    }

    private static GenericApplicationContext screenDefaultRenderer() {
        var context = new GenericApplicationContext();
        context.registerBean("defaultParameterRenderer", ScreenParameterRenderer.class, () -> request -> Mono.empty());
        context.refresh();
        return context;
    }

    @BotCommand(value = "wrong", hidden = true)
    public static class WrongTypeCommand {

        @CommandMethod(arguments = "{due}")
        public SendMessage due(@Parameter(value = "due", rendering = @Rendering(type = String.class)) String due) {
            return null;
        }
    }

    @BotCommand(value = "screentype", hidden = true)
    public static class ScreenTypeFormCommand {

        @CommandMethod(arguments = "{due}")
        public SendMessage take(ScreenTypeForm form) {
            return null;
        }
    }

    @BotCommand(value = "screenbean", hidden = true)
    public static class ScreenBeanFormCommand {

        @CommandMethod(arguments = "{due}")
        public SendMessage take(ScreenBeanForm form) {
            return null;
        }
    }

    @BotCommand(value = "missingbean", hidden = true)
    public static class MissingBeanFormCommand {

        @CommandMethod(arguments = "{due}")
        public SendMessage take(MissingBeanForm form) {
            return null;
        }
    }

    @Form
    public record ScreenTypeForm(@Parameter(rendering = @Rendering(type = ScreenParameterRenderer.class)) String due) {
    }

    @Form
    public record ScreenBeanForm(@Parameter(rendering = @Rendering(name = "dueScreen")) String due) {
    }

    @Form
    public record MissingBeanForm(@Parameter(rendering = @Rendering(name = "missing")) String due) {
    }

    @BotCommand(value = "plain", hidden = true)
    public static class PlainCommand {

        @CommandMethod(arguments = "{due}")
        public SendMessage due(@Parameter("due") String due) {
            return null;
        }
    }
}

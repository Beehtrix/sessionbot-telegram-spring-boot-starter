package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CallbackAction;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.annotation.Form;
import io.github.baevkir.sessionbot.annotation.OnCallback;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.annotation.Rendering;
import io.github.baevkir.sessionbot.fixtures.FixtureCommandConfig;
import io.github.baevkir.sessionbot.fixtures.OpenBoard;
import io.github.baevkir.sessionbot.fixtures.OrderCommand.Delivery;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.telegram.telegrambots.meta.api.objects.User;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SuppressWarnings("removal")
class RecordChecksTest {

    private AnnotationConfigApplicationContext context;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        context.register(FixtureCommandConfig.class);
        context.refresh();
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    void aComponentNameTakenTwiceFails() {
        assertFails(new NameTwice(), "Command 'twice', method go", "street");
    }

    @Test
    void anOptionalPrimitiveComponentFails() {
        assertFails(new OptionalPrimitive(), "Command 'tally', method tally", "count", "primitive", "use Integer");
    }

    @Test
    void aGenericRecordFails() {
        assertFails(new Generic(), "Command 'boxes', method put", "Box", "generic");
    }

    @Test
    void anInjectedTypeComponentFails() {
        assertFails(new Injected(), "Command 'notes', method note", "from", "User");
    }

    @Test
    void aNestedRecordComponentWithoutParameterFails() {
        assertFails(new Nested(), "Command 'nested', method ship", "parcel", "Parcel", "not expanded");
    }

    @Test
    void aNestedRecordComponentWithParameterPasses() {
        assertThatCode(() -> new CommandsDispatcher(new NestedValue(), context)).doesNotThrowAnyException();
    }

    @Test
    void anActionHandlersRecordIsChecked() throws Exception {
        var method = BoxActions.class.getMethod("open", OpenBoard.class, Box.class);
        assertThatThrownBy(() -> CommandsDispatcher.forAction(new BoxActions(), method, ActionType.of(OpenBoard.class),
            context, true))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContainingAll("Command 'sb', method open", "Box", "generic");
    }

    @Test
    void twoRecordsWithDistinctNamesPass() {
        assertThatCode(() -> new CommandsDispatcher(new TwoRecords(), context)).doesNotThrowAnyException();
    }

    @Test
    void aComponentsOptionsMistakeFails() {
        assertFails(new NoOptions(), "'choice'", "accepts only options but has none");
    }

    @Test
    void aFormTakenWithParameterFailsStartup() {
        assertFails(new FormAsParameter(), "Command 'formparam', method take", "@Form", "@Parameter");
    }

    @Test
    void aFormThatIsACallbackActionFailsStartup() {
        assertFails(new FormAsAction(), "Command 'formaction', method take", "@CallbackAction", "@Form");
    }

    @Test
    void aFormThatIsNoRecordFailsStartup() {
        assertFails(new FormAsClass(), "Command 'formclass', method take", "@Form", "no record");
    }

    @Test
    void aFormRecordPassesTheChecks() {
        assertThatCode(() -> new CommandsDispatcher(new FormCommand(), context)).doesNotThrowAnyException();
    }

    private void assertFails(Object command, String... fragments) {
        assertThatThrownBy(() -> new CommandsDispatcher(command, context))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContainingAll(fragments);
    }

    @BotCommand(value = "formparam", description = "Form parameter")
    public static class FormAsParameter {
        @CommandMethod(arguments = "{task}")
        public void take(@Parameter("task") NewTask task) {
        }
    }

    @BotCommand(value = "formaction", description = "Form action")
    public static class FormAsAction {
        @CommandMethod
        public void take(FormAction action) {
        }
    }

    @BotCommand(value = "formclass", description = "Form class")
    public static class FormAsClass {
        @CommandMethod
        public void take(FormClass form) {
        }
    }

    @BotCommand(value = "form", description = "Form")
    public static class FormCommand {
        @CommandMethod(arguments = "{title}&{due}")
        public void take(NewTask task) {
        }
    }

    @Form
    public record NewTask(String title, @Parameter(required = false) LocalDate due) {
    }

    @Form
    @CallbackAction("fa")
    public record FormAction(String title) {
    }

    @Form
    public static class FormClass {
    }

    @BotCommand(value = "twice", description = "Twice")
    public static class NameTwice {
        @CommandMethod(arguments = "go&{street}&{house}")
        public void go(@Parameter("street") String street, Delivery delivery) {
        }
    }

    @BotCommand(value = "tally", description = "Tally")
    public static class OptionalPrimitive {
        @CommandMethod(arguments = "tally&{count}")
        public void tally(Count count) {
        }
    }

    @BotCommand(value = "boxes", description = "Boxes")
    public static class Generic {
        @CommandMethod(arguments = "put&{value}")
        public void put(Box<String> box) {
        }
    }

    @BotCommand(value = "notes", description = "Notes")
    public static class Injected {
        @CommandMethod(arguments = "note&{text}&{from}")
        public void note(Note note) {
        }
    }

    @BotCommand(value = "place", description = "Place")
    public static class TwoRecords {
        @CommandMethod(arguments = "place&{street}&{house}")
        public void place(Street street, House house) {
        }
    }

    @BotCommand(value = "pick", description = "Pick")
    public static class NoOptions {
        @CommandMethod(arguments = "pick&{choice}")
        public void pick(Pick pick) {
        }
    }

    @BotCommand(value = "nested", description = "Nested")
    public static class Nested {
        @CommandMethod(arguments = "ship&{name}&{parcel}")
        public void ship(Shipment shipment) {
        }
    }

    @BotCommand(value = "valued", description = "Valued")
    public static class NestedValue {
        @CommandMethod(arguments = "ship&{name}&{parcel}")
        public void ship(LabelledShipment shipment) {
        }
    }

    public static class BoxActions {
        @OnCallback
        public void open(OpenBoard action, Box<String> box) {
        }
    }

    public record Parcel(String code) {
    }

    public record Shipment(String name, Parcel parcel) {
    }

    public record LabelledShipment(String name, @Parameter("parcel") Parcel parcel) {
    }

    public record Count(@Parameter(required = false) int count) {
    }

    public record Box<T>(T value) {
    }

    public record Note(String text, User from) {
    }

    public record Street(String street) {
    }

    public record House(Long house) {
    }

    public record Pick(@Parameter(rendering = @Rendering(onlyOptions = true)) String choice) {
    }
}

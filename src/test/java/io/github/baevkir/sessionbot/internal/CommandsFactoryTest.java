package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.fixtures.OpenBoard;
import io.github.baevkir.sessionbot.fixtures.RenameList;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CommandsFactoryTest {

    @Test
    void resolvesRegisteredCommandsAndFallsBackToHelp() {
        var order = command("order");
        var factory = factory(List.of(order));

        assertThat(factory.getCommand("order")).isSameAs(order);
        assertThat(factory.getCommand("unknown")).isSameAs(factory.getHelpCommand());
    }

    @Test
    void duplicateIdentifiersFailStartup() {
        var factory = new CommandsFactory(help(), List.of(command("order"), command("order")));

        assertThatThrownBy(factory::start)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("'order'");
    }

    @Test
    void aCommandNamedHelpFailsStartup() {
        var factory = new CommandsFactory(help(), List.of(command("help")));

        assertThatThrownBy(factory::start)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("/help");
    }

    @Test
    void ordersTheCommandsHelpListsAndLeavesTheUnnamedLast() {
        var help = new HelpCommand(List.of(command("a"), command("b"), command("c")), Fixtures.labels(Locale.ENGLISH));
        var factory = new CommandsFactory(help, help.getBotCommands());
        factory.start();

        factory.orderCommands(List.of("c", "a"));

        assertThat(factory.getCommands()).extracting(RegisteredCommand::getCommandIdentifier)
            .containsExactly("help", "c", "a", "b");
        assertThat(help.getBotCommands()).extracting(RegisteredCommand::getCommandIdentifier)
            .containsExactly("c", "a", "b");
    }

    @Test
    void anActionIsFoundButNotListed() {
        var factory = factory(List.of(command("order")));
        var action = action("sb", "OpenBoard (handled by BoardActions.open)");
        factory.registerActions(List.of(action));

        assertThat(factory.getCommand("sb")).isSameAs(action);
        assertThat(factory.getCommands()).doesNotContain(action);
    }

    @Test
    void anActionClashingWithACommandFails() {
        var factory = factory(List.of(command("sb")));

        assertThatThrownBy(() -> factory.registerActions(List.of(action("sb", "OpenBoard (handled by BoardActions.open)"))))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageStartingWith("OpenBoard (handled by BoardActions.open)")
            .hasMessageContaining("/sb");
    }

    @Test
    void anActionClashingWithHelpFails() {
        var factory = factory(List.of());

        assertThatThrownBy(() -> factory.registerActions(List.of(action("help", "Help (handled by BoardActions.help)"))))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageStartingWith("Help (handled by BoardActions.help)")
            .hasMessageContaining("/help");
    }

    @Test
    void anActionClashingWithAnotherActionFails() {
        var factory = factory(List.of());
        var first = action("sb", "OpenBoard (handled by BoardActions.open)");
        var second = action("sb", "ShowBoard (handled by OtherActions.show)");

        assertThatThrownBy(() -> factory.registerActions(List.of(first, second)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageStartingWith("ShowBoard (handled by OtherActions.show)")
            .hasMessageContaining("OpenBoard (handled by BoardActions.open)");
    }

    @Test
    void handlesARegisteredAction() {
        var factory = factory(List.of(command("order")));
        var action = action("sb", "OpenBoard (handled by BoardActions.open)");
        when(action.getAction()).thenReturn(ActionType.of(OpenBoard.class));
        factory.registerActions(List.of(action));

        assertThat(factory.handlesAction(OpenBoard.class)).isTrue();
        assertThat(factory.handlesAction(RenameList.class)).isFalse();
    }

    private static CommandsFactory factory(List<RegisteredCommand> commands) {
        var factory = new CommandsFactory(help(), commands);
        factory.start();
        return factory;
    }

    private static HelpCommand help() {
        return new HelpCommand(List.of(), Fixtures.labels(Locale.ENGLISH));
    }

    private static ActionCommand action(String key, String origin) {
        ActionCommand action = mock(ActionCommand.class);
        when(action.getCommandIdentifier()).thenReturn(key);
        when(action.origin()).thenReturn(origin);
        return action;
    }

    private static RegisteredCommand command(String identifier) {
        RegisteredCommand command = mock(RegisteredCommand.class);
        when(command.getCommandIdentifier()).thenReturn(identifier);
        return command;
    }
}

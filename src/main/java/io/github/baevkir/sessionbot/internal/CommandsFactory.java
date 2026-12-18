package io.github.baevkir.sessionbot.internal;

import lombok.extern.slf4j.Slf4j;

import jakarta.annotation.PostConstruct;
import java.util.*;

@Slf4j
public class CommandsFactory {
    private final HelpCommand helpCommand;
    private final List<RegisteredCommand> botCommands;

    private final Map<String, RegisteredCommand> commandRegistryMap = new HashMap<>();

    public CommandsFactory(HelpCommand helpCommand, List<RegisteredCommand> botCommands) {
        this.helpCommand = helpCommand;
        this.botCommands = botCommands;
    }

    /** Registers the commands, failing startup when two share an identifier or one shadows {@code /help}. */
    @PostConstruct
    public void start() {
        botCommands.forEach(command -> {
            var identifier = command.getCommandIdentifier();
            if (helpCommand.getCommandIdentifier().equals(identifier)) {
                throw new IllegalStateException("Command '" + identifier + "' clashes with the built-in /"
                    + identifier + " command; give it another name");
            }
            if (commandRegistryMap.putIfAbsent(identifier, command) != null) {
                throw new IllegalStateException("Two commands share the identifier '" + identifier + "'");
            }
        });
    }

    /**
     * Registers the {@code @OnCommand} commands, failing startup when a name is taken; {@link #getCommands()} and
     * {@code /help} list them.
     */
    public void registerCommands(Collection<MethodCommand> commands) {
        commands.forEach(command -> {
            var name = command.getCommandIdentifier();
            if (helpCommand.getCommandIdentifier().equals(name)) {
                throw new IllegalStateException(command.origin() + ": the name clashes with the built-in /" + name
                    + " command; give it another name");
            }
            var taken = commandRegistryMap.putIfAbsent(name, command);
            if (taken instanceof MethodCommand other) {
                throw new IllegalStateException(command.origin() + ": the name is taken by " + other.origin());
            }
            if (taken != null) {
                throw new IllegalStateException(command.origin() + ": the name is taken by the command /" + name);
            }
            // the list HelpCommand was built with, so /help lists the command too
            botCommands.add(command);
        });
    }

    /**
     * Puts the commands in this order of names, the one {@code /help} and the menus list; a command it does not name
     * goes after them.
     */
    public void orderCommands(List<String> names) {
        botCommands.sort(Comparator.comparingInt(command -> position(names, command.getCommandIdentifier())));
    }

    /** Registers the actions as hidden commands, failing startup when a key is taken; they stay out of {@link #getCommands()}. */
    public void registerActions(Collection<ActionCommand> actions) {
        actions.forEach(action -> {
            var key = action.getCommandIdentifier();
            if (helpCommand.getCommandIdentifier().equals(key)) {
                throw new IllegalStateException(action.origin() + ": the key '" + key
                    + "' clashes with the built-in /" + key + " command; give the action another key");
            }
            var taken = commandRegistryMap.putIfAbsent(key, action);
            if (taken instanceof ActionCommand other) {
                throw new IllegalStateException(action.origin() + ": the key '" + key + "' is taken by " + other.origin());
            }
            if (taken != null) {
                throw new IllegalStateException(action.origin() + ": the key '" + key + "' is taken by the command /" + key);
            }
        });
    }

    /** Whether an {@code @OnCallback} method is registered for the action record. */
    public boolean handlesAction(Class<?> actionType) {
        return commandRegistryMap.values().stream()
            .anyMatch(command -> command instanceof ActionCommand action && action.getAction().type().equals(actionType));
    }

    public final HelpCommand getHelpCommand() {
        return helpCommand;
    }

    public final RegisteredCommand getCommand(String commandName) {
        return commandRegistryMap.getOrDefault(commandName, helpCommand);
    }

    /** Whether the bot has a command, an action included, of this name. */
    public final boolean knows(String commandName) {
        return helpCommand.getCommandIdentifier().equals(commandName) || commandRegistryMap.containsKey(commandName);
    }

    public final List<RegisteredCommand> getCommands() {
        var commands = new ArrayList<RegisteredCommand>();
        commands.add(helpCommand);
        commands.addAll(botCommands);
        return Collections.unmodifiableList(commands);
    }

    private static int position(List<String> names, String name) {
        var index = names.indexOf(name);
        return index < 0 ? Integer.MAX_VALUE : index;
    }
}

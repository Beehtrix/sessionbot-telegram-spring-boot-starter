package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.MessageExecutor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;
import org.telegram.telegrambots.meta.api.methods.commands.SetMyCommands;

/**
 * Sets the menu every chat sees once the context has started: after the {@code @OnCommand} methods are
 * registered, which happens once the singletons exist. A refused menu is logged and the bot goes on; the menu is
 * tried again when a later registration succeeds, so a start while Telegram is unreachable does not leave it unset.
 */
@Slf4j
public class DefaultMenu implements SmartLifecycle {
    private final CommandsFactory commandsFactory;
    private final MessageExecutor messageExecutor;
    private boolean sent;
    private volatile boolean running;

    public DefaultMenu(CommandsFactory commandsFactory, MessageExecutor messageExecutor) {
        this.commandsFactory = commandsFactory;
        this.messageExecutor = messageExecutor;
    }

    @Override
    public void start() {
        send();
        running = true;
    }

    /**
     * Sends the menu unless it was already sent. A failed attempt leaves it unset, so it is tried again when the
     * bot registers, or when an app that registers the bot itself calls this after registering.
     */
    public synchronized void send() {
        if (sent) {
            return;
        }
        try {
            var result = messageExecutor.execute(SetMyCommands.builder()
                .commands(CommandMenus.defaultCommands(commandsFactory.getCommands()))
                .build());
            if (result != null) {
                sent = true;
            }
        } catch (RuntimeException ex) {
            log.error("The default command menu could not be set", ex);
        }
    }

    @Override
    public void stop() {
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** A paused context keeps its menu, so restarting it, as Spring's test context cache does, sends none. */
    @Override
    public boolean isPauseable() {
        return false;
    }
}

package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.MessageRef;
import io.github.baevkir.sessionbot.guard.CommandGuard;
import io.github.baevkir.sessionbot.i18n.BotLabels;
import lombok.extern.slf4j.Slf4j;
import org.reactivestreams.Publisher;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.context.ApplicationContext;
import org.springframework.util.Assert;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.objects.User;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;


/**
 * Adapts a {@code @BotCommand} bean to {@link RegisteredCommand}. Runs one dispatch step,
 * suspending the context in {@code progress} when more input is needed, and on completion
 * deletes the chat's question and answer messages to keep the conversation clean.
 */
@Slf4j
public class DispatcherBotCommand implements RegisteredCommand {

    private final CommandsDispatcher commandsDispatcher;
    private final ApplicationContext applicationContext;
    private final List<CommandGuard> guards;

    public DispatcherBotCommand(Object handler, ApplicationContext applicationContext) {
        this(handler, applicationContext, true);
    }

    /** Without {@code resolveBeans}, only for the startup checks: guards and options providers are not looked up. */
    public DispatcherBotCommand(Object handler, ApplicationContext applicationContext, boolean resolveBeans) {
        this(handler, new CommandsDispatcher(handler, applicationContext, resolveBeans), applicationContext,
            resolveBeans);
    }

    /** Over a dispatcher built for the handler; {@code @Guarded} on the handler's class applies. */
    protected DispatcherBotCommand(Object handler, CommandsDispatcher commandsDispatcher,
                                   ApplicationContext applicationContext, boolean resolveBeans) {
        this.commandsDispatcher = commandsDispatcher;
        this.applicationContext = applicationContext;
        var guardTypes = GuardResolver.guardTypes(AopUtils.getTargetClass(handler));
        this.guards = resolveBeans ? guardTypes.stream().map(this::resolveGuard).toList() : List.of();
    }

    public Publisher<? extends PartialBotApiMethod<?>> process(ConversationState commandContext) {
        Assert.isTrue(!ContextState.close.equals(commandContext.getState()), "Cannot process closed context");
        log.debug("Processing command '{}' (state={})", commandsDispatcher.getCommandId(), commandContext.getState());
        commandsDispatcher.place(commandContext);
        // an answer outside its options, or one that does not convert, is asked again before anything runs; the
        // check may call a provider
        return commandsDispatcher.rejectedAnswer(commandContext)
            .<Publisher<? extends PartialBotApiMethod<?>>>map(rejected -> reask(commandContext, rejected))
            .switchIfEmpty(Mono.fromSupplier(() -> dispatch(commandContext)))
            .flatMapMany(Flux::from);
    }

    @Override
    public String getCommandIdentifier() {
        return commandsDispatcher.getCommandId();
    }

    @Override
    public String getDescription(User user) {
        return applicationContext.getBean(BotLabels.class)
            .resolve(commandsDispatcher.getCommandDescription(), user);
    }

    @Override
    public boolean hidden() {
        return commandsDispatcher.isHidden();
    }

    @Override
    public boolean ephemeral() {
        return commandsDispatcher.isEphemeral();
    }

    @Override
    public List<CommandGuard> guards() {
        return guards;
    }

    protected CommandsDispatcher dispatcher() {
        return commandsDispatcher;
    }

    private Publisher<? extends PartialBotApiMethod<?>> reask(ConversationState commandContext,
                                                              CommandsDispatcher.RejectedAnswer rejected) {
        commandContext.clearAnswer(rejected.index())
            .asking(new AskedParameter(rejected.parameter().getName(), rejected.index()))
            .startProgress();
        return commandsDispatcher.reask(commandContext, rejected);
    }

    /** The regular flow: invoke the command, or prompt for what is missing, then close and clean up. */
    private Publisher<? extends PartialBotApiMethod<?>> dispatch(ConversationState commandContext) {
        var invocationResult = commandsDispatcher.invoke(commandContext, commandContext.getRequestedPosition());
        if (invocationResult.hasErrors()) {
            return Mono.error(invocationResult.getInvocationError());
        }
        commandsDispatcher.leaveSkipped(commandContext);
        if (invocationResult.getInvocationArgument() != null) {
            commandContext.asking(invocationResult.getAskedParameter()).startProgress();
            log.debug("Command '{}' needs more input, prompting user", commandsDispatcher.getCommandId());
            return invocationResult.getInvocationArgument();
        }
        commandContext.close();
        log.debug("Command '{}' complete, cleaning up question/answer messages", commandsDispatcher.getCommandId());
        var removeOldMessages = Flux.defer(() -> Flux.fromIterable(conversationMessages(commandContext)))
            .concatMapIterable(message -> message.delete().stream().toList());
        return Flux.concat(
            invocationResult.getInvocation(),
            removeOldMessages
        );
    }

    /**
     * The prompts, the user's own messages and the tapped messages, each once, in that order, but the kept ones and
     * those a form deleted already. None in a group, whose prompts the update handler deletes however the conversation
     * ends.
     */
    private static List<MessageRef> conversationMessages(ConversationState conversation) {
        if (conversation.inGroup()) {
            return List.of();
        }
        var messages = new LinkedHashSet<MessageRef>();
        var chatId = conversation.getChatId();
        conversation.getQuestionMessages()
            .forEach(question -> refOf(() -> Optional.of(MessageRef.of(question)), chatId).ifPresent(messages::add));
        conversation.getUpdates().forEach(update -> {
            update.getMessageId().ifPresent(messageId -> messages.add(MessageRef.chat(chatId, messageId)));
            refOf(() -> TappedMessages.refOf(update), chatId).ifPresent(messages::add);
        });
        messages.removeIf(conversation::isKept);
        messages.removeIf(conversation::isDeleted);
        return List.copyOf(messages);
    }

    /** A message whose fields contradict each other is left in the chat rather than deleted as another kind. */
    private static Optional<MessageRef> refOf(Supplier<Optional<MessageRef>> ref, String chatId) {
        try {
            return ref.get();
        } catch (IllegalArgumentException ex) {
            log.warn("A message of the conversation in chat {} is left in place", chatId, ex);
            return Optional.empty();
        }
    }

    private CommandGuard resolveGuard(Class<? extends CommandGuard> type) {
        try {
            return applicationContext.getBean(type);
        } catch (NoUniqueBeanDefinitionException ex) {
            throw new IllegalStateException("Command '" + commandsDispatcher.getCommandId() + "' is @Guarded by "
                + type.getName() + ", but several beans of that type exist", ex);
        } catch (NoSuchBeanDefinitionException ex) {
            throw new IllegalStateException("Command '" + commandsDispatcher.getCommandId() + "' is @Guarded by "
                + type.getName() + ", but no bean of that type exists", ex);
        }
    }
}

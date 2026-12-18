package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.annotation.OnCommand;
import org.reactivestreams.Publisher;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.ApplicationContext;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;

import java.lang.reflect.Method;
import java.util.List;

/**
 * The {@code @OnCommand} methods of one bean that share a name, as one command. Earlier answers no template matches
 * come from a typed command, a button made for an older command or a wrong answer, so unless the command has a
 * fallback they are dropped and the command starts afresh, with the step's own answers.
 */
public class MethodCommand extends DispatcherBotCommand {
    private final String origin;

    public MethodCommand(Object bean, String name, List<Method> methods, ApplicationContext applicationContext,
                         boolean resolveBeans) {
        this(bean, name, methods, null, applicationContext, resolveBeans);
    }

    /**
     * {@code methods} are the bean class's own {@code @OnCommand(name)} methods and {@code fallback} its
     * {@code @CommandFallback(name)}, {@code null} when it has none; they are invoked through {@code bean}, so its
     * proxies apply.
     */
    public MethodCommand(Object bean, String name, List<Method> methods, Method fallback,
                         ApplicationContext applicationContext, boolean resolveBeans) {
        super(bean, dispatcher(bean, name, methods, fallback, applicationContext, resolveBeans), applicationContext,
            resolveBeans);
        this.origin = ClassUtils.getUserClass(AopUtils.getTargetClass(bean)).getSimpleName() + "."
            + methods.getFirst().getName() + " (@OnCommand /" + name + ")";
    }

    @Override
    public Publisher<? extends PartialBotApiMethod<?>> process(ConversationState conversation) {
        var committed = conversation.getCommittedAnswers();
        if (!committed.isEmpty() && !dispatcher().hasFallback() && !dispatcher().matches(committed)) {
            conversation.clearCommittedAnswers();
        }
        return super.process(conversation);
    }

    /** Its first method and name, e.g. {@code TrainingCommands.train (@OnCommand /train)}, for startup messages. */
    public String origin() {
        return origin;
    }

    /** The method's {@code @OnCommand}, found as for {@code @OnCallback}: on an overridden method too. */
    static OnCommand declaration(Method method) {
        return AnnotatedElementUtils.findMergedAnnotation(method, OnCommand.class);
    }

    private static CommandsDispatcher dispatcher(Object bean, String name, List<Method> methods, Method fallback,
                                                 ApplicationContext applicationContext, boolean resolveBeans) {
        // before the dispatcher, whose matcher reports two methods of one @Parameter count only as one template
        OnCommandChecks.check(ClassUtils.getUserClass(AopUtils.getTargetClass(bean)), name, methods);
        var declarations = methods.stream().map(MethodCommand::declaration).toList();
        var description = declarations.stream()
            .map(OnCommand::description)
            .filter(StringUtils::hasText)
            .findFirst()
            .orElse("");
        var first = declarations.getFirst();
        return CommandsDispatcher.forCommand(bean, name, description, first.hidden(), first.ephemeral(), methods,
            fallback, applicationContext, resolveBeans);
    }
}

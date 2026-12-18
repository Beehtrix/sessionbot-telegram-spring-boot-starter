package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CallbackAction;
import io.github.baevkir.sessionbot.annotation.CommandFallback;
import io.github.baevkir.sessionbot.annotation.OnCallback;
import io.github.baevkir.sessionbot.annotation.OnCommand;
import lombok.extern.slf4j.Slf4j;
import org.springframework.aop.framework.autoproxy.AutoProxyUtils;
import org.springframework.aop.scope.ScopedProxyUtils;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.ApplicationContext;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.core.type.MethodMetadata;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.core.type.classreading.SimpleMetadataReaderFactory;
import org.springframework.util.ClassUtils;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Finds the {@link OnCommand}, {@link CommandFallback} and {@link OnCallback} methods of every bean once the
 * singletons exist, as {@code @EventListener} methods are found. It registers the commands, a {@link MethodCommand}
 * for each name of a bean with its named fallback, and each action as an {@link ActionCommand}. It orders every
 * command, a {@code @BotCommand} one too, by its bean's place in Spring's order and then by the order the bean's class
 * declares them. A misdeclared method fails startup, naming it.
 */
@Slf4j
public class HandlerMethods implements SmartInitializingSingleton {

    private final ApplicationContext applicationContext;
    private final CommandsFactory commandsFactory;
    private final boolean resolveBeans;
    private final MetadataReaderFactory metadataReaderFactory;

    public HandlerMethods(ApplicationContext applicationContext, CommandsFactory commandsFactory) {
        this(applicationContext, commandsFactory, true);
    }

    /** Without {@code resolveBeans}, for the startup checks only: guards and options providers are not looked up. */
    public HandlerMethods(ApplicationContext applicationContext, CommandsFactory commandsFactory,
                          boolean resolveBeans) {
        this.applicationContext = applicationContext;
        this.commandsFactory = commandsFactory;
        this.resolveBeans = resolveBeans;
        this.metadataReaderFactory = new SimpleMetadataReaderFactory(applicationContext.getClassLoader());
    }

    @Override
    public void afterSingletonsInstantiated() {
        var beanFactory = (ConfigurableListableBeanFactory) applicationContext.getAutowireCapableBeanFactory();
        var commands = new ArrayList<MethodCommand>();
        var actions = new ArrayList<ActionCommand>();
        var handlers = new HashMap<Class<?>, String>();
        var commandBeans = new ArrayList<CommandBean>();
        for (var beanName : beanFactory.getBeanNamesForType(Object.class)) {
            if (ScopedProxyUtils.isScopedTarget(beanName)) {
                continue;
            }
            var beanType = AutoProxyUtils.determineTargetClass(beanFactory, beanName);
            if (beanType == null || !AnnotationUtils.isCandidateClass(beanType,
                List.of(OnCommand.class, OnCallback.class, CommandFallback.class))) {
                continue;
            }
            var commandMethods = MethodIntrospector.selectMethods(beanType,
                (MethodIntrospector.MetadataLookup<OnCommand>) MethodCommand::declaration);
            var actionMethods = MethodIntrospector.selectMethods(beanType,
                (MethodIntrospector.MetadataLookup<OnCallback>)
                    method -> AnnotatedElementUtils.findMergedAnnotation(method, OnCallback.class));
            var fallbackMethods = MethodIntrospector.selectMethods(beanType,
                (MethodIntrospector.MetadataLookup<CommandFallback>)
                    method -> AnnotatedElementUtils.findMergedAnnotation(method, CommandFallback.class));
            var userType = ClassUtils.getUserClass(beanType);
            var botCommand = botCommandName(userType);
            if (botCommand == null && commandMethods.isEmpty() && actionMethods.isEmpty()
                && fallbackMethods.isEmpty()) {
                continue;
            }
            var commandsByName = byName(userType, commandMethods);
            var fallbacks = OnCommandChecks.fallbacks(userType, commandsByName.keySet(), fallbackMethods.keySet(),
                botCommand);
            if (botCommand == null && commandMethods.isEmpty() && actionMethods.isEmpty()) {
                continue;
            }
            var bean = beanFactory.getBean(beanName);
            commandsByName.forEach((name, methods) ->
                commands.add(new MethodCommand(bean, name, methods, fallbacks.get(name), applicationContext,
                    resolveBeans)));
            for (var method : actionMethods.keySet()) {
                actions.add(action(bean, userType, method, handlers));
            }
            if (botCommand != null || !commandsByName.isEmpty()) {
                commandBeans.add(new CommandBean(order(beanFactory, beanName, bean),
                    Stream.concat(Stream.ofNullable(botCommand), commandsByName.keySet().stream()).toList()));
            }
        }
        commandBeans.sort(Comparator.comparingInt(CommandBean::order));
        commandsFactory.registerCommands(commands);
        commandsFactory.orderCommands(commandBeans.stream()
            .flatMap(commandBean -> commandBean.commandNames().stream())
            .toList());
        commandsFactory.registerActions(actions);
    }

    /**
     * The bean's command methods by name, in the order its class file declares them; the methods it does not list
     * (inherited ones), or all of them when it cannot be read, come after, by name.
     */
    private Map<String, List<Method>> byName(Class<?> userType, Map<Method, OnCommand> commandMethods) {
        if (commandMethods.isEmpty()) {
            return Map.of();
        }
        var declared = declaredMethodNames(userType);
        Comparator<Method> declarationOrder = Comparator
            .comparingInt((Method method) -> position(declared, method))
            .thenComparing(Method::getName)
            .thenComparing((Method method) -> commandMethods.get(method).value())
            .thenComparingLong(HandlerMethods::parameterCount);
        return commandMethods.entrySet().stream()
            .sorted(Map.Entry.comparingByKey(declarationOrder))
            .collect(Collectors.groupingBy(entry -> entry.getValue().value(), LinkedHashMap::new,
                Collectors.mapping(Map.Entry::getKey, Collectors.toList())));
    }

    /** The name of the {@code @BotCommand} the class is, {@code null} when it is none. */
    @SuppressWarnings("removal")
    private static String botCommandName(Class<?> userType) {
        var botCommand = AnnotatedElementUtils.findMergedAnnotation(userType, BotCommand.class);
        return botCommand == null ? null : botCommand.value();
    }

    private List<String> declaredMethodNames(Class<?> userType) {
        try {
            return metadataReaderFactory.getMetadataReader(userType.getName()).getAnnotationMetadata()
                .getAnnotatedMethods(OnCommand.class.getName()).stream()
                .map(MethodMetadata::getMethodName)
                .toList();
        } catch (IOException ex) {
            log.debug("Cannot read the class file of {}; its commands are ordered by method name", userType.getName(),
                ex);
            return List.of();
        }
    }

    private static int position(List<String> declared, Method method) {
        var index = declared.indexOf(method.getName());
        return index < 0 ? Integer.MAX_VALUE : index;
    }

    private static long parameterCount(Method method) {
        return AnswerParameters.count(method);
    }

    /**
     * The bean's place in Spring's order, as for an injected {@code List}: the {@code @Bean} method's {@code @Order}
     * first.
     */
    private static int order(ConfigurableListableBeanFactory beanFactory, String beanName, Object bean) {
        return AnnotationAwareOrderComparator.INSTANCE.getOrder(bean,
            instance -> orderSources(beanFactory, beanName, instance));
    }

    /** The factory method and the target type, which Spring reads before the instance; none without a definition. */
    private static Object[] orderSources(ConfigurableListableBeanFactory beanFactory, String beanName, Object bean) {
        if (!beanFactory.containsBeanDefinition(beanName)
            || !(beanFactory.getMergedBeanDefinition(beanName) instanceof RootBeanDefinition definition)) {
            return null;
        }
        var sources = new ArrayList<>(2);
        var factoryMethod = definition.getResolvedFactoryMethod();
        if (factoryMethod != null) {
            sources.add(factoryMethod);
        }
        var targetType = definition.getTargetType();
        if (targetType != null && targetType != bean.getClass()) {
            sources.add(targetType);
        }
        return sources.toArray();
    }

    private ActionCommand action(Object bean, Class<?> beanType, Method method, Map<Class<?>, String> handlers) {
        var handler = beanType.getSimpleName() + "." + method.getName();
        var actionTypes = Arrays.stream(method.getParameterTypes())
            .filter(type -> type.isAnnotationPresent(CallbackAction.class))
            .toList();
        if (actionTypes.size() != 1) {
            throw new IllegalStateException("The @OnCallback method " + handler + " takes " + actionTypes.size()
                + " @CallbackAction records; it must take exactly one");
        }
        ActionType action;
        try {
            action = ActionType.of(actionTypes.getFirst());
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("The @OnCallback method " + handler + ": " + ex.getMessage(), ex);
        }
        var other = handlers.putIfAbsent(action.type(), handler);
        if (other != null) {
            throw new IllegalStateException(action.type().getSimpleName() + " is handled by two @OnCallback methods, "
                + other + " and " + handler);
        }
        return new ActionCommand(bean, method, action, applicationContext, resolveBeans);
    }

    /** A bean that makes commands: its place in Spring's order and its commands' names, in declaration order. */
    private record CommandBean(int order, List<String> commandNames) {
    }
}

package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.ArgumentResolver;
import io.github.baevkir.sessionbot.CommandContext;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.core.ResolvableType;
import reactor.core.publisher.Mono;

import java.util.HashMap;
import java.util.Map;

/**
 * The app's {@link ArgumentResolver} beans by the type each resolves, found once, at the latest when the singletons
 * exist. A resolver whose type cannot be read, one for a type the library injects, or two for one type fail startup.
 */
public class ArgumentResolvers implements SmartInitializingSingleton {

    private final ApplicationContext applicationContext;
    private volatile Map<Class<?>, ArgumentResolver<?>> resolvers;

    public ArgumentResolvers(ApplicationContext applicationContext) {
        this.applicationContext = applicationContext;
    }

    @Override
    public void afterSingletonsInstantiated() {
        resolvers();
    }

    public boolean resolves(Class<?> type) {
        return resolvers().containsKey(type);
    }

    /** The value the type's resolver gives for the context; an error when no resolver gives the type. */
    public Mono<Object> resolve(Class<?> type, CommandContext context) {
        var resolver = resolvers().get(type);
        if (resolver == null) {
            return Mono.error(new IllegalStateException("No ArgumentResolver bean resolves " + type.getName()));
        }
        return Mono.from(resolver.resolve(context)).map(Object.class::cast);
    }

    private Map<Class<?>, ArgumentResolver<?>> resolvers() {
        var found = resolvers;
        if (found == null) {
            synchronized (this) {
                found = resolvers;
                if (found == null) {
                    found = scan();
                    resolvers = found;
                }
            }
        }
        return found;
    }

    private Map<Class<?>, ArgumentResolver<?>> scan() {
        var beanFactory = (ConfigurableListableBeanFactory) applicationContext.getAutowireCapableBeanFactory();
        var beanNames = new HashMap<Class<?>, String>();
        var found = new HashMap<Class<?>, ArgumentResolver<?>>();
        for (var beanName : beanFactory.getBeanNamesForType(ArgumentResolver.class)) {
            ArgumentResolver<?> resolver = beanFactory.getBean(beanName, ArgumentResolver.class);
            var type = resolvedType(beanFactory, beanName, resolver);
            if (type == null) {
                throw new IllegalStateException("The ArgumentResolver bean '" + beanName
                    + "' does not declare the type it resolves; declare it as ArgumentResolver<T>");
            }
            if (ResolvedChecks.isInjected(type)) {
                throw new IllegalStateException("The ArgumentResolver bean '" + beanName + "' resolves "
                    + type.getSimpleName() + ", which the library injects itself");
            }
            var other = beanNames.putIfAbsent(type, beanName);
            if (other != null) {
                throw new IllegalStateException("Two ArgumentResolver beans resolve " + type.getSimpleName() + ", '"
                    + other + "' and '" + beanName + "'; keep one");
            }
            found.put(type, resolver);
        }
        return Map.copyOf(found);
    }

    /**
     * The {@code T} of the bean definition's type, which keeps a {@code @Bean} method's return type for a lambda; else
     * of the bean's class.
     */
    private static Class<?> resolvedType(ConfigurableListableBeanFactory beanFactory, String beanName,
                                         ArgumentResolver<?> resolver) {
        var beanType = beanFactory.containsBeanDefinition(beanName)
            ? beanFactory.getMergedBeanDefinition(beanName).getResolvableType()
            : ResolvableType.forInstance(resolver);
        return beanType.as(ArgumentResolver.class).getGeneric(0).resolve();
    }
}

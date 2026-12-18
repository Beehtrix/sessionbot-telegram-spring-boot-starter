package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.annotation.CallbackAction;
import io.github.baevkir.sessionbot.annotation.CommandFallback;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.annotation.OnCallback;
import io.github.baevkir.sessionbot.annotation.OnCommand;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.StringUtils;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** The startup checks of one {@code @OnCommand} command: its name, its methods, and what they declare. */
final class OnCommandChecks {
    private static final String RESERVED_CHARACTERS = "/@?&#:%";
    @SuppressWarnings("removal")
    private static final List<Class<? extends Annotation>> OTHER_ROLES =
        List.of(CommandMethod.class, CommandFallback.class, OnCallback.class);
    @SuppressWarnings("removal")
    private static final List<Class<? extends Annotation>> FALLBACK_OTHER_ROLES =
        List.of(OnCommand.class, CommandMethod.class, OnCallback.class);

    private OnCommandChecks() {
    }

    /** Fails with an {@link IllegalStateException} naming the method when the command is misdeclared. */
    static void check(Class<?> beanType, String name, List<Method> methods) {
        var declarations = methods.stream().map(MethodCommand::declaration).toList();
        var hidden = declarations.getFirst().hidden();
        checkName(beanType, name, methods.getFirst(), hidden);
        methods.forEach(method -> {
            checkRole(beanType, name, method);
            checkParameterNames(beanType, name, method);
        });
        checkParameterCounts(beanType, name, methods);
        checkAgreement(beanType, name, methods, declarations);
        if (!hidden) {
            var description = declarations.stream().map(OnCommand::description).filter(StringUtils::hasText)
                .findFirst().orElse("");
            MenuEntryChecks.descriptionProblem(description).ifPresent(problem -> {
                throw misdeclared(beanType, name, methods.getFirst(), problem);
            });
        }
    }

    /**
     * The bean's named {@code @CommandFallback} methods by the command they fall back for; fails on a misdeclared one.
     * A nameless one, or one named after the bean's own {@code @BotCommand} ({@code botCommandName}, {@code null}
     * when it is none), belongs to that class and is left out.
     */
    static Map<String, Method> fallbacks(Class<?> beanType, Set<String> commandNames,
                                         Collection<Method> fallbackMethods, String botCommandName) {
        var byName = new LinkedHashMap<String, Method>();
        fallbackMethods.forEach(method -> {
            var name = AnnotatedElementUtils.findMergedAnnotation(method, CommandFallback.class).value();
            if (name.isEmpty()) {
                // an @OnCommand that is also a fallback is reported by its own role check
                if (botCommandName == null && !commandNames.isEmpty()
                    && !AnnotatedElementUtils.hasAnnotation(method, OnCommand.class)) {
                    throw new IllegalStateException(beanType.getSimpleName() + "." + method.getName()
                        + " (@CommandFallback): name the @OnCommand it falls back for, e.g. @CommandFallback(\""
                        + commandNames.iterator().next() + "\")");
                }
                return;
            }
            checkFallbackRole(beanType, name, method);
            if (!commandNames.contains(name)) {
                if (name.equals(botCommandName)) {
                    return;
                }
                throw misdeclaredFallback(beanType, name, method, "its bean declares no @OnCommand /" + name);
            }
            var other = byName.putIfAbsent(name, method);
            if (other != null) {
                throw new IllegalStateException(beanType.getSimpleName() + "." + other.getName() + " and "
                    + beanType.getSimpleName() + "." + method.getName() + " are both the @CommandFallback of /" + name
                    + "; a command has at most one");
            }
        });
        return byName;
    }

    private static void checkName(Class<?> beanType, String name, Method method, boolean hidden) {
        var invalid = name.isEmpty() || name.chars()
            .anyMatch(character -> Character.isWhitespace(character) || RESERVED_CHARACTERS.indexOf(character) >= 0);
        if (invalid) {
            throw misdeclared(beanType, name, method,
                "the name is empty or holds whitespace or one of " + RESERVED_CHARACTERS);
        }
        if (!hidden) {
            MenuEntryChecks.nameProblem(name).ifPresent(problem -> {
                throw misdeclared(beanType, name, method, problem);
            });
        }
    }

    private static void checkRole(Class<?> beanType, String name, Method method) {
        OTHER_ROLES.stream()
            .filter(role -> AnnotatedElementUtils.hasAnnotation(method, role))
            .findFirst()
            .ifPresent(role -> {
                throw misdeclared(beanType, name, method, "it is also a @" + role.getSimpleName()
                    + "; a method has one role");
            });
        Arrays.stream(method.getParameterTypes())
            .filter(type -> type.isAnnotationPresent(CallbackAction.class))
            .findFirst()
            .ifPresent(action -> {
                throw misdeclared(beanType, name, method, "it takes the @CallbackAction record "
                    + action.getSimpleName() + "; a tap on an action is handled by an @OnCallback method");
            });
    }

    private static void checkParameterNames(Class<?> beanType, String name, Method method) {
        var names = new HashSet<String>();
        AnswerParameters.of(method).stream()
            .map(ParameterDescriptor::getName)
            .filter(parameterName -> !names.add(parameterName))
            .findFirst()
            .ifPresent(parameterName -> {
                throw misdeclared(beanType, name, method, "it takes two @Parameters named '" + parameterName
                    + "'; give each its own name");
            });
    }

    /** Methods without a template are told apart by their number of {@code @Parameter}s. */
    private static void checkParameterCounts(Class<?> beanType, String name, List<Method> methods) {
        var byCount = new HashMap<Long, Method>();
        methods.stream()
            .filter(method -> !StringUtils.hasText(MethodCommand.declaration(method).arguments()))
            .forEach(method -> {
                var count = (long) AnswerParameters.count(method);
                var other = byCount.putIfAbsent(count, method);
                if (other != null) {
                    throw new IllegalStateException(beanType.getSimpleName() + "." + other.getName() + " and "
                        + beanType.getSimpleName() + "." + method.getName() + " (@OnCommand /" + name + ") both take "
                        + count + " @Parameter(s); the methods of one command without a template are told apart by "
                        + "their number of @Parameters");
                }
            });
    }

    private static void checkAgreement(Class<?> beanType, String name, List<Method> methods,
                                       List<OnCommand> declarations) {
        var first = declarations.getFirst();
        for (int i = 1; i < declarations.size(); i++) {
            var declaration = declarations.get(i);
            if (declaration.hidden() != first.hidden()) {
                throw misdeclared(beanType, name, methods.get(i), "its hidden differs from "
                    + methods.getFirst().getName() + "'s; give every method of the command the same");
            }
            if (declaration.ephemeral() != first.ephemeral()) {
                throw misdeclared(beanType, name, methods.get(i), "its ephemeral differs from "
                    + methods.getFirst().getName() + "'s; give every method of the command the same");
            }
        }
        var descriptions = declarations.stream()
            .map(OnCommand::description)
            .filter(StringUtils::hasText)
            .distinct()
            .toList();
        if (descriptions.size() > 1) {
            throw misdeclared(beanType, name, methods.getFirst(), "its methods give two descriptions, "
                + descriptions.stream().map(description -> "'" + description + "'")
                    .collect(Collectors.joining(" and ")) + "; give it on one method");
        }
    }

    private static void checkFallbackRole(Class<?> beanType, String name, Method method) {
        FALLBACK_OTHER_ROLES.stream()
            .filter(role -> AnnotatedElementUtils.hasAnnotation(method, role))
            .findFirst()
            .ifPresent(role -> {
                throw misdeclaredFallback(beanType, name, method, "it is also a @" + role.getSimpleName()
                    + "; a method has one role");
            });
    }

    private static IllegalStateException misdeclared(Class<?> beanType, String name, Method method, String problem) {
        return new IllegalStateException(beanType.getSimpleName() + "." + method.getName() + " (@OnCommand /"
            + name + "): " + problem);
    }

    private static IllegalStateException misdeclaredFallback(Class<?> beanType, String name, Method method,
                                                             String problem) {
        return new IllegalStateException(beanType.getSimpleName() + "." + method.getName() + " (@CommandFallback /"
            + name + "): " + problem);
    }
}

package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CommandFallback;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.CommandContext;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;
import reactor.util.function.Tuple2;
import reactor.util.function.Tuples;

import java.lang.reflect.Method;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class MethodMatcher {
    private static final String PLACEHOLDER_START = "{";
    private static final String PLACEHOLDER_FINISH = "}";
    private Map<String, MethodDescriptor> invokerMethods;
    /** The {@code @CommandFallback} method; {@code null} when the command has none. */
    private MethodDescriptor fallback;

    @SuppressWarnings("removal")
    public static MethodMatcher create(Object command) {
        // Read metadata from the user class: an AOP proxy (CGLIB or JDK) does not carry the annotations.
        // The method is then resolved against the proxy, so its advice still runs on invocation.
        var commandType = ClassUtils.getUserClass(AopUtils.getTargetClass(command));
        var methods = Arrays.stream(commandType.getMethods())
            .filter(method -> method.isAnnotationPresent(CommandMethod.class))
            .peek(method -> log.debug("Find OperationMethod {} for class {}.", method, commandType))
            .map(method -> describe(command, method, method.getAnnotation(CommandMethod.class).arguments()))
            .collect(Collectors.toMap(
                MethodDescriptor::getArguments,
                Function.identity(),
                (existing, duplicate) -> {
                    throw new IllegalStateException(String.format(
                        "Duplicate @CommandMethod template '%s' in %s",
                        existing.getArguments(), commandType.getName()));
                },
                LinkedHashMap::new));

        return new MethodMatcher(methods, fallback(command, commandType));
    }

    /**
     * The one method of an action's handler: a placeholder for each of the action's components, then one for
     * each {@code @Parameter} in declaration order, so the parameters are asked for after the components.
     */
    public static MethodMatcher forAction(Object bean, Method method, int componentCount) {
        var descriptor = generated(bean, method, componentCount);
        var methods = new LinkedHashMap<String, MethodDescriptor>();
        methods.put(descriptor.getArguments(), descriptor);
        return new MethodMatcher(methods, null);
    }

    /**
     * The {@code @OnCommand} methods of one command: each one's template is its {@code arguments}, else a placeholder
     * for each of its {@code @Parameter}s in declaration order. Fails on two methods with one template. The
     * {@code fallback}, {@code null} when there is none, has no template.
     */
    public static MethodMatcher forCommand(Object bean, String name, List<Method> methods, Method fallback) {
        var descriptors = new LinkedHashMap<String, MethodDescriptor>();
        methods.forEach(method -> {
            var arguments = MethodCommand.declaration(method).arguments();
            var descriptor = StringUtils.hasText(arguments)
                ? describe(bean, method, arguments)
                : generated(bean, method, 0);
            var other = descriptors.putIfAbsent(descriptor.getArguments(), descriptor);
            if (other != null) {
                var beanType = ClassUtils.getUserClass(AopUtils.getTargetClass(bean)).getSimpleName();
                throw new IllegalStateException(beanType + "." + other.getMethod().getName() + " and " + beanType + "."
                    + method.getName() + " (@OnCommand /" + name + ") both have the template '"
                    + descriptor.getArguments() + "'; give each method its own");
            }
        });
        return new MethodMatcher(descriptors, fallback == null ? null : describe(bean, fallback, ""));
    }

    /** The {@code @CommandMethod}s, the fallback not among them. */
    public Collection<MethodDescriptor> getMethods() {
        return Collections.unmodifiableCollection(invokerMethods.values());
    }

    public Optional<MethodDescriptor> getFallback() {
        return Optional.ofNullable(fallback);
    }

    /** The method whose template matches the answers best, else the fallback. */
    public Optional<MethodDescriptor> getMatchingMethod(CommandContext commandContext) {
        return matching(commandContext.getAnswers()).or(this::getFallback);
    }

    /** The method whose template matches {@code answers} best, never the fallback. */
    public Optional<MethodDescriptor> matching(List<String> answers) {
        var defaultMethod = invokerMethods.get("");
        if (defaultMethod != null && answers.isEmpty()) {
            return Optional.of(defaultMethod);
        }

        return invokerMethods.values()
            .stream()
            .filter(methodDescriptor -> answers.size() <= methodDescriptor.getTemplate().size())
            .map(methodDescriptor -> Tuples.of(getMatchingScore(methodDescriptor.getTemplate(), answers), methodDescriptor))
            .filter(tuple -> tuple.getT1() != Integer.MIN_VALUE)
            .max(Comparator.comparingInt(Tuple2::getT1))
            .map(Tuple2::getT2);
    }

    /** The number of parts of the command's longest template. */
    public int longestTemplate() {
        return invokerMethods.values().stream().mapToInt(method -> method.getTemplate().size()).max().orElse(0);
    }

    /** A method's generated template: {@code componentCount} bare placeholders, then one per answer parameter. */
    private static MethodDescriptor generated(Object bean, Method method, int componentCount) {
        var template = new ArrayList<>(Collections.nCopies(componentCount, PLACEHOLDER_START + PLACEHOLDER_FINISH));
        var placeholders = new HashMap<String, Integer>();
        var parameters = Arrays.stream(method.getParameters())
            .map(ParameterDescriptor::handleParameter)
            .map(ParameterDescriptor.ParameterDescriptorBuilder::build)
            .toList();
        AnswerParameters.of(parameters).forEach(parameter -> {
            placeholders.put(parameter.getName(), template.size());
            template.add(PLACEHOLDER_START + parameter.getName() + PLACEHOLDER_FINISH);
        });
        return MethodDescriptor.builder()
            .method(AopUtils.selectInvocableMethod(method, bean.getClass()))
            .arguments(String.join(CommandConstants.PARAMETER_SEPARATOR, template))
            .template(List.copyOf(template))
            .placeholderIndexes(placeholders)
            .parameters(parameters)
            .build();
    }

    private static MethodDescriptor describe(Object command, Method method, String arguments) {
        var builder = MethodDescriptor.builder()
            .method(AopUtils.selectInvocableMethod(method, command.getClass()))
            .arguments(arguments);

        if (StringUtils.hasText(arguments)) {
            var template = MessageDescriptor.parse(arguments).getAnswers();
            var placeholders = new HashMap<String, Integer>();
            for (int index = 0; index < template.size(); index++) {
                var value = template.get(index);
                if (isPlaceHolder(value)) {
                    value = value.substring(PLACEHOLDER_START.length(), value.length() - PLACEHOLDER_FINISH.length());
                    placeholders.put(value, index);
                }
            }
            builder.template(template).placeholderIndexes(placeholders);
        } else {
            builder.template(Collections.emptyList()).placeholderIndexes(Collections.emptyMap());
        }

        var parameters = Arrays.stream(method.getParameters())
            .map(ParameterDescriptor::handleParameter)
            .map(ParameterDescriptor.ParameterDescriptorBuilder::build)
            .collect(Collectors.toList());

        return builder.parameters(parameters).build();
    }

    /**
     * The command's one {@code @CommandFallback} method, nameless or named after the command, without a template;
     * fails on two, or on a command method.
     */
    @SuppressWarnings("removal")
    private static MethodDescriptor fallback(Object command, Class<?> commandType) {
        var botCommand = AnnotatedElementUtils.findMergedAnnotation(commandType, BotCommand.class);
        var commandName = botCommand == null ? "" : botCommand.value();
        var fallbacks = Arrays.stream(commandType.getMethods())
            .filter(method -> method.isAnnotationPresent(CommandFallback.class))
            .filter(method -> {
                var named = method.getAnnotation(CommandFallback.class).value();
                return named.isEmpty() || named.equals(commandName);
            })
            .toList();
        if (fallbacks.size() > 1) {
            throw new IllegalStateException(commandType.getSimpleName() + " has more than one @CommandFallback method: "
                + fallbacks.stream().map(Method::getName).sorted().collect(Collectors.joining(", "))
                + "; a command has at most one");
        }
        if (fallbacks.isEmpty()) {
            return null;
        }
        var method = fallbacks.getFirst();
        if (method.isAnnotationPresent(CommandMethod.class)) {
            throw new IllegalStateException("The method " + commandType.getSimpleName() + "." + method.getName()
                + " is both a @CommandMethod and the @CommandFallback; the fallback has no template");
        }
        return describe(command, method, "");
    }

    private int getMatchingScore(List<String> template, List<String> args) {
        int score = 0;
        for (int index = 0; index < template.size(); index++) {
            var templateArg = template.get(index);
            if (isPlaceHolder(templateArg)) {
                score--;
                continue;
            }
            if (args.size() < index + 1) {
                return Integer.MIN_VALUE;
            }
            var arg = args.get(index);
            if (!templateArg.equals(arg)) {
                return Integer.MIN_VALUE;
            }
            score += 10;
        }
        return score;
    }

    /** A template's score when it matches: 10 for each literal, less 1 for each placeholder. */
    static int score(List<String> template) {
        return template.stream().mapToInt(part -> isPlaceHolder(part) ? -1 : 10).sum();
    }

    static boolean isPlaceHolder(String value) {
        return value.startsWith(PLACEHOLDER_START) && value.endsWith(PLACEHOLDER_FINISH);
    }
}

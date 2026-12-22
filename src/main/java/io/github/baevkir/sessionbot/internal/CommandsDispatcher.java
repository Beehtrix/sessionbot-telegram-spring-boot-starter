package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.DynamicParameters;
import io.github.baevkir.sessionbot.TelegramHtml;
import io.github.baevkir.sessionbot.UpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.render.ParameterRenderer;
import io.github.baevkir.sessionbot.render.ParameterRequest;
import io.github.baevkir.sessionbot.render.ScreenParameterRenderer;
import io.github.baevkir.sessionbot.error.BotCommandException;
import io.github.baevkir.sessionbot.i18n.BotLabels;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.reactivestreams.Publisher;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.ApplicationContext;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.Assert;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.lang.reflect.Method;
import java.util.*;
import java.util.stream.IntStream;


/**
 * Reflects over a {@code @BotCommand} bean's {@code @CommandMethod} methods, scores them
 * against the context's accumulated answers, binds each parameter, and either invokes the
 * best match or renders a prompt for the next missing argument.
 */
@Slf4j
public class CommandsDispatcher {
    private static final String DEFAULT_RENDERER = "defaultParameterRenderer";

    private final Object command;
    @Getter private final String commandId;
    @Getter private final String commandDescription;
    @Getter private final boolean hidden;
    @Getter private final boolean ephemeral;
    private final MethodMatcher methodMatcher;
    /** The action an {@code @OnCallback} method takes; {@code null} for a {@code @BotCommand}. */
    private final ActionType action;
    private final ParameterOptions parameterOptions;
    private final FormStep formStep;
    private final ObjectMapper mapper;
    private final ApplicationContext applicationContext;

    public CommandsDispatcher(Object command, ApplicationContext applicationContext) {
        this(command, applicationContext, true);
    }

    /** Without {@code resolveBeans}, built only for the startup checks: the options providers are not looked up. */
    public CommandsDispatcher(Object command, ApplicationContext applicationContext, boolean resolveBeans) {
        this(command, botCommand(command), applicationContext, resolveBeans);
    }

    @SuppressWarnings("removal")
    private CommandsDispatcher(Object command, BotCommand botCommand, ApplicationContext applicationContext,
                               boolean resolveBeans) {
        this(command, botCommand.value(), botCommand.description(), botCommand.hidden(), botCommand.ephemeral(),
            checked(botCommand.value(), MethodMatcher.create(command)), null, applicationContext, resolveBeans);
    }

    private CommandsDispatcher(Object command, String commandId, String commandDescription, boolean hidden,
                               boolean ephemeral, MethodMatcher methodMatcher, ActionType action,
                               ApplicationContext applicationContext, boolean resolveBeans) {
        this.command = command;
        this.commandId = commandId;
        this.commandDescription = commandDescription;
        this.hidden = hidden;
        this.ephemeral = ephemeral;
        this.methodMatcher = methodMatcher;
        this.action = action;
        mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        this.parameterOptions = new ParameterOptions(commandId, methodMatcher.getMethods(), applicationContext, mapper,
            resolveBeans);
        this.formStep = new FormStep(parameterOptions, mapper, this::labels, this::fieldPrompt);
        this.applicationContext = applicationContext;
        if (resolveBeans && applicationContext.containsBean(DEFAULT_RENDERER)) {
            // the options prompt and the built-in renderers take it as one, so a bean of another type fails startup
            applicationContext.getBean(DEFAULT_RENDERER, ParameterRenderer.class);
        }
        if (resolveBeans) {
            methodMatcher.getMethods()
                .forEach(method -> RendererChecks.checkFormBeans(commandId, method, applicationContext));
            methodMatcher.getMethods().forEach(this::checkResolvers);
            methodMatcher.getFallback().ifPresent(this::checkResolvers);
        }
    }

    /** A hidden command, keyed by the action, for one {@code @OnCallback} method; the action binds from the first answers. */
    public static CommandsDispatcher forAction(Object bean, Method method, ActionType action,
                                               ApplicationContext applicationContext, boolean resolveBeans) {
        return new CommandsDispatcher(bean, action.key(), "", true, false,
            checked(action.key(), MethodMatcher.forAction(bean, method, action.componentCount())), action,
            applicationContext, resolveBeans);
    }

    /** A command over the {@code @OnCommand} methods of one bean that share its name. */
    public static CommandsDispatcher forCommand(Object bean, String name, String description, boolean hidden,
                                                boolean ephemeral, List<Method> methods, Method fallback,
                                                ApplicationContext applicationContext, boolean resolveBeans) {
        return new CommandsDispatcher(bean, name, description, hidden, ephemeral,
            checked(name, MethodMatcher.forCommand(bean, name, methods, fallback)), null, applicationContext,
            resolveBeans);
    }

    public InvocationResult invoke(ConversationState context) {
        return invoke(context, OptionalInt.empty());
    }

    /** Invokes the matched method, or asks the parameter at {@code requestedPosition}, else the first one missing. */
    public InvocationResult invoke(ConversationState context, OptionalInt requestedPosition) {
        var invocationResult = new InvocationResult();
        log.debug("Invoking command '{}' with answers {}", commandId, context.getAnswers());

        try {
            var methodDescriptor = findInvokerMethod(context, invocationResult);
            if (methodDescriptor == null) {
                if (invocationResult.invocationArgument != null) {
                    return invocationResult;
                }
                throw new BotCommandException(context, new IllegalStateException(
                    "Cannot find command method for " + context.getCommand() + " with arguments " + context.getAnswers()));
            }
            invocationResult.invocationMethod = methodDescriptor.getMethod();

            var answers = context.getAnswers();
            var args = new ArrayList<>();
            for (ParameterDescriptor parameter : methodDescriptor.getParameters()) {
                if (invocationResult.hasErrors()) {
                    continue;
                }

                if (parameter.isAnnotated()) {
                    // null without an answer: an optional one skipped, or one asked for below
                    var argument = getArgument(answers, methodDescriptor, parameter).orElse(null);
                    invocationResult.addArgument(argument);
                    args.add(argument);
                    continue;
                }
                if (parameter.getParameterRecord() != null) {
                    // built below, once each of its components has an answer
                    args.add(null);
                    continue;
                }
                if (parameter.getResolved() != null) {
                    // filled when the method runs, by withResolved
                    args.add(null);
                    continue;
                }

                if (action != null && action.type().equals(parameter.getParameterType())) {
                    args.add(action.decode(answers).orElseThrow(() -> new IllegalStateException(
                        "The answers " + answers + " do not decode to " + action.type().getSimpleName())));
                } else if (UpdateWrapper.class.equals(parameter.getParameterType()) && parameter.getName().equals("command")) {
                    args.add(context.getCommandUpdate());
                } else if (UpdateWrapper.class.equals(parameter.getParameterType()) && parameter.getName().equals("update")) {
                    args.add(context.getCurrentUpdate().orElse(null));
                } else if (Update.class.equals(parameter.getParameterType()) && parameter.getName().equals("update")) {
                    args.add(context.getCurrentUpdate().map(UpdateWrapper::getUpdate).orElse(null));
                } else if (User.class.equals(parameter.getParameterType()) && parameter.getName().equals("from")) {
                    args.add(context.getCommandUpdate().getFrom());
                } else if (String.class.equals(parameter.getParameterType()) && parameter.getName().equals("chatId")) {
                    args.add(context.getChatId());
                } else if (DynamicParameters.class.equals(parameter.getParameterType())) {
                    args.add(context.getDynamicParams());
                } else if (CommandContext.class.equals(parameter.getParameterType())) {
                    args.add(context);
                } else {
                    throw new BotCommandException(context, new IllegalArgumentException(String.format(
                        "Cannot resolve parameter '%s' of type %s in command '%s'. "
                            + "Annotate it with @Parameter or use a supported auto-injection type "
                            + "(UpdateWrapper command/update, Update update, User from, String chatId, DynamicParameters, CommandContext).",
                        parameter.getName(), parameter.getParameterType().getName(), commandId)));
                }

            }

            var requested = requested(methodDescriptor, requestedPosition);
            var unanswered = requested.or(() -> unanswered(context, methodDescriptor, answers));
            if (unanswered.isPresent()) {
                var parameter = unanswered.get();
                var index = methodDescriptor.getPlaceholderIndexes().get(parameter.getName());
                var asked = new AskedParameter(parameter.getName(), index);
                invocationResult.askedParameter = asked;
                var form = methodDescriptor.formOf(parameter);
                if (form.isPresent()) {
                    log.debug("Showing the form of '{}' of command '{}'", parameter.getName(), commandId);
                    if (requested.isPresent()) {
                        // Change: the field is open again, so the form waits for it
                        context.clearAnswer(index);
                    }
                    invocationResult.invocationArgument = formStep.show(context, methodDescriptor, form.get(), requested);
                    return invocationResult;
                }
                log.debug("Asking '{}' of command '{}'", parameter.getName(), commandId);
                var prompt = prompt(parameter, index, context,
                    labels().missingParameter(context, escapedDisplayName(parameter, context)));
                if (methodDescriptor.getForms().isEmpty()) {
                    // a form another method of the command showed is not this step's
                    context.showsForm(List.of());
                    invocationResult.invocationArgument = prompt;
                    return invocationResult;
                }
                invocationResult.invocationArgument = Flux.concat(formStep.values(context, methodDescriptor),
                    Flux.defer(() -> {
                        context.asking(asked);
                        return prompt;
                    }));
                return invocationResult;
            }
            var parameters = methodDescriptor.getParameters();
            for (int i = 0; i < parameters.size(); i++) {
                var parameterRecord = parameters.get(i).getParameterRecord();
                if (parameterRecord != null) {
                    args.set(i, build(parameterRecord, answers, methodDescriptor));
                }
            }

            if (!invocationResult.hasErrors()) {
                invocationResult.invocation = withResolved(context, methodDescriptor, args)
                    .flatMap(arguments -> Mono.fromSupplier(
                        () -> {
                            ReflectionUtils.makeAccessible(invocationResult.invocationMethod);
                            return ReflectionUtils.invokeMethod(
                                invocationResult.invocationMethod,
                                command,
                                arguments.toArray()
                            );
                        }))
                    .flatMapMany(result -> InvocationResultResolver.of(result,
                        response -> applicationContext.getBean(ResponseExecutor.class).execute(response, context)).resolve())
                    .onErrorMap(error -> new BotCommandException(context, error));
            }
        } catch (BotCommandException error) {
            log.debug("Command '{}' invocation failed in chat {}", commandId, context.getChatId(), error);
            invocationResult.invocationError = error;
        } catch (Throwable error) {
            log.debug("Command '{}' invocation failed in chat {}", commandId, context.getChatId(), error);
            invocationResult.invocationError = new BotCommandException(context, error);
        }

        return invocationResult;
    }

    /**
     * Writes the latest update's answers at the position they address, or records the position an update without
     * answers asks again. A position no method of the command takes, or a prompt whose parameter no method has there,
     * writes nothing. A skip button clears its answer; its empty answer is left by {@link #leaveSkipped}.
     */
    public void place(ConversationState conversation) {
        var update = conversation.getCurrentUpdate();
        if (update.isEmpty()) {
            ignoreOpeningOutOfRange(conversation);
            return;
        }
        var params = update.get().getDynamicParams();
        var pending = conversation.getPendingArguments();
        var committed = conversation.getCommittedAnswers();
        var current = methodMatcher.matching(committed);
        if (pending.isEmpty()) {
            var skip = skipIndex(params);
            if (skip.isPresent()) {
                // the step sees the skipped parameter unanswered; leaveSkipped writes its empty answer afterwards
                conversation.clearAnswer(skip.getAsInt());
            } else if (!params.needRefreshContext()) {
                var target = target(conversation, params, current, pending);
                var asksAgain = params.getAnswerPosition().isPresent()
                    || conversation.answeredPrompt().map(ConversationState.Prompt::asked).isPresent();
                if (asksAgain && target.isPresent()) {
                    conversation.requestAsk(target.getAsInt());
                }
            }
            conversation.dropPending();
            return;
        }
        var target = target(conversation, params, current, pending);
        if (target.isEmpty()) {
            log.debug("Command '{}': the answers {} address no position it has, so they are dropped", commandId, pending);
            conversation.dropPending();
            return;
        }
        var position = target.getAsInt();
        if (current.isPresent() && forks(current.get(), position, pending, committed)) {
            branch(conversation, current.get(), position, pending);
            return;
        }
        if (params.getAnswerPosition().isPresent() && current.isPresent() && !fits(committed, position, pending)) {
            log.debug("Command '{}' has no method taking {} at position {}", commandId, pending, position);
            conversation.dropPending();
            return;
        }
        conversation.write(position, pending);
    }

    /**
     * After a step of a skip button, leaves the empty answer at the index it skips, so that parameter is not asked
     * again. The step itself saw no answer there, so its optional parameter was {@code null}.
     */
    public void leaveSkipped(ConversationState conversation) {
        if (conversation.getCurrentUpdate().isEmpty() || !conversation.getCurrentUpdate().get().getAnswers().isEmpty()) {
            return;
        }
        var skip = skipIndex(conversation.getCurrentUpdate().get().getDynamicParams());
        if (skip.isPresent() && skip.getAsInt() < methodMatcher.longestTemplate()
            && fits(conversation.getCommittedAnswers(), skip.getAsInt(), List.of(""))) {
            conversation.write(skip.getAsInt(), List.of(""));
        }
    }

    /** Whether a template matches the answers, the fallback aside. */
    public boolean matches(List<String> answers) {
        return methodMatcher.matching(answers).isPresent();
    }

    public boolean hasFallback() {
        return methodMatcher.getFallback().isPresent();
    }

    /**
     * The first answer its parameter does not accept: one outside its options (see {@link ParameterOptions#accepts}),
     * or one that does not convert to its type; empty when there is none.
     */
    public Mono<RejectedAnswer> rejectedAnswer(CommandContext context) {
        var answers = context.getAnswers();
        return Mono.justOrEmpty(methodMatcher.getMatchingMethod(context))
            .flatMapMany(method -> Flux.fromIterable(method.getAnswerParameters())
                .filter(parameter -> isChecked(answers, method.getPlaceholderIndexes().get(parameter.getName()), parameter))
                .sort(Comparator.comparingInt(parameter -> method.getPlaceholderIndexes().get(parameter.getName())))
                .concatMap(parameter -> rejected(method, method.getPlaceholderIndexes().get(parameter.getName()),
                    parameter, answers, context)))
            .next();
    }

    /**
     * Asks again for a parameter whose answer was rejected, with a hint saying why; a form field in a new message that
     * replaces the one showing it.
     */
    public Publisher<? extends PartialBotApiMethod<?>> reask(ConversationState context, RejectedAnswer rejected) {
        log.debug("Answer for '{}' of command '{}' is {}, asking again", rejected.parameter().getName(), commandId,
            rejected.anOption() ? "not one of its options" : "not a valid value");
        var field = escapedDisplayName(rejected.parameter(), context);
        var text = rejected.anOption() ? labels().notAnOption(context, field) : labels().invalidAnswer(context, field);
        if (rejected.method().formOf(rejected.parameter()).isPresent()) {
            return formStep.reask(context, rejected.method(), rejected.parameter(), text);
        }
        return prompt(rejected.parameter(), rejected.index(), context, text);
    }

    /** The parameter's display name in the viewer's language, HTML-escaped, as its prompt names it. */
    static String escapedDisplayName(ParameterDescriptor parameter, CommandContext context, BotLabels labels) {
        return TelegramHtml.escape(labels.resolve(parameter.getDisplayName(), context));
    }

    private static MethodMatcher checked(String commandId, MethodMatcher methodMatcher) {
        // a record's own mistake first, which would otherwise read as a missing placeholder
        methodMatcher.getMethods().forEach(method -> {
            ResolvedChecks.check(commandId, method);
            RecordChecks.check(commandId, method);
            RendererChecks.check(commandId, method);
        });
        methodMatcher.getFallback().ifPresent(fallback -> {
            ResolvedChecks.check(commandId, fallback);
            RecordChecks.check(commandId, fallback);
            RecordChecks.checkFallback(commandId, fallback);
        });
        TemplateChecks.check(commandId, methodMatcher.getMethods());
        methodMatcher.getFallback().ifPresent(fallback -> TemplateChecks.checkFallback(commandId, fallback));
        return methodMatcher;
    }

    @SuppressWarnings("removal")
    private static BotCommand botCommand(Object command) {
        var commandType = ClassUtils.getUserClass(AopUtils.getTargetClass(command));
        var botCommand = AnnotatedElementUtils.findMergedAnnotation(commandType, BotCommand.class);
        Assert.notNull(botCommand, () -> commandType.getName() + " is not annotated with @BotCommand");
        if (!botCommand.hidden()) {
            MenuEntryChecks.nameProblem(botCommand.value())
                .or(() -> MenuEntryChecks.descriptionProblem(botCommand.description()))
                .ifPresent(problem -> {
                    throw new IllegalStateException(commandType.getSimpleName() + " (@BotCommand /"
                        + botCommand.value() + "): " + problem);
                });
        }
        return botCommand;
    }

    /**
     * The arguments with every {@code @Resolved} place filled, each type resolved once, in declaration order; the
     * arguments as they are when the method takes none.
     */
    private Mono<List<Object>> withResolved(ConversationState context, MethodDescriptor method, List<Object> args) {
        var parameters = method.getParameters();
        var places = IntStream.range(0, parameters.size())
            .filter(place -> parameters.get(place).getResolved() != null)
            .boxed()
            .toList();
        if (places.isEmpty()) {
            return Mono.just(args);
        }
        var resolvers = applicationContext.getBean(ArgumentResolvers.class);
        var types = places.stream().map(place -> parameters.get(place).getResolved().type()).distinct().toList();
        return Flux.fromIterable(types)
            .concatMap(type -> resolvers.resolve(type, context)
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .map(value -> Map.entry(type, value)))
            .collectMap(Map.Entry::getKey, Map.Entry::getValue)
            .map(values -> {
                var filled = new ArrayList<>(args);
                for (var place : places) {
                    var parameter = parameters.get(place);
                    var resolved = parameter.getResolved();
                    var value = values.get(resolved.type());
                    filled.set(place, resolved.optional() ? value : value.orElseThrow(() -> new IllegalStateException(
                        "The ArgumentResolver of " + resolved.type().getSimpleName()
                            + " gave no value for the parameter " + parameter.getName())));
                }
                return filled;
            });
    }

    /** Every {@code @Resolved} type of the method has a resolver; the bean is looked up only for such a method. */
    private void checkResolvers(MethodDescriptor method) {
        method.getParameters().stream()
            .filter(parameter -> parameter.getResolved() != null)
            .forEach(parameter -> {
                var type = parameter.getResolved().type();
                if (!applicationContext.getBean(ArgumentResolvers.class).resolves(type)) {
                    throw new IllegalStateException("Command '" + commandId + "', method "
                        + method.getMethod().getName() + ": no ArgumentResolver<" + type.getSimpleName()
                        + "> bean resolves the @Resolved parameter " + parameter.getName());
                }
            });
    }

    /** An opening command's {@code #at} past every template is ignored, as a later update's is. */
    private void ignoreOpeningOutOfRange(ConversationState conversation) {
        var position = conversation.getCommandUpdate().getDynamicParams().getAnswerPosition();
        if (position.isPresent() && position.getAsInt() >= methodMatcher.longestTemplate()) {
            log.debug("Command '{}' has no position {}", commandId, position.getAsInt());
            conversation.clearAnswers();
        }
    }

    /** Where the latest update's answers go, by the order of the rules; empty when they go nowhere. */
    private OptionalInt target(ConversationState conversation, DynamicParameters params,
                               Optional<MethodDescriptor> current, List<String> pending) {
        var explicit = params.getAnswerPosition();
        if (explicit.isPresent()) {
            if (explicit.getAsInt() >= methodMatcher.longestTemplate()) {
                log.debug("Command '{}' has no position {}", commandId, explicit.getAsInt());
                return OptionalInt.empty();
            }
            return explicit;
        }
        if (params.needRefreshContext()) {
            // the refreshed conversation starts from the opening command, so an older prompt's position is gone
            return OptionalInt.of(conversation.firstGap());
        }
        var committed = conversation.getCommittedAnswers();
        var answered = conversation.answeredPrompt();
        if (answered.isPresent()) {
            var asked = answered.get().asked();
            return asked == null ? OptionalInt.of(conversation.firstGap())
                : positionOf(asked, current, committed, pending);
        }
        var typed = conversation.typedField();
        if (typed.isPresent()) {
            return positionOf(typed.get(), current, committed, pending);
        }
        return conversation.latestPrompt().map(ConversationState.Prompt::asked)
            .map(asked -> positionOf(asked, current, committed, pending))
            .orElseGet(() -> OptionalInt.of(conversation.firstGap()));
    }

    /**
     * The asked parameter's position in the matched method; empty when that method has no parameter of its name, and
     * no method takes the answers at the asked position under that name either.
     */
    private OptionalInt positionOf(AskedParameter asked, Optional<MethodDescriptor> current, List<String> committed,
                                   List<String> pending) {
        if (current.isEmpty()) {
            return OptionalInt.of(asked.position());
        }
        var index = current.get().getPlaceholderIndexes().get(asked.name());
        if (index != null) {
            return OptionalInt.of(index);
        }
        // clearing a rejected last answer can leave a shorter method matched: the method that asked takes it back
        var asker = pending.isEmpty() ? Optional.<MethodDescriptor>empty()
            : methodMatcher.matching(placed(committed, asked.position(), pending));
        if (asker.map(method -> Objects.equals(method.getPlaceholderIndexes().get(asked.name()), asked.position()))
            .orElse(false)) {
            return OptionalInt.of(asked.position());
        }
        log.debug("Command '{}': the prompt for '{}' is stale", commandId, asked.name());
        return OptionalInt.empty();
    }

    /** Whether some method of the command takes {@code values} written from {@code position} on. */
    private boolean fits(List<String> committed, int position, List<String> values) {
        return methodMatcher.matching(placed(committed, position, values)).isPresent();
    }

    /** Whether the answer at {@code position} changes a literal of the matched method's template. */
    private static boolean forks(MethodDescriptor current, int position, List<String> pending, List<String> committed) {
        var template = current.getTemplate();
        if (position >= template.size() || MethodMatcher.isPlaceHolder(template.get(position))) {
            return false;
        }
        return position >= committed.size() || !Objects.equals(committed.get(position), pending.getFirst());
    }

    /**
     * Starts the branch a changed literal leads to: the literals stay, and each answer of the old branch moves to the
     * new branch's placeholder of its name; the rest is dropped.
     */
    private void branch(ConversationState conversation, MethodDescriptor current, int position, List<String> pending) {
        var committed = conversation.getCommittedAnswers();
        var written = placed(committed, position, pending);
        var end = position + pending.size();
        var literals = new ArrayList<>(written.subList(0, end));
        for (int i = end; i < written.size(); i++) {
            putAt(literals, i, isLiteral(current, i) ? written.get(i) : null);
        }
        while (literals.getLast() == null) {
            literals.removeLast();
        }
        var next = methodMatcher.matching(literals);
        if (next.isEmpty()) {
            log.debug("Command '{}': no branch starts with {}", commandId, literals);
            conversation.replaceAnswers(written.subList(0, end));
            return;
        }
        var result = new ArrayList<>(written.subList(0, end));
        for (int i = end; i < literals.size(); i++) {
            putAt(result, i, isLiteral(next.get(), i) ? literals.get(i) : null);
        }
        current.getPlaceholderIndexes().forEach((name, index) -> {
            var nextIndex = next.get().getPlaceholderIndexes().get(name);
            if (index > position && index < committed.size() && committed.get(index) != null
                && nextIndex != null && nextIndex >= end) {
                putAt(result, nextIndex, committed.get(index));
            }
        });
        conversation.replaceAnswers(result);
        log.debug("Command '{}': new branch {} → {}", commandId, current.getArguments(), next.get().getArguments());
    }

    private static boolean isLiteral(MethodDescriptor method, int index) {
        var template = method.getTemplate();
        return index < template.size() && !MethodMatcher.isPlaceHolder(template.get(index));
    }

    private static List<String> placed(List<String> committed, int position, List<String> values) {
        var result = new ArrayList<>(committed);
        for (int i = 0; i < values.size(); i++) {
            putAt(result, position + i, values.get(i));
        }
        return result;
    }

    private static void putAt(List<String> target, int index, String value) {
        while (target.size() <= index) {
            target.add(null);
        }
        target.set(index, value);
    }

    private static OptionalInt skipIndex(DynamicParameters params) {
        var skip = params.getParam(CommandConstants.SKIP_ANSWER_DYNAMIC_PARAM);
        if (skip == null) {
            return OptionalInt.empty();
        }
        try {
            var index = Integer.parseInt(skip);
            return index < 0 ? OptionalInt.empty() : OptionalInt.of(index);
        } catch (NumberFormatException ex) {
            return OptionalInt.empty();
        }
    }

    /** The answer's rejection: outside the parameter's options first, else not converting to its type. */
    private Mono<RejectedAnswer> rejected(MethodDescriptor method, int index, ParameterDescriptor parameter,
                                          List<String> answers, CommandContext context) {
        var answer = answers.get(index);
        return parameterOptions.accepts(parameter, answer, context)
            .flatMap(accepted -> {
                if (!accepted) {
                    return Mono.just(new RejectedAnswer(index, parameter, true, method));
                }
                return converts(answer, parameter, context) ? Mono.empty()
                    : Mono.just(new RejectedAnswer(index, parameter, false, method));
            });
    }

    /**
     * Whether the answer converts as {@link #getArgument} converts it. An empty answer and the null marker are left to
     * the invocation, as before. A tapped answer that does not convert is the bot's own button value, so it is a
     * warning; a typed one is the person's typo.
     */
    private boolean converts(String answer, ParameterDescriptor parameter, CommandContext context) {
        if (answer.isEmpty() || CommandConstants.NULL_ANSWER.equals(answer)) {
            return true;
        }
        try {
            mapper.convertValue(answer, parameter.getParameterType());
            return true;
        } catch (RuntimeException ex) {
            if (tapped(context)) {
                log.warn("Command '{}': the tapped answer '{}' for '{}' does not convert to {}, so it is asked again",
                    commandId, answer, parameter.getName(), parameter.getParameterType().getName(), ex);
            } else {
                log.debug("Command '{}': the answer '{}' for '{}' does not convert to {}",
                    commandId, answer, parameter.getName(), parameter.getParameterType().getName(), ex);
            }
            return false;
        }
    }

    /** Whether the update that brought the latest answers is a button tap. */
    private static boolean tapped(CommandContext context) {
        var update = context.getCurrentUpdate().orElse(context.getCommandUpdate());
        return update != null && update.getUpdate().getCallbackQuery() != null;
    }

    /**
     * The parameter to ask for: of those without an answer that cannot be skipped, the one whose placeholder comes
     * first in the template, since a prompted answer takes the template's next position; a form asks its fields
     * together, where its first one is.
     */
    private Optional<ParameterDescriptor> unanswered(CommandContext context, MethodDescriptor methodDescriptor,
                                                     List<String> answers) {
        return methodDescriptor.getAnswerParameters().stream()
            .filter(parameter -> getArgument(answers, methodDescriptor, parameter).isEmpty()
                && !skipped(context, methodDescriptor, parameter)
                && !skippedEarlier(answers, methodDescriptor, parameter))
            .min(Comparator.<ParameterDescriptor>comparingInt(parameter -> askingOrder(methodDescriptor, parameter))
                .thenComparingInt(parameter -> methodDescriptor.getPlaceholderIndexes().get(parameter.getName())));
    }

    /**
     * Where a parameter is asked among the others: a form field where its form's first field is, so a parameter whose
     * placeholder sits between the form's fields is asked after the form; any other at its own position.
     */
    private static int askingOrder(MethodDescriptor methodDescriptor, ParameterDescriptor parameter) {
        var indexes = methodDescriptor.getPlaceholderIndexes();
        return methodDescriptor.formOf(parameter)
            .map(form -> form.components().stream().mapToInt(field -> indexes.get(field.getName())).min().orElseThrow())
            .orElseGet(() -> indexes.get(parameter.getName()));
    }

    /** The answer parameter at {@code position}, when one was asked for. */
    private static Optional<ParameterDescriptor> requested(MethodDescriptor methodDescriptor, OptionalInt position) {
        if (position.isEmpty()) {
            return Optional.empty();
        }
        return methodDescriptor.getAnswerParameters().stream()
            .filter(parameter -> Objects.equals(methodDescriptor.getPlaceholderIndexes().get(parameter.getName()),
                position.getAsInt()))
            .findFirst();
    }

    /** Whether the update skips the optional parameter: a form's Skip skips its own field only. */
    private static boolean skipped(CommandContext context, MethodDescriptor methodDescriptor,
                                   ParameterDescriptor parameter) {
        var index = methodDescriptor.getPlaceholderIndexes().get(parameter.getName());
        var formField = methodDescriptor.formOf(parameter).isPresent();
        return !parameter.isRequired() && context.getCurrentUpdate()
            .map(UpdateWrapper::getDynamicParams)
            .map(params -> formField ? skipIndex(params).equals(OptionalInt.of(index)) : params.canSkipAnswer(index))
            .orElse(false);
    }

    /**
     * Whether an earlier update skipped the optional parameter: its empty answer stays and is no value, whatever its
     * type would convert it to.
     */
    private static boolean skippedEarlier(List<String> answers, MethodDescriptor methodDescriptor,
                                          ParameterDescriptor parameter) {
        var index = methodDescriptor.getPlaceholderIndexes().get(parameter.getName());
        return !parameter.isRequired() && index < answers.size() && "".equals(answers.get(index));
    }

    /** The record of its components' answers, a skipped one null; its constructor's exception is the command's. */
    private Object build(ParameterRecord parameterRecord, List<String> answers, MethodDescriptor methodDescriptor) {
        var values = parameterRecord.components().stream()
            .<Object>map(component -> getArgument(answers, methodDescriptor, component).orElse(null))
            .toList();
        return parameterRecord.construct(values);
    }

    private Optional<?> getArgument(List<String> answers, MethodDescriptor methodDescriptor, ParameterDescriptor parameter) {
        var argumentIndex = methodDescriptor.getPlaceholderIndexes().get(parameter.getName());
        Assert.notNull(
            argumentIndex,
            () -> String.format("Placeholder %s is not defined in %s", parameter.getName(), methodDescriptor.getArguments())
        );
        if (skippedEarlier(answers, methodDescriptor, parameter)) {
            return Optional.empty();
        }
        if (argumentIndex < answers.size()) {
            return Optional.ofNullable(answers.get(argumentIndex))
                .map(answer -> {
                    if (CommandConstants.NULL_ANSWER.equals(answer)) {
                        return null;
                    }
                   return mapper.convertValue(answer, parameter.getParameterType());
                });
        }
        return Optional.empty();
    }

    /**
     * Asks for a parameter, offering its options; a screen renderer's response runs as the conversation's prompt, and
     * its failure is the command's.
     */
    private Publisher<? extends PartialBotApiMethod<?>> prompt(ParameterDescriptor parameter, Integer index,
                                                              ConversationState conversation, String text) {
        var renderer = getRenderer(parameter);
        return parameterOptions.of(parameter, conversation)
            .<PartialBotApiMethod<?>>flatMapMany(options -> {
                var request = ParameterRequest.builder()
                    .index(index)
                    .text(text)
                    .parameterType(parameter.getParameterType())
                    .required(parameter.isRequired())
                    .context(conversation)
                    .options(options)
                    .build();
                if (renderer instanceof ScreenParameterRenderer screenRenderer) {
                    return Flux.from(screenRenderer.render(request))
                        .concatMap(response -> applicationContext.getBean(ResponseExecutor.class)
                            .prompt(response, conversation))
                        .onErrorMap(error -> error instanceof BotCommandException
                            ? error
                            : new BotCommandException(conversation, error));
                }
                return ((ParameterRenderer) renderer).render(request);
            });
    }

    /** A form field's prompt through its plain renderer; a screen renderer, which a form cannot show, fails the command. */
    private Publisher<? extends PartialBotApiMethod<?>> fieldPrompt(ParameterDescriptor field, int position,
                                                                   ConversationState conversation, String text) {
        try {
            if (getRenderer(field) instanceof ScreenParameterRenderer) {
                throw new IllegalStateException("Command '" + commandId + "': the form field '" + field.getName()
                    + "' has a ScreenParameterRenderer, which a form cannot show");
            }
            return prompt(field, position, conversation, text);
        } catch (RuntimeException ex) {
            return Flux.error(new BotCommandException(conversation, ex));
        }
    }

    /** Whether an answer is there to check; an optional parameter's skip (empty) or null marker is not. */
    private static boolean isChecked(List<String> answers, Integer index, ParameterDescriptor parameter) {
        if (index == null || index >= answers.size() || answers.get(index) == null) {
            return false;
        }
        var answer = answers.get(index);
        return parameter.isRequired() || !answer.isEmpty() && !CommandConstants.NULL_ANSWER.equals(answer);
    }

    private String escapedDisplayName(ParameterDescriptor parameter, CommandContext context) {
        return escapedDisplayName(parameter, context, labels());
    }

    private BotLabels labels() {
        return applicationContext.getBean(BotLabels.class);
    }

    private ParameterRenderer getDefaultRenderer() {
        return applicationContext.getBean(DEFAULT_RENDERER, ParameterRenderer.class);
    }

    /** The parameter's renderer, by its type if given, else by its name: a plain or a screen one. */
    private Object getRenderer(ParameterDescriptor parameter) {
        var renderer = parameter.getRendererType() != ParameterRenderer.class
            ? applicationContext.getBean(parameter.getRendererType())
            : applicationContext.getBean(parameter.getRenderer());
        if (!(renderer instanceof ParameterRenderer) && !(renderer instanceof ScreenParameterRenderer)) {
            throw new IllegalStateException("The renderer of parameter '" + parameter.getName() + "' of command '"
                + commandId + "' is " + renderer.getClass().getName()
                + ", which is neither a ParameterRenderer nor a ScreenParameterRenderer");
        }
        return renderer;
    }

    private MethodDescriptor findInvokerMethod(CommandContext commandContext, InvocationResult invocationResult) {
        return methodMatcher.getMatchingMethod(commandContext).orElseGet(() -> {
            var options = String.join(CommandConstants.PARAMETER_SEPARATOR,
                commandContext.getAnswers().stream().filter(Objects::nonNull).toList());
            log.debug("No method matched command '{}' with answers {}, rendering options prompt", commandContext.getCommand(), commandContext.getAnswers());
            invocationResult.invocationArgument = getDefaultRenderer().render(
                ParameterRequest.builder()
                    .context(commandContext)
                    .required(true)
                    .text(labels().unsupportedOptions(commandContext, TelegramHtml.escape(options), TelegramHtml.escape(commandContext.getCommand())))
                    .parameterType(String.class)
                    .build()
            );
            return null;
        });
    }

    @Getter
    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    public static class InvocationResult {
        private Publisher<? extends PartialBotApiMethod<?>> invocation;
        private Publisher<? extends PartialBotApiMethod<?>> invocationArgument;
        private Method invocationMethod;
        private final List<Object> commandArguments = new ArrayList<>();
        private Throwable invocationError;
        /** The parameter a prompting step asks; {@code null} for the prompt when no method matches. */
        private AskedParameter askedParameter;

        public boolean hasErrors() {
            return invocationError != null;
        }

        private void addArgument(Object argument) {
            commandArguments.add(argument);
        }
    }

    /**
     * An answer at {@code index} that {@code parameter} of {@code method} rejects: outside its options when
     * {@code anOption}, else not converting.
     */
    public record RejectedAnswer(int index, ParameterDescriptor parameter, boolean anOption, MethodDescriptor method) {
    }
}

package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.annotation.Resolved;

/** Startup checks of a method's {@code @Resolved} parameters, which a resolver fills and never an answer. */
final class ResolvedChecks {

    private ResolvedChecks() {
    }

    static void check(String commandId, MethodDescriptor method) {
        for (var parameter : method.getParameters()) {
            var declared = parameter.getParameter();
            if (declared.isAnnotationPresent(Resolved.class) && declared.isAnnotationPresent(Parameter.class)) {
                throw RecordChecks.misconfigured(commandId, method, "the parameter " + parameter.getName()
                    + " is both @Resolved and a @Parameter; it is one or the other");
            }
            if (parameter.getResolved() != null) {
                checkType(commandId, method, parameter.getName(), parameter.getResolved());
            } else if (parameter.getParameterRecord() != null) {
                checkComponents(commandId, method, parameter.getParameterRecord());
            }
        }
    }

    /** Whether the library injects the type itself, so no resolver may give it. */
    static boolean isInjected(Class<?> type) {
        return RecordChecks.INJECTED_TYPES.contains(type) || type == String.class;
    }

    private static void checkType(String commandId, MethodDescriptor method, String name, ResolvedArgument resolved) {
        if (resolved.type() == null) {
            throw RecordChecks.misconfigured(commandId, method, "the @Resolved parameter " + name
                + " is a raw Optional; give it the type its resolver gives, as Optional<T>");
        }
        if (isInjected(resolved.type())) {
            throw RecordChecks.misconfigured(commandId, method, "the @Resolved parameter " + name + " is a "
                + resolved.type().getSimpleName() + ", which the library injects itself; take it without @Resolved");
        }
    }

    /** {@code @Resolved} on a component lands on the canonical constructor's parameter, as it targets parameters. */
    private static void checkComponents(String commandId, MethodDescriptor method, ParameterRecord parameterRecord) {
        var components = parameterRecord.type().getRecordComponents();
        var constructorParameters = parameterRecord.constructor().getParameters();
        for (int i = 0; i < components.length; i++) {
            if (constructorParameters[i].isAnnotationPresent(Resolved.class)) {
                throw RecordChecks.misconfigured(commandId, method, "the component " + components[i].getName() + " of "
                    + parameterRecord.type().getSimpleName() + " is @Resolved, but a record's components are answers; "
                    + "take it as a parameter of the method");
            }
        }
    }
}

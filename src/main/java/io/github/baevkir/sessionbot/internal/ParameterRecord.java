package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.annotation.CallbackAction;
import io.github.baevkir.sessionbot.annotation.Form;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.annotation.Resolved;
import org.springframework.util.ReflectionUtils;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.UndeclaredThrowableException;
import java.util.Arrays;
import java.util.List;

/** A record a method takes in place of its components, each of them an answer. */
record ParameterRecord(Class<?> type, List<ParameterDescriptor> components, Constructor<?> constructor) {

    /**
     * A record parameter without {@code @Parameter} or {@code @Resolved} whose type is not a {@code @CallbackAction}.
     */
    static boolean isParameterRecord(java.lang.reflect.Parameter parameter) {
        var type = parameter.getType();
        return type.isRecord()
            && !parameter.isAnnotationPresent(Parameter.class)
            && !parameter.isAnnotationPresent(Resolved.class)
            && !type.isAnnotationPresent(CallbackAction.class);
    }

    static ParameterRecord of(Class<?> type) {
        var recordComponents = type.getRecordComponents();
        var components = Arrays.stream(recordComponents).map(ParameterDescriptor::ofComponent).toList();
        var componentTypes = Arrays.stream(recordComponents).map(RecordComponent::getType).toArray(Class<?>[]::new);
        try {
            var constructor = type.getDeclaredConstructor(componentTypes);
            ReflectionUtils.makeAccessible(constructor);
            return new ParameterRecord(type, components, constructor);
        } catch (NoSuchMethodException ex) {
            throw new IllegalStateException("A record without its canonical constructor: " + type.getName(), ex);
        }
    }

    /** Whether the record is a {@code @Form}: its fields are asked all at once. */
    boolean isForm() {
        return type.isAnnotationPresent(Form.class);
    }

    /** Builds the record; an exception of its constructor is rethrown as it is. */
    Object construct(List<Object> values) {
        try {
            return constructor.newInstance(values.toArray());
        } catch (InvocationTargetException ex) {
            var cause = ex.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            // a checked one thrown sneakily, since a canonical constructor cannot declare it
            throw new UndeclaredThrowableException(cause);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Cannot build " + type.getName(), ex);
        }
    }
}

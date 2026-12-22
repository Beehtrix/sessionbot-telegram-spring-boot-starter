package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.render.OptionsProvider;
import io.github.baevkir.sessionbot.render.ParameterOption;
import io.github.baevkir.sessionbot.annotation.RenderingOption;
import io.github.baevkir.sessionbot.annotation.Resolved;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import org.springframework.core.MethodParameter;
import org.springframework.core.ResolvableType;
import org.springframework.core.annotation.MergedAnnotation;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;

import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

@Builder
@Getter
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class ParameterDescriptor {
    private Parameter parameter;
    private String name;
    private String displayName;
    private Class<?> parameterType;
    private boolean annotated;
    private boolean required;
    private String renderer;
    private Class<?> rendererType;
    private List<ParameterOption> options;
    /** {@code null} when the options do not come from a provider. */
    private Class<? extends OptionsProvider> optionsProvider;
    private boolean onlyOptions;
    /** {@code null} unless the parameter is a record whose components are its answers. */
    private ParameterRecord parameterRecord;
    /** {@code null} unless the parameter is {@code @Resolved}. */
    private ResolvedArgument resolved;

    public static ParameterDescriptorBuilder handleParameter(Parameter parameter) {
        var builder = ParameterDescriptor.builder()
            .parameter(parameter)
            .parameterType(parameter.getType());

        if (parameter.isAnnotationPresent(io.github.baevkir.sessionbot.annotation.Parameter.class)) {
            answer(builder, parameter.getAnnotation(io.github.baevkir.sessionbot.annotation.Parameter.class),
                parameter.getName());
        } else {
            builder.annotated(false)
                .name(parameter.getName())
                .displayName(parameter.getName())
                .required(true);
            if (parameter.isAnnotationPresent(Resolved.class)) {
                builder.resolved(resolvedArgument(parameter));
            } else if (ParameterRecord.isParameterRecord(parameter)) {
                builder.parameterRecord(ParameterRecord.of(parameter.getType()));
            }
        }
        return builder;
    }

    /** A record component as an answer parameter; without {@code @Parameter} it takes every default. */
    public static ParameterDescriptor ofComponent(RecordComponent component) {
        var annotation = component.getAnnotation(io.github.baevkir.sessionbot.annotation.Parameter.class);
        if (annotation == null) {
            annotation = MergedAnnotation.of(io.github.baevkir.sessionbot.annotation.Parameter.class).synthesize();
        }
        var builder = ParameterDescriptor.builder().parameterType(component.getType());
        return answer(builder, annotation, component.getName()).build();
    }

    private static ParameterDescriptorBuilder answer(ParameterDescriptorBuilder builder,
                                                     io.github.baevkir.sessionbot.annotation.Parameter parameterAnnotation,
                                                     String declaredName) {
        var name = parameterAnnotation.value().isEmpty() ? declaredName : parameterAnnotation.value();
        var fullName = parameterAnnotation.displayName().isEmpty() ? declaredName : parameterAnnotation.displayName();
        return builder
            .annotated(true)
            .name(name)
            .displayName(fullName)
            .required(parameterAnnotation.required())
            .renderer(parameterAnnotation.rendering().name())
            .rendererType(parameterAnnotation.rendering().type())
            .options(getRenderingOptions(parameterAnnotation.rendering().options()))
            .optionsProvider(parameterAnnotation.rendering().optionsProvider() == OptionsProvider.class
                ? null : parameterAnnotation.rendering().optionsProvider())
            .onlyOptions(parameterAnnotation.rendering().onlyOptions());
    }

    private static ResolvedArgument resolvedArgument(Parameter parameter) {
        if (parameter.getType() != Optional.class) {
            return new ResolvedArgument(ClassUtils.resolvePrimitiveIfNecessary(parameter.getType()), false);
        }
        var valueType = ResolvableType.forMethodParameter(MethodParameter.forParameter(parameter)).getGeneric(0);
        return new ResolvedArgument(valueType.resolve(), true);
    }

    private static List<ParameterOption> getRenderingOptions(RenderingOption[] renderingOptions) {
        return Arrays.stream(renderingOptions)
            .map(option -> new ParameterOption(option.value(),
                StringUtils.hasText(option.displayValue()) ? option.displayValue() : option.value()))
            .toList();
    }
}

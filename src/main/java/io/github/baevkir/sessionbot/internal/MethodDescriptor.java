package io.github.baevkir.sessionbot.internal;

import lombok.*;
import lombok.extern.slf4j.Slf4j;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

@Slf4j
@EqualsAndHashCode(of = "arguments")
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Getter
@Builder
public class MethodDescriptor {
    private String arguments;
    private List<String> template;
    private Map<String, Integer> placeholderIndexes;
    private Method method;
    private List<ParameterDescriptor> parameters;

    public boolean isDefaultMethod() {
        return arguments.equals("");
    }

    /** The parameters answered by the user, a parameter record's components in its place. */
    public List<ParameterDescriptor> getAnswerParameters() {
        return AnswerParameters.of(parameters);
    }

    /** The {@code @Form} records the method takes, in parameter order. */
    public List<ParameterRecord> getForms() {
        return parameters.stream()
            .map(ParameterDescriptor::getParameterRecord)
            .filter(Objects::nonNull)
            .filter(ParameterRecord::isForm)
            .toList();
    }

    /** The {@code @Form} record {@code parameter} is a field of; empty for any other parameter. */
    public Optional<ParameterRecord> formOf(ParameterDescriptor parameter) {
        return getForms().stream()
            .filter(form -> form.components().stream().anyMatch(component -> component == parameter))
            .findFirst();
    }
}

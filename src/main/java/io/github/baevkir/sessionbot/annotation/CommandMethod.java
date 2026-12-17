package io.github.baevkir.sessionbot.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A method of a {@link BotCommand}, picked by its template of literals and {@code {placeholder}}s.
 *
 * @deprecated Use {@code @OnCommand(value = …, arguments = …)}; removed in 0.12.0.
 */
@Deprecated(since = "0.11.0", forRemoval = true)
@Target({ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
public @interface CommandMethod {
    String arguments() default "";
}


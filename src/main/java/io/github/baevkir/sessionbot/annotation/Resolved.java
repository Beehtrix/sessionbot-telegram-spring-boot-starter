package io.github.baevkir.sessionbot.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The parameter's value comes from the {@link io.github.baevkir.sessionbot.ArgumentResolver} of its type, or of
 * {@code Optional}'s type, which takes an empty result.
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface Resolved {
}

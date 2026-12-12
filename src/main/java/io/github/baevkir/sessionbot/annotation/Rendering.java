package io.github.baevkir.sessionbot.annotation;

import io.github.baevkir.sessionbot.render.OptionsProvider;
import io.github.baevkir.sessionbot.render.ParameterRenderer;
import io.github.baevkir.sessionbot.render.ScreenParameterRenderer;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** How a {@link Parameter} is prompted for; only usable as a member of {@code @Parameter}. */
@Retention(RetentionPolicy.RUNTIME)
@Target({})
public @interface Rendering {
    String name() default "defaultParameterRenderer";

    /** A {@link ParameterRenderer} or {@link ScreenParameterRenderer} bean type; another type fails startup. */
    Class<?> type() default ParameterRenderer.class;

    RenderingOption[] options() default {};

    /** A bean that computes the options for the conversation, instead of {@link #options()}. */
    Class<? extends OptionsProvider> optionsProvider() default OptionsProvider.class;

    /** Accept nothing but the options' values: any other answer is asked again. */
    boolean onlyOptions() default false;
}

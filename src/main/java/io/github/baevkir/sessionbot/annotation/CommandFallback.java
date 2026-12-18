package io.github.baevkir.sessionbot.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks the method that takes every call no template of its command matches, such as a tap on an old button, instead
 * of the library's "options are not supported" prompt. It takes what a command method can except {@link Parameter}s,
 * and reads the answers from the {@code CommandContext}. A command has at most one.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface CommandFallback {

    /**
     * The {@link OnCommand} this method falls back for, declared on the same bean. Empty: the {@link BotCommand}
     * class it is on, a form removed with {@code @BotCommand} in 0.12.0.
     */
    String value() default "";
}

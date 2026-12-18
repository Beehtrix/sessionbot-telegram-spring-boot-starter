package io.github.baevkir.sessionbot.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a bean method as a command. It takes {@link Parameter}s, asked in template order, parameter records and the
 * injected types ({@code User}, {@code Update}, {@code CommandContext}, …). The methods of one bean that share a name
 * are one command, matched by their templates.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface OnCommand {

    /** The command's name. */
    String value();

    /** Shown in {@code /help} and the menus; a visible command needs one, on any of its methods. */
    String description() default "";

    boolean hidden() default false;

    /**
     * Marked ephemeral in the menu: picked from it in a group, the command reaches the bot as an ephemeral message
     * and its conversation stays private to its member.
     */
    boolean ephemeral() default false;

    /**
     * The template: literals and {@code {placeholder}}s joined by {@code &}, such as {@code buy&{product}}. Empty: one
     * placeholder per {@code @Parameter}, in declaration order.
     */
    String arguments() default "";
}

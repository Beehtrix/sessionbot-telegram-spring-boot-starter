package io.github.baevkir.sessionbot.annotation;

import org.springframework.core.annotation.AliasFor;
import org.springframework.stereotype.Component;

import java.lang.annotation.*;

/**
 * A command class, a bean whose {@link CommandMethod}s are its methods.
 *
 * @deprecated Use {@code @OnCommand} on a bean method; removed in 0.12.0.
 */
@Deprecated(since = "0.11.0", forRemoval = true)
@Target({ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Component
public @interface BotCommand {
    /** The command id, which is also the bean's name. */
    @AliasFor(annotation = Component.class)
    String value();

    /** Shown in {@code /help} and the menus; a visible command needs one, of at most 256 characters. */
    String description() default "";
    boolean hidden() default false;

    /**
     * Marked ephemeral in the menu: picked from it in a group, the command reaches the bot as an ephemeral message
     * and its conversation stays private to its member.
     */
    boolean ephemeral() default false;
}

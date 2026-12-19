package com.dreamserver.template;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a field of {@link WorldSettings} or {@link GlobalSettings} as a template setting.
 * Adding a new toggle is adding an annotated field; the registry, templates, validation and
 * {@code /dream template settings} pick it up automatically.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface Setting {

    /** Dotted key used in templates, e.g. {@code block-ticks.crop-growth}. */
    String value();

    /** One line shown by {@code /dream template settings}. */
    String description();

    /** True when a change only takes full effect after a restart. */
    boolean restart() default false;
}

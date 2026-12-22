package io.github.baevkir.sessionbot.internal;

/** A {@code @Resolved} parameter: the type its resolver gives, {@code null} for a raw {@code Optional}. */
record ResolvedArgument(Class<?> type, boolean optional) {
}

package io.asyncplus;

/** A value-producing leaf that may throw checked exceptions. */
@FunctionalInterface
public interface ThrowingSupplier<T> {
    T get() throws Exception;
}

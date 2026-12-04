package io.asyncplus;

/**
 * A named variable that expressions can assign with {@link Async#let} and read with
 * {@link Async#read}. Variables live in the scope of one evaluation.
 *
 * @param <T> the value type
 */
public final class Var<T> {
    private final String name;

    private Var(String name) {
        this.name = name;
    }

    public static <T> Var<T> named(String name) {
        return new Var<>(name);
    }

    public String name() {
        return name;
    }

    @Override
    public String toString() {
        return "Var(" + name + ")";
    }
}

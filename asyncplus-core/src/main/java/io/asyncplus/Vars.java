package io.asyncplus;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Variable store of an evaluation: the Java counterpart of the dissertation's
 * Memory process (Section 4.5.12), with nested scopes instead of one global memory.
 */
final class Vars {
    private static final Object NULL = new Object();
    private final Vars outer;
    private final Map<Var<?>, Object> values = new ConcurrentHashMap<>();
    private final Map<Object, java.util.concurrent.CompletableFuture<?>> shared;

    Vars() {
        this(null);
    }

    Vars(Vars outer) {
        this.outer = outer;
        this.shared = outer == null ? new ConcurrentHashMap<>() : outer.shared;
        this.claimed = outer == null ? ConcurrentHashMap.newKeySet() : outer.claimed;
    }

    private final java.util.Set<Object> claimed;

    /** Returns true exactly once per key: the caller that should start the shared evaluation. */
    boolean claim(Object key) {
        return claimed.add(key);
    }

    /** Results of {@link Expr#shared()} expressions, one per evaluation. */
    Map<Object, java.util.concurrent.CompletableFuture<?>> shared() {
        return shared;
    }

    <T> void put(Var<T> var, T value) {
        values.put(var, value == null ? NULL : value);
    }

    @SuppressWarnings("unchecked")
    <T> T get(Var<T> var) {
        for (Vars v = this; v != null; v = v.outer) {
            Object o = v.values.get(var);
            if (o != null) {
                return o == NULL ? null : (T) o;
            }
        }
        throw new AsyncException("Variable '" + var.name() + "' was read before it was assigned with let()");
    }
}

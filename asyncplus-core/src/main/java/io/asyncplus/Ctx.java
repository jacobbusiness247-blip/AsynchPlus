package io.asyncplus;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Evaluation context of one node of an expression tree.
 *
 * <p>A context carries the cancellation state of a subtree and the variable
 * store of the evaluation. Cancelling a context cancels all of its children,
 * which is how {@code race} terminates the losing branch, as assumed in
 * Chapter 3 of the dissertation.</p>
 */
final class Ctx {
    private final Ctx parent;
    private final Ctx root;
    final Vars vars;
    private volatile boolean cancelled;
    private final Set<Runnable> onCancel = ConcurrentHashMap.newKeySet();
    private final Runnable parentHook;

    /** Whether this context has registered with its parent (done lazily, on its first hook). */
    private volatile boolean attached;

    private Ctx(Ctx parent, Vars vars) {
        this.parent = parent;
        this.root = parent == null ? this : parent.root;
        this.vars = vars;
        // A child does not register with its parent until something in it needs to be told
        // about cancellation (a running leaf, a timer, a permit wait). Most contexts never do,
        // and registering every one made thousands of evaluations contend on one parent.
        this.parentHook = parent == null ? null : this::cancel;
    }

    private void attach() {
        if (parent != null && !attached) {
            synchronized (this) {
                if (!attached) {
                    attached = true;
                    parent.onCancel(parentHook);
                }
            }
        }
    }

    static Ctx root() {
        return new Ctx(null, new Vars());
    }

    /** A child context sharing this evaluation's variables. */
    Ctx child() {
        return new Ctx(this, vars);
    }

    /** A child context with its own nested variable scope. */
    Ctx childScope() {
        return new Ctx(this, new Vars(vars));
    }

    /** The context of the whole evaluation. */
    Ctx evaluationRoot() {
        return root;
    }

    boolean isCancelled() {
        for (Ctx c = this; c != null; c = c.parent) {
            if (c.cancelled) {
                return true;
            }
        }
        return false;
    }

    /** Registers a hook that runs when this context is cancelled (immediately if it already is). */
    void onCancel(Runnable hook) {
        attach();
        onCancel.add(hook);
        if (isCancelled()) {
            if (!cancelled) {
                cancel(); // an ancestor was cancelled before this context attached
            } else if (onCancel.remove(hook)) {
                hook.run(); // cancelled already: the cancel loop may have missed this hook
            }
        }
    }

    void removeOnCancel(Runnable hook) {
        onCancel.remove(hook);
    }

    /** Detaches this context from its parent once the subtree has finished. */
    void release() {
        if (parent != null && attached) {
            parent.removeOnCancel(parentHook);
        }
    }

    void cancel() {
        if (cancelled) {
            return;
        }
        cancelled = true;
        for (Runnable hook : onCancel) {
            if (onCancel.remove(hook)) {
                try {
                    hook.run();
                } catch (RuntimeException ignored) {
                    // a cancel hook must never break cancellation of its siblings
                }
            }
        }
        release();
    }
}

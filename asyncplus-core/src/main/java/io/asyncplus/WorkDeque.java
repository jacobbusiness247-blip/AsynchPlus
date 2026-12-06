package io.asyncplus;

import io.asyncplus.Scheduler.Job;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/**
 * A lock-free work-stealing deque (Chase and Lev, SPAA 2005, with the memory orderings of Lê,
 * Pop, Cohen and Zappa Nardelli, PPoPP 2013). The owner pushes and pops at the bottom; thieves
 * take the oldest job from the top with one compare-and-set. The array has a fixed size: when
 * it is full, {@link #push} returns false and the caller runs the job itself.
 *
 * <p>It replaces the THE-protocol deque, whose thieves all went through one monitor per
 * worker. {@code top} and {@code bottom} sit on cache lines of their own.</p>
 */
final class WorkDeque extends WorkDequeBottom {
    static final int CAPACITY = 1 << 12;
    private static final int MASK = CAPACITY - 1;
    private static final VarHandle TOP;
    private static final VarHandle BOTTOM;
    private static final VarHandle SLOT = MethodHandles.arrayElementVarHandle(Job[].class);

    static {
        try {
            MethodHandles.Lookup l = MethodHandles.lookup();
            TOP = l.findVarHandle(WorkDequeTop.class, "top", int.class);
            BOTTOM = l.findVarHandle(WorkDequeBottom.class, "bottom", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final Job[] array = new Job[CAPACITY];
    long z0, z1, z2, z3, z4, z5, z6, z7, z8, z9, z10, z11, z12, z13, z14, z15;

    /** Owner: pushes a job; false if the deque is full. */
    boolean push(Job j) {
        int b = (int) BOTTOM.getOpaque(this);
        int t = (int) TOP.getAcquire(this);
        if (b - t >= CAPACITY - 1) {
            return false;
        }
        SLOT.setRelease(array, b & MASK, j);
        BOTTOM.setRelease(this, b + 1);
        return true;
    }

    /** Owner: pops the newest job, or null if the deque is empty or a thief took the last one. */
    Job pop() {
        int b = (int) BOTTOM.getOpaque(this) - 1;
        BOTTOM.setVolatile(this, b); // must be visible before top is read (store-load)
        int t = (int) TOP.getVolatile(this);
        if (t > b) {
            BOTTOM.setOpaque(this, b + 1);
            return null;
        }
        Job j = (Job) SLOT.getAcquire(array, b & MASK);
        if (t == b) {
            // the last job: race the thieves for it
            if (!TOP.compareAndSet(this, t, t + 1)) {
                j = null;
            } else {
                SLOT.compareAndSet(array, b & MASK, j, null);
            }
            BOTTOM.setOpaque(this, b + 1);
            return j;
        }
        SLOT.setOpaque(array, b & MASK, null);
        return j;
    }

    /** Thief: takes the oldest job, or null if there is none or another thread won it. */
    Job steal() {
        int t = (int) TOP.getAcquire(this);
        int b = (int) BOTTOM.getAcquire(this);
        if (t >= b) {
            return null;
        }
        Job j = (Job) SLOT.getAcquire(array, t & MASK);
        if (j == null || !TOP.compareAndSet(this, t, t + 1)) {
            return null;
        }
        // Drop the deque's reference so a finished job (and everything its closure captured)
        // can be collected. A compare-and-set: if the owner has wrapped around and reused the
        // slot already, it fails and changes nothing.
        SLOT.compareAndSet(array, t & MASK, j, null);
        return j;
    }

    /** True if nothing is queued (a hint: it can change at once). */
    boolean isEmpty() {
        return (int) BOTTOM.getAcquire(this) - (int) TOP.getAcquire(this) <= 0;
    }
}

abstract class WorkDequePad0 {
    long p00, p01, p02, p03, p04, p05, p06, p07, p08, p09, p10, p11, p12, p13, p14, p15;
}

abstract class WorkDequeTop extends WorkDequePad0 {
    volatile int top;
}

abstract class WorkDequePad1 extends WorkDequeTop {
    long q00, q01, q02, q03, q04, q05, q06, q07, q08, q09, q10, q11, q12, q13, q14, q15;
}

abstract class WorkDequeBottom extends WorkDequePad1 {
    volatile int bottom;
}

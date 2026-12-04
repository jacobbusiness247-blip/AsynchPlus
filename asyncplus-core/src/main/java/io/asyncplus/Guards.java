package io.asyncplus;

import java.util.concurrent.locks.ReentrantLock;

/**
 * Short, synchronous critical sections over keyed shared state (for example account ids).
 *
 * <p>Keys are mapped onto a fixed set of lock stripes. {@link #locked(int, int, ThrowingSupplier)}
 * takes the stripes of both keys in a global order, so two-key updates can never deadlock,
 * runs the body on the current thread, and releases them. The body must be short and must
 * not start or wait for other expressions: it is a plain function, not an {@link Expr}, so
 * the type system keeps asynchronous work out of the critical section.</p>
 *
 * <p>Use {@link Limiter} instead when the protected section has to wait for I/O.</p>
 */
public final class Guards {
    private final ReentrantLock[] stripes;

    /** One stripe per key for {@code keys} up to {@code maxStripes}, shared stripes beyond that. */
    public Guards(int keys, int maxStripes) {
        int n = Math.max(1, Math.min(keys, maxStripes));
        stripes = new ReentrantLock[n];
        for (int i = 0; i < n; i++) {
            stripes[i] = new ReentrantLock();
        }
    }

    public Guards(int keys) {
        this(keys, 1 << 16);
    }

    private int stripe(int key) {
        return Math.floorMod(key, stripes.length);
    }

    public <T> T locked(int key, ThrowingSupplier<T> body) throws Exception {
        ReentrantLock l = stripes[stripe(key)];
        l.lock();
        try {
            return body.get();
        } finally {
            l.unlock();
        }
    }

    public <T> T locked(int keyA, int keyB, ThrowingSupplier<T> body) throws Exception {
        int a = stripe(keyA);
        int b = stripe(keyB);
        if (a == b) {
            return locked(keyA, body);
        }
        ReentrantLock first = stripes[Math.min(a, b)];
        ReentrantLock second = stripes[Math.max(a, b)];
        first.lock();
        try {
            second.lock();
            try {
                return body.get();
            } finally {
                second.unlock();
            }
        } finally {
            first.unlock();
        }
    }
}

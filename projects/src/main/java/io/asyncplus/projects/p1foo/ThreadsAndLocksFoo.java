package io.asyncplus.projects.p1foo;

/**
 * The style the dissertation describes in Chapter 3: raw threads, a shared flag and a
 * monitor. doWorkA then doWorkB, with a timeout. Included to show the low-level baseline.
 */
public final class ThreadsAndLocksFoo implements Foo {

    private static final class Shared {
        boolean done;
        int result;
    }

    @Override
    public int foo(Services s, long timeoutMillis) throws Exception {
        Shared shared = new Shared();
        Thread worker = new Thread(() -> {
            try {
                int a = s.doWorkA();
                synchronized (shared) {
                    if (shared.done) {
                        return; // timed out while A was running
                    }
                }
                int b = s.doWorkB();
                synchronized (shared) {
                    if (!shared.done) {
                        shared.result = a + b;
                        shared.done = true;
                        shared.notifyAll();
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        worker.setDaemon(true);
        worker.start();
        long deadline = System.currentTimeMillis() + timeoutMillis;
        synchronized (shared) {
            while (!shared.done) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    shared.done = true;
                    shared.result = 0;
                    worker.interrupt();
                    break;
                }
                shared.wait(left);
            }
            return shared.result;
        }
    }
}

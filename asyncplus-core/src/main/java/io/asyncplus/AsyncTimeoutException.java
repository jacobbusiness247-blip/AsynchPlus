package io.asyncplus;

/** Thrown by {@link Expr#timeout(java.time.Duration)} when the deadline passes first. */
public class AsyncTimeoutException extends AsyncException {
    public AsyncTimeoutException(String message) {
        super(message);
    }
}

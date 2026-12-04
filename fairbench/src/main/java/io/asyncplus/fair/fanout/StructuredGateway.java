package io.asyncplus.fair.fanout;

import java.time.Instant;
import java.util.concurrent.Callable;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.TimeoutException;

/**
 * Modern (structured): JDK structured concurrency on virtual threads (preview API in JDK
 * 21). The optional reviews run beside a "core" subtask; inside the core, a first scope
 * fetches user, product and stock, and a second fetches price, shipping and the optional
 * recommendations. The whole page has a deadline.
 */
public final class StructuredGateway implements Gateway {
    private record Core(String product, double price, int stock, int shipping, String recs) {
    }

    @Override
    public Page page(Backend b, int userId, int productId, long optionalMs, long deadlineMs) throws Exception {
        Instant end = Instant.now().plusMillis(deadlineMs);
        Instant optionalEnd = Instant.now().plusMillis(optionalMs);
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            var reviews = scope.fork(() -> optional(() -> b.reviews(productId), optionalEnd));
            var core = scope.fork(() -> core(b, userId, productId, optionalEnd));
            scope.joinUntil(end).throwIfFailed();
            Core c = core.get();
            return new Page(c.product(), c.price(), c.stock(), c.shipping(), reviews.get(), c.recs());
        }
    }

    private static Core core(Backend b, int userId, int productId, Instant optionalEnd) throws Exception {
        String u;
        String p;
        int s;
        try (var first = new StructuredTaskScope.ShutdownOnFailure()) {
            var user = first.fork(() -> b.user(userId));
            var product = first.fork(() -> b.product(productId));
            var stock = first.fork(() -> b.stock(productId));
            first.join().throwIfFailed();
            u = user.get();
            p = product.get();
            s = stock.get();
        }
        try (var second = new StructuredTaskScope.ShutdownOnFailure()) {
            var price = second.fork(() -> b.price(p, u));
            var shipping = second.fork(() -> b.shipping(u, s));
            var recs = second.fork(() -> optional(() -> b.recs(u), optionalEnd));
            second.join().throwIfFailed();
            return new Core(p, price.get(), s, shipping.get(), recs.get());
        }
    }

    private static String optional(Callable<String> call, Instant end) throws InterruptedException {
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            var t = scope.fork(call);
            try {
                scope.joinUntil(end);
            } catch (TimeoutException e) {
                return "";
            }
            return t.state() == StructuredTaskScope.Subtask.State.SUCCESS ? t.get() : "";
        }
    }
}

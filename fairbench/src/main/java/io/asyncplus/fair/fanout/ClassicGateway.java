package io.asyncplus.fair.fanout;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Classic: a cached platform-thread pool and futures; dependent calls block on their inputs. */
public final class ClassicGateway implements Gateway {
    private static final ExecutorService POOL = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "classic-gateway");
        t.setDaemon(true);
        return t;
    });

    @Override
    public Page page(Backend b, int userId, int productId, long optionalMs, long deadlineMs) throws Exception {
        long now = System.nanoTime();
        long optionalEnd = now + optionalMs * 1_000_000;
        long end = now + deadlineMs * 1_000_000;
        Future<String> user = POOL.submit(() -> b.user(userId));
        Future<String> product = POOL.submit(() -> b.product(productId));
        Future<Integer> stock = POOL.submit(() -> b.stock(productId));
        Future<String> reviews = POOL.submit(() -> b.reviews(productId));
        Future<String> recs = POOL.submit(() -> b.recs(user.get()));
        Future<Double> price = POOL.submit(() -> b.price(product.get(), user.get()));
        Future<Integer> shipping = POOL.submit(() -> b.shipping(user.get(), stock.get()));
        List<Future<?>> all = List.of(user, product, stock, reviews, recs, price, shipping);
        try {
            String rv = optional(reviews, optionalEnd);
            String rc = optional(recs, optionalEnd);
            return new Page(product.get(left(end), TimeUnit.NANOSECONDS), price.get(left(end), TimeUnit.NANOSECONDS),
                    stock.get(left(end), TimeUnit.NANOSECONDS), shipping.get(left(end), TimeUnit.NANOSECONDS), rv, rc);
        } finally {
            for (Future<?> f : all) {
                f.cancel(true);
            }
        }
    }

    private static long left(long end) {
        return Math.max(0, end - System.nanoTime());
    }

    private static String optional(Future<String> f, long end) throws InterruptedException {
        try {
            return f.get(left(end), TimeUnit.NANOSECONDS);
        } catch (TimeoutException | ExecutionException e) {
            f.cancel(true);
            return "";
        }
    }
}

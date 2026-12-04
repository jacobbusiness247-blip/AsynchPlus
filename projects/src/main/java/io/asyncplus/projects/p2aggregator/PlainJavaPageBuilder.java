package io.asyncplus.projects.p2aggregator;

import io.asyncplus.projects.common.Executors2;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Plain Java concurrent version with an executor and futures. */
public final class PlainJavaPageBuilder implements PageBuilder {
    private final ExecutorService executor = Executors2.IO;

    @Override
    public ProductPage build(Services s, int userId, int productId, long optionalTimeoutMillis) throws Exception {
        long optionalDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(optionalTimeoutMillis);
        Future<Services.User> user = executor.submit(() -> s.user(userId));
        Future<Services.Product> product = executor.submit(() -> s.product(productId));
        Future<Integer> stock = executor.submit(() -> s.stock(productId));
        Future<List<String>> reviews = executor.submit(() -> s.reviews(productId));
        Future<List<Integer>> recs = executor.submit(() -> s.recommendations(user.get(), productId));
        Future<Double> price = executor.submit(() -> s.price(product.get(), user.get()));
        Future<Integer> shipping = executor.submit(() -> s.shippingDays(user.get(), stock.get()));
        try {
            List<String> r = getOr(reviews, optionalDeadline, ProductPage.NO_REVIEWS);
            List<Integer> rc = getOr(recs, optionalDeadline, ProductPage.NO_RECOMMENDATIONS);
            return new ProductPage(product.get().name(), price.get(), stock.get(), shipping.get(), r, rc);
        } catch (ExecutionException e) {
            for (Future<?> f : List.of(user, product, stock, reviews, recs, price, shipping)) {
                f.cancel(true);
            }
            throw e;
        }
    }

    private static <T> T getOr(Future<T> f, long deadlineNanos, T fallback) throws InterruptedException {
        try {
            return f.get(Math.max(0, deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException | ExecutionException e) {
            f.cancel(true);
            return fallback;
        }
    }
}

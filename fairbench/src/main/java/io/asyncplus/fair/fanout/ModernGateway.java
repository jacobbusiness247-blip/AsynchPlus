package io.asyncplus.fair.fanout;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Modern (non-blocking): CompletableFuture with the async HTTP client, completeOnTimeout
 * and orTimeout. Every call is tracked so that all of them can be cancelled when the page
 * is done or the deadline passes (cancelling a derived future would not reach them).
 */
public final class ModernGateway implements Gateway {
    @Override
    public Page page(Backend b, int userId, int productId, long optionalMs, long deadlineMs) throws Exception {
        // lock-free list: cancelling under synchronized pinned virtual threads and could hang
        // the whole benchmark when only 2 carrier threads exist
        List<CompletableFuture<?>> calls = new java.util.concurrent.CopyOnWriteArrayList<>();
        CompletableFuture<String> user = track(calls, b.userAsync(userId));
        CompletableFuture<String> product = track(calls, b.productAsync(productId));
        CompletableFuture<Integer> stock = track(calls, b.stockAsync(productId));
        CompletableFuture<String> reviews = track(calls, b.reviewsAsync(productId)).copy()
                .completeOnTimeout("", optionalMs, TimeUnit.MILLISECONDS).exceptionally(e -> "");
        CompletableFuture<String> recs = user.thenCompose(u -> track(calls, b.recsAsync(u)))
                .completeOnTimeout("", optionalMs, TimeUnit.MILLISECONDS).exceptionally(e -> "");
        CompletableFuture<Double> price = product.thenCombine(user, (p, u) -> new String[] {p, u})
                .thenCompose(pu -> track(calls, b.priceAsync(pu[0], pu[1])));
        CompletableFuture<Integer> shipping = user.thenCombine(stock, (u, s) -> new Object[] {u, s})
                .thenCompose(us -> track(calls, b.shippingAsync((String) us[0], (Integer) us[1])));
        try {
            return CompletableFuture.allOf(product, price, stock, shipping, reviews, recs)
                    .thenApply(v -> new Page(product.join(), price.join(), stock.join(), shipping.join(),
                            reviews.join(), recs.join()))
                    .orTimeout(deadlineMs, TimeUnit.MILLISECONDS)
                    .join();
        } finally {
            calls.forEach(f -> f.cancel(true)); // no effect on calls that already finished
        }
    }

    private static <T> CompletableFuture<T> track(List<CompletableFuture<?>> calls, CompletableFuture<T> f) {
        calls.add(f);
        return f;
    }
}

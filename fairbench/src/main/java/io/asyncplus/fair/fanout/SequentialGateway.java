package io.asyncplus.fair.fanout;

import java.util.concurrent.TimeoutException;

/** Sequential: one call after another; deadlines can only be checked between calls. */
public final class SequentialGateway implements Gateway {
    @Override
    public Page page(Backend b, int userId, int productId, long optionalMs, long deadlineMs) throws Exception {
        long end = System.nanoTime() + deadlineMs * 1_000_000;
        String user = b.user(userId);
        String product = b.product(productId);
        int stock = b.stock(productId);
        double price = b.price(product, user);
        int shipping = b.shipping(user, stock);
        long t0 = System.nanoTime();
        String reviews = b.reviews(productId);
        if (System.nanoTime() - t0 > optionalMs * 1_000_000) {
            reviews = "";
        }
        long t1 = System.nanoTime();
        String recs = b.recs(user);
        if (System.nanoTime() - t1 > optionalMs * 1_000_000) {
            recs = "";
        }
        if (System.nanoTime() > end) {
            throw new TimeoutException("page deadline");
        }
        return new Page(product, price, stock, shipping, reviews, recs);
    }
}

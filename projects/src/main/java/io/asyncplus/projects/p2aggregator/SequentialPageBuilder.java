package io.asyncplus.projects.p2aggregator;

import java.util.List;

/** Plain Java without concurrency: one call after another; optional parts are checked after the fact. */
public final class SequentialPageBuilder implements PageBuilder {
    @Override
    public ProductPage build(Services s, int userId, int productId, long optionalTimeoutMillis) throws Exception {
        Services.User user = s.user(userId);
        Services.Product product = s.product(productId);
        int stock = s.stock(productId);
        double price = s.price(product, user);
        int shipping = s.shippingDays(user, stock);
        long t0 = System.nanoTime();
        List<String> reviews = s.reviews(productId);
        if ((System.nanoTime() - t0) / 1_000_000 > optionalTimeoutMillis) {
            reviews = ProductPage.NO_REVIEWS;
        }
        long t1 = System.nanoTime();
        List<Integer> recs = s.recommendations(user, productId);
        if ((System.nanoTime() - t1) / 1_000_000 > optionalTimeoutMillis) {
            recs = ProductPage.NO_RECOMMENDATIONS;
        }
        return new ProductPage(product.name(), price, stock, shipping, reviews, recs);
    }
}

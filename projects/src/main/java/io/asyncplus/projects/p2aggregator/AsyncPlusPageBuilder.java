package io.asyncplus.projects.p2aggregator;

import static io.asyncplus.Async.*;

import io.asyncplus.Expr;
import io.asyncplus.projects.p2aggregator.Services.Product;
import io.asyncplus.projects.p2aggregator.Services.User;
import java.time.Duration;
import java.util.List;

/** AsyncPlus version: the page is one evaluation tree; the library decides what runs in parallel. */
public final class AsyncPlusPageBuilder implements PageBuilder {
    @Override
    public ProductPage build(Services s, int userId, int productId, long optionalTimeoutMillis) {
        Duration optional = Duration.ofMillis(optionalTimeoutMillis);
        Expr<User> user = call(() -> s.user(userId)).shared();
        Expr<Product> product = call(() -> s.product(productId)).shared();
        Expr<Integer> stock = call(() -> s.stock(productId)).shared();

        Expr<Double> price = par(product, user).then(p -> call(() -> s.price(p.first(), p.second())));
        Expr<Integer> shipping = par(user, stock).then(p -> call(() -> s.shippingDays(p.first(), p.second())));
        Expr<List<String>> reviews = call(() -> s.reviews(productId))
                .timeout(optional, ProductPage.NO_REVIEWS);
        Expr<List<Integer>> recs = user.then(u -> call(() -> s.recommendations(u, productId)))
                .timeout(optional, ProductPage.NO_RECOMMENDATIONS);

        return combine(product, price, stock, shipping, reviews, recs,
                (p, pr, st, sh, rv, rc) -> new ProductPage(p.name(), pr, st, sh, rv, rc)).run();
    }
}

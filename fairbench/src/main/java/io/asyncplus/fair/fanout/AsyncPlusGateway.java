package io.asyncplus.fair.fanout;

import static io.asyncplus.Async.*;

import io.asyncplus.Expr;
import java.time.Duration;

/** AsyncPlus: one evaluation tree with shared sub-results, optional timeouts and a page deadline. */
public final class AsyncPlusGateway implements Gateway {
    @Override
    public Page page(Backend b, int userId, int productId, long optionalMs, long deadlineMs) {
        Duration optional = Duration.ofMillis(optionalMs);
        Expr<String> user = call(() -> b.user(userId)).shared();
        Expr<String> product = call(() -> b.product(productId)).shared();
        Expr<Integer> stock = call(() -> b.stock(productId)).shared();
        Expr<Double> price = par(product, user).then(pu -> call(() -> b.price(pu.first(), pu.second())));
        Expr<Integer> shipping = par(user, stock).then(us -> call(() -> b.shipping(us.first(), us.second())));
        Expr<String> reviews = call(() -> b.reviews(productId)).timeout(optional, "").recover(e -> "");
        Expr<String> recs = user.then(u -> call(() -> b.recs(u))).timeout(optional, "").recover(e -> "");
        return combine(product, price, stock, shipping, reviews, recs, Page::new)
                .timeout(Duration.ofMillis(deadlineMs))
                .run();
    }
}

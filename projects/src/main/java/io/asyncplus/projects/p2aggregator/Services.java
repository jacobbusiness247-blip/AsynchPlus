package io.asyncplus.projects.p2aggregator;

import io.asyncplus.projects.common.Sim;
import java.util.List;

/**
 * Six simulated back-end services behind a product page. Latencies have a heavy tail:
 * {@code slowChance} of calls take {@code slowFactor} times longer.
 */
public record Services(double scale, double slowChance, double slowFactor) {

    public static Services defaults() {
        return new Services(1.0, 0.05, 6.0);
    }

    private void call(double baseMillis) throws InterruptedException {
        Sim.io(Sim.latency(baseMillis * scale, slowChance, slowFactor));
    }

    public User user(int userId) throws InterruptedException {
        call(10);
        return new User(userId, userId % 3 == 0 ? "gold" : "basic", "DE");
    }

    public Product product(int productId) throws InterruptedException {
        call(8);
        return new Product(productId, "Product " + productId, 100 + productId % 50);
    }

    public int stock(int productId) throws InterruptedException {
        call(6);
        return productId % 7;
    }

    public List<String> reviews(int productId) throws InterruptedException {
        call(12);
        return List.of("great", "ok");
    }

    public List<Integer> recommendations(User user, int productId) throws InterruptedException {
        call(15);
        return List.of(productId + 1, productId + 2, productId + user.id() % 5);
    }

    public double price(Product product, User user) throws InterruptedException {
        call(8);
        return "gold".equals(user.tier()) ? product.listPrice() * 0.9 : product.listPrice();
    }

    public int shippingDays(User user, int stock) throws InterruptedException {
        call(7);
        return stock > 0 ? ("DE".equals(user.country()) ? 1 : 3) : 14;
    }

    public record User(int id, String tier, String country) {
    }

    public record Product(int id, String name, double listPrice) {
    }
}

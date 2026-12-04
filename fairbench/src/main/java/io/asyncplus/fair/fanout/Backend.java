package io.asyncplus.fair.fanout;

import io.asyncplus.fair.common.Http;
import io.asyncplus.fair.common.MockServer;
import io.asyncplus.fair.common.MockServer.Profile;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;

/**
 * Seven microservices behind a product page, served over real HTTP by {@link MockServer}.
 * Dependencies: price needs user and product; shipping needs user and stock;
 * recommendations need user.
 */
public final class Backend implements AutoCloseable {
    final MockServer server;

    public Backend(double scale) throws IOException {
        server = new MockServer()
                .endpoint("/user", Profile.of(10 * scale), q -> "user" + q.get("id") + (Integer.parseInt(q.get("id")) % 3 == 0 ? ":gold" : ":basic"))
                .endpoint("/product", Profile.of(8 * scale), q -> "Product " + q.get("id"))
                .endpoint("/stock", Profile.of(6 * scale), q -> String.valueOf(Integer.parseInt(q.get("id")) % 7))
                .endpoint("/reviews", Profile.of(12 * scale), q -> "great|ok")
                .endpoint("/recs", Profile.of(15 * scale), q -> "1|2|3")
                .endpoint("/price", Profile.of(8 * scale), q -> q.get("user").endsWith("gold") ? "90.0" : "100.0")
                .endpoint("/shipping", Profile.of(7 * scale), q -> "0".equals(q.get("stock")) ? "14" : "1")
                .start();
    }

    public MockServer server() {
        return server;
    }

    String user(int id) throws IOException, InterruptedException {
        return Http.get(server.uri("/user?id=" + id));
    }

    String product(int id) throws IOException, InterruptedException {
        return Http.get(server.uri("/product?id=" + id));
    }

    int stock(int id) throws IOException, InterruptedException {
        return Integer.parseInt(Http.get(server.uri("/stock?id=" + id)));
    }

    String reviews(int id) throws IOException, InterruptedException {
        return Http.get(server.uri("/reviews?id=" + id));
    }

    String recs(String user) throws IOException, InterruptedException {
        return Http.get(server.uri("/recs?user=" + user));
    }

    double price(String product, String user) throws IOException, InterruptedException {
        return Double.parseDouble(Http.get(server.uri("/price?product=" + product.replace(' ', '_') + "&user=" + user)));
    }

    int shipping(String user, int stock) throws IOException, InterruptedException {
        return Integer.parseInt(Http.get(server.uri("/shipping?user=" + user + "&stock=" + stock)));
    }

    // Non-blocking variants for the CompletableFuture style.
    CompletableFuture<String> userAsync(int id) {
        return Http.getAsync(server.uri("/user?id=" + id));
    }

    CompletableFuture<String> productAsync(int id) {
        return Http.getAsync(server.uri("/product?id=" + id));
    }

    CompletableFuture<Integer> stockAsync(int id) {
        return Http.getAsync(server.uri("/stock?id=" + id)).thenApply(Integer::parseInt);
    }

    CompletableFuture<String> reviewsAsync(int id) {
        return Http.getAsync(server.uri("/reviews?id=" + id));
    }

    CompletableFuture<String> recsAsync(String user) {
        return Http.getAsync(server.uri("/recs?user=" + user));
    }

    CompletableFuture<Double> priceAsync(String product, String user) {
        return Http.getAsync(server.uri("/price?product=" + product.replace(' ', '_') + "&user=" + user))
                .thenApply(Double::parseDouble);
    }

    CompletableFuture<Integer> shippingAsync(String user, int stock) {
        return Http.getAsync(server.uri("/shipping?user=" + user + "&stock=" + stock)).thenApply(Integer::parseInt);
    }

    @Override
    public void close() {
        server.close();
    }
}

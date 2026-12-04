package io.asyncplus.showcase;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/** Deterministic, realistic-looking test data. */
final class Data {
    private Data() {
    }

    private static final String[] LEVELS = {"INFO", "INFO", "INFO", "DEBUG", "WARN", "ERROR"};
    private static final String[] SERVICES = {"checkout", "payments", "search", "inventory", "auth", "gateway",
        "recommendations", "shipping"};
    private static final String[] MSGS = {"request completed", "cache miss for key", "retrying upstream call",
        "user session refreshed", "slow query detected", "order state changed", "connection pool exhausted",
        "rate limit applied", "payload validated", "token expired"};
    static final String[] WORDS = ("the quick brown fox jumps over lazy dog order customer product price stock "
            + "shipping payment invoice refund search query result index document field value latency error "
            + "warning service request response cache memory thread core socket cluster node replica shard")
            .split(" ");

    /** About {@code bytes} of server log lines. */
    static byte[] logs(int bytes, long seed) {
        SplittableRandom r = new SplittableRandom(seed);
        StringBuilder b = new StringBuilder(bytes + 256);
        long t = 1_764_806_400_000L;
        while (b.length() < bytes) {
            t += r.nextInt(50);
            b.append(t).append(' ').append(LEVELS[r.nextInt(LEVELS.length)]).append(" [")
                    .append(SERVICES[r.nextInt(SERVICES.length)]).append("] ")
                    .append(MSGS[r.nextInt(MSGS.length)]).append(" id=").append(Long.toHexString(r.nextLong()))
                    .append(" user=").append(r.nextInt(100_000)).append(" ms=").append(r.nextInt(2_000))
                    .append('\n');
        }
        return b.substring(0, bytes).getBytes(StandardCharsets.US_ASCII);
    }

    /** A record like an e-commerce order, for the JSON showcase. */
    public record Item(String sku, int qty, double price) {
    }

    public record Order(long id, String customer, String email, String status, long createdAt, List<Item> items,
                        List<String> tags, double total, String note) {
    }

    static List<Order> orders(int n, long seed) {
        SplittableRandom r = new SplittableRandom(seed);
        List<Order> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int k = 1 + r.nextInt(5);
            List<Item> items = new ArrayList<>(k);
            double total = 0;
            for (int j = 0; j < k; j++) {
                double price = Math.round(r.nextDouble() * 20_000) / 100.0;
                int qty = 1 + r.nextInt(4);
                items.add(new Item("SKU-" + r.nextInt(1_000_000), qty, price));
                total += qty * price;
            }
            List<String> tags = List.of(WORDS[r.nextInt(WORDS.length)], WORDS[r.nextInt(WORDS.length)]);
            String note = r.nextInt(4) == 0 ? "please deliver {after 5pm}, \"ring twice\", thanks" : "";
            out.add(new Order(i, "customer-" + r.nextInt(500_000), "user" + r.nextInt(500_000) + "@example.com",
                    r.nextBoolean() ? "PAID" : "SHIPPED", 1_764_806_400_000L + i * 1000L, items, tags,
                    Math.round(total * 100) / 100.0, note));
        }
        return out;
    }
}

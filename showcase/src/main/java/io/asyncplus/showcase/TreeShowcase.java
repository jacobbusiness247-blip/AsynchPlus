package io.asyncplus.showcase;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.asyncplus.Par;
import java.util.List;
import java.util.SplittableRandom;
import java.util.stream.IntStream;

/**
 * Fingerprint of a skewed JSON document: 2,000 customers with their orders, where a few large
 * customers hold most of the orders (as real data usually is). Typical code walks the tree on
 * one thread. The expert version parallelizes the top level with a parallel stream, which is
 * what most experienced developers would do. AsyncPlus runs the plain recursive code through
 * the compiler step, so it splits inside the big customers too.
 */
final class TreeShowcase {
    private TreeShowcase() {
    }

    static JsonNode skewedDocument(int orders, int customers, long seed) {
        ObjectMapper m = new ObjectMapper();
        List<Data.Order> all = Data.orders(orders, seed);
        SplittableRandom r = new SplittableRandom(seed + 1);
        ArrayNode root = m.createArrayNode();
        ArrayNode[] lists = new ArrayNode[customers];
        for (int c = 0; c < customers; c++) {
            ObjectNode cust = root.addObject();
            cust.put("customer", "c" + c);
            cust.put("region", "r" + (c % 17));
            lists[c] = cust.putArray("orders");
        }
        for (Data.Order o : all) {
            // 40% to customer 0, 20% to customer 1, 10% to customer 2, the rest spread out
            double u = r.nextDouble();
            int c = u < 0.4 ? 0 : u < 0.6 ? 1 : u < 0.7 ? 2 : 3 + r.nextInt(customers - 3);
            lists[c].add(m.valueToTree(o));
        }
        return root;
    }

    static long expertTopLevelStream(JsonNode root) {
        List<JsonNode> kids = JsonTree.children(root);
        return JsonTree.shapeHash(root) + IntStream.range(0, kids.size()).parallel()
                .mapToLong(i -> JsonTree.mix(i, JsonTree.fingerprint(kids.get(i)))).sum();
    }

    static void run() {
        int n = Integer.getInteger("treeOrders", 200_000);
        JsonNode doc = skewedDocument(n, 2000, 21L);
        long expect = JsonTree.fingerprint(doc);
        String p = "json tree fingerprint, " + n + " orders, skewed";
        Bench.time(p, "TYPICAL_RECURSIVE", () -> JsonTree.fingerprint(doc), h -> h == expect, "");
        Bench.time(p, "EXPERT_PARALLEL_STREAM_TOP_LEVEL", () -> expertTopLevelStream(doc), h -> h == expect, "");
        Bench.time(p, "ASYNCPLUS_COMPILED", () -> Par.run(() -> JsonTreePar.fingerprint(doc)), h -> h == expect,
                "plain recursive code + @Parallel");
    }
}

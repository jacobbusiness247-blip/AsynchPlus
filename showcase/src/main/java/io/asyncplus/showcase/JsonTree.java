package io.asyncplus.showcase;

import com.fasterxml.jackson.databind.JsonNode;
import io.asyncplus.Parallel;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * A content fingerprint of a Jackson JSON tree (the kind of hash used for caching, ETags and
 * de-duplication), written as plain sequential code. {@code @Parallel} makes the compiler step
 * generate {@code JsonTreePar}, where every child of every node is a parallel opportunity.
 */
public final class JsonTree {
    private JsonTree() {
    }

    @Parallel
    public static long fingerprint(JsonNode n) {
        if (!n.isContainerNode()) {
            return leafHash(n);
        }
        List<JsonNode> kids = children(n);
        long h = shapeHash(n);
        for (int i = 0; i < kids.size(); i++) {
            h += mix(i, fingerprint(kids.get(i)));
        }
        return h;
    }

    static List<JsonNode> children(JsonNode n) {
        List<JsonNode> out = new ArrayList<>(n.size());
        n.forEach(out::add);
        return out;
    }

    /** Field names of an object, the size and kind of a container. */
    static long shapeHash(JsonNode n) {
        long h = n.isArray() ? 0x9E3779B97F4A7C15L : 0xC2B2AE3D27D4EB4FL;
        h ^= n.size();
        if (n.isObject()) {
            int k = 0;
            for (Iterator<String> it = n.fieldNames(); it.hasNext(); k++) {
                h += mix(k, fnv(it.next()));
            }
        }
        return h;
    }

    static long leafHash(JsonNode n) {
        if (n.isTextual()) {
            return fnv(n.textValue());
        }
        if (n.isNumber()) {
            return mix(7, Double.doubleToLongBits(n.doubleValue()));
        }
        return n.isBoolean() ? (n.booleanValue() ? 3 : 5) : 11;
    }

    static long fnv(String s) {
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < s.length(); i++) {
            h = (h ^ s.charAt(i)) * 0x100000001b3L;
        }
        return h;
    }

    /** Position-dependent mixing (SplitMix64 finalizer), so reordering children changes the hash. */
    static long mix(int position, long h) {
        long z = h + (position + 1) * 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }
}

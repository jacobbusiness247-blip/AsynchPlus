package io.asyncplus.fair.uts;

/**
 * Unbalanced Tree Search (binomial variant, as in the UTS benchmark and Savina/Renaissance
 * UCT-style workloads). The tree is implicit: a node's children are derived from its hash,
 * so the shape is deterministic but highly irregular. Requirement: count all nodes.
 */
public interface Uts {
    long count(Params p) throws Exception;

    /**
     * @param rootChildren children of the root (b0)
     * @param m            children of a non-leaf node
     * @param q            probability that a non-root node has m children (q*m &lt; 1)
     * @param work         extra hash rounds per node (simulates per-node computation)
     * @param seed         root state
     */
    record Params(int rootChildren, int m, double q, int work, long seed) {
        /** About 2.9 million nodes with very uneven subtrees (T3-like); about 1.7 s sequentially. */
        public static Params standard() {
            return new Params(3_000, 8, 0.124875, 200, 8L);
        }
    }

    static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }

    /** Child state of {@code state}, with per-node work. */
    static long child(long state, int i, int work) {
        long h = mix(state + 0x9e3779b97f4a7c15L * (i + 1));
        for (int r = 0; r < work; r++) {
            h = mix(h);
        }
        return h;
    }

    static int numChildren(long state, boolean root, Params p) {
        if (root) {
            return p.rootChildren();
        }
        double u = (mix(state ^ 0x5DEECE66DL) >>> 11) * 0x1.0p-53;
        return u < p.q() ? p.m() : 0;
    }

    /** Result of exploring up to a node budget: nodes counted and the unexplored stack left over. */
    record Chunk(long count, long[] rest) {
        /** Splits the leftover stack into {@code parts} interleaved pieces (empty pieces dropped). */
        public java.util.List<long[]> split(int parts) {
            int n = Math.min(parts, rest.length);
            java.util.List<long[]> out = new java.util.ArrayList<>(n);
            for (int k = 0; k < n; k++) {
                int size = (rest.length - k + n - 1) / n;
                long[] piece = new long[size];
                for (int i = 0; i < size; i++) {
                    piece[i] = rest[k + i * n];
                }
                out.add(piece);
            }
            return out;
        }
    }

    /** The root's children: the starting stack for every style. */
    static long[] rootStack(Params p) {
        long[] roots = new long[p.rootChildren()];
        for (int i = 0; i < roots.length; i++) {
            roots[i] = child(p.seed(), i, p.work());
        }
        return roots;
    }

    /**
     * Depth-first exploration of the given stack, stopping after {@code budget} nodes.
     * This is the shared unit of work for every parallel style: run a chunk, then explore
     * what is left in parallel pieces.
     */
    static Chunk explore(long[] stack, int budget, Params p) {
        long[] st = java.util.Arrays.copyOf(stack, Math.max(16, stack.length));
        int top = stack.length;
        long count = 0;
        while (top > 0 && count < budget) {
            long s = st[--top];
            count++;
            int n = numChildren(s, false, p);
            if (top + n > st.length) {
                st = java.util.Arrays.copyOf(st, Math.max(st.length * 2, top + n));
            }
            for (int i = 0; i < n; i++) {
                st[top++] = child(s, i, p.work());
            }
        }
        return new Chunk(count, java.util.Arrays.copyOf(st, top));
    }

    /** Sequential count of the subtree rooted at a non-root node. */
    static long countSubtree(long state, Params p) {
        long count = 0;
        long[] stack = new long[1024];
        int top = 0;
        stack[top++] = state;
        while (top > 0) {
            long s = stack[--top];
            count++;
            int n = numChildren(s, false, p);
            if (top + n > stack.length) {
                stack = java.util.Arrays.copyOf(stack, stack.length * 2);
            }
            for (int i = 0; i < n; i++) {
                stack[top++] = child(s, i, p.work());
            }
        }
        return count;
    }
}

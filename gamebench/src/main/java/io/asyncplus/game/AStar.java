package io.asyncplus.game;

/**
 * A* search on the 8-connected navigation grid (octile distance, no corner cutting), with
 * per-thread scratch buffers that are reset by a generation stamp instead of being cleared.
 * Tie-breaking is fixed, so the same query always gives the same path on any thread.
 */
final class AStar {
    private static final ThreadLocal<AStar> LOCAL = ThreadLocal.withInitial(AStar::new);
    private static final int N = World.NAV * World.NAV;
    private static final float DIAG = 1.4142135f;

    private final float[] g = new float[N];
    private final int[] parent = new int[N];
    private final int[] stamp = new int[N];
    private final boolean[] closed = new boolean[N];
    private final int[] heap = new int[N * 8];
    private final float[] key = new float[N * 8];
    private int size;
    private int gen;

    static AStar get() {
        return LOCAL.get();
    }

    /**
     * Returns the cell {@code ahead} steps along the shortest path from {@code from} to
     * {@code to} (or the closest reachable cell's path, or {@code to} if from == to).
     */
    int firstStep(boolean[] blocked, int from, int to, int ahead) {
        if (from == to) {
            return to;
        }
        gen++;
        size = 0;
        int W = World.NAV;
        int tx = to % W, ty = to / W;
        touch(from);
        g[from] = 0;
        parent[from] = -1;
        push(from, h(from % W, from / W, tx, ty));
        int bestNode = from;
        float bestH = Float.MAX_VALUE;
        while (size > 0) {
            int cur = pop();
            if (closed[cur]) {
                continue;
            }
            closed[cur] = true;
            int x = cur % W, y = cur / W;
            float hc = h(x, y, tx, ty);
            if (hc < bestH) {
                bestH = hc;
                bestNode = cur;
            }
            if (cur == to) {
                break;
            }
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if ((dx | dy) == 0) {
                        continue;
                    }
                    int nx = x + dx, ny = y + dy;
                    if (nx < 0 || ny < 0 || nx >= W || ny >= W) {
                        continue;
                    }
                    int nb = ny * W + nx;
                    if (blocked[nb] && nb != to) {
                        continue;
                    }
                    if (dx != 0 && dy != 0 && (blocked[y * W + nx] || blocked[ny * W + x])) {
                        continue; // no corner cutting
                    }
                    touch(nb);
                    if (closed[nb]) {
                        continue;
                    }
                    float ng = g[cur] + (dx != 0 && dy != 0 ? DIAG : 1f);
                    if (ng < g[nb]) {
                        g[nb] = ng;
                        parent[nb] = cur;
                        push(nb, ng + h(nx, ny, tx, ty));
                    }
                }
            }
        }
        // walk back to the step `ahead` cells from the start
        int len = 0;
        for (int c = bestNode; c != -1; c = parent[c]) {
            len++;
        }
        int steps = len - 1 - Math.min(ahead, len - 1);
        int c = bestNode;
        for (int k = 0; k < steps; k++) {
            c = parent[c];
        }
        return c;
    }

    private void touch(int c) {
        if (stamp[c] != gen) {
            stamp[c] = gen;
            g[c] = Float.MAX_VALUE;
            closed[c] = false;
            parent[c] = -1;
        }
    }

    private static float h(int x, int y, int tx, int ty) {
        int dx = Math.abs(x - tx), dy = Math.abs(y - ty);
        return Math.max(dx, dy) + (DIAG - 1f) * Math.min(dx, dy);
    }

    // binary min-heap ordered by (key, node) so ties break the same way everywhere
    private boolean less(int a, int b) {
        return key[a] < key[b] || (key[a] == key[b] && heap[a] < heap[b]);
    }

    private void push(int node, float k) {
        int i = size++;
        heap[i] = node;
        key[i] = k;
        while (i > 0) {
            int p = (i - 1) >>> 1;
            if (!less(i, p)) {
                break;
            }
            swap(i, p);
            i = p;
        }
    }

    private int pop() {
        int top = heap[0];
        size--;
        heap[0] = heap[size];
        key[0] = key[size];
        int i = 0;
        while (true) {
            int l = 2 * i + 1, r = l + 1, m = i;
            if (l < size && less(l, m)) {
                m = l;
            }
            if (r < size && less(r, m)) {
                m = r;
            }
            if (m == i) {
                break;
            }
            swap(i, m);
            i = m;
        }
        return top;
    }

    private void swap(int a, int b) {
        int t = heap[a];
        heap[a] = heap[b];
        heap[b] = t;
        float k = key[a];
        key[a] = key[b];
        key[b] = k;
    }
}

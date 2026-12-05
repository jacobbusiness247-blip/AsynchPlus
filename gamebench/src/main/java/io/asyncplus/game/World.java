package io.asyncplus.game;

import java.util.SplittableRandom;

/**
 * The game state of a skewed open-world crowd: {@code n} agents on a square map, most of them
 * packed into a few moving "hot spots" (battles, crowded city blocks), the rest spread thinly
 * over the map. Data is laid out as flat arrays (structure of arrays), the way data-oriented
 * engines store components.
 *
 * <p>Every frame reads the <em>current</em> buffers and writes the <em>next</em> ones, and each
 * agent's update writes only that agent's slots. So the per-agent work of a system is
 * independent and any scheduler gives bit-identical results (checked by {@link #checksum()}),
 * except for agents whose low-priority AI was shed under a frame budget.</p>
 */
public final class World {
    // ----------------------------------------------------------------- parameters
    public final int n;
    /** Map side, world units. */
    public final float size;
    /** Neighbour radius; also the side of a spatial-grid cell. */
    public static final float R = 8f;
    public final int gridW;
    /** Navigation grid for pathfinding (blocked cells are walls). */
    public static final int NAV = 64;
    public final float navCell;
    public final boolean[] blocked = new boolean[NAV * NAV];
    public final int clusters;
    /** Share of agents that belong to a hot cluster. */
    public final double hotShare;

    // ----------------------------------------------------------------- agent state
    public float[] px, py, vx, vy;          // current
    public float[] nx, ny, nvx, nvy;        // next
    public int[] id;                        // stable agent id (its slot moves when sorted)
    public int[] group;                     // cluster index, or -1 for a wanderer
    public float[] offX, offY;              // formation offset inside the cluster
    public float[] goalX, goalY;            // wanderer goals
    // AI output (own slots only)
    public float[] tx, ty;                  // steering target
    public byte[] mode;                     // 0 wander, 1 hold formation, 2 flee crowd, 3 regroup
    public byte[] shed;                     // 1 if this frame's AI was skipped (stale decision reused)
    // pathfinding output
    public float[] wayX, wayY;
    // animation output
    public float[] phase, pose;

    // ----------------------------------------------------------------- optimisation switches (same for every engine)
    /** Keep agent data sorted by grid cell (map area), re-sorted every frame. */
    public boolean sorted;
    /** Reuse per-thread scratch buffers instead of allocating per agent. */
    public boolean noAlloc;
    /** Neighbour and separation loops with the Java Vector API (needs {@link #sorted}). */
    public boolean simd;
    /** Rebuild the grid (and sort the data) with the engine's own parallel loop instead of on one thread. */
    public boolean parGrid;

    /** Runs {@code body(0..count-1)}, possibly in parallel; chunks must not depend on each other. */
    @FunctionalInterface
    public interface Chunks {
        void run(int count, java.util.function.IntConsumer body);
    }

    public static final Chunks SEQUENTIAL = (count, body) -> {
        for (int t = 0; t < count; t++) {
            body.accept(t);
        }
    };

    // ----------------------------------------------------------------- spatial grid (built once per frame)
    public final int[] cellStart;           // gridW*gridW + 1
    public final int[] cellAgents;          // agents ordered by cell (identity when sorted)
    private final int[] cellOf;
    private final int[] pos;                // slot of each id

    // ----------------------------------------------------------------- per-frame globals (read-only during systems)
    public int frame;
    public final float[] cx, cy;            // cluster centres this frame
    public float camX, camY;
    /** Low-priority AI (agents far from the camera) is skipped after this time, if budgeted. */
    public volatile long aiDeadline = Long.MAX_VALUE;
    public boolean budgeted;
    /** Under a budget, process agents near the camera first ({@link #order}). */
    public boolean prioritized;
    /** Under a budget, check {@code Par.expired()} instead of reading the clock (AsyncPlus deadline). */
    public boolean parDeadline;
    /** Agent slots, nearest-to-camera agents first (built when {@link #prioritized}). */
    public int[] order = new int[0];
    public int highCount;

    /** True when low-priority work started now should be dropped. */
    public boolean pastDeadline() {
        return parDeadline ? io.asyncplus.Par.expired() : System.nanoTime() > aiDeadline;
    }

    public World(int n, int clusters, double hotShare, long seed) {
        this.n = n;
        this.clusters = clusters;
        this.hotShare = hotShare;
        // keep the average density of the default scene (50,000 agents on a 2048 map) as n grows
        this.size = (float) (2048 * Math.sqrt(n / 50_000.0));
        this.gridW = (int) Math.ceil(size / R);
        this.navCell = size / NAV;
        px = new float[n]; py = new float[n]; vx = new float[n]; vy = new float[n];
        nx = new float[n]; ny = new float[n]; nvx = new float[n]; nvy = new float[n];
        group = new int[n];
        id = new int[n];
        pos = new int[n];
        offX = new float[n]; offY = new float[n];
        goalX = new float[n]; goalY = new float[n];
        tx = new float[n]; ty = new float[n]; mode = new byte[n]; shed = new byte[n];
        wayX = new float[n]; wayY = new float[n];
        phase = new float[n]; pose = new float[n];
        cellStart = new int[gridW * gridW + 1];
        cellAgents = new int[n];
        cellOf = new int[n];
        cx = new float[clusters];
        cy = new float[clusters];

        SplittableRandom r = new SplittableRandom(seed);
        // walls: random rectangles on the navigation grid, about 12% of the map
        for (int k = 0; k < 40; k++) {
            int x0 = r.nextInt(NAV), y0 = r.nextInt(NAV);
            boolean horizontal = r.nextBoolean();
            int len = 4 + r.nextInt(12);
            for (int t = 0; t < len; t++) {
                int x = horizontal ? x0 + t : x0, y = horizontal ? y0 : y0 + t;
                if (x < NAV && y < NAV) {
                    blocked[y * NAV + x] = true;
                }
            }
        }
        updateClusters();
        int hot = (int) (n * hotShare);
        float spread = size * 0.06f;
        for (int i = 0; i < n; i++) {
            id[i] = i;
            pos[i] = i;
            if (i < hot) {
                // spawned battle by battle, so each cluster's agents are consecutive entities
                int g = (int) ((long) i * clusters / hot);
                group[i] = g;
                offX[i] = (float) (r.nextGaussian() * spread);
                offY[i] = (float) (r.nextGaussian() * spread);
                px[i] = clamp(cx[g] + offX[i]);
                py[i] = clamp(cy[g] + offY[i]);
            } else {
                group[i] = -1;
                px[i] = (float) (r.nextDouble() * size);
                py[i] = (float) (r.nextDouble() * size);
                goalX[i] = (float) (r.nextDouble() * size);
                goalY[i] = (float) (r.nextDouble() * size);
            }
            tx[i] = px[i];
            ty[i] = py[i];
            wayX[i] = px[i];
            wayY[i] = py[i];
            phase[i] = (float) r.nextDouble();
        }
    }

    float clamp(float v) {
        return Math.max(1f, Math.min(size - 1f, v));
    }

    /** Hot spots drift slowly across the map, so the busy region changes over time. */
    void updateClusters() {
        for (int g = 0; g < clusters; g++) {
            double a = frame * 0.004 + g * 2.0944;
            double rad = size * (0.18 + 0.08 * g);
            cx[g] = (float) (size / 2 + rad * Math.cos(a));
            cy[g] = (float) (size / 2 + rad * Math.sin(a * (1 + 0.3 * g)));
        }
        camX = cx[0];
        camY = cy[0];
    }

    public int cellIndex(float x, float y) {
        int gx = Math.min(gridW - 1, Math.max(0, (int) (x / R)));
        int gy = Math.min(gridW - 1, Math.max(0, (int) (y / R)));
        return gy * gridW + gx;
    }

    public int navIndex(float x, float y) {
        int gx = Math.min(NAV - 1, Math.max(0, (int) (x / navCell)));
        int gy = Math.min(NAV - 1, Math.max(0, (int) (y / navCell)));
        return gy * NAV + gx;
    }

    /**
     * Start of a frame, identical for every engine and sequential: move the hot spots and
     * rebuild the spatial grid (a counting sort of agents by cell). Agents of one cell are listed
     * in id order, so the neighbour order, and so every float sum, is the same whether or not the
     * agent data is sorted. With {@link #sorted}, the agent arrays are then permuted into cell
     * order, so a cell's agents sit next to each other in memory.
     */
    public void beginFrame() {
        beginFrame(SEQUENTIAL);
    }

    /** As {@link #beginFrame()}; with {@link #parGrid}, the grid rebuild and the sort run on {@code par}. */
    public void beginFrame(Chunks par) {
        updateClusters();
        if (parGrid) {
            buildGridParallel(par);
        } else {
            buildGrid();
            if (sorted) {
                permute(cellAgents);
            }
        }
        if (prioritized) {
            if (order.length != n) {
                order = new int[n];
            }
            int h = 0, l = n;
            for (int i = 0; i < n; i++) {
                if (lowPriority(i)) {
                    order[--l] = i;
                } else {
                    order[h++] = i;
                }
            }
            highCount = h;
        }
    }

    private void buildGrid() {
        int[] start = cellStart;
        java.util.Arrays.fill(start, 0);
        for (int i = 0; i < n; i++) {
            int c = cellIndex(px[i], py[i]);
            cellOf[i] = c;
            start[c + 1]++;
        }
        for (int c = 0; c < start.length - 1; c++) {
            start[c + 1] += start[c];
        }
        int[] fill = cellAgents;
        int[] cursor = java.util.Arrays.copyOf(start, start.length - 1);
        for (int a = 0; a < n; a++) {
            int i = pos[a];
            fill[cursor[cellOf[i]]++] = i;
        }
    }

    // ----------------------------------------------------------------- parallel grid rebuild
    /** At most this many id ranges, of at least {@link #MIN_CHUNK} agents; the map is cut into bands of rows. */
    static final int MAX_CHUNKS = 256, MIN_CHUNK = 1024, BANDS = 128;
    private int chunks, bands;
    private int[] bandOfRow, bandCellLo, bandStart, tmp, tmpCell, cellById, cursorP;
    private byte[] bandById;
    private int[][] hist;

    private int lo(int t) {
        return (int) ((long) n * t / chunks);
    }

    /**
     * The same counting sort as {@link #buildGrid()}, in three parallel passes. (1) Each id range
     * finds its agents' cells and counts them per band of rows. (2) Each id range scatters its
     * agents into its own slice of each band, so every band is still in id order. (3) Each band
     * counting-sorts its agents into its cells. The result is identical to the sequential build.
     */
    private void buildGridParallel(Chunks par) {
        if (hist == null) {
            chunks = Math.max(1, Math.min(MAX_CHUNKS, n / MIN_CHUNK));
            bands = Math.min(BANDS, gridW);
            bandOfRow = new int[gridW];
            bandCellLo = new int[bands + 1];
            for (int b = 0; b < bands; b++) {
                int r0 = (int) ((long) gridW * b / bands), r1 = (int) ((long) gridW * (b + 1) / bands);
                bandCellLo[b] = r0 * gridW;
                for (int r = r0; r < r1; r++) {
                    bandOfRow[r] = b;
                }
            }
            bandCellLo[bands] = gridW * gridW;
            bandStart = new int[bands + 1];
            hist = new int[chunks][bands];
            tmp = new int[n];
            tmpCell = new int[n];
            cellById = new int[n];
            bandById = new byte[n];
            cursorP = new int[gridW * gridW];
        }
        final int gw = gridW;
        par.run(chunks, t -> {
            int[] h = hist[t];
            java.util.Arrays.fill(h, 0);
            for (int a = lo(t), hi = lo(t + 1); a < hi; a++) {
                int i = pos[a];
                int c = cellIndex(px[i], py[i]);
                int b = bandOfRow[c / gw];
                cellById[a] = c;
                bandById[a] = (byte) b;
                h[b]++;
            }
        });
        int s = 0;
        for (int b = 0; b < bands; b++) {
            bandStart[b] = s;
            for (int t = 0; t < chunks; t++) {
                int v = hist[t][b];
                hist[t][b] = s;
                s += v;
            }
        }
        bandStart[bands] = n;
        par.run(chunks, t -> {
            int[] h = hist[t];
            for (int a = lo(t), hi = lo(t + 1); a < hi; a++) {
                int k = h[bandById[a] & 0xff]++;
                tmp[k] = pos[a];
                tmpCell[k] = cellById[a];
            }
        });
        int[] start = cellStart, fill = cellAgents, cur = cursorP;
        boolean sort = sorted;
        float[][] src = sort ? new float[][] {px, py, vx, vy, offX, offY, goalX, goalY, tx, ty, wayX, wayY, phase, pose} : null;
        float[][] dst = sort ? new float[14][] : null;
        if (sort) {
            for (int j = 0; j < 14; j++) {
                dst[j] = spareF[j] != null && spareF[j].length == n ? spareF[j] : new float[n];
            }
            if (spareG == null) {
                spareG = new int[n];
                spareId = new int[n];
                spareM = new byte[n];
                spareS = new byte[n];
            }
        }
        int[] g1 = group, id1 = id, g2 = spareG, id2 = spareId;
        byte[] m1 = mode, s1 = shed, m2 = spareM, s2 = spareS;
        par.run(bands, b -> {
            int cLo = bandCellLo[b], cHi = bandCellLo[b + 1];
            java.util.Arrays.fill(start, cLo, cHi, 0);
            int lo = bandStart[b], hi = bandStart[b + 1];
            for (int k = lo; k < hi; k++) {
                start[tmpCell[k]]++;
            }
            int run = lo;
            for (int c = cLo; c < cHi; c++) {
                int v = start[c];
                start[c] = run;
                cur[c] = run;
                run += v;
            }
            for (int k = lo; k < hi; k++) {
                fill[cur[tmpCell[k]]++] = tmp[k];
            }
            if (sort) {
                // this band's slots are final: move their agents' data there (see permute)
                for (int j = 0; j < 14; j++) {
                    float[] x = src[j], y = dst[j];
                    for (int k = lo; k < hi; k++) {
                        y[k] = x[fill[k]];
                    }
                }
                for (int k = lo; k < hi; k++) {
                    int i = fill[k];
                    g2[k] = g1[i];
                    id2[k] = id1[i];
                    m2[k] = m1[i];
                    s2[k] = s1[i];
                    pos[id1[i]] = k;
                    fill[k] = k;
                }
            }
        });
        start[gridW * gridW] = n;
        if (sort) {
            px = dst[0]; py = dst[1]; vx = dst[2]; vy = dst[3]; offX = dst[4]; offY = dst[5];
            goalX = dst[6]; goalY = dst[7]; tx = dst[8]; ty = dst[9]; wayX = dst[10]; wayY = dst[11];
            phase = dst[12]; pose = dst[13];
            spareF = src;
            spareG = g1; spareId = id1; spareM = m1; spareS = s1;
            group = g2; id = id2; mode = m2; shed = s2;
        }
    }

    private float[][] spareF = new float[14][];

    /** Moves the agent in slot {@code order[k]} to slot k, for every per-agent array. */
    private void permute(int[] order) {
        px = gather(px, order);
        py = gather(py, order);
        vx = gather(vx, order);
        vy = gather(vy, order);
        offX = gather(offX, order);
        offY = gather(offY, order);
        goalX = gather(goalX, order);
        goalY = gather(goalY, order);
        tx = gather(tx, order);
        ty = gather(ty, order);
        wayX = gather(wayX, order);
        wayY = gather(wayY, order);
        phase = gather(phase, order);
        pose = gather(pose, order);
        if (spareG == null) {
            spareG = new int[n];
            spareId = new int[n];
            spareM = new byte[n];
            spareS = new byte[n];
        }
        int[] g2 = spareG, id2 = spareId;
        byte[] m2 = spareM, s2 = spareS;
        spareG = group;
        spareId = id;
        spareM = mode;
        spareS = shed;
        for (int k = 0; k < n; k++) {
            int i = order[k];
            g2[k] = group[i];
            id2[k] = id[i];
            m2[k] = mode[i];
            s2[k] = shed[i];
        }
        group = g2;
        id = id2;
        mode = m2;
        shed = s2;
        for (int k = 0; k < n; k++) {
            pos[id[k]] = k;
            order[k] = k;
        }
    }

    private float[] gather(float[] a, int[] order) {
        float[] b = spare.length == n ? spare : new float[n];
        for (int k = 0; k < n; k++) {
            b[k] = a[order[k]];
        }
        spare = a;
        return b;
    }

    private float[] spare = new float[0];
    private int[] spareG, spareId;
    private byte[] spareM, spareS;

    /** End of a frame: the next buffers become current. */
    public void endFrame() {
        float[] t;
        t = px; px = nx; nx = t;
        t = py; py = ny; ny = t;
        t = vx; vx = nvx; nvx = t;
        t = vy; vy = nvy; nvy = t;
        frame++;
    }

    public int shedCount() {
        int s = 0;
        for (int i = 0; i < n; i++) {
            s += shed[i];
        }
        return s;
    }

    public boolean lowPriority(int i) {
        float dx = px[i] - camX, dy = py[i] - camY;
        return dx * dx + dy * dy > (size * 0.25f) * (size * 0.25f);
    }

    /** Order-independent fingerprint of the state, to check that every engine computes the same frames. */
    public long checksum() {
        long h = 0;
        for (int i = 0; i < n; i++) {
            long v = Float.floatToIntBits(px[i]) * 31L + Float.floatToIntBits(py[i]);
            v = v * 31 + Float.floatToIntBits(vx[i]);
            v = v * 31 + Float.floatToIntBits(pose[i]);
            v = v * 31 + Float.floatToIntBits(wayX[i]) + mode[i];
            h += v * (2L * id[i] + 1);
        }
        return h;
    }
}

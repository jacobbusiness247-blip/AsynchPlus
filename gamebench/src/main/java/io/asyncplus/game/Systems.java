package io.asyncplus.game;

import io.asyncplus.Parallel;

/**
 * The game logic: four systems, each a per-agent function. Every engine calls exactly these
 * functions; only the scheduling around them differs. Each function reads the current state
 * and the agent's own slots, and writes only the agent's own slots.
 *
 * <p>The work per agent is uneven on purpose, as in a real crowded scene: AI and physics scan
 * the agent's neighbourhood, so an agent in a hot spot costs many times more than a lone
 * wanderer, and pathfinding runs only for a few agents per frame, each search a different
 * length.</p>
 */
public final class Systems {
    static final int K = 8;              // neighbours the AI reasons about (nearest K)
    static final float DT = 1f / 60f;
    static final int REPLAN_EVERY = 64;  // each agent replans about once a second, staggered
    static final float[] HX = new float[8], HY = new float[8]; // the 8 candidate headings

    static {
        for (int h = 0; h < 8; h++) {
            HX[h] = (float) Math.cos(h * Math.PI / 4);
            HY[h] = (float) Math.sin(h * Math.PI / 4);
        }
    }

    private Systems() {
    }

    // ================================================================= the frame, as plain loops
    // The sequential engine calls these; the AsyncPlus engine calls the SystemsPar copies that
    // the @Parallel compiler step generates, where each loop splits itself across idle cores.

    @Parallel
    public static void aiPass(World w) {
        for (int i = 0; i < w.n; i++) {
            think(w, i);
        }
    }

    @Parallel
    public static void pathPass(World w) {
        for (int i = 0; i < w.n; i++) {
            plan(w, i);
        }
    }

    @Parallel
    public static void physicsPass(World w) {
        for (int i = 0; i < w.n; i++) {
            move(w, i);
        }
    }

    @Parallel
    public static void animationPass(World w) {
        for (int i = 0; i < w.n; i++) {
            animate(w, i);
        }
    }

    /**
     * The whole frame as one loop with no barriers between systems: each agent's pathfinding,
     * physics and animation start as soon as its own AI is done (they read only that agent's
     * outputs and last frame's state), and its next-frame goal check runs right after. The calls
     * are qualified ({@code Systems.think}) so the compiler step keeps them in order.
     */
    @Parallel
    public static void fusedPass(World w) {
        for (int i = 0; i < w.n; i++) {
            updateAgent(w, i);
        }
    }

    /** The fused frame in priority order: agents near the camera first, distant ones last. */
    @Parallel
    public static void fusedPassByPriority(World w) {
        for (int k = 0; k < w.n; k++) {
            int i = w.order[k];
            updateAgent(w, i);
        }
    }

    @Parallel
    public static void updateAgent(World w, int i) {
        Systems.think(w, i);
        Systems.plan(w, i);
        Systems.move(w, i);
        Systems.animate(w, i);
        Systems.retarget(w, i, w.nx[i], w.ny[i], w.frame + 1);
    }

    // ================================================================= AI
    /** Chooses a steering target for agent i. Low-priority agents may be shed under a budget. */
    @Parallel
    public static void think(World w, int i) {
        if (w.budgeted && w.lowPriority(i) && w.pastDeadline()) {
            w.shed[i] = 1; // reuse last frame's decision
            return;
        }
        w.shed[i] = 0;
        float x = w.px[i], y = w.py[i];
        Scratch sc = w.noAlloc ? Scratch.get() : new Scratch();
        // nearest K neighbours in the 3x3 cells around the agent
        int[] nb = sc.nb;
        float[] nd = sc.nd;
        int found = 0, crowd = 0;
        float sumX = 0, sumY = 0, sumVx = 0, sumVy = 0;
        int gw = w.gridW;
        int gx = Math.min(gw - 1, (int) (x / World.R)), gy = Math.min(gw - 1, (int) (y / World.R));
        if (w.simd) {
            Simd.scanNearest(w, i, sc);
            found = sc.found;
            crowd = sc.crowd;
            sumX = sc.sumX;
            sumY = sc.sumY;
            sumVx = sc.sumVx;
            sumVy = sc.sumVy;
        } else
        for (int yy = Math.max(0, gy - 1); yy <= Math.min(gw - 1, gy + 1); yy++) {
            for (int xx = Math.max(0, gx - 1); xx <= Math.min(gw - 1, gx + 1); xx++) {
                int c = yy * gw + xx;
                for (int k = w.cellStart[c]; k < w.cellStart[c + 1]; k++) {
                    int j = w.cellAgents[k];
                    if (j == i) {
                        continue;
                    }
                    float dx = w.px[j] - x, dy = w.py[j] - y;
                    float d2 = dx * dx + dy * dy;
                    if (d2 > World.R * World.R) {
                        continue;
                    }
                    crowd++;
                    sumX += w.px[j];
                    sumY += w.py[j];
                    sumVx += w.vx[j];
                    sumVy += w.vy[j];
                    // insertion into the sorted K-nearest list
                    int p = Math.min(found, K - 1);
                    if (found < K || d2 < nd[K - 1]) {
                        while (p > 0 && nd[p - 1] > d2) {
                            nd[p] = nd[p - 1];
                            nb[p] = nb[p - 1];
                            p--;
                        }
                        nd[p] = d2;
                        nb[p] = j;
                        if (found < K) {
                            found++;
                        }
                    }
                }
            }
        }
        int g = w.group[i];
        float goalX, goalY;
        byte m;
        if (g >= 0) {
            float fx = w.cx[g] + w.offX[i], fy = w.cy[g] + w.offY[i];
            float ddx = fx - x, ddy = fy - y;
            if (ddx * ddx + ddy * ddy > (w.size * 0.2f) * (w.size * 0.2f)) {
                m = 3; // regroup: head back to the formation
            } else if (crowd > 40) {
                m = 2; // too crowded: step away from the local centre
            } else {
                m = 1;
            }
            goalX = fx;
            goalY = fy;
            if (m == 2) {
                goalX = x + (x - sumX / crowd) * 4 + sumVx / crowd;
                goalY = y + (y - sumY / crowd) * 4 + sumVy / crowd;
            }
        } else {
            m = 0;
            goalX = w.goalX[i];
            goalY = w.goalY[i];
        }
        // score 8 candidate headings against the nearest neighbours; pick the best
        float[] ox = sc.ox, oy = sc.oy, inv = sc.inv;
        for (int q = 0; q < found; q++) {
            int j = nb[q];
            ox[q] = w.px[j] - x;
            oy[q] = w.py[j] - y;
            inv[q] = 1f / (nd[q] + 1f);
        }
        float bestX = goalX, bestY = goalY, best = Float.NEGATIVE_INFINITY;
        float gdx = goalX - x, gdy = goalY - y;
        float glen = (float) Math.sqrt(gdx * gdx + gdy * gdy) + 1e-3f;
        for (int h = 0; h < 8; h++) {
            float hx = HX[h], hy = HY[h];
            float score = (hx * gdx + hy * gdy) / glen;
            for (int q = 0; q < found; q++) {
                float along = ox[q] * hx + oy[q] * hy;
                if (along > 0) {
                    score -= along * inv[q];
                }
            }
            if (score > best) {
                best = score;
                bestX = x + hx * Math.min(glen, 64f);
                bestY = y + hy * Math.min(glen, 64f);
            }
        }
        // far goals keep their long-range target (pathfinding handles walls), near ones steer locally
        if (glen > 64f) {
            w.tx[i] = goalX;
            w.ty[i] = goalY;
        } else {
            w.tx[i] = bestX;
            w.ty[i] = bestY;
        }
        w.mode[i] = m;
    }

    // ================================================================= pathfinding
    /** A* over the navigation grid for the agents whose turn it is to replan. */
    @Parallel
    public static void plan(World w, int i) {
        if ((w.id[i] + w.frame) % REPLAN_EVERY != 0) {
            return;
        }
        float x = w.px[i], y = w.py[i];
        float dx = w.tx[i] - x, dy = w.ty[i] - y;
        if (dx * dx + dy * dy < 4 * w.navCell * w.navCell) {
            w.wayX[i] = w.tx[i];
            w.wayY[i] = w.ty[i];
            return;
        }
        int from = w.navIndex(x, y), to = w.navIndex(w.tx[i], w.ty[i]);
        int next = AStar.get().firstStep(w.blocked, from, to, 4);
        w.wayX[i] = ((next % World.NAV) + 0.5f) * w.navCell;
        w.wayY[i] = ((next / World.NAV) + 0.5f) * w.navCell;
    }

    // ================================================================= physics
    /** Steering, separation from close neighbours, integration and wall collision. */
    @Parallel
    public static void move(World w, int i) {
        float x = w.px[i], y = w.py[i];
        float wx = w.wayX[i], wy = w.wayY[i];
        float ax = wx - x, ay = wy - y;
        if (ax * ax + ay * ay < 0.25f * w.navCell * w.navCell) {
            ax = w.tx[i] - x;
            ay = w.ty[i] - y;
        }
        float len = (float) Math.sqrt(ax * ax + ay * ay) + 1e-3f;
        float speed = switch (w.mode[i]) {
            case 0 -> 30f;
            case 2 -> 45f;
            case 3 -> 60f;
            default -> 20f;
        };
        float desX = ax / len * speed, desY = ay / len * speed;
        // separation: push away from every neighbour closer than R/2
        float sepX = 0, sepY = 0;
        float r2 = (World.R / 2) * (World.R / 2);
        int gw = w.gridW;
        int gx = Math.min(gw - 1, (int) (x / World.R)), gy = Math.min(gw - 1, (int) (y / World.R));
        if (w.simd) {
            long packed = Simd.separation(w, i);
            sepX = Float.intBitsToFloat((int) (packed >>> 32));
            sepY = Float.intBitsToFloat((int) packed);
        } else
        for (int yy = Math.max(0, gy - 1); yy <= Math.min(gw - 1, gy + 1); yy++) {
            for (int xx = Math.max(0, gx - 1); xx <= Math.min(gw - 1, gx + 1); xx++) {
                int c = yy * gw + xx;
                for (int k = w.cellStart[c]; k < w.cellStart[c + 1]; k++) {
                    int j = w.cellAgents[k];
                    if (j == i) {
                        continue;
                    }
                    float dx = x - w.px[j], dy = y - w.py[j];
                    float d2 = dx * dx + dy * dy;
                    if (d2 < r2 && d2 > 1e-6f) {
                        float inv = 1f / (float) Math.sqrt(d2);
                        sepX += dx * inv * (r2 - d2);
                        sepY += dy * inv * (r2 - d2);
                    }
                }
            }
        }
        float nvx = w.vx[i] * 0.8f + 0.2f * (desX + sepX);
        float nvy = w.vy[i] * 0.8f + 0.2f * (desY + sepY);
        float sp = (float) Math.sqrt(nvx * nvx + nvy * nvy);
        if (sp > 80f) {
            nvx *= 80f / sp;
            nvy *= 80f / sp;
        }
        float nx = w.clamp(x + nvx * DT), ny = w.clamp(y + nvy * DT);
        if (w.blocked[w.navIndex(nx, ny)] && !w.blocked[w.navIndex(x, y)]) {
            nx = x;
            ny = y;
            nvx = -nvx * 0.5f;
            nvy = -nvy * 0.5f;
        }
        w.nx[i] = nx;
        w.ny[i] = ny;
        w.nvx[i] = nvx;
        w.nvy[i] = nvy;
    }

    // ================================================================= animation
    /** Advances the walk cycle and blends a four-bone pose from the new speed. */
    @Parallel
    public static void animate(World w, int i) {
        float vx = w.nvx[i], vy = w.nvy[i];
        float speed = (float) Math.sqrt(vx * vx + vy * vy);
        float ph = w.phase[i] + speed * 0.002f;
        ph -= (float) Math.floor(ph);
        w.phase[i] = ph;
        float pose = 0;
        for (int b = 0; b < 4; b++) {
            pose += (float) Math.sin(6.2831853 * ph * (b + 1) + b) * Math.min(1f, speed / 40f) / (b + 1);
        }
        w.pose[i] = pose;
    }

    /** Wanderers that reached their goal pick a new one (sequential bookkeeping after the frame). */
    public static void endOfFrame(World w) {
        for (int i = 0; i < w.n; i++) {
            retarget(w, i, w.px[i], w.py[i], w.frame);
        }
    }

    /** The goal check of {@link #endOfFrame} for one agent, given its new position and the next frame number. */
    static void retarget(World w, int i, float x, float y, int frame) {
        {
            if (w.group[i] < 0) {
                float dx = w.goalX[i] - x, dy = w.goalY[i] - y;
                if (dx * dx + dy * dy < 400f) {
                    long h = ((long) w.id[i] * 0x9E3779B97F4A7C15L) ^ (frame * 0xC2B2AE3D27D4EB4FL);
                    h ^= h >>> 29;
                    h *= 0xBF58476D1CE4E5B9L;
                    h ^= h >>> 32;
                    w.goalX[i] = (h & 0xFFFF) / 65536f * w.size;
                    w.goalY[i] = ((h >>> 16) & 0xFFFF) / 65536f * w.size;
                }
            }
        }
    }
}

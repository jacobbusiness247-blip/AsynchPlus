package io.asyncplus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * The machine's NUMA layout, as groups of CPU ids (one group per NUMA node, usually one per
 * socket or per chiplet). Read from {@code /sys/devices/system/node} on Linux.
 *
 * <p>For testing on small machines a layout can be simulated with
 * {@code -Dasyncplus.groups=N}: the workers are split into N groups as if the machine had N
 * sockets (no real pinning is done for a simulated layout).</p>
 */
public final class Topology {
    /** CPU ids per group; empty lists when the layout is simulated or unknown. */
    final List<int[]> cpus;
    /** Number of workers in each group. */
    final int[] workers;
    final boolean simulated;

    private Topology(List<int[]> cpus, int[] workers, boolean simulated) {
        this.cpus = cpus;
        this.workers = workers;
        this.simulated = simulated;
    }

    public int groups() {
        return workers.length;
    }

    public int workers(int group) {
        return workers[group];
    }

    public boolean simulated() {
        return simulated;
    }

    @Override
    public String toString() {
        StringBuilder b = new StringBuilder(simulated ? "simulated " : "").append(workers.length).append(" groups [");
        for (int i = 0; i < workers.length; i++) {
            b.append(i == 0 ? "" : ", ").append(workers[i]);
        }
        return b.append("]").toString();
    }

    /** Detects the layout for {@code total} workers. */
    public static Topology detect(int total) {
        int sim = Integer.getInteger("asyncplus.groups", 0);
        if (sim > 0) {
            return split(total, sim);
        }
        List<int[]> nodes = restrictToAllowed(readNodes());
        if (nodes.size() <= 1) {
            return new Topology(nodes, new int[] {total}, nodes.isEmpty());
        }
        // Spread the workers over the nodes in proportion to their CPU counts.
        int cpuTotal = nodes.stream().mapToInt(a -> a.length).sum();
        int[] w = new int[nodes.size()];
        int given = 0;
        for (int i = 0; i < w.length; i++) {
            w[i] = Math.max(1, (int) Math.round((double) total * nodes.get(i).length / cpuTotal));
            given += w[i];
        }
        w[w.length - 1] = Math.max(1, w[w.length - 1] + total - given);
        return new Topology(nodes, w, false);
    }

    /** A simulated layout: {@code total} workers in {@code groups} equal groups. */
    public static Topology split(int total, int groups) {
        int g = Math.max(1, Math.min(groups, total));
        int[] w = new int[g];
        for (int i = 0; i < total; i++) {
            w[i % g]++;
        }
        return new Topology(List.of(), w, true);
    }

    private static List<int[]> readNodes() {
        Path root = Path.of("/sys/devices/system/node");
        List<int[]> out = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            return out;
        }
        try (Stream<Path> s = Files.list(root)) {
            List<Path> nodes = s.filter(p -> p.getFileName().toString().matches("node\\d+"))
                    .sorted((a, b) -> Integer.compare(num(a), num(b))).toList();
            for (Path n : nodes) {
                int[] c = parseList(Files.readString(n.resolve("cpulist")).trim());
                if (c.length > 0) {
                    out.add(c);
                }
            }
        } catch (IOException | RuntimeException e) {
            out.clear();
        }
        return out;
    }

    /**
     * Keeps only the CPUs this process may run on (taskset, cgroups), and drops nodes left
     * empty, so that pinning never moves a worker outside the allowed set.
     */
    static List<int[]> restrictToAllowed(List<int[]> nodes) {
        int[] allowed = allowedCpus();
        if (allowed == null) {
            return nodes;
        }
        java.util.Set<Integer> ok = new java.util.HashSet<>();
        for (int c : allowed) {
            ok.add(c);
        }
        List<int[]> out = new ArrayList<>();
        for (int[] n : nodes) {
            int[] kept = java.util.Arrays.stream(n).filter(ok::contains).toArray();
            if (kept.length > 0) {
                out.add(kept);
            }
        }
        return out;
    }

    static int[] allowedCpus() {
        try {
            for (String line : Files.readAllLines(Path.of("/proc/self/status"))) {
                if (line.startsWith("Cpus_allowed_list:")) {
                    return parseList(line.substring(line.indexOf(':') + 1).trim());
                }
            }
        } catch (IOException | RuntimeException e) {
            // not Linux: no restriction known
        }
        return null;
    }

    private static int num(Path p) {
        return Integer.parseInt(p.getFileName().toString().substring(4));
    }

    static int[] parseList(String list) {
        List<Integer> ids = new ArrayList<>();
        for (String part : list.split(",")) {
            if (part.isBlank()) {
                continue;
            }
            String[] r = part.split("-");
            int lo = Integer.parseInt(r[0].trim());
            int hi = r.length > 1 ? Integer.parseInt(r[1].trim()) : lo;
            for (int i = lo; i <= hi; i++) {
                ids.add(i);
            }
        }
        return ids.stream().mapToInt(Integer::intValue).toArray();
    }

    static String cpuList(int[] cpus) {
        StringBuilder b = new StringBuilder();
        for (int c : cpus) {
            b.append(b.isEmpty() ? "" : ",").append(c);
        }
        return b.toString();
    }
}

package io.asyncplus.showcase;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.asyncplus.Par;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

/**
 * The JSON tree fingerprint on real data: hourly GH Archive files (public GitHub events, one JSON
 * object per line), grouped by repository and by actor, in the order each group was first seen.
 * Real activity is skewed (bots and a few busy repositories produce a large share of events), so
 * this checks whether the generated-data result holds. Usage: -DghDir=dir-with-*.json.gz
 * [-DghStats=file for the skew statistics].
 */
final class GhArchiveShowcase {
    private GhArchiveShowcase() {
    }

    static List<JsonNode> readEvents(Path dir) {
        ObjectMapper m = new ObjectMapper();
        List<JsonNode> events = new ArrayList<>();
        List<Path> files;
        try (Stream<Path> s = Files.list(dir)) {
            files = s.filter(p -> p.toString().endsWith(".json.gz")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        for (Path f : files) {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(
                    new GZIPInputStream(Files.newInputStream(f), 1 << 16), StandardCharsets.UTF_8))) {
                for (String line; (line = r.readLine()) != null; ) {
                    if (!line.isBlank()) {
                        events.add(m.readTree(line));
                    }
                }
            } catch (IOException e) {
                // a truncated last file is skipped from the bad line on, the rest still counts
                System.err.println("skipping rest of " + f + ": " + e);
            }
        }
        return events;
    }

    /** One object per group, {"key": ..., "events": [...]}, in first-seen order. */
    static ArrayNode groupBy(List<JsonNode> events, String field, String sub) {
        ObjectMapper m = new ObjectMapper();
        Map<String, ArrayNode> groups = new LinkedHashMap<>();
        ArrayNode root = m.createArrayNode();
        for (JsonNode e : events) {
            String k = e.path(field).path(sub).asText("?");
            groups.computeIfAbsent(k, key -> {
                ObjectNode g = root.addObject();
                g.put("key", key);
                return g.putArray("events");
            }).add(e);
        }
        return root;
    }

    static String skew(String name, ArrayNode root, int events) {
        List<Integer> sizes = new ArrayList<>();
        root.forEach(g -> sizes.add(g.get("events").size()));
        sizes.sort(Comparator.reverseOrder());
        long top10 = sizes.stream().limit(10).mapToLong(i -> i).sum();
        long top1pct = sizes.stream().limit(Math.max(1, sizes.size() / 100)).mapToLong(i -> i).sum();
        long singles = sizes.stream().filter(i -> i == 1).count();
        StringBuilder top = new StringBuilder();
        int shown = 0;
        for (JsonNode g : root) {
            if (g.get("events").size() >= sizes.get(Math.min(4, sizes.size() - 1)) && shown < 5) {
                top.append(String.format("  %s: %d events%n", g.get("key").asText(), g.get("events").size()));
                shown++;
            }
        }
        return String.format("%s: %d events in %d groups. Largest group %d events (%.1f%%), top 10 %.1f%%, "
                        + "top 1%% of groups %.1f%%, groups with one event %.1f%%. Biggest groups:%n%s",
                name, events, sizes.size(), sizes.get(0), 100.0 * sizes.get(0) / events, 100.0 * top10 / events,
                100.0 * top1pct / events, 100.0 * singles / sizes.size(), top);
    }

    static void run() {
        Path dir = Path.of(System.getProperty("ghDir", "gharchive"));
        List<JsonNode> events = readEvents(dir);
        if (events.isEmpty()) {
            System.err.println("no GH Archive events in " + dir);
            return;
        }
        StringBuilder stats = new StringBuilder();
        for (String[] by : new String[][] {{"repo", "repo", "name"}, {"actor", "actor", "login"}}) {
            ArrayNode doc = groupBy(events, by[1], by[2]);
            stats.append(skew("GH Archive by " + by[0], doc, events.size())).append('\n');
            long expect = JsonTree.fingerprint(doc);
            String p = "gharchive by " + by[0] + " " + events.size() + " events";
            Bench.time(p, "TYPICAL_RECURSIVE", () -> JsonTree.fingerprint(doc), h -> h == expect, "");
            Bench.time(p, "EXPERT_PARALLEL_STREAM_TOP_LEVEL", () -> TreeShowcase.expertTopLevelStream(doc),
                    h -> h == expect, "");
            Bench.time(p, "ASYNCPLUS_COMPILED", () -> Par.run(() -> JsonTreePar.fingerprint(doc)),
                    h -> h == expect, "plain recursive code + @Parallel");
        }
        String out = System.getProperty("ghStats");
        if (out != null) {
            try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(Path.of(out)))) {
                w.print(stats);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        } else {
            System.err.print(stats);
        }
    }
}

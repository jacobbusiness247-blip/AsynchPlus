package io.asyncplus.showcase;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.zip.GZIPInputStream;

/**
 * Runs the real-library showcases. Usage: java -jar showcase.jar [gzip] [json] [tree] [sheet] [lucene] [gharchive]
 * (default: all). Prints CSV.
 */
public final class Showcase {
    private Showcase() {
    }

    public static void main(String[] args) throws Exception {
        var which = args.length == 0 ? java.util.List.of("gzip", "json", "tree", "sheet", "lucene") : Arrays.asList(args);
        Bench.header();
        if (which.contains("gzip")) {
            gzip();
        }
        if (which.contains("json")) {
            JsonShowcase.run();
        }
        if (which.contains("tree")) {
            TreeShowcase.run();
        }
        if (which.contains("gharchive")) {
            GhArchiveShowcase.run();
        }
        if (which.contains("sheet")) {
            SheetShowcase.run();
        }
        if (which.contains("lucene")) {
            LuceneShowcase.run();
        }
        System.exit(0);
    }

    static void gzip() {
        int mb = Integer.getInteger("gzipMb", 128);
        byte[] in = Data.logs(mb << 20, 3L);
        int level = 6;
        ExecutorService pool = ParallelGzip.fixedPool();
        byte[] t = Bench.time("gzip " + mb + "MB logs", "TYPICAL_GZIPOUTPUTSTREAM", () -> ParallelGzip.typical(in, level),
                out -> true, "");
        byte[] e = Bench.time("gzip " + mb + "MB logs", "EXPERT_THREADPOOL_BLOCKS", () -> ParallelGzip.expert(in, level, pool),
                out -> true, "");
        byte[] a = Bench.time("gzip " + mb + "MB logs", "ASYNCPLUS", () -> ParallelGzip.asyncPlus(in, level),
                out -> true, "");
        System.out.printf("# gzip ratio: typical %.3f, expert %.3f, asyncplus %.3f; round trip ok: %b%n",
                (double) t.length / in.length, (double) e.length / in.length, (double) a.length / in.length,
                Arrays.equals(gunzip(a), in) && Arrays.equals(gunzip(e), in) && Arrays.equals(gunzip(t), in));
        pool.shutdown();
    }

    static byte[] gunzip(byte[] gz) {
        try (GZIPInputStream g = new GZIPInputStream(new ByteArrayInputStream(gz), 1 << 16)) {
            return g.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}

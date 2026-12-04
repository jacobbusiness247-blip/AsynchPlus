package io.asyncplus.showcase;

import static io.asyncplus.Async.compute;
import static io.asyncplus.Async.forEach;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.ObjectWriter;
import io.asyncplus.showcase.Data.Order;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

/**
 * Jackson, the most used JSON library, on one large document (a JSON array of orders).
 *
 * <p>Writing: the array is cut into chunks of records, each chunk is written by Jackson on
 * its own, and the pieces are joined with commas - byte-for-byte the same output.</p>
 *
 * <p>Reading: reading JSON is sequential in principle (a byte's meaning depends on everything
 * before it). The parallel version guesses split points - the first {@code },} followed by
 * the first record's opening (for example {@code {"id"}) after each cut - and parses each
 * piece as its own array. If a guess was wrong (the pattern was inside
 * a string or a nested array) that piece fails to parse, and the whole document is parsed
 * sequentially instead, so the result is always correct.</p>
 */
public final class JsonShowcase {
    static final ObjectMapper MAPPER = new ObjectMapper();
    static final ObjectWriter WRITER = MAPPER.writerFor(new TypeReference<List<Order>>() { });
    static final ObjectReader READER = MAPPER.readerFor(new TypeReference<List<Order>>() { });
    static final int RECORDS_PER_CHUNK = 2048;

    private JsonShowcase() {
    }

    // ------------------------------------------------------------------ write

    public static byte[] writeTypical(List<Order> orders) {
        try {
            return WRITER.writeValueAsBytes(orders);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] writeChunk(List<Order> orders, int c) {
        int from = c * RECORDS_PER_CHUNK;
        return writeTypical(orders.subList(from, Math.min(orders.size(), from + RECORDS_PER_CHUNK)));
    }

    public static byte[] writeAsyncPlus(List<Order> orders) {
        int n = (orders.size() + RECORDS_PER_CHUNK - 1) / RECORDS_PER_CHUNK;
        List<byte[]> parts = forEach(IntStream.range(0, n).boxed().toList(), c -> compute(() -> writeChunk(orders, c)))
                .run();
        return join(parts);
    }

    public static byte[] writeExpert(List<Order> orders, ExecutorService pool) {
        int n = (orders.size() + RECORDS_PER_CHUNK - 1) / RECORDS_PER_CHUNK;
        List<Callable<byte[]>> jobs = new ArrayList<>();
        for (int c = 0; c < n; c++) {
            int cc = c;
            jobs.add(() -> writeChunk(orders, cc));
        }
        try {
            List<byte[]> parts = new ArrayList<>();
            for (Future<byte[]> f : pool.invokeAll(jobs)) {
                parts.add(f.get());
            }
            return join(parts);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Joins "[a,b]" "[c]" ... into "[a,b,c,...]". */
    static byte[] join(List<byte[]> parts) {
        int size = 2;
        for (byte[] p : parts) {
            size += p.length - 1; // drop both brackets, add a comma
        }
        byte[] out = new byte[size - 1];
        out[0] = '[';
        int pos = 1;
        for (int i = 0; i < parts.size(); i++) {
            byte[] p = parts.get(i);
            System.arraycopy(p, 1, out, pos, p.length - 2);
            pos += p.length - 2;
            out[pos++] = (byte) (i == parts.size() - 1 ? ']' : ',');
        }
        return out;
    }

    // ------------------------------------------------------------------ read

    public static List<Order> readTypical(byte[] json) {
        try {
            return READER.readValue(json);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Guessed split points: start offsets of pieces (each piece starts with '{'), or null if none fit. */
    static int[] splits(byte[] json, int pieces) {
        List<Integer> starts = new ArrayList<>();
        int first = indexOf(json, (byte) '{', 0);
        if (json.length < 2 || json[0] != '[' || first < 0) {
            return null;
        }
        starts.add(first);
        int colon = indexOf(json, (byte) ':', first);
        if (colon < 0) {
            return null;
        }
        byte[] open = java.util.Arrays.copyOfRange(json, first, colon); // e.g. {"id"
        for (int k = 1; k < pieces; k++) {
            int from = Math.max(starts.get(starts.size() - 1) + 1, (int) ((long) json.length * k / pieces));
            int at = findBoundary(json, from, open);
            if (at < 0) {
                break;
            }
            starts.add(at);
        }
        return starts.stream().mapToInt(Integer::intValue).toArray();
    }

    /** Next "}," + {@code open} at or after {@code from}; returns the offset of the '{'. */
    static int findBoundary(byte[] b, int from, byte[] open) {
        outer:
        for (int i = from; i + 2 + open.length <= b.length; i++) {
            if (b[i] != '}' || b[i + 1] != ',') {
                continue;
            }
            for (int k = 0; k < open.length; k++) {
                if (b[i + 2 + k] != open[k]) {
                    continue outer;
                }
            }
            return i + 2;
        }
        return -1;
    }

    private static int indexOf(byte[] b, byte v, int from) {
        for (int i = from; i < b.length; i++) {
            if (b[i] == v) {
                return i;
            }
        }
        return -1;
    }

    /** Parses json[start, end) (records, comma-separated) as an array; null if the piece is not valid JSON. */
    static List<Order> readPiece(byte[] json, int start, int end) {
        InputStream in = new SequenceInputStream(Collections.enumeration(List.of(
                new ByteArrayInputStream(new byte[] {'['}),
                new ByteArrayInputStream(json, start, end - start),
                new ByteArrayInputStream(new byte[] {']'}))));
        try {
            return READER.readValue(in);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static int pieceEnd(byte[] json, int[] starts, int i) {
        // a piece ends just before the comma preceding the next start, or before the final ']'
        if (i + 1 < starts.length) {
            return starts[i + 1] - 1;
        }
        int end = json.length - 1;
        while (end > 0 && json[end] != ']') {
            end--;
        }
        return end;
    }

    static List<Order> concat(List<List<Order>> parts, byte[] json) {
        int size = 0;
        for (List<Order> p : parts) {
            if (p == null) {
                return readTypical(json); // a guessed split was wrong: fall back to one sequential parse
            }
            size += p.size();
        }
        List<Order> out = new ArrayList<>(size);
        for (List<Order> p : parts) {
            out.addAll(p);
        }
        return out;
    }

    public static List<Order> readAsyncPlus(byte[] json, int pieces) {
        int[] starts = splits(json, pieces);
        if (starts == null) {
            return readTypical(json);
        }
        List<List<Order>> parts = forEach(IntStream.range(0, starts.length).boxed().toList(),
                i -> compute(() -> readPiece(json, starts[i], pieceEnd(json, starts, i)))).run();
        return concat(parts, json);
    }

    public static List<Order> readExpert(byte[] json, int pieces, ExecutorService pool) {
        int[] starts = splits(json, pieces);
        if (starts == null) {
            return readTypical(json);
        }
        List<Callable<List<Order>>> jobs = new ArrayList<>();
        for (int i = 0; i < starts.length; i++) {
            int ii = i;
            jobs.add(() -> readPiece(json, starts[ii], pieceEnd(json, starts, ii)));
        }
        try {
            List<List<Order>> parts = new ArrayList<>();
            for (Future<List<Order>> f : pool.invokeAll(jobs)) {
                parts.add(f.get());
            }
            return concat(parts, json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ run

    static void run() {
        int n = Integer.getInteger("jsonRecords", 400_000);
        List<Order> orders = Data.orders(n, 9L);
        ExecutorService pool = ParallelGzip.fixedPool();
        byte[] ref = writeTypical(orders);
        String p = "jackson write " + n + " orders (" + (ref.length >> 20) + " MB)";
        Bench.time(p, "TYPICAL_OBJECTMAPPER", () -> writeTypical(orders), b -> b.length == ref.length, "");
        Bench.time(p, "EXPERT_THREADPOOL_CHUNKS", () -> writeExpert(orders, pool), b -> java.util.Arrays.equals(b, ref), "");
        Bench.time(p, "ASYNCPLUS", () -> writeAsyncPlus(orders), b -> java.util.Arrays.equals(b, ref), "");
        String q = "jackson read " + n + " orders (" + (ref.length >> 20) + " MB)";
        int pieces = 8 * Bench.cores();
        Bench.time(q, "TYPICAL_OBJECTMAPPER", () -> readTypical(ref), l -> l.equals(orders), "");
        Bench.time(q, "EXPERT_THREADPOOL_SPECULATIVE", () -> readExpert(ref, pieces, pool), l -> l.equals(orders), "");
        Bench.time(q, "ASYNCPLUS", () -> readAsyncPlus(ref, pieces), l -> l.equals(orders), "");
        pool.shutdown();
    }
}

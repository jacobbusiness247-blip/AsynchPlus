package io.asyncplus.showcase;

import static io.asyncplus.Async.compute;
import static io.asyncplus.Async.forEach;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;

/**
 * gzip with the JDK's own zlib ({@link Deflater}), three ways:
 *
 * <ul>
 *   <li>typical Java: {@link GZIPOutputStream}, one thread;</li>
 *   <li>expert Java: the pigz technique by hand - 128 KB blocks compressed on a fixed thread
 *       pool, each primed with the previous 32 KB as dictionary so the ratio barely changes,
 *       ended with a sync flush so the blocks concatenate into one valid deflate stream;</li>
 *   <li>AsyncPlus: the same blocks, as {@code forEach(blocks, compute(...))}.</li>
 * </ul>
 *
 * All three produce one standard gzip member that any gunzip reads.
 */
public final class ParallelGzip {
    static final int BLOCK = 128 * 1024;
    static final int DICT = 32 * 1024;

    private ParallelGzip() {
    }

    public static byte[] typical(byte[] in, int level) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(in.length / 3);
        try (GZIPOutputStream g = new GZIPOutputStream(bos, 64 * 1024) {
            {
                def.setLevel(level);
            }
        }) {
            g.write(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bos.toByteArray();
    }

    public static byte[] expert(byte[] in, int level, ExecutorService pool) {
        int n = blocks(in);
        List<Callable<Piece>> jobs = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int b = i;
            jobs.add(() -> block(in, b, n, level));
        }
        try {
            List<Piece> pieces = new ArrayList<>(n);
            for (Future<Piece> f : pool.invokeAll(jobs)) {
                pieces.add(f.get());
            }
            return assemble(pieces, in.length);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] asyncPlus(byte[] in, int level) {
        int n = blocks(in);
        List<Piece> pieces = forEach(IntStream.range(0, n).boxed().toList(), b -> compute(() -> block(in, b, n, level)))
                .run();
        return assemble(pieces, in.length);
    }

    static ExecutorService fixedPool() {
        return Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors());
    }

    // ------------------------------------------------------------------ blocks

    record Piece(byte[] data, long crc, int len) {
    }

    static int blocks(byte[] in) {
        return Math.max(1, (in.length + BLOCK - 1) / BLOCK);
    }

    static Piece block(byte[] in, int b, int n, int level) {
        int off = b * BLOCK;
        int len = Math.min(BLOCK, in.length - off);
        boolean last = b == n - 1;
        Deflater d = new Deflater(level, true);
        try {
            if (off > 0) {
                int dOff = Math.max(0, off - DICT);
                d.setDictionary(in, dOff, off - dOff);
            }
            d.setInput(in, off, len);
            ByteArrayOutputStream out = new ByteArrayOutputStream(len / 2 + 64);
            byte[] buf = new byte[64 * 1024];
            if (last) {
                d.finish();
                while (!d.finished()) {
                    int k = d.deflate(buf);
                    out.write(buf, 0, k);
                }
            } else {
                int k;
                do {
                    k = d.deflate(buf, 0, buf.length, Deflater.SYNC_FLUSH);
                    out.write(buf, 0, k);
                } while (k == buf.length);
            }
            CRC32 c = new CRC32();
            c.update(in, off, len);
            return new Piece(out.toByteArray(), c.getValue(), len);
        } finally {
            d.end();
        }
    }

    static byte[] assemble(List<Piece> pieces, int total) {
        int size = 18;
        for (Piece p : pieces) {
            size += p.data.length;
        }
        byte[] out = new byte[size];
        byte[] header = {0x1f, (byte) 0x8b, 8, 0, 0, 0, 0, 0, 0, (byte) 0xff};
        System.arraycopy(header, 0, out, 0, 10);
        int pos = 10;
        long crc = 0;
        for (Piece p : pieces) {
            System.arraycopy(p.data, 0, out, pos, p.data.length);
            pos += p.data.length;
            crc = Crc32Combine.combine(crc, p.crc, p.len);
        }
        writeIntLE(out, pos, (int) crc);
        writeIntLE(out, pos + 4, total);
        return out;
    }

    private static void writeIntLE(byte[] b, int pos, int v) {
        b[pos] = (byte) v;
        b[pos + 1] = (byte) (v >>> 8);
        b[pos + 2] = (byte) (v >>> 16);
        b[pos + 3] = (byte) (v >>> 24);
    }
}

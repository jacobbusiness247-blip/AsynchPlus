package io.asyncplus.showcase;

import static io.asyncplus.Async.compute;
import static io.asyncplus.Async.forEach;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.LongPoint;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.store.ByteBuffersDirectory;

/**
 * Apache Lucene (the engine inside Elasticsearch, OpenSearch and Solr): indexing a batch of
 * documents and answering a batch of queries.
 *
 * <ul>
 *   <li>Typical: one thread calls {@code addDocument} for every document / {@code search}
 *       for every query (the shape of most indexing jobs and report generators).</li>
 *   <li>Expert: a fixed thread pool, documents or queries in chunks.</li>
 *   <li>AsyncPlus: {@code forEach(chunks, compute(...))}.</li>
 * </ul>
 *
 * Lucene's IndexWriter and IndexSearcher are thread-safe; the speed-up comes from Lucene's own
 * concurrent design, and AsyncPlus is the shortest way to use it.
 */
public final class LuceneShowcase {
    static final int CHUNK = 1000;

    private LuceneShowcase() {
    }

    static List<String[]> docs(int n) {
        SplittableRandom r = new SplittableRandom(4);
        List<String[]> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            StringBuilder title = new StringBuilder();
            for (int k = 0; k < 6; k++) {
                title.append(Data.WORDS[r.nextInt(Data.WORDS.length)]).append(' ');
            }
            StringBuilder body = new StringBuilder();
            for (int k = 0; k < 120; k++) {
                body.append(Data.WORDS[r.nextInt(Data.WORDS.length)]).append(k % 7 == 0 ? r.nextInt(5000) : "").append(' ');
            }
            out.add(new String[] {"doc-" + i, title.toString(), body.toString(), Long.toString(r.nextInt(1_000_000))});
        }
        return out;
    }

    static Document toDoc(String[] d) {
        Document doc = new Document();
        doc.add(new StringField("id", d[0], Field.Store.YES));
        doc.add(new TextField("title", d[1], Field.Store.YES));
        doc.add(new TextField("body", d[2], Field.Store.NO));
        doc.add(new LongPoint("price", Long.parseLong(d[3])));
        return doc;
    }

    static IndexWriter writer(ByteBuffersDirectory dir) throws IOException {
        IndexWriterConfig c = new IndexWriterConfig(new StandardAnalyzer());
        c.setRAMBufferSizeMB(256);
        return new IndexWriter(dir, c);
    }

    static void addRange(IndexWriter w, List<String[]> docs, int chunk) {
        int from = chunk * CHUNK;
        try {
            for (int i = from; i < Math.min(docs.size(), from + CHUNK); i++) {
                w.addDocument(toDoc(docs.get(i)));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static int indexTypical(List<String[]> docs) {
        try (ByteBuffersDirectory dir = new ByteBuffersDirectory(); IndexWriter w = writer(dir)) {
            for (String[] d : docs) {
                w.addDocument(toDoc(d));
            }
            w.commit();
            return w.getDocStats().numDocs;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static int indexExpert(List<String[]> docs, ExecutorService pool) {
        try (ByteBuffersDirectory dir = new ByteBuffersDirectory(); IndexWriter w = writer(dir)) {
            List<Callable<Void>> jobs = new ArrayList<>();
            for (int c = 0; c < (docs.size() + CHUNK - 1) / CHUNK; c++) {
                int cc = c;
                jobs.add(() -> {
                    addRange(w, docs, cc);
                    return null;
                });
            }
            for (Future<Void> f : pool.invokeAll(jobs)) {
                f.get();
            }
            w.commit();
            return w.getDocStats().numDocs;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static int indexAsyncPlus(List<String[]> docs) {
        try (ByteBuffersDirectory dir = new ByteBuffersDirectory(); IndexWriter w = writer(dir)) {
            int chunks = (docs.size() + CHUNK - 1) / CHUNK;
            forEach(IntStream.range(0, chunks).boxed().toList(), c -> compute(() -> {
                addRange(w, docs, c);
                return c;
            })).run();
            w.commit();
            return w.getDocStats().numDocs;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static List<Query> queries(int n) {
        SplittableRandom r = new SplittableRandom(8);
        List<Query> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            BooleanQuery.Builder b = new BooleanQuery.Builder();
            b.add(new TermQuery(new Term("body", Data.WORDS[r.nextInt(Data.WORDS.length)])), BooleanClause.Occur.MUST);
            b.add(new TermQuery(new Term("body", Data.WORDS[r.nextInt(Data.WORDS.length)])), BooleanClause.Occur.SHOULD);
            b.add(new TermQuery(new Term("title", Data.WORDS[r.nextInt(Data.WORDS.length)])), BooleanClause.Occur.SHOULD);
            b.add(LongPoint.newRangeQuery("price", r.nextInt(500_000), 1_000_000), BooleanClause.Occur.FILTER);
            out.add(b.build());
        }
        return out;
    }

    static long hits(IndexSearcher s, Query q) {
        try {
            return s.search(q, 10).scoreDocs.length + (long) s.count(q);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void run() throws Exception {
        int n = Integer.getInteger("luceneDocs", 200_000);
        List<String[]> docs = docs(n);
        ExecutorService pool = ParallelGzip.fixedPool();
        String p = "lucene index " + n + " docs";
        Bench.time(p, "TYPICAL_ONE_THREAD", () -> indexTypical(docs), c -> c == n, "");
        Bench.time(p, "EXPERT_THREADPOOL", () -> indexExpert(docs, pool), c -> c == n, "");
        Bench.time(p, "ASYNCPLUS", () -> indexAsyncPlus(docs), c -> c == n, "");

        try (ByteBuffersDirectory dir = new ByteBuffersDirectory()) {
            try (IndexWriter w = writer(dir)) {
                for (String[] d : docs) {
                    w.addDocument(toDoc(d));
                }
                w.forceMerge(8);
            }
            try (DirectoryReader reader = DirectoryReader.open(dir)) {
                IndexSearcher plain = new IndexSearcher(reader);
                List<Query> qs = queries(Integer.getInteger("luceneQueries", 2000));
                long ref = qs.stream().mapToLong(q -> hits(plain, q)).sum();
                String q = "lucene search " + qs.size() + " queries";
                Bench.time(q, "TYPICAL_ONE_THREAD", () -> qs.stream().mapToLong(x -> hits(plain, x)).sum(),
                        v -> v == ref, "");
                IndexSearcher slices = new IndexSearcher(reader, pool);
                Bench.time(q, "EXPERT_SEARCHER_WITH_EXECUTOR", () -> qs.stream().mapToLong(x -> hits(slices, x)).sum(),
                        v -> v == ref, "segments searched in parallel per query");
                Bench.time(q, "EXPERT_THREADPOOL_QUERIES", () -> {
                    try {
                        long sum = 0;
                        List<Callable<Long>> jobs = new ArrayList<>();
                        for (Query x : qs) {
                            jobs.add(() -> hits(plain, x));
                        }
                        for (Future<Long> f : pool.invokeAll(jobs)) {
                            sum += f.get();
                        }
                        return sum;
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }, v -> v == ref, "queries in parallel");
                Bench.time(q, "ASYNCPLUS", () -> forEach(qs, x -> compute(() -> hits(plain, x))).run()
                        .stream().mapToLong(Long::longValue).sum(), v -> v == ref, "queries in parallel");
            }
        }
        pool.shutdown();
    }
}

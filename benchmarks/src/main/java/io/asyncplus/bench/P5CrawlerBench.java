package io.asyncplus.bench;

import io.asyncplus.projects.p5crawler.*;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/** Project 5: full crawl of a 2,000-page site to depth 4 with 64 concurrent fetches. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.SingleShotTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 2)
@Measurement(iterations = 5)
@Fork(1)
public class P5CrawlerBench {
    @Param({"sequential", "plainJava", "asyncPlus"})
    public String impl;

    private Crawler crawler;
    private final Web web = Web.defaults();

    @Setup
    public void setup() {
        crawler = switch (impl) {
            case "sequential" -> new SequentialCrawler();
            case "plainJava" -> new PlainJavaCrawler();
            case "asyncPlus" -> new AsyncPlusCrawler();
            default -> throw new IllegalArgumentException(impl);
        };
    }

    @Benchmark
    public Set<Integer> crawl() throws Exception {
        return crawler.crawl(web, 4, 64, 120_000);
    }
}

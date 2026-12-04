package io.asyncplus.projects.p5crawler;

import static io.asyncplus.Async.*;

import io.asyncplus.Expr;
import io.asyncplus.Limiter;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** AsyncPlus version: crawl(page) = fetch, then crawl every new link in parallel. */
public final class AsyncPlusCrawler implements Crawler {
    @Override
    public Set<Integer> crawl(Web web, int maxDepth, int maxConcurrent, long deadlineMillis) {
        Set<Integer> seen = ConcurrentHashMap.newKeySet();
        Set<Integer> fetched = ConcurrentHashMap.newKeySet();
        Limiter limiter = new Limiter(maxConcurrent);
        seen.add(0);
        crawl(web, 0, 0, maxDepth, seen, fetched, limiter)
                .timeout(Duration.ofMillis(deadlineMillis), null)
                .run();
        return Set.copyOf(fetched);
    }

    private Expr<Void> crawl(Web web, int page, int depth, int maxDepth,
                             Set<Integer> seen, Set<Integer> fetched, Limiter limiter) {
        return limit(limiter, call(() -> web.fetch(page))).then(links -> {
            fetched.add(page);
            List<Integer> fresh = depth < maxDepth ? links.stream().filter(seen::add).toList() : List.of();
            return forEach(fresh, link -> crawl(web, link, depth + 1, maxDepth, seen, fetched, limiter))
                    .map(done -> null);
        });
    }
}

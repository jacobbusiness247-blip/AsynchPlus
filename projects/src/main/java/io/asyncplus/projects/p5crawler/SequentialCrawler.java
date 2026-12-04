package io.asyncplus.projects.p5crawler;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/** Plain Java without concurrency: breadth-first, one fetch at a time. */
public final class SequentialCrawler implements Crawler {
    @Override
    public Set<Integer> crawl(Web web, int maxDepth, int maxConcurrent, long deadlineMillis) throws Exception {
        long deadline = System.nanoTime() + deadlineMillis * 1_000_000;
        Set<Integer> seen = new HashSet<>();
        Set<Integer> fetched = new HashSet<>();
        ArrayDeque<int[]> queue = new ArrayDeque<>();
        queue.add(new int[] {0, 0});
        seen.add(0);
        while (!queue.isEmpty() && System.nanoTime() < deadline) {
            int[] item = queue.poll();
            var links = web.fetch(item[0]);
            fetched.add(item[0]);
            if (item[1] < maxDepth) {
                for (int link : links) {
                    if (seen.add(link)) {
                        queue.add(new int[] {link, item[1] + 1});
                    }
                }
            }
        }
        return fetched;
    }
}

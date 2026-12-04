package io.asyncplus.projects.p5crawler;

import java.util.Set;

/**
 * Requirement: starting at page 0, fetch every page reachable by following links, at
 * most {@code maxDepth} links deep, each page at most once, with at most
 * {@code maxConcurrent} fetches in flight. Stop at {@code deadlineMillis} and return the
 * pages fetched so far. No fetch may still be running after the method returns.
 */
public interface Crawler {
    Set<Integer> crawl(Web web, int maxDepth, int maxConcurrent, long deadlineMillis) throws Exception;
}

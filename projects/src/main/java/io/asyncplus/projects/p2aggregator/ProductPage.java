package io.asyncplus.projects.p2aggregator;

import java.util.List;

/** The aggregated page. Optional parts fall back to defaults when their service is slow. */
public record ProductPage(String name, double price, int stock, int shippingDays,
                          List<String> reviews, List<Integer> recommendations) {

    public static final List<String> NO_REVIEWS = List.of();
    public static final List<Integer> NO_RECOMMENDATIONS = List.of();
}

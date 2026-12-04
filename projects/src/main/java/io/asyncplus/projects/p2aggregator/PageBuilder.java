package io.asyncplus.projects.p2aggregator;

/**
 * Requirements:
 * <ol>
 *   <li>user and product are required; price needs both, shipping needs user and stock.</li>
 *   <li>reviews and recommendations (which needs user) are optional: if either is not
 *       ready within {@code optionalTimeoutMillis}, use an empty list.</li>
 *   <li>stock is required; shipping depends on it.</li>
 * </ol>
 */
public interface PageBuilder {
    ProductPage build(Services s, int userId, int productId, long optionalTimeoutMillis) throws Exception;
}

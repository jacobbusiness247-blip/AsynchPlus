package io.asyncplus.fair.fanout;

/**
 * Requirement: build the page for (user, product). user, product, stock, price and
 * shipping are required; reviews and recommendations are optional and become "" if not
 * ready within {@code optionalMs}. If the whole page is not ready within
 * {@code deadlineMs}, fail and leave no backend call running.
 */
public interface Gateway {
    Page page(Backend b, int userId, int productId, long optionalMs, long deadlineMs) throws Exception;

    record Page(String product, double price, int stock, int shippingDays, String reviews, String recs) {
    }
}

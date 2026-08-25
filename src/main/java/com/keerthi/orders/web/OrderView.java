package com.keerthi.orders.web;

import com.keerthi.orders.domain.PurchaseOrder;
import java.time.Instant;
import java.util.List;

/**
 * A record, so the entity never reaches Jackson.
 *
 * Serialising a JPA entity directly is two bugs waiting: Jackson walks lazy
 * associations and triggers loads outside the transaction, and any field
 * added to the entity is published to the API by accident.
 */
public record OrderView(Long id, String status, Instant placedAt, int totalCents, List<Line> items) {

    public record Line(String sku, int quantity, int unitPriceCents) {
    }

    public static OrderView of(PurchaseOrder order) {
        return new OrderView(
                order.getId(),
                order.getStatus(),
                order.getPlacedAt(),
                order.totalCents(),
                order.getItems().stream()
                        .map(i -> new Line(i.getSku(), i.getQuantity(), i.getUnitPriceCents()))
                        .toList());
    }
}

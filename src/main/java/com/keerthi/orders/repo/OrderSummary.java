package com.keerthi.orders.repo;

import java.time.Instant;

/**
 * A read model, not an entity.
 *
 * sum() in JPQL comes back as a Long whatever the column type is, so the
 * constructor takes one and narrows. Declaring it as int makes Hibernate fail
 * at query-compile time with an argument-mismatch error that reads like a
 * missing constructor.
 */
public record OrderSummary(Long id, String status, Instant placedAt, long totalCents) {
}

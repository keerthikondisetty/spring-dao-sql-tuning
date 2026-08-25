package com.keerthi.orders.repo;

import com.keerthi.orders.domain.PurchaseOrder;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrderRepository extends JpaRepository<PurchaseOrder, Long> {

    /**
     * The naive version, kept on purpose.
     *
     * One query for the orders, then more the moment anything touches
     * getItems(). Left to itself that is one query per order: fifty orders,
     * fifty one queries. It never shows up in dev, where there are four
     * orders and the whole thing takes 8ms.
     *
     * Here it costs three, because PurchaseOrder.items carries a
     * BatchSize(25) and fifty orders is two batches. That is the safety net
     * working, not the problem being solved, and the tests assert both
     * numbers so the difference is a fact rather than a claim.
     */
    @Query("select o from PurchaseOrder o where o.customer.id = :customerId")
    List<PurchaseOrder> findByCustomerNaive(@Param("customerId") Long customerId);

    /**
     * One query. join fetch brings the items back in the same statement
     * instead of going back per order.
     *
     * No distinct, and that is deliberate. Every tutorial written before
     * Hibernate 6 tells you to add it, because the join really does return one
     * row per item and older versions handed you the duplicates. Hibernate 6
     * de-duplicates entity results itself, so the distinct now does nothing
     * except emit a SQL DISTINCT, which makes the database sort a result set
     * it did not need to sort.
     *
     * There is a test for it, because I did not believe it either.
     */
    @Query("select o from PurchaseOrder o "
            + "join fetch o.items "
            + "where o.customer.id = :customerId")
    List<PurchaseOrder> findByCustomerWithItems(@Param("customerId") Long customerId);

    /**
     * Two queries, and the reason is the trap that catches everyone.
     *
     * A join fetch on a collection combined with a Pageable makes Hibernate
     * log HHH90003004 and apply the paging in memory: it loads every matching
     * row into the JVM and then throws away all but the page you asked for.
     * A page 2 request on a million-row table becomes a million-row result set
     * and an OutOfMemoryError, and the code looks completely reasonable.
     *
     * So: page the ids first, which is a plain query with a real LIMIT, then
     * fetch the items for exactly those ids.
     */
    @Query("select o.id from PurchaseOrder o where o.customer.id = :customerId")
    Page<Long> findOrderIds(@Param("customerId") Long customerId, Pageable pageable);

    @Query("select o from PurchaseOrder o join fetch o.items where o.id in :ids")
    List<PurchaseOrder> findAllByIdWithItems(@Param("ids") List<Long> ids);

    /**
     * For a list view that only needs totals, not entities.
     *
     * Loading three tables into managed entities so the JSON can show an id, a
     * date and a sum is work the database will do better. The aggregate stays
     * in SQL and nothing enters the persistence context, so there is no dirty
     * checking on the way out either.
     */
    @Query("""
            select new com.keerthi.orders.repo.OrderSummary(
                o.id, o.status, o.placedAt, sum(i.quantity * i.unitPriceCents))
            from PurchaseOrder o
            join o.items i
            where o.customer.id = :customerId
            group by o.id, o.status, o.placedAt
            order by o.placedAt desc
            """)
    List<OrderSummary> summariesForCustomer(@Param("customerId") Long customerId);
}

package com.keerthi.orders;

import static org.assertj.core.api.Assertions.assertThat;

import com.keerthi.orders.domain.Customer;
import com.keerthi.orders.domain.OrderItem;
import com.keerthi.orders.domain.PurchaseOrder;
import com.keerthi.orders.repo.OrderRepository;
import com.keerthi.orders.repo.OrderSummary;
import com.keerthi.orders.repo.QueryCounter;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.transaction.annotation.Transactional;

/**
 * The whole argument of this repository, as assertions.
 *
 * Every number in the README comes from one of these tests. If a change makes
 * the fetch join stop working, this goes red rather than the service just
 * getting slower in a way nobody notices for a quarter.
 */
@Transactional
class OrderQueryCountTest extends PostgresTestBase {

    private static final int ORDERS = 50;
    private static final int ITEMS_PER_ORDER = 3;

    @Autowired
    private OrderRepository orders;

    @Autowired
    private QueryCounter counter;

    @Autowired
    private EntityManager em;

    private Long customerId;

    @BeforeEach
    void seed() {
        em.createQuery("delete from OrderItem").executeUpdate();
        em.createQuery("delete from PurchaseOrder").executeUpdate();
        em.createQuery("delete from Customer").executeUpdate();

        Customer customer = new Customer("Dana Whitfield", "dana@example.com");
        em.persist(customer);

        Instant now = Instant.now();
        for (int i = 0; i < ORDERS; i++) {
            PurchaseOrder order = new PurchaseOrder(customer, now.minus(i, ChronoUnit.HOURS));
            for (int j = 0; j < ITEMS_PER_ORDER; j++) {
                order.add(new OrderItem("SKU-" + i + "-" + j, j + 1, 1000 + j));
            }
            em.persist(order);
        }

        em.flush();
        em.clear();
        customerId = customer.getId();
    }

    /**
     * The classic N+1, on a mapping with no safety net.
     *
     * 150 items, 50 distinct orders behind them, and touching the parent on
     * each one costs 51 queries: the list, then one per distinct order.
     * ManyToOne has no BatchSize here on purpose, because this is the shape
     * that actually reaches production, and it scales with the number of rows
     * returned. That is why it is invisible on a dev database with four rows.
     */
    @Test
    void walkingAManyToOneWithoutAFetchJoinCostsOneQueryPerParent() {
        var counted = counter.count(() -> {
            List<OrderItem> items = em.createQuery(
                            "select i from OrderItem i where i.order.customer.id = :c", OrderItem.class)
                    .setParameter("c", customerId)
                    .getResultList();
            items.forEach(i -> i.getOrder().getStatus());
            return items.size();
        });

        assertThat(counted.result()).isEqualTo(ORDERS * ITEMS_PER_ORDER);
        assertThat(counted.queries()).isEqualTo(ORDERS + 1L);
    }

    /**
     * The same walk in the other direction, where BatchSize(25) is in the way.
     *
     * Three queries, not 51: the orders, then two batched selects of 25 ids
     * each using "where order_id in (?, ?, ...)". It is not the fix, it is the
     * thing that stops a missed fetch join being an outage.
     */
    @Test
    void theBatchSizeSafetyNetTurnsFiftyOneQueriesIntoThree() {
        var counted = counter.count(() -> {
            List<PurchaseOrder> found = orders.findByCustomerNaive(customerId);
            found.forEach(PurchaseOrder::totalCents);
            return found.size();
        });

        assertThat(counted.result()).isEqualTo(ORDERS);
        assertThat(counted.queries()).isEqualTo(1 + (ORDERS / 25));
    }

    @Test
    void theFetchJoinDoesItInOne() {
        var counted = counter.count(() -> {
            List<PurchaseOrder> found = orders.findByCustomerWithItems(customerId);
            found.forEach(PurchaseOrder::totalCents);
            return found.size();
        });

        assertThat(counted.result()).isEqualTo(ORDERS);
        assertThat(counted.queries()).isEqualTo(1L);
    }

    @Test
    void bothReturnTheSameOrdersAndTheSameTotals() {
        List<PurchaseOrder> naive = orders.findByCustomerNaive(customerId);
        int naiveSize = naive.size();
        int naiveTotal = naive.stream().mapToInt(PurchaseOrder::totalCents).sum();

        // Clear first, or the second query reads the items the first one
        // already put in the persistence context and proves nothing.
        em.clear();

        List<PurchaseOrder> fetched = orders.findByCustomerWithItems(customerId);

        assertThat(fetched).hasSize(naiveSize);
        assertThat(fetched.stream().mapToInt(PurchaseOrder::totalCents).sum())
                .isEqualTo(naiveTotal);
    }

    /**
     * The distinct every JPA tutorial tells you to add is obsolete.
     *
     * The join genuinely does return one row per item, and through Hibernate 5
     * you got those duplicates back and needed "select distinct" to remove
     * them. Hibernate 6 de-duplicates entity results itself. Adding distinct
     * now only emits a SQL DISTINCT, which makes Postgres sort a result set
     * for no reason.
     *
     * I wrote this test expecting 150 and asserting duplicates. It returned
     * 50, which is how the distinct came out of the repository queries.
     */
    @Test
    void hibernate6RemovesTheJoinDuplicatesWithoutBeingAskedTo() {
        List<PurchaseOrder> withoutDistinct = em.createQuery(
                        "select o from PurchaseOrder o join fetch o.items where o.customer.id = :c",
                        PurchaseOrder.class)
                .setParameter("c", customerId)
                .getResultList();

        assertThat(withoutDistinct).hasSize(ORDERS);
        assertThat(withoutDistinct.stream().distinct().toList()).hasSize(ORDERS);
    }

    /**
     * Paging by id first, then fetching. Two queries regardless of page size,
     * and both of them have a real LIMIT.
     */
    @Test
    void pagingByIdFirstStaysAtTwoQueries() {
        var counted = counter.count(() -> {
            Page<Long> ids = orders.findOrderIds(customerId,
                    PageRequest.of(0, 10, Sort.by(Sort.Direction.DESC, "placedAt")));
            List<PurchaseOrder> page = orders.findAllByIdWithItems(ids.getContent());
            page.forEach(PurchaseOrder::totalCents);
            return page.size();
        });

        assertThat(counted.result()).isEqualTo(10);
        // Two selects plus the count query Page issues for the total.
        assertThat(counted.queries()).isEqualTo(3L);
    }

    @Test
    void theProjectionSumsInSqlAndLoadsNoEntities() {
        var counted = counter.count(() -> orders.summariesForCustomer(customerId));

        assertThat(counted.queries()).isEqualTo(1L);
        assertThat(counted.result()).hasSize(ORDERS);

        // Ordered newest first by the query, not by the caller.
        List<OrderSummary> summaries = counted.result();
        assertThat(summaries.get(0).placedAt()).isAfter(summaries.get(1).placedAt());

        // 1*1000 + 2*1001 + 3*1002 for every order in the fixture.
        assertThat(summaries.get(0).totalCents()).isEqualTo(1000 + 2 * 1001 + 3 * 1002);
    }

    @Test
    void theProjectionAgreesWithTheEntitiesItReplaces() {
        long fromSql = orders.summariesForCustomer(customerId).stream()
                .mapToLong(OrderSummary::totalCents)
                .sum();
        long fromEntities = orders.findByCustomerWithItems(customerId).stream()
                .mapToLong(PurchaseOrder::totalCents)
                .sum();

        assertThat(fromSql).isEqualTo(fromEntities);
    }
}

package com.keerthi.orders;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.keerthi.orders.domain.Customer;
import com.keerthi.orders.domain.OrderItem;
import com.keerthi.orders.domain.PurchaseOrder;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * The trap that is worth knowing about, because the code looks correct.
 *
 * A join fetch on a collection plus setMaxResults cannot be paged in SQL: the
 * join produces several rows per entity, so LIMIT 10 would cut an order in
 * half. Hibernate's answer is to run the query with no limit at all, pull
 * every matching row into the JVM, and slice the list afterwards.
 *
 * It works. It passes tests. Then the table reaches a million rows and one
 * request for page 2 takes the heap out, and there is nothing in the code to
 * point at. Hibernate does warn, at WARN level, in a log nobody reads:
 * HHH90003004.
 *
 * This test asserts the warning appears, so the reason to page by id first is
 * demonstrated rather than asserted in a README.
 */
@Transactional
class PaginationTrapTest extends PostgresTestBase {

    private static final int ORDERS = 40;
    private static final int PAGE_SIZE = 5;

    @Autowired
    private EntityManager em;

    private Long customerId;
    private ListAppender<ILoggingEvent> captured;
    private Logger hibernateQueryLog;

    @BeforeEach
    void seed() {
        em.createQuery("delete from OrderItem").executeUpdate();
        em.createQuery("delete from PurchaseOrder").executeUpdate();
        em.createQuery("delete from Customer").executeUpdate();

        Customer customer = new Customer("Priya Raman", "priya@example.com");
        em.persist(customer);

        for (int i = 0; i < ORDERS; i++) {
            PurchaseOrder order = new PurchaseOrder(customer, Instant.now().minus(i, ChronoUnit.HOURS));
            order.add(new OrderItem("SKU-" + i, 1, 500));
            order.add(new OrderItem("SKU-" + i + "-b", 2, 750));
            em.persist(order);
        }
        em.flush();
        em.clear();
        customerId = customer.getId();

        hibernateQueryLog = (Logger) LoggerFactory.getLogger("org.hibernate.orm.query");
        hibernateQueryLog.setLevel(Level.WARN);
        captured = new ListAppender<>();
        captured.start();
        hibernateQueryLog.addAppender(captured);
    }

    @AfterEach
    void detach() {
        hibernateQueryLog.detachAppender(captured);
    }

    @Test
    void aCollectionFetchWithAPageSizeIsPagedInMemoryAndSaysSo() {
        List<PurchaseOrder> page = em.createQuery(
                        "select o from PurchaseOrder o join fetch o.items where o.customer.id = :c",
                        PurchaseOrder.class)
                .setParameter("c", customerId)
                .setFirstResult(0)
                .setMaxResults(PAGE_SIZE)
                .getResultList();

        // The page looks right, which is what makes this dangerous.
        assertThat(page).hasSize(PAGE_SIZE);

        String warnings = captured.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .reduce("", (a, b) -> a + "\n" + b);

        assertThat(warnings).contains("HHH90003004");
        assertThat(warnings).containsIgnoringCase("applying in memory");
    }

    /**
     * The fix, and the contrast: paging ids is a plain query, so the LIMIT is
     * real and no warning is logged.
     */
    @Test
    void pagingTheIdsFirstIssuesNoWarning() {
        List<Long> ids = em.createQuery(
                        "select o.id from PurchaseOrder o where o.customer.id = :c order by o.placedAt desc",
                        Long.class)
                .setParameter("c", customerId)
                .setFirstResult(0)
                .setMaxResults(PAGE_SIZE)
                .getResultList();

        List<PurchaseOrder> page = em.createQuery(
                        "select distinct o from PurchaseOrder o join fetch o.items where o.id in :ids",
                        PurchaseOrder.class)
                .setParameter("ids", ids)
                .getResultList();

        assertThat(page).hasSize(PAGE_SIZE);
        assertThat(captured.list).isEmpty();
    }
}

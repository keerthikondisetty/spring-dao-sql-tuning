package com.keerthi.orders;

import com.keerthi.orders.domain.Customer;
import com.keerthi.orders.domain.OrderItem;
import com.keerthi.orders.domain.PurchaseOrder;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Fills the database so the demo has something to be slow about.
 *
 * Off unless asked for, and it checks before inserting, so restarting the
 * container does not double the data and quietly change every number in the
 * README.
 */
@Component
@ConditionalOnProperty(name = "seed.enabled", havingValue = "true")
public class DemoSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoSeeder.class);

    private static final int ORDERS = 50;
    private static final int ITEMS_PER_ORDER = 3;

    private final EntityManager em;

    public DemoSeeder(EntityManager em) {
        this.em = em;
    }

    @Override
    @Transactional
    public void run(org.springframework.boot.ApplicationArguments args) {
        Long existing = em.createQuery("select count(c) from Customer c", Long.class)
                .getSingleResult();
        if (existing > 0) {
            log.info("database already seeded, leaving it alone");
            return;
        }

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

        log.info("seeded customer {} with {} orders", customer.getId(), ORDERS);
    }
}

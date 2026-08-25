package com.keerthi.orders.domain;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.hibernate.annotations.BatchSize;

/**
 * Named PurchaseOrder rather than Order because ORDER is a reserved word in
 * SQL. Calling the entity Order works right up until Hibernate generates
 * "select ... from order o1_0" and Postgres refuses it.
 */
@Entity
@Table(name = "purchase_orders")
public class PurchaseOrder {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "customer_id", nullable = false)
    private Customer customer;

    @Column(nullable = false)
    private String status;

    @Column(name = "placed_at", nullable = false)
    private Instant placedAt;

    /**
     * BatchSize is the safety net, not the plan.
     *
     * The repository methods fetch what they need explicitly. But somebody
     * will eventually add a code path that walks these collections without a
     * fetch join, and when that happens 50 extra queries becomes 3 rather than
     * a production incident. It costs nothing when the fetch join is there.
     */
    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    @BatchSize(size = 25)
    private List<OrderItem> items = new ArrayList<>();

    protected PurchaseOrder() {
    }

    public PurchaseOrder(Customer customer, Instant placedAt) {
        this.customer = customer;
        this.status = "PLACED";
        this.placedAt = placedAt;
    }

    public void add(OrderItem item) {
        items.add(item);
        item.setOrder(this);
    }

    public Long getId() {
        return id;
    }

    public Customer getCustomer() {
        return customer;
    }

    public String getStatus() {
        return status;
    }

    public Instant getPlacedAt() {
        return placedAt;
    }

    public List<OrderItem> getItems() {
        return Collections.unmodifiableList(items);
    }

    public int totalCents() {
        return items.stream().mapToInt(OrderItem::lineTotalCents).sum();
    }
}

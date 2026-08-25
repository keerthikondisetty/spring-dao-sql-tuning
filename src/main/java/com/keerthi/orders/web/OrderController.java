package com.keerthi.orders.web;

import com.keerthi.orders.domain.PurchaseOrder;
import com.keerthi.orders.repo.OrderRepository;
import com.keerthi.orders.repo.OrderSummary;
import com.keerthi.orders.repo.QueryCounter;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/customers/{customerId}/orders")
public class OrderController {

    private final OrderRepository orders;
    private final QueryCounter counter;

    public OrderController(OrderRepository orders, QueryCounter counter) {
        this.orders = orders;
        this.counter = counter;
    }

    /**
     * Runs the same request three ways and reports the query count for each.
     *
     * It exists so the difference can be seen rather than argued about. In a
     * real service there would be one method here, the third one.
     */
    @GetMapping("/compare")
    @Transactional(readOnly = true)
    public Map<String, Object> compare(@PathVariable Long customerId) {
        var naive = counter.count(() -> totals(orders.findByCustomerNaive(customerId)));
        var fetched = counter.count(() -> totals(orders.findByCustomerWithItems(customerId)));
        var projected = counter.count(() -> orders.summariesForCustomer(customerId).size());

        return Map.of(
                "orders", naive.result(),
                "naive", Map.of("queries", naive.queries(),
                        "how", "select orders, then go back for the items. would be "
                                + "51 without BatchSize(25); the batching makes it 3"),
                "fetchJoin", Map.of("queries", fetched.queries(),
                        "how", "one select, items joined in"),
                "projection", Map.of("queries", projected.queries(),
                        "how", "one select, totals summed in SQL, no entities loaded"));
    }

    @GetMapping
    @Transactional(readOnly = true)
    public List<OrderView> list(@PathVariable Long customerId,
                                @RequestParam(defaultValue = "0") int page,
                                @RequestParam(defaultValue = "20") int size) {
        // Capped. A caller asking for size=100000 with a collection fetch is
        // how one request takes the heap out.
        int capped = Math.min(size, 100);

        Page<Long> ids = orders.findOrderIds(customerId,
                PageRequest.of(page, capped, Sort.by(Sort.Direction.DESC, "placedAt")));

        if (ids.isEmpty()) {
            return List.of();
        }
        return orders.findAllByIdWithItems(ids.getContent()).stream()
                .map(OrderView::of)
                .toList();
    }

    @GetMapping("/summaries")
    @Transactional(readOnly = true)
    public List<OrderSummary> summaries(@PathVariable Long customerId) {
        return orders.summariesForCustomer(customerId);
    }

    private int totals(List<PurchaseOrder> found) {
        // Touching totalCents() is what triggers the lazy load, which is
        // exactly the point: the naive query looks fine until something reads
        // the collection, and that something is usually in a different class.
        found.forEach(PurchaseOrder::totalCents);
        return found.size();
    }
}

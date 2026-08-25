package com.keerthi.orders.repo;

import jakarta.persistence.EntityManagerFactory;
import java.util.function.Supplier;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.springframework.stereotype.Component;

/**
 * Counts the statements Hibernate actually sent.
 *
 * This is the whole point of the repository. "Use a fetch join, it is faster"
 * is an opinion; "51 queries became 2" is a number, and Hibernate will tell
 * you the number if you ask it.
 *
 * Statistics are off by default and they are not free, so this stays on in
 * dev and test and would come off in production, where the same signal comes
 * from pg_stat_statements or the APM agent instead.
 */
@Component
public class QueryCounter {

    private final Statistics statistics;

    public QueryCounter(EntityManagerFactory factory) {
        this.statistics = factory.unwrap(SessionFactory.class).getStatistics();
    }

    public <T> Counted<T> count(Supplier<T> work) {
        statistics.clear();
        T result = work.get();
        return new Counted<>(result, statistics.getPrepareStatementCount());
    }

    public record Counted<T>(T result, long queries) {
    }
}

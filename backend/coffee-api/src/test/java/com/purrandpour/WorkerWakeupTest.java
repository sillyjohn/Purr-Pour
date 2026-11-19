package com.purrandpour;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.sql.Timestamp;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.*;

/** Exercises the real listeners, with no database or RabbitMQ connection needed. */
class WorkerWakeupTest {
    @Configuration
    @EnableTransactionManagement
    static class Config {
        @Bean JdbcTemplate db() { return mock(JdbcTemplate.class); }
        @Bean CoffeeStore store() { return mock(CoffeeStore.class); }
        @Bean TransactionTemplate tx() {
            return new TransactionTemplate(new AbstractPlatformTransactionManager() {
                protected Object doGetTransaction() { return new Object(); }
                protected void doBegin(Object tx, TransactionDefinition def) {}
                protected void doCommit(DefaultTransactionStatus status) {}
                protected void doRollback(DefaultTransactionStatus status) {}
            });
        }
        @Bean DiagramRuns runs(JdbcTemplate db, CoffeeStore store, TransactionTemplate tx,
                org.springframework.context.ApplicationEventPublisher publisher) {
            return new DiagramRuns(db, store, tx, publisher);
        }
    }

    @Test
    void committedWorkWakesButUncommittedAndRolledBackWorkDoesNot() {
        try (var context = new AnnotationConfigApplicationContext(Config.class)) {
            var db = context.getBean(JdbcTemplate.class);
            clearInvocations(db); // Ignore Spring's InitializingBean callback.
            var tx = context.getBean(TransactionTemplate.class);
            tx.executeWithoutResult(status -> {
                context.publishEvent(new WorkerSignals.DiagramReady());
                verifyNoInteractions(db);
                status.setRollbackOnly();
            });
            verifyNoInteractions(db);
            tx.executeWithoutResult(status -> {
                context.publishEvent(new WorkerSignals.DiagramReady());
                verifyNoInteractions(db);
            });
            verify(db, timeout(2000)).queryForObject(contains("min(next_at)"), eq(Timestamp.class));
        }
    }

    @Test
    void startupChecksPersistedWorkOnceThenStopsQuerying() throws Exception {
        try (var context = new AnnotationConfigApplicationContext(Config.class)) {
            var db = context.getBean(JdbcTemplate.class);
            context.getBean(DiagramRuns.class).recoverPendingRuns();
            verify(db, timeout(2000)).queryForObject(contains("min(next_at)"), eq(Timestamp.class));
            Thread.sleep(1200);
            verify(db, times(1)).queryForObject(contains("min(next_at)"), eq(Timestamp.class));
            verify(db, times(1)).queryForList(contains("next_at<=now()"));
        }
    }
}

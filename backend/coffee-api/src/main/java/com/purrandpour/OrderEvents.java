package com.purrandpour;

import com.purrandpour.SecurityConfig.Identity;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.event.TransactionalEventListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

@Component
public class OrderEvents {
    private static final Logger log = LoggerFactory.getLogger(OrderEvents.class);
    private static final String EXCHANGE = "purr.order-status";
    private record Subscriber(Identity identity, SseEmitter emitter) {}
    private final Map<String, CopyOnWriteArrayList<Subscriber>> subscribers = new ConcurrentHashMap<>();
    private final JdbcTemplate db;
    private final CoffeeStore store;
    private CachingConnectionFactory connection;
    private RabbitTemplate rabbit;
    private SimpleMessageListenerContainer listener;
    private final DemandWorker deliveryWorker;

    public OrderEvents(JdbcTemplate db, CoffeeStore store) {
        this.db = db; this.store = store;
        deliveryWorker = new DemandWorker("coffee-outbox", this::drainOutbox);
        String url = System.getenv("RABBITMQ_URL");
        if ((url == null || url.isBlank()) &&
            ("true".equals(System.getenv("COFFEE_REQUIRE_RABBITMQ")) ||
             ("production".equals(System.getenv("NODE_ENV")) && !"true".equals(System.getenv("COFFEE_ALLOW_LOCAL_PRACTICE"))))) {
            throw new IllegalStateException("RabbitMQ is required. For an explicitly single-process practice-only deployment, set COFFEE_ALLOW_LOCAL_PRACTICE=true.");
        }
        if (url != null && !url.isBlank()) {
            connection = new CachingConnectionFactory();
            connection.setUri(url);
            connection.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
            rabbit = new RabbitTemplate(connection);
            // Durable exchange; each app replica gets every notification. Reconnection
            // fetches the DB snapshot, so offline browser delivery need not be durable.
            var admin = new RabbitAdmin(connection);
            var exchange = new FanoutExchange(EXCHANGE, true, false);
            admin.declareExchange(exchange);
            var queue = new AnonymousQueue();
            admin.declareQueue(queue);
            admin.declareBinding(BindingBuilder.bind(queue).to(exchange));
            listener = new SimpleMessageListenerContainer(connection);
            listener.setQueueNames(queue.getName());
            listener.setMessageListener((MessageListener) message -> {
                var event = store.decode(new String(message.getBody(), java.nio.charset.StandardCharsets.UTF_8));
                broadcast((String) event.get("owner"), (String) event.get("id"), store.decode(store.encode(event.get("event"))));
            });
            listener.start();
            log.info("RabbitMQ fanout transport enabled");
        } else {
            log.info("RabbitMQ not configured; using explicit single-process practice event transport");
        }
    }

    public boolean rabbitEnabled() { return rabbit != null; }
    public Map<String,Object> deliveryHealth() {
        return db.queryForMap("""
            SELECT count(*) AS pending,coalesce(max(attempts),0) AS "maxAttempts",
              coalesce(extract(epoch FROM (now()-min(created_at))),0)::bigint AS "oldestPendingSeconds"
            FROM coffee_outbox
            """);
    }

    public SseEmitter subscribe(Identity identity) {
        var group = subscribers.computeIfAbsent(identity.id(), k -> new CopyOnWriteArrayList<>());
        if (group.size() >= 5) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many open order streams");
        // Reconnect through the edge every 25 seconds to revalidate session and
        // trusted role (edge metadata cache lasts at most another 30 seconds).
        var emitter = new SseEmitter(25_000L);
        var subscriber = new Subscriber(identity, emitter);
        group.add(subscriber);
        Runnable cleanup = () -> {
            group.remove(subscriber);
            if (group.isEmpty()) subscribers.remove(identity.id(), group);
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(e -> cleanup.run());
        try { emitter.send(SseEmitter.event().name("connected").data(Map.of("transport", rabbitEnabled() ? "rabbitmq" : "local-practice"))); }
        catch (Exception e) { cleanup.run(); emitter.complete(); }
        return emitter;
    }

    private void broadcast(String owner, String id, Map<String,Object> event) {
        for (var group : subscribers.values()) {
            for (var sub : group) {
                if (!"*".equals(owner) && !sub.identity().id().equals(owner) && !List.of("staff", "admin").contains(sub.identity().role())) continue;
                try { sub.emitter().send(SseEmitter.event().id(id).name((String)event.get("type")).data(event)); }
                catch (Exception e) { group.remove(sub); sub.emitter().complete(); }
            }
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverPendingEvents() { deliveryWorker.wake(); }

    @TransactionalEventListener(fallbackExecution = true)
    public void outboxCommitted(WorkerSignals.OutboxReady ignored) { deliveryWorker.wake(); }

    private Instant drainOutbox() {
        deliverOutbox();
        // Includes outstanding leases so a restart cannot strand a claimed batch.
        Timestamp next = db.queryForObject("""
            SELECT min(greatest(next_attempt_at,coalesce(lease_until,next_attempt_at)))
            FROM coffee_outbox
            """, Timestamp.class);
        return next == null ? null : next.toInstant();
    }

    public void deliverOutbox() {
        // At-least-once publishing. Clients rehydrate rather than incrementing
        // loyalty counters from events, so a retried event cannot double-award.
        String claim=java.util.UUID.randomUUID().toString();
        var pending = db.queryForList("""
            UPDATE coffee_outbox SET lease_until=now()+interval '150 seconds',claim=?
            WHERE id IN (SELECT id FROM coffee_outbox
              WHERE next_attempt_at<=now() AND (lease_until IS NULL OR lease_until<now())
              ORDER BY created_at LIMIT 30 FOR UPDATE SKIP LOCKED)
            RETURNING id,owner_id,payload,attempts
            """,claim);
        for (var row : pending) {
            String id = (String) row.get("id");
            try {
                var payload=store.decode(row.get("payload").toString());
                if(payload==null || !List.of("order.updated","queue.updated","menu.updated","shop.updated","diagram.updated").contains(payload.get("type"))) {
                    throw new IllegalStateException("Unsupported event envelope");
                }
                var event = Map.of("id", id, "owner", row.get("owner_id"), "event", payload);
                if (rabbit != null) {
                    var correlation = new CorrelationData(id);
                    byte[] bytes = store.encode(event).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    var props = new MessageProperties();
                    props.setContentType("application/json");
                    props.setMessageId(id);
                    props.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
                    rabbit.send(EXCHANGE, "", new Message(bytes, props), correlation);
                    var confirm = correlation.getFuture().get(4, TimeUnit.SECONDS);
                    if (!confirm.isAck()) throw new IllegalStateException("Broker did not acknowledge event");
                } else {
                    broadcast((String) row.get("owner_id"), id, payload);
                }
                db.update("DELETE FROM coffee_outbox WHERE id=? AND claim=?", id,claim);
            } catch (Exception e) {
                int attempts=((Number)row.get("attempts")).intValue()+1;
                int delay=(int)Math.min(300,Math.pow(2,Math.min(attempts,9)));
                db.update("UPDATE coffee_outbox SET attempts=?,next_attempt_at=now()+(? * interval '1 second'),lease_until=NULL,claim=NULL WHERE id=? AND claim=?",attempts,delay,id,claim);
                log.warn("Event delivery postponed; retained event {}, attempts {}, failure {}",id,attempts,e.getClass().getSimpleName());
                if(attempts>=10) log.error("Outbox event {} requires operator attention; retry retained, not discarded",id);
            }
        }
    }

    @Scheduled(fixedDelay=20000)
    public void heartbeat() {
        for (var group : subscribers.values()) for (var sub : group) {
            try { sub.emitter().send(SseEmitter.event().comment("keepalive")); }
            catch (Exception e) { group.remove(sub); sub.emitter().complete(); }
        }
    }

    @PreDestroy
    public void close() {
        deliveryWorker.close();
        subscribers.values().forEach(g -> g.forEach(s -> s.emitter().complete()));
        if (listener != null) listener.stop();
        if (connection != null) connection.destroy();
    }
}

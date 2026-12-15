package com.invariant.execution;

import static com.invariant.execution.ExecutionStore.uuid;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import com.invariant.project.ProjectService;
import jakarta.annotation.PreDestroy;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.TopicExistsException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@EnableScheduling
@ConditionalOnProperty(name="invariant.dispatch.enabled", havingValue="true")
class DispatchWorker {
    private static final Logger LOG = LoggerFactory.getLogger(DispatchWorker.class);
    private final ExecutionStore store;
    private final ProjectService projects;
    private final ExecutionService execution;
    private final TransactionTemplate transactions;
    private final String bootstrap;
    private final String topic;
    private final String group;
    private final short replicas;
    private final KafkaProducer<String,String> producer;
    private KafkaConsumer<String,String> consumer;
    private volatile boolean topicReady;

    DispatchWorker(ExecutionStore store, ProjectService projects, ExecutionService execution,
                   TransactionTemplate transactions, @Value("${invariant.dispatch.bootstrap:127.0.0.1:9092}") String bootstrap,
                   @Value("${invariant.dispatch.topic:invariant.tasks.v1}") String topic,
                   @Value("${invariant.dispatch.group:invariant-dispatch-v1}") String group,
                   @Value("${invariant.dispatch.replicas:1}") short replicas) {
        this.store = store;
        this.projects = projects;
        this.execution = execution;
        this.transactions = transactions;
        this.bootstrap = bootstrap;
        this.topic = topic;
        this.group = group;
        this.replicas = replicas;
        producer = new KafkaProducer<>(Map.of("bootstrap.servers",bootstrap,"acks","all",
                "delivery.timeout.ms",4000,"request.timeout.ms",2500,"max.block.ms",2000),
                new StringSerializer(),new StringSerializer());
    }

    @Bean
    static ThreadPoolTaskScheduler dispatchScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(3);
        scheduler.setThreadNamePrefix("invariant-dispatch-");
        return scheduler;
    }

    @Scheduled(fixedDelay = 250, scheduler = "dispatchScheduler")
    public void publish() {
        try {
            if (!topicReady) {
                Admin admin = Admin.create(Map.of("bootstrap.servers",bootstrap,"default.api.timeout.ms",3000,
                        "request.timeout.ms",2000));
                try {
                    try {
                        admin.createTopics(List.of(new NewTopic(topic, 1, replicas))).all().get(3, TimeUnit.SECONDS);
                    } catch (ExecutionException error) {
                        if (!(error.getCause() instanceof TopicExistsException)) {
                            throw error;
                        }
                    }
                } finally {
                    admin.close(Duration.ofMillis(500));
                }
                topicReady = true;
            }

            UUID claim = UUID.randomUUID();
            // Commit the publisher lease before calling Kafka. Expired publisher leases are recoverable by any instance.
            List<UUID> events = transactions.execute(tx -> store.jdbc.sql("""
                    WITH due AS (
                        SELECT id FROM invariant.outbox_events
                        WHERE published_at IS NULL AND kind IN ('TASK_DISPATCH','TASK_TERMINAL_ERROR')
                          AND next_publish_at <= clock_timestamp()
                          AND (publisher_claim_expires_at IS NULL OR publisher_claim_expires_at <= clock_timestamp())
                        ORDER BY next_publish_at,id LIMIT 32 FOR UPDATE SKIP LOCKED
                    )
                    UPDATE invariant.outbox_events o SET publisher_claim_id=:claim,
                        publisher_claim_expires_at=clock_timestamp()+interval '60 seconds',
                        publish_attempt_count=publish_attempt_count+1
                    FROM due WHERE o.id=due.id RETURNING o.id
                    """).param("claim",claim).query(UUID.class).list());
            if (events == null) {
                return;
            }
            for (UUID id : events) {
                boolean sent = false;
                try {
                    // Kafka sees opaque outbox IDs. The consumer derives the task and project from PostgreSQL.
                    producer.send(new ProducerRecord<>(topic,id.toString(),id.toString())).get(5, TimeUnit.SECONDS);
                    sent = true;
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception unavailable) {
                    LOG.warn("Outbox publish attempt failed.");
                }
                store.jdbc.sql("""
                        UPDATE invariant.outbox_events SET publisher_claim_id=NULL,publisher_claim_expires_at=NULL,
                            published_at=CASE WHEN :sent THEN clock_timestamp() END,
                            next_publish_at=clock_timestamp()+make_interval(secs=>LEAST(30,publish_attempt_count))
                        WHERE id=:id AND publisher_claim_id=:claim AND published_at IS NULL
                        """).param("sent",sent).param("id",id).param("claim",claim).update();
                if (!sent) {
                    // Release the unattempted rows instead of serially timing out on an unavailable broker.
                    store.jdbc.sql("""
                            UPDATE invariant.outbox_events SET publisher_claim_id=NULL,publisher_claim_expires_at=NULL,
                                publish_attempt_count=publish_attempt_count-1,
                                next_publish_at=clock_timestamp()+interval '1 second'
                            WHERE publisher_claim_id=:claim AND published_at IS NULL
                            """).param("claim",claim).update();
                    break;
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception unavailable) {
            LOG.warn("Outbox publisher will retry after {}.", failureType(unavailable));
        }
    }

    @Scheduled(fixedDelay = 250, scheduler = "dispatchScheduler")
    public synchronized void dispatch() {
        if (!topicReady) {
            return;
        }
        try {
            if (consumer == null) {
                consumer = new KafkaConsumer<>(Map.of("bootstrap.servers",bootstrap,"group.id",group,
                        "enable.auto.commit",false,"auto.offset.reset","earliest","allow.auto.create.topics",false,
                        "max.poll.records",32), new StringDeserializer(),new StringDeserializer());
                consumer.subscribe(List.of(topic));
            }
            var records = consumer.poll(Duration.ofMillis(250));
            if (records.isEmpty()) {
                return;
            }
            for (var record : records) {
                UUID event;
                try {
                    event = UUID.fromString(record.value());
                } catch (RuntimeException invalid) {
                    continue;
                }
                UUID project = store.jdbc.sql("SELECT project_id FROM invariant.outbox_events WHERE id=:id")
                        .param("id",event).query(UUID.class).optional().orElse(null);
                if (project != null) {
                    transactions.executeWithoutResult(tx -> {
                        projects.lock(project);
                        store.jdbc.sql("""
                                UPDATE invariant.execution_tasks t SET dispatch_ready_at=clock_timestamp()
                                FROM invariant.outbox_events o JOIN invariant.runs r
                                  ON (r.project_id,r.id)=(o.project_id,o.run_id)
                                WHERE o.id=:event AND o.project_id=:project AND o.kind='TASK_DISPATCH'
                                  AND (t.project_id,t.id,t.run_id)=(o.project_id,o.task_id,o.run_id)
                                  AND r.completed_at IS NULL AND r.deadline_at > clock_timestamp()
                                  AND t.state='PENDING' AND t.dispatch_ready_at IS NULL
                                """).param("event",event).param("project",project).update();
                    });
                }
            }
            // Offset commits follow durable readiness. Redelivery cannot create new tasks or reopen settled work.
            consumer.commitSync(Duration.ofSeconds(2));
        } catch (RuntimeException unavailable) {
            LOG.warn("Dispatcher will resume from the last committed offset after {}.", failureType(unavailable));
            closeConsumer();
        }
    }

    @Scheduled(fixedDelay = 1000, scheduler = "dispatchScheduler")
    public void reconcile() {
        record Due(UUID project, UUID run) {}
        var due = store.jdbc.sql("""
                SELECT r.project_id,r.id FROM invariant.runs r
                WHERE r.completed_at IS NULL AND (r.deadline_at <= clock_timestamp()
                    OR EXISTS(SELECT 1 FROM invariant.execution_tasks t
                       WHERE (t.project_id,t.run_id)=(r.project_id,r.id)
                         AND (t.lease_expires_at <= clock_timestamp() OR t.next_attempt_at <= clock_timestamp())))
                ORDER BY r.deadline_at,r.id LIMIT 50
                """).query((rs,n) -> new Due(uuid(rs,"project_id"),uuid(rs,"id"))).list();
        for (Due item : due) {
            transactions.executeWithoutResult(tx -> {
                projects.lock(item.project());
                var run = execution.run(item.project(),item.run());
                if (!run.terminal()) {
                    execution.reconcile(run,true);
                    execution.finish(run);
                }
            });
        }
    }

    private static String failureType(Throwable error) {
        Throwable cause = error.getCause();
        return (cause == null ? error : cause).getClass().getSimpleName();
    }

    @PreDestroy
    synchronized void close() {
        closeConsumer();
        producer.close(Duration.ofSeconds(1));
    }

    private void closeConsumer() {
        if (consumer != null) {
            try {
                consumer.close(Duration.ofMillis(500));
            } finally {
                consumer = null;
            }
        }
    }
}

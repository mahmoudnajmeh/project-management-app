package com.example.project_management_app.pipeline.event;

import com.example.project_management_app.entity.Task;
import com.example.project_management_app.entity.User;
import com.example.project_management_app.pipeline.model.UserActivityEvent;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import com.example.project_management_app.pipeline.kafka.ActivityEventProducer;
import org.springframework.stereotype.Component;
import org.springframework.core.task.TaskExecutor;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

@Component
public class ActivityEventPublisher {

    private static final Logger logger = LoggerFactory.getLogger(ActivityEventPublisher.class);

    @Autowired
    @Qualifier("activityEventTaskExecutor")
    private TaskExecutor taskExecutor;

    @Bean
    public static ThreadPoolTaskExecutor activityEventTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(256);
        executor.setThreadNamePrefix("activity-events-");
        return executor;
    }

    @Autowired
    private ActivityEventProducer activityEventProducer;

    public void publishTaskCreated(Task task, User assignedBy) {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("priority", task.getPriority());
        metadata.put("dueDate", task.getDueDate());

        UserActivityEvent event = UserActivityEvent.builder()
                .userId(assignedBy.getId())
                .username(assignedBy.getUsername())
                .action("TASK_CREATED")
                .entityType("TASK")
                .entityId(task.getId())
                .metadata(metadata)
                .timestamp(Instant.now())
                .build();

        publishAfterCommit(event);
    }

    public void publishTaskCompleted(Task task, User completedBy) {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("completedInHours", calculateCompletionTime(task));
        metadata.put("originalPriority", task.getPriority());

        UserActivityEvent event = UserActivityEvent.builder()
                .userId(completedBy.getId())
                .username(completedBy.getUsername())
                .action("TASK_COMPLETED")
                .entityType("TASK")
                .entityId(task.getId())
                .metadata(metadata)
                .timestamp(Instant.now())
                .build();

        publishAfterCommit(event);
    }

    private void publishAfterCommit(UserActivityEvent event) {
        Runnable dispatch = () -> {
            try {
                taskExecutor.execute(() -> {
                    try {
                        activityEventProducer.sendActivityEvent(event);
                    } catch (RuntimeException e) {
                        logger.warn("Failed to publish {} for task {}", event.getAction(), event.getEntityId(), e);
                    }
                });
            } catch (RuntimeException e) {
                logger.warn("Failed to schedule {} for task {}", event.getAction(), event.getEntityId(), e);
            }
        };
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatch.run();
                }
            });
        } else {
            dispatch.run();
        }
    }

    private Double calculateCompletionTime(Task task) {
        if (task.getCreatedAt() != null && task.getUpdatedAt() != null) {
            long hours = java.time.Duration.between(task.getCreatedAt(), task.getUpdatedAt()).toHours();
            return (double) hours;
        }
        return null;
    }
}

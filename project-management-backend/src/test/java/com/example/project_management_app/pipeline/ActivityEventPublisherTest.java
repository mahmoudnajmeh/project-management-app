package com.example.project_management_app.pipeline;

import com.example.project_management_app.entity.Task;
import com.example.project_management_app.entity.User;
import com.example.project_management_app.pipeline.event.ActivityEventPublisher;
import com.example.project_management_app.pipeline.kafka.ActivityEventProducer;
import com.example.project_management_app.pipeline.model.UserActivityEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.springframework.core.task.TaskExecutor;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.ArgumentMatchers.any;

@ExtendWith(MockitoExtension.class)
class ActivityEventPublisherTest {

    @Mock
    private ActivityEventProducer activityEventProducer;

    @Mock
    private TaskExecutor taskExecutor;

    @Mock
    private Task task;

    @Mock
    private User user;

    @InjectMocks
    private ActivityEventPublisher publisher;

    @BeforeEach
    void executePublication() {
        doAnswer(invocation -> {
            invocation.getArgument(0, Runnable.class).run();
            return null;
        }).when(taskExecutor).execute(any(Runnable.class));
    }

    @Test
    void taskCreatedIsSentToKafkaProducer() {
        when(user.getId()).thenReturn(7L);
        when(user.getUsername()).thenReturn("tester");
        when(task.getId()).thenReturn(42L);

        publisher.publishTaskCreated(task, user);

        ArgumentCaptor<UserActivityEvent> captor = ArgumentCaptor.forClass(UserActivityEvent.class);
        verify(activityEventProducer).sendActivityEvent(captor.capture());
        assertEquals("TASK_CREATED", captor.getValue().getAction());
        assertEquals(7L, captor.getValue().getUserId());
        assertEquals(42L, captor.getValue().getEntityId());
    }

    @Test
    void taskCompletedIsSentToKafkaProducer() {
        when(user.getId()).thenReturn(7L);
        when(user.getUsername()).thenReturn("tester");
        when(task.getId()).thenReturn(42L);

        publisher.publishTaskCompleted(task, user);

        ArgumentCaptor<UserActivityEvent> captor = ArgumentCaptor.forClass(UserActivityEvent.class);
        verify(activityEventProducer).sendActivityEvent(captor.capture());
        assertEquals("TASK_COMPLETED", captor.getValue().getAction());
        assertEquals(7L, captor.getValue().getUserId());
        assertEquals(42L, captor.getValue().getEntityId());
    }
}

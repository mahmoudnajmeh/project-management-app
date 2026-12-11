package com.example.project_management_app.service;

import com.example.project_management_app.controller.DashboardAnalyticsController;
import com.example.project_management_app.controller.ProjectController;
import com.example.project_management_app.controller.TaskController;
import com.example.project_management_app.dto.TaskDto;
import com.example.project_management_app.entity.Project;
import com.example.project_management_app.entity.Task;
import com.example.project_management_app.entity.Team;
import com.example.project_management_app.entity.User;
import com.example.project_management_app.pipeline.event.ActivityEventPublisher;
import com.example.project_management_app.pipeline.kafka.ActivityEventProducer;
import com.example.project_management_app.pipeline.model.UserActivityEvent;
import com.example.project_management_app.repository.ProjectRepository;
import com.example.project_management_app.repository.TaskRepository;
import com.example.project_management_app.repository.TeamRepository;
import com.example.project_management_app.repository.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.TaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@DataJpaTest(showSql = false, properties = {
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.datasource.url=jdbc:h2:mem:task_progress;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = CalendarActivityIntegrationTest.JpaConfiguration.class)
@Import({TaskServiceImpl.class, ProjectServiceImpl.class, ProjectAssigneeService.class, UserService.class,
        ActivityEventPublisher.class, ActivityEventProducer.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class TaskProgressIntegrationTest {
    @Autowired private TaskService taskService;
    @Autowired private ProjectService projectService;
    @Autowired private TaskRepository tasks;
    @Autowired private ProjectRepository projects;
    @Autowired private UserRepository users;
    @Autowired private TeamRepository teams;
    @Autowired private EntityManager entityManager;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private DataSource dataSource;
    @MockBean private AccountService accountService;
    @MockBean private NotificationService notificationService;
    @MockBean private KafkaTemplate<String, UserActivityEvent> kafkaTemplate;
    @MockBean(name = "activityEventTaskExecutor") private TaskExecutor taskExecutor;

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<Runnable> publications = new ArrayList<>();
    private TransactionTemplate transaction;
    private MockMvc mvc;
    private User owner;
    private User assignee;
    private Project project;

    @BeforeEach
    void setUp() {
        transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> {
            tasks.deleteAll();
            projects.deleteAll();
            teams.deleteAll();
            users.deleteAll();
            entityManager.flush();
            owner = users.saveAndFlush(new User("owner", "owner@example.com", "password", "Owner", "User", User.Role.ROLE_USER));
            assignee = users.saveAndFlush(new User("assignee", "assignee@example.com", "password", "Assigned", "User", User.Role.ROLE_USER));
            Team team = new Team("Team", "Team", owner);
            team.setMembers(new ArrayList<>(List.of(owner, assignee)));
            teams.saveAndFlush(team);
            project = projects.saveAndFlush(new Project("Project", "Project", owner, team));
        });
        publications.clear();
        doAnswer(invocation -> {
            publications.add(invocation.getArgument(0, Runnable.class));
            return null;
        }).when(taskExecutor).execute(any(Runnable.class));
        when(accountService.getCurrentUser()).thenReturn(owner);
        TaskController taskController = new TaskController();
        ReflectionTestUtils.setField(taskController, "taskService", taskService);
        ProjectController projectController = new ProjectController();
        ReflectionTestUtils.setField(projectController, "projectService", projectService);
        ReflectionTestUtils.setField(projectController, "accountService", accountService);
        DashboardAnalyticsController dashboard = new DashboardAnalyticsController();
        JdbcTemplate jdbc = spy(new JdbcTemplate(dataSource));
        doReturn(Map.of("total", 2, "online", 0)).when(jdbc).queryForMap(contains("FROM users"));
        ReflectionTestUtils.setField(dashboard, "jdbcTemplate", jdbc);
        mvc = MockMvcBuilders.standaloneSetup(taskController, projectController, dashboard).build();
    }

    @ParameterizedTest
    @EnumSource(value = Task.TaskStatus.class, names = {"TODO", "IN_PROGRESS", "REVIEW"})
    void taskLifecyclePersistsStatusAndRecalculatesProjectProgressAfterRefresh(Task.TaskStatus reopened) throws Exception {
        assertProject(0, 0, 0, 0);
        long first = createTask(Task.TaskStatus.TODO, owner);
        assertProject(1, 0, 1, 0);
        long second = createTask(Task.TaskStatus.DONE, assignee);
        assertProject(2, 1, 1, 50);
        changeStatus(first, Task.TaskStatus.DONE);
        assertTask(first, Task.TaskStatus.DONE, false);
        assertProject(2, 2, 0, 100);
        assertDashboard(2, 2, 0);
        mvc.perform(get("/api/tasks/project/{id}", project.getId())).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].status").value("DONE"))
                .andExpect(jsonPath("$[1].status").value("DONE"));
        changeStatus(first, reopened);
        assertTask(first, reopened, true);
        assertProject(2, 1, 1, 50);
        assertDashboard(2, 1, 1);
        mvc.perform(get("/api/dashboard/analytics/summary")).andExpect(status().isOk())
                .andExpect(jsonPath("$.tasks." + (reopened == Task.TaskStatus.IN_PROGRESS ? "in_progress" : reopened.name().toLowerCase())).value(1));
        mvc.perform(delete("/api/tasks/{id}", second)).andExpect(status().isOk());
        assertProject(1, 0, 1, 0);
        mvc.perform(delete("/api/tasks/{id}", first)).andExpect(status().isOk());
        assertProject(0, 0, 0, 0);
        assertDashboard(0, 0, 0);
    }

    @Test
    void assigneeProjectViewsUseAllProjectTasksAndRoundProgressConsistently() throws Exception {
        long assigned = createTask(Task.TaskStatus.DONE, assignee);
        long second = createTask(Task.TaskStatus.TODO, owner);
        createTask(Task.TaskStatus.REVIEW, owner);
        when(accountService.getCurrentUser()).thenReturn(assignee);
        assertTask(assigned, Task.TaskStatus.DONE, false);
        mvc.perform(get("/api/projects/my-projects")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].progress").value(33)).andExpect(jsonPath("$[0].totalTasks").value(3))
                .andExpect(jsonPath("$[0].completedTasks").value(1)).andExpect(jsonPath("$[0].tasks.length()").value(3));
        mvc.perform(get("/api/projects/search").param("name", "Project")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].progress").value(33)).andExpect(jsonPath("$[0].tasks.length()").value(3));
        mvc.perform(get("/api/tasks/my-tasks")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3));
        when(accountService.getCurrentUser()).thenReturn(owner);
        changeStatus(second, Task.TaskStatus.DONE);
        assertProject(3, 2, 1, 67);
        mvc.perform(get("/api/projects")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].progress").value(67)).andExpect(jsonPath("$[0].completedTasks").value(2));
    }

    @Test
    void kafkaFailureCannotRollBackCompletedTasksOrBlockTheMutation() throws Exception {
        doThrow(new KafkaException("Broker unavailable")).when(kafkaTemplate).send(anyString(), anyString(), any(UserActivityEvent.class));
        long id = createTask(Task.TaskStatus.TODO, owner);
        changeStatus(id, Task.TaskStatus.DONE);
        verifyNoInteractions(kafkaTemplate);
        assertEquals(2, publications.size());
        publications.forEach(publication -> assertDoesNotThrow(publication::run));
        verify(kafkaTemplate, times(2)).send(anyString(), anyString(), any(UserActivityEvent.class));
        assertTask(id, Task.TaskStatus.DONE, false);
        assertProject(1, 1, 0, 100);
        assertDashboard(1, 1, 0);
    }

    @Test
    void rolledBackTaskMutationsDoNotPublishOrChangeProgress() throws Exception {
        long id = createTask(Task.TaskStatus.TODO, owner);
        publications.clear();
        transaction.executeWithoutResult(status -> {
            TaskDto update = new TaskDto();
            update.setStatus(Task.TaskStatus.DONE);
            taskService.updateTask(id, update);
            assertTrue(publications.isEmpty());
            status.setRollbackOnly();
        });
        assertTrue(publications.isEmpty());
        verifyNoInteractions(kafkaTemplate);
        assertTask(id, Task.TaskStatus.TODO, true);
        assertProject(1, 0, 1, 0);
    }

    @Test
    void repeatingDoneDoesNotDoubleCountCompletionOrPublishItTwice() throws Exception {
        long id = createTask(Task.TaskStatus.TODO, owner);
        publications.clear();
        changeStatus(id, Task.TaskStatus.DONE);
        changeStatus(id, Task.TaskStatus.DONE);
        assertEquals(1, publications.size());
        assertProject(1, 1, 0, 100);
        assertDashboard(1, 1, 0);
    }

    @Test
    void rejectedAnalyticsSchedulingCannotChangeCommittedTaskState() throws Exception {
        long id = createTask(Task.TaskStatus.TODO, owner);
        doThrow(new java.util.concurrent.RejectedExecutionException("Executor unavailable"))
                .when(taskExecutor).execute(any(Runnable.class));
        changeStatus(id, Task.TaskStatus.DONE);
        assertTask(id, Task.TaskStatus.DONE, false);
        assertProject(1, 1, 0, 100);
    }

    @Test
    void creationAndDeletionUpdateAnAlreadyLoadedProjectInTheSameTransaction() {
        transaction.executeWithoutResult(status -> {
            Project loaded = projects.findById(project.getId()).orElseThrow();
            assertEquals(0, loaded.getProgress());
            TaskDto input = input(Task.TaskStatus.DONE, owner);
            Task created = taskService.createTask(input);
            assertEquals(1, loaded.getTotalTasks());
            assertEquals(100, loaded.getProgress());
            taskService.deleteTask(created.getId());
            assertEquals(0, loaded.getTotalTasks());
            assertEquals(0, loaded.getProgress());
            entityManager.flush();
        });
        assertTrue(tasks.findAll().isEmpty());
    }

    @Test
    void failedOrUnauthorizedUpdatesLeaveTaskAndProjectStateUnchanged() throws Exception {
        long id = createTask(Task.TaskStatus.TODO, owner);
        publications.clear();
        doThrow(new IllegalStateException("Notification failure")).when(notificationService)
                .createNotificationForUsers(anyList(), anyString(), anyString(), anyLong(), anyString(), anyLong(), anyString());
        mvc.perform(put("/api/tasks/{id}", id).contentType("application/json").content("{\"status\":\"DONE\"}"))
                .andExpect(status().isForbidden());
        assertTask(id, Task.TaskStatus.TODO, true);
        assertProject(1, 0, 1, 0);
        assertTrue(publications.isEmpty());
        User outsider = transaction.execute(status -> users.saveAndFlush(
                new User("outsider", "outsider@example.com", "password", "Other", "User", User.Role.ROLE_USER)));
        when(accountService.getCurrentUser()).thenReturn(outsider);
        mvc.perform(put("/api/tasks/{id}", id).contentType("application/json").content("{\"status\":\"DONE\"}"))
                .andExpect(status().isForbidden());
        when(accountService.getCurrentUser()).thenReturn(owner);
        assertProject(1, 0, 1, 0);
    }

    @Test
    void undatedAndFutureTasksAreNotOverdueAndOtherProjectsDoNotAffectProgress() throws Exception {
        transaction.executeWithoutResult(status -> {
            Task undated = new Task("Undated", "Task", projects.findById(project.getId()).orElseThrow(), owner);
            undated.setStatus(Task.TaskStatus.TODO);
            tasks.saveAndFlush(undated);
            Task future = new Task("Future", "Task", undated.getProject(), owner);
            future.setDueDate(LocalDateTime.now().plusDays(1));
            tasks.saveAndFlush(future);
            Project other = projects.saveAndFlush(new Project("Other", "Project", owner, null));
            Task completed = new Task("Completed", "Task", other, owner);
            completed.setStatus(Task.TaskStatus.DONE);
            tasks.saveAndFlush(completed);
        });
        assertProject(2, 0, 0, 0);
        assertDashboard(3, 1, 0);
    }

    private TaskDto input(Task.TaskStatus status, User user) {
        TaskDto input = new TaskDto("Task", "Description", project.getId(), user.getId());
        input.setStatus(status);
        input.setDueDate(LocalDateTime.now().minusDays(1).toString());
        return input;
    }

    private long createTask(Task.TaskStatus status, User user) throws Exception {
        String body = mapper.writeValueAsString(Map.of("title", "Task", "description", "Description",
                "projectId", project.getId(), "assignedUserId", user.getId(), "status", status.name(),
                "dueDate", LocalDateTime.now().minusDays(1).toString()));
        JsonNode response = mapper.readTree(mvc.perform(post("/api/tasks").contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value(status.name()))
                .andReturn().getResponse().getContentAsString());
        return response.get("id").asLong();
    }

    private void changeStatus(long id, Task.TaskStatus taskStatus) throws Exception {
        mvc.perform(put("/api/tasks/{id}", id).contentType("application/json").content("{\"status\":\"" + taskStatus + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value(taskStatus.name()));
    }

    private void assertTask(long id, Task.TaskStatus taskStatus, boolean overdue) throws Exception {
        mvc.perform(get("/api/tasks/{id}", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(taskStatus.name())).andExpect(jsonPath("$.overdue").value(overdue));
        assertEquals(taskStatus, tasks.findById(id).orElseThrow().getStatus());
    }

    private void assertProject(int total, int completed, int overdue, int progress) throws Exception {
        for (int refresh = 0; refresh < 2; refresh++) {
            mvc.perform(get("/api/projects/{id}", project.getId())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalTasks").value(total)).andExpect(jsonPath("$.completedTasks").value(completed))
                    .andExpect(jsonPath("$.overdueTasks").value(overdue)).andExpect(jsonPath("$.progress").value(progress))
                    .andExpect(jsonPath("$.tasks.length()").value(total));
        }
    }

    private void assertDashboard(int total, int completed, int overdue) throws Exception {
        mvc.perform(get("/api/dashboard/analytics/summary")).andExpect(status().isOk())
                .andExpect(jsonPath("$.tasks.total").value(total)).andExpect(jsonPath("$.tasks.completed").value(completed))
                .andExpect(jsonPath("$.tasks.overdue").value(overdue));
    }
}

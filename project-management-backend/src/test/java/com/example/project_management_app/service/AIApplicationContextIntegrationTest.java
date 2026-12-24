package com.example.project_management_app.service;

import com.example.project_management_app.entity.*;
import com.example.project_management_app.repository.*;
import com.example.project_management_app.util.JwtUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.*;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestTemplate;
import org.springframework.mail.javamail.JavaMailSender;

import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:ai_current_context;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "ai.api.key=test-provider-key",
        "app.ai.url=https://provider.example.test/chat"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
class AIApplicationContextIntegrationTest {
    @Autowired private AIApplicationContextService context;
    @Autowired private AIAssistantService assistant;
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JwtUtil jwt;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private UserRepository users;
    @Autowired private TeamRepository teams;
    @Autowired private TeamInvitationRepository invitations;
    @Autowired private ProjectRepository projects;
    @Autowired private TaskRepository tasks;
    @Autowired private CalendarEventRepository events;
    @Autowired private CalendarActivityRepository calendarActivities;
    @Autowired private NotificationRepository notifications;
    @Autowired private AIConversationRepository conversations;
    @Autowired private TeamService teamService;
    @MockBean private JavaMailSender mailSender;

    private User owner;
    private User member;
    private User recipient;
    private User outsider;
    private Team team;
    private Project project;
    private Project privateProject;
    private Task task;
    private CalendarEvent event;
    private MockRestServiceServer provider;
    private TransactionTemplate transaction;
    private final List<JsonNode> providerRequests = new ArrayList<>();

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        provider = MockRestServiceServer.bindTo((RestTemplate) ReflectionTestUtils.getField(assistant, "restTemplate")).build();
        transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> {
            conversations.deleteAll();
            notifications.deleteAll();
            calendarActivities.deleteAll();
            events.deleteAll();
            invitations.deleteAll();
            tasks.deleteAll();
            projects.deleteAll();
            teams.deleteAll();
            users.deleteAll();
            owner = user();
            member = user();
            recipient = user();
            outsider = user();
            team = teams.saveAndFlush(new Team(UUID.randomUUID().toString(), "Shared", owner));
            team.setMembers(new ArrayList<>(List.of(owner, member)));
            teams.saveAndFlush(team);
            project = projects.saveAndFlush(new Project(UUID.randomUUID().toString(), "Shared project", owner, team));
            project.setEndDate(LocalDateTime.now().plusDays(4));
            task = tasks.saveAndFlush(new Task(UUID.randomUUID().toString(), "Assigned task", project, member));
            task.setDueDate(LocalDateTime.now().minusDays(1));
            tasks.saveAndFlush(task);
            privateProject = projects.saveAndFlush(new Project(UUID.randomUUID().toString(), "Owner only", owner, null));
            Team otherTeam = new Team(UUID.randomUUID().toString(), "Unauthorized", outsider);
            otherTeam.setMembers(new ArrayList<>(List.of(outsider)));
            teams.saveAndFlush(otherTeam);
            Project secretProject = projects.saveAndFlush(new Project(UUID.randomUUID().toString(), "Unauthorized", outsider, otherTeam));
            tasks.saveAndFlush(new Task(UUID.randomUUID().toString(), "Unauthorized", secretProject, outsider));
            event = calendarEvent(owner, project.getId());
            calendarEvent(outsider, null);
            calendarActivities.saveAndFlush(new CalendarActivity(owner, event, CalendarActivity.Operation.CREATED));
            notifications.saveAndFlush(new Notification(owner, "Recorded change", "TASK_UPDATED", task.getId(), "TASK", member.getId(), member.getUsername()));
            TeamInvitation legacy = new TeamInvitation();
            legacy.setTeam(team);
            legacy.setRecipient(member);
            legacy.setAccepted(true);
            legacy.setExpiresAt(LocalDateTime.now().minusDays(1));
            legacy.setTokenHash(UUID.randomUUID().toString().replace("-", "").repeat(2));
            invitations.saveAndFlush(legacy);
        });
        when(mailSender.createMimeMessage()).thenAnswer(invocation -> new MimeMessage((Session) null));
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @ValueSource(strings = {"teams", "memberships", "invitations", "projects", "tasks", "users", "calendarEvents", "activities", "calendarActivities"})
    void everyContextResourceReadsAuthorizedDatabaseProjections(String resource) {
        JsonNode data = data(owner, Map.of("resource", resource));
        assertTrue(data.path("total").asLong() > 0);
        assertFalse(data.path("hasMore").asBoolean());
        String serialized = data.toString();
        assertFalse(serialized.contains(outsider.getUsername()));
        assertFalse(serialized.contains(owner.getPassword()));
        assertFalse(serialized.contains("tokenHash"));
        assertFalse(serialized.contains("password"));
        if (resource.equals("projects")) {
            assertEquals(2, data.path("total").asLong());
            JsonNode shared = record(data, project.getId());
            assertEquals(1, shared.path("totalTasks").asLong());
            assertEquals(1, shared.path("overdueTasks").asLong());
            assertEquals(0, shared.path("progress").asLong());
            assertTrue(shared.path("canEditAndDelete").asBoolean());
        }
    }

    @Test
    void freshMembershipAndAcceptedInvitationAppearInTheSameConversationWithoutRefreshing() throws Exception {
        Long conversationId = transaction.execute(status -> {
            AIConversation conversation = new AIConversation(owner, UUID.randomUUID().toString());
            conversation.addMessage(AIChatMessage.Role.USER, "Describe the current participants");
            conversation.addMessage(AIChatMessage.Role.ASSISTANT, "An obsolete conversation answer");
            return conversations.saveAndFlush(conversation).getId();
        });
        String firstQuestion = "Who is working together in my teams at the moment?";
        scriptProvider(List.of(Map.of("resource", "memberships")));
        JsonNode first = ask(owner, firstQuestion, conversationId);
        assertEquals(2, first.path("retrieved").get(0).path("total").asLong());
        provider.verify();
        assertTrue(providerRequests.getFirst().toString().contains("An obsolete conversation answer"));
        assertTrue(providerRequests.getFirst().toString().contains(firstQuestion));

        as(owner, () -> {
            try { return teamService.inviteMember(team.getId(), recipient.getEmail()); }
            catch (Exception e) { throw new IllegalStateException(e); }
        });
        var mail = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailSender).send(mail.capture());
        mail.getValue().saveChanges();
        var match = Pattern.compile("invitation=([A-Za-z0-9._-]+)").matcher(html(mail.getValue()));
        assertTrue(match.find());
        as(recipient, () -> teamService.acceptInvitation(team.getId(), match.group(1)));
        assertNotNull(invitations.findByTeam_IdAndRecipient_Id(team.getId(), recipient.getId()).orElseThrow().getAcceptedAt());

        provider.reset();
        scriptProvider(List.of(Map.of("resource", "memberships"), Map.of("resource", "invitations", "accepted", true)));
        JsonNode second = ask(owner, "And who has joined since our previous exchange?", conversationId);
        JsonNode roster = second.path("retrieved").get(0);
        assertEquals(3, roster.path("total").asLong());
        assertTrue(roster.toString().contains(recipient.getUsername()));
        assertEquals(2, second.path("retrieved").get(1).path("total").asLong());
        assertTrue(second.toString().contains("acceptedAt"));
        provider.verify();
    }

    @Test
    void updatedCreatedAndDeletedRecordsAndProgressAreRefetchedOnSubsequentRequests() throws Exception {
        scriptProvider(List.of(Map.of("resource", "projects"), Map.of("resource", "tasks"), Map.of("resource", "calendarEvents")));
        JsonNode before = ask(owner, "How do the workload, deadlines, and schedule fit together?", null);
        assertEquals(0, record(before.path("retrieved").get(0), project.getId()).path("progress").asLong());
        transaction.executeWithoutResult(status -> {
            Task changed = tasks.findById(task.getId()).orElseThrow();
            changed.setStatus(Task.TaskStatus.DONE);
            changed.setAssignedUser(owner);
            changed.setDueDate(LocalDateTime.now().plusDays(2));
            tasks.saveAndFlush(new Task(UUID.randomUUID().toString(), "New work", projects.findById(project.getId()).orElseThrow(), member));
            projects.findById(project.getId()).orElseThrow().setName("Changed-" + UUID.randomUUID());
            events.deleteById(event.getId());
        });
        provider.reset();
        scriptProvider(List.of(Map.of("resource", "projects"), Map.of("resource", "tasks"), Map.of("resource", "calendarEvents")));
        JsonNode after = ask(owner, "What changed in the work and calendar now?", null);
        JsonNode changedProject = record(after.path("retrieved").get(0), project.getId());
        assertEquals(50, changedProject.path("progress").asLong());
        assertEquals(1, changedProject.path("completedTasks").asLong());
        assertEquals(0, changedProject.path("overdueTasks").asLong());
        assertTrue(changedProject.path("name").asText().startsWith("Changed-"));
        assertEquals(owner.getId(), record(after.path("retrieved").get(1), task.getId()).path("assignedUserId").asLong());
        assertEquals(0, after.path("retrieved").get(2).path("total").asLong());
        transaction.executeWithoutResult(status -> tasks.deleteById(task.getId()));
        assertEquals(1, data(owner, Map.of("resource", "tasks")).path("total").asLong());
        assertEquals(0, record(data(owner, Map.of("resource", "projects")), project.getId()).path("progress").asLong());
        provider.verify();
    }

    @Test
    void permissionChangesAndExplicitFiltersCannotExposeOtherUsersData() throws Exception {
        assertEquals(1, data(member, Map.of("resource", "projects")).path("total").asLong());
        assertFalse(record(data(member, Map.of("resource", "projects")), project.getId()).path("canEditAndDelete").asBoolean());
        assertEquals(0, data(member, Map.of("resource", "projects", "id", privateProject.getId())).path("total").asLong());
        assertEquals(1, data(member, Map.of("resource", "invitations")).path("total").asLong());
        assertEquals(0, data(outsider, Map.of("resource", "memberships", "teamId", team.getId())).path("total").asLong());
        assertEquals(0, data(owner, Map.of("resource", "users", "id", outsider.getId())).path("total").asLong());
        assertEquals(0, data(member, Map.of("resource", "calendarActivities")).path("total").asLong());
        assertThrows(IllegalArgumentException.class,
                () -> as(owner, () -> context.queryData(Map.of("resource", "users", "actorId", outsider.getId()))));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> as(owner, () -> context.overview(outsider.getId())));
        transaction.executeWithoutResult(status -> {
            teams.findWithMembersByIdAndIdIsNotNull(team.getId()).orElseThrow().getMembers()
                    .removeIf(user -> user.getId().equals(member.getId()));
            tasks.findById(task.getId()).orElseThrow().setAssignedUser(owner);
        });
        assertEquals(0, data(member, Map.of("resource", "projects")).path("total").asLong());
        assertEquals(0, data(member, Map.of("resource", "memberships")).path("total").asLong());
        assertEquals(0, data(member, Map.of("resource", "calendarEvents")).path("total").asLong());
        assertFalse(data(member, Map.of("resource", "invitations")).path("records").get(0).path("currentMember").asBoolean());
        mvc.perform(post("/api/ai/project-summary/{id}", project.getId()).header("Authorization", bearer(member)))
                .andExpect(status().isForbidden());
    }

    @Test
    void paginationCountsFiltersAndUnknownDatesAreExplicitInsteadOfSilentTruncation() {
        transaction.executeWithoutResult(status -> {
            for (int index = 0; index < 31; index++) {
                tasks.save(new Task(UUID.randomUUID().toString(), "Paged", projects.findById(project.getId()).orElseThrow(), owner));
            }
        });
        JsonNode first = data(owner, Map.of("resource", "tasks", "limit", 10));
        JsonNode second = data(owner, Map.of("resource", "tasks", "limit", 10, "offset", 10));
        assertEquals(32, first.path("total").asLong());
        assertEquals(10, first.path("records").size());
        assertTrue(first.path("hasMore").asBoolean());
        assertNotEquals(first.path("records").get(0).path("id"), second.path("records").get(0).path("id"));
        assertEquals(1, data(owner, Map.of("resource", "tasks", "search", task.getTitle())).path("total").asLong());
        assertEquals(1, data(owner, Map.of("resource", "tasks", "dateField", "dueDate", "to", LocalDateTime.now().toString())).path("total").asLong());
        JsonNode datedMembers = data(owner, Map.of("resource", "memberships", "dateField", "acceptedAt", "from", LocalDateTime.now().minusDays(1).toString()));
        assertEquals(0, datedMembers.path("total").asLong());
        assertEquals(2, datedMembers.path("unknownDateCount").asLong());
        assertThrows(IllegalArgumentException.class, () -> data(owner, Map.of("resource", "tasks", "limit", 101)));
    }

    @Test
    void upcomingMeetingsUseScheduledDatesAndIncludeUnassignedEventsCreatedByTheUser() {
        LocalDateTime from = LocalDateTime.now().plusHours(12);
        JsonNode page = data(owner, Map.of("resource", "calendarEvents", "userId", owner.getId(),
                "type", "meeting", "from", from.toString()));
        assertEquals("eventDate", page.path("dateField").asText());
        assertEquals(1, page.path("total").asLong());
        JsonNode meeting = record(page, event.getId());
        assertEquals(owner.getId(), meeting.path("creatorId").asLong());
        assertTrue(meeting.path("assignedUserId").isNull());
        assertEquals(from.toString(), page.path("filters").path("from").asText());
        assertEquals(0, data(owner, Map.of("resource", "calendarEvents", "dateField", "createdAt",
                "from", from.toString())).path("total").asLong());
    }

    @Test
    void meetingTypeFilterDoesNotDependOnTheEventTitle() {
        transaction.executeWithoutResult(status -> {
            CalendarEvent custom = calendarEvent(owner, null);
            custom.setTitle("Meeting preparation");
            custom.setType("custom");
            events.saveAndFlush(custom);
        });
        JsonNode page = data(owner, Map.of("resource", "calendarEvents", "type", "MEETING"));
        assertEquals(1, page.path("total").asLong());
        assertEquals(event.getId(), page.path("records").get(0).path("id").asLong());
        assertEquals(1, data(owner, Map.of("resource", "calendarEvents", "type", "custom")).path("total").asLong());
        assertEquals(0, data(owner, Map.of("resource", "calendarEvents", "type", "task")).path("total").asLong());
        assertThrows(IllegalArgumentException.class, () -> data(owner, Map.of("resource", "tasks", "type", "meeting")));
    }

    @Test
    void calendarCreatorAndAssigneeFiltersRemainSeparateAndAuthorized() {
        transaction.executeWithoutResult(status -> events.findById(event.getId()).orElseThrow().setAssignedUserId(member.getId()));
        assertEquals(1, data(member, Map.of("resource", "calendarEvents", "userId", member.getId())).path("total").asLong());
        assertEquals(1, data(member, Map.of("resource", "calendarEvents", "creatorId", owner.getId())).path("total").asLong());
        assertEquals(0, data(member, Map.of("resource", "calendarEvents", "creatorId", member.getId())).path("total").asLong());
        assertEquals(1, data(owner, Map.of("resource", "calendarEvents", "assignedUserId", member.getId())).path("total").asLong());
        assertEquals(0, data(owner, Map.of("resource", "calendarEvents", "assignedUserId", owner.getId())).path("total").asLong());
        assertEquals(0, data(outsider, Map.of("resource", "calendarEvents", "creatorId", owner.getId())).path("total").asLong());
        assertEquals(0, data(outsider, Map.of("resource", "calendarEvents", "userId", member.getId())).path("total").asLong());
        assertEquals(0, data(member, Map.of("resource", "calendarEvents", "creatorId", outsider.getId())).path("total").asLong());
    }

    @Test
    void accessibleCalendarIncludesSharedMeetingsWithoutAPersonalAssignmentFilter() {
        assertEquals(1, data(member, Map.of("resource", "calendarEvents", "type", "meeting")).path("total").asLong());
        assertEquals(0, data(member, Map.of("resource", "calendarEvents", "type", "meeting", "userId", member.getId())).path("total").asLong());
    }

    @Test
    void scheduledCalendarPaginationReturnsTheNearestMeetingsFirst() {
        Long nearestId = transaction.execute(status -> {
            CalendarEvent nearest = calendarEvent(owner, null);
            nearest.setEventDate(LocalDateTime.now().plusHours(1));
            return events.saveAndFlush(nearest).getId();
        });
        Map<String, Object> arguments = Map.of("resource", "calendarEvents", "type", "meeting",
                "from", LocalDateTime.now().toString(), "limit", 1);
        JsonNode first = data(owner, arguments);
        assertEquals(2, first.path("total").asLong());
        assertTrue(first.path("hasMore").asBoolean());
        assertEquals(nearestId, first.path("records").get(0).path("id").asLong());
        Map<String, Object> next = new HashMap<>(arguments);
        next.put("offset", 1);
        JsonNode second = data(owner, next);
        assertFalse(second.path("hasMore").asBoolean());
        assertEquals(event.getId(), second.path("records").get(0).path("id").asLong());
    }

    @Test
    void scheduledCalendarBoundsAndUnknownDatesAreExplicit() {
        transaction.executeWithoutResult(status -> {
            CalendarEvent undated = calendarEvent(owner, null);
            undated.setEventDate(null);
            events.saveAndFlush(undated);
        });
        String scheduled = event.getEventDate().withNano(0).toString();
        transaction.executeWithoutResult(status -> events.findById(event.getId()).orElseThrow()
                .setEventDate(LocalDateTime.parse(scheduled)));
        JsonNode page = data(owner, Map.of("resource", "calendarEvents", "type", "meeting", "from", scheduled, "to", scheduled));
        assertEquals(1, page.path("unknownDateCount").asLong());
        assertEquals(1, page.path("total").asLong());
        assertEquals(event.getId(), page.path("records").get(0).path("id").asLong());
        assertEquals(0, data(owner, Map.of("resource", "calendarEvents", "from",
                LocalDateTime.parse(scheduled).plusSeconds(1).toString())).path("total").asLong());
    }

    @Test
    void meetingQuestionsPassScheduledCalendarEvidenceThroughToComposition() throws Exception {
        scriptProvider(List.of(Map.of("resource", "calendarEvents", "type", "meeting", "userId", owner.getId(),
                "from", LocalDateTime.now().plusHours(12).toString())));
        JsonNode answer = ask(owner, "Do I have any meetings coming up soon, and when exactly are they?", null);
        JsonNode evidence = answer.path("retrieved").get(0);
        assertEquals(1, evidence.path("total").asLong());
        assertEquals(event.getId(), evidence.path("records").get(0).path("id").asLong());
        assertEquals("eventDate", evidence.path("dateField").asText());
        JsonNode retrieval = providerRequests.getFirst();
        JsonNode schema = retrieval.path("tools").get(0).path("function").path("parameters").path("properties");
        assertTrue(schema.has("type"));
        assertTrue(schema.has("creatorId"));
        assertTrue(schema.has("assignedUserId"));
        assertTrue(retrieval.path("messages").get(0).path("content").asText().contains("Before reporting no upcoming"));
        assertTrue(providerRequests.getLast().path("messages").get(0).path("content").asText()
                .contains("Before reporting no upcoming"));
        provider.verify();
    }

    @Test
    void compositionCanCorrectAnEmptyAssigneeLookupWithTheAccessibleMeetingCalendar() throws Exception {
        String answer = "Your next meeting is " + event.getTitle() + ".";
        scriptProvider(List.of(Map.of("resource", "calendarEvents", "assignedUserId", owner.getId())),
                false, List.of(answer), false, false,
                List.of(Map.of("resource", "calendarEvents", "type", "meeting", "from", LocalDateTime.now().toString())));
        mvc.perform(post("/api/ai/ask").header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("question", "Do I have any meetings coming up soon?"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value(answer));
        JsonNode support = mapper.readTree(providerRequests.getLast().path("messages").get(1).path("content").asText());
        JsonNode initial = support.path("currentEvidence").get(0);
        assertEquals(0, initial.path("total").asLong());
        assertEquals(owner.getId(), initial.path("filters").path("assignedUserId").asLong());
        JsonNode corrected = support.path("currentEvidence").get(1);
        assertEquals(1, corrected.path("total").asLong());
        assertEquals(event.getId(), corrected.path("records").get(0).path("id").asLong());
        provider.verify();
    }

    @Test
    void generalPlanningQuestionsExplicitlyRetrieveEvidenceBeforeTheCompleteAnswer() throws Exception {
        String answer = "Define the scope, identify owners, and plan milestones.";
        scriptProvider(List.of(Map.of("resource", "projects")), false, List.of(answer), false);
        mvc.perform(post("/api/ai/ask").header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("question", "Give me a practical checklist for planning a small software project."))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value(answer));
        JsonNode initial = providerRequests.getFirst();
        assertEquals("function", initial.path("tool_choice").path("type").asText());
        assertEquals("query_application_data", initial.path("tool_choice").path("function").path("name").asText());
        assertTrue(initial.path("messages").get(initial.path("messages").size() - 1).path("content").asText()
                .contains("must call query_application_data before answering"));
        assertEquals("auto", providerRequests.get(1).path("tool_choice").asText());
        provider.verify();
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void providerHttpFailuresLogStatusAndCodeWithoutLoggingCredentialsOrFailedGeneration(CapturedOutput output) throws Exception {
        provider.expect(requestTo("https://provider.example.test/chat")).andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON).body(write(Map.of("error", Map.of(
                        "message", "Tool choice is required, but model did not call a tool",
                        "code", "tool_use_failed", "failed_generation", "private-failed-generation test-provider-key")))));
        mvc.perform(post("/api/ai/ask").header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("question", "Give me a planning checklist."))))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("AI service is currently unavailable. Please try again later."))
                .andExpect(jsonPath("$.answer").doesNotExist());
        assertTrue(output.getAll().contains("status=400, code=tool_use_failed"));
        assertFalse(output.getAll().contains("test-provider-key"));
        assertFalse(output.getAll().contains("private-failed-generation"));
        provider.verify();
    }

    @Test
    void invalidToolsAndProviderFailuresNeverBecomeFabricatedAnswers() throws Exception {
        provider.expect(requestTo("https://provider.example.test/chat")).andRespond(withServerError());
        mvc.perform(post("/api/ai/ask").header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("question", "What is the current situation?"))))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.answer").doesNotExist());
        provider.verify();
        provider.reset();
        provider.expect(requestTo("https://provider.example.test/chat"))
                .andRespond(withSuccess(mapper.writeValueAsString(Map.of("choices", List.of(Map.of("message", Map.of("content", "Unverified assertion"))))), MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/ai/ask").header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("question", "Describe the current records"))))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.answer").doesNotExist());
        provider.verify();
    }

    @Test
    void conversationOwnershipAndMissingAuthenticationAreEnforced() throws Exception {
        Long conversationId = transaction.execute(status -> conversations.saveAndFlush(new AIConversation(owner, "Private history")).getId());
        mvc.perform(post("/api/ai/ask").contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"Current data?\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/ai/ask").header("Authorization", bearer(outsider)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("question", "Continue", "conversationId", conversationId))))
                .andExpect(status().isForbidden());
        provider.verify();
    }

    @Test
    void invalidModelQueriesAreRejectedAndCanBeCorrectedWithoutBypassingAuthorization() throws Exception {
        scriptProvider(List.of(Map.of("resource", "users", "sql", "SELECT * FROM users"),
                Map.of("resource", "users")));
        JsonNode answer = ask(owner, "Which people are available to work with me?", null);
        assertTrue(answer.path("retrieved").get(0).has("error"));
        assertFalse(answer.path("retrieved").get(1).toString().contains(outsider.getUsername()));
        assertFalse(answer.toString().contains(owner.getPassword()));
        assertEquals(4, users.count());
        assertEquals("function", providerRequests.getFirst().path("tool_choice").path("type").asText());
        assertEquals("query_application_data", providerRequests.getFirst().path("tool_choice").path("function").path("name").asText());
        provider.verify();
    }

    @Test
    void missingProviderConfigurationReturnsAnErrorWithoutAStaticAnswer() throws Exception {
        Object previous = ReflectionTestUtils.getField(assistant, "apiKey");
        try {
            ReflectionTestUtils.setField(assistant, "apiKey", "");
            mvc.perform(post("/api/ai/ask").header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(Map.of("question", "Summarize what is happening now"))))
                    .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.answer").doesNotExist());
            provider.verify();
        } finally {
            ReflectionTestUtils.setField(assistant, "apiKey", previous);
        }
    }

    @Test
    void individualAssignmentsRetainProjectAccessWithoutGrantingTeamOrOwnerPrivileges() {
        assertEquals(0, data(recipient, Map.of("resource", "projects")).path("total").asLong());
        transaction.executeWithoutResult(status -> tasks.saveAndFlush(new Task(UUID.randomUUID().toString(), "Individual",
                projects.findById(privateProject.getId()).orElseThrow(), recipient)));
        JsonNode visible = data(recipient, Map.of("resource", "projects"));
        assertEquals(1, visible.path("total").asLong());
        assertEquals(privateProject.getId(), visible.path("records").get(0).path("id").asLong());
        assertFalse(visible.path("records").get(0).path("canEditAndDelete").asBoolean());
        assertEquals(0, data(recipient, Map.of("resource", "teams")).path("total").asLong());
        assertEquals(1, data(recipient, Map.of("resource", "tasks")).path("total").asLong());
        assertFalse(data(recipient, Map.of("resource", "users")).toString().contains(outsider.getUsername()));
    }

    @Test
    void renamedMembershipProfilesAndNewOrDeletedActivitiesAreReadAgain() {
        String renamed = UUID.randomUUID().toString();
        String activityText = UUID.randomUUID().toString();
        transaction.executeWithoutResult(status -> {
            users.findById(member.getId()).orElseThrow().setUsername(renamed);
            teams.findById(team.getId()).orElseThrow().setName(renamed);
            notifications.saveAndFlush(new Notification(owner, activityText, "TASK_DELETED", task.getId(), "TASK", owner.getId(), owner.getUsername()));
            calendarActivities.saveAndFlush(new CalendarActivity(owner, event, CalendarActivity.Operation.DELETED));
        });
        assertTrue(data(owner, Map.of("resource", "memberships")).toString().contains(renamed));
        assertEquals(renamed, data(owner, Map.of("resource", "memberships", "userId", member.getId())).path("records").get(0).path("username").asText());
        assertEquals(renamed, data(owner, Map.of("resource", "teams")).path("records").get(0).path("name").asText());
        assertEquals(activityText, data(owner, Map.of("resource", "activities")).path("records").get(0).path("content").asText());
        assertEquals("DELETED", data(owner, Map.of("resource", "calendarActivities")).path("records").get(0).path("operation").asText());
        transaction.executeWithoutResult(status -> notifications.deleteAll());
        assertEquals(0, data(owner, Map.of("resource", "activities")).path("total").asLong());
    }

    @Test
    void statusAssignmentAndDateFiltersUseDatabaseStateRatherThanQuestionKeywords() {
        assertEquals(1, data(owner, Map.of("resource", "tasks", "status", "TODO", "userId", member.getId())).path("total").asLong());
        assertEquals(0, data(owner, Map.of("resource", "tasks", "status", "DONE")).path("total").asLong());
        transaction.executeWithoutResult(status -> tasks.findById(task.getId()).orElseThrow().setStatus(Task.TaskStatus.DONE));
        assertEquals(0, data(owner, Map.of("resource", "tasks", "status", "TODO")).path("total").asLong());
        assertEquals(1, data(owner, Map.of("resource", "tasks", "status", "DONE")).path("total").asLong());
        assertEquals(100, record(data(owner, Map.of("resource", "projects")), project.getId()).path("progress").asLong());
        assertEquals(1, data(owner, Map.of("resource", "calendarEvents", "dateField", "eventDate",
                "from", LocalDateTime.now().toString(), "to", LocalDateTime.now().plusDays(2).toString())).path("total").asLong());
    }

    @Test
    void compositionFailureDoesNotExposeTheDraftOrBypassFreshDataRetrieval() throws Exception {
        scriptProvider(List.of(Map.of("resource", "memberships")), true);
        mvc.perform(post("/api/ai/ask").header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("question", "Describe the people currently working together"))))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.answer").doesNotExist());
        provider.verify();
        assertTrue(providerRequests.stream().anyMatch(request -> !request.has("tools")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "null", "{}"})
    void invalidPresentationDecisionsNeverExposeAnUnprocessedDraft(String decision) throws Exception {
        Map<String, Object> tool = Map.of("id", "current-data", "type", "function", "function", Map.of(
                "name", "query_application_data", "arguments", write(Map.of("resource", "memberships"))));
        provider.expect(requestTo("https://provider.example.test/chat")).andRespond(withSuccess(
                write(Map.of("choices", List.of(Map.of("message", Map.of("tool_calls", List.of(tool)))))), MediaType.APPLICATION_JSON));
        provider.expect(requestTo("https://provider.example.test/chat")).andRespond(withSuccess(
                write(Map.of("choices", List.of(Map.of("message", Map.of("content", "The acceptedAt field is null."))))), MediaType.APPLICATION_JSON));
        provider.expect(requestTo("https://provider.example.test/chat")).andRespond(withSuccess(
                write(Map.of("choices", List.of(Map.of("message", Map.of("content", decision))))), MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/ai/ask").header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("question", "When did the team members join?"))))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.answer").doesNotExist());
        provider.verify();
    }

    @Test
    void unrequestedInternalTermsAreRevisedWithoutDroppingCurrentEvidence() throws Exception {
        scriptProvider(List.of(Map.of("resource", "memberships")), false,
                List.of("The acceptedAt field is null.", "The join dates have not been recorded."), false);
        mvc.perform(post("/api/ai/ask").header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("question", "When did the team members join?"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value("The join dates have not been recorded."));
        provider.verify();
        assertTrue(providerRequests.getLast().toString().contains("unrequestedTerms"));
    }

    @Test
    void repeatedInternalTermLeaksReturnAnErrorInsteadOfExposingTheAnswer() throws Exception {
        scriptProvider(List.of(Map.of("resource", "memberships")), false,
                Collections.nCopies(3, "The acceptedAt field is null."), false);
        mvc.perform(post("/api/ai/ask").header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("question", "When did the team members join?"))))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.answer").doesNotExist());
        provider.verify();
    }

    @Test
    void nullMarkersAreRevisedEvenWhenTheRetrievedResourceHasNoMissingFields() throws Exception {
        scriptProvider(List.of(Map.of("resource", "teams")), false,
                List.of("null", "Your team currently has two members."), false);
        mvc.perform(post("/api/ai/ask").header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("question", "How many people are in my team?"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value("Your team currently has two members."));
        provider.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Team ID", "User ID", "IDs"})
    void humanReadableIdentifierLabelsAreRevisedWhenNotRequested(String label) throws Exception {
        scriptProvider(List.of(Map.of("resource", "memberships")), false,
                List.of(label + ": " + team.getId(), "The join dates have not been recorded."), false);
        mvc.perform(post("/api/ai/ask").header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("question", "When did the team members join?"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value("The join dates have not been recorded."));
        provider.verify();
    }

    @Test
    void compositionCanFetchCurrentRowsWhenTheDraftContainsOnlyAggregateCounts() throws Exception {
        as(owner, () -> teamService.addMemberToTeam(team.getId(), recipient.getId()));
        String answer = String.join(", ", owner.getFirstName(), member.getFirstName(), recipient.getFirstName());
        scriptProvider(List.of(Map.of("resource", "teams")), false, List.of(answer), false, false,
                List.of(Map.of("resource", "memberships", "teamId", team.getId())));
        mvc.perform(post("/api/ai/ask").header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("question", "Who currently belongs to my team?"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value(answer));
        JsonNode support = mapper.readTree(providerRequests.getLast().path("messages").get(1).path("content").asText());
        assertEquals(3, support.path("currentEvidence").get(1).path("total").asLong());
        assertTrue(support.path("currentEvidence").get(1).toString().contains(recipient.getUsername()));
        provider.verify();
    }

    @Test
    void compositionDataLookupsRetainTheAuthenticatedUsersAuthorizationScope() throws Exception {
        scriptProvider(List.of(Map.of("resource", "teams")), false, List.of("That person is not in the accessible team information."),
                false, false, List.of(Map.of("resource", "users", "id", outsider.getId())));
        mvc.perform(post("/api/ai/ask").header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("question", "Can you find that person's team details?"))))
                .andExpect(status().isOk());
        JsonNode support = mapper.readTree(providerRequests.getLast().path("messages").get(1).path("content").asText());
        assertEquals(0, support.path("currentEvidence").get(1).path("total").asLong());
        assertFalse(support.toString().contains(outsider.getUsername()));
        provider.verify();
    }

    @Test
    void explicitlyRequestedTechnicalValuesArePreserved() throws Exception {
        scriptProvider(List.of(Map.of("resource", "memberships")), false,
                List.of("acceptedAt is null; the stored role is ROLE_USER."), true);
        mvc.perform(post("/api/ai/ask").header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("question", "Show the raw acceptedAt field and stored role code."))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value("acceptedAt is null; the stored role is ROLE_USER."));
        provider.verify();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void requestedJsonIsPreservedIndependentlyOfWhetherTechnicalFieldsWereRequested(boolean technical) throws Exception {
        String response = write(technical
                ? Map.of("members", List.of(Map.of("userId", member.getId(), "role", member.getRole().name())))
                : Map.of("members", List.of(member.getFirstName())));
        scriptProvider(List.of(Map.of("resource", "memberships")), false, List.of(response), technical, true);
        String question = technical ? "Return member IDs and raw stored roles as JSON." : "Return only the member names as JSON.";
        mvc.perform(post("/api/ai/ask").header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("question", question))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value(response));
        provider.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"acceptedAt", "BACKEND_API", "ID", "Fix userId mapping"})
    void entityNamesThatResembleInternalTermsArePreserved(String name) throws Exception {
        transaction.executeWithoutResult(status -> projects.findById(project.getId()).orElseThrow().setName(name));
        scriptProvider(List.of(Map.of("resource", "memberships"), Map.of("resource", "projects")), false,
                List.of(name), false);
        mvc.perform(post("/api/ai/ask").header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("question", "What is the name of project " + project.getId() + "?"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value(name));
        provider.verify();
    }

    @Test
    void requestedJsonCanBeRevisedAfterFreshRetrievalWithoutCombiningJsonModeWithTools() throws Exception {
        String response = write(Map.of("members", List.of(member.getFirstName())));
        scriptProvider(List.of(Map.of("resource", "memberships")), false,
                List.of("```json\n" + response + "\n```", response), false, true);
        mvc.perform(post("/api/ai/ask").header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("question", "Return the member names as JSON."))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value(response));
        provider.verify();
    }

    private void scriptProvider(List<Map<String, Object>> queries) {
        scriptProvider(queries, false);
    }

    private void scriptProvider(List<Map<String, Object>> queries, boolean compositionFails) {
        scriptProvider(queries, compositionFails, null, true);
    }

    private void scriptProvider(List<Map<String, Object>> queries, boolean compositionFails, List<String> renderedAnswers, boolean technicalDetailsRequested) {
        scriptProvider(queries, compositionFails, renderedAnswers, technicalDetailsRequested, renderedAnswers == null);
    }

    private void scriptProvider(List<Map<String, Object>> queries, boolean compositionFails, List<String> renderedAnswers,
                                boolean technicalDetailsRequested, boolean jsonOutputRequested) {
        scriptProvider(queries, compositionFails, renderedAnswers, technicalDetailsRequested, jsonOutputRequested, List.of());
    }

    private void scriptProvider(List<Map<String, Object>> queries, boolean compositionFails, List<String> renderedAnswers,
                                boolean technicalDetailsRequested, boolean jsonOutputRequested, List<Map<String, Object>> additionalQueries) {
        for (int index = 0; index < queries.size(); index++) {
            String callId = "call-" + index;
            Map<String, Object> tool = Map.of("id", callId, "type", "function", "function", Map.of(
                    "name", "query_application_data", "arguments", write(queries.get(index))));
            provider.expect(requestTo("https://provider.example.test/chat")).andExpect(method(HttpMethod.POST))
                    .andExpect(request -> providerRequests.add(mapper.readTree(((MockClientHttpRequest) request).getBodyAsString())))
                    .andRespond(withSuccess(write(Map.of("choices", List.of(Map.of("message", Map.of("tool_calls", List.of(tool)))))), MediaType.APPLICATION_JSON));
        }
        provider.expect(requestTo("https://provider.example.test/chat")).andRespond(request -> {
            JsonNode sent = mapper.readTree(((MockClientHttpRequest) request).getBodyAsString());
            providerRequests.add(sent);
            List<JsonNode> facts = new ArrayList<>();
            for (JsonNode message : sent.path("messages")) {
                if (message.path("role").asText().equals("tool")) facts.add(mapper.readTree(message.path("content").asText()));
            }
            return withSuccess(write(Map.of("choices", List.of(Map.of("message", Map.of("content", write(Map.of("retrieved", facts))))))), MediaType.APPLICATION_JSON).createResponse(request);
        });
        provider.expect(requestTo("https://provider.example.test/chat")).andRespond(request -> {
            JsonNode sent = mapper.readTree(((MockClientHttpRequest) request).getBodyAsString());
            providerRequests.add(sent);
            assertFalse(sent.has("tools"));
            assertEquals(2, sent.path("messages").size());
            assertEquals("user", sent.path("messages").get(1).path("role").asText());
            assertFalse(sent.toString().contains("currentEvidence"));
            assertFalse(sent.toString().contains("currentContext"));
            return withSuccess(write(Map.of("choices", List.of(Map.of("message", Map.of("content", write(Map.of(
                    "technicalDetailsRequested", technicalDetailsRequested, "jsonOutputRequested", jsonOutputRequested))))))), MediaType.APPLICATION_JSON).createResponse(request);
        });
        for (int index = 0; index < additionalQueries.size(); index++) {
            String callId = "composition-call-" + index;
            Map<String, Object> tool = Map.of("id", callId, "type", "function", "function", Map.of(
                    "name", "query_application_data", "arguments", write(additionalQueries.get(index))));
            provider.expect(requestTo("https://provider.example.test/chat"))
                    .andRespond(withSuccess(write(Map.of("choices", List.of(Map.of("message", Map.of("tool_calls", List.of(tool)))))), MediaType.APPLICATION_JSON));
        }
        for (int attempt = 0; attempt < (renderedAnswers == null ? 1 : renderedAnswers.size()); attempt++) {
            int currentAttempt = attempt;
            provider.expect(requestTo("https://provider.example.test/chat")).andRespond(request -> {
            JsonNode sent = mapper.readTree(((MockClientHttpRequest) request).getBodyAsString());
            providerRequests.add(sent);
            JsonNode presentation = sent.path("messages").get(sent.path("messages").size() - 1);
            assertEquals("system", presentation.path("role").asText());
            assertTrue(presentation.path("content").asText().contains("unavailable information must not describe fields"));
            if (jsonOutputRequested) {
                assertFalse(sent.has("tools"));
                assertEquals("json_object", sent.path("response_format").path("type").asText());
            } else {
                assertEquals(1, sent.path("tools").size());
                assertEquals("query_application_data", sent.path("tools").get(0).path("function").path("name").asText());
                assertEquals("auto", sent.path("tool_choice").asText());
                assertFalse(sent.has("response_format"));
            }
            List<JsonNode> userMessages = new ArrayList<>();
            for (JsonNode message : sent.path("messages")) {
                if (message.path("role").asText().equals("user")) userMessages.add(message);
            }
            assertEquals(2, userMessages.size());
            JsonNode input = mapper.readTree(userMessages.getFirst().path("content").asText());
            String question = userMessages.getLast().path("content").asText();
            assertFalse(question.isBlank());
            JsonNode retrieval = providerRequests.stream().filter(body -> body.has("tools")).reduce((first, last) -> last).orElseThrow();
            List<String> originalQuestions = new ArrayList<>();
            retrieval.path("messages").forEach(message -> {
                if (message.path("role").asText().equals("user")) originalQuestions.add(message.path("content").asText());
            });
            assertEquals(originalQuestions.getLast(), question);
            assertEquals(queries.size() + additionalQueries.size(), input.path("currentEvidence").size());
            assertTrue(input.path("currentContext").has("authenticatedUserId"));
            assertEquals(technicalDetailsRequested, input.path("technicalDetailsRequested").asBoolean());
            assertEquals(jsonOutputRequested, input.path("jsonOutputRequested").asBoolean());
            JsonNode initialEvidence = mapper.readTree(input.path("draft").asText()).path("retrieved");
            for (int index = 0; index < initialEvidence.size(); index++) {
                assertEquals(initialEvidence.get(index), input.path("currentEvidence").get(index));
            }
            if (compositionFails) return withServerError().createResponse(request);
            String answer = renderedAnswers == null ? input.path("draft").asText() : renderedAnswers.get(currentAttempt);
            return withSuccess(write(Map.of("choices", List.of(Map.of("message", Map.of("content", answer))))), MediaType.APPLICATION_JSON).createResponse(request);
            });
        }
    }

    private JsonNode ask(User user, String question, Long conversationId) throws Exception {
        Map<String, Object> request = new HashMap<>(Map.of("question", question + " Return the authorized underlying records as JSON for verification."));
        if (conversationId != null) request.put("conversationId", conversationId);
        String response = mvc.perform(post("/api/ai/ask").header("Authorization", bearer(user)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(mapper.readTree(response).path("answer").asText());
    }

    private JsonNode data(User user, Map<String, Object> arguments) {
        return mapper.valueToTree(as(user, () -> context.queryData(arguments)));
    }

    private <T> T as(User user, Supplier<T> action) {
        var previous = SecurityContextHolder.getContext();
        User current = users.findById(user.getId()).orElseThrow();
        var authenticationContext = SecurityContextHolder.createEmptyContext();
        authenticationContext.setAuthentication(new UsernamePasswordAuthenticationToken(current.getUsername(), null,
                List.of(new SimpleGrantedAuthority(current.getRole().name()))));
        SecurityContextHolder.setContext(authenticationContext);
        try { return action.get(); }
        finally { SecurityContextHolder.setContext(previous); }
    }

    private User user() {
        String identifier = UUID.randomUUID().toString();
        return users.saveAndFlush(new User(identifier, identifier + "@example.test", "private-" + identifier, identifier, "Test", User.Role.ROLE_USER));
    }

    private CalendarEvent calendarEvent(User creator, Long projectId) {
        CalendarEvent calendar = new CalendarEvent();
        calendar.setTitle(UUID.randomUUID().toString());
        calendar.setType("meeting");
        calendar.setCreator(creator);
        calendar.setProjectId(projectId);
        calendar.setEventDate(LocalDateTime.now().plusDays(1));
        calendar.setEndDate(LocalDateTime.now().plusDays(1).plusHours(1));
        return events.saveAndFlush(calendar);
    }

    private JsonNode record(JsonNode page, Long id) {
        for (JsonNode row : page.path("records")) if (row.path("id").asLong() == id) return row;
        fail("Record not present: " + id + " in " + page);
        return null;
    }

    private String bearer(User user) { return "Bearer " + jwt.generateToken(user.getUsername()); }

    private String write(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private String html(Part part) throws Exception {
        if (part.isMimeType("text/html")) return (String) part.getContent();
        if (part.getContent() instanceof Multipart multipart) {
            for (int index = 0; index < multipart.getCount(); index++) {
                String found = html(multipart.getBodyPart(index));
                if (!found.isEmpty()) return found;
            }
        }
        return "";
    }
}

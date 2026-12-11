package com.example.project_management_app.repository;

import com.example.project_management_app.service.AccountService;
import com.example.project_management_app.service.UserService;
import com.example.project_management_app.service.ChatService;
import com.example.project_management_app.service.NotificationService;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import static org.mockito.Mockito.when;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.example.project_management_app.entity.*;
import jakarta.persistence.EntityManager;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest(showSql = false, properties = {
        "spring.config.location=optional:classpath:/repository-derivation.properties",
        "spring.datasource.url=jdbc:h2:mem:repository-derivation;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = RepositoryQueryDerivationTest.JpaConfiguration.class)
@Import({UserService.class, ChatService.class, NotificationService.class})
class RepositoryQueryDerivationTest {

    @Configuration
    @EntityScan(basePackageClasses = User.class)
    @EnableJpaRepositories(basePackageClasses = UserRepository.class)
    static class JpaConfiguration {}

    @Autowired private EntityManager entityManager;
    @Autowired private CalendarEventRepository events;
    @Autowired private MessageRepository messages;
    @Autowired private NotificationRepository notifications;
    @Autowired private ProjectRepository projects;
    @Autowired private TaskRepository tasks;
    @Autowired private TeamRepository teams;
    @Autowired private UserRepository users;
    @Autowired private PasswordResetTokenRepository tokens;
    @Autowired private AIConversationRepository conversations;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private UserService userService;
    @Autowired private ChatService chatService;
    @Autowired private NotificationService notificationService;
    @MockBean private AccountService accountService;
    @MockBean private com.example.project_management_app.service.PresenceService presenceService;
    @MockBean private com.example.project_management_app.service.EmailService emailService;
    @MockBean private SimpMessagingTemplate messagingTemplate;

    private User alice;
    private User bob;
    private User carol;
    private final LocalDateTime start = LocalDateTime.of(2026, 11, 19, 10, 0);
    private final LocalDateTime end = start.plusHours(2);

    @BeforeEach
    void createUsers() {
        alice = users.save(new User("alice", "alice@example.test", "password", "Alice", "A", User.Role.ROLE_USER));
        bob = users.save(new User("bob", "bob@example.test", "password", "Bob", "B", User.Role.ROLE_USER));
        carol = users.save(new User("carol", "carol@example.test", "password", "Carol", "C", User.Role.ROLE_USER));
        when(accountService.getCurrentUser()).thenReturn(alice);
    }

    @Test
    void calendarRangeKeepsInclusiveEndpointsCreatorScopeAndOriginalSpanningRule() {
        CalendarEvent lower = event(alice, "task", 11L, start, null);
        CalendarEvent upper = event(alice, "task", 11L, end, null);
        CalendarEvent startsInside = event(alice, "meeting", 11L, start.plusMinutes(20), end.plusDays(1));
        CalendarEvent endsInside = event(alice, "task", 11L, start.minusDays(1), end.minusMinutes(20));
        CalendarEvent both = event(alice, "task", 11L, start.plusMinutes(30), end.minusMinutes(30));
        CalendarEvent nullStart = event(alice, "task", 11L, null, end);
        event(alice, "task", 11L, start.minusDays(1), end.plusDays(1));
        event(alice, "task", 11L, end.plusDays(1), null);
        event(bob, "task", 11L, start, end);
        event(null, "task", 11L, start, end);
        entityManager.flush();

        List<CalendarEvent> actual = range(alice.getId(), start, end);
        assertThat(actual).extracting(CalendarEvent::getId).containsExactlyInAnyOrder(
                lower.getId(), upper.getId(), startsInside.getId(), endsInside.getId(), both.getId(), nullStart.getId());
        List<CalendarEvent> original = entityManager.createQuery(
                        "SELECT e FROM CalendarEvent e WHERE (e.eventDate BETWEEN :start AND :end " +
                                "OR e.endDate BETWEEN :start AND :end) AND e.creator.id = :user", CalendarEvent.class)
                .setParameter("start", start).setParameter("end", end).setParameter("user", alice.getId()).getResultList();
        assertThat(actual).containsExactlyInAnyOrderElementsOf(original);
        assertThat(range(null, start, end)).isEmpty();
        assertThat(range(alice.getId(), end, start)).isEmpty();
        assertThat(range(alice.getId(), null, end)).isEmpty();
        assertThat(range(alice.getId(), start, null)).isEmpty();
    }

    @Test
    void calendarCreatorTypeAndProjectFiltersUseActualFieldsAndBothProjectArguments() {
        CalendarEvent wanted = event(alice, "meeting", 11L, start, end);
        CalendarEvent differentType = event(alice, "task", 11L, start, end);
        CalendarEvent differentProject = event(alice, "meeting", 12L, start, end);
        event(bob, "meeting", 11L, start, end);
        event(null, "meeting", null, start, end);

        assertThat(events.findByCreator_IdAndCreatorIsNotNull(alice.getId()))
                .containsExactlyInAnyOrder(wanted, differentType, differentProject);
        assertThat(events.findByCreator_IdAndCreatorIsNotNullAndTypeAndTypeIsNotNull(alice.getId(), "meeting"))
                .containsExactlyInAnyOrder(wanted, differentProject);
        assertThat(events.findByProjectIdAndProjectIdIsNotNullAndCreator_IdAndCreatorIsNotNull(11L, alice.getId()))
                .containsExactlyInAnyOrder(wanted, differentType);
        assertThat(events.findByCreator_IdAndCreatorIsNotNull(null)).isEmpty();
        assertThat(events.findByCreator_IdAndCreatorIsNotNullAndTypeAndTypeIsNotNull(alice.getId(), null)).isEmpty();
        assertThat(events.findByProjectIdAndProjectIdIsNotNullAndCreator_IdAndCreatorIsNotNull(null, alice.getId())).isEmpty();
        assertThat(events.findByProjectIdAndProjectIdIsNotNullAndCreator_IdAndCreatorIsNotNull(11L, null)).isEmpty();
    }

    @Test
    void upcomingCalendarEventsIncludeTheCutoffAndSortAscending() {
        CalendarEvent late = event(alice, "task", 11L, end, null);
        CalendarEvent cutoff = event(alice, "task", 11L, start, null);
        CalendarEvent middle = event(alice, "task", 11L, start.plusMinutes(20), null);
        event(alice, "task", 11L, start.minusSeconds(1), null);
        event(alice, "task", 11L, null, end);
        event(bob, "task", 11L, start, null);
        assertThat(events.findByCreator_IdAndCreatorIsNotNullAndEventDateGreaterThanEqualOrderByEventDateAsc(alice.getId(), start))
                .containsExactly(cutoff, middle, late);
    }

    @Test
    void conversationsKeepBothDirectionsOrderingAndSelfConversationWithoutDuplicates() {
        Message late = message(alice, bob, end, false);
        Message early = message(bob, alice, start, true);
        message(alice, carol, start.minusDays(1), false);
        message(carol, bob, start, false);
        Message self = message(alice, alice, start.plusMinutes(10), false);

        assertThat(messages.findBySender_IdAndReceiver_IdOrSender_IdAndReceiver_IdOrderByTimestampAsc(
                alice.getId(), bob.getId(), bob.getId(), alice.getId())).containsExactly(early, late);
        assertThat(messages.findBySender_IdAndReceiver_IdOrSender_IdAndReceiver_IdOrderByTimestampAsc(
                alice.getId(), alice.getId(), alice.getId(), alice.getId())).containsExactly(self);
        assertThat(messages.findBySender_IdAndReceiver_IdOrSender_IdAndReceiver_IdOrderByTimestampAsc(
                null, bob.getId(), bob.getId(), null)).isEmpty();
    }

    @Test
    void unreadMessageCountsRetainBoxedLongAndReceiverSenderScope() {
        message(alice, bob, start, false);
        message(alice, bob, end, true);
        message(carol, bob, start, false);
        message(bob, alice, start, false);
        assertThat(messages.countByReceiver_IdAndReadFalse(bob.getId())).isEqualTo(2L);
        assertThat(messages.countByReceiver_IdAndSender_IdAndReadFalse(bob.getId(), alice.getId())).isEqualTo(1L);
        assertThat(messages.countByReceiver_IdAndReadFalse(null)).isZero();
        assertThat(messages.countByReceiver_IdAndSender_IdAndReadFalse(bob.getId(), null)).isZero();
    }

    @Test
    void bulkMessageReadUpdateKeepsManagedStateAndOnlyUpdatesTheRequestedConversation() {
        Message matching = message(alice, bob, start, false);
        Message other = message(carol, bob, start, false);
        chatService.markMessagesAsRead(bob.getId(), alice.getId());
        assertThat(matching.isRead()).isFalse();
        entityManager.clear();
        assertThat(messages.findById(matching.getId()).orElseThrow().isRead()).isTrue();
        assertThat(messages.findById(other.getId()).orElseThrow().isRead()).isFalse();
    }

    @Test
    void notificationQueriesKeepUnreadCountsAndExistingDateOrdering() {
        Notification early = notification(alice, start, false);
        Notification late = notification(alice, end, true);
        notification(bob, end, false);
        assertThat(notifications.countByUserAndReadFalse(alice)).isEqualTo(1L);
        assertThat(notifications.findByUserOrderByCreatedAtDesc(alice)).containsExactly(late, early);
        assertThat(notifications.findByUserAndReadFalseOrderByCreatedAtDesc(alice)).containsExactly(early);
        assertThat(notifications.countByUserAndReadFalse(null)).isZero();
    }

    @Test
    void bulkNotificationUpdatesRemainOwnerScopedAndDoNotSynchronizeManagedEntities() {
        Notification matching = notification(alice, start, false);
        Notification other = notification(bob, start, false);
        when(accountService.getCurrentUser()).thenReturn(bob);
        notificationService.markAsRead(matching.getId());
        when(accountService.getCurrentUser()).thenReturn(alice);
        assertThat(notifications.countByUserAndReadFalse(alice)).isEqualTo(1L);
        notificationService.markAllAsRead();
        assertThat(matching.isRead()).isFalse();
        entityManager.clear();
        assertThat(notifications.findById(matching.getId()).orElseThrow().isRead()).isTrue();
        assertThat(notifications.findById(other.getId()).orElseThrow().isRead()).isFalse();
    }

    @Test
    void singleNotificationUpdateRequiresBothOwnerAndIdentifier() {
        Notification matching = notification(alice, start, false);
        Notification sameOwner = notification(alice, start, false);
        Notification otherOwner = notification(bob, start, false);
        notificationService.markAsRead(matching.getId());
        assertThat(matching.isRead()).isFalse();
        entityManager.clear();
        assertThat(notifications.findById(matching.getId()).orElseThrow().isRead()).isTrue();
        assertThat(notifications.findById(sameOwner.getId()).orElseThrow().isRead()).isFalse();
        assertThat(notifications.findById(otherOwner.getId()).orElseThrow().isRead()).isFalse();
    }

    @Test
    void nullMutationArgumentsDoNotBroadenMessageOrNotificationScope() {
        Message message = message(alice, bob, start, false);
        Notification notification = notification(alice, start, false);
        chatService.markMessagesAsRead(null, alice.getId());
        chatService.markMessagesAsRead(bob.getId(), null);
        notificationService.markAsRead(null);
        when(accountService.getCurrentUser()).thenThrow(new org.springframework.security.access.AccessDeniedException("Unauthenticated"));
        assertThatThrownBy(notificationService::markAllAsRead)
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThatThrownBy(notificationService::deleteAllNotifications)
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        entityManager.clear();
        assertThat(messages.findById(message.getId()).orElseThrow().isRead()).isFalse();
        assertThat(notifications.findById(notification.getId()).orElseThrow().isRead()).isFalse();
    }

    @Test
    void bulkNotificationDeletesRetainTheirPersistenceContextAndReadScope() {
        Notification read = notification(alice, start, true);
        Notification unread = notification(alice, start, false);
        Notification other = notification(bob, start, true);
        notificationService.deleteReadNotifications();
        assertThat(entityManager.contains(read)).isTrue();
        assertThat(notifications.findByUserOrderByCreatedAtDesc(alice)).containsExactly(unread);
        notificationService.deleteAllNotifications();
        assertThat(entityManager.contains(unread)).isTrue();
        entityManager.clear();
        assertThat(notifications.findAll()).extracting(Notification::getId).containsExactly(other.getId());
    }

    @Test
    void taskQueriesKeepBothFetchedRelationshipsAndNullEqualitySemantics() {
        Team team = team(alice, List.of(alice));
        Project project = project(alice, team);
        Task assigned = task(project, alice);
        Task unassigned = task(project, null);
        Task orphan = task(null, alice);
        entityManager.flush();
        entityManager.clear();

        List<Task> assignedTasks = tasks.findByAssignedUserAndAssignedUserIsNotNull(alice);
        assertThat(assignedTasks).extracting(Task::getId).containsExactlyInAnyOrder(assigned.getId(), orphan.getId());
        assertFetchedTasks(assignedTasks);
        entityManager.clear();
        List<Task> projectTasks = tasks.findByProjectAndProjectIsNotNull(project);
        assertThat(projectTasks).extracting(Task::getId).containsExactlyInAnyOrder(assigned.getId(), unassigned.getId());
        assertFetchedTasks(projectTasks);
        entityManager.clear();
        List<Task> teamTasks = tasks.findByProject_TeamIn(List.of(team));
        assertThat(teamTasks).extracting(Task::getId).containsExactlyInAnyOrder(assigned.getId(), unassigned.getId());
        assertFetchedTasks(teamTasks);
        assertThat(tasks.findByProject_TeamIn(List.of())).isEmpty();
        assertThat(tasks.findByAssignedUserAndAssignedUserIsNotNull(null)).isEmpty();
        assertThat(tasks.findByProjectAndProjectIsNotNull(null)).isEmpty();
        entityManager.clear();
        assertThat(tasks.findAll()).hasSize(3);
        assertFetchedTasks(tasks.findAll());
    }

    @Test
    void projectQueriesKeepCreatorFetchAndNullRelationsInFindAll() {
        Team team = team(alice, List.of(alice));
        Project owned = project(alice, team);
        Project other = project(bob, null);
        Project orphan = project(null, null);
        entityManager.flush();
        entityManager.clear();
        List<Project> ownedProjects = projects.findByCreatedByAndCreatedByIsNotNull(alice);
        assertThat(ownedProjects).extracting(Project::getId).containsExactly(owned.getId());
        assertThat(Hibernate.isInitialized(ownedProjects.get(0).getCreatedBy())).isTrue();
        entityManager.clear();
        List<Project> teamProjects = projects.findByTeamAndTeamIsNotNull(team);
        assertThat(teamProjects).extracting(Project::getId).containsExactly(owned.getId());
        assertThat(Hibernate.isInitialized(teamProjects.get(0).getCreatedBy())).isTrue();
        assertThat(projects.findByCreatedByAndCreatedByIsNotNull(null)).isEmpty();
        assertThat(projects.findByTeamAndTeamIsNotNull(null)).isEmpty();
        entityManager.clear();
        List<Project> all = projects.findAll();
        assertThat(all).extracting(Project::getId).containsExactlyInAnyOrder(owned.getId(), other.getId(), orphan.getId());
        assertThat(all).allSatisfy(p -> assertThat(Hibernate.isInitialized(p.getCreatedBy())).isTrue());
    }

    @Test
    void assignedProjectFetchInitializesAllTasksForProjectProgress() {
        Project project = project(alice, null);
        Task matching = task(project, alice);
        task(project, bob);
        task(project, alice);
        entityManager.flush();
        entityManager.clear();
        List<Project> found = userService.findProjectsWithAssignedTasks(alice);
        assertThat(found).hasSize(1);
        assertThat(Hibernate.isInitialized(found.get(0).getTasks())).isTrue();
        assertThat(found.get(0).getTasks()).hasSize(3);
        assertThat(found.get(0).getTasks()).extracting(Task::getId).contains(matching.getId());
        assertThat(userService.findProjectsWithAssignedTasks(null)).isEmpty();
    }

    @Test
    void teamQueriesUseMembersAndCreatorWhileRetainingDistinctUserProjection() {
        Team wanted = team(alice, List.of(alice, bob, alice));
        team(bob, List.of(carol));
        team(null, List.of());
        entityManager.flush();
        entityManager.clear();
        List<Team> original = entityManager.createQuery(
                        "SELECT t FROM Team t JOIN t.members m WHERE m.id = :id", Team.class)
                .setParameter("id", alice.getId()).getResultList();
        assertThat(teams.findByMembers_IdAndMembers_IdIsNotNull(alice.getId())).containsExactlyElementsOf(original);
        assertThat(teams.findByCreatedBy_IdAndCreatedByIsNotNull(alice.getId()))
                .extracting(Team::getId).containsExactly(wanted.getId());
        assertThat(userService.getTeamMembers(wanted.getId())).extracting(User::getId)
                .containsExactlyInAnyOrder(alice.getId(), bob.getId());
        assertThat(teams.findByMembers_IdAndMembers_IdIsNotNull(null)).isEmpty();
        assertThat(teams.findByCreatedBy_IdAndCreatedByIsNotNull(null)).isEmpty();
        assertThat(userService.getTeamMembers(-1L)).isEmpty();
        assertThat(userService.getTeamMembers(null)).isEmpty();
    }

    @Test
    void userQueriesAndBulkUpdatesRetainAvatarGuardAndLifecycleBehavior() {
        alice.setProfilePictureFileName("   ");
        bob.setProfilePictureFileName("manual.png");
        entityManager.flush();
        entityManager.refresh(alice);
        LocalDateTime updated = alice.getUpdatedAt();
        userService.updateLastActivity(alice.getId(), start);
        entityManager.refresh(alice);
        assertThat(alice.getLastActivity()).isEqualTo(start);
        assertThat(alice.getUpdatedAt()).isEqualTo(updated);
        assertThat(userService.updateOAuthProfilePictureUrl(alice.getId(), "https://example.test/avatar.png")).isEqualTo(1);
        assertThat(entityManager.contains(alice)).isFalse();
        assertThat(userService.updateOAuthProfilePictureUrl(bob.getId(), "https://example.test/avatar.png")).isZero();
        assertThat(users.findById(bob.getId()).orElseThrow().getProfilePictureUrl()).isNull();
        assertThat(users.findByUsernameContainingIgnoreCase("ALI")).extracting(User::getId).containsExactly(alice.getId());
        assertThat(users.existsByEmail("alice@example.test")).isTrue();
    }

    @Test
    void avatarUpdateChecksTheDatabaseWhenTheManagedUserIsStale() {
        entityManager.flush();
        entityManager.createQuery("UPDATE User u SET u.profilePictureFileName = :name WHERE u.id = :id")
                .setParameter("name", "manual.png").setParameter("id", alice.getId()).executeUpdate();
        assertThat(alice.getProfilePictureFileName()).isNull();
        assertThat(userService.updateOAuthProfilePictureUrl(alice.getId(), "https://example.test/provider.png")).isZero();
        assertThat(entityManager.contains(alice)).isFalse();
        User reloaded = users.findById(alice.getId()).orElseThrow();
        assertThat(reloaded.getProfilePictureFileName()).isEqualTo("manual.png");
        assertThat(reloaded.getProfilePictureUrl()).isNull();
    }

    @Test
    void avatarUpdateFlushesPendingManualUploadsBeforeCheckingTheGuard() {
        alice.setProfilePictureFileName("pending-upload.png");
        alice.setFirstName("Updated name");
        assertThat(userService.updateOAuthProfilePictureUrl(alice.getId(), "https://example.test/provider.png")).isZero();
        assertThat(entityManager.contains(alice)).isFalse();
        User reloaded = users.findById(alice.getId()).orElseThrow();
        assertThat(reloaded.getProfilePictureFileName()).isEqualTo("pending-upload.png");
        assertThat(reloaded.getFirstName()).isEqualTo("Updated name");
        assertThat(reloaded.getProfilePictureUrl()).isNull();
    }

    @Test
    void userBulkOperationsStartTransactionsWithoutATransactionalService() {
        TransactionTemplate withoutTransaction = new TransactionTemplate(transactionManager);
        withoutTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
        withoutTransaction.executeWithoutResult(status -> {
            userService.updateLastActivity(-1L, start);
            assertThat(userService.updateOAuthProfilePictureUrl(-1L, "https://example.test/provider.png")).isZero();
        });
    }

    @Test
    void passwordTokensKeepTokenLookupAndUserScopedDerivedDeletion() {
        PasswordResetToken first = tokens.save(new PasswordResetToken("alice-one", alice));
        tokens.save(new PasswordResetToken("alice-two", alice));
        PasswordResetToken other = tokens.save(new PasswordResetToken("bob-one", bob));
        assertThat(tokens.findByToken("alice-one")).contains(first);
        tokens.deleteByUser(alice);
        entityManager.flush();
        assertThat(tokens.findAll()).extracting(PasswordResetToken::getId).containsExactly(other.getId());
    }

    @Test
    void aiConversationsKeepOwnerScopeAndDescendingIdentifierTieBreaks() {
        AIConversation first = conversations.save(new AIConversation(alice, "First"));
        AIConversation second = conversations.save(new AIConversation(alice, "Second"));
        AIConversation other = conversations.save(new AIConversation(bob, "Other"));
        entityManager.flush();
        entityManager.createQuery("UPDATE AIConversation c SET c.createdAt = :time")
                .setParameter("time", start).executeUpdate();
        entityManager.clear();
        assertThat(conversations.findByUserIdOrderByCreatedAtDescIdDesc(alice.getId()))
                .extracting(AIConversation::getId).containsExactly(second.getId(), first.getId());
        assertThat(conversations.findByIdAndUserId(other.getId(), alice.getId())).isEmpty();
        assertThat(conversations.findByIdAndUserId(first.getId(), alice.getId())).isPresent();
    }

    private List<CalendarEvent> range(Long creatorId, LocalDateTime from, LocalDateTime to) {
        return events.findByCreator_IdAndCreatorIsNotNullAndEventDateBetweenOrCreator_IdAndCreatorIsNotNullAndEndDateBetween(
                creatorId, from, to, creatorId, from, to);
    }

    @Test
    void teamProjectMembershipQueryUsesPersistedMembersWithoutDuplicatesOrTruncatedTaskCollections() {
        Team sharedTeam = team(alice, List.of(alice, bob));
        Project sharedProject = project(alice, sharedTeam);
        Task completed = task(sharedProject, alice);
        completed.setStatus(Task.TaskStatus.DONE);
        task(sharedProject, bob);
        project(alice, null);
        Team creatorOnlyTeam = team(alice, List.of());
        Project creatorOnlyProject = project(bob, creatorOnlyTeam);
        project(bob, team(bob, List.of(bob)));
        entityManager.flush();
        entityManager.clear();

        List<Project> visible = projects.findByTeamMembership(alice.getId());
        assertThat(visible).extracting(Project::getId)
                .containsExactlyInAnyOrder(sharedProject.getId(), creatorOnlyProject.getId());
        Project loaded = visible.stream().filter(p -> p.getId().equals(sharedProject.getId())).findFirst().orElseThrow();
        assertThat(Hibernate.isInitialized(loaded.getTasks())).isTrue();
        assertThat(loaded.getTotalTasks()).isEqualTo(2);
        assertThat(loaded.getProgress()).isEqualTo(50);
        assertThat(projects.findByTeamMembership(null)).isEmpty();

        teams.findWithMembersByIdAndIdIsNotNull(sharedTeam.getId()).orElseThrow().getMembers()
                .removeIf(user -> user.getId().equals(bob.getId()));
        entityManager.flush();
        entityManager.clear();
        assertThat(projects.findByTeamMembership(bob.getId())).extracting(Project::getId)
                .doesNotContain(sharedProject.getId());
    }

    private CalendarEvent event(User creator, String type, Long projectId, LocalDateTime from, LocalDateTime to) {
        CalendarEvent event = new CalendarEvent();
        event.setTitle("Event");
        event.setType(type);
        event.setCreator(creator);
        event.setProjectId(projectId);
        event.setEventDate(from);
        event.setEndDate(to);
        return events.save(event);
    }

    private Message message(User sender, User receiver, LocalDateTime time, boolean read) {
        Message message = new Message("Message", sender, receiver, Message.MessageType.CHAT);
        messages.save(message);
        message.setTimestamp(time);
        message.setRead(read);
        return message;
    }

    private Notification notification(User owner, LocalDateTime time, boolean read) {
        Notification notification = new Notification(owner, "Content", "TEST", null, null, null, null);
        notifications.save(notification);
        notification.setCreatedAt(time);
        notification.setRead(read);
        return notification;
    }

    private Team team(User creator, List<User> members) {
        Team team = new Team("Team", "Description", creator);
        team.setMembers(new ArrayList<>(members));
        return teams.save(team);
    }

    private Project project(User creator, Team team) {
        return projects.save(new Project("Project", "Description", creator, team));
    }

    private Task task(Project project, User assignee) {
        return tasks.save(new Task("Task", "Description", project, assignee));
    }

    private void assertFetchedTasks(List<Task> result) {
        assertThat(result).allSatisfy(t -> {
            assertThat(Hibernate.isInitialized(t.getProject())).isTrue();
            assertThat(Hibernate.isInitialized(t.getAssignedUser())).isTrue();
        });
    }
}

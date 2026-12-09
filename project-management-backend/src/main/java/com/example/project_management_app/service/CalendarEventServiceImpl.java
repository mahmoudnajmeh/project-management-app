package com.example.project_management_app.service;

import com.example.project_management_app.dto.CalendarEventDto;
import com.example.project_management_app.entity.CalendarEvent;
import com.example.project_management_app.entity.CalendarActivity;
import com.example.project_management_app.entity.Project;
import com.example.project_management_app.entity.Team;
import com.example.project_management_app.entity.User;
import com.example.project_management_app.repository.CalendarEventRepository;
import com.example.project_management_app.repository.CalendarActivityRepository;
import com.example.project_management_app.repository.ProjectRepository;
import com.example.project_management_app.repository.TeamRepository;
import com.example.project_management_app.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Persists calendar events, restricts updates and deletions to their creators,
 * and notifies team members about event changes.
 */
@Service
@Transactional
public class CalendarEventServiceImpl implements CalendarEventService {

    @Autowired
    private CalendarEventRepository calendarEventRepository;

    @Autowired
    private CalendarActivityRepository calendarActivityRepository;

    @Autowired
    private ProjectRepository projectRepository;

    @Autowired
    private TeamRepository teamRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private AccountService accountService;

    @Autowired
    private UserService userService;

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private ProjectAssigneeService projectAssigneeService;

    @Override
    public CalendarEvent createEvent(CalendarEventDto eventDto) {
        User currentUser = accountService.getCurrentUser();
        validateReferences(eventDto.getProjectId(), eventDto.getAssignedUserId(), currentUser);

        CalendarEvent event = new CalendarEvent();
        event.setTitle(eventDto.getTitle());
        event.setDescription(eventDto.getDescription());
        event.setType(eventDto.getType());
        event.setPriority(eventDto.getPriority());
        event.setStatus(eventDto.getStatus());
        event.setAllDay(eventDto.getAllDay() != null ? eventDto.getAllDay() : false);
        event.setColor(eventDto.getColor());
        event.setProjectId(eventDto.getProjectId());
        event.setAssignedUserId(eventDto.getAssignedUserId());
        event.setCreator(currentUser);

        if (eventDto.getEventDate() != null && !eventDto.getEventDate().isEmpty()) {
            event.setEventDate(LocalDateTime.parse(eventDto.getEventDate()));
        }

        if (eventDto.getEndDate() != null && !eventDto.getEndDate().isEmpty()) {
            event.setEndDate(LocalDateTime.parse(eventDto.getEndDate()));
        }

        if (event.getColor() == null) {
            event.setColor(getEventColor(event.getType(), event.getPriority()));
        }

        CalendarEvent savedEvent = calendarEventRepository.save(event);
        recordActivity(currentUser, savedEvent, CalendarActivity.Operation.CREATED);

        List<User> teamMembers = userService.getUsersInSameTeam(currentUser);

        String notificationContent = currentUser.getFirstName() + " created calendar event: " + event.getTitle();
        notificationService.createCalendarNotificationForUsers(
                teamMembers,
                notificationContent,
                "CALENDAR_EVENT_CREATED",
                savedEvent.getId(),
                currentUser.getId(),
                currentUser.getFirstName() + " " + currentUser.getLastName(),
                savedEvent.getType(),
                savedEvent.getTitle()
        );

        return savedEvent;
    }

    @Override
    public CalendarEvent updateEvent(Long id, CalendarEventDto eventDto) {
        CalendarEvent event = getEventById(id);
        User currentUser = accountService.getCurrentUser();

        if (!isCreator(event, currentUser)) {
            throw new AccessDeniedException("Only the event creator can update this event");
        }

        validateReferences(eventDto.getProjectId() != null ? eventDto.getProjectId() : event.getProjectId(),
                eventDto.getAssignedUserId() != null ? eventDto.getAssignedUserId() : event.getAssignedUserId(), currentUser);

        if (eventDto.getTitle() != null) {
            event.setTitle(eventDto.getTitle());
        }
        if (eventDto.getDescription() != null) {
            event.setDescription(eventDto.getDescription());
        }
        if (eventDto.getType() != null) {
            event.setType(eventDto.getType());
        }
        if (eventDto.getPriority() != null) {
            event.setPriority(eventDto.getPriority());
        }
        if (eventDto.getStatus() != null) {
            event.setStatus(eventDto.getStatus());
        }
        if (eventDto.getEventDate() != null && !eventDto.getEventDate().isEmpty()) {
            event.setEventDate(LocalDateTime.parse(eventDto.getEventDate()));
        }
        if (eventDto.getEndDate() != null && !eventDto.getEndDate().isEmpty()) {
            event.setEndDate(LocalDateTime.parse(eventDto.getEndDate()));
        }
        if (eventDto.getAllDay() != null) {
            event.setAllDay(eventDto.getAllDay());
        }
        if (eventDto.getColor() != null) {
            event.setColor(eventDto.getColor());
        }
        if (eventDto.getProjectId() != null) {
            event.setProjectId(eventDto.getProjectId());
        }
        if (eventDto.getAssignedUserId() != null) {
            event.setAssignedUserId(eventDto.getAssignedUserId());
        }

        CalendarEvent updatedEvent = calendarEventRepository.save(event);
        recordActivity(currentUser, updatedEvent, CalendarActivity.Operation.UPDATED);

        List<User> teamMembers = userService.getUsersInSameTeam(currentUser);

        String notificationContent = currentUser.getFirstName() + " updated calendar event: " + event.getTitle();
        notificationService.createCalendarNotificationForUsers(
                teamMembers,
                notificationContent,
                "CALENDAR_EVENT_UPDATED",
                event.getId(),
                currentUser.getId(),
                currentUser.getFirstName() + " " + currentUser.getLastName(),
                updatedEvent.getType(),
                updatedEvent.getTitle()
        );

        return updatedEvent;
    }

    @Override
    public void deleteEvent(Long id) {
        CalendarEvent event = getEventById(id);
        User currentUser = accountService.getCurrentUser();

        if (!isCreator(event, currentUser)) {
            throw new AccessDeniedException("Only the event creator can delete this event");
        }

        List<User> teamMembers = userService.getUsersInSameTeam(currentUser);

        String notificationContent = currentUser.getFirstName() + " deleted calendar event: " + event.getTitle();
        recordActivity(currentUser, event, CalendarActivity.Operation.DELETED);
        notificationService.createCalendarNotificationForUsers(
                teamMembers,
                notificationContent,
                "CALENDAR_EVENT_DELETED",
                event.getId(),
                currentUser.getId(),
                currentUser.getFirstName() + " " + currentUser.getLastName(),
                event.getType(),
                event.getTitle()
        );

        calendarEventRepository.deleteById(id);
    }

    private void recordActivity(User actor, CalendarEvent event, CalendarActivity.Operation operation) {
        if ("meeting".equals(event.getType()) || "custom".equals(event.getType())) {
            calendarActivityRepository.save(new CalendarActivity(actor, event, operation));
        }
    }

    @Override
    public CalendarEvent getEventById(Long id) {
        CalendarEvent event = calendarEventRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Calendar event not found with id: " + id));

        if (!isCreator(event, accountService.getCurrentUser())) {
            if (event.getProjectId() == null) {
                throw new AccessDeniedException("Calendar event access denied");
            }
            projectAssigneeService.getEligibleUsers(event.getProjectId());
        }

        if (event.getCreator() != null) {
            event.getCreator().getFirstName();
            event.getCreator().getLastName();
            event.getCreator().getProfilePictureFileName();
        }

        return event;
    }

    @Override
    public List<CalendarEvent> getAllEvents() {
        return getUserEvents();
    }

    @Override
    public List<CalendarEvent> getUserEvents() {
        User currentUser = accountService.getCurrentUser();
        List<CalendarEvent> userEvents = calendarEventRepository.findByCreator_IdAndCreatorIsNotNull(currentUser.getId());

        List<CalendarEvent> teamEvents = getAccessibleProjectEvents(currentUser);

        Set<CalendarEvent> allEvents = new HashSet<>(userEvents);
        allEvents.addAll(teamEvents);

        List<CalendarEvent> result = new ArrayList<>(allEvents);
        enrichEventsWithCreatorDetails(result);

        return result;
    }

    @Override
    public List<CalendarEvent> getEventsBetween(LocalDateTime start, LocalDateTime end) {
        User currentUser = accountService.getCurrentUser();
        List<CalendarEvent> userEvents = calendarEventRepository.findByCreator_IdAndCreatorIsNotNullAndEventDateBetweenOrCreator_IdAndCreatorIsNotNullAndEndDateBetween(
                currentUser.getId(), start, end, currentUser.getId(), start, end);

        List<CalendarEvent> teamEvents = new ArrayList<>();

        for (CalendarEvent event : getAccessibleProjectEvents(currentUser)) {
            if (isBetween(event.getEventDate(), start, end) || isBetween(event.getEndDate(), start, end)) {
                teamEvents.add(event);
            }
        }

        Set<CalendarEvent> allEvents = new HashSet<>(userEvents);
        allEvents.addAll(teamEvents);

        List<CalendarEvent> result = new ArrayList<>(allEvents);
        enrichEventsWithCreatorDetails(result);

        return result;
    }

    @Override
    public List<CalendarEvent> getEventsByType(String type) {
        User currentUser = accountService.getCurrentUser();
        List<CalendarEvent> userEvents = calendarEventRepository.findByCreator_IdAndCreatorIsNotNullAndTypeAndTypeIsNotNull(currentUser.getId(), type);

        List<CalendarEvent> teamEvents = new ArrayList<>();

        for (CalendarEvent event : getAccessibleProjectEvents(currentUser)) {
            if (type != null && type.equals(event.getType())) {
                teamEvents.add(event);
            }
        }

        Set<CalendarEvent> allEvents = new HashSet<>(userEvents);
        allEvents.addAll(teamEvents);

        List<CalendarEvent> result = new ArrayList<>(allEvents);
        enrichEventsWithCreatorDetails(result);

        return result;
    }

    @Override
    public List<CalendarEvent> getProjectEvents(Long projectId) {
        projectAssigneeService.getEligibleUsers(projectId);
        List<CalendarEvent> events = calendarEventRepository.findByProjectIdAndProjectIdIsNotNull(projectId);
        enrichEventsWithCreatorDetails(events);
        return events;
    }

    private boolean isCreator(CalendarEvent event, User user) {
        return event.getCreator() != null && event.getCreator().getId().equals(user.getId());
    }

    private void validateReferences(Long projectId, Long assignedUserId, User user) {
        if (projectId != null) {
            List<User> eligible = projectAssigneeService.getEligibleUsers(projectId);
            if (assignedUserId != null && eligible.stream().noneMatch(candidate -> candidate.getId().equals(assignedUserId))) {
                throw new AccessDeniedException("Assignee is not part of this project");
            }
        } else if (assignedUserId != null && !assignedUserId.equals(user.getId())) {
            throw new AccessDeniedException("A project is required to assign another user");
        }
    }

    private List<CalendarEvent> getAccessibleProjectEvents(User user) {
        Set<Long> projectIds = new HashSet<>();
        projectRepository.findByCreatedByAndCreatedByIsNotNull(user)
                .forEach(project -> projectIds.add(project.getId()));
        Set<Team> userTeams = new HashSet<>(teamRepository.findByMembers_IdAndMembers_IdIsNotNull(user.getId()));
        userTeams.addAll(teamRepository.findByCreatedBy_IdAndCreatedByIsNotNull(user.getId()));
        for (Team team : userTeams) {
            projectRepository.findByTeamAndTeamIsNotNull(team).forEach(project -> projectIds.add(project.getId()));
        }
        return projectIds.isEmpty() ? List.of() : calendarEventRepository.findByProjectIdInAndProjectIdIsNotNull(projectIds);
    }

    private boolean isBetween(LocalDateTime date, LocalDateTime start, LocalDateTime end) {
        return date != null && !date.isBefore(start) && !date.isAfter(end);
    }

    private void enrichEventsWithCreatorDetails(List<CalendarEvent> events) {
        for (CalendarEvent event : events) {
            if (event.getCreator() != null) {
                User creator = event.getCreator();
                creator.getFirstName();
                creator.getLastName();
                creator.getProfilePictureFileName();
                creator.getProfilePictureUrl();
            }
        }
    }

    private String getEventColor(String type, String priority) {
        switch (type) {
            case "task":
                switch (priority) {
                    case "URGENT": return "#EF4444";
                    case "HIGH": return "#F97316";
                    case "MEDIUM": return "#EAB308";
                    default: return "#3B82F6";
                }
            case "project":
                return "#8B5CF6";
            case "meeting":
                return "#EC4899";
            case "custom":
                return "#14B8A6";
            default:
                return "#6B7280";
        }
    }
}

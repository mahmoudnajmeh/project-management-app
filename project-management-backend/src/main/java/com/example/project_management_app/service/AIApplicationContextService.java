package com.example.project_management_app.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

@Service
@Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
public class AIApplicationContextService {
    private final EntityManager entityManager;
    private final AccountService accountService;

    public AIApplicationContextService(EntityManager entityManager, AccountService accountService) {
        this.entityManager = entityManager;
        this.accountService = accountService;
    }

    private record Resource(String from, String scope, String fields, String order,
                            Map<String, String> filters, Map<String, String> dates, String search) {}

    private static String projectScope(String p) {
        return "(" + p + ".createdBy.id = :actorId OR EXISTS (SELECT a.id FROM Task a WHERE a.project = " + p +
                " AND a.assignedUser.id = :actorId) OR EXISTS (SELECT ot.id FROM Team ot WHERE ot = " + p +
                ".team AND ot.createdBy.id = :actorId) OR EXISTS " +
                "(SELECT tm.id FROM Team pt JOIN pt.members tm WHERE pt = " + p + ".team AND tm.id = :actorId))";
    }

    private static String teamScope(String t) {
        return "(" + t + ".createdBy.id = :actorId OR EXISTS (SELECT scopedMember.id FROM Team scopedTeam JOIN scopedTeam.members scopedMember WHERE scopedTeam = " + t +
                " AND scopedMember.id = :actorId) OR EXISTS (SELECT scopedProject.id FROM Project scopedProject WHERE scopedProject.team = " + t + " AND " + projectScope("scopedProject") + "))";
    }

    private static Resource resource(String name) {
        return switch (name) {
            case "teams" -> new Resource("Team t", teamScope("t"),
                    "t.id as id, t.name as name, t.description as description, t.createdBy.id as ownerId, t.createdAt as createdAt, " +
                            "CASE WHEN t.createdBy.id = :actorId OR EXISTS (SELECT op.id FROM Project op WHERE op.team = t AND op.createdBy.id = :actorId) " +
                            "THEN true ELSE false END as canManageMembership, " +
                            "(SELECT COUNT(m.id) FROM Team mt JOIN mt.members m WHERE mt = t) as memberCount",
                    "t.id", Map.of("id", "t.id", "teamId", "t.id", "userId", "t.createdBy.id"),
                    Map.of("createdAt", "t.createdAt"), "CONCAT(t.name, ' ', COALESCE(t.description, ''))");
            case "memberships" -> new Resource("Team t JOIN t.members m LEFT JOIN TeamInvitation i ON i.team = t AND i.recipient = m AND i.accepted = true",
                    teamScope("t"), "t.id as teamId, t.name as teamName, m.id as userId, m.username as username, " +
                    "m.firstName as firstName, m.lastName as lastName, m.role as role, i.acceptedAt as acceptedAt",
                    "t.id, m.id", Map.of("teamId", "t.id", "userId", "m.id"), Map.of("acceptedAt", "i.acceptedAt"),
                    "CONCAT(m.username, ' ', COALESCE(m.firstName, ''), ' ', COALESCE(m.lastName, ''))");
            case "invitations" -> new Resource("TeamInvitation i",
                    "(i.recipient.id = :actorId OR i.team.createdBy.id = :actorId OR EXISTS " +
                            "(SELECT p.id FROM Project p WHERE p.team = i.team AND p.createdBy.id = :actorId))",
                    "i.id as id, i.team.id as teamId, i.recipient.id as userId, i.recipient.email as email, " +
                            "i.accepted as accepted, i.acceptedAt as acceptedAt, i.expiresAt as expiresAt, " +
                            "CASE WHEN EXISTS (SELECT m.id FROM Team mt JOIN mt.members m WHERE mt = i.team AND m = i.recipient) " +
                            "THEN true ELSE false END as currentMember",
                    "i.id", Map.of("id", "i.id", "teamId", "i.team.id", "userId", "i.recipient.id", "accepted", "i.accepted"),
                    Map.of("acceptedAt", "i.acceptedAt", "expiresAt", "i.expiresAt"), "i.recipient.email");
            case "projects" -> new Resource("Project p", projectScope("p"),
                    "p.id as id, p.name as name, p.description as description, p.team.id as teamId, p.createdBy.id as ownerId, " +
                            "p.status as status, p.startDate as startDate, p.endDate as endDate, p.createdAt as createdAt, p.updatedAt as updatedAt, " +
                            "CASE WHEN p.createdBy.id = :actorId THEN true ELSE false END as canEditAndDelete, " +
                            "CASE WHEN p.createdBy.id = :actorId OR p.team IS NULL THEN true ELSE false END as canAssignTasks, " +
                            "(SELECT COUNT(t.id) FROM Task t WHERE t.project = p) as totalTasks, " +
                            "(SELECT COUNT(t.id) FROM Task t WHERE t.project = p AND t.status = com.example.project_management_app.entity.Task$TaskStatus.DONE) as completedTasks, " +
                            "(SELECT COUNT(t.id) FROM Task t WHERE t.project = p AND t.status <> com.example.project_management_app.entity.Task$TaskStatus.DONE " +
                            "AND t.dueDate < :now) as overdueTasks",
                    "p.id", Map.of("id", "p.id", "teamId", "p.team.id", "userId", "p.createdBy.id", "status", "p.status"),
                    Map.of("createdAt", "p.createdAt", "updatedAt", "p.updatedAt", "startDate", "p.startDate", "endDate", "p.endDate"), "CONCAT(p.name, ' ', COALESCE(p.description, ''))");
            case "tasks" -> new Resource("Task t LEFT JOIN t.project p",
                    "(t.assignedUser.id = :actorId OR " + projectScope("p") + ")",
                    "t.id as id, t.title as title, t.description as description, t.project.id as projectId, p.name as projectName, " +
                            "t.assignedUser.id as assignedUserId, t.status as status, t.priority as priority, t.dueDate as dueDate, " +
                            "t.createdAt as createdAt, t.updatedAt as updatedAt, " +
                            "CASE WHEN t.assignedUser.id = :actorId OR EXISTS (SELECT cp.id FROM Project cp WHERE cp = t.project AND " +
                            "(cp.createdBy.id = :actorId OR EXISTS (SELECT ct.id FROM Team ct WHERE ct = cp.team AND ct.createdBy.id = :actorId))) " +
                            "THEN true ELSE false END as canUpdate, " +
                            "CASE WHEN t.status <> com.example.project_management_app.entity.Task$TaskStatus.DONE AND t.dueDate < :now THEN true ELSE false END as overdue",
                    "t.id", Map.of("id", "t.id", "projectId", "t.project.id", "teamId", "p.team.id", "userId", "t.assignedUser.id", "status", "t.status"),
                    Map.of("createdAt", "t.createdAt", "updatedAt", "t.updatedAt", "dueDate", "t.dueDate"), "CONCAT(t.title, ' ', COALESCE(t.description, ''))");
            case "users" -> new Resource("User u", "(u.id = :actorId OR EXISTS (SELECT mt.id FROM Team mt JOIN mt.members m " +
                    "WHERE m = u AND " + teamScope("mt") + ") OR EXISTS (SELECT p.id FROM Project p WHERE p.createdBy = u AND " + projectScope("p") +
                    ") OR EXISTS (SELECT t.id FROM Task t WHERE t.assignedUser = u AND " + projectScope("t.project") + "))",
                    "u.id as id, u.username as username, u.firstName as firstName, u.lastName as lastName, u.role as role, u.lastActivity as lastActivity",
                    "u.id", Map.of("id", "u.id", "userId", "u.id"), Map.of("lastActivity", "u.lastActivity"),
                    "CONCAT(u.username, ' ', COALESCE(u.firstName, ''), ' ', COALESCE(u.lastName, ''))");
            case "calendarEvents" -> new Resource("CalendarEvent e", "(e.creator.id = :actorId OR EXISTS " +
                    "(SELECT p.id FROM Project p WHERE p.id = e.projectId AND " + projectScope("p") + "))",
                    "e.id as id, e.title as title, e.description as description, e.type as type, e.priority as priority, e.status as status, " +
                            "e.projectId as projectId, e.assignedUserId as assignedUserId, e.creator.id as creatorId, e.eventDate as eventDate, " +
                            "CASE WHEN e.creator.id = :actorId THEN true ELSE false END as canEditAndDelete, " +
                            "e.endDate as endDate, e.allDay as allDay, e.createdAt as createdAt, e.updatedAt as updatedAt",
                    "e.eventDate, e.id", Map.of("id", "e.id", "projectId", "e.projectId", "userId", "e.assignedUserId",
                            "creatorId", "e.creator.id", "assignedUserId", "e.assignedUserId", "type", "e.type", "status", "e.status"),
                    Map.of("createdAt", "e.createdAt", "updatedAt", "e.updatedAt", "eventDate", "e.eventDate", "endDate", "e.endDate"), "CONCAT(e.title, ' ', COALESCE(e.description, ''))");
            case "activities" -> new Resource("Notification n", "n.user.id = :actorId",
                    "n.id as id, n.type as type, n.content as content, n.entityId as entityId, n.entityType as entityType, " +
                            "n.senderId as actorId, n.senderName as actorName, n.createdAt as createdAt",
                    "n.createdAt DESC, n.id DESC", Map.of("id", "n.id", "userId", "n.senderId"), Map.of("createdAt", "n.createdAt"), "n.content");
            case "calendarActivities" -> new Resource("CalendarActivity a", "a.actorId = :actorId",
                    "a.id as id, a.actorId as actorId, a.calendarEventId as calendarEventId, a.eventType as eventType, " +
                            "a.title as title, a.operation as operation, a.createdAt as createdAt",
                    "a.createdAt DESC, a.id DESC", Map.of("id", "a.id", "userId", "a.actorId"), Map.of("createdAt", "a.createdAt"), "a.title");
            default -> throw new IllegalArgumentException("Unknown application resource");
        };
    }

    public static List<String> resources() {
        return List.of("teams", "memberships", "invitations", "projects", "tasks", "users", "calendarEvents", "activities", "calendarActivities");
    }

    public Map<String, Object> overview(Long expectedUserId) {
        Long actorId = authenticatedUserId();
        if (expectedUserId != null && !actorId.equals(expectedUserId)) {
            throw new AccessDeniedException("AI context belongs to the authenticated user");
        }
        Map<String, Object> counts = new LinkedHashMap<>();
        for (String name : resources()) {
            Resource definition = resource(name);
            counts.put(name, query("SELECT COUNT(*) FROM " + definition.from() + " WHERE " + definition.scope(), actorId, LocalDateTime.now(), Map.of())
                    .getSingleResult());
        }
        return Map.of("authenticatedUserId", actorId, "asOf", LocalDateTime.now(), "timeZone", ZoneId.systemDefault().toString(),
                "accessibleRecordCounts", counts, "taskStatuses", com.example.project_management_app.entity.Task.TaskStatus.values(),
                "taskPriorities", com.example.project_management_app.entity.Task.Priority.values(),
                "projectStatuses", com.example.project_management_app.entity.Project.ProjectStatus.values());
    }

    public void requireProjectAccess(Long projectId) {
        Long actorId = authenticatedUserId();
        long count = ((Number) query("SELECT COUNT(p.id) FROM Project p WHERE p.id = :targetId AND " + projectScope("p"),
                actorId, LocalDateTime.now(), Map.of("targetId", projectId)).getSingleResult()).longValue();
        if (count == 0) throw new AccessDeniedException("Project is unavailable to the authenticated user");
    }

    public List<Map<String, Object>> conversationHistory(Long conversationId) {
        Long actorId = authenticatedUserId();
        long count = ((Number) query("SELECT COUNT(c.id) FROM AIConversation c WHERE c.id = :conversationId AND c.user.id = :actorId",
                actorId, LocalDateTime.now(), Map.of("conversationId", conversationId)).getSingleResult()).longValue();
        if (count == 0) throw new AccessDeniedException("Conversation is unavailable to the authenticated user");
        List<Map<String, Object>> history = query("SELECT new map(m.role as role, m.content as content) FROM AIChatMessage m " +
                        "WHERE m.conversation.id = :conversationId AND m.conversation.user.id = :actorId ORDER BY m.id DESC",
                actorId, LocalDateTime.now(), Map.of("conversationId", conversationId)).setMaxResults(20).getResultList();
        Collections.reverse(history);
        return history;
    }

    public Map<String, Object> queryData(Map<String, Object> arguments) {
        Long actorId = authenticatedUserId();
        String name = Objects.toString(arguments.get("resource"), "");
        Resource definition = resource(name);
        int offset = integer(arguments.getOrDefault("offset", 0));
        int limit = integer(arguments.getOrDefault("limit", 25));
        if (offset < 0 || limit < 1 || limit > 100) throw new IllegalArgumentException("Pagination requires offset >= 0 and limit between 1 and 100");
        Set<String> allowed = new HashSet<>(definition.filters().keySet());
        allowed.addAll(List.of("resource", "offset", "limit", "search", "dateField", "from", "to"));
        if (!allowed.containsAll(arguments.keySet())) throw new IllegalArgumentException("Unsupported resource filter");
        StringBuilder where = new StringBuilder(definition.scope());
        Map<String, Object> parameters = new HashMap<>();
        for (var filter : definition.filters().entrySet()) {
            Object value = arguments.get(filter.getKey());
            if (value == null) continue;
            if (name.equals("calendarEvents") && filter.getKey().equals("userId")) {
                where.append(" AND (e.creator.id = :userId OR e.assignedUserId = :userId)");
                parameters.put("userId", positiveLong(value));
            } else if (filter.getKey().equals("type")) {
                where.append(" AND LOWER(").append(filter.getValue()).append(") = :type");
                parameters.put("type", value.toString().toLowerCase(Locale.ROOT));
            } else if (filter.getKey().equals("status")) {
                where.append(" AND CAST(").append(filter.getValue()).append(" AS string) = :status");
                parameters.put("status", value.toString());
            } else {
                where.append(" AND ").append(filter.getValue()).append(" = :").append(filter.getKey());
                if (filter.getKey().equals("accepted")) {
                    if (!(value instanceof Boolean)) throw new IllegalArgumentException("accepted must be boolean");
                    parameters.put(filter.getKey(), value);
                } else {
                    parameters.put(filter.getKey(), positiveLong(value));
                }
            }
        }
        if (arguments.get("search") != null) {
            String search = arguments.get("search").toString();
            if (search.length() > 500) throw new IllegalArgumentException("Search is too long");
            where.append(" AND LOCATE(:search, LOWER(").append(definition.search()).append(")) > 0");
            parameters.put("search", search.toLowerCase(Locale.ROOT));
        }
        LocalDateTime now = LocalDateTime.now();
        String dateField = Objects.toString(arguments.getOrDefault("dateField", name.equals("calendarEvents") ? "eventDate"
                : definition.dates().keySet().stream().sorted().findFirst().orElseThrow()));
        String datePath = definition.dates().get(dateField);
        if (datePath == null) throw new IllegalArgumentException("Unsupported date field for resource");
        long unknownDates = ((Number) query("SELECT COUNT(*) FROM " + definition.from() + " WHERE " + where + " AND " + datePath + " IS NULL",
                actorId, now, parameters).getSingleResult()).longValue();
        for (String bound : List.of("from", "to")) {
            if (arguments.get(bound) != null) {
                where.append(" AND ").append(datePath).append(bound.equals("from") ? " >= :from" : " <= :to");
                parameters.put(bound, LocalDateTime.parse(arguments.get(bound).toString()));
            }
        }
        String from = " FROM " + definition.from() + " WHERE " + where;
        long total = ((Number) query("SELECT COUNT(*)" + from, actorId, now, parameters).getSingleResult()).longValue();
        List<Map<String, Object>> rows = query("SELECT new map(" + definition.fields() + ")" + from + " ORDER BY " + definition.order(),
                actorId, now, parameters).setFirstResult(offset).setMaxResults(limit).getResultList();
        if (name.equals("projects")) {
            for (Map<String, Object> row : rows) {
                long totalTasks = ((Number) row.get("totalTasks")).longValue();
                long completedTasks = ((Number) row.get("completedTasks")).longValue();
                row.put("progress", totalTasks == 0 ? 0 : Math.round(100.0 * completedTasks / totalTasks));
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("resource", name);
        Map<String, Object> filters = new LinkedHashMap<>(arguments);
        filters.keySet().removeAll(List.of("resource", "offset", "limit"));
        result.put("filters", filters);
        result.put("asOf", now);
        result.put("total", total);
        result.put("offset", offset);
        result.put("limit", limit);
        result.put("hasMore", offset + rows.size() < total);
        result.put("dateField", dateField);
        result.put("unknownDateCount", unknownDates);
        result.put("records", rows);
        return result;
    }

    private Query query(String jpql, Long actorId, LocalDateTime now, Map<String, Object> parameters) {
        Query query = entityManager.createQuery(jpql);
        if (jpql.contains(":actorId")) query.setParameter("actorId", actorId);
        if (jpql.contains(":now")) query.setParameter("now", now);
        parameters.forEach(query::setParameter);
        return query;
    }

    private Long authenticatedUserId() {
        return accountService.getCurrentUser().getId();
    }

    private static int integer(Object value) {
        return Math.toIntExact(Long.parseLong(value.toString()));
    }

    private static long positiveLong(Object value) {
        long id = Long.parseLong(value.toString());
        if (id <= 0) throw new IllegalArgumentException("Identifiers must be positive");
        return id;
    }
}

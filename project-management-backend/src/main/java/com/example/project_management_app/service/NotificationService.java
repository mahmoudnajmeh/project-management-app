package com.example.project_management_app.service;

import com.example.project_management_app.entity.Notification;
import com.example.project_management_app.entity.User;
import com.example.project_management_app.repository.NotificationRepository;
import com.example.project_management_app.repository.UserRepository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaDelete;
import jakarta.persistence.criteria.CriteriaUpdate;
import jakarta.persistence.criteria.Root;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
@Transactional
public class NotificationService {

    private static final Logger logger = LoggerFactory.getLogger(NotificationService.class);

    @Autowired
    private EmailService emailService;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private SimpMessagingTemplate messagingTemplate;

    @Autowired
    private AccountService accountService;

    public Notification createNotification(User user, String content, String type,
                                           Long entityId, String entityType,
                                           Long senderId, String senderName) {
        return createNotification(user, content, type, entityId, entityType, senderId, senderName, null, null);
    }

    public Notification createNotification(User user, String content, String type,
                                           Long entityId, String entityType,
                                           Long senderId, String senderName,
                                           String calendarEventType, String calendarEventTitle) {
        Notification notification = new Notification(user, content, type,
                entityId, entityType,
                senderId, senderName);
        notification.setCalendarEventType(calendarEventType);
        notification.setCalendarEventTitle(calendarEventTitle);
        Notification savedNotification = notificationRepository.save(notification);

        sendRealTimeNotification(user.getId(), savedNotification);
        sendUnreadCountNotification(user.getId());
        sendEmailAfterCommit(user.getEmail(), content);

        return savedNotification;
    }

    private void sendEmailAfterCommit(String recipient, String content) {
        Runnable delivery = () -> {
            try {
                emailService.sendNotificationEmail(recipient, content);
            } catch (Exception e) {
                logger.warn("Notification email delivery failed ({})", e.getClass().getSimpleName());
            }
        };
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    delivery.run();
                }
            });
        } else {
            delivery.run();
        }
    }

    public void createNotificationForUsers(List<User> users, String content, String type,
                                           Long entityId, String entityType,
                                           Long senderId, String senderName) {
        for (User user : users) {
            if (!user.getId().equals(senderId)) {
                createNotification(user, content, type, entityId, entityType, senderId, senderName);
            }
        }
    }

    public List<Notification> getUserNotifications() {
        User currentUser = accountService.getCurrentUser();
        return notificationRepository.findByUserOrderByCreatedAtDesc(currentUser);
    }

    public void createCalendarNotificationForUsers(List<User> users, String content, String type,
                                                  Long entityId, Long senderId, String senderName,
                                                  String calendarEventType, String calendarEventTitle) {
        for (User user : users) {
            if (!user.getId().equals(senderId)) {
                createNotification(user, content, type, entityId, "CALENDAR_EVENT", senderId, senderName,
                        calendarEventType, calendarEventTitle);
            }
        }
    }

    public List<Notification> getUnreadNotifications() {
        User currentUser = accountService.getCurrentUser();
        return notificationRepository.findByUserAndReadFalseOrderByCreatedAtDesc(currentUser);
    }

    public Long getUnreadCount() {
        User currentUser = accountService.getCurrentUser();
        return notificationRepository.countByUserAndReadFalse(currentUser);
    }

    public void markAsRead(Long notificationId) {
        User currentUser = accountService.getCurrentUser();
        CriteriaBuilder builder = entityManager.getCriteriaBuilder();
        CriteriaUpdate<Notification> update = builder.createCriteriaUpdate(Notification.class);
        Root<Notification> notification = update.from(Notification.class);
        update.set(notification.get("read"), true).where(
                builder.equal(notification.get("user"), builder.parameter(User.class, "user")),
                builder.equal(notification.get("id"), builder.parameter(Long.class, "id")));
        entityManager.createQuery(update).setParameter("user", currentUser).setParameter("id", notificationId).executeUpdate();

        sendUnreadCountNotification(currentUser.getId());
    }

    public void markAllAsRead() {
        User currentUser = accountService.getCurrentUser();
        CriteriaBuilder builder = entityManager.getCriteriaBuilder();
        CriteriaUpdate<Notification> update = builder.createCriteriaUpdate(Notification.class);
        Root<Notification> notification = update.from(Notification.class);
        update.set(notification.get("read"), true).where(
                builder.equal(notification.get("user"), builder.parameter(User.class, "user")));
        entityManager.createQuery(update).setParameter("user", currentUser).executeUpdate();

        sendUnreadCountNotification(currentUser.getId());
    }

    public void deleteReadNotifications() {
        User currentUser = accountService.getCurrentUser();
        CriteriaBuilder builder = entityManager.getCriteriaBuilder();
        CriteriaDelete<Notification> delete = builder.createCriteriaDelete(Notification.class);
        Root<Notification> notification = delete.from(Notification.class);
        delete.where(
                builder.equal(notification.get("user"), builder.parameter(User.class, "user")),
                builder.isTrue(notification.get("read")));
        entityManager.createQuery(delete).setParameter("user", currentUser).executeUpdate();
    }

    public void deleteAllNotifications() {
        User currentUser = accountService.getCurrentUser();
        CriteriaBuilder builder = entityManager.getCriteriaBuilder();
        CriteriaDelete<Notification> delete = builder.createCriteriaDelete(Notification.class);
        Root<Notification> notification = delete.from(Notification.class);
        delete.where(builder.equal(notification.get("user"), builder.parameter(User.class, "user")));
        entityManager.createQuery(delete).setParameter("user", currentUser).executeUpdate();

        sendUnreadCountNotification(currentUser.getId());
    }

    private void sendRealTimeNotification(Long userId, Notification notification) {
        Map<String, Object> notificationData = new HashMap<>();
        notificationData.put("id", notification.getId());
        notificationData.put("content", notification.getContent());
        notificationData.put("type", notification.getType());
        notificationData.put("entityId", notification.getEntityId());
        notificationData.put("entityType", notification.getEntityType());
        notificationData.put("read", notification.isRead());
        notificationData.put("createdAt", notification.getCreatedAt());
        notificationData.put("senderId", notification.getSenderId());
        notificationData.put("senderName", notification.getSenderName());
        notificationData.put("timestamp", LocalDateTime.now());

        messagingTemplate.convertAndSendToUser(
                userId.toString(),
                "/queue/notifications",
                notificationData
        );
    }

    private void sendUnreadCountNotification(Long userId) {
        User user = userRepository.findById(userId).orElse(null);
        if (user != null) {
            Long unreadCount = notificationRepository.countByUserAndReadFalse(user);

            Map<String, Object> countNotification = new HashMap<>();
            countNotification.put("type", "UNREAD_COUNT_UPDATE");
            countNotification.put("unreadCount", unreadCount);
            countNotification.put("timestamp", LocalDateTime.now());

            messagingTemplate.convertAndSendToUser(
                    userId.toString(),
                    "/queue/notifications",
                    countNotification
            );
        }
    }
}

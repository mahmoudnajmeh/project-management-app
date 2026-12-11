package com.example.project_management_app.service;

import com.example.project_management_app.dto.ChatMessage;
import com.example.project_management_app.entity.Message;
import com.example.project_management_app.entity.User;
import com.example.project_management_app.repository.MessageRepository;
import com.example.project_management_app.repository.UserRepository;
import com.example.project_management_app.repository.NotificationRepository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaUpdate;
import jakarta.persistence.criteria.Root;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@Transactional
public class ChatService {

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private MessageRepository messageRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private SimpMessagingTemplate messagingTemplate;

    @Autowired
    private PresenceService presenceService;

    @Autowired
    private NotificationRepository notificationRepository;

    public ChatMessage saveMessage(ChatMessage chatMessageDto) {
        User sender = userRepository.findById(chatMessageDto.getSenderId())
                .orElseThrow(() -> new RuntimeException("Sender not found"));
        User receiver = userRepository.findById(chatMessageDto.getReceiverId())
                .orElseThrow(() -> new RuntimeException("Receiver not found"));

        Message message = new Message();
        message.setContent(chatMessageDto.getContent());
        message.setSender(sender);
        message.setReceiver(receiver);
        message.setType(Message.MessageType.valueOf(chatMessageDto.getType().name()));
        message.setRead(chatMessageDto.getType() == ChatMessage.MessageType.CHAT
                && presenceService.isViewingConversation(receiver.getId(), sender.getId()));

        Message savedMessage = messageRepository.save(message);

        ChatMessage response = convertToDto(savedMessage);
        response.setSenderName(sender.getUsername());
        response.setSenderAvatar(getAvatarUrl(sender));

        if (chatMessageDto.getType() == ChatMessage.MessageType.CHAT) {
            afterCommit(() -> {
                if (response.isRead()) {
                    sendReadReceipt(receiver, sender.getId());
                } else {
                    sendNotification(response);
                }
                sendUnreadCount(receiver.getId());
            });
        }

        return response;
    }

    public List<ChatMessage> getConversation(Long user1Id, Long user2Id) {
        List<Message> messages = messageRepository.findBySender_IdAndReceiver_IdOrSender_IdAndReceiver_IdOrderByTimestampAsc(
                user1Id, user2Id, user2Id, user1Id);
        return messages.stream()
                .map(this::convertToDto)
                .collect(Collectors.toList());
    }

    public void markMessagesAsRead(Long receiverId, Long senderId) {
        if (receiverId == null || senderId == null) {
            return;
        }
        CriteriaBuilder builder = entityManager.getCriteriaBuilder();
        CriteriaUpdate<Message> update = builder.createCriteriaUpdate(Message.class);
        Root<Message> message = update.from(Message.class);
        update.set(message.get("read"), true).where(
                builder.equal(message.get("receiver").get("id"), builder.parameter(Long.class, "receiverId")),
                builder.equal(message.get("sender").get("id"), builder.parameter(Long.class, "senderId")),
                builder.isFalse(message.get("read")));
        entityManager.createQuery(update)
                .setParameter("receiverId", receiverId)
                .setParameter("senderId", senderId)
                .executeUpdate();
        int clearedNotifications = notificationRepository.markConversationAsRead(receiverId, senderId);
        User receiver = userRepository.findById(receiverId).orElseThrow(() -> new IllegalArgumentException("Receiver not found"));
        afterCommit(() -> {
            sendReadReceipt(receiver, senderId);
            messagingTemplate.convertAndSendToUser(receiverId.toString(), "/queue/notifications", Map.of(
                    "type", "CONVERSATION_READ", "senderId", senderId, "receiverId", receiverId,
                    "unreadCount", 0, "timestamp", LocalDateTime.now()));
            sendUnreadCount(receiverId);
            if (clearedNotifications > 0) {
                messagingTemplate.convertAndSendToUser(receiverId.toString(), "/queue/notifications", Map.of(
                        "type", "UNREAD_COUNT_UPDATE", "unreadCount", notificationRepository.countByUserAndReadFalse(receiver),
                        "timestamp", LocalDateTime.now()));
            }
        });
    }

    public Long getUnreadCount(Long userId) {
        return messageRepository.countByReceiver_IdAndReadFalse(userId);
    }

    public Long getUnreadCountFromUser(Long receiverId, Long senderId) {
        return messageRepository.countByReceiver_IdAndSender_IdAndReadFalse(receiverId, senderId);
    }

    public List<ChatMessage> getUnreadMessages(Long userId) {
        User receiver = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found"));

        List<Message> messages = messageRepository.findByReceiverAndReadFalse(receiver);
        return messages.stream()
                .map(this::convertToDto)
                .collect(Collectors.toList());
    }

    private ChatMessage convertToDto(Message message) {
        ChatMessage dto = new ChatMessage();
        dto.setId(message.getId());
        dto.setContent(message.getContent());
        dto.setSenderId(message.getSender().getId());
        dto.setSenderName(message.getSender().getUsername());
        dto.setReceiverId(message.getReceiver().getId());
        dto.setTimestamp(message.getTimestamp());
        dto.setRead(message.isRead());
        dto.setType(ChatMessage.MessageType.valueOf(message.getType().name()));
        dto.setSenderAvatar(getAvatarUrl(message.getSender()));
        return dto;
    }

    private String getAvatarUrl(User user) {
        if (user.getProfilePictureUrl() != null) {
            return user.getProfilePictureUrl();
        } else if (user.getProfilePictureFileName() != null) {
            return "/api/users/profile-picture/" + user.getProfilePictureFileName();
        }
        return null;
    }

    private void sendNotification(ChatMessage message) {
        ChatMessage notification = new ChatMessage();
        notification.setType(ChatMessage.MessageType.NOTIFICATION);
        notification.setId(message.getId());
        notification.setContent("New message from " + message.getSenderName());
        notification.setSenderId(message.getSenderId());
        notification.setSenderName(message.getSenderName());
        notification.setReceiverId(message.getReceiverId());
        notification.setTimestamp(LocalDateTime.now());

        messagingTemplate.convertAndSendToUser(
                message.getReceiverId().toString(),
                "/queue/notifications",
                notification
        );
    }

    private void sendReadReceipt(User reader, Long senderId) {
        ChatMessage receipt = new ChatMessage(ChatMessage.MessageType.READ_RECEIPT, "", reader.getId(), reader.getUsername());
        receipt.setReceiverId(senderId);
        receipt.setRead(true);
        messagingTemplate.convertAndSendToUser(senderId.toString(), "/queue/read", receipt);
    }

    private void sendUnreadCount(Long userId) {
        messagingTemplate.convertAndSendToUser(userId.toString(), "/queue/notifications", Map.of(
                "type", "UNREAD_COUNT", "count", getUnreadCount(userId), "timestamp", LocalDateTime.now()));
    }

    private void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }
}

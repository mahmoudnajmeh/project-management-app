package com.example.project_management_app.repository;

import com.example.project_management_app.entity.Message;
import com.example.project_management_app.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface MessageRepository extends JpaRepository<Message, Long> {
    List<Message> findBySenderAndReceiverOrderByTimestampAsc(User sender, User receiver);
    List<Message> findByReceiverAndReadFalse(User receiver);

    List<Message> findBySender_IdAndReceiver_IdOrSender_IdAndReceiver_IdOrderByTimestampAsc(
            Long firstSenderId, Long firstReceiverId, Long secondSenderId, Long secondReceiverId);

    Long countByReceiver_IdAndReadFalse(Long userId);

    Long countByReceiver_IdAndSender_IdAndReadFalse(Long receiverId, Long senderId);
}

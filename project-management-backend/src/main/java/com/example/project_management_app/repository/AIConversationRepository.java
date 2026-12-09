package com.example.project_management_app.repository;

import com.example.project_management_app.entity.AIConversation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AIConversationRepository extends JpaRepository<AIConversation, Long> {
    List<AIConversation> findByUserIdOrderByCreatedAtDescIdDesc(Long userId);
    Optional<AIConversation> findByIdAndUserId(Long id, Long userId);
}

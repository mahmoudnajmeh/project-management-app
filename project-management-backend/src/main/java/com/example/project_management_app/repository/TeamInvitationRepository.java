package com.example.project_management_app.repository;

import com.example.project_management_app.entity.TeamInvitation;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface TeamInvitationRepository extends JpaRepository<TeamInvitation, Long> {
    Optional<TeamInvitation> findByTeam_IdAndRecipient_Id(Long teamId, Long recipientId);

    @EntityGraph(attributePaths = {"team", "recipient"})
    List<TeamInvitation> findByRecipient_IdAndAcceptedFalseAndExpiresAtAfter(Long recipientId, LocalDateTime now);

    void deleteByTeam_Id(Long teamId);
}

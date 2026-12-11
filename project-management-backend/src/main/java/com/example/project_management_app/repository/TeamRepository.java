package com.example.project_management_app.repository;

import com.example.project_management_app.entity.Team;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface TeamRepository extends JpaRepository<Team, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Team> findForMembershipById(Long id);

    List<Team> findByMembers_IdAndMembers_IdIsNotNull(Long userId);

    List<Team> findByCreatedBy_IdAndCreatedByIsNotNull(Long userId);

    @EntityGraph(attributePaths = "members", type = EntityGraph.EntityGraphType.LOAD)
    Optional<Team> findWithMembersByIdAndIdIsNotNull(Long id);

    List<Team> findByNameContainingIgnoreCase(String name);
}

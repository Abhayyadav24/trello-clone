package com.example.trello_clone.repository;

import com.example.trello_clone.entity.WorkspaceInvite;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.Optional;

public interface WorkspaceInviteRepository extends JpaRepository<WorkspaceInvite, Long> {
    @Query("select i from WorkspaceInvite i join fetch i.workspace where i.token = :token")
    Optional<WorkspaceInvite> findByTokenWithWorkspace(@Param("token") String token);
}

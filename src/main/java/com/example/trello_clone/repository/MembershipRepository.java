package com.example.trello_clone.repository;

import com.example.trello_clone.entity.Membership;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;

public interface MembershipRepository extends JpaRepository<Membership, Long> {
    Optional<Membership> findByUserIdAndWorkspaceId(Long userId, Long workspaceId);

    @Query("select m from Membership m join fetch m.workspace w where m.user.id = :userId and w.archived = false")
    List<Membership> findActiveByUser(@Param("userId") Long userId);

    @Query("select m from Membership m join fetch m.user where m.workspace.id = :wsId")
    List<Membership> findByWorkspaceWithUser(@Param("wsId") Long wsId);
}

package com.example.trello_clone.repository;

import com.example.trello_clone.entity.Board;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;

public interface BoardRepository extends JpaRepository<Board, Long> {
    List<Board> findByWorkspaceIdAndArchivedFalse(Long workspaceId);
    List<Board> findByWorkspaceId(Long workspaceId);

    @Query("select b.workspace.id from Board b where b.id = :id")
    Optional<Long> findWorkspaceId(@Param("id") Long id);
}

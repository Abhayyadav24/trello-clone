package com.example.trello_clone.repository;

import com.example.trello_clone.entity.BoardList;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;

public interface BoardListRepository extends JpaRepository<BoardList, Long> {
    List<BoardList> findByBoardIdAndArchivedFalseOrderByPositionAscIdAsc(Long boardId);
    List<BoardList> findByBoardIdOrderByPositionAscIdAsc(Long boardId);

    @Query("select l.board.id from BoardList l where l.id = :id")
    Optional<Long> findBoardId(@Param("id") Long id);

    @Query("select l.board.workspace.id from BoardList l where l.id = :id")
    Optional<Long> findWorkspaceId(@Param("id") Long id);

    @Query("select coalesce(max(l.position), 0.0) from BoardList l where l.board.id = :boardId")
    double maxPosition(@Param("boardId") Long boardId);
}

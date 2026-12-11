package com.example.trello_clone.repository;

import com.example.trello_clone.entity.Card;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;

public interface CardRepository extends JpaRepository<Card, Long> {
    @Query("select c.list.board.id from Card c where c.id = :id")
    Optional<Long> findBoardId(@Param("id") Long id);

    @Query("select coalesce(max(c.position), 0.0) from Card c where c.list.id = :listId")
    double maxPosition(@Param("listId") Long listId);

    @Query("select c from Card c join fetch c.list l left join fetch c.assignee where l.board.id = :boardId and c.archived = false and l.archived = false order by c.position asc, c.id asc")
    List<Card> findActiveByBoard(@Param("boardId") Long boardId);

    @Query("select c from Card c join fetch c.list l left join fetch c.assignee where l.board.id = :boardId order by c.position asc, c.id asc")
    List<Card> findAllByBoard(@Param("boardId") Long boardId);

    @Query("select c from Card c join fetch c.list left join fetch c.assignee where c.id = :id")
    Optional<Card> findByIdWithDetails(@Param("id") Long id);
}

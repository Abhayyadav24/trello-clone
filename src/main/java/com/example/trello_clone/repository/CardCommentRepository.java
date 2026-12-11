package com.example.trello_clone.repository;

import com.example.trello_clone.entity.CardComment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;

public interface CardCommentRepository extends JpaRepository<CardComment, Long> {
    @Query("select cm from CardComment cm join fetch cm.author where cm.card.id = :cardId order by cm.createdAt asc")
    List<CardComment> findByCardIdWithAuthor(@Param("cardId") Long cardId);
}

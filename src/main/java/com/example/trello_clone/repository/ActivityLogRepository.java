package com.example.trello_clone.repository;

import com.example.trello_clone.entity.ActivityLog;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface ActivityLogRepository extends JpaRepository<ActivityLog, Long> {
    List<ActivityLog> findTop100ByBoardIdOrderByCreatedAtDesc(Long boardId);
    List<ActivityLog> findTop50ByCardIdOrderByCreatedAtDesc(Long cardId);
}

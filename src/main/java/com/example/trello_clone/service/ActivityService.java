package com.example.trello_clone.service;

import com.example.trello_clone.dto.Dtos.ActivityRes;
import com.example.trello_clone.entity.ActivityLog;
import com.example.trello_clone.entity.User;
import com.example.trello_clone.repository.ActivityLogRepository;
import com.example.trello_clone.repository.UserRepository;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class ActivityService {
    private final ActivityLogRepository repo;
    private final UserRepository userRepo;

    public ActivityService(ActivityLogRepository repo, UserRepository userRepo) {
        this.repo = repo;
        this.userRepo = userRepo;
    }

    public ActivityRes record(Long boardId, Long cardId, Long actorId, String action, String details) {
        String actorName = userRepo.findById(actorId).map(User::getName).orElse("User #" + actorId);
        ActivityLog log = new ActivityLog();
        log.setBoardId(boardId);
        log.setCardId(cardId);
        log.setActorName(actorName);
        log.setAction(action);
        log.setDetails(details);
        ActivityLog saved = repo.save(log);
        return toRes(saved);
    }

    public List<ActivityRes> boardActivity(Long boardId) {
        return repo.findTop100ByBoardIdOrderByCreatedAtDesc(boardId).stream().map(ActivityService::toRes).toList();
    }

    public List<ActivityRes> cardActivity(Long cardId) {
        return repo.findTop50ByCardIdOrderByCreatedAtDesc(cardId).stream().map(ActivityService::toRes).toList();
    }

    public static ActivityRes toRes(ActivityLog log) {
        return new ActivityRes(log.getId(), log.getBoardId(), log.getCardId(),
                log.getActorName(), log.getAction(), log.getDetails(), log.getCreatedAt());
    }
}

package com.example.trello_clone.service;

import com.example.trello_clone.dto.Dtos.*;
import com.example.trello_clone.entity.*;
import com.example.trello_clone.exception.ConflictException;
import com.example.trello_clone.repository.*;
import com.example.trello_clone.security.*;
import com.example.trello_clone.websocket.BoardWebSocketHandler;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

@Service
public class CardService {
    private static final double GAP = 1000.0;

    private final CardRepository cardRepo;
    private final BoardListRepository listRepo;
    private final BoardRepository boardRepo;
    private final UserRepository userRepo;
    private final CardCommentRepository commentRepo;
    private final PermissionService perm;
    private final BoardLocks locks;
    private final ActivityService activity;
    private final BoardWebSocketHandler ws;
    private final TransactionTemplate tx;

    public CardService(CardRepository cardRepo, BoardListRepository listRepo, BoardRepository boardRepo,
                       UserRepository userRepo, CardCommentRepository commentRepo,
                       PermissionService perm, BoardLocks locks, ActivityService activity,
                       BoardWebSocketHandler ws, PlatformTransactionManager tm) {
        this.cardRepo = cardRepo;
        this.listRepo = listRepo;
        this.boardRepo = boardRepo;
        this.userRepo = userRepo;
        this.commentRepo = commentRepo;
        this.perm = perm;
        this.locks = locks;
        this.activity = activity;
        this.ws = ws;
        this.tx = new TransactionTemplate(tm);
    }

    public static CardRes toRes(Card c) {
        User a = c.getAssignee();
        return new CardRes(
                c.getId(),
                c.getList().getId(),
                c.getTitle(),
                c.getDescription(),
                c.getPosition(),
                c.getVersion(),
                c.isArchived(),
                a != null ? a.getId() : null,
                a != null ? a.getName() : null,
                c.getLabels(),
                c.getDueDate()
        );
    }

    private static ResponseStatusException notFound(String what) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, what + " not found");
    }

    private Long authorize(Long userId, Long boardId, Role minRole) {
        Long wsId = boardRepo.findWorkspaceId(boardId).orElseThrow(() -> notFound("Board"));
        perm.requireRole(userId, wsId, minRole);
        return wsId;
    }

    private Card loadActive(Long cardId) {
        return cardRepo.findByIdWithDetails(cardId).filter(c -> !c.isArchived())
                .orElseThrow(() -> notFound("Card"));
    }

    private User resolveAssignee(Long assigneeId, Long wsId) {
        if (assigneeId == null) return null;
        if (!perm.hasRole(assigneeId, wsId, Role.VIEWER)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Assignee is not a member of this workspace");
        }
        return userRepo.findById(assigneeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Assignee not found"));
    }

    public CardRes create(Long userId, Long listId, CardCreateReq req) {
        Long boardId = listRepo.findBoardId(listId).orElseThrow(() -> notFound("List"));
        Long wsId = authorize(userId, boardId, Role.MEMBER);
        CardRes res = locks.withLock(boardId, () -> tx.execute(s -> {
            BoardList list = listRepo.findById(listId).filter(l -> !l.isArchived())
                    .orElseThrow(() -> notFound("List"));
            Card c = new Card();
            c.setList(list);
            c.setTitle(req.title());
            c.setDescription(req.description());
            c.setAssignee(resolveAssignee(req.assigneeId(), wsId));
            c.setLabels(req.labels());
            c.setDueDate(req.dueDate());
            c.setPosition(cardRepo.maxPosition(listId) + GAP);
            return toRes(cardRepo.saveAndFlush(c));
        }));
        ActivityRes act = activity.record(boardId, res.id(), userId, "CARD_CREATED", "Created card \"" + res.title() + "\"");
        ws.broadcast(boardId, "CARD_CREATED", Map.of("card", res, "activity", act));
        return res;
    }

    public CardRes update(Long userId, Long cardId, CardUpdateReq req) {
        Long boardId = cardRepo.findBoardId(cardId).orElseThrow(() -> notFound("Card"));
        Long wsId = authorize(userId, boardId, Role.MEMBER);
        CardRes res = locks.withLock(boardId, () -> tx.execute(s -> {
            Card c = loadActive(cardId);
            if (!c.getVersion().equals(req.version())) {
                throw new ConflictException(toRes(c));
            }
            c.setTitle(req.title());
            c.setDescription(req.description());
            c.setAssignee(resolveAssignee(req.assigneeId(), wsId));
            c.setLabels(req.labels());
            c.setDueDate(req.dueDate());
            return toRes(cardRepo.saveAndFlush(c));
        }));
        ActivityRes act = activity.record(boardId, res.id(), userId, "CARD_UPDATED", "Updated card \"" + res.title() + "\"");
        ws.broadcast(boardId, "CARD_UPDATED", Map.of("card", res, "activity", act));
        return res;
    }

    public CardRes move(Long userId, Long cardId, MoveReq req) {
        Long boardId = cardRepo.findBoardId(cardId).orElseThrow(() -> notFound("Card"));
        authorize(userId, boardId, Role.MEMBER);
        CardRes res = locks.withLock(boardId, () -> tx.execute(s -> {
            Card c = loadActive(cardId);
            BoardList target = listRepo.findById(req.targetListId()).filter(l -> !l.isArchived())
                    .orElseThrow(() -> notFound("Target list"));
            if (!target.getBoard().getId().equals(boardId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Target list is on a different board");
            }
            if (cardId.equals(req.prevCardId()) || cardId.equals(req.nextCardId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Card cannot be its own neighbour");
            }
            Double prev = neighbourPos(req.prevCardId(), target.getId());
            Double next = neighbourPos(req.nextCardId(), target.getId());

            double pos;
            if (prev == null && next == null) pos = GAP;
            else if (next == null) pos = prev + GAP;
            else if (prev == null) pos = next / 2.0;
            else {
                if (prev > next) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "prev must be above next");
                pos = (prev + next) / 2.0;
            }
            c.setList(target);
            c.setPosition(pos);
            return toRes(cardRepo.saveAndFlush(c));
        }));
        ActivityRes act = activity.record(boardId, res.id(), userId, "CARD_MOVED", "Moved card \"" + res.title() + "\"");
        ws.broadcast(boardId, "CARD_MOVED", Map.of("card", res, "activity", act));
        return res;
    }

    private Double neighbourPos(Long cardId, Long listId) {
        if (cardId == null) return null;
        Card n = cardRepo.findById(cardId)
                .filter(x -> !x.isArchived() && x.getList().getId().equals(listId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Neighbour card not in target list"));
        return n.getPosition();
    }

    public void archive(Long userId, Long cardId) {
        Long boardId = cardRepo.findBoardId(cardId).orElseThrow(() -> notFound("Card"));
        authorize(userId, boardId, Role.MEMBER);
        String title = locks.withLock(boardId, () -> tx.execute(s -> {
            Card c = loadActive(cardId);
            c.setArchived(true);
            cardRepo.saveAndFlush(c);
            return c.getTitle();
        }));
        ActivityRes act = activity.record(boardId, cardId, userId, "CARD_ARCHIVED", "Archived card \"" + title + "\"");
        ws.broadcast(boardId, "CARD_ARCHIVED", Map.of("cardId", cardId, "activity", act));
    }

    public CardRes restore(Long userId, Long cardId) {
        Long boardId = cardRepo.findBoardId(cardId).orElseThrow(() -> notFound("Card"));
        authorize(userId, boardId, Role.MEMBER);
        CardRes res = locks.withLock(boardId, () -> tx.execute(s -> {
            Card c = cardRepo.findByIdWithDetails(cardId).orElseThrow(() -> notFound("Card"));
            c.setArchived(false);
            return toRes(cardRepo.saveAndFlush(c));
        }));
        ActivityRes act = activity.record(boardId, cardId, userId, "CARD_RESTORED", "Restored card \"" + res.title() + "\"");
        ws.broadcast(boardId, "CARD_RESTORED", Map.of("card", res, "activity", act));
        return res;
    }

    public List<ActivityRes> cardActivity(Long userId, Long cardId) {
        Long boardId = cardRepo.findBoardId(cardId).orElseThrow(() -> notFound("Card"));
        authorize(userId, boardId, Role.VIEWER);
        return activity.cardActivity(cardId);
    }

    public List<CommentRes> listComments(Long userId, Long cardId) {
        Long boardId = cardRepo.findBoardId(cardId).orElseThrow(() -> notFound("Card"));
        authorize(userId, boardId, Role.VIEWER);
        return commentRepo.findByCardIdWithAuthor(cardId).stream()
                .map(cm -> new CommentRes(cm.getId(), cardId, cm.getAuthor().getId(),
                        cm.getAuthor().getName(), cm.getText(), cm.getCreatedAt()))
                .toList();
    }

    public CommentRes addComment(Long userId, Long cardId, CommentReq req) {
        Long boardId = cardRepo.findBoardId(cardId).orElseThrow(() -> notFound("Card"));
        authorize(userId, boardId, Role.MEMBER);
        CommentRes res = tx.execute(s -> {
            Card c = loadActive(cardId);
            User author = userRepo.findById(userId).orElseThrow(() -> notFound("User"));
            CardComment cm = new CardComment();
            cm.setCard(c);
            cm.setAuthor(author);
            cm.setText(req.text());
            CardComment saved = commentRepo.save(cm);
            return new CommentRes(saved.getId(), cardId, author.getId(), author.getName(), saved.getText(), saved.getCreatedAt());
        });
        ActivityRes act = activity.record(boardId, cardId, userId, "COMMENT_ADDED", "Commented on card #" + cardId);
        ws.broadcast(boardId, "COMMENT_ADDED", Map.of("comment", res, "activity", act));
        return res;
    }
}

package com.example.trello_clone.service;

import com.example.trello_clone.dto.Dtos.*;
import com.example.trello_clone.entity.*;
import com.example.trello_clone.repository.*;
import com.example.trello_clone.security.*;
import com.example.trello_clone.websocket.BoardWebSocketHandler;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

@Service
public class ListService {
    private static final double GAP = 1000.0;

    private final BoardListRepository listRepo;
    private final BoardRepository boardRepo;
    private final PermissionService perm;
    private final BoardLocks locks;
    private final ActivityService activity;
    private final BoardWebSocketHandler ws;
    private final TransactionTemplate tx;

    public ListService(BoardListRepository listRepo, BoardRepository boardRepo,
                       PermissionService perm, BoardLocks locks, ActivityService activity,
                       BoardWebSocketHandler ws, PlatformTransactionManager tm) {
        this.listRepo = listRepo;
        this.boardRepo = boardRepo;
        this.perm = perm;
        this.locks = locks;
        this.activity = activity;
        this.ws = ws;
        this.tx = new TransactionTemplate(tm);
    }

    private static ResponseStatusException notFound(String what) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, what + " not found");
    }

    private static ListRes toRes(BoardList l) {
        return new ListRes(l.getId(), l.getName(), l.getPosition(), l.isArchived());
    }

    public ListRes create(Long userId, Long boardId, NameReq req) {
        Long wsId = boardRepo.findWorkspaceId(boardId).orElseThrow(() -> notFound("Board"));
        perm.requireRole(userId, wsId, Role.MEMBER);
        ListRes res = locks.withLock(boardId, () -> tx.execute(s -> {
            Board board = boardRepo.findById(boardId).filter(b -> !b.isArchived())
                    .orElseThrow(() -> notFound("Board"));
            BoardList l = new BoardList();
            l.setBoard(board);
            l.setName(req.name());
            l.setPosition(listRepo.maxPosition(boardId) + GAP);
            return toRes(listRepo.saveAndFlush(l));
        }));
        ActivityRes act = activity.record(boardId, null, userId, "LIST_CREATED", "Created list \"" + res.name() + "\"");
        ws.broadcast(boardId, "LIST_CREATED", Map.of("list", res, "activity", act));
        return res;
    }

    public ListRes rename(Long userId, Long listId, NameReq req) {
        Long boardId = listRepo.findBoardId(listId).orElseThrow(() -> notFound("List"));
        Long wsId = boardRepo.findWorkspaceId(boardId).orElseThrow(() -> notFound("Board"));
        perm.requireRole(userId, wsId, Role.MEMBER);
        ListRes res = locks.withLock(boardId, () -> tx.execute(s -> {
            BoardList l = listRepo.findById(listId).filter(x -> !x.isArchived()).orElseThrow(() -> notFound("List"));
            l.setName(req.name());
            return toRes(listRepo.saveAndFlush(l));
        }));
        ActivityRes act = activity.record(boardId, null, userId, "LIST_RENAMED", "Renamed list to \"" + res.name() + "\"");
        ws.broadcast(boardId, "LIST_UPDATED", Map.of("list", res, "activity", act));
        return res;
    }

    public ListRes move(Long userId, Long listId, ListMoveReq req) {
        Long boardId = listRepo.findBoardId(listId).orElseThrow(() -> notFound("List"));
        Long wsId = boardRepo.findWorkspaceId(boardId).orElseThrow(() -> notFound("Board"));
        perm.requireRole(userId, wsId, Role.MEMBER);
        ListRes res = locks.withLock(boardId, () -> tx.execute(s -> {
            BoardList l = listRepo.findById(listId).filter(x -> !x.isArchived()).orElseThrow(() -> notFound("List"));
            if (listId.equals(req.prevListId()) || listId.equals(req.nextListId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "List cannot be its own neighbour");
            }
            Double prev = neighbourPos(req.prevListId(), boardId);
            Double next = neighbourPos(req.nextListId(), boardId);
            double pos;
            if (prev == null && next == null) pos = GAP;
            else if (next == null) pos = prev + GAP;
            else if (prev == null) pos = next / 2.0;
            else {
                if (prev > next) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "prev must be before next");
                pos = (prev + next) / 2.0;
            }
            l.setPosition(pos);
            return toRes(listRepo.saveAndFlush(l));
        }));
        ActivityRes act = activity.record(boardId, null, userId, "LIST_MOVED", "Reordered list \"" + res.name() + "\"");
        ws.broadcast(boardId, "LIST_MOVED", Map.of("list", res, "activity", act));
        return res;
    }

    private Double neighbourPos(Long listId, Long boardId) {
        if (listId == null) return null;
        BoardList n = listRepo.findById(listId)
                .filter(x -> !x.isArchived() && x.getBoard().getId().equals(boardId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Neighbour list not on this board"));
        return n.getPosition();
    }

    public void archive(Long userId, Long listId) {
        Long boardId = listRepo.findBoardId(listId).orElseThrow(() -> notFound("List"));
        Long wsId = boardRepo.findWorkspaceId(boardId).orElseThrow(() -> notFound("Board"));
        perm.requireRole(userId, wsId, Role.MEMBER);
        String name = locks.withLock(boardId, () -> tx.execute(s -> {
            BoardList l = listRepo.findById(listId).filter(x -> !x.isArchived()).orElseThrow(() -> notFound("List"));
            l.setArchived(true);
            listRepo.saveAndFlush(l);
            return l.getName();
        }));
        ActivityRes act = activity.record(boardId, null, userId, "LIST_ARCHIVED", "Archived list \"" + name + "\"");
        ws.broadcast(boardId, "LIST_ARCHIVED", Map.of("listId", listId, "activity", act));
    }

    public ListRes restore(Long userId, Long listId) {
        Long boardId = listRepo.findBoardId(listId).orElseThrow(() -> notFound("List"));
        Long wsId = boardRepo.findWorkspaceId(boardId).orElseThrow(() -> notFound("Board"));
        perm.requireRole(userId, wsId, Role.MEMBER);
        ListRes res = locks.withLock(boardId, () -> tx.execute(s -> {
            BoardList l = listRepo.findById(listId).orElseThrow(() -> notFound("List"));
            l.setArchived(false);
            return toRes(listRepo.saveAndFlush(l));
        }));
        ActivityRes act = activity.record(boardId, null, userId, "LIST_RESTORED", "Restored list \"" + res.name() + "\"");
        ws.broadcast(boardId, "LIST_RESTORED", Map.of("list", res, "activity", act));
        return res;
    }
}

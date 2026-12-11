package com.example.trello_clone.controller;

import com.example.trello_clone.dto.Dtos.*;
import com.example.trello_clone.entity.*;
import com.example.trello_clone.repository.*;
import com.example.trello_clone.security.PermissionService;
import com.example.trello_clone.service.ActivityService;
import com.example.trello_clone.service.CardService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
public class BoardController {
    private final BoardRepository boardRepo;
    private final WorkspaceRepository wsRepo;
    private final BoardListRepository listRepo;
    private final CardRepository cardRepo;
    private final PermissionService perm;
    private final ActivityService activity;

    public BoardController(BoardRepository boardRepo, WorkspaceRepository wsRepo,
                           BoardListRepository listRepo, CardRepository cardRepo,
                           PermissionService perm, ActivityService activity) {
        this.boardRepo = boardRepo;
        this.wsRepo = wsRepo;
        this.listRepo = listRepo;
        this.cardRepo = cardRepo;
        this.perm = perm;
        this.activity = activity;
    }

    private ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Board not found");
    }

    @PostMapping("/workspaces/{wsId}/boards")
    public ResponseEntity<BoardRes> create(@RequestAttribute("userId") Long userId, @PathVariable Long wsId,
                                           @Valid @RequestBody NameReq req) {
        perm.requireRole(userId, wsId, Role.ADMIN);
        Board b = new Board();
        b.setWorkspace(wsRepo.findById(wsId).orElseThrow(this::notFound));
        b.setName(req.name());
        boardRepo.save(b);
        return ResponseEntity.status(HttpStatus.CREATED).body(new BoardRes(b.getId(), b.getName(), b.isArchived()));
    }

    @GetMapping("/workspaces/{wsId}/boards")
    public List<BoardRes> list(@RequestAttribute("userId") Long userId, @PathVariable Long wsId,
                               @RequestParam(defaultValue = "false") boolean includeArchived) {
        perm.requireRole(userId, wsId, Role.VIEWER);
        List<Board> boards = includeArchived
                ? boardRepo.findByWorkspaceId(wsId)
                : boardRepo.findByWorkspaceIdAndArchivedFalse(wsId);
        return boards.stream()
                .map(b -> new BoardRes(b.getId(), b.getName(), b.isArchived()))
                .toList();
    }

    @GetMapping("/boards/{id}")
    public BoardView view(@RequestAttribute("userId") Long userId, @PathVariable Long id,
                          @RequestParam(defaultValue = "false") boolean includeArchived) {
        Long wsId = boardRepo.findWorkspaceId(id).orElseThrow(this::notFound);
        Role myRole = perm.requireRole(userId, wsId, Role.VIEWER);
        Board b = boardRepo.findById(id).orElseThrow(this::notFound);

        List<Card> cards = includeArchived ? cardRepo.findAllByBoard(id) : cardRepo.findActiveByBoard(id);
        Map<Long, List<CardRes>> byList = cards.stream()
                .collect(Collectors.groupingBy(c -> c.getList().getId(),
                        Collectors.mapping(CardService::toRes, Collectors.toList())));

        List<BoardList> rawLists = includeArchived
                ? listRepo.findByBoardIdOrderByPositionAscIdAsc(id)
                : listRepo.findByBoardIdAndArchivedFalseOrderByPositionAscIdAsc(id);

        List<ListView> lists = rawLists.stream()
                .map(l -> new ListView(l.getId(), l.getName(), l.getPosition(), l.isArchived(),
                        byList.getOrDefault(l.getId(), List.of())))
                .toList();

        return new BoardView(b.getId(), b.getName(), b.isArchived(), myRole, wsId, lists);
    }

    @PutMapping("/boards/{id}")
    public BoardRes rename(@RequestAttribute("userId") Long userId, @PathVariable Long id,
                           @Valid @RequestBody NameReq req) {
        perm.requireRole(userId, boardRepo.findWorkspaceId(id).orElseThrow(this::notFound), Role.ADMIN);
        Board b = boardRepo.findById(id).orElseThrow(this::notFound);
        b.setName(req.name());
        boardRepo.save(b);
        return new BoardRes(b.getId(), b.getName(), b.isArchived());
    }

    @DeleteMapping("/boards/{id}")
    public ResponseEntity<Void> archive(@RequestAttribute("userId") Long userId, @PathVariable Long id) {
        perm.requireRole(userId, boardRepo.findWorkspaceId(id).orElseThrow(this::notFound), Role.ADMIN);
        Board b = boardRepo.findById(id).orElseThrow(this::notFound);
        b.setArchived(true);
        boardRepo.save(b);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/boards/{id}/restore")
    public BoardRes restore(@RequestAttribute("userId") Long userId, @PathVariable Long id) {
        perm.requireRole(userId, boardRepo.findWorkspaceId(id).orElseThrow(this::notFound), Role.ADMIN);
        Board b = boardRepo.findById(id).orElseThrow(this::notFound);
        b.setArchived(false);
        boardRepo.save(b);
        return new BoardRes(b.getId(), b.getName(), b.isArchived());
    }

    @GetMapping("/boards/{id}/activity")
    public List<ActivityRes> activity(@RequestAttribute("userId") Long userId, @PathVariable Long id) {
        perm.requireRole(userId, boardRepo.findWorkspaceId(id).orElseThrow(this::notFound), Role.VIEWER);
        return activity.boardActivity(id);
    }
}

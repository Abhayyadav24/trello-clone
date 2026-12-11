package com.example.trello_clone.controller;

import com.example.trello_clone.dto.Dtos.*;
import com.example.trello_clone.service.CardService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
public class CardController {
    private final CardService service;

    public CardController(CardService service) {
        this.service = service;
    }

    @PostMapping("/lists/{listId}/cards")
    public ResponseEntity<CardRes> create(@RequestAttribute("userId") Long userId, @PathVariable Long listId,
                                          @Valid @RequestBody CardCreateReq req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.create(userId, listId, req));
    }

    @PutMapping("/cards/{id}")
    public CardRes update(@RequestAttribute("userId") Long userId, @PathVariable Long id,
                          @Valid @RequestBody CardUpdateReq req) {
        return service.update(userId, id, req);
    }

    @PostMapping("/cards/{id}/move")
    public CardRes move(@RequestAttribute("userId") Long userId, @PathVariable Long id,
                        @Valid @RequestBody MoveReq req) {
        return service.move(userId, id, req);
    }

    @DeleteMapping("/cards/{id}")
    public ResponseEntity<Void> archive(@RequestAttribute("userId") Long userId, @PathVariable Long id) {
        service.archive(userId, id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/cards/{id}/restore")
    public CardRes restore(@RequestAttribute("userId") Long userId, @PathVariable Long id) {
        return service.restore(userId, id);
    }

    @GetMapping("/cards/{id}/activity")
    public List<ActivityRes> activity(@RequestAttribute("userId") Long userId, @PathVariable Long id) {
        return service.cardActivity(userId, id);
    }

    @GetMapping("/cards/{id}/comments")
    public List<CommentRes> comments(@RequestAttribute("userId") Long userId, @PathVariable Long id) {
        return service.listComments(userId, id);
    }

    @PostMapping("/cards/{id}/comments")
    public ResponseEntity<CommentRes> addComment(@RequestAttribute("userId") Long userId, @PathVariable Long id,
                                                 @Valid @RequestBody CommentReq req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.addComment(userId, id, req));
    }
}

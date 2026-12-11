package com.example.trello_clone.controller;

import com.example.trello_clone.dto.Dtos.*;
import com.example.trello_clone.service.ListService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class ListController {
    private final ListService service;

    public ListController(ListService service) {
        this.service = service;
    }

    @PostMapping("/boards/{boardId}/lists")
    public ResponseEntity<ListRes> create(@RequestAttribute("userId") Long userId, @PathVariable Long boardId,
                                          @Valid @RequestBody NameReq req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.create(userId, boardId, req));
    }

    @PutMapping("/lists/{id}")
    public ListRes rename(@RequestAttribute("userId") Long userId, @PathVariable Long id,
                          @Valid @RequestBody NameReq req) {
        return service.rename(userId, id, req);
    }

    @PostMapping("/lists/{id}/move")
    public ListRes move(@RequestAttribute("userId") Long userId, @PathVariable Long id,
                        @RequestBody ListMoveReq req) {
        return service.move(userId, id, req);
    }

    @DeleteMapping("/lists/{id}")
    public ResponseEntity<Void> archive(@RequestAttribute("userId") Long userId, @PathVariable Long id) {
        service.archive(userId, id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/lists/{id}/restore")
    public ListRes restore(@RequestAttribute("userId") Long userId, @PathVariable Long id) {
        return service.restore(userId, id);
    }
}

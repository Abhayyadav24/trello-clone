package com.example.trello_clone.dto;

import com.example.trello_clone.entity.Role;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public class Dtos {
    public record WorkspaceReq(@NotBlank String name) {}
    public record WorkspaceRes(Long id, String name, Role role) {}

    public record AddMemberReq(@NotBlank @Email String email, @NotNull Role role) {}
    public record UpdateRoleReq(@NotNull Role role) {}
    public record MemberRes(Long userId, String email, String name, Role role) {}

    public record CreateInviteReq(@NotNull Role role, Integer ttlHours) {}
    public record InviteRes(String token, Role role, Instant expiresAt, String workspaceName) {}

    public record NameReq(@NotBlank String name) {}
    public record BoardRes(Long id, String name, boolean archived) {}
    public record ListRes(Long id, String name, double position, boolean archived) {}
    public record ListMoveReq(Long prevListId, Long nextListId) {}

    public record CardCreateReq(@NotBlank String title, String description, Long assigneeId, String labels, LocalDate dueDate) {}
    public record CardUpdateReq(@NotBlank String title, String description, @NotNull Long version,
                                Long assigneeId, String labels, LocalDate dueDate) {}
    public record MoveReq(@NotNull Long targetListId, Long prevCardId, Long nextCardId) {}
    public record CardRes(Long id, Long listId, String title, String description, double position,
                          Long version, boolean archived, Long assigneeId, String assigneeName,
                          String labels, LocalDate dueDate) {}

    public record ListView(Long id, String name, double position, boolean archived, List<CardRes> cards) {}
    public record BoardView(Long id, String name, boolean archived, Role myRole, Long workspaceId, List<ListView> lists) {}

    public record ActivityRes(Long id, Long boardId, Long cardId, String actorName, String action, String details, Instant createdAt) {}
    public record CommentReq(@NotBlank String text) {}
    public record CommentRes(Long id, Long cardId, Long authorId, String authorName, String text, Instant createdAt) {}
}

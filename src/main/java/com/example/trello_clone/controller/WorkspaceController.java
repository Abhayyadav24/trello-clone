package com.example.trello_clone.controller;

import com.example.trello_clone.dto.Dtos.*;
import com.example.trello_clone.entity.*;
import com.example.trello_clone.repository.*;
import com.example.trello_clone.security.PermissionService;
import com.example.trello_clone.websocket.BoardWebSocketHandler;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

@RestController
public class WorkspaceController {
    private final WorkspaceRepository wsRepo;
    private final MembershipRepository memRepo;
    private final UserRepository userRepo;
    private final WorkspaceInviteRepository inviteRepo;
    private final PermissionService perm;
    private final BoardWebSocketHandler wsHandler;

    public WorkspaceController(WorkspaceRepository wsRepo, MembershipRepository memRepo,
                               UserRepository userRepo, WorkspaceInviteRepository inviteRepo,
                               PermissionService perm, BoardWebSocketHandler wsHandler) {
        this.wsRepo = wsRepo;
        this.memRepo = memRepo;
        this.userRepo = userRepo;
        this.inviteRepo = inviteRepo;
        this.perm = perm;
        this.wsHandler = wsHandler;
    }

    @PostMapping("/workspaces")
    @Transactional
    public ResponseEntity<WorkspaceRes> create(@RequestAttribute("userId") Long userId,
                                               @Valid @RequestBody WorkspaceReq req) {
        Workspace ws = new Workspace();
        ws.setName(req.name());
        wsRepo.save(ws);
        Membership m = new Membership();
        m.setUser(userRepo.getReferenceById(userId));
        m.setWorkspace(ws);
        m.setRole(Role.OWNER);
        memRepo.save(m);
        return ResponseEntity.status(HttpStatus.CREATED).body(new WorkspaceRes(ws.getId(), ws.getName(), Role.OWNER));
    }

    @GetMapping("/workspaces")
    public List<WorkspaceRes> mine(@RequestAttribute("userId") Long userId) {
        return memRepo.findActiveByUser(userId).stream()
                .map(m -> new WorkspaceRes(m.getWorkspace().getId(), m.getWorkspace().getName(), m.getRole()))
                .toList();
    }

    @PostMapping("/workspaces/{id}/members")
    public ResponseEntity<MemberRes> addMember(@RequestAttribute("userId") Long userId,
                                               @PathVariable Long id,
                                               @Valid @RequestBody AddMemberReq req) {
        perm.requireRole(userId, id, Role.ADMIN);
        if (req.role() == Role.OWNER) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot add another OWNER");
        }
        Workspace ws = wsRepo.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Workspace not found"));
        User user = userRepo.findByEmail(req.email())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No user with that email"));
        if (memRepo.findByUserIdAndWorkspaceId(user.getId(), id).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Already a member");
        }
        Membership m = new Membership();
        m.setUser(user);
        m.setWorkspace(ws);
        m.setRole(req.role());
        memRepo.save(m);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new MemberRes(user.getId(), user.getEmail(), user.getName(), req.role()));
    }

    @PutMapping("/workspaces/{id}/members/{memberUserId}")
    @Transactional
    public MemberRes updateRole(@RequestAttribute("userId") Long userId,
                                @PathVariable Long id,
                                @PathVariable Long memberUserId,
                                @Valid @RequestBody UpdateRoleReq req) {
        perm.requireRole(userId, id, Role.ADMIN);
        if (req.role() == Role.OWNER) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot assign OWNER role");
        }
        Membership m = memRepo.findByUserIdAndWorkspaceId(memberUserId, id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Member not found"));
        if (m.getRole() == Role.OWNER) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot change OWNER role");
        }
        m.setRole(req.role());
        memRepo.save(m);
        User u = m.getUser();
        return new MemberRes(u.getId(), u.getEmail(), u.getName(), m.getRole());
    }

    @DeleteMapping("/workspaces/{id}/members/{memberUserId}")
    @Transactional
    public ResponseEntity<Void> removeMember(@RequestAttribute("userId") Long userId,
                                             @PathVariable Long id,
                                             @PathVariable Long memberUserId) {
        perm.requireRole(userId, id, Role.ADMIN);
        Membership m = memRepo.findByUserIdAndWorkspaceId(memberUserId, id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Member not found"));
        if (m.getRole() == Role.OWNER) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot remove OWNER");
        }
        memRepo.delete(m);
        wsHandler.closeUserSessions(memberUserId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/workspaces/{id}/members")
    public List<MemberRes> members(@RequestAttribute("userId") Long userId, @PathVariable Long id) {
        perm.requireRole(userId, id, Role.VIEWER);
        return memRepo.findByWorkspaceWithUser(id).stream()
                .map(m -> new MemberRes(m.getUser().getId(), m.getUser().getEmail(), m.getUser().getName(), m.getRole()))
                .toList();
    }

    @PostMapping("/workspaces/{id}/invites")
    @Transactional
    public ResponseEntity<InviteRes> createInvite(@RequestAttribute("userId") Long userId,
                                                  @PathVariable Long id,
                                                  @Valid @RequestBody CreateInviteReq req) {
        perm.requireRole(userId, id, Role.ADMIN);
        if (req.role() == Role.OWNER) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot invite as OWNER");
        }
        Workspace ws = wsRepo.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Workspace not found"));
        int hours = (req.ttlHours() != null && req.ttlHours() > 0) ? req.ttlHours() : 24;
        WorkspaceInvite invite = new WorkspaceInvite();
        invite.setToken(UUID.randomUUID().toString());
        invite.setWorkspace(ws);
        invite.setRole(req.role());
        invite.setExpiresAt(Instant.now().plus(hours, ChronoUnit.HOURS));
        inviteRepo.save(invite);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new InviteRes(invite.getToken(), invite.getRole(), invite.getExpiresAt(), ws.getName()));
    }

    @PostMapping("/invites/{token}/accept")
    @Transactional
    public ResponseEntity<WorkspaceRes> acceptInvite(@RequestAttribute("userId") Long userId,
                                                     @PathVariable String token) {
        WorkspaceInvite invite = inviteRepo.findByTokenWithWorkspace(token)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Invite not found"));
        if (invite.isAccepted()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invite already used");
        }
        if (invite.getExpiresAt().isBefore(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.GONE, "Invite expired");
        }
        Workspace ws = invite.getWorkspace();
        if (memRepo.findByUserIdAndWorkspaceId(userId, ws.getId()).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Already a member");
        }
        Membership m = new Membership();
        m.setUser(userRepo.getReferenceById(userId));
        m.setWorkspace(ws);
        m.setRole(invite.getRole());
        memRepo.save(m);
        invite.setAccepted(true);
        inviteRepo.save(invite);
        return ResponseEntity.ok(new WorkspaceRes(ws.getId(), ws.getName(), invite.getRole()));
    }

    @DeleteMapping("/workspaces/{id}")
    public ResponseEntity<Void> archive(@RequestAttribute("userId") Long userId, @PathVariable Long id) {
        perm.requireRole(userId, id, Role.OWNER);
        Workspace ws = wsRepo.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Workspace not found"));
        ws.setArchived(true);
        wsRepo.save(ws);
        return ResponseEntity.noContent().build();
    }
}

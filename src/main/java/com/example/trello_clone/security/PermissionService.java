package com.example.trello_clone.security;

import com.example.trello_clone.entity.Membership;
import com.example.trello_clone.entity.Role;
import com.example.trello_clone.repository.MembershipRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PermissionService {
    private final MembershipRepository repo;

    public PermissionService(MembershipRepository repo) {
        this.repo = repo;
    }

    public Role requireRole(Long userId, Long workspaceId, Role minRole) {
        Membership m = repo.findByUserIdAndWorkspaceId(userId, workspaceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "Not a member of this workspace"));
        if (!m.getRole().atLeast(minRole)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Requires role " + minRole + " or higher");
        }
        return m.getRole();
    }

    public boolean hasRole(Long userId, Long workspaceId, Role minRole) {
        return repo.findByUserIdAndWorkspaceId(userId, workspaceId)
                .map(m -> m.getRole().atLeast(minRole))
                .orElse(false);
    }
}

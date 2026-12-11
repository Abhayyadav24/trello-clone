package com.example.trello_clone.repository;

import com.example.trello_clone.entity.Workspace;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WorkspaceRepository extends JpaRepository<Workspace, Long> {}

package com.example.trello_clone.entity;

import jakarta.persistence.*;

@Entity
public class BoardList {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    private Board board;

    private String name;

    private double position;

    private boolean archived = false;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Board getBoard() { return board; }
    public void setBoard(Board board) { this.board = board; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public double getPosition() { return position; }
    public void setPosition(double position) { this.position = position; }

    public boolean isArchived() { return archived; }
    public void setArchived(boolean archived) { this.archived = archived; }
}

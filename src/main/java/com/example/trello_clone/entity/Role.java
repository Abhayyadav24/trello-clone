package com.example.trello_clone.entity;

public enum Role {
    VIEWER, MEMBER, ADMIN, OWNER;

    public boolean atLeast(Role min) {
        return this.ordinal() >= min.ordinal();
    }
}

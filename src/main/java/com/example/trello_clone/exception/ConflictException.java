package com.example.trello_clone.exception;

public class ConflictException extends RuntimeException {
    private final Object latest;

    public ConflictException(Object latest) {
        super("Version conflict");
        this.latest = latest;
    }

    public Object getLatest() {
        return latest;
    }
}

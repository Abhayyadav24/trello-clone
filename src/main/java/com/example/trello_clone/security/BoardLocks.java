package com.example.trello_clone.security;

import org.springframework.stereotype.Component;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

@Component
public class BoardLocks {
    private final ConcurrentHashMap<Long, ReentrantLock> locks = new ConcurrentHashMap<>();

    public <T> T withLock(Long boardId, Supplier<T> action) {
        ReentrantLock lock = locks.computeIfAbsent(boardId, id -> new ReentrantLock());
        lock.lock();
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }

    public void run(Long boardId, Runnable action) {
        withLock(boardId, () -> {
            action.run();
            return null;
        });
    }
}

package com.example.trello_clone.websocket;

import com.example.trello_clone.entity.Role;
import com.example.trello_clone.repository.BoardRepository;
import com.example.trello_clone.security.PermissionService;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class BoardWebSocketHandler extends TextWebSocketHandler {

    private final ObjectMapper mapper;
    private final BoardRepository boardRepo;
    private final PermissionService perm;

    private final ConcurrentHashMap<Long, Set<WebSocketSession>> boardRooms = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> sessionBoard = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Set<WebSocketSession>> userSessions = new ConcurrentHashMap<>();

    public BoardWebSocketHandler(ObjectMapper mapper, BoardRepository boardRepo, PermissionService perm) {
        this.mapper = mapper;
        this.boardRepo = boardRepo;
        this.perm = perm;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        Long userId = (Long) session.getAttributes().get("userId");
        if (userId != null) {
            userSessions.computeIfAbsent(userId, k -> ConcurrentHashMap.newKeySet()).add(session);
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        Long userId = (Long) session.getAttributes().get("userId");
        String userName = (String) session.getAttributes().get("userName");
        if (userId == null) return;

        JsonNode root;
        try {
            root = mapper.readTree(message.getPayload());
        } catch (Exception e) {
            send(session, Map.of("type", "ERROR", "message", "Invalid JSON"));
            return;
        }

        String type = root.path("type").asString("");
        switch (type) {
            case "PING" -> send(session, Map.of("type", "PONG"));
            case "JOIN" -> {
                if (!root.has("boardId") || !root.get("boardId").isNumber()) {
                    send(session, Map.of("type", "ERROR", "message", "Missing boardId"));
                    return;
                }
                long boardId = root.get("boardId").asLong();
                if (!hasBoardRole(userId, boardId, Role.VIEWER)) {
                    send(session, Map.of("type", "ERROR", "message", "Forbidden"));
                    return;
                }
                leaveCurrentRoom(session);
                boardRooms.computeIfAbsent(boardId, k -> ConcurrentHashMap.newKeySet()).add(session);
                sessionBoard.put(session.getId(), boardId);
                broadcastPresence(boardId);
            }
            case "LEAVE" -> leaveCurrentRoom(session);
            case "EDITING" -> {
                Long boardId = sessionBoard.get(session.getId());
                if (boardId == null || !hasBoardRole(userId, boardId, Role.MEMBER)) {
                    send(session, Map.of("type", "ERROR", "message", "Forbidden"));
                    return;
                }
                Long cardId = root.has("cardId") && root.get("cardId").isNumber() ? root.get("cardId").asLong() : null;
                boolean editing = root.path("editing").asBoolean(false);
                if (cardId != null) {
                    broadcastRaw(boardId, Map.of(
                            "type", "USER_EDITING",
                            "boardId", boardId,
                            "cardId", cardId,
                            "userId", userId,
                            "userName", userName != null ? userName : "User",
                            "editing", editing
                    ));
                }
            }
            default -> send(session, Map.of("type", "ERROR", "message", "Unknown message type"));
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Long userId = (Long) session.getAttributes().get("userId");
        if (userId != null) {
            Set<WebSocketSession> set = userSessions.get(userId);
            if (set != null) {
                set.remove(session);
                if (set.isEmpty()) userSessions.remove(userId, set);
            }
        }
        leaveCurrentRoom(session);
    }

    public void broadcast(Long boardId, String eventType, Object data) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", eventType);
        payload.put("boardId", boardId);
        payload.put("data", data);
        broadcastRaw(boardId, payload);
    }

    public void closeUserSessions(Long userId) {
        Set<WebSocketSession> sessions = userSessions.remove(userId);
        if (sessions == null) return;
        for (WebSocketSession s : new ArrayList<>(sessions)) {
            leaveCurrentRoom(s);
            try {
                if (s.isOpen()) {
                    s.close(CloseStatus.POLICY_VIOLATION);
                }
            } catch (IOException ignored) {
            }
        }
    }

    private boolean hasBoardRole(Long userId, Long boardId, Role minRole) {
        return boardRepo.findWorkspaceId(boardId)
                .map(wsId -> perm.hasRole(userId, wsId, minRole))
                .orElse(false);
    }

    private void leaveCurrentRoom(WebSocketSession session) {
        Long prevBoard = sessionBoard.remove(session.getId());
        if (prevBoard != null) {
            Set<WebSocketSession> room = boardRooms.get(prevBoard);
            if (room != null) {
                room.remove(session);
                broadcastPresence(prevBoard);
            }
        }
    }

    private void broadcastPresence(Long boardId) {
        Set<WebSocketSession> room = boardRooms.get(boardId);
        if (room == null) return;
        Map<Long, String> uniqueUsers = new LinkedHashMap<>();
        for (WebSocketSession s : room) {
            if (s.isOpen()) {
                Long uid = (Long) s.getAttributes().get("userId");
                String uname = (String) s.getAttributes().get("userName");
                if (uid != null) uniqueUsers.put(uid, uname != null ? uname : "User");
            }
        }
        List<Map<String, Object>> users = uniqueUsers.entrySet().stream()
                .map(e -> Map.<String, Object>of("id", e.getKey(), "name", e.getValue()))
                .toList();
        broadcastRaw(boardId, Map.of("type", "PRESENCE", "boardId", boardId, "users", users));
    }

    private void broadcastRaw(Long boardId, Object payload) {
        Set<WebSocketSession> room = boardRooms.get(boardId);
        if (room == null || room.isEmpty()) return;
        String json;
        try {
            json = mapper.writeValueAsString(payload);
        } catch (Exception e) {
            return;
        }
        TextMessage msg = new TextMessage(json);
        for (WebSocketSession s : new ArrayList<>(room)) {
            if (s.isOpen()) {
                sendText(s, msg);
            } else {
                room.remove(s);
            }
        }
    }

    private void send(WebSocketSession session, Object payload) {
        try {
            sendText(session, new TextMessage(mapper.writeValueAsString(payload)));
        } catch (Exception ignored) {
        }
    }

    private void sendText(WebSocketSession session, TextMessage msg) {
        synchronized (session) {
            try {
                if (session.isOpen()) {
                    session.sendMessage(msg);
                }
            } catch (IOException ignored) {
            }
        }
    }
}

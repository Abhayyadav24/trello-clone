package com.example.trello_clone;

import com.example.trello_clone.dto.Dtos.*;
import com.example.trello_clone.entity.*;
import com.example.trello_clone.exception.ConflictException;
import com.example.trello_clone.repository.*;
import com.example.trello_clone.service.CardService;
import com.example.trello_clone.service.ListService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ConcurrencyAndWebSocketTest {

    @LocalServerPort int port;

    @Autowired UserRepository userRepo;
    @Autowired AuthTokenRepository tokenRepo;
    @Autowired WorkspaceRepository wsRepo;
    @Autowired MembershipRepository memRepo;
    @Autowired BoardRepository boardRepo;
    @Autowired BoardListRepository listRepo;
    @Autowired CardRepository cardRepo;
    @Autowired CardService cardService;
    @Autowired ListService listService;
    @Autowired BCryptPasswordEncoder encoder;

    private record Fixture(User owner, User member, String ownerToken, String memberToken, Workspace ws, Board board, BoardList list1, BoardList list2) {}

    private Fixture createFixture() {
        String tag = String.valueOf(System.nanoTime());
        User owner = new User();
        owner.setEmail("c_owner_" + tag + "@test.com");
        owner.setName("Owner");
        owner.setPasswordHash(encoder.encode("pass123"));
        userRepo.save(owner);

        User member = new User();
        member.setEmail("c_member_" + tag + "@test.com");
        member.setName("Member");
        member.setPasswordHash(encoder.encode("pass123"));
        userRepo.save(member);

        AuthToken ownerTok = new AuthToken();
        ownerTok.setToken(UUID.randomUUID().toString());
        ownerTok.setUser(owner);
        tokenRepo.save(ownerTok);

        AuthToken tok = new AuthToken();
        tok.setToken(UUID.randomUUID().toString());
        tok.setUser(member);
        tokenRepo.save(tok);

        Workspace ws = new Workspace();
        ws.setName("Concurrency WS");
        wsRepo.save(ws);

        Membership m1 = new Membership();
        m1.setUser(owner); m1.setWorkspace(ws); m1.setRole(Role.OWNER);
        memRepo.save(m1);

        Membership m2 = new Membership();
        m2.setUser(member); m2.setWorkspace(ws); m2.setRole(Role.MEMBER);
        memRepo.save(m2);

        Board board = new Board();
        board.setWorkspace(ws); board.setName("Board 1");
        boardRepo.save(board);

        ListRes l1 = listService.create(owner.getId(), board.getId(), new NameReq("List 1"));
        ListRes l2 = listService.create(owner.getId(), board.getId(), new NameReq("List 2"));

        return new Fixture(owner, member, ownerTok.getToken(), tok.getToken(), ws, board,
                listRepo.findById(l1.id()).orElseThrow(),
                listRepo.findById(l2.id()).orElseThrow());
    }

    @Test
    void concurrentCardUpdatesProduceOneSuccessAndOneConflict() throws Exception {
        Fixture f = createFixture();
        CardRes created = cardService.create(f.owner.getId(), f.list1.getId(),
                new CardCreateReq("Initial", "d", null, null, null));

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    cardService.update(f.owner.getId(), created.id(),
                            new CardUpdateReq("Edit-" + idx, "d", created.version(), null, null, null));
                    successes.incrementAndGet();
                } catch (ConflictException e) {
                    conflicts.incrementAndGet();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
        }

        ready.await(5, TimeUnit.SECONDS);
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));

        assertEquals(1, successes.get(), "Exactly one update should succeed");
        assertEquals(1, conflicts.get(), "Second concurrent update must get 409 conflict");
    }

    @Test
    void concurrentCardMovesSerializeCleanlyViaBoardLock() throws Exception {
        Fixture f = createFixture();
        CardRes c1 = cardService.create(f.owner.getId(), f.list1.getId(), new CardCreateReq("C1", "", null, null, null));
        CardRes c2 = cardService.create(f.owner.getId(), f.list1.getId(), new CardCreateReq("C2", "", null, null, null));
        CardRes c3 = cardService.create(f.owner.getId(), f.list2.getId(), new CardCreateReq("C3", "", null, null, null));
        CardRes c4 = cardService.create(f.owner.getId(), f.list2.getId(), new CardCreateReq("C4", "", null, null, null));

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);

        Future<?> f1 = pool.submit(() -> {
            ready.countDown();
            start.await();
            cardService.move(f.owner.getId(), c3.id(), new MoveReq(f.list1.getId(), c1.id(), c2.id()));
            return null;
        });
        Future<?> f2 = pool.submit(() -> {
            ready.countDown();
            start.await();
            cardService.move(f.member.getId(), c4.id(), new MoveReq(f.list1.getId(), c1.id(), c2.id()));
            return null;
        });

        ready.await(5, TimeUnit.SECONDS);
        start.countDown();
        f1.get(10, TimeUnit.SECONDS);
        f2.get(10, TimeUnit.SECONDS);
        pool.shutdown();

        List<Card> boardCards = cardRepo.findActiveByBoard(f.board.getId());
        assertEquals(4, boardCards.size());
        assertTrue(boardCards.stream().allMatch(c -> c.getList().getId().equals(f.list1.getId())));
    }

    @Test
    void websocketAuthBroadcastAndCloseOnRemove() throws Exception {
        Fixture f = createFixture();
        StandardWebSocketClient client = new StandardWebSocketClient();

        // Missing token fails handshake
        CompletableFuture<WebSocketSession> unauthFuture = client.execute(
                new TextWebSocketHandler(), new WebSocketHttpHeaders(),
                URI.create("ws://localhost:" + port + "/ws"));
        assertThrows(ExecutionException.class, () -> unauthFuture.get(5, TimeUnit.SECONDS));

        // Valid token connects, joins board, receives broadcast, and closes on member removal
        BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        CountDownLatch closedLatch = new CountDownLatch(1);

        WebSocketSession session = client.execute(new TextWebSocketHandler() {
            @Override
            protected void handleTextMessage(WebSocketSession session, TextMessage message) {
                messages.offer(message.getPayload());
            }

            @Override
            public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
                closedLatch.countDown();
            }
        }, new WebSocketHttpHeaders(), URI.create("ws://localhost:" + port + "/ws?token=" + f.memberToken)).get(5, TimeUnit.SECONDS);

        session.sendMessage(new TextMessage("{\"type\":\"JOIN\",\"boardId\":" + f.board.getId() + "}"));
        String presence = messages.poll(5, TimeUnit.SECONDS);
        assertNotNull(presence);
        assertTrue(presence.contains("PRESENCE"));

        cardService.create(f.owner.getId(), f.list1.getId(), new CardCreateReq("Live Card", "", null, null, null));
        String broadcast = messages.poll(5, TimeUnit.SECONDS);
        assertNotNull(broadcast);
        assertTrue(broadcast.contains("CARD_CREATED"));
        assertTrue(broadcast.contains("Live Card"));

        // Remove member via REST API -> server must immediately close their WebSocket session
        java.net.http.HttpClient http = java.net.http.HttpClient.newHttpClient();
        java.net.http.HttpRequest delReq = java.net.http.HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/workspaces/" + f.ws.getId() + "/members/" + f.member.getId()))
                .header("Authorization", "Bearer " + f.ownerToken)
                .DELETE()
                .build();
        java.net.http.HttpResponse<String> delRes = http.send(delReq, java.net.http.HttpResponse.BodyHandlers.ofString());
        assertEquals(204, delRes.statusCode());
        assertTrue(closedLatch.await(5, TimeUnit.SECONDS), "WebSocket session must close immediately when member is removed");
    }
}

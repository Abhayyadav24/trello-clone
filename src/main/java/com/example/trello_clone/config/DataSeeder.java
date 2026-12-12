package com.example.trello_clone.config;

import com.example.trello_clone.entity.*;
import com.example.trello_clone.repository.*;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

@Component
public class DataSeeder implements CommandLineRunner {

    private final UserRepository userRepo;
    private final WorkspaceRepository wsRepo;
    private final MembershipRepository memRepo;
    private final BoardRepository boardRepo;
    private final BoardListRepository listRepo;
    private final CardRepository cardRepo;
    private final BCryptPasswordEncoder encoder;

    public DataSeeder(UserRepository userRepo, WorkspaceRepository wsRepo,
                      MembershipRepository memRepo, BoardRepository boardRepo,
                      BoardListRepository listRepo, CardRepository cardRepo,
                      BCryptPasswordEncoder encoder) {
        this.userRepo = userRepo;
        this.wsRepo = wsRepo;
        this.memRepo = memRepo;
        this.boardRepo = boardRepo;
        this.listRepo = listRepo;
        this.cardRepo = cardRepo;
        this.encoder = encoder;
    }

    @Override
    @Transactional
    public void run(String... args) {
        if (userRepo.existsByEmail("owner@demo.com")) {
            return;
        }

        User owner = createUser("owner@demo.com", "Demo Owner");
        User admin = createUser("admin@demo.com", "Demo Admin");
        User member = createUser("member@demo.com", "Demo Member");
        User viewer = createUser("viewer@demo.com", "Demo Viewer");

        Workspace ws = new Workspace();
        ws.setName("Demo Engineering");
        wsRepo.save(ws);

        addMember(owner, ws, Role.OWNER);
        addMember(admin, ws, Role.ADMIN);
        addMember(member, ws, Role.MEMBER);
        addMember(viewer, ws, Role.VIEWER);

        Board board = new Board();
        board.setWorkspace(ws);
        board.setName("Sprint Board");
        boardRepo.save(board);

        BoardList todo = createList(board, "To Do", 1000.0);
        BoardList doing = createList(board, "In Progress", 2000.0);
        BoardList done = createList(board, "Done", 3000.0);

        createCard(todo, "Design database schema", "Normalize Workspace, Board, List, Card tables", 1000.0, owner, "backend,db", LocalDate.now().plusDays(2));
        createCard(todo, "Write RBAC integration tests", "Verify Viewer 403 and non-member isolation", 2000.0, member, "testing,security", LocalDate.now().minusDays(1));
        createCard(doing, "Implement per-board locking", "ReentrantLock outside TransactionTemplate", 1000.0, admin, "concurrency,backend", LocalDate.now().plusDays(4));
        createCard(done, "Set up BCrypt token auth", "OncePerRequestFilter + AuthToken table", 1000.0, owner, "auth", null);
    }

    private User createUser(String email, String name) {
        User u = new User();
        u.setEmail(email);
        u.setName(name);
        u.setPasswordHash(encoder.encode("demo123"));
        return userRepo.save(u);
    }

    private void addMember(User user, Workspace ws, Role role) {
        Membership m = new Membership();
        m.setUser(user);
        m.setWorkspace(ws);
        m.setRole(role);
        memRepo.save(m);
    }

    private BoardList createList(Board board, String name, double pos) {
        BoardList l = new BoardList();
        l.setBoard(board);
        l.setName(name);
        l.setPosition(pos);
        return listRepo.save(l);
    }

    private void createCard(BoardList list, String title, String desc, double pos,
                            User assignee, String labels, LocalDate dueDate) {
        Card c = new Card();
        c.setList(list);
        c.setTitle(title);
        c.setDescription(desc);
        c.setPosition(pos);
        c.setAssignee(assignee);
        c.setLabels(labels);
        c.setDueDate(dueDate);
        cardRepo.save(c);
    }
}

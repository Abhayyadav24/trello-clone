// 50-client concurrent WebSocket + REST load test (Node 22+ native fetch & WebSocket)
// Usage: node load-test/load-test.mjs [http://localhost:8080]

const BASE = (process.argv[2] || "http://localhost:8080").replace(/\/+$/, "");
const WS_BASE = BASE.replace(/^http/i, "ws");
const NUM_CLIENTS = 50;
const OPS_PER_CLIENT = 4;

async function api(method, path, token, body) {
  const headers = {};
  if (token) headers["Authorization"] = `Bearer ${token}`;
  if (body !== undefined) headers["Content-Type"] = "application/json";
  const t0 = performance.now();
  const res = await fetch(`${BASE}${path}`, {
    method,
    headers,
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  const latencyMs = performance.now() - t0;
  const text = await res.text();
  let data = null;
  if (text) {
    try { data = JSON.parse(text); } catch { data = text; }
  }
  return { status: res.status, data, latencyMs };
}

async function registerAndLogin(email, name) {
  await api("POST", "/auth/register", null, { email, password: "secret123", name });
  const login = await api("POST", "/auth/login", null, { email, password: "secret123" });
  if (login.status !== 200 || !login.data?.token) {
    throw new Error(`Login failed for ${email}: ${login.status}`);
  }
  return login.data.token;
}

function sortBoard(board) {
  board.lists.sort((a, b) => a.position - b.position || a.id - b.id);
  for (const l of board.lists) {
    l.cards.sort((a, b) => a.position - b.position || a.id - b.id);
  }
}

function applyWsEvent(board, msg) {
  const d = msg.data || {};
  if (msg.type === "CARD_CREATED" || msg.type === "CARD_UPDATED" || msg.type === "CARD_MOVED" || msg.type === "CARD_RESTORED") {
    const card = d.card;
    if (!card) return;
    for (const l of board.lists) {
      l.cards = l.cards.filter((c) => c.id !== card.id);
    }
    const target = board.lists.find((l) => l.id === card.listId);
    if (target && !card.archived) target.cards.push(card);
    sortBoard(board);
  } else if (msg.type === "CARD_ARCHIVED") {
    for (const l of board.lists) {
      l.cards = l.cards.filter((c) => c.id !== d.cardId);
    }
  } else if (msg.type === "LIST_CREATED" || msg.type === "LIST_UPDATED" || msg.type === "LIST_MOVED" || msg.type === "LIST_RESTORED") {
    const listDto = d.list;
    if (!listDto) return;
    const existing = board.lists.find((l) => l.id === listDto.id);
    if (existing) {
      existing.name = listDto.name;
      existing.position = listDto.position;
      existing.archived = listDto.archived;
    } else if (!listDto.archived) {
      board.lists.push({ ...listDto, cards: [] });
    }
    sortBoard(board);
  }
}

function canonicalSignature(board) {
  sortBoard(board);
  return JSON.stringify(
    board.lists
      .filter((l) => !l.archived)
      .map((l) => ({
        id: l.id,
        name: l.name,
        position: Number(l.position.toFixed(9)),
        cards: l.cards
          .filter((c) => !c.archived)
          .map((c) => ({
            id: c.id,
            listId: c.listId,
            title: c.title,
            position: Number(c.position.toFixed(9)),
            version: c.version,
          })),
      }))
  );
}

function connectClientWs(token, boardId, initialBoard) {
  return new Promise((resolve, reject) => {
    const mirror = structuredClone(initialBoard);
    let wsEvents = 0;
    const ws = new WebSocket(`${WS_BASE}/ws?token=${encodeURIComponent(token)}`);
    const timer = setTimeout(() => reject(new Error("WS connect timeout")), 10000);

    ws.onopen = () => {
      ws.send(JSON.stringify({ type: "JOIN", boardId }));
    };
    ws.onmessage = (ev) => {
      const msg = JSON.parse(ev.data);
      if (msg.type === "PRESENCE") {
        clearTimeout(timer);
        resolve({ ws, mirror, getEvents: () => wsEvents });
        return;
      }
      wsEvents++;
      applyWsEvent(mirror, msg);
    };
    ws.onerror = (err) => {
      clearTimeout(timer);
      reject(new Error("WS error: " + (err.message || "unknown")));
    };
  });
}

async function main() {
  const runId = Date.now();
  console.log(`Starting 50-client load test against ${BASE} (runId=${runId})...`);

  const ownerToken = await registerAndLogin(`lt_owner_${runId}@test.com`, "LoadOwner");
  const wsRes = await api("POST", "/workspaces", ownerToken, { name: `LoadTest-${runId}` });
  const wsId = wsRes.data.id;

  const boardRes = await api("POST", `/workspaces/${wsId}/boards`, ownerToken, { name: "Load Board" });
  const boardId = boardRes.data.id;

  const listIds = [];
  for (const name of ["Backlog", "In Progress", "Done"]) {
    const lr = await api("POST", `/boards/${boardId}/lists`, ownerToken, { name });
    listIds.push(lr.data.id);
  }
  for (let i = 0; i < 15; i++) {
    await api("POST", `/lists/${listIds[i % listIds.length]}/cards`, ownerToken, {
      title: `Seed Card ${i + 1}`,
      description: "Initial seed",
    });
  }

  // Register & add 50 members
  const tokens = await Promise.all(
    Array.from({ length: NUM_CLIENTS }, async (_, i) => {
      const email = `lt_user_${runId}_${i}@test.com`;
      const tok = await registerAndLogin(email, `User-${i}`);
      await api("POST", `/workspaces/${wsId}/members`, ownerToken, { email, role: "MEMBER" });
      return tok;
    })
  );

  const initialSnapshot = (await api("GET", `/boards/${boardId}`, ownerToken)).data;
  const clients = await Promise.all(tokens.map((tok) => connectClientWs(tok, boardId, initialSnapshot)));
  console.log(`Connected and joined ${clients.length} WebSocket clients.`);

  const stats = { total: 0, ok: 0, conflicts409: 0, staleNeighbour400: 0, serverErrors: 0, latencies: [] };
  const tStart = performance.now();

  await Promise.all(
    clients.map(async (client, idx) => {
      const token = tokens[idx];
      for (let op = 0; op < OPS_PER_CLIENT; op++) {
        const allCards = client.mirror.lists.flatMap((l) => l.cards);
        const r = Math.random();
        let res;
        if (r < 0.35 || allCards.length === 0) {
          const targetList = listIds[Math.floor(Math.random() * listIds.length)];
          res = await api("POST", `/lists/${targetList}/cards`, token, {
            title: `Card U${idx}-Op${op}`,
            description: "Load test card",
          });
        } else if (r < 0.7) {
          const card = allCards[Math.floor(Math.random() * allCards.length)];
          res = await api("PUT", `/cards/${card.id}`, token, {
            title: `${card.title.slice(0, 24)} [u${idx}]`,
            description: "Updated concurrently",
            version: card.version,
          });
        } else {
          const card = allCards[Math.floor(Math.random() * allCards.length)];
          const targetListId = listIds[Math.floor(Math.random() * listIds.length)];
          const list = client.mirror.lists.find((l) => l.id === targetListId);
          const peers = (list?.cards || []).filter((c) => c.id !== card.id);
          const pos = Math.floor(Math.random() * (peers.length + 1));
          const prevCardId = pos > 0 ? peers[pos - 1].id : null;
          const nextCardId = pos < peers.length ? peers[pos].id : null;
          res = await api("POST", `/cards/${card.id}/move`, token, { targetListId, prevCardId, nextCardId });
        }

        stats.total++;
        stats.latencies.push(res.latencyMs);
        if (res.status >= 200 && res.status < 300) stats.ok++;
        else if (res.status === 409) stats.conflicts409++;
        else if (res.status === 400) stats.staleNeighbour400++;
        else stats.serverErrors++;
      }
    })
  );

  const durationMs = performance.now() - tStart;
  await new Promise((r) => setTimeout(r, 2000));

  const canonical = (await api("GET", `/boards/${boardId}`, ownerToken)).data;
  const expectedSig = canonicalSignature(canonical);

  let matched = 0;
  for (let i = 0; i < clients.length; i++) {
    const clientSig = canonicalSignature(clients[i].mirror);
    if (clientSig === expectedSig) {
      matched++;
    } else {
      console.error(`Client ${i} state mismatch!`);
    }
    clients[i].ws.close();
  }

  stats.latencies.sort((a, b) => a - b);
  const avg = stats.latencies.reduce((a, b) => a + b, 0) / stats.latencies.length;
  const p95 = stats.latencies[Math.floor(stats.latencies.length * 0.95)];
  const totalWsMsgs = clients.reduce((acc, c) => acc + c.getEvents(), 0);

  console.log("\n=== 50-Client Load Test Results ===");
  console.log(`Virtual WS clients : ${NUM_CLIENTS}`);
  console.log(`Total operations   : ${stats.total} (${OPS_PER_CLIENT}/client)`);
  console.log(`2xx Successes      : ${stats.ok}`);
  console.log(`409 Conflicts      : ${stats.conflicts409} (expected optimistic locking catches)`);
  console.log(`400 Stale Move     : ${stats.staleNeighbour400} (expected concurrent neighbour moves)`);
  console.log(`5xx / Other Errors : ${stats.serverErrors}`);
  console.log(`Total time         : ${durationMs.toFixed(0)} ms`);
  console.log(`Latency avg / p95  : ${avg.toFixed(1)} ms / ${p95.toFixed(1)} ms`);
  console.log(`WS events received : ${totalWsMsgs}`);
  console.log(`State convergence  : ${matched} / ${NUM_CLIENTS} clients identical to server`);

  if (stats.serverErrors > 0 || matched !== NUM_CLIENTS) {
    process.exit(1);
  }
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});

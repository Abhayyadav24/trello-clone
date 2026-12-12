(() => {
  const ROLE_RANK = { VIEWER: 0, MEMBER: 1, ADMIN: 2, OWNER: 3 };
  const hasRole = (role, min) => role && ROLE_RANK[role] >= ROLE_RANK[min];

  const state = {
    token: localStorage.getItem("cb_token") || "",
    user: null,
    authMode: "login",
    workspaces: [],
    selectedWsId: null,
    wsMembers: [],
    boards: [],
    board: null,
    activity: [],
    editingByCard: {}, // cardId -> { userId, userName }
    openCardId: null,
    ws: null,
    wsStatus: "offline", // online | reconnecting | offline | syncing
    reconnectTimer: null,
    reconnectAttempts: 0,
    simOffline: false,
    replaying: false,
    drag: null,
  };

  const $ = (id) => document.getElementById(id);
  const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));

  function toast(msg, kind = "info") {
    const el = document.createElement("div");
    el.className = `toast ${kind === "warn" ? "warn" : kind === "err" ? "err" : ""}`;
    el.textContent = msg;
    $("toastContainer").appendChild(el);
    setTimeout(() => el.remove(), 3500);
  }

  function queueKey() {
    return `cb_queue_${state.user ? state.user.id : "anon"}`;
  }

  function getQueue() {
    try {
      return JSON.parse(localStorage.getItem(queueKey()) || "[]");
    } catch {
      return [];
    }
  }

  function saveQueue(q) {
    localStorage.setItem(queueKey(), JSON.stringify(q));
    updateStatusBadges();
  }

  function isNetworkOffline() {
    return !navigator.onLine || state.simOffline;
  }

  function updateStatusBadges() {
    const badge = $("connBadge");
    let mode = state.wsStatus;
    if (state.replaying) mode = "syncing";
    else if (isNetworkOffline()) mode = "offline";
    else if (!state.token) mode = "offline";

    const q = state.user ? getQueue() : [];
    const labels = {
      online: "Online",
      reconnecting: "Reconnecting...",
      offline: state.simOffline ? "Offline (Simulated)" : "Offline",
      syncing: `Syncing (${q.length})...`,
    };
    badge.className = `badge badge-${mode}`;
    badge.textContent = labels[mode] || "Offline";

    const qb = $("queueBadge");
    if (q.length > 0 && state.user) {
      qb.classList.remove("hidden");
      qb.textContent = `Queued: ${q.length}`;
    } else {
      qb.classList.add("hidden");
    }

    const simBtn = $("simOfflineBtn");
    if (state.user) {
      simBtn.classList.remove("hidden");
      simBtn.textContent = state.simOffline ? "Go Online" : "Simulate Offline";
    } else {
      simBtn.classList.add("hidden");
    }
  }

  async function rawFetch(method, path, body) {
    const headers = {};
    if (state.token) headers["Authorization"] = `Bearer ${state.token}`;
    if (body !== undefined) headers["Content-Type"] = "application/json";
    const res = await fetch(path, {
      method,
      headers,
      body: body !== undefined ? JSON.stringify(body) : undefined,
    });
    const text = await res.text();
    let data = null;
    if (text) {
      try { data = JSON.parse(text); } catch { data = { message: text }; }
    }
    if (!res.ok) {
      const err = new Error((data && (data.error || data.message)) || `HTTP ${res.status}`);
      err.status = res.status;
      err.data = data;
      throw err;
    }
    return data;
  }

  async function api(method, path, body, queueMeta = null) {
    if (queueMeta && isNetworkOffline()) {
      enqueueAction(method, path, body, queueMeta);
      return { _queued: true };
    }
    try {
      return await rawFetch(method, path, body);
    } catch (err) {
      if (err.status === 401 && path !== "/auth/login" && path !== "/auth/register") {
        handleUnauthorized();
        throw err;
      }
      // Network failure (TypeError) while offline or server unreachable -> queue if queueable
      if (!err.status && queueMeta) {
        enqueueAction(method, path, body, queueMeta);
        updateStatusBadges();
        return { _queued: true };
      }
      throw err;
    }
  }

  function enqueueAction(method, path, body, meta) {
    const q = getQueue();
    q.push({
      id: Date.now() + "_" + Math.random().toString(36).slice(2, 7),
      method,
      path,
      body,
      boardId: meta.boardId,
      label: meta.label,
      optimisticCard: meta.optimisticCard || null,
    });
    saveQueue(q);
    toast(`Offline: queued "${meta.label}"`, "warn");
    if (meta.onQueued) meta.onQueued();
  }

  async function replayQueue() {
    if (state.replaying || isNetworkOffline() || !state.token || !state.user) return;
    let q = getQueue();
    if (q.length === 0) return;

    state.replaying = true;
    updateStatusBadges();
    let hadConflict = false;

    while (q.length > 0 && !isNetworkOffline()) {
      const item = q[0];
      try {
        await rawFetch(item.method, item.path, item.body);
        q.shift();
        saveQueue(q);
      } catch (err) {
        if (!err.status) {
          // Network dropped mid-sync; pause replay
          toast("Connection dropped while syncing; remaining changes stayed queued.", "warn");
          break;
        }
        if (err.status === 409 && err.data && err.data.latest) {
          hadConflict = true;
          q.shift();
          saveQueue(q);
          showConflictDialog(
            `Offline sync conflict on "${item.label}": Server version won. Your queued change is shown below.`,
            item.body,
            err.data.latest
          );
        } else {
          toast(`Sync failed for "${item.label}": ${err.message}`, "err");
          q.shift();
          saveQueue(q);
        }
      }
    }

    state.replaying = false;
    updateStatusBadges();
    if (state.board) await loadBoard(state.board.id, false);
    if (!hadConflict && getQueue().length === 0) {
      toast("Offline changes synced with server.");
    }
  }

  function showConflictDialog(message, yours, serverLatest) {
    $("conflictMsg").textContent = message;
    $("conflictYours").textContent = JSON.stringify(yours, null, 2);
    $("conflictServer").textContent = JSON.stringify(serverLatest, null, 2);
    $("conflictModal").classList.remove("hidden");
  }

  // ---------------- WebSocket ----------------
  function connectWs() {
    if (!state.token || isNetworkOffline()) {
      updateStatusBadges();
      return;
    }
    if (state.ws && (state.ws.readyState === WebSocket.OPEN || state.ws.readyState === WebSocket.CONNECTING)) {
      return;
    }
    const proto = location.protocol === "https:" ? "wss:" : "ws:";
    const ws = new WebSocket(`${proto}//${location.host}/ws?token=${encodeURIComponent(state.token)}`);
    state.ws = ws;

    ws.onopen = () => {
      state.wsStatus = "online";
      state.reconnectAttempts = 0;
      updateStatusBadges();
      if (state.board) {
        wsSend({ type: "JOIN", boardId: state.board.id });
      }
      replayQueue();
    };

    ws.onmessage = (ev) => {
      let msg;
      try { msg = JSON.parse(ev.data); } catch { return; }
      handleWsMessage(msg);
    };

    ws.onclose = (ev) => {
      state.ws = null;
      if (ev.code === 1008) {
        state.wsStatus = "offline";
        updateStatusBadges();
        toast("Your access to this workspace was removed by an admin.", "err");
        state.board = null;
        showDashboard();
        loadWorkspaces();
        return;
      }
      if (!state.token || isNetworkOffline()) {
        state.wsStatus = "offline";
        updateStatusBadges();
        return;
      }
      state.wsStatus = "reconnecting";
      updateStatusBadges();
      const delay = Math.min(8000, 1000 * Math.pow(1.5, state.reconnectAttempts++));
      clearTimeout(state.reconnectTimer);
      state.reconnectTimer = setTimeout(connectWs, delay);
    };
  }

  function disconnectWs() {
    clearTimeout(state.reconnectTimer);
    if (state.ws) {
      try { state.ws.close(1000, "client"); } catch {}
      state.ws = null;
    }
    state.wsStatus = "offline";
    updateStatusBadges();
  }

  function wsSend(obj) {
    if (state.ws && state.ws.readyState === WebSocket.OPEN && !isNetworkOffline()) {
      state.ws.send(JSON.stringify(obj));
    }
  }

  function handleWsMessage(msg) {
    if (!state.board || (msg.boardId && msg.boardId !== state.board.id)) return;

    if (msg.type === "PRESENCE") {
      const names = (msg.users || []).map((u) => u.name);
      $("presenceBar").textContent = names.length ? `Active: ${names.join(", ")}` : "Active: -";
      return;
    }

    if (msg.type === "USER_EDITING") {
      if (msg.userId === state.user?.id) return;
      if (msg.editing) state.editingByCard[msg.cardId] = { userId: msg.userId, userName: msg.userName };
      else delete state.editingByCard[msg.cardId];
      renderBoard();
      refreshEditingBanner();
      return;
    }

    const d = msg.data || {};
    if (d.activity) {
      state.activity.unshift(d.activity);
      renderActivity();
    }

    switch (msg.type) {
      case "CARD_CREATED":
      case "CARD_UPDATED":
      case "CARD_MOVED":
      case "CARD_RESTORED":
        if (d.card) upsertCardInState(d.card);
        break;
      case "CARD_ARCHIVED":
        if (d.cardId) removeOrArchiveCardInState(d.cardId);
        break;
      case "LIST_CREATED":
      case "LIST_UPDATED":
      case "LIST_MOVED":
      case "LIST_RESTORED":
        if (d.list) upsertListInState(d.list);
        break;
      case "LIST_ARCHIVED":
        if (d.listId) removeOrArchiveListInState(d.listId);
        break;
      case "COMMENT_ADDED":
        if (d.comment && state.openCardId === d.comment.cardId) {
          loadCardComments(state.openCardId);
        }
        break;
    }
  }

  function sortListsAndCards() {
    if (!state.board) return;
    state.board.lists.sort((a, b) => a.position - b.position || a.id - b.id);
    for (const l of state.board.lists) {
      l.cards.sort((a, b) => a.position - b.position || a.id - b.id);
    }
  }

  function upsertCardInState(card) {
    if (!state.board) return;
    for (const l of state.board.lists) {
      l.cards = l.cards.filter((c) => c.id !== card.id);
    }
    const target = state.board.lists.find((l) => l.id === card.listId);
    if (target) {
      const showArch = $("showArchivedBoardItems").checked;
      if (showArch || !card.archived) target.cards.push(card);
    }
    sortListsAndCards();
    populateFilterDropdowns();
    renderBoard();
    if (state.openCardId === card.id) {
      loadCardActivity(card.id);
    }
  }

  function removeOrArchiveCardInState(cardId) {
    if (!state.board) return;
    const showArch = $("showArchivedBoardItems").checked;
    for (const l of state.board.lists) {
      if (showArch) {
        const c = l.cards.find((x) => x.id === cardId);
        if (c) c.archived = true;
      } else {
        l.cards = l.cards.filter((x) => x.id !== cardId);
      }
    }
    renderBoard();
  }

  function upsertListInState(listDto) {
    if (!state.board) return;
    const existing = state.board.lists.find((l) => l.id === listDto.id);
    const showArch = $("showArchivedBoardItems").checked;
    if (existing) {
      existing.name = listDto.name;
      existing.position = listDto.position;
      existing.archived = listDto.archived;
      if (!showArch && existing.archived) {
        state.board.lists = state.board.lists.filter((l) => l.id !== listDto.id);
      }
    } else if (showArch || !listDto.archived) {
      state.board.lists.push({ ...listDto, cards: [] });
    }
    sortListsAndCards();
    populateFilterDropdowns();
    renderBoard();
  }

  function removeOrArchiveListInState(listId) {
    if (!state.board) return;
    if ($("showArchivedBoardItems").checked) {
      const l = state.board.lists.find((x) => x.id === listId);
      if (l) l.archived = true;
    } else {
      state.board.lists = state.board.lists.filter((x) => x.id !== listId);
    }
    renderBoard();
  }

  // ---------------- Auth & Navigation ----------------
  function handleUnauthorized() {
    state.token = "";
    state.user = null;
    localStorage.removeItem("cb_token");
    disconnectWs();
    showAuth();
  }

  function showAuth() {
    $("authView").classList.remove("hidden");
    $("dashView").classList.add("hidden");
    $("boardView").classList.add("hidden");
    $("userBar").classList.add("hidden");
    updateStatusBadges();
  }

  function showDashboard() {
    if (state.board) {
      wsSend({ type: "LEAVE" });
      state.board = null;
    }
    $("authView").classList.add("hidden");
    $("dashView").classList.remove("hidden");
    $("boardView").classList.add("hidden");
    $("userBar").classList.remove("hidden");
    updateStatusBadges();
  }

  function showBoardScreen() {
    $("authView").classList.add("hidden");
    $("dashView").classList.add("hidden");
    $("boardView").classList.remove("hidden");
    $("userBar").classList.remove("hidden");
    updateStatusBadges();
  }

  async function initSession() {
    if (!state.token) { showAuth(); return; }
    try {
      state.user = await api("GET", "/me");
      $("userInfo").textContent = `${state.user.name} (${state.user.email})`;
      showDashboard();
      connectWs();
      await loadWorkspaces();
      const params = new URLSearchParams(location.search);
      const invite = params.get("invite");
      if (invite) {
        $("inviteTokenInput").value = invite;
        history.replaceState({}, "", "/");
      }
    } catch {
      handleUnauthorized();
    }
  }

  // ---------------- Dashboard: Workspaces, Boards, Members ----------------
  async function loadWorkspaces() {
    state.workspaces = await api("GET", "/workspaces");
    renderWorkspaces();
    if (state.selectedWsId && state.workspaces.some((w) => w.id === state.selectedWsId)) {
      await selectWorkspace(state.selectedWsId);
    } else if (state.workspaces.length > 0) {
      await selectWorkspace(state.workspaces[0].id);
    } else {
      state.selectedWsId = null;
      $("wsEmptyState").classList.remove("hidden");
      $("wsDetailContent").classList.add("hidden");
    }
  }

  function renderWorkspaces() {
    const container = $("wsList");
    if (state.workspaces.length === 0) {
      container.innerHTML = `<p class="muted">No workspaces yet. Create one above or accept an invite.</p>`;
      return;
    }
    container.innerHTML = state.workspaces.map((w) => `
      <div class="list-row clickable ${w.id === state.selectedWsId ? "selected" : ""}" data-ws-id="${w.id}">
        <span><b>${esc(w.name)}</b></span>
        <span class="role-pill">${esc(w.role)}</span>
      </div>
    `).join("");
    container.querySelectorAll("[data-ws-id]").forEach((el) => {
      el.onclick = () => selectWorkspace(Number(el.dataset.wsId));
    });
  }

  async function selectWorkspace(wsId) {
    state.selectedWsId = wsId;
    renderWorkspaces();
    const ws = state.workspaces.find((w) => w.id === wsId);
    if (!ws) return;

    $("wsEmptyState").classList.add("hidden");
    $("wsDetailContent").classList.remove("hidden");
    $("selectedWsTitle").textContent = ws.name;
    $("selectedWsRole").textContent = ws.role;
    $("generatedInviteBox").classList.add("hidden");

    const isAdmin = hasRole(ws.role, "ADMIN");
    const isOwner = hasRole(ws.role, "OWNER");
    $("createBoardForm").classList.toggle("hidden", !isAdmin);
    $("adminMemberControls").classList.toggle("hidden", !isAdmin);
    $("archiveWsBtn").classList.toggle("hidden", !isOwner);

    await Promise.all([loadBoards(wsId), loadMembers(wsId)]);
  }

  async function loadBoards(wsId) {
    const includeArch = $("showArchivedBoards").checked;
    state.boards = await api("GET", `/workspaces/${wsId}/boards?includeArchived=${includeArch}`);
    const ws = state.workspaces.find((w) => w.id === wsId);
    const isAdmin = hasRole(ws?.role, "ADMIN");
    const container = $("boardList");
    if (state.boards.length === 0) {
      container.innerHTML = `<p class="muted">No boards in this workspace yet.</p>`;
      return;
    }
    container.innerHTML = state.boards.map((b) => `
      <div class="board-tile ${b.archived ? "archived" : ""}" data-open-board="${b.id}">
        <div>
          <strong>${esc(b.name)}</strong>
          ${b.archived ? `<div style="font-size:0.75rem;margin-top:4px;">(Archived)</div>` : ""}
        </div>
        ${isAdmin ? `
          <div class="board-tile-actions">
            ${b.archived
              ? `<button class="btn btn-xs btn-secondary" data-restore-board="${b.id}">Restore</button>`
              : `<button class="btn btn-xs btn-danger" data-archive-board="${b.id}">Archive</button>`}
          </div>
        ` : ""}
      </div>
    `).join("");

    container.querySelectorAll("[data-open-board]").forEach((el) => {
      el.onclick = (e) => {
        if (e.target.closest("button")) return;
        loadBoard(Number(el.dataset.openBoard), true);
      };
    });
    container.querySelectorAll("[data-archive-board]").forEach((btn) => {
      btn.onclick = async (e) => {
        e.stopPropagation();
        await api("DELETE", `/boards/${btn.dataset.archiveBoard}`);
        toast("Board archived.");
        await loadBoards(wsId);
      };
    });
    container.querySelectorAll("[data-restore-board]").forEach((btn) => {
      btn.onclick = async (e) => {
        e.stopPropagation();
        await api("POST", `/boards/${btn.dataset.restoreBoard}/restore`);
        toast("Board restored.");
        await loadBoards(wsId);
      };
    });
  }

  async function loadMembers(wsId) {
    state.wsMembers = await api("GET", `/workspaces/${wsId}/members`);
    const ws = state.workspaces.find((w) => w.id === wsId);
    const isAdmin = hasRole(ws?.role, "ADMIN");
    const container = $("membersList");
    container.innerHTML = state.wsMembers.map((m) => `
      <div class="list-row">
        <div>
          <b>${esc(m.name)}</b> <span class="muted">(${esc(m.email)})</span>
        </div>
        <div style="display:flex;align-items:center;gap:6px;">
          ${isAdmin && m.role !== "OWNER" ? `
            <select class="btn-xs" data-role-user="${m.userId}">
              <option value="VIEWER" ${m.role === "VIEWER" ? "selected" : ""}>VIEWER</option>
              <option value="MEMBER" ${m.role === "MEMBER" ? "selected" : ""}>MEMBER</option>
              <option value="ADMIN" ${m.role === "ADMIN" ? "selected" : ""}>ADMIN</option>
            </select>
            <button class="btn btn-xs btn-danger" data-remove-user="${m.userId}">Remove</button>
          ` : `<span class="role-pill">${esc(m.role)}</span>`}
        </div>
      </div>
    `).join("");

    container.querySelectorAll("[data-role-user]").forEach((sel) => {
      sel.onchange = async () => {
        try {
          await api("PUT", `/workspaces/${wsId}/members/${sel.dataset.roleUser}`, { role: sel.value });
          toast("Member role updated.");
          await loadMembers(wsId);
        } catch (err) {
          toast(err.message, "err");
          await loadMembers(wsId);
        }
      };
    });
    container.querySelectorAll("[data-remove-user]").forEach((btn) => {
      btn.onclick = async () => {
        try {
          await api("DELETE", `/workspaces/${wsId}/members/${btn.dataset.removeUser}`);
          toast("Member removed and their WebSocket sessions closed.");
          await loadMembers(wsId);
        } catch (err) {
          toast(err.message, "err");
        }
      };
    });
  }

  // ---------------- Board View & Rendering ----------------
  async function loadBoard(boardId, switchScreen = true) {
    try {
      const includeArch = $("showArchivedBoardItems").checked;
      state.board = await api("GET", `/boards/${boardId}?includeArchived=${includeArch}`);
      state.wsMembers = await api("GET", `/workspaces/${state.board.workspaceId}/members`);
      state.activity = await api("GET", `/boards/${boardId}/activity`);
      if (switchScreen) showBoardScreen();
      wsSend({ type: "JOIN", boardId });
      populateFilterDropdowns();
      renderBoard();
      renderActivity();
    } catch (err) {
      toast(err.message, "err");
    }
  }

  function populateFilterDropdowns() {
    const assigneeFilter = $("filterAssignee");
    const prevAssignee = assigneeFilter.value;
    assigneeFilter.innerHTML = `<option value="">All assignees</option><option value="__UNASSIGNED__">Unassigned</option>` +
      state.wsMembers.map((m) => `<option value="${m.userId}">${esc(m.name)}</option>`).join("");
    assigneeFilter.value = prevAssignee;

    const modalAssignee = $("cardAssigneeInput");
    modalAssignee.innerHTML = `<option value="">Unassigned</option>` +
      state.wsMembers.map((m) => `<option value="${m.userId}">${esc(m.name)}</option>`).join("");

    const labelSet = new Set();
    if (state.board) {
      for (const l of state.board.lists) {
        for (const c of l.cards) {
          if (c.labels) {
            c.labels.split(",").map((x) => x.trim()).filter(Boolean).forEach((lbl) => labelSet.add(lbl));
          }
        }
      }
    }
    const labelFilter = $("filterLabel");
    const prevLabel = labelFilter.value;
    labelFilter.innerHTML = `<option value="">All labels</option>` +
      [...labelSet].sort().map((lbl) => `<option value="${esc(lbl)}">${esc(lbl)}</option>`).join("");
    labelFilter.value = prevLabel;
  }

  function cardMatchesFilters(card) {
    const q = $("searchInput").value.trim().toLowerCase();
    if (q) {
      const hay = `${card.title || ""} ${card.description || ""}`.toLowerCase();
      if (!hay.includes(q)) return false;
    }
    const fa = $("filterAssignee").value;
    if (fa === "__UNASSIGNED__" && card.assigneeId != null) return false;
    if (fa && fa !== "__UNASSIGNED__" && String(card.assigneeId) !== fa) return false;

    const fl = $("filterLabel").value;
    if (fl) {
      const labels = (card.labels || "").split(",").map((x) => x.trim().toLowerCase());
      if (!labels.includes(fl.toLowerCase())) return false;
    }

    const fd = $("filterDue").value;
    if (fd) {
      const today = new Date().toISOString().slice(0, 10);
      if (fd === "NONE" && card.dueDate) return false;
      if (fd === "OVERDUE" && (!card.dueDate || card.dueDate >= today)) return false;
      if (fd === "WEEK") {
        if (!card.dueDate) return false;
        const weekEnd = new Date(Date.now() + 7 * 86400000).toISOString().slice(0, 10);
        if (card.dueDate < today || card.dueDate > weekEnd) return false;
      }
    }
    return true;
  }

  function renderBoard() {
    if (!state.board) return;
    const canEdit = hasRole(state.board.myRole, "MEMBER");
    const isAdmin = hasRole(state.board.myRole, "ADMIN");

    $("boardTitle").textContent = state.board.name;
    $("boardRolePill").textContent = state.board.myRole;
    $("renameBoardBtn").classList.toggle("hidden", !isAdmin);

    const canvas = $("listsContainer");
    const today = new Date().toISOString().slice(0, 10);

    canvas.innerHTML = state.board.lists.map((list) => {
      const visibleCards = list.cards.filter(cardMatchesFilters);
      const cardsHtml = visibleCards.map((c) => {
        const editor = state.editingByCard[c.id];
        const overdue = c.dueDate && c.dueDate < today;
        const labelsHtml = (c.labels || "").split(",").map((x) => x.trim()).filter(Boolean)
          .map((lbl) => `<span class="tag">${esc(lbl)}</span>`).join("");
        return `
          <div class="kanban-card ${c.archived ? "archived" : ""} ${c._pending ? "pending-sync" : ""}"
               draggable="${canEdit && !c.archived && !c._pending ? "true" : "false"}"
               data-card-id="${c.id}" data-list-id="${list.id}">
            <div class="card-title-row">
              <span>${esc(c.title)}</span>
              <span class="version-pill">v${c.version ?? 0}</span>
            </div>
            <div class="card-meta">
              ${c._pending ? `<span class="tag tag-pending">Pending sync</span>` : ""}
              ${editor ? `<span class="tag tag-editing">${esc(editor.userName)} is editing...</span>` : ""}
              ${c.assigneeName ? `<span class="tag">@${esc(c.assigneeName)}</span>` : ""}
              ${c.dueDate ? `<span class="tag ${overdue ? "tag-overdue" : "tag-due"}">${esc(c.dueDate)}</span>` : ""}
              ${labelsHtml}
              ${c.archived ? `<span class="tag">Archived</span>` : ""}
            </div>
          </div>
        `;
      }).join("");

      return `
        <section class="board-list ${list.archived ? "archived" : ""}"
                 draggable="${canEdit && !list.archived ? "true" : "false"}"
                 data-list-box="${list.id}">
          <div class="list-header ${canEdit && !list.archived ? "draggable-handle" : ""}">
            <span class="list-title">${esc(list.name)}</span>
            ${canEdit ? `
              <div style="display:flex;gap:4px;">
                ${list.archived
                  ? `<button class="btn btn-xs btn-secondary" data-restore-list="${list.id}">Restore</button>`
                  : `<button class="btn btn-xs btn-ghost" data-rename-list="${list.id}" title="Rename list">&#9998;</button>
                     <button class="btn btn-xs btn-ghost" data-archive-list="${list.id}" title="Archive list">&times;</button>`}
              </div>
            ` : ""}
          </div>
          <div class="cards-stack" data-cards-list="${list.id}">
            ${cardsHtml}
          </div>
          ${canEdit && !list.archived ? `
            <form class="inline-form add-card-form" data-add-card-list="${list.id}">
              <input type="text" placeholder="+ Add card..." required />
              <button type="submit" class="btn btn-primary btn-xs">Add</button>
            </form>
          ` : ""}
        </section>
      `;
    }).join("") + (canEdit ? `
      <div class="add-list-box">
        <form id="addListForm" class="inline-form">
          <input id="newListName" type="text" placeholder="+ Add another list..." required />
          <button type="submit" class="btn btn-primary btn-sm">Add</button>
        </form>
      </div>
    ` : "");

    wireBoardInteractions(canEdit);
  }

  function wireBoardInteractions(canEdit) {
    // Card click -> modal
    document.querySelectorAll(".kanban-card").forEach((el) => {
      el.onclick = () => openCardModal(Number(el.dataset.cardId));
    });

    if (!canEdit) return;

    // Add List
    const addListForm = $("addListForm");
    if (addListForm) {
      addListForm.onsubmit = async (e) => {
        e.preventDefault();
        const name = $("newListName").value.trim();
        if (!name) return;
        const boardId = state.board.id;
        const res = await api("POST", `/boards/${boardId}/lists`, { name }, {
          boardId,
          label: `Create list "${name}"`,
        });
        if (res && !res._queued) upsertListInState(res);
        $("newListName").value = "";
      };
    }

    // Rename / Archive / Restore List
    document.querySelectorAll("[data-rename-list]").forEach((btn) => {
      btn.onclick = async () => {
        const listId = Number(btn.dataset.renameList);
        const list = state.board.lists.find((l) => l.id === listId);
        const nextName = prompt("Rename list:", list?.name || "");
        if (!nextName || !nextName.trim()) return;
        const res = await api("PUT", `/lists/${listId}`, { name: nextName.trim() });
        if (res) upsertListInState(res);
      };
    });
    document.querySelectorAll("[data-archive-list]").forEach((btn) => {
      btn.onclick = async () => {
        const listId = Number(btn.dataset.archiveList);
        await api("DELETE", `/lists/${listId}`);
        removeOrArchiveListInState(listId);
      };
    });
    document.querySelectorAll("[data-restore-list]").forEach((btn) => {
      btn.onclick = async () => {
        const listId = Number(btn.dataset.restoreList);
        const res = await api("POST", `/lists/${listId}/restore`);
        if (res) upsertListInState(res);
      };
    });

    // Add Card
    document.querySelectorAll(".add-card-form").forEach((form) => {
      form.onsubmit = async (e) => {
        e.preventDefault();
        const input = form.querySelector("input");
        const title = input.value.trim();
        if (!title) return;
        const listId = Number(form.dataset.addCardList);
        const boardId = state.board.id;
        const body = { title, description: "", assigneeId: null, labels: "", dueDate: null };
        const res = await api("POST", `/lists/${listId}/cards`, body, {
          boardId,
          label: `Create card "${title}"`,
          onQueued: () => {
            upsertCardInState({
              id: -Date.now(),
              listId,
              title,
              description: "",
              position: 9999999,
              version: 0,
              archived: false,
              _pending: true,
            });
          },
        });
        if (res && !res._queued) upsertCardInState(res);
        input.value = "";
      };
    });

    // HTML5 Drag & Drop for Cards
    document.querySelectorAll(".kanban-card[draggable='true']").forEach((cardEl) => {
      cardEl.addEventListener("dragstart", (e) => {
        e.stopPropagation();
        state.drag = {
          kind: "card",
          cardId: Number(cardEl.dataset.cardId),
          fromListId: Number(cardEl.dataset.listId),
        };
        cardEl.classList.add("dragging");
        e.dataTransfer.effectAllowed = "move";
        e.dataTransfer.setData("text/plain", String(state.drag.cardId));
      });
      cardEl.addEventListener("dragend", () => {
        cardEl.classList.remove("dragging");
        document.querySelectorAll(".drag-over, .drag-over-list").forEach((x) => x.classList.remove("drag-over", "drag-over-list"));
      });
    });

    document.querySelectorAll(".cards-stack").forEach((stackEl) => {
      stackEl.addEventListener("dragover", (e) => {
        if (state.drag?.kind !== "card") return;
        e.preventDefault();
        stackEl.classList.add("drag-over");
      });
      stackEl.addEventListener("dragleave", () => stackEl.classList.remove("drag-over"));
      stackEl.addEventListener("drop", async (e) => {
        if (state.drag?.kind !== "card") return;
        e.preventDefault();
        stackEl.classList.remove("drag-over");
        const { cardId } = state.drag;
        state.drag = null;

        const targetListId = Number(stackEl.dataset.cardsList);
        const cardEls = [...stackEl.querySelectorAll(".kanban-card")].filter((el) => {
          const cid = Number(el.dataset.cardId);
          return cid !== cardId && cid > 0;
        });

        let insertIdx = cardEls.length;
        for (let i = 0; i < cardEls.length; i++) {
          const rect = cardEls[i].getBoundingClientRect();
          if (e.clientY < rect.top + rect.height / 2) {
            insertIdx = i;
            break;
          }
        }
        const prevCardId = insertIdx > 0 ? Number(cardEls[insertIdx - 1].dataset.cardId) : null;
        const nextCardId = insertIdx < cardEls.length ? Number(cardEls[insertIdx].dataset.cardId) : null;

        const boardId = state.board.id;
        try {
          const res = await api("POST", `/cards/${cardId}/move`, { targetListId, prevCardId, nextCardId }, {
            boardId,
            label: `Move card #${cardId}`,
            onQueued: () => optimisticMoveCard(cardId, targetListId, prevCardId, nextCardId),
          });
          if (res && !res._queued) upsertCardInState(res);
        } catch (err) {
          toast(err.message, "err");
          await loadBoard(boardId, false);
        }
      });
    });

    // HTML5 Drag & Drop for Lists
    document.querySelectorAll(".board-list[draggable='true']").forEach((listEl) => {
      listEl.addEventListener("dragstart", (e) => {
        if (e.target.closest(".kanban-card")) return;
        state.drag = { kind: "list", listId: Number(listEl.dataset.listBox) };
        e.dataTransfer.effectAllowed = "move";
        e.dataTransfer.setData("text/plain", String(state.drag.listId));
      });
      listEl.addEventListener("dragover", (e) => {
        if (state.drag?.kind !== "list") return;
        if (Number(listEl.dataset.listBox) === state.drag.listId) return;
        e.preventDefault();
        listEl.classList.add("drag-over-list");
      });
      listEl.addEventListener("dragleave", () => listEl.classList.remove("drag-over-list"));
      listEl.addEventListener("drop", async (e) => {
        if (state.drag?.kind !== "list") return;
        e.preventDefault();
        listEl.classList.remove("drag-over-list");
        const movedId = state.drag.listId;
        const targetId = Number(listEl.dataset.listBox);
        state.drag = null;
        if (movedId === targetId) return;

        const activeLists = state.board.lists.filter((l) => !l.archived && l.id !== movedId);
        const targetIdx = activeLists.findIndex((l) => l.id === targetId);
        const rect = listEl.getBoundingClientRect();
        const insertBefore = e.clientX < rect.left + rect.width / 2;
        const posIdx = insertBefore ? targetIdx : targetIdx + 1;
        const prevListId = posIdx > 0 ? activeLists[posIdx - 1].id : null;
        const nextListId = posIdx < activeLists.length ? activeLists[posIdx].id : null;

        try {
          const res = await api("POST", `/lists/${movedId}/move`, { prevListId, nextListId }, {
            boardId: state.board.id,
            label: `Reorder list #${movedId}`,
          });
          if (res && !res._queued) upsertListInState(res);
        } catch (err) {
          toast(err.message, "err");
          await loadBoard(state.board.id, false);
        }
      });
    });
  }

  function optimisticMoveCard(cardId, targetListId, prevCardId, nextCardId) {
    let moved = null;
    for (const l of state.board.lists) {
      const idx = l.cards.findIndex((c) => c.id === cardId);
      if (idx >= 0) {
        moved = l.cards.splice(idx, 1)[0];
        break;
      }
    }
    const target = state.board.lists.find((l) => l.id === targetListId);
    if (!moved || !target) return;
    moved.listId = targetListId;
    moved._pending = true;
    const prev = prevCardId ? target.cards.find((c) => c.id === prevCardId)?.position : null;
    const next = nextCardId ? target.cards.find((c) => c.id === nextCardId)?.position : null;
    if (prev != null && next != null) moved.position = (prev + next) / 2.0;
    else if (prev != null) moved.position = prev + 1000;
    else if (next != null) moved.position = next / 2.0;
    target.cards.push(moved);
    sortListsAndCards();
    populateFilterDropdowns();
    renderBoard();
  }

  function renderActivity() {
    const el = $("boardActivityList");
    if (!state.activity.length) {
      el.innerHTML = `<p class="muted">No activity yet.</p>`;
      return;
    }
    el.innerHTML = state.activity.slice(0, 80).map((a) => `
      <div class="activity-item">
        <b>${esc(a.actorName)}</b> — ${esc(a.details)}
        <div class="muted" style="font-size:0.74rem;">${new Date(a.createdAt).toLocaleString()}</div>
      </div>
    `).join("");
  }

  // ---------------- Card Detail Modal ----------------
  function findCard(cardId) {
    if (!state.board) return null;
    for (const l of state.board.lists) {
      const c = l.cards.find((x) => x.id === cardId);
      if (c) return c;
    }
    return null;
  }

  function refreshEditingBanner() {
    const banner = $("modalEditingBanner");
    if (!state.openCardId) return;
    const ed = state.editingByCard[state.openCardId];
    if (ed) {
      banner.textContent = `${ed.userName} is editing this card`;
      banner.classList.remove("hidden");
    } else {
      banner.classList.add("hidden");
    }
  }

  async function openCardModal(cardId) {
    const c = findCard(cardId);
    if (!c) return;
    if (c._pending || c.id < 0) {
      toast("This card is queued offline and will be editable right after sync.", "warn");
      return;
    }

    state.openCardId = cardId;
    const canEdit = hasRole(state.board.myRole, "MEMBER");

    $("modalCardHeading").textContent = `Card #${c.id}`;
    $("modalCardVersion").textContent = `v${c.version ?? 0}`;
    $("cardTitleInput").value = c.title || "";
    $("cardDescInput").value = c.description || "";
    $("cardAssigneeInput").value = c.assigneeId != null ? String(c.assigneeId) : "";
    $("cardDueInput").value = c.dueDate || "";
    $("cardLabelsInput").value = c.labels || "";

    ["cardTitleInput", "cardDescInput", "cardAssigneeInput", "cardDueInput", "cardLabelsInput"]
      .forEach((id) => { $(id).disabled = !canEdit || c.archived; });

    $("cardModalEditActions").classList.toggle("hidden", !canEdit);
    $("archiveCardBtn").classList.toggle("hidden", c.archived);
    $("restoreCardBtn").classList.toggle("hidden", !c.archived);
    $("addCommentForm").classList.toggle("hidden", !canEdit || c.archived);

    refreshEditingBanner();
    $("cardModal").classList.remove("hidden");

    if (canEdit && !c.archived) {
      wsSend({ type: "EDITING", boardId: state.board.id, cardId, editing: true });
    }
    if (!isNetworkOffline()) {
      loadCardComments(cardId);
      loadCardActivity(cardId);
    }
  }

  function closeCardModal() {
    if (state.openCardId && state.board && hasRole(state.board.myRole, "MEMBER")) {
      wsSend({ type: "EDITING", boardId: state.board.id, cardId: state.openCardId, editing: false });
    }
    state.openCardId = null;
    $("cardModal").classList.add("hidden");
  }

  async function loadCardComments(cardId) {
    try {
      const comments = await api("GET", `/cards/${cardId}/comments`);
      $("cardCommentsList").innerHTML = comments.length
        ? comments.map((cm) => `<div class="activity-item"><b>${esc(cm.authorName)}:</b> ${esc(cm.text)}</div>`).join("")
        : `<p class="muted">No comments yet.</p>`;
    } catch {}
  }

  async function loadCardActivity(cardId) {
    try {
      const acts = await api("GET", `/cards/${cardId}/activity`);
      $("cardActivityList").innerHTML = acts.length
        ? acts.map((a) => `<div class="activity-item"><b>${esc(a.actorName)}:</b> ${esc(a.details)}</div>`).join("")
        : `<p class="muted">No history yet.</p>`;
    } catch {}
  }

  // ---------------- Event Wiring ----------------
  window.addEventListener("online", () => {
    updateStatusBadges();
    connectWs();
    replayQueue();
  });
  window.addEventListener("offline", () => {
    disconnectWs();
    updateStatusBadges();
  });

  $("simOfflineBtn").onclick = () => {
    state.simOffline = !state.simOffline;
    if (state.simOffline) {
      disconnectWs();
      toast("Simulated offline mode ON. Changes will queue locally.", "warn");
    } else {
      updateStatusBadges();
      connectWs();
      replayQueue();
    }
  };

  $("homeBtn").onclick = () => {
    if (state.user) showDashboard();
  };
  $("backToDashBtn").onclick = () => showDashboard();
  $("logoutBtn").onclick = async () => {
    try { await api("POST", "/auth/logout"); } catch {}
    handleUnauthorized();
  };

  // Auth tabs & form
  $("tabLogin").onclick = () => {
    state.authMode = "login";
    $("tabLogin").classList.add("active");
    $("tabRegister").classList.remove("active");
    $("nameGroup").classList.add("hidden");
    $("authName").required = false;
    $("authSubmit").textContent = "Login";
    $("authError").classList.add("hidden");
  };
  $("tabRegister").onclick = () => {
    state.authMode = "register";
    $("tabRegister").classList.add("active");
    $("tabLogin").classList.remove("active");
    $("nameGroup").classList.remove("hidden");
    $("authName").required = true;
    $("authSubmit").textContent = "Register";
    $("authError").classList.add("hidden");
  };

  $("authForm").onsubmit = async (e) => {
    e.preventDefault();
    $("authError").classList.add("hidden");
    const email = $("authEmail").value.trim();
    const password = $("authPassword").value;
    const name = $("authName").value.trim();
    try {
      if (state.authMode === "register") {
        await api("POST", "/auth/register", { email, password, name });
        toast("Registered! Logging in...");
      }
      const res = await api("POST", "/auth/login", { email, password });
      state.token = res.token;
      localStorage.setItem("cb_token", res.token);
      await initSession();
    } catch (err) {
      $("authError").textContent = err.message || "Authentication failed";
      $("authError").classList.remove("hidden");
    }
  };

  // Dashboard forms
  $("createWsForm").onsubmit = async (e) => {
    e.preventDefault();
    const name = $("newWsName").value.trim();
    if (!name) return;
    try {
      const ws = await api("POST", "/workspaces", { name });
      $("newWsName").value = "";
      state.selectedWsId = ws.id;
      await loadWorkspaces();
    } catch (err) { toast(err.message, "err"); }
  };

  $("acceptInviteForm").onsubmit = async (e) => {
    e.preventDefault();
    const token = $("inviteTokenInput").value.trim();
    if (!token) return;
    try {
      const ws = await api("POST", `/invites/${encodeURIComponent(token)}/accept`);
      $("inviteTokenInput").value = "";
      state.selectedWsId = ws.id;
      toast(`Joined workspace "${ws.name}" as ${ws.role}`);
      await loadWorkspaces();
    } catch (err) { toast(err.message, "err"); }
  };

  $("archiveWsBtn").onclick = async () => {
    if (!state.selectedWsId || !confirm("Archive this workspace?")) return;
    try {
      await api("DELETE", `/workspaces/${state.selectedWsId}`);
      state.selectedWsId = null;
      toast("Workspace archived.");
      await loadWorkspaces();
    } catch (err) { toast(err.message, "err"); }
  };

  $("showArchivedBoards").onchange = () => {
    if (state.selectedWsId) loadBoards(state.selectedWsId);
  };

  $("createBoardForm").onsubmit = async (e) => {
    e.preventDefault();
    const name = $("newBoardName").value.trim();
    if (!name || !state.selectedWsId) return;
    try {
      await api("POST", `/workspaces/${state.selectedWsId}/boards`, { name });
      $("newBoardName").value = "";
      await loadBoards(state.selectedWsId);
    } catch (err) { toast(err.message, "err"); }
  };

  $("addMemberForm").onsubmit = async (e) => {
    e.preventDefault();
    const email = $("memberEmailInput").value.trim();
    const role = $("memberRoleSelect").value;
    try {
      await api("POST", `/workspaces/${state.selectedWsId}/members`, { email, role });
      $("memberEmailInput").value = "";
      toast("Member added.");
      await loadMembers(state.selectedWsId);
    } catch (err) { toast(err.message, "err"); }
  };

  $("genInviteBtn").onclick = async () => {
    try {
      const res = await api("POST", `/workspaces/${state.selectedWsId}/invites`, {
        role: $("inviteRoleSelect").value,
        ttlHours: 24,
      });
      const box = $("generatedInviteBox");
      const link = `${location.origin}/?invite=${encodeURIComponent(res.token)}`;
      box.innerHTML = `<b>Invite Token (${esc(res.role)}, expires ${new Date(res.expiresAt).toLocaleString()}):</b><br/>` +
        `<code>${esc(res.token)}</code><br/><span class="muted">Share link: ${esc(link)}</span>`;
      box.classList.remove("hidden");
    } catch (err) { toast(err.message, "err"); }
  };

  // Board toolbar & filters
  $("renameBoardBtn").onclick = async () => {
    if (!state.board) return;
    const next = prompt("Rename board:", state.board.name);
    if (!next || !next.trim()) return;
    try {
      const res = await api("PUT", `/boards/${state.board.id}`, { name: next.trim() });
      state.board.name = res.name;
      renderBoard();
    } catch (err) { toast(err.message, "err"); }
  };

  $("showArchivedBoardItems").onchange = () => {
    if (state.board) loadBoard(state.board.id, false);
  };

  $("toggleActivityBtn").onclick = () => $("activityDrawer").classList.toggle("hidden");
  $("closeActivityBtn").onclick = () => $("activityDrawer").classList.add("hidden");

  ["searchInput", "filterAssignee", "filterLabel", "filterDue"].forEach((id) => {
    $(id).addEventListener("input", renderBoard);
    $(id).addEventListener("change", renderBoard);
  });
  $("clearFiltersBtn").onclick = () => {
    $("searchInput").value = "";
    $("filterAssignee").value = "";
    $("filterLabel").value = "";
    $("filterDue").value = "";
    renderBoard();
  };

  // Card Modal actions
  $("closeCardModalBtn").onclick = closeCardModal;

  $("cardEditForm").onsubmit = async (e) => {
    e.preventDefault();
    const cardId = state.openCardId;
    const c = findCard(cardId);
    if (!c) return;
    const body = {
      title: $("cardTitleInput").value.trim(),
      description: $("cardDescInput").value,
      version: c.version,
      assigneeId: $("cardAssigneeInput").value ? Number($("cardAssigneeInput").value) : null,
      labels: $("cardLabelsInput").value.trim(),
      dueDate: $("cardDueInput").value || null,
    };
    try {
      const res = await api("PUT", `/cards/${cardId}`, body, {
        boardId: state.board.id,
        label: `Edit card "${body.title}"`,
        onQueued: () => {
          upsertCardInState({ ...c, ...body, _pending: true });
          closeCardModal();
        },
      });
      if (res && !res._queued) {
        upsertCardInState(res);
        toast("Card saved.");
        closeCardModal();
      }
    } catch (err) {
      if (err.status === 409 && err.data && err.data.latest) {
        upsertCardInState(err.data.latest);
        closeCardModal();
        showConflictDialog(
          "Kisi aur ne ise abhi badla, latest server version dikha rahe hain (your attempted edit is on the left).",
          body,
          err.data.latest
        );
      } else {
        toast(err.message, "err");
      }
    }
  };

  $("archiveCardBtn").onclick = async () => {
    const cardId = state.openCardId;
    if (!cardId) return;
    try {
      await api("DELETE", `/cards/${cardId}`, undefined, {
        boardId: state.board.id,
        label: `Archive card #${cardId}`,
        onQueued: () => removeOrArchiveCardInState(cardId),
      });
      removeOrArchiveCardInState(cardId);
      closeCardModal();
    } catch (err) { toast(err.message, "err"); }
  };

  $("restoreCardBtn").onclick = async () => {
    const cardId = state.openCardId;
    if (!cardId) return;
    try {
      const res = await api("POST", `/cards/${cardId}/restore`);
      upsertCardInState(res);
      closeCardModal();
    } catch (err) { toast(err.message, "err"); }
  };

  $("addCommentForm").onsubmit = async (e) => {
    e.preventDefault();
    const cardId = state.openCardId;
    const text = $("commentInput").value.trim();
    if (!cardId || !text) return;
    try {
      const res = await api("POST", `/cards/${cardId}/comments`, { text }, {
        boardId: state.board.id,
        label: `Comment on card #${cardId}`,
      });
      $("commentInput").value = "";
      if (res && !res._queued) await loadCardComments(cardId);
    } catch (err) { toast(err.message, "err"); }
  };

  $("closeConflictBtn").onclick = () => $("conflictModal").classList.add("hidden");
  $("conflictAcceptServerBtn").onclick = async () => {
    $("conflictModal").classList.add("hidden");
    if (state.board && !isNetworkOffline()) await loadBoard(state.board.id, false);
  };

  initSession();
})();

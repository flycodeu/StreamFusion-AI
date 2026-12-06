(() => {
  const board = document.querySelector("[data-tasks-board]");
  if (!board) return;

  const dataEl = document.getElementById("sf-tasks-data");
  let tasks = [];
  if (dataEl) {
    try {
      tasks = JSON.parse(dataEl.textContent || "[]");
    } catch {
      tasks = [];
    }
  }

  const searchInput = board.querySelector("[data-task-search]");
  const drawer = board.querySelector("[data-task-drawer]");

  if (searchInput) {
    searchInput.addEventListener("input", () => {
      const q = searchInput.value.trim().toLowerCase();
      for (const row of board.querySelectorAll("[data-task-row]")) {
        const hay = row.getAttribute("data-task-row") || "";
        row.hidden = Boolean(q && !hay.includes(q));
      }
    });
  }

  const setField = (name, text) => {
    if (!drawer) return;
    const el = drawer.querySelector(`[data-task-field="${name}"]`);
    if (el) el.textContent = text;
  };

  board.addEventListener("click", async (event) => {
    const target = event.target instanceof Element ? event.target : null;
    if (!target) return;

    const openBtn = target.closest("[data-open-task]");
    if (openBtn && drawer) {
      const idx = Number(openBtn.getAttribute("data-open-task"));
      const item = tasks[idx];
      if (!item) return;
      setField("taskId", item.taskId || "—");
      setField("version", `v${item.version ?? 0}`);
      setField("assignmentId", `分配 ID ${item.assignmentId || "—"}`);
      setField("desiredState", item.desiredState || "—");
      setField("actualState", `实际状态：${item.actualState || "—"}`);
      setField("scenario", item.scenario || "—");
      setField("digest", item.digest || "—");
      setField("specJson", item.specJson || "{}");
      if (!drawer.open) drawer.showModal();
      return;
    }

    const copyBtn = target.closest("[data-copy-spec]");
    if (copyBtn && drawer) {
      const pre = drawer.querySelector('[data-task-field="specJson"]');
      const text = pre ? pre.textContent || "" : "";
      if (!text) return;
      try {
        await navigator.clipboard.writeText(text);
        const prev = copyBtn.textContent;
        copyBtn.classList.add("is-copied");
        copyBtn.textContent = "已复制";
        window.setTimeout(() => {
          copyBtn.classList.remove("is-copied");
          copyBtn.textContent = prev;
        }, 1400);
      } catch {
        /* Ignore clipboard permission errors. */
      }
      return;
    }

    const closeBtn = target.closest("[data-close-dialog]");
    if (closeBtn) {
      const dlg = closeBtn.closest("dialog");
      if (dlg) dlg.close();
      return;
    }

    if (target.tagName === "DIALOG") {
      target.close();
    }
  });
})();

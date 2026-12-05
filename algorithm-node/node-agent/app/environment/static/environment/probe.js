(() => {
  const board = document.querySelector("[data-env-board]");
  if (!board) return;

  const probeUrl = board.getAttribute("data-probe-url");
  const probeAllBtn = board.querySelector("[data-probe-all]");
  const envDialog = board.querySelector("[data-env-dialog]");
  const openEnvModalBtn = board.querySelector("[data-open-env-modal]");
  const envSearchInput = board.querySelector("[data-env-search]");
  const drawer = board.querySelector("[data-detail-drawer]");

  const RING_CIRCUMFERENCE = 175.93;
  const LEVEL_CLASSES = ["is-ok", "is-warn", "is-error", "is-muted", "is-neutral"];
  const HERO_LEVEL_CLASSES = ["is-ok", "is-partial", "is-warn", "is-error"];
  const SERVICE_ICONS = {
    node: "dns",
    runtime: "memory",
    zlm: "live_tv",
    ffmpeg: "movie",
    gstreamer: "graphic_eq",
    mysql: "database",
    redis: "bolt",
    seaweedfs: "cloud_queue",
  };
  const COPYABLE_KEYS = new Set(["host", "path", "workDir", "endpoint"]);

  const parseJsonScript = (id, fallback) => {
    const el = document.getElementById(id);
    if (!el) return fallback;
    try {
      return JSON.parse(el.textContent || "");
    } catch {
      return fallback;
    }
  };

  let latestReport = parseJsonScript("sf-env-report", { services: [], summary: {} });
  const detailLabels = parseJsonScript("sf-detail-labels", {});
  let activeDrawerKey = null;

  const levelClass = (lvl) => {
    const key = `is-${lvl || "neutral"}`;
    return LEVEL_CLASSES.includes(key) ? key : "is-neutral";
  };

  const displayName = (service) => {
    if (!service) return "—";
    if (service.key === "node") return "本机环境";
    return service.name || service.key || "—";
  };

  const fmtReading = (value) => {
    if (value === null || value === undefined || value === "") return "—";
    if (typeof value === "boolean") return value ? "是" : "否";
    if (Array.isArray(value)) return value.map(fmtReading).join(" · ") || "—";
    if (typeof value === "object") {
      const pairs = Object.entries(value).map(([k, v]) => `${k} ${fmtReading(v)}`);
      return pairs.join(" · ") || "—";
    }
    return String(value);
  };

  const formatLocalTime = (iso) => {
    const timeEl = board.querySelector("[data-env-time]");
    if (!timeEl) return;
    const raw = iso || timeEl.getAttribute("datetime");
    if (!raw) return;
    const dt = new Date(raw);
    if (!Number.isNaN(dt.getTime())) {
      timeEl.setAttribute("datetime", raw);
      timeEl.textContent = dt.toLocaleString("zh-CN", {
        hour12: false,
        month: "2-digit",
        day: "2-digit",
        hour: "2-digit",
        minute: "2-digit",
        second: "2-digit",
      });
    }
  };

  const copyText = async (text, triggerBtn) => {
    if (!text) return;
    try {
      if (navigator.clipboard && navigator.clipboard.writeText) {
        await navigator.clipboard.writeText(text);
      } else {
        const tmp = document.createElement("textarea");
        tmp.value = text;
        tmp.style.position = "fixed";
        tmp.style.opacity = "0";
        document.body.appendChild(tmp);
        tmp.select();
        document.execCommand("copy");
        document.body.removeChild(tmp);
      }
      if (triggerBtn) {
        const original = triggerBtn.textContent;
        triggerBtn.classList.add("is-copied");
        triggerBtn.textContent = "已复制";
        window.setTimeout(() => {
          triggerBtn.classList.remove("is-copied");
          triggerBtn.textContent = original;
        }, 1400);
      }
    } catch {
      /* Ignore clipboard errors when denied by browser policy. */
    }
  };

  const renderHero = (report) => {
    if (!report || typeof report !== "object") return;
    const services = Array.isArray(report.services) ? report.services : [];
    const summary = report.summary || {};

    const total = Number(summary.total ?? services.length) || 0;
    const ok = Number(summary.ok ?? 0) || 0;
    const warn = Number(summary.warn ?? 0) || 0;
    const error = Number(summary.error ?? 0) || 0;

    const readyPct = total ? Math.round((ok * 100) / total) : 0;
    const ringOffset = (RING_CIRCUMFERENCE * (1 - readyPct / 100)).toFixed(2);

    let heroLevel = "partial";
    let heroTitle = "节点部分就绪";
    if (error > 0) {
      heroLevel = "error";
      heroTitle = "存在异常依赖";
    } else if (ok === total && total > 0) {
      heroLevel = "ok";
      heroTitle = "节点全部就绪";
    } else if (warn > 0) {
      heroLevel = "warn";
      heroTitle = "节点部分就绪";
    }

    const alertNames = services
      .filter((s) => s.level === "error" || s.level === "warn")
      .map(displayName);
    const mutedNames = services
      .filter((s) => s.level === "muted")
      .map(displayName);

    let heroNote = "全部依赖连接正常";
    if (alertNames.length) {
      heroNote = `异常/待处理：${alertNames.join("、")}`;
    } else if (mutedNames.length) {
      heroNote = `未配置：${mutedNames.join("、")}`;
    }

    const ringEl = board.querySelector("[data-hero-ring]");
    if (ringEl) {
      ringEl.classList.remove(...HERO_LEVEL_CLASSES);
      ringEl.classList.add(`is-${heroLevel}`);
      ringEl.setAttribute("stroke-dashoffset", ringOffset);
    }
    const pctEl = board.querySelector("[data-hero-pct]");
    if (pctEl) pctEl.textContent = `${readyPct}%`;
    const titleEl = board.querySelector("[data-hero-title]");
    if (titleEl) titleEl.textContent = heroTitle;
    const ratioEl = board.querySelector("[data-hero-ratio]");
    if (ratioEl) ratioEl.textContent = `${ok} / ${total}`;
    const noteEl = board.querySelector("[data-hero-note]");
    if (noteEl) noteEl.textContent = heroNote;

    formatLocalTime(report.sampledAt);

    for (const grpKey of ["runtime", "media", "storage"]) {
      const grpServices = services.filter((s) => s.category === grpKey);
      const grpOk = grpServices.filter((s) => s.level === "ok").length;
      const catEl = board.querySelector(`[data-cat-stat="${grpKey}"] strong`);
      if (catEl) catEl.textContent = `${grpOk}/${grpServices.length}`;
      const zoneCountEl = board.querySelector(`[data-zone-count="${grpKey}"]`);
      if (zoneCountEl) zoneCountEl.textContent = `${grpOk} / ${grpServices.length} 就绪`;
    }
  };

  const updateTile = (service) => {
    if (!service || !service.key) return;
    const tile = board.querySelector(`[data-service-tile="${CSS.escape(service.key)}"]`);
    if (!tile) return;

    const lvlCls = levelClass(service.level);
    tile.classList.remove(...LEVEL_CLASSES);
    tile.classList.add(lvlCls);

    for (const sel of ['[data-tile="icon"]', '[data-tile="dot"]', '[data-tile="state"]']) {
      const el = tile.querySelector(sel);
      if (el) {
        el.classList.remove(...LEVEL_CLASSES);
        el.classList.add(lvlCls);
      }
    }

    const verEl = tile.querySelector('[data-tile="version"]');
    if (verEl) {
      verEl.textContent = service.versionShort || "";
      verEl.hidden = !service.versionShort;
    }

    const stateEl = tile.querySelector('[data-tile="state"]');
    if (stateEl) stateEl.textContent = service.state || "—";

    const latencyEl = tile.querySelector('[data-tile="latency"]');
    if (latencyEl) {
      const showLatency =
        service.latencyMs !== null &&
        service.latencyMs !== undefined &&
        service.level !== "muted";
      latencyEl.textContent = showLatency ? `· ${service.latencyMs} ms` : "";
      latencyEl.hidden = !showLatency;
    }
  };

  const findService = (key) => {
    const services = Array.isArray(latestReport.services) ? latestReport.services : [];
    return services.find((item) => item && item.key === key) || null;
  };

  const renderDrawer = (service) => {
    if (!drawer || !service) return;
    const lvlCls = levelClass(service.level);

    const iconBox = drawer.querySelector('[data-drawer="icon"]');
    if (iconBox) {
      iconBox.classList.remove(...LEVEL_CLASSES);
      iconBox.classList.add(lvlCls);
    }
    const iconName = drawer.querySelector('[data-drawer="icon-name"]');
    if (iconName) iconName.textContent = SERVICE_ICONS[service.key] || "extension";

    const titleEl = drawer.querySelector('[data-drawer="title"]');
    if (titleEl) titleEl.textContent = displayName(service);

    const verEl = drawer.querySelector('[data-drawer="version"]');
    if (verEl) {
      verEl.textContent = service.versionShort || "";
      verEl.hidden = !service.versionShort;
    }

    const metaEl = drawer.querySelector('[data-drawer="meta"]');
    if (metaEl) {
      const latencyText =
        service.latencyMs !== null && service.latencyMs !== undefined
          ? `${service.latencyMs} ms`
          : "—";
      metaEl.textContent = `${service.source || "—"} · ${latencyText}`;
    }

    const dotEl = drawer.querySelector('[data-drawer="dot"]');
    if (dotEl) {
      dotEl.classList.remove(...LEVEL_CLASSES);
      dotEl.classList.add(lvlCls);
    }
    const stateEl = drawer.querySelector('[data-drawer="state"]');
    if (stateEl) {
      stateEl.classList.remove(...LEVEL_CLASSES);
      stateEl.classList.add(lvlCls);
      stateEl.textContent = service.state || "—";
    }

    const adviceEl = drawer.querySelector('[data-drawer="advice"]');
    if (adviceEl) {
      const showAdvice = Boolean(service.advice) && service.level !== "ok";
      adviceEl.classList.remove(...LEVEL_CLASSES);
      adviceEl.classList.add(lvlCls);
      adviceEl.textContent = showAdvice ? service.advice : "";
      adviceEl.hidden = !showAdvice;
    }

    const tbody = drawer.querySelector('[data-drawer="details"]');
    if (tbody) {
      tbody.replaceChildren();
      const entries = Object.entries(service.details || {});
      if (!entries.length) {
        const tr = document.createElement("tr");
        const td = document.createElement("td");
        td.colSpan = 2;
        td.className = "sf-empty-cell";
        td.textContent = "暂无详细检测参数";
        tr.append(td);
        tbody.append(tr);
      } else {
        for (const [k, v] of entries) {
          const tr = document.createElement("tr");
          const th = document.createElement("th");
          th.scope = "row";
          th.textContent = detailLabels[k] || k;

          const td = document.createElement("td");
          const textVal = fmtReading(v);
          const wrap = document.createElement("div");
          wrap.className = "sf-drawer-val-row";
          const code = document.createElement("code");
          code.textContent = textVal;
          wrap.append(code);

          if (COPYABLE_KEYS.has(k) && textVal !== "—") {
            const copyBtn = document.createElement("button");
            copyBtn.type = "button";
            copyBtn.className = "sf-link-btn sf-copy-inline";
            copyBtn.textContent = "复制";
            copyBtn.addEventListener("click", () => copyText(textVal, copyBtn));
            wrap.append(copyBtn);
          }
          td.append(wrap);
          tr.append(th, td);
          tbody.append(tr);
        }
      }
    }

    const envSection = drawer.querySelector('[data-drawer="env-section"]');
    const envCode = drawer.querySelector('[data-drawer="env-code"]');
    if (envSection && envCode) {
      const template = (service.envTemplate || "").trim();
      envCode.textContent = template;
      envSection.hidden = !template;
    }
  };

  const openDrawer = (serviceKey) => {
    if (!drawer) return;
    const service = findService(serviceKey);
    if (!service) return;
    activeDrawerKey = serviceKey;
    renderDrawer(service);
    if (!drawer.open) {
      drawer.showModal();
    }
  };

  const applyReport = (report) => {
    if (!report || typeof report !== "object") return;
    latestReport = report;
    renderHero(report);
    for (const service of report.services || []) {
      updateTile(service);
    }
    if (drawer && drawer.open && activeDrawerKey) {
      const current = findService(activeDrawerKey);
      if (current) renderDrawer(current);
    }
  };

  const runProbe = async (serviceKey, triggerBtn) => {
    if (!probeUrl) return;
    const url = serviceKey
      ? `${probeUrl}?service=${encodeURIComponent(serviceKey)}`
      : `${probeUrl}?force=1`;
    if (triggerBtn) triggerBtn.disabled = true;
    try {
      const response = await fetch(url, {
        cache: "no-store",
        headers: { Accept: "application/json" },
        signal: AbortSignal.timeout(12000),
      });
      if (response.redirected) {
        window.location.assign(response.url);
        return;
      }
      if (!response.ok) return;
      const report = await response.json();
      applyReport(report);
    } catch {
      /* Preserve current dashboard state on transient error. */
    } finally {
      if (triggerBtn) triggerBtn.disabled = false;
    }
  };

  board.addEventListener("click", (event) => {
    const target = event.target instanceof Element ? event.target : null;
    if (!target) return;

    const tile = target.closest("[data-service-tile]");
    if (tile) {
      const key = tile.getAttribute("data-service-tile");
      if (key) openDrawer(key);
      return;
    }

    const drawerProbeBtn = target.closest("[data-drawer-probe]");
    if (drawerProbeBtn) {
      if (activeDrawerKey) runProbe(activeDrawerKey, drawerProbeBtn);
      return;
    }

    const copyEnvBtn = target.closest("[data-copy-env]");
    if (copyEnvBtn && drawer) {
      const code = drawer.querySelector('[data-drawer="env-code"]');
      if (code && code.textContent) copyText(code.textContent, copyEnvBtn);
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

  if (probeAllBtn) {
    probeAllBtn.addEventListener("click", () => runProbe(null, probeAllBtn));
  }
  if (openEnvModalBtn && envDialog) {
    openEnvModalBtn.addEventListener("click", () => envDialog.showModal());
  }
  if (envSearchInput) {
    envSearchInput.addEventListener("input", () => {
      const q = envSearchInput.value.trim().toLowerCase();
      for (const row of board.querySelectorAll("[data-cfg-row]")) {
        const hay = row.getAttribute("data-cfg-row") || "";
        row.hidden = Boolean(q && !hay.includes(q));
      }
    });
  }

  formatLocalTime();
})();

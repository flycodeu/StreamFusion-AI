(() => {
  const board = document.querySelector("[data-dashboard]");
  if (!board) return;

  const snapshotUrl = board.getAttribute("data-snapshot-url");
  if (!snapshotUrl) return;

  const intervalSelect = board.querySelector("[data-refresh-interval]");
  const refreshBtn = board.querySelector("[data-refresh-now]");
  const nicToggle = board.querySelector("[data-nic-toggle]");
  const coresToggle = board.querySelector("[data-cores-toggle]");
  const coresBody = board.querySelector("[data-cores-body]");
  const chartCanvas = board.querySelector("[data-resource-chart]");

  let pending = false;
  let timerId = null;
  let trendChart = null;
  let chartMode = "compute";
  let currentChartMode = null;
  let latestHistory = [];

  const num = (v) =>
    v === null || v === undefined || v === "" || Number.isNaN(Number(v)) ? null : Number(v);

  const fmtReading = (v) => (v === null || v === undefined || v === "" ? "—" : String(v));

  const fmtGib = (mib) => {
    const val = num(mib);
    return val === null ? "—" : (val / 1024).toFixed(1);
  };

  const fmtKbps = (kbps) => {
    const val = num(kbps);
    if (val === null) return "—";
    return val >= 1024 ? `${(val / 1024).toFixed(2)} MB/s` : `${val.toFixed(1)} KB/s`;
  };

  const fmtMbps = (mbps) => {
    const val = num(mbps);
    return val === null ? "—" : `${val.toFixed(2)} Mbps`;
  };

  const fmtUptime = (seconds) => {
    const secs = num(seconds);
    if (secs === null) return "—";
    const s = Math.max(0, Math.floor(secs));
    const days = Math.floor(s / 86400);
    const hours = Math.floor((s % 86400) / 3600);
    const mins = Math.floor((s % 3600) / 60);
    const rem = s % 60;
    if (days > 0) return `${days}d ${hours}h`;
    if (hours > 0) return `${hours}h ${mins}m`;
    if (mins > 0) return `${mins}m ${rem}s`;
    return `${rem}s`;
  };

  const fmtFreq = (mhz) => {
    const val = num(mhz);
    if (val === null || val <= 0) return "";
    return val >= 1000 ? `${(val / 1000).toFixed(2)} GHz` : `${Math.round(val)} MHz`;
  };

  const coreToneClass = (pct) => {
    const val = num(pct) ?? 0;
    if (val >= 90) return "is-danger";
    if (val >= 70) return "is-warn";
    if (val >= 20) return "is-work";
    return "is-idle";
  };

  const renderCpuCores = (perCore, activeCores, busyCores, freqMhz) => {
    const summaryEl = board.querySelector('[data-field="coreSummary"]');
    const grid = board.querySelector('[data-field="coreGrid"]');
    const cores = Array.isArray(perCore) ? perCore : [];

    if (summaryEl) {
      if (!cores.length) {
        summaryEl.textContent = "暂无核心负载数据";
      } else {
        const parts = [`共 ${cores.length} 逻辑核心`, `活跃 ${activeCores ?? 0} 核`];
        if (busyCores) parts.push(`高负载 ${busyCores} 核`);
        const freqLabel = fmtFreq(freqMhz);
        if (freqLabel) parts.push(`主频 ${freqLabel}`);
        summaryEl.textContent = parts.join(" · ");
      }
    }

    if (!grid) return;
    grid.replaceChildren();
    if (!cores.length) {
      grid.append(el("p", "sf-empty-inline", "暂无逻辑核心采样本数据"));
      return;
    }

    cores.forEach((rawPct, idx) => {
      const val = Math.max(0, Math.min(100, num(rawPct) ?? 0));
      const tone = coreToneClass(val);
      const cell = el("div", `sf-core-cell ${tone}`);
      cell.title = `逻辑核心 #${idx}：${val.toFixed(1)}%`;

      const top = el("div", "sf-core-top");
      top.append(el("span", "", `C${idx}`), el("strong", "", `${Math.round(val)}%`));

      const bar = el("div", "sf-core-bar");
      const fill = el("div", `sf-core-fill ${tone}`);
      fill.style.width = `${val}%`;
      bar.append(fill);

      cell.append(top, bar);
      grid.append(cell);
    });
  };

  const toneClass = (pct) => {
    const val = num(pct);
    if (val === null) return "is-ok";
    if (val >= 90) return "is-danger";
    if (val >= 75) return "is-warn";
    return "is-ok";
  };

  const setBar = (barEl, pct) => {
    if (!barEl) return;
    const val = num(pct);
    barEl.style.width = `${Math.max(0, Math.min(100, val ?? 0))}%`;
    barEl.classList.remove("is-ok", "is-warn", "is-danger");
    barEl.classList.add(toneClass(val));
  };

  const copyText = async (text, btn) => {
    if (!text) return;
    try {
      await navigator.clipboard.writeText(text);
    } catch {
      const area = document.createElement("textarea");
      area.value = text;
      area.style.position = "fixed";
      area.style.opacity = "0";
      document.body.append(area);
      area.select();
      document.execCommand("copy");
      area.remove();
    }
    if (btn) {
      btn.classList.add("is-copied");
      window.setTimeout(() => btn.classList.remove("is-copied"), 1400);
    }
  };

  const formatLocalTime = (iso) => {
    const timeEl = board.querySelector('[data-field="sampledAt"]');
    if (!timeEl) return;
    const raw = iso || timeEl.getAttribute("datetime");
    if (!raw) return;
    const parsed = new Date(raw);
    if (!Number.isNaN(parsed.getTime())) {
      timeEl.setAttribute("datetime", raw);
      timeEl.textContent = parsed.toLocaleTimeString("zh-CN", { hour12: false });
    }
  };

  const fmtPointLabel = (iso) => {
    if (!iso) return "";
    const parsed = new Date(iso);
    if (Number.isNaN(parsed.getTime())) return "";
    return parsed.toLocaleTimeString("zh-CN", { hour12: false });
  };

  const renderTrendChart = (history) => {
    const points = Array.isArray(history) ? history : [];
    latestHistory = points;

    const countEl = board.querySelector('[data-field="trendCount"]');
    if (countEl) {
      if (chartMode === "network") {
        const rxVals = points.map((p) => num(p.rxMbps)).filter((v) => v !== null);
        const txVals = points.map((p) => num(p.txMbps)).filter((v) => v !== null);
        const peakRx = rxVals.length ? Math.max(...rxVals).toFixed(2) : "0.00";
        const peakTx = txVals.length ? Math.max(...txVals).toFixed(2) : "0.00";
        countEl.textContent = `最近 ${points.length} 点 · 峰值 入 ${peakRx} / 出 ${peakTx} Mbps`;
      } else {
        countEl.textContent = `内存中最近 ${points.length} 个采样点`;
      }
    }

    if (!chartCanvas || typeof window.Chart !== "function") return;
    const labels = points.map((p) => fmtPointLabel(p.at));
    let datasets = [];
    let yScale = {};

    if (chartMode === "network") {
      const rxSeries = points.map((p) => {
        const mbps = num(p.rxMbps);
        if (mbps !== null) return mbps;
        const kbps = num(p.rxKbps);
        return kbps !== null ? Number(((kbps * 8) / 1000).toFixed(2)) : null;
      });
      const txSeries = points.map((p) => {
        const mbps = num(p.txMbps);
        if (mbps !== null) return mbps;
        const kbps = num(p.txKbps);
        return kbps !== null ? Number(((kbps * 8) / 1000).toFixed(2)) : null;
      });
      datasets = [
        {
          label: "入站 Mbps",
          data: rxSeries,
          borderColor: "#2563eb",
          backgroundColor: "rgba(37, 99, 235, 0.1)",
          borderWidth: 2,
          pointRadius: 2,
          tension: 0.25,
          fill: true,
        },
        {
          label: "出站 Mbps",
          data: txSeries,
          borderColor: "#059669",
          backgroundColor: "transparent",
          borderWidth: 2,
          pointRadius: 2,
          tension: 0.25,
        },
      ];
      yScale = {
        min: 0,
        suggestedMax: 1,
        grid: { color: "#f1f5f9" },
        ticks: {
          maxTicksLimit: 5,
          font: { size: 11 },
          color: "#64748b",
          callback: (v) => `${v} Mbps`,
        },
      };
    } else {
      const cpuSeries = points.map((p) => num(p.cpu));
      const memSeries = points.map((p) => num(p.mem));
      const gpuSeries = points.map((p) => num(p.gpu));
      const vramSeries = points.map((p) => num(p.vram));
      const hasGpu = gpuSeries.some((v) => v !== null) || vramSeries.some((v) => v !== null);

      datasets = [
        {
          label: "CPU %",
          data: cpuSeries,
          borderColor: "#2563eb",
          backgroundColor: "rgba(37, 99, 235, 0.08)",
          borderWidth: 2,
          pointRadius: 2,
          tension: 0.25,
          fill: true,
        },
        {
          label: "内存 %",
          data: memSeries,
          borderColor: "#0891b2",
          backgroundColor: "transparent",
          borderWidth: 2,
          pointRadius: 2,
          tension: 0.25,
        },
      ];
      if (hasGpu) {
        datasets.push(
          {
            label: "GPU %",
            data: gpuSeries,
            borderColor: "#7c3aed",
            backgroundColor: "transparent",
            borderWidth: 2,
            pointRadius: 2,
            tension: 0.25,
          },
          {
            label: "显存 %",
            data: vramSeries,
            borderColor: "#d97706",
            backgroundColor: "transparent",
            borderWidth: 1.75,
            borderDash: [4, 3],
            pointRadius: 1.5,
            tension: 0.25,
          }
        );
      }
      yScale = {
        min: 0,
        max: 100,
        grid: { color: "#f1f5f9" },
        ticks: {
          stepSize: 25,
          font: { size: 11 },
          color: "#64748b",
          callback: (v) => `${v}%`,
        },
      };
    }

    if (trendChart && currentChartMode !== chartMode) {
      trendChart.destroy();
      trendChart = null;
    }

    if (!trendChart) {
      currentChartMode = chartMode;
      trendChart = new window.Chart(chartCanvas, {
        type: "line",
        data: { labels, datasets },
        options: {
          responsive: true,
          maintainAspectRatio: false,
          animation: false,
          interaction: { mode: "index", intersect: false },
          plugins: {
            legend: {
              position: "top",
              align: "end",
              labels: { boxWidth: 10, boxHeight: 2, usePointStyle: false, font: { size: 12 } },
            },
          },
          scales: {
            x: {
              grid: { display: false },
              ticks: { maxTicksLimit: 6, font: { size: 11 }, color: "#64748b" },
            },
            y: yScale,
          },
        },
      });
    } else {
      trendChart.data.labels = labels;
      trendChart.data.datasets = datasets;
      trendChart.update("none");
    }
  };

  const el = (tag, className, text) => {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined) node.textContent = text;
    return node;
  };

  const makeCopyBtn = (value, label) => {
    const btn = el("button", "sf-copy-btn");
    btn.type = "button";
    btn.setAttribute("data-copy", value);
    btn.title = label;
    btn.setAttribute("aria-label", label);
    btn.append(el("span", "material-symbols-outlined", "content_copy"));
    return btn;
  };

  const renderProcesses = (processes) => {
    const list = board.querySelector('[data-field="processList"]');
    if (!list) return;
    list.replaceChildren();
    if (!processes.length) {
      list.append(el("p", "sf-empty-inline", "暂无已采集进程"));
      return;
    }

    for (const proc of processes) {
      const row = el("div", "sf-proc-row");
      const main = el("div", "sf-proc-main");
      const activeService =
        proc.service === "Node Agent" || proc.service === "Algorithm Runtime";
      main.append(
        el("span", `sf-dot ${activeService ? "is-ok" : "is-neutral"}`),
        el("strong", "", proc.service || proc.name || "process")
      );
      if (Array.isArray(proc.ports)) {
        for (const p of proc.ports) {
          main.append(el("span", "sf-port-chip", `:${p}`));
        }
      }

      const metrics = el("div", "sf-proc-metrics");
      const pidWrap = el("span", "sf-pid-wrap");
      pidWrap.append(el("code", "", `PID ${proc.pid}`), makeCopyBtn(String(proc.pid), "复制 PID"));
      metrics.append(
        pidWrap,
        el("span", "", `${fmtReading(proc.rssMiB)} MiB`),
        el("span", "", `CPU ${fmtReading(proc.cpuPercent)}%`),
        el("span", "", fmtUptime(proc.uptimeSeconds))
      );

      row.append(main, metrics);
      list.append(row);
    }
  };

  const renderGpus = (gpus) => {
    const countEl = board.querySelector('[data-field="gpuCount"]');
    if (countEl) countEl.textContent = `${gpus.length} 张设备`;

    const list = board.querySelector('[data-field="gpuList"]');
    if (!list) return;
    list.replaceChildren();
    if (!gpus.length) {
      list.append(el("p", "sf-empty-inline", "当前主机未检测到 GPU 设备"));
      return;
    }

    gpus.forEach((card, idx) => {
      const slot = el("article", "sf-gpu-slot");
      const head = el("div", "sf-gpu-slot-head");
      const left = el("div");
      left.append(el("h3", "", `#${idx} ${card.name || "GPU"}`));
      const tempText = card.temperatureC != null ? ` · ${card.temperatureC} °C` : "";
      left.append(el("span", "sf-meta-text", `驱动 ${fmtReading(card.driver)}${tempText}`));
      head.append(left);

      if (card.uuid) {
        const copyUuidBtn = el("button", "sf-btn sf-btn-default sf-btn-xs");
        copyUuidBtn.type = "button";
        copyUuidBtn.setAttribute("data-copy", card.uuid);
        copyUuidBtn.title = card.uuid;
        copyUuidBtn.append(
          el("span", "material-symbols-outlined", "content_copy"),
          el("span", "", "复制 UUID")
        );
        head.append(copyUuidBtn);
      }

      const meters = el("div", "sf-gpu-meters");

      const utilBox = el("div");
      const utilLabel = el("div", "sf-meter-label");
      utilLabel.append(
        el("span", "", "核心利用率"),
        el("strong", "", num(card.gpuPercent) !== null ? `${card.gpuPercent}%` : "—")
      );
      const utilBar = el("div", "sf-kpi-bar");
      const utilFill = el("div", `sf-kpi-bar-fill ${toneClass(card.gpuPercent)}`);
      utilFill.style.width = `${Math.max(0, Math.min(100, num(card.gpuPercent) ?? 0))}%`;
      utilBar.append(utilFill);
      utilBox.append(utilLabel, utilBar);

      const memBox = el("div");
      const memLabel = el("div", "sf-meter-label");
      memLabel.append(
        el("span", "", "显存占用"),
        el("strong", "", `${fmtGib(card.usedMiB)} / ${fmtGib(card.totalMiB)} GiB`)
      );
      const memBar = el("div", "sf-kpi-bar");
      const memFill = el("div", `sf-kpi-bar-fill ${toneClass(card.memoryPercent)}`);
      memFill.style.width = `${Math.max(0, Math.min(100, num(card.memoryPercent) ?? 0))}%`;
      memBar.append(memFill);
      memBox.append(memLabel, memBar);

      meters.append(utilBox, memBox);
      slot.append(head, meters);
      list.append(slot);
    });
  };

  const applyNicFilter = () => {
    const list = board.querySelector('[data-field="nicList"]');
    if (!list) return;
    list.classList.toggle("show-all", Boolean(nicToggle && nicToggle.checked));
  };

  const makeStatChip = (label, valueText, extraClass) => {
    const span = el("span", `sf-net-stat${extraClass ? ` ${extraClass}` : ""}`);
    span.append(document.createTextNode(`${label} `), el("strong", "", valueText));
    return span;
  };

  const renderNetSummary = (summary) => {
    const box = board.querySelector('[data-field="netSummary"]');
    if (!box) return;
    if (!summary || typeof summary !== "object") {
      box.hidden = true;
      box.replaceChildren();
      return;
    }
    box.hidden = false;
    box.replaceChildren();

    box.append(
      makeStatChip("入站", fmtMbps(summary.rxMbps)),
      makeStatChip("出站", fmtMbps(summary.txMbps))
    );

    const dropDelta = summary.dropDelta;
    const errDelta = summary.errDelta;
    box.append(
      makeStatChip(
        "丢包/错包",
        `${fmtReading(dropDelta)} / ${fmtReading(errDelta)}`,
        dropDelta > 0 || errDelta > 0 ? "is-warn" : ""
      )
    );

    if (summary.sockets && typeof summary.sockets === "object") {
      const s = summary.sockets;
      const sockSpan = el("span", "sf-net-stat");
      if (summary.socketsSampledAt) sockSpan.title = `连接采样 ${new Date(summary.socketsSampledAt).toLocaleTimeString()}`;
      sockSpan.append(
        document.createTextNode("TCP 活跃 "),
        el("strong", "", String(s.established ?? 0)),
        document.createTextNode(" · TW "),
        el("strong", "", String(s.timeWait ?? 0)),
        document.createTextNode(" · UDP "),
        el("strong", "", String(s.udp ?? 0))
      );
      box.append(sockSpan);
    }

    const snmp = summary.linuxSnmp;
    if (snmp && (snmp.udpRcvbufErrDelta > 0 || snmp.tcpRetransDelta > 0)) {
      box.append(
        el(
          "span",
          "sf-net-alert is-warn",
          `内核 UDP 溢出 +${snmp.udpRcvbufErrDelta ?? 0} · TCP 重传 +${snmp.tcpRetransDelta ?? 0}`
        )
      );
    }
  };

  const renderNics = (nics) => {
    const list = board.querySelector('[data-field="nicList"]');
    if (!list) return;
    list.replaceChildren();
    if (!nics.length) {
      list.append(el("p", "sf-empty-inline", "暂无网络接口信息"));
      return;
    }

    const hasPrimary = nics.some((n) => n.isUp && !n.isVirtual);
    for (const nic of nics) {
      const isExtra = hasPrimary && (nic.isVirtual || !nic.isUp);
      const item = el("div", `sf-nic-item${isExtra ? " is-extra" : ""}`);

      const top = el("div", "sf-nic-top");
      const nameWrap = el("span", "sf-nic-name");
      nameWrap.append(
        el("span", `sf-dot ${nic.isUp ? "is-ok" : "is-muted"}`),
        el("strong", "", nic.name || "nic")
      );
      if (nic.isVirtual) nameWrap.append(el("span", "sf-mini-tag", "虚拟"));
      if (nic.speed) nameWrap.append(el("span", "sf-mini-tag", nic.speed));
      if (nic.duplex) nameWrap.append(el("span", "sf-mini-tag", nic.duplex));
      if (nic.mtu) nameWrap.append(el("span", "sf-mini-tag", `MTU ${nic.mtu}`));

      const rateText =
        num(nic.rxMbps) !== null
          ? `↓ ${fmtMbps(nic.rxMbps)} · ↑ ${fmtMbps(nic.txMbps)}`
          : `↓ ${fmtKbps(nic.rxKbps)} · ↑ ${fmtKbps(nic.txKbps)}`;
      const rates = el("span", "sf-nic-rates", rateText);
      top.append(nameWrap, rates);
      item.append(top);

      if (num(nic.linkUtilPercent) !== null) {
        const utilRow = el("div", "sf-nic-util");
        const bar = el("div", "sf-kpi-bar");
        const fill = el("div", `sf-kpi-bar-fill ${toneClass(nic.linkUtilPercent)}`);
        fill.style.width = `${Math.max(0, Math.min(100, num(nic.linkUtilPercent) ?? 0))}%`;
        bar.append(fill);
        utilRow.append(bar, el("span", "sf-meta-text", `链路 ${nic.linkUtilPercent}%`));
        item.append(utilRow);
      }

      const foot = el("div", "sf-nic-foot");
      const addrRow = el("div", "sf-nic-addr-row");
      const addrText = fmtReading(nic.addresses);
      const code = el("code", "sf-truncate", addrText);
      code.title = addrText;
      addrRow.append(code);
      if (nic.addresses && nic.addresses !== "无已分配地址") {
        addrRow.append(makeCopyBtn(nic.addresses, "复制 IP 地址"));
      }
      foot.append(addrRow);

      const meta = el("div", "sf-nic-meta");
      if (num(nic.rxPps) !== null) {
        meta.append(el("span", "", `↓ ${nic.rxPps} / ↑ ${nic.txPps} pps`));
      }
      if (num(nic.bytesRecvGiB) !== null) {
        meta.append(el("span", "", `累计 ${nic.bytesRecvGiB} / ${nic.bytesSentGiB} GiB`));
      }
      if ((nic.dropDelta || 0) > 0 || (nic.errDelta || 0) > 0) {
        meta.append(
          el(
            "span",
            "sf-net-alert is-error",
            `窗口 丢${nic.dropDelta || 0}/错${nic.errDelta || 0}`
          )
        );
      } else if ((nic.dropTotal || 0) > 0 || (nic.errTotal || 0) > 0) {
        meta.append(
          el(
            "span",
            "sf-net-alert is-warn",
            `累计 丢${nic.dropTotal || 0}/错${nic.errTotal || 0}`
          )
        );
      }
      if (meta.childNodes.length) foot.append(meta);

      item.append(foot);
      list.append(item);
    }
    applyNicFilter();
  };

  const updateRuntimeIndicators = (healthy) => {
    const label = healthy == null ? "待检" : healthy ? "在线" : "未连接";
    const pill = board.querySelector('[data-field="runtimePill"]');
    if (pill) {
      const dot = pill.querySelector(".sf-dot");
      if (dot) {
        dot.classList.remove("is-ok", "is-warn", "is-muted");
        dot.classList.add(healthy == null ? "is-muted" : healthy ? "is-ok" : "is-warn");
      }
      const text = pill.querySelector('[data-field="runtimeText"]');
      if (text) text.textContent = `Runtime ${label}`;
    }
    const hint = board.querySelector('[data-field="runtimeOfflineHint"]');
    if (hint) hint.hidden = healthy !== false;

    const headerChip = document.querySelector("[data-header-runtime]");
    if (headerChip) {
      const hDot = headerChip.querySelector(".sf-dot");
      const hText = headerChip.querySelector("[data-header-runtime-text]");
      if (hDot) {
        hDot.classList.remove("is-ok", "is-muted", "is-unknown");
        hDot.classList.add(healthy ? "is-ok" : "is-muted");
      }
      if (hText) hText.textContent = `Runtime ${label}`;
    }
  };

  const applySnapshot = (data) => {
    if (!data || typeof data !== "object") return;

    const hostEl = board.querySelector('[data-field="host"]');
    if (hostEl && data.host) hostEl.textContent = data.host;

    const sysEl = board.querySelector('[data-field="hostSystem"]');
    if (sysEl) sysEl.textContent = `${fmtReading(data.system)} · ${fmtReading(data.architecture)}`;

    const uptimeEl = board.querySelector('[data-field="hostUptime"]');
    if (uptimeEl) uptimeEl.textContent = fmtUptime(data.hostUptimeSeconds);

    const loadSepEl = board.querySelector('[data-field="loadSep"]');
    const loadEl = board.querySelector('[data-field="hostLoad"]');
    const hasLoad = Array.isArray(data.loadAvg) && data.loadAvg.length > 0;
    if (loadSepEl) loadSepEl.hidden = !hasLoad;
    if (loadEl) {
      loadEl.hidden = !hasLoad;
      loadEl.textContent = hasLoad ? `负载 ${data.loadAvg.join(" / ")}` : "";
    }

    const errBox = board.querySelector('[data-field="samplingError"]');
    const errText = board.querySelector('[data-field="samplingErrorText"]');
    if (errBox && errText) {
      errBox.hidden = !data.samplingError;
      errText.textContent = data.samplingError || "";
    }

    updateRuntimeIndicators(data.runtimeHealthy);
    formatLocalTime(data.sampledAt);

    // KPI 1: CPU
    const cpuPct = num(data.cpuPercent);
    const cpuVal = board.querySelector('[data-field="cpuPercent"]');
    if (cpuVal) cpuVal.textContent = cpuPct !== null ? `${cpuPct}%` : "—";
    const cpuActiveEl = board.querySelector('[data-field="cpuActive"]');
    if (cpuActiveEl) {
      cpuActiveEl.textContent =
        data.cpuActiveCores != null && data.logical
          ? `活跃 ${data.cpuActiveCores} / ${data.logical} 核`
          : "";
    }
    setBar(board.querySelector('[data-field="cpuBar"]'), cpuPct);
    const cpuStatus = board.querySelector('[data-field="cpuStatus"]');
    if (cpuStatus) {
      const dot = cpuStatus.querySelector(".sf-dot");
      const lbl = cpuStatus.querySelector("span:last-child");
      if (dot) {
        dot.classList.remove("is-muted", "is-ok", "is-warn", "is-danger");
        dot.classList.add(cpuPct === null ? "is-muted" : toneClass(cpuPct));
      }
      if (lbl) lbl.textContent = cpuPct === null ? "等待采样" : cpuPct >= 90 ? "高负载" : cpuPct >= 75 ? "偏高" : "正常";
    }
    const cpuMeta = board.querySelector('[data-field="cpuMeta"]');
    if (cpuMeta) {
      const freqLabel = fmtFreq(data.cpuFreqMhz);
      const freqPart = freqLabel ? ` · ${freqLabel}` : "";
      cpuMeta.textContent = `${fmtReading(data.physical)} 核 ${fmtReading(data.logical)} 线程${freqPart} · ${fmtReading(data.cpu)}`;
      cpuMeta.title = fmtReading(data.cpu);
    }

    // KPI 2: Memory
    const memPct = num(data.memoryPercent);
    const memUsed = board.querySelector('[data-field="memUsed"]');
    const memTotal = board.querySelector('[data-field="memTotal"]');
    if (memUsed) memUsed.textContent = fmtGib(data.memoryUsedMiB);
    if (memTotal) memTotal.textContent = `/ ${fmtGib(data.memoryTotalMiB)} GiB`;
    setBar(board.querySelector('[data-field="memBar"]'), memPct);
    const memStatus = board.querySelector('[data-field="memStatus"]');
    if (memStatus) {
      const dot = memStatus.querySelector(".sf-dot");
      const lbl = memStatus.querySelector("span:last-child");
      if (dot) {
        dot.classList.remove("is-ok", "is-warn", "is-danger");
        dot.classList.add(toneClass(memPct));
      }
      if (lbl) lbl.textContent = memPct !== null ? `${memPct}%` : "—";
    }
    const memMeta = board.querySelector('[data-field="memMeta"]');
    if (memMeta) memMeta.textContent = `可用 ${fmtGib(data.memoryAvailableMiB)} GiB`;

    // KPI 3: GPU
    const gs = data.gpuSummary || {};
    const gpuPct = num(gs.gpuPercent);
    const gpuVal = board.querySelector('[data-field="gpuPercent"]');
    if (gpuVal) gpuVal.textContent = gpuPct !== null ? `${gpuPct}%` : "—";
    setBar(board.querySelector('[data-field="gpuBar"]'), gpuPct);
    const gpuStatus = board.querySelector('[data-field="gpuStatus"]');
    if (gpuStatus) {
      const dot = gpuStatus.querySelector(".sf-dot");
      const lbl = gpuStatus.querySelector("span:last-child");
      if (dot) {
        dot.classList.remove("is-ok", "is-muted");
        dot.classList.add(gs.count > 0 ? "is-ok" : "is-muted");
      }
      if (lbl) {
        lbl.textContent =
          num(gs.vramPercent) !== null ? `显存 ${gs.vramPercent}%` : gs.count > 0 ? "在位" : "CPU 模式";
      }
    }
    const gpuMeta = board.querySelector('[data-field="gpuMeta"]');
    if (gpuMeta) {
      if (gs.totalMiB) {
        const temp = gs.maxTempC != null ? ` · ${gs.maxTempC}°C` : "";
        gpuMeta.textContent = `显存 ${fmtGib(gs.usedMiB)} / ${fmtGib(gs.totalMiB)} GiB${temp}`;
      } else if (gs.primaryName) {
        gpuMeta.textContent = gs.primaryName;
      } else {
        gpuMeta.textContent = "未检测到独立 GPU";
      }
    }

    // KPI 4: Network & Disk
    const netEl = board.querySelector('[data-field="netTotal"]');
    const ns = data.networkSummary || {};
    if (netEl) {
      netEl.textContent =
        num(ns.rxMbps) !== null
          ? `↓ ${fmtMbps(ns.rxMbps)} · ↑ ${fmtMbps(ns.txMbps)}`
          : `↓ ${fmtKbps(data.netRxKbps)} · ↑ ${fmtKbps(data.netTxKbps)}`;
    }
    const diskPct = num(data.diskPercent);
    setBar(board.querySelector('[data-field="diskBar"]'), diskPct);
    const diskStatus = board.querySelector('[data-field="diskStatus"]');
    if (diskStatus) {
      const dot = diskStatus.querySelector(".sf-dot");
      const lbl = diskStatus.querySelector("span:last-child");
      if (dot) {
        dot.classList.remove("is-ok", "is-warn", "is-danger");
        dot.classList.add(toneClass(diskPct));
      }
      if (lbl) lbl.textContent = diskPct !== null ? `工作卷 ${diskPct}%` : "工作卷 —";
    }
    const diskMeta = board.querySelector('[data-field="diskMeta"]');
    if (diskMeta) {
      const ioPart =
        data.diskReadKbps != null
          ? ` · 磁盘 读 ${fmtKbps(data.diskReadKbps)} / 写 ${fmtKbps(data.diskWriteKbps)}`
          : `（余 ${fmtGib(data.diskFreeMiB)} GiB）`;
      diskMeta.textContent = `工作卷 ${fmtGib(data.diskUsedMiB)} / ${fmtGib(data.diskTotalMiB)} GiB${ioPart}`;
    }

    renderTrendChart(data.history || []);
    renderProcesses(Array.isArray(data.processes) ? data.processes : []);
    renderCpuCores(data.cpuPerCore, data.cpuActiveCores, data.cpuBusyCores, data.cpuFreqMhz);
    renderGpus(Array.isArray(data.gpus) ? data.gpus : []);
    renderNetSummary(data.networkSummary);
    renderNics(Array.isArray(data.network) ? data.network : []);
  };

  const fetchSnapshot = async (force = false) => {
    if (pending) return;
    pending = true;
    if (force && refreshBtn) {
      refreshBtn.disabled = true;
      refreshBtn.classList.add("is-loading");
    }
    try {
      const url = force ? `${snapshotUrl}?force=1` : snapshotUrl;
      const response = await fetch(url, {
        cache: "no-store",
        headers: { Accept: "application/json" },
        signal: AbortSignal.timeout(8000),
      });
      if (response.redirected) {
        window.location.assign(response.url);
        return;
      }
      if (response.status === 401 || response.status === 403) {
        window.location.reload();
        return;
      }
      if (!response.ok) return;
      const payload = await response.json();
      applySnapshot(payload);
    } catch {
      /* Preserve latest rendered snapshot on transient timeout. */
    } finally {
      pending = false;
      if (refreshBtn) {
        refreshBtn.disabled = false;
        refreshBtn.classList.remove("is-loading");
      }
    }
  };

  const schedulePolling = () => {
    if (timerId !== null) {
      window.clearInterval(timerId);
      timerId = null;
    }
    const ms = intervalSelect ? Number(intervalSelect.value) : 5000;
    if (ms > 0) {
      timerId = window.setInterval(() => {
        if (!document.hidden) fetchSnapshot(false);
      }, ms);
    }
  };

  board.addEventListener("click", (event) => {
    const target = event.target instanceof Element ? event.target : null;
    if (!target) return;
    const modeBtn = target.closest("[data-chart-mode]");
    if (modeBtn) {
      const nextMode = modeBtn.getAttribute("data-chart-mode") || "compute";
      if (nextMode !== chartMode) {
        chartMode = nextMode;
        for (const tab of board.querySelectorAll("[data-chart-mode]")) {
          const active = tab.getAttribute("data-chart-mode") === chartMode;
          tab.classList.toggle("is-active", active);
          tab.setAttribute("aria-selected", active ? "true" : "false");
        }
        renderTrendChart(latestHistory);
      }
      return;
    }
    const copyBtn = target.closest("[data-copy]");
    if (copyBtn) {
      copyText(copyBtn.getAttribute("data-copy") || "", copyBtn);
    }
  });

  if (refreshBtn) {
    refreshBtn.addEventListener("click", () => fetchSnapshot(true));
  }
  if (intervalSelect) {
    intervalSelect.addEventListener("change", schedulePolling);
  }
  if (nicToggle) {
    nicToggle.addEventListener("change", applyNicFilter);
  }
  if (coresToggle && coresBody) {
    coresToggle.addEventListener("click", () => {
      const collapsed = !coresBody.hidden;
      coresBody.hidden = collapsed;
      coresToggle.setAttribute("aria-expanded", collapsed ? "false" : "true");
      coresToggle.textContent = collapsed ? "展开" : "收起";
    });
  }

  formatLocalTime();
  const initialHistoryEl = document.getElementById("sf-initial-history");
  if (initialHistoryEl) {
    try {
      renderTrendChart(JSON.parse(initialHistoryEl.textContent || "[]"));
    } catch {
      renderTrendChart([]);
    }
  } else {
    renderTrendChart([]);
  }
  applyNicFilter();
  schedulePolling();
})();

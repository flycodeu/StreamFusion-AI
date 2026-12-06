(() => {
  const root = document.querySelector("[data-log-viewer]");
  if (!root) return;

  const form = root.querySelector("[data-log-form]");
  const fileSelect = root.querySelector("[data-file-select]");
  const body = root.querySelector("[data-log-body]");
  const wrapToggle = root.querySelector("[data-log-wrap]");
  const copyBtn = root.querySelector("[data-log-copy]");

  if (form) {
    form.addEventListener("change", (event) => {
      const target = event.target;
      if (!(target instanceof HTMLElement)) return;

      if (target.matches("[data-date-switch]") && target instanceof HTMLInputElement && target.value) {
        const legacyHidden = form.querySelector("[data-legacy-day]");
        if (legacyHidden) legacyHidden.remove();
        target.name = "day";
        if (fileSelect) fileSelect.disabled = true;
        form.requestSubmit();
        return;
      }

      if (target.matches("[data-auto-submit]")) {
        if (target.matches("[data-reset-file]") && fileSelect) {
          fileSelect.disabled = true;
        }
        form.requestSubmit();
      }
    });
  }

  if (wrapToggle && body) {
    const syncWrap = () => {
      body.classList.toggle("is-nowrap", !wrapToggle.checked);
    };
    wrapToggle.addEventListener("change", syncWrap);
    syncWrap();
  }

  if (copyBtn && body) {
    copyBtn.addEventListener("click", async () => {
      const lines = Array.from(body.querySelectorAll(".log-row-main")).map((el) =>
        (el.textContent || "").trim()
      );
      const text = lines.filter(Boolean).join("\n");
      if (!text) return;
      try {
        if (navigator.clipboard && navigator.clipboard.writeText) {
          await navigator.clipboard.writeText(text);
        } else {
          const area = document.createElement("textarea");
          area.value = text;
          area.style.position = "fixed";
          area.style.opacity = "0";
          document.body.append(area);
          area.select();
          document.execCommand("copy");
          area.remove();
        }
        const prev = copyBtn.textContent;
        copyBtn.classList.add("is-copied");
        copyBtn.textContent = "已复制";
        window.setTimeout(() => {
          copyBtn.classList.remove("is-copied");
          copyBtn.textContent = prev;
        }, 1400);
      } catch {
        /* Ignore clipboard denial from browser permissions. */
      }
    });
  }
})();

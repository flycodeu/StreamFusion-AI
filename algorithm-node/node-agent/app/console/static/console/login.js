(() => {
  const form = document.getElementById("node-login-form");
  if (!form) return;

  const button = form.querySelector('button[type="submit"]');
  const label = button ? button.querySelector("[data-submit-label]") : null;
  const initialLabel = label ? label.textContent : "登录控制台";
  const usernameInput = form.querySelector('input[name="username"]');
  const passwordInput = form.querySelector('input[name="password"]');
  const toggleBtn = form.querySelector("[data-toggle-password]");
  const capsHint = form.querySelector("[data-caps-hint]");

  if (usernameInput && !usernameInput.value) {
    usernameInput.focus();
  }

  if (toggleBtn && passwordInput) {
    const icon = toggleBtn.querySelector(".material-symbols-outlined");
    toggleBtn.addEventListener("click", () => {
      const reveal = passwordInput.type === "password";
      passwordInput.type = reveal ? "text" : "password";
      toggleBtn.setAttribute("aria-pressed", reveal ? "true" : "false");
      toggleBtn.setAttribute("aria-label", reveal ? "隐藏密码" : "显示密码");
      if (icon) icon.textContent = reveal ? "visibility_off" : "visibility";
    });
  }

  if (passwordInput && capsHint) {
    const updateCaps = (event) => {
      if (typeof event.getModifierState === "function") {
        capsHint.hidden = !event.getModifierState("CapsLock");
      }
    };
    passwordInput.addEventListener("keydown", updateCaps);
    passwordInput.addEventListener("keyup", updateCaps);
    passwordInput.addEventListener("blur", () => {
      capsHint.hidden = true;
    });
  }

  if (button && label) {
    form.addEventListener("submit", (event) => {
      if (button.disabled) {
        event.preventDefault();
        return;
      }
      button.disabled = true;
      form.classList.add("is-submitting");
      label.textContent = "登录中…";
    });

    window.addEventListener("pageshow", () => {
      button.disabled = false;
      form.classList.remove("is-submitting");
      label.textContent = initialLabel;
    });
  }
})();

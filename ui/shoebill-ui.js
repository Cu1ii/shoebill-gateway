/*!
 * Shoebill Gateway UI — Zero-Dependency Runtime Helper (v0.2)
 * IIFE build: works identically over file:// and http:// without bundler or CORS.
 */
(function (global) {
  "use strict";

  var THEME_STORAGE_KEY = "sb-theme";
  var ADMIN_TOKEN_DEMO_KEY = "sb-admin-token-demo";

  function safeStorageGet(key) {
    try {
      return global.localStorage ? global.localStorage.getItem(key) : null;
    } catch (_) {
      return null;
    }
  }

  function safeStorageSet(key, val) {
    try {
      if (global.localStorage) {
        global.localStorage.setItem(key, val);
      }
    } catch (_) {
      /* ignore storage errors in restricted contexts */
    }
  }

  function updateGrafanaThemeUrls(theme) {
    var iframes = document.querySelectorAll("[data-sb-grafana-src]");
    iframes.forEach(function (iframe) {
      var base = iframe.getAttribute("data-sb-grafana-src");
      if (!base) return;
      var updated = setQueryParam(base, "theme", theme);
      iframe.setAttribute("data-sb-grafana-src", updated);
      if (iframe.getAttribute("src")) {
        iframe.setAttribute("src", updated);
      }
    });

    var labels = document.querySelectorAll("[data-sb-grafana-url-label]");
    labels.forEach(function (el) {
      var template = el.getAttribute("data-sb-grafana-url-label");
      if (!template) return;
      el.textContent = setQueryParam(template, "theme", theme);
    });

    var pills = document.querySelectorAll("[data-sb-grafana-theme-pill]");
    pills.forEach(function (el) {
      el.textContent = "theme=" + theme;
    });
  }

  function setQueryParam(urlStr, key, value) {
    var pattern = new RegExp("([?&])" + key + "=[^&]*");
    if (pattern.test(urlStr)) {
      return urlStr.replace(pattern, "$1" + key + "=" + encodeURIComponent(value));
    }
    return urlStr + (urlStr.indexOf("?") === -1 ? "?" : "&") + key + "=" + encodeURIComponent(value);
  }

  function setTheme(theme) {
    var resolved = theme === "dark" ? "dark" : "light";
    document.documentElement.setAttribute("data-theme", resolved);
    safeStorageSet(THEME_STORAGE_KEY, resolved);

    var themeBtns = document.querySelectorAll("[data-sb-theme-set]");
    themeBtns.forEach(function (btn) {
      var isTarget = btn.getAttribute("data-sb-theme-set") === resolved;
      btn.classList.toggle("is-active", isTarget);
      btn.setAttribute("aria-pressed", String(isTarget));
    });

    var toggleLabels = document.querySelectorAll("[data-sb-theme-label]");
    toggleLabels.forEach(function (el) {
      el.textContent = resolved === "dark" ? "深色 Dark" : "浅色 Light";
    });

    updateGrafanaThemeUrls(resolved);
    return resolved;
  }

  function toggleTheme() {
    var current = document.documentElement.getAttribute("data-theme") || "light";
    return setTheme(current === "dark" ? "light" : "dark");
  }

  function initTheme() {
    var saved = safeStorageGet(THEME_STORAGE_KEY);
    var initial = saved === "dark" || saved === "light" ? saved : "light";
    setTheme(initial);

    document.addEventListener("click", function (ev) {
      var setBtn = ev.target.closest("[data-sb-theme-set]");
      if (setBtn) {
        setTheme(setBtn.getAttribute("data-sb-theme-set"));
        return;
      }
      var toggleBtn = ev.target.closest("[data-sb-theme-toggle]");
      if (toggleBtn) {
        toggleTheme();
      }
    });
  }

  /* Sidebar View Switcher & Tab Groups */
  function activateView(viewId) {
    if (!viewId) return;
    var views = document.querySelectorAll("[data-sb-view]");
    if (!views.length) return;

    views.forEach(function (panel) {
      var match = panel.getAttribute("data-sb-view") === viewId;
      panel.hidden = !match;
    });

    var navItems = document.querySelectorAll("[data-sb-view-target]");
    var activeTitle = "";
    navItems.forEach(function (item) {
      var match = item.getAttribute("data-sb-view-target") === viewId;
      item.classList.toggle("is-active", match);
      item.setAttribute("aria-current", match ? "page" : "false");
      if (match) {
        activeTitle = item.getAttribute("data-sb-view-title") || item.textContent.trim();
      }
    });

    var crumb = document.querySelector("[data-sb-breadcrumb-current]");
    if (crumb && activeTitle) {
      crumb.textContent = activeTitle;
    }

    global.scrollTo({ top: 0, behavior: "auto" });
  }

  function initSidebarNav() {
    document.addEventListener("click", function (ev) {
      var nav = ev.target.closest("[data-sb-view-target]");
      if (!nav) return;
      ev.preventDefault();
      activateView(nav.getAttribute("data-sb-view-target"));
    });
  }

  function initTabs() {
    document.addEventListener("click", function (ev) {
      var trigger = ev.target.closest("[data-sb-tab-target]");
      if (!trigger) return;
      var groupEl = trigger.closest("[data-sb-tab-group]");
      if (!groupEl) return;

      var groupName = groupEl.getAttribute("data-sb-tab-group");
      var target = trigger.getAttribute("data-sb-tab-target");

      var triggers = groupEl.querySelectorAll("[data-sb-tab-target]");
      triggers.forEach(function (btn) {
        var active = btn.getAttribute("data-sb-tab-target") === target;
        btn.classList.toggle("is-active", active);
        btn.setAttribute("aria-selected", String(active));
      });

      var panels = document.querySelectorAll('[data-sb-tab-panel-group="' + groupName + '"]');
      panels.forEach(function (panel) {
        var active = panel.getAttribute("data-sb-tab-panel") === target;
        panel.hidden = !active;
      });
    });
  }

  /* Modals & Drawers */
  function openOverlay(id) {
    if (!id) return;
    var el = document.getElementById(id);
    if (!el) return;
    el.classList.add("is-open");
    el.setAttribute("aria-hidden", "false");
  }

  function resetKeyIssueModal(el) {
    if (!el || el.id !== "modal-create-key") return;
    var formView = el.querySelector("[data-sb-key-form-view]");
    var revealView = el.querySelector("[data-sb-secret-reveal]");
    var issueBtn = el.querySelector("[data-sb-issue-key-btn]");
    var doneBtn = el.querySelector("[data-sb-key-done-btn]");
    if (formView) formView.hidden = false;
    if (revealView) revealView.hidden = true;
    if (issueBtn) issueBtn.hidden = false;
    if (doneBtn) doneBtn.hidden = true;
  }

  function closeOverlay(el) {
    if (!el) return;
    el.classList.remove("is-open");
    el.setAttribute("aria-hidden", "true");
    resetKeyIssueModal(el);
  }

  function closeAllOverlays() {
    document.querySelectorAll(".sb-modal-backdrop.is-open, .sb-drawer-backdrop.is-open").forEach(closeOverlay);
  }

  function initOverlays() {
    document.addEventListener("click", function (ev) {
      var openModalBtn = ev.target.closest("[data-sb-modal-open]");
      if (openModalBtn) {
        openOverlay(openModalBtn.getAttribute("data-sb-modal-open"));
        return;
      }

      var openDrawerBtn = ev.target.closest("[data-sb-drawer-open]");
      if (openDrawerBtn) {
        openOverlay(openDrawerBtn.getAttribute("data-sb-drawer-open"));
        return;
      }

      var closeBtn = ev.target.closest("[data-sb-modal-close], [data-sb-drawer-close]");
      if (closeBtn) {
        var backdrop = closeBtn.closest(".sb-modal-backdrop, .sb-drawer-backdrop");
        closeOverlay(backdrop);
        return;
      }

      if (ev.target.classList && (ev.target.classList.contains("sb-modal-backdrop") || ev.target.classList.contains("sb-drawer-backdrop"))) {
        closeOverlay(ev.target);
      }
    });

    document.addEventListener("keydown", function (ev) {
      if (ev.key === "Escape") {
        closeAllOverlays();
      }
    });
  }

  /* Copy to Clipboard */
  function copyText(text) {
    if (navigator.clipboard && navigator.clipboard.writeText) {
      return navigator.clipboard.writeText(text).catch(function () {
        return fallbackCopy(text);
      });
    }
    return fallbackCopy(text);
  }

  function fallbackCopy(text) {
    return new Promise(function (resolve) {
      var textarea = document.createElement("textarea");
      textarea.value = text;
      textarea.setAttribute("readonly", "");
      textarea.style.position = "fixed";
      textarea.style.opacity = "0";
      document.body.appendChild(textarea);
      textarea.select();
      try {
        document.execCommand("copy");
      } catch (_) {
        /* ignore */
      }
      document.body.removeChild(textarea);
      resolve();
    });
  }

  function initCopy() {
    document.addEventListener("click", function (ev) {
      var btn = ev.target.closest("[data-sb-copy]");
      if (!btn) return;
      var text = btn.getAttribute("data-sb-copy");
      if (!text) return;

      copyText(text).then(function () {
        var labelEl = btn.querySelector("[data-sb-copy-label]");
        var original = labelEl ? labelEl.textContent : btn.textContent;
        btn.classList.add("is-copied");
        if (labelEl) {
          labelEl.textContent = "已复制";
        } else {
          btn.textContent = "已复制";
        }
        global.setTimeout(function () {
          btn.classList.remove("is-copied");
          if (labelEl) {
            labelEl.textContent = original;
          } else {
            btn.textContent = original;
          }
        }, 1500);
      });
    });
  }

  /* Unlimited Toggle Inputs (RPM / TPM 支持设为不限) */
  function initUnlimitedInputs() {
    document.addEventListener("click", function (ev) {
      var toggle = ev.target.closest("[data-sb-unlimited-toggle]");
      if (!toggle) return;
      var group = toggle.closest(".sb-input-group");
      if (!group) return;
      var input = group.querySelector("input");
      if (!input) return;

      var nextUnlimited = toggle.getAttribute("aria-pressed") !== "true";
      toggle.setAttribute("aria-pressed", String(nextUnlimited));
      group.classList.toggle("is-unlimited", nextUnlimited);

      if (nextUnlimited) {
        input.setAttribute("data-sb-prev-val", input.value);
        input.value = "";
        input.placeholder = "不限";
        input.disabled = true;
      } else {
        input.disabled = false;
        input.placeholder = "0";
        var prev = input.getAttribute("data-sb-prev-val");
        if (prev !== null) {
          input.value = prev;
        }
        input.focus();
      }
    });
  }

  /* CapacityAllocationBar Calculator (TechDesign 2.2: Σ <= 100%, conc ceil>=1, rpm/tpm floor>=1 or 不限, pct=0 未挂载 403) */
  function formatCompactNumber(num) {
    if (num >= 1000000) {
      return (num / 1000000).toFixed(num % 1000000 === 0 ? 0 : 2) + "M";
    }
    if (num >= 1000) {
      return (num / 1000).toFixed(num % 1000 === 0 ? 0 : 1) + "k";
    }
    return String(num);
  }

  function isUnlimitedAttr(val) {
    return val === null || val === undefined || val === "" || val === "unlimited";
  }

  function recalcAllocator(root) {
    var totalConc = Number(root.getAttribute("data-sb-total-conc") || 100);
    var rawRpm = root.getAttribute("data-sb-total-rpm");
    var rawTpm = root.getAttribute("data-sb-total-tpm");
    var rpmUnlimited = isUnlimitedAttr(rawRpm);
    var tpmUnlimited = isUnlimitedAttr(rawTpm);
    var totalRpm = rpmUnlimited ? null : Number(rawRpm);
    var totalTpm = tpmUnlimited ? null : Number(rawTpm);

    var rows = root.querySelectorAll("[data-sb-alloc-row]");
    var sum = 0;

    rows.forEach(function (row) {
      var input = row.querySelector("[data-sb-alloc-input]");
      var slider = row.querySelector("[data-sb-alloc-slider]");
      var rawVal = Number(input ? input.value : 0);
      var pct = isNaN(rawVal) ? 0 : Math.max(0, Math.min(100, Math.round(rawVal)));
      if (input && String(pct) !== input.value && input.value !== "") {
        input.value = String(pct);
      }
      if (slider) {
        slider.value = String(pct);
      }
      sum += pct;

      var segKey = row.getAttribute("data-sb-alloc-row");
      var seg = root.querySelector('[data-sb-alloc-seg="' + segKey + '"]');
      if (seg) {
        seg.style.width = pct + "%";
      }

      var concEl = row.querySelector("[data-sb-derived-conc]");
      var rpmEl = row.querySelector("[data-sb-derived-rpm]");
      var tpmEl = row.querySelector("[data-sb-derived-tpm]");

      if (pct === 0) {
        if (concEl) concEl.textContent = "未挂载 (403)";
        if (rpmEl) rpmEl.textContent = "—";
        if (tpmEl) tpmEl.textContent = "—";
      } else {
        var conc = Math.max(1, Math.ceil((totalConc * pct) / 100));
        if (concEl) concEl.textContent = "并发 " + conc;
        if (rpmEl) {
          rpmEl.textContent = rpmUnlimited
            ? "RPM 不限"
            : "RPM " + Math.max(1, Math.floor((totalRpm * pct) / 100));
        }
        if (tpmEl) {
          tpmEl.textContent = tpmUnlimited
            ? "TPM 不限"
            : "TPM " + formatCompactNumber(Math.max(1, Math.floor((totalTpm * pct) / 100)));
        }
      }
    });

    var overflow = sum > 100;
    root.classList.toggle("is-overflow", overflow);

    var sumEl = root.querySelector("[data-sb-alloc-sum]");
    var remainEl = root.querySelector("[data-sb-alloc-remain]");
    var alertEl = root.querySelector("[data-sb-alloc-alert]");
    var statusEl = root.querySelector("[data-sb-alloc-status]");

    if (sumEl) sumEl.textContent = sum + "% / 100%";
    if (remainEl) {
      remainEl.textContent = overflow ? "超出 " + (sum - 100) + "%" : "未分配 " + (100 - sum) + "%";
    }
    if (alertEl) {
      alertEl.hidden = !overflow;
    }
    if (statusEl) {
      statusEl.className = "sb-badge sb-badge--sm " + (overflow ? "sb-badge--danger" : sum === 100 ? "sb-badge--success" : "sb-badge--neutral");
      statusEl.textContent = overflow ? "超限 (>100%)" : sum === 100 ? "已满额分配" : "校验通过";
    }
  }

  function initCapacityAllocator() {
    var roots = document.querySelectorAll("[data-sb-alloc-root]");
    roots.forEach(function (root) {
      recalcAllocator(root);
      root.addEventListener("input", function (ev) {
        var row = ev.target.closest("[data-sb-alloc-row]");
        if (!row) return;
        var input = row.querySelector("[data-sb-alloc-input]");
        var slider = row.querySelector("[data-sb-alloc-slider]");
        if (ev.target === slider && input) {
          input.value = slider.value;
        } else if (ev.target === input && slider) {
          slider.value = input.value || "0";
        }
        recalcAllocator(root);
      });
    });

    document.addEventListener("click", function (ev) {
      var btn = ev.target.closest("[data-sb-alloc-unlimited-demo]");
      if (!btn) return;
      var root = btn.closest("[data-sb-alloc-root]");
      if (!root) return;

      var currentlyUnlimited = isUnlimitedAttr(root.getAttribute("data-sb-total-rpm")) &&
        isUnlimitedAttr(root.getAttribute("data-sb-total-tpm"));

      if (!currentlyUnlimited) {
        root.setAttribute("data-sb-prev-rpm", root.getAttribute("data-sb-total-rpm") || "1200");
        root.setAttribute("data-sb-prev-tpm", root.getAttribute("data-sb-total-tpm") || "1000000");
        root.setAttribute("data-sb-total-rpm", "unlimited");
        root.setAttribute("data-sb-total-tpm", "unlimited");
        btn.setAttribute("aria-pressed", "true");
        btn.classList.add("is-active");
        btn.textContent = "恢复有限 RPM/TPM";
      } else {
        root.setAttribute("data-sb-total-rpm", root.getAttribute("data-sb-prev-rpm") || "1200");
        root.setAttribute("data-sb-total-tpm", root.getAttribute("data-sb-prev-tpm") || "1000000");
        btn.setAttribute("aria-pressed", "false");
        btn.classList.remove("is-active");
        btn.textContent = "切换总 RPM/TPM 为不限";
      }
      recalcAllocator(root);
    });
  }

  /* ConcurrencyGauge Upstream 429 Degrade Simulator (TechDesign 2.2: factor in [0.5, 1.0], effModel=floor, effGroup=ceil) */
  function renderDegradeGauge(gauge) {
    var configured = Number(gauge.getAttribute("data-sb-configured") || 100);
    var active = Number(gauge.getAttribute("data-sb-active") || 38);
    var rawFactor = gauge.getAttribute("data-sb-factor");
    var factor = rawFactor !== null && rawFactor !== "" ? Number(rawFactor) : 1.0;
    if (isNaN(factor)) factor = 1.0;
    factor = Math.max(0.5, Math.min(1.0, Number(factor.toFixed(4))));
    gauge.setAttribute("data-sb-factor", String(factor));

    var effModelConc = Math.max(1, Math.floor(configured * factor));
    gauge.setAttribute("data-sb-available", String(effModelConc));

    var availText = gauge.querySelector("[data-sb-gauge-avail-text]");
    var ratioBadge = gauge.querySelector("[data-sb-gauge-status]");
    var factorEl = gauge.querySelector("[data-sb-gauge-factor]");
    var activeBar = gauge.querySelector("[data-sb-gauge-active-bar]");
    var availMarker = gauge.querySelector("[data-sb-gauge-avail-marker]");
    var degradedBar = gauge.querySelector("[data-sb-gauge-degraded-bar]");

    if (availText) {
      availText.textContent = active + " 占用 / " + effModelConc + " 可用（配置 " + configured + "）";
    }
    if (factorEl) {
      factorEl.textContent = "factor=" + factor.toFixed(2);
    }

    var pctRatio = Math.round(factor * 100);
    if (ratioBadge) {
      if (factor >= 1.0) {
        ratioBadge.className = "sb-badge sb-badge--success";
        ratioBadge.innerHTML = '<span class="sb-dot sb-dot--success"></span>正常 100%';
      } else if (factor <= 0.5) {
        ratioBadge.className = "sb-badge sb-badge--danger";
        ratioBadge.innerHTML = '<span class="sb-dot sb-dot--danger"></span>降容触底 50%';
      } else {
        ratioBadge.className = "sb-badge sb-badge--warning";
        ratioBadge.innerHTML = '<span class="sb-dot sb-dot--warning"></span>降容中 ' + pctRatio + "%";
      }
    }

    var activeWidthPct = Math.min(100, (active / configured) * 100);
    var availPct = (effModelConc / configured) * 100;
    var degradedPct = Math.max(0, 100 - availPct);

    if (activeBar) activeBar.style.width = activeWidthPct + "%";
    if (availMarker) availMarker.style.left = availPct + "%";
    if (degradedBar) degradedBar.style.width = degradedPct + "%";

    /* Synchronized per-group scaling per TechDesign 2.2: max(1, ceil(effModelConc * groupPct / 100)) */
    var groupRows = gauge.querySelectorAll("[data-sb-gauge-group-pct]");
    groupRows.forEach(function (g) {
      var groupPct = Number(g.getAttribute("data-sb-gauge-group-pct") || 0);
      var groupRunning = Number(g.getAttribute("data-sb-gauge-group-running") || 0);
      var baseCap = Math.max(1, Math.ceil((configured * groupPct) / 100));
      var effGroupConc = Math.max(1, Math.ceil((effModelConc * groupPct) / 100));
      var valEl = g.querySelector("[data-sb-gauge-group-val]");
      if (valEl) {
        valEl.textContent = groupRunning + " / " + effGroupConc + " (原 " + baseCap + ")";
      }
    });
  }

  function initDegradeSimulator() {
    document.querySelectorAll("[data-sb-degrade-gauge]").forEach(renderDegradeGauge);

    document.addEventListener("click", function (ev) {
      var btn = ev.target.closest("[data-sb-degrade-action]");
      if (!btn) return;
      var targetId = btn.getAttribute("data-sb-degrade-target");
      var gauge = document.getElementById(targetId);
      if (!gauge) return;

      var rawFactor = gauge.getAttribute("data-sb-factor");
      var factor = rawFactor !== null && rawFactor !== "" ? Number(rawFactor) : 1.0;
      if (isNaN(factor)) factor = 1.0;
      var action = btn.getAttribute("data-sb-degrade-action");

      if (action === "hit-429") {
        factor = Math.max(0.5, Number((factor * 0.8).toFixed(4)));
      } else if (action === "recover") {
        factor = Math.min(1.0, Number((factor + 0.1).toFixed(4)));
      } else if (action === "reset") {
        factor = 1.0;
      }

      gauge.setAttribute("data-sb-factor", String(factor));
      renderDegradeGauge(gauge);
    });
  }

  /* Grafana Panel Frame State Switcher */
  function initGrafanaStates() {
    document.addEventListener("click", function (ev) {
      var btn = ev.target.closest("[data-sb-grafana-state]");
      if (!btn) return;
      var frame = btn.closest(".sb-grafana");
      if (!frame) return;

      var state = btn.getAttribute("data-sb-grafana-state");
      frame.classList.remove("is-loaded", "is-loading", "is-error");
      frame.classList.add("is-" + state);

      var siblingBtns = btn.parentElement.querySelectorAll("[data-sb-grafana-state]");
      siblingBtns.forEach(function (b) {
        b.classList.toggle("is-active", b === btn);
      });
    });
  }

  /* Table Loading / Empty State Demo Toggle */
  function initTableStateDemo() {
    document.addEventListener("click", function (ev) {
      var btn = ev.target.closest("[data-sb-table-state]");
      if (!btn) return;
      var targetId = btn.getAttribute("data-sb-table-target");
      var wrap = document.getElementById(targetId);
      if (!wrap) return;

      var state = btn.getAttribute("data-sb-table-state");
      btn.parentElement.querySelectorAll("[data-sb-table-state]").forEach(function (b) {
        b.classList.toggle("is-active", b === btn);
      });

      var dataEl = wrap.querySelector('[data-sb-table-view="data"]');
      var skelEl = wrap.querySelector('[data-sb-table-view="skeleton"]');
      var emptyEl = wrap.querySelector('[data-sb-table-view="empty"]');
      if (dataEl) dataEl.hidden = state !== "data";
      if (skelEl) skelEl.hidden = state !== "skeleton";
      if (emptyEl) emptyEl.hidden = state !== "empty";
    });
  }

  /* 5s Live Polling Pill Demo */
  function formatClockNow() {
    var d = new Date();
    function pad(n) { return n < 10 ? "0" + n : String(n); }
    return pad(d.getHours()) + ":" + pad(d.getMinutes()) + ":" + pad(d.getSeconds());
  }

  function initLivePolling() {
    var paused = false;
    var timerId = null;

    function updateTimestamps() {
      var ts = formatClockNow();
      document.querySelectorAll("[data-sb-poll-time]").forEach(function (el) {
        el.textContent = ts;
      });
    }

    function renderPollUI() {
      document.querySelectorAll(".sb-poll-pill").forEach(function (pill) {
        pill.classList.toggle("is-paused", paused);
        var status = pill.querySelector("[data-sb-poll-status]");
        var dot = pill.querySelector(".sb-dot");
        var toggleBtn = pill.querySelector("[data-sb-poll-toggle]");
        if (status) status.textContent = paused ? "已暂停" : "5s 实时";
        if (dot) {
          dot.classList.toggle("sb-dot--success", !paused);
          dot.classList.toggle("sb-dot--pulse", !paused);
          dot.classList.toggle("sb-dot--neutral", paused);
        }
        if (toggleBtn) {
          toggleBtn.setAttribute("aria-pressed", String(paused));
          toggleBtn.setAttribute("title", paused ? "恢复 5s 轮询" : "暂停 5s 轮询");
          toggleBtn.setAttribute("aria-label", paused ? "恢复 5s 轮询" : "暂停 5s 轮询");
          toggleBtn.textContent = paused ? "▶" : "❚❚";
        }
      });
    }

    function startTimer() {
      if (timerId) global.clearInterval(timerId);
      timerId = global.setInterval(function () {
        if (!paused) updateTimestamps();
      }, 5000);
    }

    updateTimestamps();
    renderPollUI();
    startTimer();

    document.addEventListener("click", function (ev) {
      var toggleBtn = ev.target.closest("[data-sb-poll-toggle]");
      if (toggleBtn) {
        paused = !paused;
        renderPollUI();
        if (!paused) updateTimestamps();
        return;
      }
      var refreshBtn = ev.target.closest("[data-sb-poll-refresh]");
      if (refreshBtn) {
        updateTimestamps();
      }
    });
  }

  /* ADMIN_TOKEN Demo Modal & TopNav Pill Sync */
  function initAdminTokenDemo() {
    function renderAuthState() {
      var token = safeStorageGet(ADMIN_TOKEN_DEMO_KEY) || "";
      var hasToken = token.trim().length > 0;
      document.querySelectorAll("[data-sb-auth-pill]").forEach(function (pill) {
        pill.classList.toggle("is-protected", hasToken);
        var label = pill.querySelector("[data-sb-auth-label]");
        var dot = pill.querySelector(".sb-dot");
        if (label) label.textContent = hasToken ? "Token 已验证" : "内网免登";
        if (dot) {
          dot.classList.toggle("sb-dot--success", hasToken);
          dot.classList.toggle("sb-dot--neutral", !hasToken);
        }
      });
      var modal = document.getElementById("modal-admin-token");
      if (modal) {
        var input = modal.querySelector("[data-sb-admin-token-input]");
        if (input && document.activeElement !== input) {
          input.value = token;
        }
      }
    }

    renderAuthState();

    document.addEventListener("click", function (ev) {
      var saveBtn = ev.target.closest("[data-sb-admin-token-save]");
      if (saveBtn) {
        var modal = document.getElementById("modal-admin-token");
        var input = modal ? modal.querySelector("[data-sb-admin-token-input]") : null;
        var val = input ? input.value.trim() : "";
        safeStorageSet(ADMIN_TOKEN_DEMO_KEY, val);
        renderAuthState();
        if (modal) closeOverlay(modal);
        return;
      }
      var clearBtn = ev.target.closest("[data-sb-admin-token-clear]");
      if (clearBtn) {
        safeStorageSet(ADMIN_TOKEN_DEMO_KEY, "");
        var modal2 = document.getElementById("modal-admin-token");
        var input2 = modal2 ? modal2.querySelector("[data-sb-admin-token-input]") : null;
        if (input2) input2.value = "";
        renderAuthState();
        if (modal2) closeOverlay(modal2);
      }
    });
  }

  /* Records Table Client-side Demo Filter */
  function initRecordsFilter() {
    var filterBar = document.querySelector("[data-sb-records-filter]");
    if (!filterBar) return;

    function applyFilter() {
      var dispEl = filterBar.querySelector('[data-sb-filter="disposition"]');
      var reasonEl = filterBar.querySelector('[data-sb-filter="reason"]');
      var groupEl = filterBar.querySelector('[data-sb-filter="group"]');
      var modelEl = filterBar.querySelector('[data-sb-filter="model"]');
      var searchEl = filterBar.querySelector('[data-sb-filter="search"]');

      var disp = dispEl ? dispEl.value : "";
      var reason = reasonEl ? reasonEl.value : "";
      var group = groupEl ? groupEl.value : "";
      var model = modelEl ? modelEl.value : "";
      var query = searchEl ? searchEl.value.trim().toLowerCase() : "";

      var rows = document.querySelectorAll("[data-sb-record-row]");
      var visible = 0;

      rows.forEach(function (row) {
        var ok = true;
        if (disp && row.getAttribute("data-disposition") !== disp) ok = false;
        if (reason && row.getAttribute("data-reason") !== reason) ok = false;
        if (group && row.getAttribute("data-group") !== group) ok = false;
        if (model && row.getAttribute("data-model") !== model) ok = false;
        if (query && row.textContent.toLowerCase().indexOf(query) === -1) ok = false;
        row.hidden = !ok;
        if (ok) visible += 1;
      });

      document.querySelectorAll("[data-sb-records-count]").forEach(function (el) {
        el.textContent = "匹配 " + visible + " / " + rows.length + " 条";
      });

      var emptyNotice = document.querySelector("[data-sb-records-empty-filter]");
      if (emptyNotice) {
        emptyNotice.hidden = visible > 0;
      }
    }

    filterBar.addEventListener("input", applyFilter);
    filterBar.addEventListener("change", applyFilter);
    document.addEventListener("click", function (ev) {
      var resetBtn = ev.target.closest("[data-sb-records-reset]");
      if (!resetBtn) return;
      filterBar.querySelectorAll("select, input").forEach(function (el) {
        el.value = "";
      });
      applyFilter();
    });

    applyFilter();
  }

  /* One-time Plaintext API Key Issue Demo */
  function generateDemoKey() {
    var chars = "abcdef0123456789";
    var out = "sb-live-";
    for (var i = 0; i < 32; i++) {
      out += chars.charAt(Math.floor(Math.random() * chars.length));
    }
    return out;
  }

  function initKeyIssueDemo() {
    document.addEventListener("click", function (ev) {
      var btn = ev.target.closest("[data-sb-issue-key-btn]");
      if (!btn) return;
      var modal = btn.closest("#modal-create-key");
      if (!modal) return;

      var formView = modal.querySelector("[data-sb-key-form-view]");
      var revealView = modal.querySelector("[data-sb-secret-reveal]");
      var secretText = modal.querySelector("[data-sb-secret-value]");
      var copyBtn = modal.querySelector("[data-sb-secret-copy]");
      var doneBtn = modal.querySelector("[data-sb-key-done-btn]");

      var key = generateDemoKey();
      if (secretText) secretText.textContent = key;
      if (copyBtn) copyBtn.setAttribute("data-sb-copy", key);
      if (formView) formView.hidden = true;
      if (revealView) revealView.hidden = false;
      btn.hidden = true;
      if (doneBtn) doneBtn.hidden = false;
    });
  }

  function init() {
    initTheme();
    initSidebarNav();
    initTabs();
    initOverlays();
    initCopy();
    initUnlimitedInputs();
    initCapacityAllocator();
    initDegradeSimulator();
    initGrafanaStates();
    initTableStateDemo();
    initLivePolling();
    initAdminTokenDemo();
    initRecordsFilter();
    initKeyIssueDemo();
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", init);
  } else {
    init();
  }

  global.ShoebillUI = {
    setTheme: setTheme,
    toggleTheme: toggleTheme,
    activateView: activateView,
    openOverlay: openOverlay,
    closeOverlay: closeOverlay,
    recalcAllocator: recalcAllocator
  };
})(window);

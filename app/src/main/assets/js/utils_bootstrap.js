// Android-As-A-Agent Persistent Script Standard Library (`utils`)
// Exposes ergonomic human-like UI automation, active screen wake-up,
// on-demand RAII Virtual Display, zero-UI notification reception, high-level `utils.flow`,
// Termux/Root shell, proxy-aware net, and memory.

globalThis.utils = (function () {
  function parseJson(raw, fallback) {
    if (raw === null || raw === undefined || raw === "") return fallback;
    try {
      return JSON.parse(raw);
    } catch (e) {
      return fallback !== undefined ? fallback : raw;
    }
  }

  const screen = {
    wakeUp: () => parseJson(__aaa_screen_wakeUp()),
    isAwake: () => __aaa_screen_isAwake() === "true",
    sleep: () => parseJson(__aaa_screen_sleep()),
    keepAwake: (ms = 60000) => parseJson(__aaa_screen_keepAwake(Number(ms))),
    size: () => parseJson(__aaa_screen_size()),
    capture: (displayId = 0) => parseJson(__aaa_screen_capture(Number(displayId)))
  };

  const display = {
    createVirtual: (opts = {}) => parseJson(__aaa_display_createVirtual(JSON.stringify(opts))),
    destroyVirtual: (id) => parseJson(__aaa_display_destroyVirtual(Number(id))),
    list: () => parseJson(__aaa_display_list(), []),
    withVirtual: (opts, fn) => {
      if (typeof opts === "function") {
        fn = opts;
        opts = {};
      }
      const created = display.createVirtual(opts || {});
      if (!created || !created.ok || created.displayId <= 0) {
        throw new Error("Failed to create virtual display: " + JSON.stringify(created));
      }
      try {
        return fn(created.displayId, created);
      } finally {
        display.destroyVirtual(created.displayId);
      }
    }
  };

  const human = {
    tap: (x, y, opts = {}) =>
      parseJson(__aaa_human_tap(Number(x), Number(y), JSON.stringify(opts))),
    longPress: (x, y, durationMs = 650, opts = {}) =>
      parseJson(__aaa_human_longPress(Number(x), Number(y), Number(durationMs), JSON.stringify(opts))),
    swipe: (x1, y1, x2, y2, opts = {}) =>
      parseJson(__aaa_human_swipe(Number(x1), Number(y1), Number(x2), Number(y2), JSON.stringify(opts))),
    type: (text, opts = {}) =>
      parseJson(__aaa_human_type(String(text), JSON.stringify(opts))),
    key: (keycode, displayId = 0) =>
      parseJson(__aaa_human_key(Number(keycode), Number(displayId))),
    sleep: (minMs, maxMs) => {
      const lo = Number(minMs);
      const hi = maxMs !== undefined ? Number(maxMs) : lo;
      const ms = hi > lo ? Math.floor(lo + Math.random() * (hi - lo)) : lo;
      __aaa_sleep(ms);
      return ms;
    }
  };

  const ui = {
    dumpTree: (displayId = 0) => parseJson(__aaa_ui_dumpTree(Number(displayId)), []),
    find: (selector = {}, displayId = 0) =>
      parseJson(__aaa_ui_find(JSON.stringify(selector), Number(displayId)), null),
    findAll: (selector = {}, displayId = 0) =>
      parseJson(__aaa_ui_findAll(JSON.stringify(selector), Number(displayId)), []),
    waitFor: (selector = {}, timeoutMs = 8000, displayId = 0) => {
      const deadline = Date.now() + Number(timeoutMs);
      while (Date.now() < deadline) {
        const node = ui.find(selector, displayId);
        if (node) return node;
        human.sleep(220, 380);
      }
      return null;
    },
    clickNode: (node, opts = {}) => {
      if (!node || !node.bounds) throw new Error("Invalid UI node");
      const cx = Math.round((node.bounds.left + node.bounds.right) / 2);
      const cy = Math.round((node.bounds.top + node.bounds.bottom) / 2);
      const spreadX = Math.max(2, Math.min(16, Math.round((node.bounds.right - node.bounds.left) * 0.14)));
      const spreadY = Math.max(2, Math.min(16, Math.round((node.bounds.bottom - node.bounds.top) * 0.14)));
      return human.tap(cx, cy, Object.assign({ jitterX: spreadX, jitterY: spreadY }, opts));
    },
    currentApp: () => parseJson(__aaa_ui_currentApp())
  };

  const app = {
    launch: (pkg, displayId = 0) => parseJson(__aaa_app_launch(String(pkg), Number(displayId))),
    stop: (pkg) => parseJson(__aaa_app_stop(String(pkg))),
    intent: (uriOrCmd, displayId = 0) =>
      parseJson(__aaa_app_intent(String(uriOrCmd), Number(displayId))),
    isInstalled: (pkg) => __aaa_app_isInstalled(String(pkg)) === "true"
  };

  const notify = {
    list: (pkg = "", keyword = "") =>
      parseJson(__aaa_notify_list(String(pkg || ""), String(keyword || "")), [])
  };

  const shell = {
    exec: (cmd, asRoot = true) => parseJson(__aaa_shell_exec(String(cmd), Boolean(asRoot))),
    termux: (cmd) => parseJson(__aaa_shell_termux(String(cmd)))
  };

  const net = {
    fetch: (url, opts = {}) => parseJson(__aaa_net_fetch(String(url), JSON.stringify(opts))),
    proxyInfo: () => parseJson(__aaa_net_proxyInfo())
  };

  const memory = {
    get: (key) => parseJson(__aaa_memory_get(String(key)), null),
    set: (key, val) => __aaa_memory_set(String(key), JSON.stringify(val)),
    log: (msg) => __aaa_log(typeof msg === "string" ? msg : JSON.stringify(msg))
  };

  const guard = {
    confirm: (message) => __aaa_guard_confirm(String(message)) === "true",
    notify: (title, text) => __aaa_guard_notify(String(title), String(text))
  };

  const clipboard = {
    set: (text) => parseJson(__aaa_clipboard_set(String(text || ""))),
    get: () => parseJson(__aaa_clipboard_get(), { ok: false, text: "" })
  };

  // High-level reusable flow primitives to keep all App scripts concise, fast, and reliable
  const flow = {
    _normalizePkgs: (pkgOrPkgs) => {
      if (!pkgOrPkgs) return [];
      if (Array.isArray(pkgOrPkgs)) return pkgOrPkgs.map((p) => String(p || "").trim()).filter(Boolean);
      const s = String(pkgOrPkgs).trim();
      return s ? [s] : [];
    },

    _filterNodes: (all, pkgs) => {
      if (!pkgs || pkgs.length === 0) return all || [];
      return (all || []).filter((n) => !n.packageName || pkgs.includes(n.packageName));
    },

    _meaningfulCount: (nodes) => {
      let c = 0;
      for (const n of nodes || []) {
        const t = String(n.text || "").trim();
        const d = String(n.desc || "").trim();
        if (t.length >= 2 || d.length >= 2) c++;
      }
      return c;
    },

    /**
     * Adaptive Accessibility readiness polling (<10ms per poll) — replaces slow blind sleeps.
     * Returns as soon as >= minNodes meaningful text/desc nodes from target pkg(s) appear.
     */
    waitAppReady: (displayId = 0, pkgOrPkgs = "", timeoutMs = 4200, minNodes = 2) => {
      const pkgs = flow._normalizePkgs(pkgOrPkgs);
      const deadline = Date.now() + Number(timeoutMs);
      let best = [];
      while (Date.now() < deadline) {
        const all = ui.dumpTree(displayId) || [];
        const list = flow._filterNodes(all, pkgs);
        if (list.length > best.length) best = list;
        if (flow._meaningfulCount(list) >= minNodes) {
          // Short layout settle so async list items finish binding
          human.sleep(displayId > 0 ? 180 : 240);
          const settled = flow._filterNodes(ui.dumpTree(displayId) || [], pkgs);
          return settled.length >= list.length ? settled : list;
        }
        human.sleep(120);
      }
      return best;
    },

    snap: (displayId = 0, pkgOrPkgs = "", retries = 2) => {
      const pkgs = flow._normalizePkgs(pkgOrPkgs);
      for (let i = 0; i < retries; i++) {
        const all = ui.dumpTree(displayId) || [];
        const list = flow._filterNodes(all, pkgs);
        if (list.length > 0) return list;
        human.sleep(160, 260);
      }
      return [];
    },

    findNode: (nodes, matchers = []) => {
      for (const m of matchers) {
        const hit = (nodes || []).find((n) => {
          const t = String(n.text || "");
          const d = String(n.desc || "");
          const id = String(n.id || "");
          const c = String(n.className || "");
          if (m.text && t !== m.text) return false;
          if (m.textContains && !t.toLowerCase().includes(String(m.textContains).toLowerCase())) return false;
          if (m.descContains && !d.toLowerCase().includes(String(m.descContains).toLowerCase())) return false;
          if (m.idContains && !id.toLowerCase().includes(String(m.idContains).toLowerCase())) return false;
          if (m.classContains && !c.toLowerCase().includes(String(m.classContains).toLowerCase())) return false;
          if (m.clickable && !n.clickable) return false;
          if (m.editable && !n.editable) return false;
          return true;
        });
        if (hit) return hit;
      }
      return null;
    },

    collectFeed: (displayId = 0, opts = {}) => {
      const pkgs = flow._normalizePkgs(opts.uiPackages || opts.pkg || "");
      const maxScrolls = Math.max(0, Number(opts.maxScrolls !== undefined ? opts.maxScrolls : 1));
      const minLen = Number(opts.minLen !== undefined ? opts.minLen : 2);
      const maxItems = Number(opts.maxItems !== undefined ? opts.maxItems : 45);
      const width = Number(opts.width || (displayId > 0 ? 720 : screen.size().width));
      const height = Number(opts.height || (displayId > 0 ? 1600 : screen.size().height));
      const seen = {};
      const items = [];

      function harvest(preNodes) {
        const before = items.length;
        const nodes = preNodes || flow.snap(displayId, pkgs, 2);
        for (const n of nodes) {
          const raw = (n.text && String(n.text).trim()) || (n.desc && String(n.desc).trim()) || "";
          if (raw.length < minLen || seen[raw]) continue;
          seen[raw] = true;
          items.push(raw);
          if (items.length >= maxItems) break;
        }
        return items.length - before;
      }

      harvest(opts.initialNodes);
      for (let i = 0; i < maxScrolls && items.length < maxItems; i++) {
        human.swipe(
          Math.round(width * 0.50),
          Math.round(height * 0.76),
          Math.round(width * 0.49),
          Math.round(height * 0.28),
          { durationMs: displayId > 0 ? 240 : 300, displayId }
        );
        human.sleep(displayId > 0 ? 280 : 480, displayId > 0 ? 400 : 680);
        const added = harvest();
        // Early-exit when screen is non-scrollable or already at end of feed!
        if (added === 0) break;
      }
      return items;
    },

    _detectLoginWall: (items) => {
      const joined = (items || []).join(" | ").toLowerCase();
      return (
        (joined.includes("登录") && joined.includes("注册")) ||
        joined.includes("welcome to ") ||
        joined.includes("sign in") ||
        joined.includes("log in") ||
        /以.+的身份继续/.test(joined)
      );
    },

    /**
     * Standardized Read/Receive/Search workflow supporting:
     *  - action="receive" (zero-UI active notifications check, <40ms!)
     *  - action="read"    (adaptive readiness poll + fast dedup harvest, early-exit on zero delta)
     *  - action="search"  (search entry click, Accessibility text injection, IME enter + result poll)
     */
    runReadOrSearch: (cfg = {}) => {
      const t0 = Date.now();
      const pkg = String(cfg.pkg || "");
      const uiPackages = flow._normalizePkgs(cfg.uiPackages || pkg);
      const mode = String(cfg.mode || "virtual_on_demand"); // virtual_on_demand | foreground
      const action = String(cfg.action || (cfg.query ? "search" : "read")); // receive | read | search
      const query = String(cfg.query || "").trim();
      const maxScrolls = Number(cfg.maxScrolls !== undefined ? cfg.maxScrolls : 1);
      const readyTimeoutMs = Number(cfg.readyTimeoutMs || Math.max(3600, Number(cfg.waitLaunchMs || 1800) + 1800));
      const searchMatchers = cfg.searchMatchers || [
        { descContains: "search" }, { descContains: "搜索" }, { descContains: "查找" },
        { textContains: "search" }, { textContains: "搜索" },
        { idContains: "search" }, { idContains: "query" }
      ];
      const inputMatchers = cfg.inputMatchers || [
        { editable: true }, { classContains: "EditText" },
        { idContains: "search_src_text" }, { idContains: "search_edit" }, { idContains: "query" }
      ];

      // Always include zero-UI notifications for this app (instant receive!)
      const notifications = notify.list(pkg, query);
      if (action === "receive") {
        return {
          ok: true,
          pkg,
          mode: "zero_ui_notify",
          action: "receive",
          notificationCount: notifications.length,
          notifications,
          elapsedMs: Date.now() - t0
        };
      }

      if (!app.isInstalled(pkg)) {
        return { ok: false, pkg, error: "App not installed", elapsedMs: Date.now() - t0 };
      }

      function executeOnDisplay(displayId, width, height) {
        const launch = app.launch(pkg, displayId);
        let readyNodes = flow.waitAppReady(displayId, uiPackages, readyTimeoutMs, 2);
        let searchUsed = false;

        if (action === "search" && query) {
          const searchBtn = flow.findNode(readyNodes, searchMatchers);
          if (searchBtn) {
            ui.clickNode(searchBtn, { displayId });
            // Poll up to 1.4s for the search input field to appear
            let inputBox = null;
            const dl = Date.now() + 1400;
            while (Date.now() < dl) {
              human.sleep(160);
              const n2 = flow.snap(displayId, uiPackages, 1);
              inputBox = flow.findNode(n2, inputMatchers);
              if (inputBox) break;
            }
            if (inputBox) {
              ui.clickNode(inputBox, { displayId });
              human.sleep(160, 260);
            }
            human.type(query, { displayId });
            human.sleep(180, 280);
            human.key(66, displayId); // Uses Accessibility ACTION_IME_ENTER first!
            human.sleep(700, 1050);
            readyNodes = null; // re-snap search results
            searchUsed = true;
          }
        }

        const items = flow.collectFeed(displayId, {
          pkg,
          uiPackages,
          maxScrolls,
          width,
          height,
          initialNodes: readyNodes
        });
        return { launch, searchUsed, items };
      }

      if (mode === "virtual_on_demand") {
        const w = 720, h = 1600, dpi = 320;
        const vdOut = display.withVirtual({ width: w, height: h, dpi, name: "aaa_" + pkg.split(".").pop() }, (did) => {
          return executeOnDisplay(did, w, h);
        });
        if (vdOut.items && vdOut.items.length > 0) {
          return {
            ok: true,
            pkg,
            mode: "virtual_on_demand",
            action,
            query,
            searchUsed: vdOut.searchUsed,
            loginRequired: flow._detectLoginWall(vdOut.items),
            itemCount: vdOut.items.length,
            items: vdOut.items,
            notifications,
            remainingVirtualDisplays: display.list().length,
            elapsedMs: Date.now() - t0
          };
        }
        if (cfg.fallbackForeground === true) {
          if (!screen.isAwake()) { screen.wakeUp(); human.sleep(280, 420); }
          const sz = screen.size();
          const fgOut = executeOnDisplay(0, sz.width, sz.height);
          return {
            ok: fgOut.items.length > 0 || notifications.length > 0,
            pkg,
            mode: "foreground_fallback",
            action,
            query,
            searchUsed: fgOut.searchUsed,
            loginRequired: flow._detectLoginWall(fgOut.items),
            itemCount: fgOut.items.length,
            items: fgOut.items,
            notifications,
            elapsedMs: Date.now() - t0
          };
        }
        return {
          ok: notifications.length > 0,
          pkg,
          mode: "virtual_on_demand",
          action,
          query,
          itemCount: 0,
          items: [],
          notifications,
          note: "Virtual display returned 0 accessible nodes (app may use FLAG_SECURE/login wall or require foreground=true).",
          elapsedMs: Date.now() - t0
        };
      }

      // Default foreground real screen (human-like 60Hz evdev)
      if (!screen.isAwake()) {
        screen.wakeUp();
        human.sleep(280, 420);
      }
      const sz = screen.size();
      const fgOut = executeOnDisplay(0, sz.width, sz.height);
      return {
        ok: fgOut.items.length > 0 || notifications.length > 0,
        pkg,
        mode: "foreground",
        action,
        query,
        searchUsed: fgOut.searchUsed,
        loginRequired: flow._detectLoginWall(fgOut.items),
        itemCount: fgOut.items.length,
        items: fgOut.items,
        notifications,
        elapsedMs: Date.now() - t0
      };
    }
  };

  return { screen, display, human, ui, app, notify, shell, net, memory, guard, clipboard, flow };
})();

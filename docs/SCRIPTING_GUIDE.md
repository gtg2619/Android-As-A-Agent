# QuickJS Scripting & `utils.*` Reference

Android-As-A-Agent embeds `quickjs-kt` to execute reusable JavaScript experience scripts with direct access to the native `utils.*` standard library (`app/src/main/assets/js/utils_bootstrap.js`).

## Standard Library Modules

| Module | Key Methods |
|---|---|
| `utils.screen` | `wakeUp()`, `isAwake()`, `sleep()`, `keepAwake(ms)`, `size()`, `capture(displayId)` |
| `utils.display` | `createVirtual(opts)`, `destroyVirtual(id)`, `list()`, `withVirtual(opts, fn)` (RAII guaranteed cleanup) |
| `utils.human` | `tap(x, y, opts)`, `longPress(x, y, ms, opts)`, `swipe(x1, y1, x2, y2, opts)`, `type(text, opts)`, `key(keycode, displayId)`, `sleep(minMs, maxMs)` |
| `utils.ui` | `dumpTree(displayId)`, `find(selector, displayId)`, `findAll(selector, displayId)`, `waitFor(selector, timeoutMs, displayId)`, `clickNode(node, opts)`, `currentApp()` |
| `utils.app` | `launch(pkg, displayId)`, `stop(pkg)`, `intent(uriOrArgs, displayId)`, `isInstalled(pkg)` |
| `utils.notify` | `list(pkg?, keyword?)` — zero-UI `<40ms` active notification reader |
| `utils.clipboard` | `set(text)`, `get()` — thread-safe Android system clipboard access |
| `utils.shell` | `exec(cmd, asRoot)`, `termux(cmd)` |
| `utils.net` | `fetch(url, opts)` (auto-proxy aware, up to 256KB body), `proxyInfo()` |
| `utils.memory` | `get(key)`, `set(key, val)`, `log(msg)` |
| `utils.guard` | `confirm(message)`, `notify(title, text)` |
| `utils.flow` | `waitAppReady(displayId, pkgs, timeoutMs, minNodes)`, `snap(displayId, pkgs)`, `findNode(nodes, matchers)`, `collectFeed(displayId, opts)`, `runReadOrSearch(cfg)` |

## High-Level `utils.flow.runReadOrSearch`

All reusable read/receive/search app scripts can share `utils.flow.runReadOrSearch(cfg)`:

```javascript
return utils.flow.runReadOrSearch({
  pkg: "com.example.app",
  uiPackages: ["com.example.app"],       // optional array when a launcher hosts UI in another package
  mode: "virtual_on_demand",             // "virtual_on_demand" | "foreground"
  action: "read",                        // "receive" | "read" | "search"
  query: "",
  maxScrolls: 1,
  fallbackForeground: true,
  searchMatchers: [{ descContains: "Search" }, { textContains: "搜索" }]
});
```

### Efficiency Best Practices
1. **Use `action: "receive"` first** whenever checking incoming messages or emails — it queries `utils.notify.list` in `<40ms` without launching any UI.
2. **Use `utils.flow.waitAppReady`** instead of blind `utils.human.sleep(2500)` calls — Accessibility polling detects readiness in `200–800ms`.
3. **Always wrap Virtual Displays in `utils.display.withVirtual`** — both JS `finally` and Kotlin `QuickJsRuntime` owner-tagged RAII cleanup guarantee zero leaked virtual displays.
4. **Never save screenshots of `FLAG_SECURE` apps** — read UI nodes directly via Accessibility.
5. **Prefer public REST APIs (`utils.net.fetch`)** when available, falling back to `virtual_on_demand` UI only when needed.

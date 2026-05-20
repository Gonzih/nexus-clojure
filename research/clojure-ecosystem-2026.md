# Clojure/ClojureScript Ecosystem State — 2026

**Date:** 2026-05-20
**Status:** developing
**Summary:** Snapshot of Clojure/ClojureScript toolchain, build systems, REPL infrastructure, and runtime capabilities as of May 2026.

---

## Clojure (JVM)

**Current version:** 1.12.x (stable)
**Repository:** https://github.com/clojure/clojure
**Build:** Maven-based; `mvn package` produces JARs. No Leiningen required for core.

### Key 1.12 features relevant to self-modifying harnesses

- **`add-lib`** — `clojure.repl.deps/add-lib` (introduced 1.12, stabilized) allows adding Maven/git dependencies to a running JVM process without restart. This is the cornerstone of a self-extending harness: new tools can be dynamically loaded from Clojars or GitHub coordinate just by evaluating a form.
  ```clojure
  (require '[clojure.repl.deps :as deps])
  (deps/add-lib 'org.clojure/data.json {:mvn/version "2.5.0"})
  ```
- **`add-libs`** — batch variant of `add-lib`
- **`sync-deps`** — syncs the current process deps with `deps.edn`
- **Qualified method refs** (`Classname/method`) and `^[hints]` syntax — Java interop improvements

### Core concurrency primitives (relevant to harness state)

| Primitive | Use case | Key property |
|---|---|---|
| `atom` | Fast, uncoordinated single-ref mutations | CAS semantics; `swap!`, `reset!` |
| `ref` + STM | Coordinated multi-ref state (transactions) | ACI, `alter`, `commute` |
| `agent` | Async single-ref mutations | `send`, `send-off`; error handlers |
| `var` | Runtime-replaceable function bindings | `alter-var-root`, `binding` |

The harness should store all mutable state in atoms. Tool implementations live in vars — allowing `alter-var-root` to hot-swap a function without disrupting state.

---

## ClojureScript

**Current version:** 1.12.145 (released May 7, 2026)
**Repository:** https://github.com/clojure/clojurescript
**License:** EPL-1.0 (Rich Hickey / Cognitect)
**Activity:** Active — commits as recent as May 19, 2026 (6 days ago)

### What ClojureScript is

A compiler (not an interpreter) that emits JavaScript compatible with Google Closure Compiler advanced optimizations. ClojureScript code becomes JavaScript — it does not run on the JVM. This is the fundamental architectural split: Clojure runs on JVM, ClojureScript runs on any JavaScript runtime (browser, Node.js, React Native, Deno).

### Notable recent additions (2025-2026)

- **`async/await` support** (CLJS-3470, March 2026) — ClojureScript now has first-class `async/await` support, enabling clean interop with the JS async ecosystem. Critical for LLM API clients.
- Ongoing Google Closure Compiler version bumps (v20250820 in Nov 2025)
- Active maintenance of 62 branches, 86 releases

### Compilation targets

ClojureScript compiles to JavaScript and runs on:

| Target | Runtime | Use case |
|---|---|---|
| `:browser` | Browser JS engine | Web UIs, SPAs |
| `:node-script` | Node.js | CLI tools, server-side scripts |
| `:npm-module` | npm ecosystem | Libraries for JS consumers |
| `:react-native` | React Native JS | Mobile apps |
| `:chrome-extension` | Chrome/Edge | Browser extensions |
| `:graaljs` | GraalVM JS | Polyglot JVM interop |

For a self-modifying harness: `:node-script` is the right target. It gives you a long-running process with access to the file system, network, and ClojureScript's hot-reload REPL.

### REPL types in ClojureScript

| REPL type | How it works | Hot-reload |
|---|---|---|
| Browser REPL | JS eval via websocket to browser | Yes |
| Node REPL | JS eval in Node.js process | Yes |
| Figwheel/shadow-cljs REPL | Stateful dev REPL over nREPL | Yes (`:reload`, `:reload-all`) |

**`:reload` / `:reload-all` semantics:** At the ClojureScript REPL, `(require 'my.ns :reload)` re-compiles and re-executes the namespace. `(require 'my.ns :reload-all)` recursively reloads the full dependency tree. This is the CLJS equivalent of Clojure's `(require 'my.ns :reload)`.

**Shadow-cljs hot module replacement:** In dev mode, shadow-cljs watches files and pushes compiled diffs to the running process automatically — no manual reload needed. State in atoms survives HMR if properly designed.

---

## shadow-cljs — The Dominant Build Tool

**Repository:** https://github.com/thheller/shadow-cljs
**License:** EPL-1.0 (Thomas Heller)
**Status:** De facto standard for ClojureScript development as of 2026

### Why shadow-cljs won

- npm integration first-class: `package.json` for JS deps, `shadow-cljs.edn` for CLJS deps
- Targets all major runtimes (browser, Node.js, React Native, Chrome extensions)
- Fast incremental builds with reliable caching
- Built-in dev HTTP server
- Live Reload (both CLJS and CSS)
- Code splitting via `:modules`
- **Integrated nREPL server**: shadow-cljs runs an nREPL server during `watch` — any nREPL client can connect

### shadow-cljs.edn structure

```clojure
{:source-paths ["src/main"]
 :dependencies [[reagent "1.2.0"]]
 :builds {:frontend {:target :browser
                     :output-dir "public/js"
                     :modules {:main {:init-fn app.core/init}}}
          :server {:target :node-script
                   :output-to "server.js"
                   :main app.server/main}}}
```

### Requirements (as of 2026)

- Node.js (or Bun)
- Java SDK 21+ (LTS recommended)
- npm/yarn/pnpm/bun

---

## REPL Tooling Infrastructure

### nREPL

**Repository:** https://github.com/nrepl/nrepl
**Status:** Extremely stable (protocol and API rock-solid since 2010)
**License:** EPL (Chas Emerick, Bozhidar Batsov)

nREPL (network REPL) is the standard protocol for Clojure development tooling. It provides:
- A TCP server that accepts evaluation requests
- A message-based protocol (bencode wire format)
- Middleware architecture for extending behavior
- Clients: CIDER (Emacs), Calva (VS Code), vim-fireplace, Cursive (IntelliJ), rebel-readline (CLI)

**For a self-modifying harness:** nREPL middleware is the correct extension point. The harness exposes itself as an nREPL server. When an agent wants to modify a tool, it sends code to the nREPL endpoint — standard tooling, no custom protocol needed.

**ClojureScript + nREPL:** Via the [Piggieback](https://github.com/nrepl/piggieback) middleware, an nREPL server can evaluate ClojureScript. The harness can be both the server and the client.

### prepl (socket REPL)

Clojure's built-in socket REPL (available since 1.10). Lighter than nREPL, no middleware. Useful for programmatic evaluation:

```clojure
;; Start prepl
java -Dclojure.server.repl="{:port 5555 :accept clojure.core.server/io-prepl}" -jar clojure.jar

;; Connect and eval
(require '[clojure.core.server :as server])
```

prepl output is EDN — machine-readable. Good for agent-to-harness communication without the full nREPL stack.

---

## Key Libraries for Harness Construction

### HTTP / Networking

| Library | Target | Notes |
|---|---|---|
| `clj-http` (dakrone/clj-http) | JVM Clojure | Apache HttpClient wrapper; synchronous + async |
| `hato` | JVM Clojure | Java 11 HttpClient; async, streaming |
| `httpkit` | JVM Clojure | Async HTTP + WebSocket server/client |
| `cljs-http` | ClojureScript | cljs.core.async based HTTP |
| `cljs-ajax` | ClojureScript | XHR + fetch wrapper |
| JS `fetch` interop | ClojureScript | Native via `js/fetch` + async/await (CLJS 1.12.145) |

### JSON / EDN

| Library | Notes |
|---|---|
| `cheshire` | Fast JSON (Jackson-backed); JVM Clojure |
| `jsonista` | Faster than cheshire for large payloads |
| `clojure.data.json` | Standard lib, no deps |
| `cljs.reader` | EDN parsing in CLJS |
| `cognitect.transit` | Transit format (JSON+MessagePack with type extensions) |

### State management

| Primitive | Library | Notes |
|---|---|---|
| Atom | `clojure.core` | Built-in; swap!/reset! |
| Persistent queues | `clojure.core` | `clojure.lang.PersistentQueue/EMPTY` |
| Durable state | `taoensso/nippy` | Fast Clojure serialization |
| Event streams | `core.async` | CSP channels; go blocks |

---

## Ecosystem Health Assessment (May 2026)

| Dimension | Score | Notes |
|---|---|---|
| Build tooling | 9/10 | shadow-cljs is mature and actively maintained |
| REPL/interactivity | 10/10 | nREPL ecosystem is the gold standard; Calva/CIDER excellent |
| LLM/agent libs | 6/10 | Growing fast — bosquet, llx, several MCP impls — but young |
| Self-modification | 8/10 | Clojure primitives (eval, alter-var-root, add-lib) are excellent; CLJS more limited |
| Community | 7/10 | Small but highly skilled; Clojurists Together active; Clojure Survey 2024 shows stability |
| Documentation | 7/10 | clojure.org excellent; CLJS docs lag; shadow-cljs docs good |

---

## Sources

- https://github.com/clojure/clojurescript (accessed 2026-05-20)
- https://github.com/thheller/shadow-cljs (accessed 2026-05-20)
- https://github.com/clojure/clojure (accessed 2026-05-20)
- https://github.com/nrepl/nrepl (accessed 2026-05-20)
- https://clojure.org/about/state (accessed 2026-05-20)

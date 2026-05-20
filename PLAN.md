# PLAN — Self-Modifying Clojure Harness Scaffold

## Task restatement
Build a JVM Clojure project that is both an nREPL server (port 7888) and an MCP stdio server. The system exposes a tool registry (atom of `{name → {:description fn :handler fn ...}}`). Tools can rewrite the registry at runtime — including replacing other tools — without any restart. This is the computational implementation of an autopoietic agent harness.

## Approach evaluation

### Option A: Atom-only registry (flat)
- Tool handlers stored directly in atom: `{name → {:handler fn ...}}`
- `modify-tool!` → `swap!` the atom to replace the handler fn
- Pros: simple, matches the spec exactly, no Var indirection
- Cons: can't use `alter-var-root` (no Vars), but swap! on atom has CAS semantics so thread safety is fine
- **This is the approach I'm taking.**

### Option B: Var-based registry
- Each tool is a real Clojure Var; `alter-var-root` for atomic replacement
- Pros: REPL introspection (`source`, `arglists`) works natively; thesis recommends this
- Cons: more complex — need `create-ns`/`intern` to create vars dynamically; harder to scaffold cleanly
- Skip for scaffold; mentioned in DESIGN.md as the production evolution path

### Option C: Hybrid — atom for metadata, vars for implementation
- Pros: best of both worlds
- Cons: most complex; two sources of truth to keep in sync
- Skip for scaffold phase

## Files to create
- `deps.edn` — Clojure 1.12, nrepl 1.3, cheshire, core.async, http-kit
- `src/nexus/tools.clj` — tool registry atom + register-tool! + call-tool
- `src/nexus/self_modify.clj` — modify-tool!, add-tool!, inspect-tool, rollback-tool!
- `src/nexus/repl.clj` — nREPL server with governance middleware
- `src/nexus/mcp.clj` — MCP stdio JSON-RPC 2.0 handler
- `src/nexus/core.clj` — entry point, starts nREPL + MCP, registers initial tools
- `DESIGN.md` — architecture document

## Risks and unknowns
- nREPL 1.3 middleware API: `set-descriptor!` + `default-handler` — need correct var-passing convention
- `nrepl.misc/response-for` status format: string sets `#{"error" "done"}` vs keyword sets
- MCP stdio framing: newline-delimited JSON (confirmed — not Content-Length like LSP)
- `cheshire/parse-string` vs `json/parse-string` naming — use cheshire consistently
- `clojure.walk/keywordize-keys` needed to convert MCP JSON string-keyed args → keyword args for tool handlers
- `defonce` in tools.clj is critical for reload safety — state must survive `(require :reload)`

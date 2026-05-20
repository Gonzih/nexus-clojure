# DESIGN — nexus-clojure Harness Architecture

**Date:** 2026-05-20
**Status:** v0.1 — scaffold

---

## 1. Why Clojure

Three language properties make Clojure the only realistic host for a self-modifying agent harness:

### 1a. Homoiconicity — code is data

LLMs generate text. Clojure treats LLM output as **data** before it becomes code. The harness receives a fn literal as a string, parses it with `read-string` into a data structure, optionally validates it (inspect the first element, verify it's a `fn`, check arglists), then calls `eval`. At no point is the code opaque.

Compare: Python's `exec(string)` and JavaScript's `eval(string)` are string operations. The code is a black box until it runs. In Clojure, the generated code is a list — you can map over it, walk it, replace subtrees — before evaluating.

```clojure
;; LLM output arrives as a string:
"(fn [{:keys [query]}] (str \"results for: \" query))"

;; read-string turns it into a data structure you can inspect:
'(fn [{:keys [query]}] (str "results for: " query))

;; Validate: is it a fn? does the arg vector look right?
(assert (= 'fn (first form)))

;; Only now eval:
(eval form) ; → #<Fn>
```

### 1b. Vars as first-class runtime references

Every Clojure function is bound to a Var. Vars can be rebound **atomically** with `alter-var-root`:

```clojure
(alter-var-root #'my-tool/search (constantly new-fn))
```

No thread sees a partial state. Compare to JavaScript where function reassignment is not atomic and has no language-level guarantee. The harness's `modify-tool!` uses `swap!` on the tools atom, which has the same CAS (compare-and-swap) semantics.

### 1c. `add-lib` — runtime dependency acquisition (Clojure 1.12+)

```clojure
(require '[clojure.repl.deps :as deps])
(deps/add-lib 'com.algolia/algoliasearch {:mvn/version "3.0.0"})
```

A running JVM can acquire new Maven dependencies without restart. The harness can extend its own capability surface in response to agent decisions. Phase 3 of the roadmap exposes this as an `add-capability` meta-tool.

### 1d. nREPL — the killer feature

nREPL is a 15-year-old, rock-stable protocol for programmatic access to a running Clojure process. It's what makes this different from a standard agent framework: the harness IS a live coding environment. Any nREPL client can connect and inspect, modify, or extend the running system — not just the MCP interface.

---

## 2. The Self-Modification Loop

```
Step 1: Agent observes a problem
  "The search tool is slow and doesn't support date filtering"

Step 2: Agent calls reflect
  → tools/call inspect {:target "nexus.tools/tools"}
  ← Current handler source, description, version

Step 3: Agent generates an improved implementation
  → LLM produces a new fn literal as a string

Step 4: Agent calls modify_tool
  → tools/call modify_tool {:tool-name "search" :source "(fn [...] ...)"}

Step 5: Harness validates and applies
  → (eval (read-string source))      ; compile the new fn
  → (swap! tools update ...)         ; atomic replace in registry
  → (swap! modification-log conj ...) ; log for rollback

Step 6: The new tool is live immediately
  Next call to "search" uses the new implementation.
  No restart. No human in the loop.

Step 7: If the new tool fails
  → tools/call modify_tool with rollback version from modification-log
  ← Old implementation restored
```

A tool can modify any other tool in the registry, including itself (except the governance layer, which is protected).

---

## 3. Dual Interface: nREPL + MCP

The harness exposes two interfaces intentionally:

| Interface | Port | Consumer | Purpose |
|---|---|---|---|
| nREPL | 7888 | Humans (CIDER, Calva, rebel-readline) | Interactive development, debugging, live inspection |
| MCP stdio | stdin/stdout | LLM agents (Claude, GPT-4) | Tool calls from AI agents |

**Why both?**

- nREPL is for the human developer who is building and debugging the harness. Connect CIDER, run `(source nexus.tools/call-tool)`, inspect the modification-log atom, fix a bug — all without touching the MCP interface.
- MCP is for the AI agent consuming the harness. It sees a clean tool list. It calls `tools/call`. It never needs to know about nREPL.

The two interfaces share the same tool registry atom. A tool registered via MCP is immediately visible to nREPL, and vice versa.

**nREPL → MCP bridge (future):** `JohanCodinha/nrepl-mcp-server` demonstrates that you can expose an nREPL session directly as MCP tools. That's an alternative architecture — the harness's MCP layer could be just a thin bridge to the nREPL. Current implementation has both a native MCP handler and nREPL running in parallel, which gives more control over the MCP schema.

---

## 4. State Model

All mutable state lives in atoms in `nexus.tools`. **`defonce` is critical** — it ensures state survives `(require :reload)` without being reset.

```
nexus.tools/tools           — the live tool registry
nexus.tools/modification-log — append-only version history

nexus.repl/server-ref       — the nREPL server handle (for stop-server!)
```

**What survives a namespace reload:**
- Both atoms (because `defonce`)
- nREPL server (separate JVM threads, not tied to namespace lifecycle)
- Any tools added or modified at runtime

**What does NOT survive a process restart:**
- All atom state (tools, modification-log)
- Any `add-lib` additions (classpath is ephemeral)

Phase 3 adds persistence: tool source strings are written to disk and `deps.edn` is updated alongside `add-lib` calls, so restarts can replay the modification log.

**Reload-safe pattern:**
```clojure
(defonce tools (atom {}))   ; ✅ survives (require :reload)
(def tools (atom {}))       ; ❌ resets on reload — state lost
```

---

## 5. Safety Constraints

### What can be modified at runtime
- Any tool in the registry (`modify_tool`)
- The tool's handler fn (the logic)
- The tool's description (via re-registration)

### What is fixed (invariants)
- The tool registry atom itself — it always exists, always accessible
- The modification-log atom — never cleared (append-only)
- The governance middleware in `nexus.repl` — cannot be overwritten via the MCP or nREPL interfaces (it's in the eval chain, not the tool registry)

### Governance middleware blocks
- `System/exit` — process termination
- `Runtime/halt` — hard JVM halt
- `remove-ns` — namespace destruction

The governance middleware sits above the eval handler in the nREPL chain. An agent that sends `(remove-ns 'nexus.repl)` via nREPL will have it rejected before eval.

### The `modify_tool` tool itself

`modify_tool` cannot protect itself from being replaced — it's in the tool registry like any other tool. However:
1. Replacing `modify_tool` with a broken implementation leaves `rollback-tool!` available via `eval_form`
2. The underlying `nexus.self-modify/modify-tool!` fn is always accessible via nREPL
3. Future Phase 2 work: protect core meta-tools by marking them immutable in the registry schema

### Evolution toward SCI sandboxing

The current `eval` is unsandboxed — a tool source string can execute arbitrary JVM code. The research (`research/clojure-self-modification.md`) identifies SCI (Small Clojure Interpreter) as the production path: all LLM-generated tool code runs in a sandboxed SCI context with configurable namespace access. Native `eval` is reserved for harness-internal, trusted operations.

```clojure
;; Phase 2: LLM-generated code runs in SCI sandbox
(sci/eval-string sandboxed-ctx new-source)

;; Harness-internal modifications continue to use native eval
(eval trusted-form)
```

---

## 6. Comparison to cc-agent / TypeScript Harnesses

The existing nexus cc-agent runs on TypeScript/Node.js. This harness is not a replacement — it's an experiment in a different substrate with different properties.

| Capability | cc-agent (TypeScript) | nexus-clojure (Clojure JVM) |
|---|---|---|
| Replace tool at runtime | ✅ (reassign variable) | ✅ (`swap!` on atom, CAS semantics) |
| Atomic replacement (thread-safe) | ❌ no language guarantee | ✅ |
| Inspect code before executing | ❌ (eval a string) | ✅ (data structure inspection) |
| Add dependencies at runtime | ⚠️ (dynamic import, limited) | ✅ (`add-lib`, full Maven) |
| REPL introspection | ❌ | ✅ (`source`, `arglists`, `meta`) |
| Tool modifies tool loop | ❌ | ✅ (this project) |
| Restart required for tool change | ✅ | ❌ |
| MCP server | ✅ (cc-agent exposes MCP) | ✅ |

**What this adds to the nexus ecosystem:**

1. **Runtime self-modification** — the loop where tools rewrite tools is closed. This is not possible in cc-agent without a process restart.

2. **Lisp homoiconicity** — LLM-generated code is data. The harness can validate the data structure before evaluating it. This is the basis for a governed, auditable self-modification system.

3. **JVM ecosystem** — the full Maven dependency graph is available at runtime. A tool can pull in a Lucene index, a JDBC driver, a matrix library — without restart.

4. **nREPL** — the gold standard for live system introspection. cc-agent does not expose a REPL interface. nexus-clojure is a REPL server first.

The two harnesses are complementary: cc-agent handles the LLM orchestration layer (multi-agent, session management, streaming); nexus-clojure handles the tool substrate (live modification, dependency acquisition, REPL introspection).

---

## 7. Roadmap

```
Phase 1 (this PR): Foundation
  ✅ Tool registry (atom)
  ✅ modify-tool!, add-tool!, inspect-tool, rollback-tool!
  ✅ nREPL server on :7888 with governance middleware
  ✅ MCP stdio JSON-RPC 2.0 server
  ✅ Initial tools: list_tools, modify_tool, inspect, eval_form, reload_ns

Phase 2: Safety + Versioning
  [ ] SCI sandboxing for LLM-generated tool code
  [ ] Contract tests run automatically after modify-tool!
  [ ] Mark core meta-tools as immutable in registry schema
  [ ] Formal input schemas (malli) for each tool

Phase 3: Extensibility
  [ ] add-capability meta-tool (add-lib + register ns tools)
  [ ] Persistence: write tool sources to disk, update deps.edn
  [ ] tools.namespace/refresh for disk-based reload

Phase 4: Observation
  [ ] Telemetry atom (call counts, latencies, error rates)
  [ ] Usage pattern analysis
  [ ] Automatic composite tool suggestion
```

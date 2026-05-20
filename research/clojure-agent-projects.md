# Clojure/ClojureScript Agent & Harness Projects — 2026

**Date:** 2026-05-20
**Status:** developing
**Summary:** Inventory of existing Clojure-based agent runtimes, LLM tooling, REPL harnesses, and MCP implementations as of May 2026.

---

## LLM / Agent Runtimes

### outskirtslabs/llx ★14 (updated 2 days ago)
**URL:** https://github.com/outskirtslabs/llx
**Status:** Experimental (most actively maintained)
**License:** EUPL-1.2
**Target:** JVM Clojure + ClojureScript + ClojureDart (unified)

The most architecturally interesting agent runtime in the Clojure ecosystem. Written with cross-platform portability as a first principle.

**`ol.llx.ai`** — Unified LLM API layer:
- Supports: OpenAI Completions, OpenAI Responses, Anthropic Messages, Google Generative AI
- No vendor SDK dependencies (no Java wrappers) — pure HTTP
- Handles: streaming, tool calls, reasoning traces, provider-specific quirks
- Entrypoints: `ol.llx.ai/complete`, `ol.llx.ai/stream`

**`ol.llx.agent`** — Multi-turn agent loop:
- Tools run **concurrently** and can be aborted mid-execution
- **Steering queue**: can interrupt an active run, skip pending tools, re-prompt
- **Follow-up queue**: defers messages until current turn finishes
- Event subscriptions: structured events for turn/message/tool lifecycle
- **State snapshotting and rehydration** — agent state can be serialized and restored
- Custom message roles for app-specific history (filtered before LLM submission)

```clojure
(def read-tool
  {:name         "read_file"
   :description  "Read the contents of a file at the given path."
   :input-schema [:map [:path :string]]
   :execute      (fn [_id {:keys [path]} _abort _on-update]
                   {:content [{:type :text :text (slurp path)}]})})

(def a (agent/create-agent {:model (ai/get-model :anthropic "claude-sonnet-4-6")
                            :system-prompt "You are a helpful assistant."
                            :tools [read-tool]}))
```

**Why it matters for harness design:** llx's tool schema format (`:name`, `:description`, `:input-schema`, `:execute`) is the cleanest tool-definition API in the Clojure ecosystem. The `:input-schema` uses malli/spec-style maps. The `:execute` fn receives `[id args abort on-update]` — the `abort` channel and `on-update` callback are first-class.

The self-modifying harness should adopt llx's tool schema as its tool registration format, then add the ability to redefine `(:execute tool)` at runtime.

---

### zmedelis/bosquet ★371
**URL:** https://github.com/zmedelis/bosquet
**Status:** Stable, widely used (highest-starred Clojure LLM lib)
**Target:** JVM Clojure

**What it provides:**
- LLM service management (OpenAI, Anthropic, Ollama, etc.)
- Prompt templating via Selmer (Jinja2-like)
- **Pathom graph processing** for prompt chaining — one LLM call's output feeds into the next prompt via a datalog-style dependency graph
- Agent and tools definition
- Memory management
- Response caching

**Tool definition in bosquet:**
```clojure
;; Tools are annotated Clojure functions with metadata
(defn calculator
  "Performs arithmetic"
  {:tool/params {:x {:type :number} :y {:type :number}}}
  [{:keys [x y op]}]
  (case op "add" (+ x y) "mul" (* x y)))
```

**What's interesting:** The Pathom graph approach to prompt composition is genuinely novel — it's not a pipeline, it's a declarative dependency graph. You declare what data each prompt needs, and Pathom resolves the execution order. This maps to the harness problem: if tool invocations have data dependencies, Pathom can automatically parallelize independent tools.

**What's missing for a self-modifying harness:** bosquet doesn't expose its own internals as tools. You can't use bosquet to modify bosquet.

---

### tobiasosborne/polyceph ★3
**URL:** https://github.com/tobiasosborne/polyceph
**Status:** Early prototype
**Description:** Multi-headed intelligence — Clojure agent system with dynamic tools and LLM delegation, tagged `slime-mold`. The slime-mold tag suggests emergent, decentralized agent behavior. Low stars but conceptually aligned.

---

### outskirtslabs/llx clj-llm / allmonty/study-llm
Lower-signal; primarily wrappers or study projects.

---

## Scripting Runtime: Babashka

**URL:** https://github.com/babashka/babashka
**Status:** Stable, production-used
**Stars:** 4,600+ (top Clojure tool by stars)

Babashka is a native Clojure interpreter (via GraalVM native image + SCI — Small Clojure Interpreter). Key properties:

- **Fast startup**: ~10ms vs ~2-5s for JVM Clojure
- **No JVM**: self-contained binary; ships like a Go binary
- **SCI-based**: interprets Clojure at runtime (no compilation to JVM bytecode)
- **Batteries included**: tools.cli, cheshire, httpkit, babashka.process, fs, etc.
- **nREPL server**: `bb nrepl-server` starts an nREPL server — Babashka scripts are REPL-accessible
- **Pods**: external processes that expose themselves as Clojure namespaces

**Pods architecture** is directly relevant to harness design:
```clojure
(require '[babashka.pods :as pods])
(pods/load-pod 'org.babashka/postgresql "0.1.0")
(require '[pod.babashka.postgresql :as pg])
```
A pod is a subprocess that speaks a binary protocol. The harness can manage pods as hot-swappable tool processes — `load-pod` / `unload-pod` at runtime.

**Limitations for self-modifying harness:**
- SCI doesn't support `deftype`, `definterface`, unboxed math
- Cannot add arbitrary Java classes at runtime (key SCI limitation)
- No `alter-var-root` (SCI has its own var semantics)
- `add-lib` not available in Babashka (GraalVM native image constraint)

**Where Babashka fits:** As the **execution substrate for tool scripts** rather than the harness core. The harness core needs full JVM Clojure (for `eval`, `alter-var-root`, `add-lib`). Tool implementations can be Babashka scripts that the harness invokes as pods or subprocesses.

---

## MCP (Model Context Protocol) Implementations

MCP is the standard protocol for exposing tools and resources to LLM agents. The Clojure ecosystem has developed multiple MCP implementations as of 2026:

| Repo | Stars | Language | Notes |
|---|---|---|---|
| theronic/modex | 114 | Clojure | Library to augment AI models with Tools, Resources & Prompts; JSON-RPC via stdio |
| unravel-team/mcp-clojure-sdk | 61 | Clojure | SDK to create MCP servers (and eventually clients) |
| hugoduncan/mcp-clj | 57 | Clojure | MCP server; by Hugo Duncan (Pallet, nREPL contributor) |
| BetterThanTomorrow/calva-backseat-driver | 57 | Clojure | VS Code AI agent tools for Copilot; also MCP server |
| metosin/mcp-toolkit | 37 | Clojure | MCP client + server; supports Clojure AND ClojureScript |
| JohanCodinha/nrepl-mcp-server | 35 | TypeScript | nREPL → MCP bridge; enables Claude to eval Clojure via nREPL |
| plumce/plumcp | 31 | Clojure | Clojure/ClojureScript library for MCP; tagged "context-engineering" |
| bmorphism/babashka-mcp-server | 18 | JavaScript | MCP server wrapping Babashka |
| ctford/mcp-nrepl | 5 | Clojure | MCP server giving AI easy access to a Clojure nREPL |

**Critical insight:** `nrepl-mcp-server` (35★, TypeScript) and `ctford/mcp-nrepl` (5★, Clojure) both solve the same problem: expose an nREPL server as MCP tools. This means an AI agent using the MCP protocol can evaluate arbitrary Clojure code by calling the `eval` tool on an nREPL server. The self-modifying harness already exists in primitive form.

**`metosin/mcp-toolkit`** is noteworthy for supporting both Clojure and ClojureScript — works in the browser or on Node.js.

---

### nrepl-mcp-server: The Implicit Self-Modifier

```
JohanCodinha/nrepl-mcp-server
→ Enables interaction with a running Clojure nREPL instance
→ Tools: evaluate Clojure code, namespace inspection, etc.
```

This is the missing link. Connect an LLM agent (Claude, GPT-4) to an nREPL MCP server, and the agent can:
1. Inspect any namespace (`(ns-publics 'my.tools)`)
2. Evaluate new function definitions (`(defn new-tool [...] ...)`)
3. Replace existing tool implementations (`(alter-var-root #'my.tools/search ...)`)
4. Load new namespaces from disk (`(load-file "new_tool.clj")`)
5. Add new dependencies (`(deps/add-lib 'some/lib ...)`)

The harness isn't doing anything magic — it's just a Clojure process with a REPL endpoint. The self-modification capability comes from the language primitives.

---

## Awesome Clojure LLM Resources

**iwillig/awesome-clojure-llm** (★18) — curated list:
- Bosquet: prompt engineering
- llx: unified runtime
- Polyceph: multi-agent
- Various model wrappers (openai-clojure, etc.)

---

## Summary: What Exists vs. What's Missing

| Capability | Exists? | Best option |
|---|---|---|
| LLM API calls | ✅ | llx (cross-platform), bosquet (JVM) |
| Multi-turn agent loop | ✅ | llx (best design) |
| Tool definition | ✅ | llx schema, bosquet metadata |
| MCP server | ✅ | modex, mcp-clojure-sdk |
| nREPL → MCP bridge | ✅ | nrepl-mcp-server, mcp-nrepl |
| Self-inspection | ✅ | nREPL + `ns-publics`, `source-fn` |
| Runtime code replacement | ⚠️ | Primitives exist (eval, alter-var-root); no harness wraps them |
| Runtime dep addition | ⚠️ | `add-lib` exists in Clojure 1.12; no harness wraps it as a tool |
| Tool-calls-modify-tools loop | ❌ | **This is the gap.** No existing project exposes self-modification as a first-class tool |

The gap is the harness that closes the loop: a harness where the tools themselves can rewrite the harness's tool registry.

---

## Sources

- GitHub search: `clojure llm agent` (sorted by stars, 2026-05-20)
- GitHub search: `clojure mcp server` (2026-05-20)
- https://github.com/outskirtslabs/llx (accessed 2026-05-20)
- https://github.com/zmedelis/bosquet (accessed 2026-05-20)
- https://github.com/babashka/babashka (accessed 2026-05-20)

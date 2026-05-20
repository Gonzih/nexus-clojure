# Thesis: A Self-Modifying Agent Harness in Clojure

**Date:** 2026-05-20
**Status:** thesis
**Summary:** Architectural design for a Clojure-based agent harness where the tools themselves can rewrite the harness's tool registry at runtime — the closest practical implementation of an autopoietic software system.

---

## The Core Claim

Most agent harnesses treat tools as static configuration. The harness calls tools; tools do not touch the harness. This is an architectural choice, not a technical constraint.

Clojure's runtime gives us everything needed to invert this: **tools can modify the harness that runs them**. A tool can rewrite another tool, register a new tool, add a new dependency, or restructure the agent's memory — all at runtime, without restart, via language primitives that have been stable since Clojure 1.0.

The result is a system with autopoietic properties: it maintains and rebuilds its own organization as part of its operation. This is not a metaphor. The mechanism is `eval`, `alter-var-root`, `require :reload`, and `add-lib`.

---

## Why Clojure Specifically

Three properties make Clojure uniquely suited to this:

### 1. Homoiconicity (code is data)

LLMs generate text. A Clojure harness treats LLM output as **data** before it's code. The harness can inspect, validate, transform, and audit the generated form before calling `eval`. In Python or JavaScript, generated code is opaque text — you exec a string and hope. In Clojure, you eval a data structure that you can inspect with all the same tools you use on any other data.

```clojure
;; This is a list you can inspect
'(defn search-tool [{:keys [query]}]
   (http/get (str "https://api.com?q=" query)))

;; You can verify it before eval
(assert (= 'defn (first form)))
(assert (= 'search-tool (second form)))
(assert (vector? (third form)))
```

No string parsing. No regex. Pure data structure manipulation.

### 2. Vars as first-class, runtime-replaceable references

In Clojure, every function is bound to a Var. Vars can be rebound atomically:

```clojure
(alter-var-root #'my.tools/search (constantly new-fn))
```

This works while the system is running under concurrent load. The old function is replaced atomically — no thread sees a partial state. Java doesn't have this. Python doesn't have this. JavaScript doesn't have this (you can reassign a variable, but there's no atomic swap at the language level).

### 3. `add-lib` — runtime dependency acquisition

Since Clojure 1.12, you can add Maven/git dependencies to a running process:

```clojure
(clojure.repl.deps/add-lib 'com.algolia/algoliasearch {:mvn/version "3.0.0"})
```

No restart. No build step. The harness can grow its capabilities in response to agent decisions — "I need a vector database connector for this task" → `add-lib` → connector is available in the same JVM process.

---

## Contrast: What TypeScript/Node.js Harnesses Can't Do

The current generation of agent harnesses (LangChain, LlamaIndex, nexus's cc-agent) are built on TypeScript/Node.js. Their tool modification story:

| Operation | TypeScript | Clojure |
|---|---|---|
| Replace a function at runtime | ✅ (reassign variable) | ✅ (`alter-var-root`) |
| Atomic replacement (thread-safe) | ❌ (no language guarantee) | ✅ (CAS semantics) |
| Inspect code before executing | ❌ (string eval) | ✅ (data structure inspection) |
| Add dependencies at runtime | ⚠️ (dynamic import, limited) | ✅ (`add-lib`, full Maven/git) |
| REPL introspection (source, arglists) | ❌ | ✅ (`source`, `arglists`, `meta`) |
| Transaction-safe state update | ❌ (manual mutex) | ✅ (STM, atoms) |
| Macro-based registration side effects | ❌ | ✅ |

The TypeScript harness requires a restart to change tool behavior. The Clojure harness changes while running. For an agent that's modifying itself based on its own output, restarts are catastrophic — they lose in-memory state, break context, interrupt ongoing work.

---

## The Nexus Connection

nexus-research frames agent identity as **maintained invariants** under transformation. The geometry: a system's identity is not its current state but the relational properties it preserves across all lawful transformations.

A self-modifying harness is the computational instantiation of this:

- **The invariant:** The harness always has a working `search`, `read`, `write`, `reflect`, and `modify` tool. The implementations change; the interface is stable.
- **The transformations:** LLM-generated patches, dependency additions, architecture changes.
- **Lawful vs. destructive:** The middleware layer defines what's lawful. A patch that removes the `reflect` tool (the harness's ability to observe itself) is destructive — it breaks the invariant. The governance layer rejects it.
- **Boundary integrity:** The `safe-eval` layer is the cell membrane — it determines what gets in.

The nREPL middleware is the governance layer. It sits between the LLM's generated code and the runtime:

```
LLM output (form) → governance middleware → eval → live code
```

The harness can inspect its own modification before applying it. An agent that tries to remove its own governance layer is caught by the governance layer.

---

## Architecture

### Core Components

```
┌─────────────────────────────────────────────────────────────┐
│                     Harness Process (JVM)                    │
│                                                              │
│  ┌─────────────────────────────────────────────────────┐    │
│  │                  nREPL Server (:7888)                │    │
│  │                                                      │    │
│  │  [Governance Middleware]                             │    │
│  │    → validates incoming forms                        │    │
│  │    → logs all eval calls                             │    │
│  │    → enforces interface invariants                   │    │
│  │                                                      │    │
│  │  [Eval Handler]                                      │    │
│  │    → clojure.core/eval on validated forms            │    │
│  └─────────────────────────────────────────────────────┘    │
│                            │                                  │
│  ┌─────────────────────────▼───────────────────────────┐    │
│  │                    Tool Registry                     │    │
│  │  (atom: {name → {:fn var :schema map :version int}}) │    │
│  │                                                      │    │
│  │  Tool Namespaces (live Clojure namespaces):          │    │
│  │    harness.tools.search/search-tool                  │    │
│  │    harness.tools.read/read-tool                      │    │
│  │    harness.tools.write/write-tool                    │    │
│  │    harness.tools.reflect/reflect-tool  ← meta-tools  │    │
│  │    harness.tools.modify/modify-tool   ← meta-tools   │    │
│  └─────────────────────────────────────────────────────┘    │
│                            │                                  │
│  ┌─────────────────────────▼───────────────────────────┐    │
│  │                    State Atoms                       │    │
│  │  *harness-state*  — agent memory, context            │    │
│  │  *modification-log* — version history of tools       │    │
│  │  *tool-graph*     — dependency graph of tools        │    │
│  └─────────────────────────────────────────────────────┘    │
│                                                              │
│  ┌─────────────────────────────────────────────────────┐    │
│  │               MCP Server (stdio / HTTP)              │    │
│  │  Exposes: all tools in registry as MCP tool calls    │    │
│  │  Consumed by: Claude, GPT-4, or any MCP client       │    │
│  └─────────────────────────────────────────────────────┘    │
└─────────────────────────────────────────────────────────────┘
```

### The Meta-Tools

The harness has two categories of tools:

**Operational tools** (what the agent does):
- `search` — web search
- `read-file` — file system read
- `write-file` — file system write
- `http-get` — HTTP requests
- `run-shell` — subprocess execution

**Meta-tools** (how the agent modifies itself):

**`reflect`** — inspect the harness's own state:
```clojure
(deftool reflect
  "Inspect any tool's current implementation, arglists, and version history"
  [{:keys [tool-name]}]
  {:source (with-out-str (clojure.repl/source (resolve (symbol tool-name))))
   :arglists (:arglists (meta (resolve (symbol tool-name))))
   :version (get-in @*tool-registry* [tool-name :version])
   :history (filter #(= tool-name (:tool %)) @*modification-log*)})
```

**`modify`** — replace a tool implementation:
```clojure
(deftool modify
  "Replace a tool's implementation with a new Clojure fn form"
  [{:keys [tool-name new-impl-form reason]}]
  (let [form (read-string new-impl-form)
        _ (validate-tool-form! form)
        new-fn (eval (list 'fn (nth form 2) (nth form 3)))]
    (alter-var-root (resolve (symbol tool-name)) (constantly new-fn))
    (swap! *tool-registry* update tool-name #(-> % (assoc :version (inc (:version %))) (assoc :fn new-fn)))
    (swap! *modification-log* conj {:tool tool-name :form form :reason reason :ts (System/currentTimeMillis)})
    {:status :ok :version (get-in @*tool-registry* [tool-name :version])}))
```

**`add-capability`** — add a new library and register new tools from it:
```clojure
(deftool add-capability
  "Add a Maven dependency and load a new tool namespace from it"
  [{:keys [lib version namespace]}]
  (clojure.repl.deps/add-lib (symbol lib) {:mvn/version version})
  (require (symbol namespace) :reload)
  (register-namespace-tools! (symbol namespace))
  {:status :ok :loaded namespace})
```

**`rollback`** — revert a tool to a previous version:
```clojure
(deftool rollback
  "Revert a tool to a previous version from modification history"
  [{:keys [tool-name version]}]
  (let [history @*modification-log*
        target (first (filter #(and (= tool-name (:tool %)) (= version (:version %))) history))]
    (eval (:form target))
    {:status :ok :reverted-to version}))
```

---

### Governance Middleware

The nREPL middleware that validates all modifications:

```clojure
(defn governance-middleware [handler]
  (fn [{:keys [op code session] :as msg}]
    (if (= op "eval")
      (let [form (try (read-string code) (catch Exception _ nil))]
        (cond
          ;; Allow: read-only ops (source, ns-publics, etc.)
          (read-only-form? form) (handler msg)

          ;; Allow: validated tool modifications
          (and (tool-modification? form) (valid-tool-form? form))
          (do (log-modification! form session)
              (handler msg))

          ;; Reject: attempts to modify the governance layer itself
          (modifies-governance? form)
          {:status :error
           :error "Governance layer is immutable — invariant violation"}

          ;; Reject: dangerous operations
          (dangerous-form? form)
          {:status :error
           :error (str "Disallowed operation: " (first form))}

          ;; Default: allow with logging
          :else
          (do (log-eval! form session)
              (handler msg))))
      (handler msg))))
```

### State Architecture

All harness state lives in atoms — no global mutable state, no singletons:

```clojure
;; Core state atoms
(defonce *harness-state*
  (atom {:started-at (System/currentTimeMillis)
         :session-count 0
         :agent-memory {}}))

(defonce *tool-registry*
  (atom {})) ; {tool-name → {:fn var :schema map :version int :source str}}

(defonce *modification-log*
  (atom [])) ; [{:tool str :form form :reason str :ts long :version int}]

(defonce *dependency-graph*
  (atom {})) ; {tool-name → #{dependent-tool-names}}
```

`defonce` ensures state survives namespace reloads — critical for hot-reload to work correctly.

---

## Autopoiesis in Software Terms

Maturana and Varela defined autopoiesis as: a system that continuously produces the components that constitute it, such that the system maintains its own organization.

Mapping to the harness:

| Autopoietic property | Harness implementation |
|---|---|
| Self-production | `modify` tool rewrites other tools |
| Organizational closure | Tool registry interface is stable; implementations change |
| Structural coupling | Agent's experience modifies tool implementations |
| Homeostasis | `rollback` tool reverts failed modifications |
| Boundary maintenance | Governance middleware controls what enters |
| Metabolism | `add-capability` acquires new resources |

The key difference from most self-modifying systems: **the boundary is not static**. The harness can add new capabilities (new tools, new libraries) but the meta-tools (reflect, modify, rollback, add-capability) are in the immutable governance layer. You can change what the harness does — you cannot change how it changes itself.

This maps directly to Nexus's framing: agent identity as maintained invariant. The meta-tools are the invariant. The operational tools are the variable implementation.

---

## What This Enables That Existing Harnesses Cannot Do

### 1. Tool improvement as a first-class operation

```
Agent encounters slow search → calls reflect(search) → sees implementation →
generates faster implementation → calls modify(search, new-impl) →
search is now faster → agent continues with improved tooling
```

No restart. No human in the loop. The agent improves its own tools.

### 2. Task-specific tool specialization

```
Agent working on a finance research task →
adds financial data library via add-capability →
registers specialized Bloomberg/Yahoo Finance tool →
uses specialized tool for the duration of the task →
(optional) removes specialization when done
```

The harness adapts its capabilities to the task rather than being a static set of generalist tools.

### 3. Tool composition discovery

```
Agent discovers that search + summarize is used together 100% of the time →
creates search-and-summarize composite tool →
future calls are more efficient (one LLM call, not two)
```

The agent observes its own usage patterns and optimizes them.

### 4. Failure recovery

```
read-file tool fails with encoding error →
agent reflects on implementation →
generates fix (add :encoding "UTF-8" parameter) →
modifies tool →
retries original task →
succeeds
```

The agent fixes its own tools in response to errors.

---

## Implementation Roadmap

### Phase 1: Foundation
- [ ] Clojure project with deps.edn (Clojure 1.12+, Java 21+)
- [ ] nREPL server with basic governance middleware
- [ ] State atoms with `defonce` for reload safety
- [ ] Tool registry with `deftool` macro
- [ ] Basic operational tools (search, read, write, http-get)
- [ ] `reflect` meta-tool

### Phase 2: Self-modification
- [ ] `modify` meta-tool with `alter-var-root`
- [ ] Form validation (allowlist + SCI sandboxing)
- [ ] Modification log with version history
- [ ] `rollback` meta-tool

### Phase 3: Extensibility
- [ ] `add-capability` meta-tool with `add-lib`
- [ ] Namespace-based tool packaging
- [ ] Dependency graph tracking
- [ ] Persistence to disk (spit/slurp + require :reload)

### Phase 4: MCP exposure
- [ ] MCP server (use `metosin/mcp-toolkit` or `theronic/modex`)
- [ ] All tools in registry exposed as MCP tools
- [ ] Claude/GPT-4 connects via MCP

### Phase 5: Observation
- [ ] Telemetry atom (tool call counts, latencies, error rates)
- [ ] Usage pattern analysis (which tools co-occur)
- [ ] Automatic composite tool suggestion

---

## Technology Stack

| Component | Choice | Rationale |
|---|---|---|
| Runtime | JVM Clojure 1.12+ | `add-lib`, stable eval |
| Build | deps.edn | Standard; no Leiningen needed |
| HTTP client | hato | Java 11 HttpClient; async |
| JSON | jsonista | Fastest Clojure JSON |
| nREPL | nrepl 1.3+ | Standard protocol |
| Sandboxed eval | SCI | For LLM-generated tool code |
| Namespace reload | tools.namespace | Smart dependency graph reload |
| MCP | metosin/mcp-toolkit | Clojure + ClojureScript |
| Async | core.async | CSP channels for tool concurrency |
| Testing | kaocha | Modern, flexible test runner |

---

## Risks

| Risk | Mitigation |
|---|---|
| LLM generates malicious code | SCI sandboxing for all LLM eval; governance middleware |
| Modification breaks tool interface | Contract tests run automatically after modify |
| State corruption after bad reload | `defonce` + modification-log + rollback |
| Dependency conflicts via add-lib | Version pinning; conflict detection before add |
| Governance layer self-modification | Meta-tools are in protected namespace; immutable at governance layer |

---

## The Differentiating Insight

Most agent harnesses ask: "what tools can the agent call?"

This harness asks: "what tools can the agent *become*?"

The agent is not separate from its tools — it IS its tools. The agent's operational capabilities are its identity. When the agent improves a tool, it improves itself. When it adds a capability, it expands itself. The harness is not the agent's environment; it is the agent's body.

Clojure's runtime makes this literal. Not metaphorical.

---

## Sources

- `research/clojure-ecosystem-2026.md` — ecosystem state
- `research/clojure-agent-projects.md` — existing projects
- `research/clojure-self-modification.md` — primitives
- gonzih/nexus-research: invariant topology, agent identity
- Maturana & Varela, *Autopoiesis and Cognition* (1980)
- Rich Hickey, *The Value of Values* (2012 talk)
- Rich Hickey, *Are We There Yet?* (2009 talk)

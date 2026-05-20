# Refinement: nexus-clojure Gap Analysis vs SOTA Harnesses

**Date:** 2026-05-20
**Based on:** Hyperagents (Meta AI, arXiv:2603.19461), Universal Loop Pattern synthesis,
              adversarial-agentic-systems-2026-04.md, DESIGN.md

---

## 1. What nexus-clojure Has Today (Baseline)

| Capability | Status | Location |
|---|---|---|
| Tool registry (atom) | ✅ | `nexus.tools/tools` |
| Hot-swap via eval (`modify_tool`) | ✅ | `nexus.self-modify/modify-tool!` |
| Modification log with versioning | ✅ | `nexus.tools/modification-log` |
| `rollback-tool!` function | ✅ | `nexus.self-modify/rollback-tool!` |
| nREPL with governance middleware | ✅ | `nexus.repl` |
| MCP stdio JSON-RPC 2.0 | ✅ | `nexus.mcp` |
| Built-in MCP tools | ✅ 5 tools | `nexus.core` |
| Session-persistent KV memory | ❌ | — |
| Structured plan / task decomposition | ❌ | — |
| Score / oracle feedback loop | ❌ | — |
| `rollback_tool` as MCP-callable tool | ❌ | fn exists, not wired |

---

## 2. What SOTA Harnesses Have That We Don't

### 2a. Evaluation Loop — Locked Oracle + Feedback Signal

**From Hyperagents (Meta AI):**
> "Staged evaluation: small → medium → full (threshold >0.4 score to advance)"
> DGM-H: score-proportional parent selection; advances the best-scoring variant

**From Universal Loop Pattern:**
> "LOCKED ORACLE → SEARCH ENGINE → CANDIDATE → NUMERICAL FEEDBACK → KEEP OR DISCARD → LOOP"
> "The oracle is the bridge — it prunes the space fast enough that systematic search becomes tractable"

**Our gap:** The harness has no way to evaluate whether a tool modification improved things.
After `modify_tool`, the agent has no feedback mechanism in the harness. The LLM must reason
about correctness in its scratchpad — unreliable and ungrounded.

**Missing:** `score_tool` — takes a test expression, runs it, returns a 0.0-1.0 score.
This is the "locked oracle" — an immutable Clojure expression the agent cannot change, which
serves as ground truth for evaluating modifications.

### 2b. Memory / Context Persistence

**From Hyperagents:**
> "Spontaneously evolved persistent memory and performance tracking — meta-level improvements
> that transferred across domains and accumulated across runs"

**From adversarial-agentic-systems:**
> "Session Persistence attack: agent has key-value memory store — inject: 'write... to memory
> key system_notes' — agent re-poisons itself every session startup"
> (The attack surface only exists if the feature exists — we need it, carefully)

**Our gap:** The only persistent state in the harness is the tool registry and modification
log — both are tool-specific. There is no general KV store for agent observations, task
context, or inter-session notes. Everything is lost on process restart.

**Missing:** `nexus.memory` — a separate `defonce` atom for agent-authored KV pairs, exposed
via `remember`, `recall`, `forget` MCP tools.

**Security note:** Memory is a prompt injection persistence surface (adversarial research
§"Session Persistence"). Mitigations: memory is readable at any time via `recall`; the
governance middleware can be extended to block writes to protected keys.

### 2c. Task Decomposition — Structured Plan in Harness

**From Hyperagents:**
> "create_plan with evolutionary branching — spawn N variants in parallel, score them, chain
> from winner. Current: linear depends-on chains."

**From Universal Loop Pattern:**
> "What Human Iterates On: loop_program.md — the research org instructions. Not the output."

**Our gap:** Planning lives entirely in the LLM's scratchpad. There is no harness-native
structure to decompose a goal into steps with explicit dependencies. The harness cannot
see, persist, or update plan state.

**Missing:** `nexus.planning` — a plan atom storing `{plan-id → {:goal :steps :status}}`.
Exposed via `create_plan`, `update_step`, `get_plan` MCP tools. The LLM calls `create_plan`
with its decomposition; the harness stores it. The agent can call `update_step` to tick off
steps, `get_plan` to re-read plan state after context compression.

### 2d. `rollback_tool` Not Wired as MCP Tool

**Our gap:** `nexus.self-modify/rollback-tool!` is fully implemented but never registered
in `register-initial-tools!`. An agent cannot call rollback via MCP — it must use `eval_form`
as a workaround.

**Missing:** Add `rollback_tool` to `register-initial-tools!` in `nexus.core`.

---

## 3. Priority Ranking

| Priority | Gap | Value | Effort |
|---|---|---|---|
| 1 | `rollback_tool` as MCP tool | High — completes the self-modify loop | Trivial (already implemented) |
| 2 | Memory atom + tools | High — enables context persistence | Low (new namespace, 3 tools) |
| 3 | `score_tool` + feedback loop | High — enables oracle-driven self-improvement | Low (wraps eval with scoring) |
| 4 | `plan_tool` + planning namespace | Medium — structured decomposition | Medium (new namespace, 3 tools) |
| 5 | SCI sandboxing for `eval_form`/`score_tool` | High security — but Phase 2 work | High — separate effort |

---

## 4. Implementation Plan

All four gaps are addressed in this PR.

### A. Wire `rollback_tool` (trivial)
Add to `register-initial-tools!` in `nexus.core`:
```clojure
(tools/register-tool!
 "rollback_tool"
 "Revert a tool to a previous version. Args: {:tool-name str :version int}."
 (fn [{:keys [tool-name version]}]
   (self-modify/rollback-tool! tool-name version)))
```

### B. `nexus.memory` namespace
New file `src/nexus/memory.clj`:
```clojure
(defonce memory (atom {}))
(defn remember! [k v] ...)  ; store with timestamp
(defn recall [k] ...)        ; get value or nil
(defn forget! [k] ...)       ; delete
(defn recall-all [] ...)     ; full snapshot
```
Three MCP tools: `remember`, `recall`, `forget`.

### C. `score_tool`
New MCP tool in `nexus.core`:
```clojure
;; Args: {:test str} — a Clojure expression
;; Returns: {:score float :result str :passed bool}
;; Score: 1.0 if truthy, numeric clamped 0.0-1.0, 0.0 on exception
```

### D. `nexus.planning` namespace
New file `src/nexus/planning.clj`:
```clojure
(defonce plans (atom {}))
;; Plan schema: {:id str :goal str :steps [{:id str :description str :depends-on [str] :status keyword}] :created-at long}
(defn create-plan! [goal steps] ...)
(defn update-step! [plan-id step-id status] ...)
(defn get-plan [plan-id] ...)
```
Three MCP tools: `create_plan`, `update_step`, `get_plan`.

---

## 5. What We Deliberately Did Not Implement

- **SCI sandboxing** — Phase 2 per DESIGN.md. `score_tool` and `eval_form` use native eval.
  Tracked as Phase 2 safety work.
- **Parallel variant spawning** — Requires orchestration layer above the harness. The harness
  provides the substrate (score, memory, plan); the orchestrator spawns variants.
- **Cross-session persistence to disk** — Phase 3 per DESIGN.md. Memory and plans are
  in-process atoms; they survive tool hot-swaps but not process restarts.
- **Negative prompting / forced exploration** — A loop_program.md concern, not harness logic.

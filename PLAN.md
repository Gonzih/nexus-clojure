# Plan: Harness Refinement — Gap Analysis + Implementation

## Task restatement
Compare the nexus-clojure harness to state-of-the-art designs (Hyperagents, Universal Loop
Pattern) and implement the top 3 missing capabilities. Produce a REFINEMENT.md gap analysis
and wire up the improvements as MCP tools with tests.

---

## What the harness already has (baseline)

- Tool registry (`nexus.tools/tools` atom, `defonce`)
- Hot-swap via eval (`modify-tool!`, `add-tool!`)
- Modification log with versioning
- `rollback-tool!` fn — **exists but not exposed as MCP tool**
- nREPL server with governance middleware
- MCP stdio JSON-RPC 2.0 server
- 5 MCP tools: `list_tools`, `modify_tool`, `inspect`, `eval_form`, `reload_ns`

---

## What SOTA harnesses have that we don't

From Hyperagents (Meta AI) and the Universal Loop Pattern synthesis:

1. **Evaluation / feedback loop** — Hyperagents: oracle + feedback + keep/discard.
   Universal Loop: locked oracle, numerical feedback, prune immediately. We have none.

2. **Memory / context persistence** — Hyperagents: persistent memory across generations.
   We have nothing between tool hot-swaps (atoms don't survive process restart).
   In-session: tool registry only, no general KV store.

3. **Task decomposition built into harness** — Hyperagents: `create_plan` step with DAGs.
   We rely entirely on LLM scratchpad planning.

4. **`rollback_tool` not wired up** — The fn exists in `self_modify.clj` but is never
   registered as an MCP tool. Agent can't call it.

---

## Approaches considered

### A. Implement all four gaps (chosen)
- Memory atom (`nexus.memory`) + `remember`/`recall`/`forget` tools
- `score_tool` — run test expression, return 0.0-1.0 score (locked oracle pattern)
- `plan_tool` + `nexus.planning` namespace — structured plan DAG as data
- Wire `rollback_tool` as MCP tool (trivial — fn already exists)
- High value; delivers the feedback loop and memory in one pass

### B. Score tool only (skipped)
- Minimum viable feedback loop but no memory or planning
- Doesn't address the memory/context persistence gap

### C. SCI sandboxing first (skipped)
- Would sandbox `eval_form` and `score_tool` — important safety work
- DESIGN.md already has this as Phase 2; orthogonal to this task
- Can be added without touching the new code

---

## Files to touch

| File | Action |
|------|--------|
| `REFINEMENT.md` | New — gap analysis document |
| `src/nexus/memory.clj` | New — session-persistent KV store atom |
| `src/nexus/planning.clj` | New — plan/DAG atom |
| `src/nexus/core.clj` | Add 6 new MCP tools + require new ns |
| `test/nexus/memory_test.clj` | New — unit tests for memory |
| `test/nexus/planning_test.clj` | New — unit tests for planning |
| `test/nexus/integration_test.clj` | Update: verify new tools registered |

---

## Risks and unknowns

- `use-fixtures :once` in integration_test.clj — adding tools to `register-initial-tools!`
  will automatically appear; the test only checks the five existing tools are present (no
  exact-count assertion), so no breakage expected.
- `plan_tool` stores plans in an atom — no LLM involved. The LLM agent calls the tool with
  the plan it has already generated, and the harness stores it structured. This is the right
  design: the harness is the substrate, not the planner.
- `score_tool` uses native `eval` — same trust model as `eval_form`. Both are unconstrained
  (SCI sandboxing is Phase 2 work per DESIGN.md). Document this in REFINEMENT.md.

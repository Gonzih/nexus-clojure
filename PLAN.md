# Plan: Add tests to nexus-clojure

## Task restatement
Add unit tests (tools, self_modify, mcp) and an integration test to the existing
Clojure harness. Wire everything up via a `:test` alias in deps.edn so
`clj -M:test` runs the suite.

## Approaches considered

### A. Standard clojure.test + cognitect/test-runner (chosen)
- Industry standard, no extra deps, trivial CI integration
- Matches the exact tooling in the task spec
- Trade-off: test-runner pulled via git SHA (no Maven), first run fetches it

### B. Kaocha
- Richer output, watch mode, parallel execution
- Over-engineered for a small harness; adds a `tests.edn` config file to maintain

### C. Midje
- Fluent DSL, good for narrative tests
- Incompatible style; adds a dependency not in the existing project

## Approach taken: A

## Files to touch
| File | Action |
|------|--------|
| `deps.edn` | Add `:test` alias (fix broken snippet — single :extra-deps with both deps) |
| `test/nexus/tools_test.clj` | New — unit tests for tool registry |
| `test/nexus/self_modify_test.clj` | New — unit tests for hot-swap |
| `test/nexus/mcp_test.clj` | New — unit tests for JSON-RPC dispatch |
| `test/nexus/integration_test.clj` | New — end-to-end self-improvement loop |

## Risks and unknowns
- `handle` and `dispatch` in mcp.clj are `defn-` (private). Access via `#'nexus.mcp/dispatch`.
- `defonce` atoms survive reloads: each test must `reset!` atoms to isolate state.
- Task spec says "register same name twice increments version" but `register-tool!` always
  sets `:version 0`. Will test actual behaviour (handler replacement). `modify-tool!` is
  what increments versions.
- nREPL start in integration test: find a free OS port dynamically to avoid conflicts.
- cognitect/test-runner fetched by git SHA — requires network on first run.

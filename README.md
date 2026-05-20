# nexus-clojure

Self-modifying Clojure/ClojureScript harness — autopoietic agent infrastructure, REPL-native, runtime self-modification.

## Concept

A harness where the REPL IS the harness. Tools are Clojure namespaces. The harness can rewrite its own tools at runtime via eval/alter-var-root/nREPL. Code is data. The harness modifies itself the same way it modifies anything else.

Built on the nexus research into autopoietic AI systems.

## Directories
- `research/` — ecosystem analysis, existing projects, self-modification primitives
- `theses/` — architectural designs and design rationale
- `src/` — implementation (when it begins)

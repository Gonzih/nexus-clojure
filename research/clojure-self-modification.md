# Clojure Self-Modification Primitives

**Date:** 2026-05-20
**Status:** developing
**Summary:** Technical deep-dive into Clojure's runtime self-modification capabilities: eval, alter-var-root, namespace reload, add-lib, nREPL middleware, and ClojureScript hot-reload.

---

## The Homoiconicity Advantage

Clojure (like all Lisps) is **homoiconic**: code is data and data is code. A Clojure program is a data structure — a tree of lists, vectors, maps, and symbols — that happens to be executable.

This has a profound implication for self-modifying systems:

```clojure
;; This is a data structure:
(list 'defn 'add-numbers ['x 'y] (list '+ 'x 'y))

;; This is the same data structure, executed:
(eval (list 'defn 'add-numbers ['x 'y] (list '+ 'x 'y)))

;; Now add-numbers is a live function in the current namespace.
```

An LLM that generates Clojure code generates a data structure. The harness can validate that data structure before evaluating it — inspecting it as data, manipulating it programmatically, checking for dangerous patterns — then call `eval`. This is not possible with string-based code generation (JavaScript eval, Python exec) where the code is opaque text until execution.

---

## Core Primitives

### 1. `eval`

**Signature:** `(eval form)` → result

Evaluates any Clojure form in the current runtime. `form` is a data structure, not a string.

```clojure
;; Minimal self-modification: define a new function at runtime
(eval '(defn greet [name] (str "Hello, " name)))
(greet "world") ; → "Hello, world"

;; The harness receives this from an LLM as EDN:
(def patch (read-string "(defn greet [name] (str \"Hello, \" name))"))
(eval patch) ; live code injection

;; Safer: validate before eval
(defn safe-eval [form]
  (when (and (list? form) (= 'defn (first form)))
    (eval form))) ; only eval defn forms, not arbitrary code
```

**Key properties:**
- Evaluates in the current namespace (unless `ns` is specified in the form)
- Can define new vars, redefine existing vars, load namespaces, anything
- No sandboxing by default — `eval` is omnipotent
- Returns the result of the last expression in `form`

**In context of Nexus/agent-identity:** `eval` is the mechanism by which external input (an LLM's generated code) becomes a structural modification to the running system. The harness controls the data — the LLM provides a quoted form, the harness validates it, `eval` makes it live. The system maintains its invariants (the governance layer) while its operational code changes (the tool implementations).

---

### 2. `alter-var-root`

**Signature:** `(alter-var-root var-ref f & args)` → new-val

Atomically replaces the root binding of a var with the result of applying `f` to its current value. This is the correct way to replace a function at runtime:

```clojure
;; Current implementation
(defn search [query] "basic search result")

;; Replace with enhanced implementation
(alter-var-root #'search
  (fn [_old-fn]
    (fn [query]
      (str "enhanced: " query " [with web access]"))))

(search "clojure") ; → "enhanced: clojure [with web access]"
```

**Why not just `def` again?**
`(def search new-fn)` works for single-threaded code, but `alter-var-root` is atomic — no thread sees the var in a partially-updated state. For a multi-threaded harness handling concurrent tool calls, `alter-var-root` is the safe primitive.

**Harness pattern:**

```clojure
;; Tool registry: vars are the tools
(defn search-tool [args] ...)
(defn write-tool [args] ...)
(defn read-tool [args] ...)

;; Modify tool: the harness exposes this as a meta-tool
(defn modify-tool!
  "Replace a tool's implementation. The new-impl is a quoted fn form."
  [tool-var-sym new-impl-form]
  (let [new-fn (eval new-impl-form)]
    (alter-var-root (resolve tool-var-sym) (constantly new-fn))))

;; LLM calls: (modify-tool! 'search-tool '(fn [args] (enhanced-search args)))
```

**`resolve`:** Converts a symbol to a Var at runtime. `(resolve 'search-tool)` → `#'my.harness/search-tool`. This allows the LLM to name a tool by symbol string and the harness to find the live var.

---

### 3. Namespace reload (`require :reload`)

Clojure's namespace system allows reloading namespaces from source files:

```clojure
;; Reload a single namespace
(require 'my.harness.tools :reload)

;; Reload namespace and all its dependencies
(require 'my.harness.tools :reload-all)

;; With tools.namespace for smarter dependency tracking
(require '[clojure.tools.namespace.repl :as r])
(r/refresh)        ; reload changed namespaces
(r/refresh-all)    ; reload everything
```

**`clojure.tools.namespace`** is the recommended library for sophisticated REPL-driven development. It maintains a dependency graph of namespaces and reloads them in the correct order. This is how Clojure development typically works in practice.

**Harness application:** The harness stores tool implementations in `.clj` files. When the harness receives a patch (as EDN or a file), it:
1. Writes the new source to disk (`spit "src/harness/tools/search.clj" new-source`)
2. Calls `(r/refresh)` which reloads only changed namespaces
3. The running process picks up the new implementation with zero restart

This is different from `alter-var-root` — it's file-based rather than in-memory. The advantage: persistence across restarts. The disadvantage: requires disk write.

---

### 4. `add-lib` (Clojure 1.12+)

**Namespace:** `clojure.repl.deps`

```clojure
(require '[clojure.repl.deps :as deps])

;; Add a Maven dependency to the running JVM
(deps/add-lib 'dev.weaviate/weaviate-java-client {:mvn/version "4.8.3"})

;; Now use it immediately
(require '[weaviate.client :as wc])
```

**What it enables:** The harness can acquire new capabilities (new HTTP clients, new vector DB connectors, new parsing libraries) without restarting. An LLM can say "I need to use the postal library for email" and the harness responds by adding it to the classpath live.

**Constraints:**
- Requires a live Clojure 1.12+ process (not Babashka, not ClojureScript)
- Cannot remove libraries (no `remove-lib`)
- Class loading conflicts are possible if versions clash
- The new library is available only for the current JVM process lifetime (not persisted across restarts unless `deps.edn` is also updated)

**Pattern for persistence:**

```clojure
(defn add-tool-dependency!
  "Add a library and persist it to deps.edn"
  [lib version]
  (deps/add-lib lib {:mvn/version version})
  ;; Also update deps.edn so it survives restart
  (update-deps-edn! lib version))
```

---

### 5. nREPL Middleware

nREPL's architecture is explicitly middleware-based. Each request goes through a chain of middleware handlers:

```
[client] → [middleware-N] → ... → [middleware-1] → [eval-handler]
```

**Writing middleware:**

```clojure
(defn my-middleware [handler]
  (fn [{:keys [op code] :as msg}]
    (case op
      "eval"
      (do
        ;; Pre-eval: inspect, log, or modify the code form
        (println "About to eval:" code)
        (let [result (handler msg)]
          ;; Post-eval: inspect result
          (println "Result:" result)
          result))
      ;; Pass other ops through
      (handler msg))))

;; Register middleware
(require '[nrepl.server :as server])
(server/start-server
  :port 7888
  :handler (server/default-handler #'my-middleware))
```

**What this enables for a self-modifying harness:**

1. **Audit log**: All eval calls are logged with their code and results
2. **Sandboxing**: Middleware can reject or modify forms before eval (e.g., no `System/exit`, no file operations outside workspace)
3. **Side-effect injection**: Every tool invocation (eval call) can trigger automatic state updates, telemetry, or logging
4. **Version tracking**: Middleware captures every `defn` and `alter-var-root` call, building a version history of tool modifications

**The harness IS the middleware.** It's not a wrapper around nREPL — it's a participant in the eval pipeline.

---

### 6. ClojureScript Hot-Reload

ClojureScript lacks `eval` in the same sense as JVM Clojure (no `alter-var-root`, no live vars). However, shadow-cljs provides a hot-module-replacement system:

**shadow-cljs `:reload` at REPL:**

```clojurescript
;; Force re-evaluation of a namespace
(shadow.cljs.devtools.api/watch :my-build)

;; At the nREPL/CLJS REPL:
(require 'my.tools :reload)

;; Or trigger from shadow-cljs watch (automatic on file save)
```

**ClojureScript `eval` via shadow-cljs + Node.js:**

In a shadow-cljs `:node-script` build, you can call JS `eval` on compiled ClojureScript output, but this is not idiomatic and loses type safety.

**The real CLJS self-modification primitive:** shadow-cljs's HMR + the nREPL interface:

```
shadow-cljs watch builds
↓
nREPL server starts (port 7888 by default)
↓
Agent connects to nREPL
↓
Agent sends: (cljs.repl/load-namespace 'my.new-tool)
↓
shadow-cljs compiles new-tool.cljs → JS → injects into running process
```

**What ClojureScript cannot do (compared to JVM):**
- `alter-var-root` — no Clojure Var semantics in JS runtime
- `add-lib` — no dynamic classloading; all deps must be known at compile time
- JVM interop (obviously)

**Conclusion:** For a self-modifying harness, **JVM Clojure is the correct host**. ClojureScript is useful for tool UIs, browser-based components, or cross-platform tool implementations — but the harness core should be JVM Clojure.

---

### 7. `binding` — Dynamic Var Rebinding

For per-call context (not persistent modification):

```clojure
(def ^:dynamic *llm-model* "claude-sonnet-4-6")
(def ^:dynamic *tool-timeout-ms* 30000)

;; Override for a specific call context
(binding [*llm-model* "claude-opus-4-6"
          *tool-timeout-ms* 60000]
  (invoke-tool "research" {:query "clojure eval"}))
```

`binding` creates thread-local overrides that revert after the `binding` block exits. Useful for per-request configuration rather than persistent modification.

---

### 8. Macros as Compile-Time Self-Modification

Clojure macros operate at compile/read time and can generate code programmatically:

```clojure
(defmacro deftool [name doc args & body]
  `(do
     (defn ~name ~args ~@body)
     (register-tool! '~name ~doc (quote ~args))
     nil))

(deftool search "Search the web" [query]
  (http/get (str "https://api.search.com?q=" query)))
```

`deftool` is not just syntactic sugar — it also calls `register-tool!`, maintaining the tool registry as a side effect of tool definition. No manual registration needed. The LLM generates `(deftool ...)` forms; the harness evals them; the registry self-updates.

---

## Safety: Controlling `eval`

Unrestricted `eval` is a security hole. Patterns for controlled evaluation:

### Option A: Form allowlist

```clojure
(def allowed-top-forms #{'defn 'defn- 'def 'defmulti 'defmethod 'require 'ns})

(defn safe-eval! [form]
  (let [head (first form)]
    (if (allowed-top-forms head)
      (eval form)
      (throw (ex-info "Disallowed top-level form" {:form head})))))
```

### Option B: SCI (Small Clojure Interpreter)

[SCI](https://github.com/babashka/sci) is a sandboxed Clojure interpreter used by Babashka. It evaluates Clojure code in an isolated context with configurable access to namespaces:

```clojure
(require '[sci.core :as sci])

(def ctx (sci/init {:namespaces {'user {'greet (fn [n] (str "hi " n))}}
                    :classes {} ; no Java classes
                    :imports {}})) ; no imports

(sci/eval-string ctx "(greet \"world\")") ; → "hi world"
(sci/eval-string ctx "(System/exit 0)") ; → throws: class not allowed
```

SCI is the gold standard for sandboxed eval. Use it for LLM-generated tool code; use native `eval` only for trusted harness self-modification.

### Option C: Namespace isolation

```clojure
(create-ns 'sandbox.tools)
(binding [*ns* (find-ns 'sandbox.tools)]
  (eval user-provided-form))
```

Evaluates in a sandbox namespace. The function can't touch vars in other namespaces without explicit `require`.

---

## The nREPL Self-Modification Loop

Putting it all together — the full self-modification cycle:

```
1. Agent receives task: "improve the search tool to include date filtering"

2. Agent inspects current implementation:
   → (source search-tool)  ; via nREPL
   → returns current source

3. Agent generates new implementation as an EDN form:
   → '(defn search-tool [{:keys [query date-from date-to]}]
        (http/get ...with date params...))

4. Harness validates the form:
   → (allowed-top-forms (first form))  ; ✓ defn is allowed
   → (= 'search-tool (second form))    ; ✓ modifying expected fn

5. Harness applies the modification:
   → (eval form)  ; new defn replaces old in namespace
   OR
   → (alter-var-root #'search-tool (constantly (eval (list 'fn ...))))

6. Harness tests the new implementation:
   → (search-tool {:query "test" :date-from "2026-01-01"})  ; smoke test

7. If test passes: new implementation is live
   If test fails: rollback via previous version stored in state atom

8. Harness logs the modification:
   → (swap! modification-log conj {:fn 'search-tool :timestamp (now) :form form})
```

This loop is not hypothetical — every primitive in step 2-8 exists in Clojure today.

---

## Sources

- Clojure Reference: https://clojure.org/reference/evaluation
- Clojure Reference: https://clojure.org/reference/vars
- Clojure 1.12 docs: `clojure.repl.deps`
- nREPL docs: https://nrepl.org/nrepl/building_middleware.html
- SCI: https://github.com/babashka/sci
- clojure.tools.namespace: https://github.com/clojure/tools.namespace

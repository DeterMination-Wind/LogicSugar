# LogicSugar Advanced Tutorial

Welcome to the LogicSugar Advanced Tutorial — your field guide to data structures, combined memory, and unit management in Mindustry logic. If you already feel comfortable writing `if` / `for` / `while` loops and `Expr` expressions, and now want a clear map of which structure or card fits each job, you are in the right place. This index introduces the shared compile-time rules behind every card, maps out all chapters, and helps you pick the right tool before you drop a single instruction into a processor.

Each chapter walks through one topic at a steady pace: when to reach for it, the declaration card and fields, a function reference, lowered vanilla mlog with walkthrough notes, complexity and instruction budgets, and practical pitfalls to watch out for. We assume you already know how to place cards and toggle between the **Original** and **Sugar** views. You can also paste any Sugar source snippet from these pages straight into the processor code field — a line like `x = expr` imports directly as an `Expr` card.

> Chinese version: [../README.md](../README.md). Feature overview: [README.md](../../../README.md). Compiler and expression details: [architecture.md](../../architecture.md).

## Chapter map

Here is the full lineup of structures and topics we cover across the series. Bookmark this table whenever you want to jump straight to a specific card:

| Structure / topic | One-liner | Typical calls | Chapter |
| --- | --- | --- | --- |
| Code View (V6.0.0) | Blocks ↔ TS / C++ / Python editor with autocomplete & diagnostics | `TS` / `C++` / `Python`, `__raw`, `__debug` | [code-view.md](code-view.md) |
| Multi-Processor Concurrency (V6.0.0) | Worker pools, parallel loops, async offload & auto parallel sort | `workers` `shared` `pforbegin` `offloaddef` | [multithread.md](multithread.md) |
| Compiler Sugar, IDE & MDT (V6.0.0) | `const`, `printfmt`, ternary `?:`, diagnostics/outline/rename & MDT | `const` `printfmt` `?:` `QuickRef` | [compiler-and-ide.md](compiler-and-ide.md) |
| Array | random access to a contiguous memory range | `buf[i]`, `len(buf)` | [array.md](array.md) |
| Array bulk ops | whole-array queries and transforms | `array_sum` `array_fill` `array_sort` `array_lower_bound` | [array-bulk.md](array-bulk.md) |
| Matrix | row-major 2-D array | `m[i][j]` | [matrix.md](matrix.md) |
| Record | compile-time struct with named fields | `p.hp`, `p.hp = x` | [record.md](record.md) |
| Stack | last in, first out | `stack_push` `stack_pop` `stack_top` | [stack.md](stack.md) |
| Queue | first in, first out | `queue_push` `queue_pop` `queue_front` | [queue.md](queue.md) |
| Deque | ring buffer open at both ends | `deque_push_front` `deque_pop_back` `deque_front` | [deque.md](deque.md) |
| Bitset | compact array of booleans | `bitset_set` `bitset_reset` `bitset_test` `bitset_count` | [bitset.md](bitset.md) |
| Map | numeric key to value | `map_set` `map_get` | [map.md](map.md) |
| Unordered set | membership of numeric values | `set_add` `set_contains` `set_remove` | [uset.md](uset.md) |
| List | compact sequence with index insert/remove | `vector_push_back` `vector_at` `vector_erase` | [list.md](list.md) |
| Min-heap | priority queue that peels the minimum | `heap_push` `heap_pop` | [heap.md](heap.md) |
| Chain | free list plus node links | `chain_init` `chain_alloc` `chain_get` `chain_link` | [chain.md](chain.md) |
| Combined memory | several equal blocks as one logical address space | `read x mem i`, `buf[i]` (array memory = mem) | [span.md](span.md) |
| Unit classification | filter units by vanilla family / tier / planet | `unit_family` `unit_tier` `unit_planet` | [unit-classification.md](unit-classification.md) |
| Unit control | claim, bind, loop over, and release units with a flag | `unitbind` `unitnext` `unitfor` `unitfree` | [unit-control.md](unit-control.md) |
| Unit control compilation | vanilla instructions emitted by the four cards | — | [unit-control-compilation.md](unit-control-compilation.md) |
| Language specification | full grammar, control flow, Expr/exprsc & v5 ABI | Formal reference (ZH) | [../../spec.md](../../spec.md) |

> Note: the editor menus and cards use the new names (e.g. `stack_push`); the old short names (e.g. `spush`) still parse in existing saves, and new cards are always written with the new names.

If those names feel a bit dense on a first pass, jump straight to the [Selection guide](#selection-guide) below to match your factory problem to the right structure.

## Common concepts

Before we dive into individual chapters, let's get six foundational rules straight. Every data structure in LogicSugar follows these exact mechanics, so learning them once pays off across the entire series.

### Declaration cards

Think of a declaration card as a blueprint sticky note for the compiler. The cards `array`, `matrix`, `span`, `record`, `stack`, `queue`, `deque`, `bitset`, `map`, `uset`, `list`, `heap`, and `chain` are pure **compile-time metadata**: they emit zero mlog lines of their own. They tell LogicSugar which name owns which memory range and which compile-time rules apply, while the compiled output contains strictly vanilla instructions (`op`, `read`, `write`, `jump`, `funccall`, `sensor`, `end`).

What this means in practice:

- **Full vanilla compatibility**: saved programs parse and run cleanly on any vanilla client, both in single player and on multiplayer servers.
- **Carrier-based restoration**: reopening a processor restores your declaration cards from the **Sugar carrier**, while plain hand-written mlog without a carrier stays plain mlog.
- **Zero runtime overhead**: names and ranges live purely at compile time and consume zero processor runtime memory.

### Memory blocks and capacity

Every memory-backed card takes a `memory` field naming the memory block variable that stores your data. LogicSugar determines capacity from the block the variable is **actually linked to** (named via the link tool); the fallback table below only kicks in when no processor context is available:

| Name | Example | Guessed capacity (slots) | Note |
| --- | --- | --- | --- |
| `cellN` | `cell1` | 64 | most common; a **world-cell is also linked as `cellN` but holds 512**, and the linked block wins |
| `bankN` | `bank1` | 512 | large |
| `worldN` | `world1` | 512 | world processor rules may apply; vanilla rarely produces this name |
| other | `mem` | skipped | the name carries no capacity, so the check is skipped |

Here is how range checking works: `base` is the starting physical address, and `size` / `capacity` / `words` / `rows x cols` is the occupied length. Whenever `base + length` exceeds the block's capacity, LogicSugar stops you with a compile error. A resolved link always takes precedence — so `world-cell` blocks and modded memory blocks are checked against their real slot count. Only when no link can be resolved at all does the guessed table above apply, and any error message explicitly notes that the capacity was `inferred from the variable name`.

All memory-backed structures (`array`, `matrix`, containers, and so on) stay strictly inside their declared range, while `record` compiles down to ordinary processor variables and uses zero memory cells. Watch out for overlapping ranges across different modules: cross-module overlaps stay unchecked automatically, so keep a mental map (or a quick comment) of your memory layout. Starting in Mindustry `v160.1+`, any out-of-range memory `read` (including the `-1` empty-container sentinel address) returns `null` (earlier versions returned `NaN`).

You can also pass a `span` name in the `memory` field to stitch several equal-sized blocks into one logical address space. For example, in `array buf big 0 128`, `big` is a `span`, your `buf[i]` syntax keeps working seamlessly, and `SpanAccess` translates each access into "which block + which slot." Its logical capacity is `N * C`, and each member block's capacity follows the same resolution rules above — see [span.md](span.md) for the full breakdown.

### Names and reserved prefix

Keep your naming tidy from the start to avoid head-scratching compile errors:

- **Unique per module**: give every declaration a distinct name within a module. Cross-module checks are best effort, and cross-module overlaps or duplicates remain a known limitation.
- **No collisions**: keep structure names distinct from `array`, `matrix`, and user-defined function names.
- **Reserved `__ls_` prefix**: avoid starting any variable, structure, or field name with `__ls_`, which LogicSugar reserves for hidden state variables and injected functions.

### Two spellings in Expr mode

When reading values in `Expr` mode, you can choose between two equivalent spellings:

```text
intrinsic form:  stack_top(s)  vector_at(list, i)     map_get(m, 1)
getter sugar:    s.top()       list[i] / list.get(i)
```

Method and index sugar covers read-only getters, including injected-function-backed calls like `map.get`, `set.has`, `vector_find`, `bitset_count`, `chain_next`, and `chain_len` (full reference table below). For writes, pushes, pops, and clears, always use the intrinsic function form.

### Hidden state variables

Containers that track dynamic size or pointers (`stack`, `queue`, `deque`, `list`, `heap`, `chain`) store their runtime state in ordinary mlog variables prefixed with `__ls_`:

```text
stack s  -> __ls_stk_s_top
queue q  -> __ls_que_q_head / _tail / _count
deque d  -> __ls_deq_d_head / _tail / _count
list l   -> __ls_lst_l_count
heap h   -> __ls_hep_h_count
chain c  -> __ls_chn_c_head / _free
```

By default, the **hide `__ls_` internals** setting keeps these variables out of your in-game variable list so debugging stays clean, while they remain fully visible whenever you inspect the **Original** view.

### State across reloads

Watch out for this classic Mindustry gotcha: hidden state variables are ordinary processor variables. Reloading a processor, round-tripping a save, or copying the program to a new processor resets all of them to `0`, while the linked memory block preserves whatever numbers were written to it.

Handle startup explicitly by category:

- **`stack` / `queue` / `deque` / `list` / `heap`**: starting at length `0` is safe. If stale data could linger in memory, we recommend calling `stack_clear` / `queue_clear` / `deque_clear` on startup or resetting your counters explicitly.
- **`map` / `set` / `chain`**: an uninitialized `0` state gets read as valid data (slot `0` or node `0`). Always call `map_clear(m)` / `set_clear(s)` / `chain_init(c)` before first use.
- **`map` / `uset` persistence**: both store keys and values inside the memory block so their contents survive reloads, and they still require explicit initialization before first use.

### Complexity and instruction budget

Every Mindustry processor enforces a hard limit of **1000 instructions**, and your algorithm's complexity determines whether a design runs smoothly or hits that ceiling:

| Complexity | Meaning | Examples |
| --- | --- | --- |
| `O(1)` | a few fixed instructions | `vector_at`, `stack_top`, `queue_push`, `bitset_test` |
| `O(log n)` | halving or tree height | `heap_push`, `heap_pop` |
| `O(n)` | scan all elements | `vector_find`, `vector_insert`, `vector_erase`, `chain_len` |
| `O(n^1.5) ~ O(n^2)` | Shell sort | `array_sort` / `array_sort_desc` |
| `O(capacity)` | scan the whole table or range | `map_size`, `map_clear`, `set_size`, `set_clear`, `chain_init` |

> A **hit** on `map_get` / `map_contains` / `set_add` / `set_contains` averages close to `O(1)`; a **miss or a new-key insert is always `Theta(capacity)`** because linear probing scans through the entire table to verify absence.

> Looping algorithms (hash probing, sorting, heap sift, chain traversal) compile into one shared `__ls_builtin_*` subroutine in normal mode. Inline mode copies the body at every call site, so watch the 1000-instruction limit closely in large programs.

### Method and index sugar

Prefer whichever style reads cleanest in your expressions — here is the exact mapping from sugar to intrinsic calls:

| Structure | Sugar | Equivalent |
| --- | --- | --- |
| `list` | `l[i]`, `l.get(i)` | `vector_at(l, i)` |
| `list` | `l.find(v)` / `l.indexOf(v)` | `vector_find(l, v)` |
| `list` / `heap` | `l.size()` / `l.length()` / `l.count()`, `h.size()` | `vector_size(l)` / `heap_size(h)` |
| `stack` | `s.top()`, `s.peek()`, `s.size()` / `s.count()` | `stack_top(s)` / `stack_size(s)` |
| `queue` | `q.front()`, `q.peek()`, `q.size()` / `q.count()` | `queue_front(q)` / `queue_size(q)` |
| `deque` | `d.front()`, `d.back()`, `d.size()` / `d.count()` | `deque_front(d)` / `deque_back(d)` / `deque_size(d)` |
| `bitset` | `b[i]`, `b.test(i)`, `b.get(i)`, `b.count()` | `bitset_test(b, i)` / `bitset_count(b)` |
| `chain` | `c[i]`, `c.get(i)`, `c.head()`, `c.next(i)`, `c.len()` | `chain_get(c, i)` / `chain_head(c)` / `chain_next(c, i)` / `chain_len(c)` |
| `map` | `m[k]`, `m.get(k)`, `m.has(k)`, `m.size()` | `map_get(m, k)` / `map_contains(m, k)` / `map_size(m)` |
| `uset` | `s.has(v)`, `s.size()` | `set_contains(s, v)` / `set_size(s)` |

A few quick rules to keep in mind:

- If an `array` or `matrix` shares a name with another container, `x[i]` resolves as an array first.
- Index sugar is read-only for containers: writing `l[i] = v` triggers a compile error. Use `vector_set(l, i, v)`, `bitset_set(b, i)`, or `chain_set(c, i, v)` for writes.
- The `map` / `uset` method sugar receiver must match the exact declaration card name — for `uset s ...`, write `s.has(v)`.

### Text preview in the editor

Whenever you focus a text field in the editor, a read-only preview floats right beside it showing how Mindustry will actually render your string (your raw input stays untouched):

- **Escapes**: `\n`, `\"`, `\\`, `\uXXXX` — for example, `"\u4F60\u597D"` previews as `"你好"`.
- **Icons**: `:name:` tokens from the game's icon table — for example, `":duo:"` previews with the Duo turret icon (matching `print` output and message blocks).

The preview triggers on complete quoted strings. Any unknown icon name passes through verbatim with no preview box; if your current game build lacks `\uXXXX` support, the preview flags that while continuing to preview `\n`.

## Selection guide

Unsure which structure fits your current build? Match your goal on the left to the chapter on the right:

| You want | Use |
| --- | --- |
| random access to numeric slots | [array.md](array.md) |
| whole-array sum, sort, search | [array-bulk.md](array-bulk.md) |
| a 2-D table (grid, map, matrix math) | [matrix.md](matrix.md) |
| more data than one block holds, as one address range | [span.md](span.md) |
| to pack related values into an object | [record.md](record.md) |
| LIFO (undo, DFS, bracket matching) | [stack.md](stack.md) |
| FIFO (task queue, BFS) | [queue.md](queue.md) |
| push/pop at both ends (sliding window) | [deque.md](deque.md) |
| many flags or visited marks | [bitset.md](bitset.md) |
| numeric key lookup (counters, maps) | [map.md](map.md) |
| de-duplication or membership | [uset.md](uset.md) |
| a sequence with middle insert/remove | [list.md](list.md) |
| repeatedly peel the minimum | [heap.md](heap.md) |
| manual nodes and links (adjacency, LRU) | [chain.md](chain.md) |
| control one or several units, one fleet per processor | [unit-control.md](unit-control.md) |
| filter units by factory family / tech tier / planet | [unit-classification.md](unit-classification.md) |

## Unit-control cards

While the table above focuses on memory and data structures, fleet automation has its own dedicated track:

| Topic | One-liner | Chapter |
| --- | --- | --- |
| Unit control | claim, bind, loop over, and release units with a flag | [unit-control.md](unit-control.md) |
| Compilation | what each of the four cards actually emits | [unit-control-compilation.md](unit-control-compilation.md) |

## Unit classification

Unit classification lives in the expression layer: `unit_family`, `unit_tier`, and `unit_planet` expand at compile time into ordinary `sensor` / `op` instructions keyed by the vanilla logic ID, keeping your compiled program 100% vanilla mlog. Dive into family/tier/planet semantics, constants, and limits in [unit-classification.md](unit-classification.md).

## Verifying the lowering

One of the fastest ways to build real intuition for LogicSugar is to inspect the generated mlog yourself:

1. Place a declaration card alongside an operation card (or write an `Expr` expression).
2. Save once, switch to the **Original** view, and compare the generated instructions against the chapter's walkthrough.
3. Want proof that vanilla clients need zero mods? Hit the **copy compiled code** button and import the resulting vanilla mlog into a plain client.

## Boundaries and limitations

Here is where the current syntax sugar draws its line:

- **Read-only method sugar**: builtin-backed getters now cover `map_get`, `set_contains`, `vector_find`, `bitset_count`, `chain_next`, and `chain_len` (via declaration pre-scan during analyze plus reachability registration). Mutator operations (`stack_push`, `vector_push_back`, `map_set`, etc.) use the intrinsic function forms.
- **Indexed assignment**: `buf[i] = x` works directly on arrays (and `m[i][j] = x` on matrices). For `list`, `bitset`, and `chain`, use their dedicated setter functions (`vector_set`, `bitset_set`, `chain_set`).

## Related docs

- [Architecture overview](../../architecture.md): compiler, expression subsystem, data subsystem internals.
- [Glossary](../../glossary.md): intrinsic, injected function, carrier, hidden state variable.
- [Testing guide](../../testing.md): self-test tasks and manual checklist per structure.
- [Chinese tutorial](../README.md).

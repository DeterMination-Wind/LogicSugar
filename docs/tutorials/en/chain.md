# Chain (chain)

> [Tutorial index](README.md) | Previous: [Min-heap](heap.md) | Next: [Combined memory](span.md) | Chinese: [../chain.md](../chain.md)

When you need custom pointer-style structures—like adjacency lists for a graph, an LRU cache, or a reusable node pool—contiguous lists get awkward as soon as you insert or splice in the middle. A **chain** (`chain`) gives you fixed-size nodes (each holding a value slot and a `next` link slot) paired with a built-in **free list** allocator, while letting you wire up the links yourself using `chain_link` and `chain_set_head`. In this chapter, we will cover how to declare and initialize a `chain`, how its node layout and hidden state variables work, every function and lowered mlog snippet, and the invariants you must maintain to avoid infinite loops.

## Declaration

Start by declaring the chain and its memory slice:

```text
chain <name> <memory> <base> <size>
```

Before allocating a single node, call `chain_init(c)` or `chain_clear(c)` once. I strongly **recommend** guarding that call at startup and running it again after any reload: unset mlog variables read as `0`, so calling `chain_alloc` before initialization treats node `0` as free with an unbuilt free list behind it.

## Memory layout

Every node `i` occupies two consecutive slots in memory—one for its value and one for its `next` pointer—for a total span of `2 * size` slots:

```text
value slot: base + 2*i
next slot:  base + 2*i + 1      next = -1 means end of list
range:      [base, base + 2*size)
```

Alongside the memory block, LogicSugar maintains two hidden processor variables to track the list head and the **free list** head:

```text
__ls_chn_c_head   head node index, -1 means empty
__ls_chn_c_free   free list head, -1 means no free node
```

When you call `chain_init(c)`, LogicSugar sets `__ls_chn_c_head` to `-1` and threads every node into the free list as `0 -> 1 -> ... -> size-1 -> -1`. From there, `chain_alloc(c)` pops the front node off `__ls_chn_c_free` in `O(1)` time and hands you its index (with `next = -1`), ready for you to fill with `chain_set` and wire into your structure with `chain_link` or `chain_set_head`.

## Functions

| Function | Arguments | Returns | Notes |
| --- | --- | --- | --- |
| `chain_init(c)` / `chain_clear(c)` | chain | size sentinel | `head = -1`; free list becomes `0->1->...->size-1->-1` |
| `chain_alloc(c)` | chain | node index or `-1` | pops a free node |
| `chain_free(c, i)` | chain, index | `1` / `-1` | unlinks node `i` and pushes it back to the free list; `-1` for an invalid index |
| `chain_get(c, i)` | chain, index | node value or `NaN` | `NaN` when out of range |
| `chain_set(c, i, v)` | chain, index, value | `1` / `-1` | out of range leaves memory unchanged and returns `-1` |
| `chain_next(c, i)` | chain, index | next or `-1` | `-1` when out of range |
| `chain_link(c, i, next)` | chain, index, next | `1` / `-1` | sets `i.next`; `next` can be `-1`; `-1` when index is invalid |
| `chain_set_head(c, i)` | chain, index | `1` | sets the head; any value is accepted |
| `chain_head(c)` | chain | head index or `-1` | reads the hidden head |
| `chain_len(c)` | chain | node count | walks from the head; `0` for an empty chain |

> Note: the editor menus and cards use the new names (e.g. `chain_init`); the old short names (e.g. `cinit`) still parse in existing saves, and new cards are always written with the new names.

Sugar aliases keep read-heavy traversals tidy:

- `c[i]` and `c.get(i)` expand to `chain_get(c, i)`.
- `c.head()` expands to `chain_head(c)`.
- `c.next(i)` expands to `chain_next(c, i)`.
- `c.len()` and `c.length()` expand to `chain_len(c)`.

## Lowered code

Let's inspect how key `chain` operations lower to mlog for `chain c cell1 2 4`.

Initialization sets `__ls_chn_c_head` to `-1`, sets `__ls_chn_c_free` to `0`, and invokes `__ls_builtin_chninit` to link up the free list:

```text
chain c cell1 2 4
x = chain_init(c)
```

```text
op sub __ls_chn_c_head 0 1
op add __ls_chn_c_free 0 0
funccall __ls_builtin_chninit "cell1, 2, 4" x
```

Reading the head is a direct variable copy:

```text
x = chain_head(c)
```

```text
op add x __ls_chn_c_head 0
```

Allocating a node saves the current free head, advances `__ls_chn_c_free` via `__ls_builtin_chnnew`, and returns the popped index:

```text
x = chain_alloc(c)
```

```text
op add _1 __ls_chn_c_free 0
funccall __ls_builtin_chnnew "cell1, 2, __ls_chn_c_free" __ls_chn_c_free
op add x _1 0
```

Reading a node value compiles inline with a bounds check so out-of-range indices resolve safely:

```text
x = chain_get(c, i)
```

```text
op lessThan _1 i 0
op greaterThanEq _2 i 4
op or _3 _1 _2
op mul _4 i 2
op add _4 2 _4
op add _5 _4 1
op mul _3 _3 _5
op sub _4 _4 _3
read x cell1 _4
```

The remaining operations lower to injected `__ls_builtin_chn*` helpers:

```text
x = chain_set(c, i, 5)     -> funccall __ls_builtin_chnset  "cell1, 2, 4, i, 5" x
x = chain_next(c, i)       -> funccall __ls_builtin_chnnext "cell1, 2, 4, i" x
x = chain_link(c, i, j)    -> funccall __ls_builtin_chnlink "cell1, 2, 4, i, j" x
x = chain_len(c)           -> funccall __ls_builtin_chnlen  "cell1, 2, __ls_chn_c_head" x
```

## Complexity

| Operation | Complexity | Notes |
| --- | --- | --- |
| `chain_init` / `chain_clear` | `O(size)` | rebuilds the free list |
| `chain_alloc` | `O(1)` | pops the free list head |
| `chain_free` | `O(n)` | finds the predecessor of `i` in the next chain |
| `chain_get` / `chain_set` / `chain_next` / `chain_set_head` / `chain_head` / `chain_link` | `O(1)` | direct read/write |
| `chain_len` | `O(n)` | walks from the head |

## Pitfalls

Manual pointer structures give you full flexibility, and they also put safety in your hands. **Watch out** for these pitfalls:

- **Initialize first and after reloads**: Always call `chain_init(c)` or `chain_clear(c)` once before use. After a processor reload, `__ls_chn_c_head` and `__ls_chn_c_free` reset to `0`, so run initialization again before allocating.
- **Direct index access**: `chain_get` and `chain_set` index straight into node slot `i` (`base + 2*i`). To walk the logical linked list in order, start at `chain_head(c)` and step forward with `chain_next(c, cur)`.
- **Avoid cycles**: `chain_link` skips cycle detection. Linking a node that is already in the list creates a cycle, causing `chain_len` and `chain_free` to loop forever. Maintaining acyclic list invariants is your responsibility.
- **Avoid double frees**: `chain_free` skips double-free detection. Freeing a node already sitting on the free list creates a free-list cycle that corrupts future allocations.
- **Link freshly allocated nodes**: `chain_alloc` allocates a node with `next = -1`, and `chain_free` recycles it. Remember to attach every new node with `chain_link` or `chain_set_head`, or it will sit orphaned.
- **Capacity bounds**: A `chain` occupies `[base, base + 2*size)`; placing `base + 2*size` beyond block capacity is a compile error.
- **Name and memory collisions**: **Avoid** colliding with other chains, arrays/matrices, user functions, or other declaration cards; cross-module overlaps are a known limitation.

## Summary

`chain` gives you a `2 * size`-slot node pool (`value` + `next`) with an `O(1)` free-list allocator (`chain_alloc`) and full manual linking (`chain_link`, `chain_set_head`). Always initialize with `chain_init(c)` before use and after reloads, walk logical lists with `chain_head` + `chain_next`, and guard against cycles and double frees.

**Quick check:**
1. You call `i = chain_alloc(c)` and `chain_set(c, i, 99)`, then immediately call `chain_len(c)` and get `0`. What step is missing?
2. Why does `chain_free(c, i)` take `O(n)` while `chain_alloc(c)` takes `O(1)`?

Once a single memory block starts feeling cramped for all your data structures, move on to [Combined memory](span.md) to span multiple memory blocks seamlessly.

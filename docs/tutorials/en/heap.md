# Min-heap (heap)

> [Tutorial index](README.md) | Previous: [List](list.md) | Next: [Chain](chain.md) | Chinese: [../heap.md](../heap.md)

Whenever your processor needs to grab the smallest item next—running Dijkstra's shortest path, merging sorted streams, driving a priority queue, or tracking the top-K smallest values—scanning a list on every step gets slow fast. A **min-heap** (`heap`) keeps the smallest element right at the root so every push and pop runs in `O(log n)`. In this chapter, we will cover how to declare a `heap`, how its array-backed layout and hidden counter work, what its functions and lowered mlog look like, and the practical caveats to keep in mind.

## Declaration

Let's declare a heap with a single card:

```text
heap <name> <memory> <base> <size>
```

For example, `heap h cell2 4 8` uses `cell2` addresses `4..11` and holds at most 8 elements.

Under the hood, the **min-heap** is an **array-backed binary heap** whose current length lives in the hidden variable `__ls_hep_h_count`. Because an unset mlog variable starts at `0`, a freshly declared `heap` starts empty safely with zero initialization required—a nice break after `map` and `uset`!

## Functions

| Function | Arguments | Returns | Notes |
| --- | --- | --- | --- |
| `heap_push(h, v)` | heap, value | `1` / `-1` | full returns `-1` and leaves memory unchanged |
| `heap_pop(h)` | heap | minimum or `NaN` | empty returns `NaN`; removes the minimum |
| `heap_size(h)` | heap | element count | `O(1)` |

> Note: the editor menus and cards use the new names (e.g. `heap_push`); the old short names (e.g. `hpush`) still parse in existing saves, and new cards are always written with the new names.

Sugar aliases let you read the count cleanly:

- `h.size()`, `h.length()`, and `h.count()` all expand to `heap_size(h)`.

**Watch out**: `heap_pop(h)` is destructive, and there is no built-in peek operation. If you need to inspect the minimum while keeping it in the heap, pop it and immediately call `heap_push(h, val)` to put it back (`O(log n)`).

## Lowered code

Let's walk through how each operation lowers into mlog. Notice how the hidden counter `__ls_hep_h_count` drives every call.

Reading the size compiles to a single instruction—no helper call at all:

```text
heap h cell2 4 8
x = heap_size(h)
```

```text
op add x __ls_hep_h_count 0
```

Pushing an element hands the current count and new value to `__ls_builtin_heppush`, which sifts the new value up into place and returns the updated count:

```text
x = heap_push(h, 5)
```

```text
op add _0 __ls_hep_h_count 0
funccall __ls_builtin_heppush "cell2, 4, 8, __ls_hep_h_count, 5" __ls_hep_h_count
op notEqual _1 __ls_hep_h_count _0
op add x _1 0
```

The injected function returns the new count, and the call site converts whether the count changed into `1` (success) or `-1` (full).

Popping an element checks whether the heap is non-empty, decrements `__ls_hep_h_count` before calling `__ls_builtin_heppop` to sift the remaining tree back into heap order, and returns the minimum (or `NaN` on an empty heap):

```text
x = heap_pop(h)
```

```text
op add _0 __ls_hep_h_count 0
op greaterThan _1 _0 0
op sub __ls_hep_h_count _0 _1
funccall __ls_builtin_heppop "cell2, 4, 8, _0" x
```

## Complexity

| Operation | Complexity | Notes |
| --- | --- | --- |
| `heap_push` / `heap_pop` | `O(log n)` | tree height is `log n` |
| `heap_size` | `O(1)` | reads the count variable |

## Pitfalls

- **Need a max-heap?** `heap_pop` always extracts the minimum. To get the maximum, I **recommend** pushing negated values (`-v`) and negating the popped result back.
- **No non-destructive peek**: `heap_pop` always removes the minimum, and `heap_size` reports only the element count. **Avoid** assuming you can read `cell2[base]` safely after arbitrary edits unless you track emptiness yourself—stick to `heap_pop` (and re-push if you want to keep it).
- **Empty and full bounds**: `heap_pop` returns `NaN` when empty; `heap_push` returns `-1` and leaves memory unchanged when full.
- **Processor reload resets the count**: Because `__ls_hep_h_count` lives in a processor variable, it resets to `0` on reload. Old values sitting in memory are ignored cleanly, so starting empty is safe; to clear a heap at runtime, reset the count.
- **Capacity bounds**: The heap uses `[base, base + size)`; extending `base + size` past the memory block's capacity is a compile error.
- **Duplicates**: Duplicate values are allowed; `heap_pop` returns one of the equal minima, with tie-breaking order unspecified.

## Summary

`heap` gives you an `O(log n)` array-backed min-heap in `[base, base + size)` with an `O(1)` `heap_size` backed by `__ls_hep_h_count`. It starts empty safely without explicit initialization, resets cleanly on reload, and can act as a max-heap by storing negated values.

**Quick check:**
1. How can you use `heap` to always pop the *largest* priority value first?
2. What happens to old values in `cell2` after a processor reload, and why is it safe to call `heap_push` immediately afterward?

Ready for full manual control over nodes, links, and custom graph structures? Head over to [Chain](chain.md).

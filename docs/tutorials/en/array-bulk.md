# Array bulk operations

> [Tutorial index](README.md) | Previous: [Array](array.md) | Next: [Matrix](matrix.md) | Chinese: [../array-bulk.md](../array-bulk.md)

## Overview

**Array bulk operations** are built-in whole-array functions that let you sum, average, search, fill, copy, reverse, replace, swap, or sort an entire array in a single call. Writing those loops by hand in mlog eats up your 1000-instruction budget and invites off-by-one bugs. In this chapter, we will run a minimal bulk call, review the complete 14-function table, call out version and runtime pitfalls, and inspect how each call lowers into a shared `__ls_builtin_arr*` subroutine.

These functions reuse your existing `array` or `matrix` declaration cards — pass the declared name as the first argument. When you pass a `matrix`, LogicSugar flattens it automatically in row-major order.

## Function table

Let's start with a minimal example that totals an 8-element array:

```text
array buf cell1 0 8
x = array_sum(buf)
```

Here is the full lineup of 14 bulk operations:

| Function | Arguments | Returns | Notes |
| --- | --- | --- | --- |
| `array_sum(buf)` | array | total | adds every element |
| `array_avg(buf)` | array | average | `array_sum / size` |
| `array_min(buf)` | array | minimum | 1-arg `array_min` is the array op |
| `array_max(buf)` | array | maximum | 1-arg `array_max` is the array op |
| `array_count(buf, v)` | array, value | occurrences | `0` when none |
| `array_find(buf, v)` | array, value | first index | `-1` when none |
| `array_fill(buf, v)` | array, value | implementation sentinel | writes `v` to the whole range |
| `array_copy(dst, src)` | target, source | implementation sentinel | sizes must match |
| `array_sort(buf)` | array | implementation sentinel | in-place ascending |
| `array_sort_desc(buf)` | array | implementation sentinel | in-place descending |
| `array_reverse(buf)` | array | implementation sentinel | in-place reverse |
| `array_replace(buf, old, neu)` | array, old, new | replacement count | replaces equals to `old` |
| `array_swap(buf, i, j)` | array, `i`, `j` | implementation sentinel | swaps two indices |
| `array_lower_bound(buf, v)` | array, value | index or `-1` | requires ascending order |

> Note: the editor menus and cards use the new names (e.g. `array_sum`); the old short names (e.g. `sum`) still parse in existing saves, and new cards are always written with the new names.

Keep two quick distinctions straight:

- **Scalar vs. array min/max**: two-argument `min(a, b)` and `max(a, b)` are vanilla math built-ins; one-argument `array_min(buf)` and `array_max(buf)` are the whole-array operations.
- **Statement-like mutators**: `array_fill`, `array_copy`, `array_sort`, `array_sort_desc`, `array_reverse`, and `array_swap` perform in-place updates and return an internal implementation sentinel. Call them as standalone statements and avoid reading their return value.

## Pitfalls

Watch out for these edge cases before wiring bulk ops into a busy factory processor:

- **Declared array names only**: the array argument must be a declared `array` or `matrix` name. Passing an arbitrary expression or another container type triggers a compile error.
- **Matching lengths for `array_copy`**: `array_copy(dst, src)` requires identical element counts (matrices compare by `rows x cols`).
- **Sorting cost on large arrays**: `array_sort` and `array_sort_desc` run an in-place **Shell sort** whose passes insertion-sort subsequences at gaps `size/2, size/4, ..., 1` (ending with a plain insertion sort). It needs zero scratch memory and the shared subroutine is only about 33 instructions. While it is much faster than plain insertion sort on random or reversed data, sorting hundreds of elements still takes noticeable ticks because every processor executes a fixed number of instructions per tick. Prefer keeping sorted buffers compact.
- **Ascending order for `array_lower_bound`**: `array_lower_bound(buf, v)` only produces valid results on ascending arrays. If your array is sorted descending or unsorted, call `array_sort(buf)` first.
- **No runtime bounds checks on `array_lower_bound` / `array_swap`**: always validate `i` and `j` before calling `array_swap(buf, i, j)`.
- **Compatibility break (`v5.0.0` to the next version)**: the sort builtin's instruction sequence changed. Processors saved by an older version using `sortasc` / `sortdesc` fail carrier verification on reopen and fall back to the vanilla view — the `array` declaration card and sort card appear as raw mlog instructions. Drop the sort card again to recover. This happens strictly because the decompiler gate verifies instruction streams one by one.
- **Compatibility break (`v5.1.1` to the next version)**: the `indexof` builtin gained an early-exit `jump` at the first match, and `copy` fixed its read/write base handling (keeping same-block copies in forward order and targeting the exact region on cross-block copies). Processors saved by `v5.1.1` or earlier using either builtin also fall back to the vanilla view on reopen; drop the corresponding array-operation card again to recover.
- **Capacity and range rules**: all underlying capacity and address checks match standard arrays — see [array.md](array.md).

## Lowering

Every bulk operation lowers into a single `funccall` targeting an injected `__ls_builtin_arr*` helper. In normal mode, the shared subroutine body appears just once per program no matter how many times you call it.

Here is our minimal `array_sum` example lowered:

```text
array buf cell1 0 8
x = array_sum(buf)
```

```text
funccall __ls_builtin_arrsum "cell1, 0, 8" x
```

And here is how the rest of the lineup maps to injected helpers (notice how `array_sort` passes `1` for ascending and `array_sort_desc` passes `-1` for descending):

```text
x = array_count(buf, 3)      -> funccall __ls_builtin_arrcount   "cell1, 0, 8, 3" x
x = array_find(buf, i)       -> funccall __ls_builtin_arrindexof "cell1, 0, 8, i" x
array_fill(buf, 5)           -> funccall __ls_builtin_arrfill    "cell1, 0, 8, 5" x
array_sort(buf)              -> funccall __ls_builtin_arrsort    "cell1, 0, 8, 1" x
array_sort_desc(buf)         -> funccall __ls_builtin_arrsort    "cell1, 0, 8, -1" x
array_reverse(buf)           -> funccall __ls_builtin_arrrev     "cell1, 0, 8" x
array_replace(buf, 1, 9)     -> funccall __ls_builtin_arrrepl    "cell1, 0, 8, 1, 9" x
array_swap(buf, i, j)        -> funccall __ls_builtin_arrswap    "cell1, 0, i, j" x
array_lower_bound(buf, 3)    -> funccall __ls_builtin_arrbsearch "cell1, 0, 8, 3" x
```

**Matrix flattening** works out of the box — a `2 x 3` matrix simply passes total length `6`:

```text
matrix m cell1 0 2 3
x = array_sum(m)
```

```text
funccall __ls_builtin_arrsum "cell1, 0, 6" x
```

Remember that `array_copy(a, b)` requires equal lengths; for matrices, LogicSugar compares their flattened element counts (`rows * cols`).

## Complexity

| Operation | Complexity | Note |
| --- | --- | --- |
| `array_sum` / `array_avg` / `array_min` / `array_max` | `O(n)` | one pass |
| `array_count` / `array_replace` | `O(n)` | one pass |
| `array_find` | `O(n)` worst; stops at the hit | stops reading after the first match |
| `array_fill` / `array_copy` / `array_reverse` | `O(n)` | one operation per element |
| `array_sort` / `array_sort_desc` | `O(n^1.5) ~ O(n^2)` | Shell sort (gaps `size/2, size/4, ..., 1`); watch the instruction budget for large arrays |
| `array_swap` | `O(1)` | four fixed reads/writes |
| `array_lower_bound` | `O(log n)` | requires ascending order; miss returns `-1` |

## Summary

- Reach for `array_*` bulk functions whenever you want clean, single-call whole-array math, searches, or in-place transforms without hand-writing loops.
- Treat mutators (`array_fill`, `array_copy`, `array_sort`, `array_sort_desc`, `array_reverse`, `array_swap`) as standalone statements and skip reading their sentinel return values.
- Always sort ascending with `array_sort` before calling `array_lower_bound`, and keep an eye on tick time when sorting large buffers.

**Quick check**:
1. You have a `matrix grid cell1 0 4 4` and an `array flat cell1 16 16`. Can you run `array_copy(flat, grid)`, and why?
2. If you want to search a 64-element static lookup table repeatedly every tick, should you reach for `array_find` or `array_sort` + `array_lower_bound`?

You just saw that bulk ops flatten 2-D matrices automatically — let's head into [Matrix](matrix.md) next to see how 2-D tables declare, index, and lay out their rows and columns in memory.

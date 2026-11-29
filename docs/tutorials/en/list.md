# List (list)

> [Tutorial index](README.md) | Previous: [Unordered set](uset.md) | Next: [Min-heap](heap.md) | Chinese: [../list.md](../list.md)

Sometimes you need a plain, ordered shelf of values where you can jump to slot `i`, overwrite it, insert a new item in the middle, delete an entry, or scan for a match—while keeping every active element packed tightly side by side. That is a **list**: a **compact sequence** stored contiguously at `base .. base+count-1` with zero gaps. In this chapter, we will declare a `list`, walk through all seven `vector_*` operations and shorthands, highlight the shifting costs and common pitfalls, and inspect the lowered `mlog`.

## Declaration

Let's start with a minimal declaration card:

```text
list <name> <memory> <base> <size>
```

For example, `list l cell1 2 4` reserves `cell1` addresses `2..5` and holds up to 4 elements.

Here is what each parameter sets:

- `<name>`: the list identifier used in every call and shorthand. Keep it unique across all structures.
- `<memory>`: the linked memory block (such as `cell1`).
- `<base>`: the starting address inside `<memory>`.
- `<size>`: the maximum capacity, occupying `[base, base+size)`.

LogicSugar tracks the current length in a single hidden variable:

- `__ls_lst_l_count`: the number of active elements in `l`. Its unset value is `0`, so a fresh list starts empty safely.

## Operations

Every list operation uses the `vector_*` family of functions:

| Function | Arguments | Returns | Notes |
| --- | --- | --- | --- |
| `vector_push_back(l, v)` | list, value | new count or -1 | full: returns -1 and leaves memory untouched |
| `vector_at(l, i)` | list, index | value or NaN | NaN when out of range |
| `vector_set(l, i, v)` | list, index, value | 1 / -1 | out of range leaves memory untouched and returns -1 |
| `vector_insert(l, i, v)` | list, index, value | 1 / -1 | shift right; full/out of range returns -1 |
| `vector_erase(l, i)` | list, index | removed value or NaN | shift left; out of range returns NaN |
| `vector_find(l, v)` | list, value | index or -1 | first match |
| `vector_size(l)` | list | element count | O(1) |

> Note: the editor menus and cards use the new names (e.g. `vector_push_back`); the old short names (e.g. `lappend`) still parse in existing saves, and new cards are always written with the new names.

For concise expressions, LogicSugar gives you familiar dot and bracket shorthands:

- `l[i]` and `l.get(i)` compile to `vector_at(l, i)`
- `l.find(v)` and `l.indexOf(v)` compile to `vector_find(l, v)`
- `l.size()`, `l.length()`, and `l.count()` compile to `vector_size(l)`

Notice the clean split between fast `O(1)` operations and `O(n)` operations:

| Speed tier | Operations | What happens in memory |
| --- | --- | --- |
| `O(1)` fast path | `vector_push_back`, `vector_at`, `vector_set`, `vector_size` | direct slot access or fixed-cost guard |
| `O(n)` linear work | `vector_insert`, `vector_erase`, `vector_find` | shifts elements right/left or scans from index `0` |

> Tip from experience: prefer `vector_push_back` when building up a list, and reserve `vector_insert` / `vector_erase` for small lists or infrequent updates where preserving exact order matters.

## Pitfalls

Watch out for these six details when working with `list`:

- **Out-of-range return conventions**: `vector_at` and `vector_erase` return `NaN` when `i` is out of range; `vector_set` and `vector_insert` return `-1` and leave memory untouched. Keep those two sentinel values (`NaN` vs. `-1`) straight when writing error checks.
- **Full-list behavior**: `vector_push_back` returns `-1` and leaves memory untouched when the list is full; `vector_insert` also returns `-1` whenever `count >= size`.
- **Compact storage invariant**: active elements always live in `[base, base+count)`. `vector_erase` shifts trailing elements left to close the gap, and `vector_insert` shifts trailing elements right to open a slot. Avoid writing past `base + count` directly in raw memory—let `vector_push_back` or `vector_insert` grow the list so `__ls_lst_l_count` stays accurate.
- **Volatile runtime state**: `__ls_lst_l_count` resets to `0` on world reload while the old numbers remain in `<memory>`. Starting empty is safe; to clear a list manually, reset its count.
- **Capacity bounds**: the reserved slice is `[base, base+size)`. Exceeding the memory block's capacity with `base + size` is a compile error.
- **Name uniqueness and overlaps**: keep the list name distinct from every other structure, and plan your address ranges carefully across modules since cross-module overlaps require manual tracking.

## Lowered mlog

Let's walk through the lowered `mlog` for `list l cell1 2 4` to see how LogicSugar handles bounds checks and injected helpers.

### Size

Reading the length copies `__ls_lst_l_count`:

```text
list l cell1 2 4
x = vector_size(l)
```

```text
op add x __ls_lst_l_count 0
```

### Indexed read

`vector_at(l, i)` uses a **branchless range guard** to verify `0 <= i < count`:

```text
x = vector_at(l, i)
```

```text
op lessThan _0 i 0
op lessThanEq _1 __ls_lst_l_count i
op or _2 _0 _1
op add _3 2 i
op add _4 _3 1
op mul _2 _2 _4
op sub _3 _3 _2
read x cell1 _3
```

Let's trace that together: `_2` becomes `1` whenever `i < 0` or `count <= i`. Adding `base` (`2`) gives `_3 = 2 + i`. If the index is valid (`_2 == 0`), `_3` stays `2 + i` and reads the right slot. If the index is out of range (`_2 == 1`), `_3 - (_3 + 1)` folds the address to `-1`, so `read` returns `NaN`.

### Append

`vector_push_back(l, 7)` calls the shared injected helper `__ls_builtin_lstappend`, writes the updated count back to `__ls_lst_l_count`, and copies it to `x`:

```text
x = vector_push_back(l, 7)
```

```text
funccall __ls_builtin_lstappend "cell1, 2, 4, __ls_lst_l_count, 7" __ls_lst_l_count
op add x __ls_lst_l_count 0
```

### Set

`vector_set(l, i, 5)` delegates the range check and write to `__ls_builtin_lstset`:

```text
x = vector_set(l, i, 5)
```

```text
funccall __ls_builtin_lstset "cell1, 2, __ls_lst_l_count, i, 5" x
```

`vector_insert` and `vector_erase` likewise call injected helpers that shift elements right or left to keep the `[base, base+count)` slice compact.

## Complexity

| Operation | Complexity | Notes |
| --- | --- | --- |
| vector_push_back / vector_at / vector_set / vector_size | O(1) | direct access or fixed guard |
| vector_insert / vector_erase | O(n) | elements shift |
| vector_find | O(n) | linear scan |

## Summary

A `list` gives you a compact, zero-gap sequence in `[base, base+count)` tracked by `__ls_lst_<name>_count`, with `O(1)` indexed reads, writes, and appends alongside `O(n)` ordered inserts, erases, and linear searches. Remember the `NaN` vs. `-1` return values, avoid writing past `base + count` manually, and keep `O(n)` shifts out of tight loops when possible.

**Quick check:**
1. You declare `list l cell1 2 4` and push three values (`10`, `20`, `30`). If you call `vector_erase(l, 0)`, which value is returned, and which memory addresses in `cell1` hold `20` and `30` afterward?
2. Why does `vector_at(l, 3)` return `NaN` on that same 3-element list even though address `5` (`2 + 3`) is inside the list's allocated capacity of 4?

Lists keep elements in insertion order, which means finding the smallest element takes an `O(n)` scan. When you always want the minimum value sitting right on top in `O(1)` peek time, head to the next chapter: [Min-heap](heap.md).

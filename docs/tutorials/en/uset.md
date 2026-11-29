# Unordered set (uset)

> [Tutorial index](README.md) | Previous: [Map](map.md) | Next: [List](list.md) | Chinese: [../uset.md](../uset.md)

Sometimes you just want to know whether a number is in your collection—tracking visited tiles, deduplicating unit IDs, or counting distinct visible targets—with zero extra payload attached. An **unordered set** (`uset`) uses the exact same open-addressing hash table as `map` while storing keys alone, cutting your memory footprint in half. In this chapter, we will look at how to declare a `uset`, how its single-array layout behaves, which functions and sugar helpers are available, what the lowered mlog looks like, and the gotchas to watch out for.

## Declaration

Here is the declaration card:

```text
uset <name> <memory> <base> <capacity>
```

For example, `uset s cell1 0 4` reserves `cell1` addresses `0..3`.

**Watch out** for the declaration keyword: always write `uset`, because `set` is a vanilla mlog opcode. And just like `map`, call `set_clear(s)` before first use—I **recommend** placing it right in your initialization guard so empty slots start out cleanly marked as `NaN`.

## Memory layout

A `uset` stores only the key area across `[base, base + capacity)`:

- **Hash function**: `hash = abs(key) % capacity` selects the starting slot.
- **Linear probing**: Collisions step forward slot by slot around the ring.
- **Empty slot marker**: Unused slots hold `NaN`.
- **Tombstone** deletion: Removing a member writes `NaN` into its slot, leaving all other elements untouched.

Because `uset` shares the same open-addressing strategy as `map`, hits usually resolve in a few probes, while misses and brand-new insertions scan the full table (`Theta(capacity)`). **Prefer** `uset` over `map` whenever you only need membership checks—you get the exact same semantics at half the memory cost.

## Functions

| Function | Arguments | Returns | Notes |
| --- | --- | --- | --- |
| `set_add(s, v)` | set, value | `1` / `-1` | success even if already present; `-1` when full or invalid |
| `set_contains(s, v)` | set, value | `1` / `0` | membership |
| `set_remove(s, v)` | set, value | `1` / `-1` | delete; `-1` when the member is missing |
| `set_size(s)` | set | element count | `O(capacity)` scan |
| `set_clear(s)` | set | `0` sentinel | writes `NaN` to every slot; `O(capacity)` |

> Note: the editor menus and cards use the new names (e.g. `set_add`); the old short names (e.g. `uadd`) still parse in existing saves, and new cards are always written with the new names.

Sugar aliases keep membership checks and counts concise:

- `s.has(v)` and `s.contains(v)` expand to `set_contains(s, v)`.
- `s.size()`, `s.length()`, and `s.count()` expand to `set_size(s)`.

## Lowered code

Just like `map`, every `uset` operation lowers to a `funccall` targeting an injected `__ls_builtin_uset*` helper. Let's trace a quick insertion:

```text
uset s cell1 0 4
x = set_add(s, 1)
```

```text
funccall __ls_builtin_usetadd "cell1, 0, 4, 1" x
```

And here are the remaining operations using the same `uset s cell1 0 4` declaration:

```text
x = set_contains(s, 1)    -> funccall __ls_builtin_usethas   "cell1, 0, 4, 1" x
x = set_remove(s, 1)      -> funccall __ls_builtin_usetdel   "cell1, 0, 4, 1" x
x = set_size(s)           -> funccall __ls_builtin_usetsize  "cell1, 0, 4" x
set_clear(s)              -> funccall __ls_builtin_usetclear "cell1, 0, 4" x
```

## Complexity

| Operation | Complexity | Notes |
| --- | --- | --- |
| `set_contains` / `set_remove` (hit), `set_add` (already present) | `O(1)` average, `O(capacity)` worst | linear probing from the hash slot to the value |
| `set_contains` / `set_remove` (miss) | `Theta(capacity)` | the probe only ends after scanning the whole table (`N >= capacity`); an empty slot / tombstone cannot stop it early |
| `set_add` (new value) | `Theta(capacity)` | must scan the whole table to rule out a duplicate, then write the first free slot |
| `set_size` | `O(capacity)` | counts non-empty slots |
| `set_clear` | `O(capacity)` | fills the key area |

**Watch out** for `Theta(capacity)` misses and new-value insertions here too. If you are querying mostly absent values every tick inside a tight loop, keep `capacity` compact so each full scan stays cheap.

## Pitfalls

- **Initialize with `set_clear(s)`**: Keys live directly in memory and persist across saves, with no hidden state variable. Always call `set_clear(s)` before first use and whenever you want a fresh set.
- **Finite numeric values only**: Comparison uses vanilla `equal` with about `1e-6` tolerance. Passing `NaN`, `+Inf`, or `-Inf` is rejected: `set_add` returns `-1`, `set_contains` returns `0`, and `set_remove` returns `-1`.
- **Duplicate inserts**: Calling `set_add` with a value already in the set returns `1` and leaves `set_size` unchanged.
- **Full tables and tombstones**: When full, `set_add` returns `-1`. Tombstone slots left behind by `set_remove` remain reusable for future insertions.
- **Capacity bounds**: A `uset` occupies `capacity` slots; placing `base + capacity` beyond the memory block causes a compile error.
- **Name and memory collisions**: **Avoid** colliding with other sets, maps, arrays/matrices, or user functions; cross-module memory overlaps are a known limitation.

## Summary

`uset` gives you a compact, key-only hash set over `[base, base + capacity)` using `NaN` empty/tombstone markers and linear probing. Remember to declare it with `uset`, initialize it with `set_clear(s)`, and keep `capacity` tight to control `Theta(capacity)` misses.

**Quick check:**
1. If you already added `42` to `s` and call `set_add(s, 42)` a second time, what does it return, and what happens to `set_size(s)`?
2. Why does `uset` save half the memory compared to `map`, and when would you still reach for `map`?

When you care about element order, indexed access, or pushing and popping sequences, continue on to [List](list.md).

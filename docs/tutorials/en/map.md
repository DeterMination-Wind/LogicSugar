# Map (hash map)

> [Tutorial index](README.md) | Previous: [Bitset](bitset.md) | Next: [Unordered set](uset.md) | Chinese: [../map.md](../map.md)

When you need to attach data to arbitrary numeric IDs—like per-unit cooldowns, building counters, item lookup tables, or sparse state dictionaries—a plain array runs out of room fast if your IDs jump around. A **hash map** solves that by pairing numeric keys with values inside a fixed slice of memory. In this chapter, we will cover how to declare a `map`, how its memory layout and probing mechanics work under the hood, which functions and sugar syntax you have available, what the lowered mlog looks like, and the performance and initialization traps you need to watch out for.

## Declaration

Let's start with the minimal declaration card:

```text
map <name> <memory> <base> <capacity>
```

For example, `map m cell1 0 4` claims addresses `0..7` in `cell1`—4 slots for keys and 4 slots for values.

Before you read or write a single entry, call `map_clear(m)` once to initialize the table. I strongly **recommend** putting `map_clear(m)` in your startup block right away. Uninitialized memory cells read as numeric `0`, so skipping initialization makes the table treat every empty slot as an occupied entry with key `0`.

## Memory layout

Under the hood, a `map` splits its `2 * capacity` memory slots into two contiguous halves:

```text
key area:   [base, base + capacity)
value area: [base + capacity, base + 2*capacity)
```

Now let's tighten up and trace how lookups and deletes actually work in those slots:

- **Hash function**: `hash = abs(key) % capacity` picks the starting slot in the key area.
- **Linear probing**: When a slot is already taken by another key, the lookup walks forward one slot at a time, wrapping around the whole ring.
- **Empty slot marker**: Every unused key slot holds `NaN`.
- **Tombstone** deletion: Calling `map_erase` writes `NaN` back into that key's slot. Surrounding entries stay right where they are, with no shifting and no rehashing.

That tombstone design keeps deletion simple, and it also shapes lookup speed. When we look up an existing key, a hit usually finishes in just a few probes. When we look up a missing key—or insert a brand-new key—probing scans the entire table from start to finish, because a deleted slot earlier in the ring could sit in front of the real entry further down. Keep that full-table scan in mind when choosing `capacity`.

## Functions

Here are all the operations you can call on a `map`:

| Function | Arguments | Returns | Notes |
| --- | --- | --- | --- |
| `map_set(m, k, v)` | map, key, value | `1` / `-1` | insert or update; `-1` when full or invalid key |
| `map_get(m, k)` | map, key | value or `NaN` | `NaN` when missing |
| `map_contains(m, k)` | map, key | `1` / `0` | membership |
| `map_erase(m, k)` | map, key | `1` / `-1` | delete; `-1` when the key is missing |
| `map_size(m)` | map | non-empty key count | `O(capacity)` scan |
| `map_clear(m)` | map | `0` sentinel | writes `NaN` to every key slot; `O(capacity)` |

> Note: the editor menus and cards use the new names (e.g. `map_set`); the old short names (e.g. `mapset`) still parse in existing saves, and new cards are always written with the new names.

You can also use the shorter dot/index sugar syntax in your LogicSugar code:

- `m[k]` and `m.get(k)` expand to `map_get(m, k)`.
- `m.has(k)` and `m.containsKey(k)` expand to `map_contains(m, k)`.
- `m.size()`, `m.length()`, and `m.count()` expand to `map_size(m)`.

**Prefer** the explicit `map_set` / `map_erase` calls when you want to check the `1` / `-1` return status (for example, to catch a full table), and use `m[k]` or `m.has(k)` for clean, readable reads.

## Lowered code

Every `map` operation lowers into a `funccall` to an injected `__ls_builtin_map*` helper. Let's look at a minimal insert first:

```text
map m cell1 0 4
x = map_set(m, 1, 10)
```

That compiles down to:

```text
funccall __ls_builtin_mapset "cell1, 0, 4, 1, 10" x
```

Here is how the rest of the operations lower with the same `map m cell1 0 4` declaration:

```text
x = map_get(m, 1)         -> funccall __ls_builtin_mapget   "cell1, 0, 4, 1" x
x = map_contains(m, 1)    -> funccall __ls_builtin_maphas   "cell1, 0, 4, 1" x
x = map_erase(m, 1)       -> funccall __ls_builtin_mapdel   "cell1, 0, 4, 1" x
x = map_size(m)           -> funccall __ls_builtin_mapsize  "cell1, 0, 4" x
map_clear(m)              -> funccall __ls_builtin_mapclear "cell1, 0, 4" x
```

When you pass an expression as an argument, LogicSugar evaluates it into a temporary variable first, then hands that temporary to the helper:

```text
x = map_set(m, 3, a + 1)
```

```text
op add _0 a 1
funccall __ls_builtin_mapset "cell1, 0, 4, 3, _0" x
```

## Complexity

| Operation | Complexity | Notes |
| --- | --- | --- |
| `map_get` / `map_contains` / `map_erase` (hit) | `O(1)` average, `O(capacity)` worst | linear probing from the hash slot to the key |
| `map_get` / `map_contains` / `map_erase` (miss) | `Theta(capacity)` | the probe only ends after scanning the whole table (`N >= capacity`); an empty slot / tombstone cannot stop it early |
| `map_set` (update existing key) | `O(1)` average, `O(capacity)` worst | probes to the key and updates its value slot |
| `map_set` (insert new key) | `Theta(capacity)` | must scan the whole table to rule out a duplicate, then write the first free slot |
| `map_size` | `O(capacity)` | counts non-empty keys |
| `map_clear` | `O(capacity)` | fills the key area |

**Watch out** for that `Theta(capacity)` cost on misses and new-key inserts. On a tight processor loop, oversized tables turn every cache miss into a long scan. I **recommend** sizing `capacity` close to the real upper bound of keys you expect, with just enough headroom to keep hits fast.

## Pitfalls

A few sharp edges can trip you up if you overlook them—I've been bitten by the first one more times than I'd like to admit:

- **Always initialize with `map_clear(m)`**: Keys and values live directly in memory and survive saves and reloads. LogicSugar leaves memory untouched on startup, so call `map_clear(m)` before first use and whenever you want a fresh table; otherwise uninitialized `0` slots register as valid key `0`.
- **Finite numeric keys only**: Keys must be finite numbers (`NaN`, `+Inf`, and `-Inf` are rejected, and strings are unsupported). When you pass an invalid key, `map_set` returns `-1`, `map_get` returns `NaN`, `map_contains` returns `0`, and `map_erase` returns `-1`. Key comparison uses vanilla `equal` with about `1e-6` tolerance.
- **Full tables and tombstone reuse**: When the table is full, `map_set` returns `-1` and leaves existing entries untouched. Slots cleared by `map_erase` become reusable tombstones for later inserts.
- **Object values on newer Mindustry builds**: Since v5, returns and value copies use `set`, preserving object values on Mindustry v160.1+ memory blocks. On older game versions where memory cells hold numbers only, store numeric IDs or coordinates.
- **Capacity bounds**: A `map` occupies `2 * capacity` slots; setting `base + 2*capacity` past the end of the memory block triggers a compile error.
- **Name and memory collisions**: **Avoid** reusing names across maps, sets, arrays/matrices, or user functions. Keep multiple maps on the same memory block in disjoint address ranges—cross-module overlaps are left unchecked at compile time.

## Summary

A `map` gives you a `2 * capacity`-slot hash table backed by a memory block, using `abs(key) % capacity` with linear probing and `NaN` markers for empty/tombstone slots. Always initialize it with `map_clear(m)` before first use, keep `capacity` right-sized to tame `Theta(capacity)` misses and new-key inserts, and stick to finite numeric keys.

**Quick check:**
1. You declare `map m cell1 0 16`, forget to call `map_clear(m)`, and immediately run `map_contains(m, 0)`. What does it return, and why?
2. Why does `map_set(m, newKey, val)` take `Theta(capacity)` even when the table only has two keys in it?

Next up, if you only need to track *whether* a numeric value is present and want to cut your memory footprint in half, head over to [Unordered set](uset.md).

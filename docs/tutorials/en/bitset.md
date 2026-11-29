# Bitset (bitset)

> [Tutorial index](README.md) | Previous: [Deque](deque.md) | Next: [Map](map.md) | Chinese: [../bitset.md](../bitset.md)

Suppose your factory logic needs to track 128 on/off switches, visited tiles, prime-sieve marks, or per-unit status flags. Storing one boolean per memory slot burns through two entire memory cells right away. A **bitset** solves that with **bit packing**: each memory slot holds 64 independent bits, so `words` slots pack `words * 64` booleans into a tiny footprint. In this chapter, we will declare a `bitset`, trace how a flat bit index maps to a word and bit mask, review every operation and caveat, and walk through the lowered `mlog`.

## Declaration

Here is the minimal declaration card for a `bitset`:

```text
bitset <name> <memory> <base> <words>
```

For example, `bitset bs cell1 0 2` reserves just two slots in `cell1` (addresses `0..1`) and gives you `2 * 64 = 128` boolean flags (indices `0..127`).

Let's break down the four parameters:

- `<name>`: the bitset identifier used in all calls and shorthands.
- `<memory>`: the linked memory block (such as `cell1`).
- `<base>`: the starting word address inside `<memory>`.
- `<words>`: the number of 64-bit memory slots to reserve. The occupied slice is `[base, base+words)`, giving `words * 64` total bits.

Whenever you pass a bit index `i`, LogicSugar converts it into a memory address and single-bit mask with four simple formulas:

```text
word = i / 64
bit  = i % 64
mask = 1 << bit
address = base + word
```

Bit `0` is the **least significant bit (LSB)** of word `0` (`1 << 0`). Cross-word ordering follows whatever access convention you choose in your own logic; LogicSugar keeps the mapping formula consistent everywhere.

## Operations

You have four functions to set, clear, read, and count bits:

| Function | Arguments | Returns | Notes |
| --- | --- | --- | --- |
| `bitset_set(b, i)` | bitset, index | 1 (even out of range) | set bit; out of range leaves memory untouched |
| `bitset_reset(b, i)` | bitset, index | 1 (even out of range) | clear bit; out of range leaves memory untouched |
| `bitset_test(b, i)` | bitset, index | 1 / 0 | read bit; out of range returns 0 |
| `bitset_count(b)` | bitset | number of set bits | scans all words; O(words) |

> Note: the editor menus and cards use the new names (e.g. `bitset_set`); the old short names (e.g. `bset`) still parse in existing saves, and new cards are always written with the new names.

LogicSugar also gives you clean shorthand expressions for reads and counts:

- `b[i]`, `b.test(i)`, and `b.get(i)` all compile to `bitset_test(b, i)`
- `b.count()` compiles to `bitset_count(b)`

## Pitfalls

Watch out for these five caveats before shipping your bitset logic:

- **Block capacity resolution**: `base + words` must fit inside the target block. LogicSugar resolves the block capacity from the actual block linked to `<memory>`. When a link cannot be resolved statically, it falls back to the name table (`cellN` -> 64, `bankN` / `worldN` -> 512) and labels the guessed capacity as **inferred**.
- **Out-of-range return values**: any negative index (`i < 0`) or index `>= words * 64` is out of range. Out-of-range `bitset_set` and `bitset_reset` leave memory untouched while still returning `1` (they are result-less cards in v5), whereas `bitset_test` returns `0`. Avoid using the return value of `bitset_set` or `bitset_reset` as a bounds check—validate `i` yourself if you need to detect out-of-range indices.
- **Bit ordering**: `bit = i % 64`, with bit `0` at `1 << 0`. Stay consistent with your own index-to-flag convention across reads and writes.
- **Hot-loop performance for `bitset_count`**: `bitset_count(b)` loops over every word (`O(words)`). Avoid calling it every tick inside a hot condition; prefer caching the count or only recomputing it when flags actually change.
- **Disjoint memory ranges**: the bitset occupies `[base, base+words)`. Overlapping ranges with other structures require manual planning, as the compiler allows multiple structures to share a memory block.

> Author note: a bitset has zero hidden state variables—every bit lives directly in `<memory>`. That makes it naturally resilient across reloads as long as your memory block stays intact.

## Lowered mlog

Let's walk through the lowered `mlog` for `bitset bs cell1 0 2` to see how LogicSugar keeps bit writes branchless and safe.

### Set, clear, and test

Here is `bitset_set(bs, i)`:

```text
bitset bs cell1 0 2
x = bitset_set(bs, i)
```

```text
op idiv _0 i 64
op mod _1 i 64
op shl _2 1 _1
op greaterThanEq _3 i 0
op lessThan _4 i 128
op land _5 _3 _4
op mul _2 _2 _5
op mul _0 _0 _5
op add _6 0 _0
read _7 cell1 _6
op or _7 _7 _2
funccall __ls_builtin_bwrite "cell1, _6, _7" x
```

Let's trace the branchless guard together:

1. `_0` and `_1` compute the word offset (`i // 64`) and bit offset (`i % 64`), and `_2` builds `1 << bit`.
2. `_3`, `_4`, and `_5` check `0 <= i < 128`.
3. When `i` is out of range, `_5` is `0`, multiplying both the mask `_2` and word offset `_0` by `0`. The read-modify-write (`_7 | 0`) becomes a harmless no-op on word `0`, and the shared write-back helper `__ls_builtin_bwrite` still returns `1`.

Clearing (`bitset_reset`) follows the same structure, using `op not` followed by `op and` to clear the masked bit. Testing (`bitset_test`) ends with `op and _8 _7 _2` and `op notEqual x _8 0` to produce a clean `1` or `0`.

### Count

Counting all set bits delegates the word scan to the shared builtin `__ls_builtin_bitcount`:

```text
x = bitset_count(bs)
```

```text
funccall __ls_builtin_bitcount "cell1, 0, 2" x
```

## Complexity

| Operation | Complexity | Notes |
| --- | --- | --- |
| bitset_set / bitset_reset / bitset_test | O(1) | a few op/read/funccall lines |
| bitset_count | O(words) | one loop per memory slot |

## Summary

A `bitset` packs `words * 64` boolean flags into `[base, base+words)` with `O(1)` bit set, reset, and test operations plus an `O(words)` population count. Keep `bitset_count` out of hot tick conditions, remember that out-of-range `bitset_set`/`bitset_reset` still return `1` while leaving memory untouched, and keep your memory slices disjoint.

**Quick check:**
1. For `bitset bs cell1 0 2`, which memory address and bit position (`0..63`) does `bitset_test(bs, 65)` inspect?
2. Why does `bitset_set(bs, 200)` leave `cell1` unchanged even though it still executes `funccall __ls_builtin_bwrite`?

Bitsets shine when your keys are dense integers `0..N-1`. What if you need to look up values by arbitrary keys—like mapping an item ID or unit ID to a custom number? That brings us to [Map](map.md).

# Combined memory (span)

> [Tutorial index](README.md) | Previous: [Chain](chain.md) | Chinese: [../span.md](../span.md)

## Overview

A **combined memory span** (`span`) stitches several equal-sized `cell`, `bank`, or `world` blocks into **one contiguous logical address space**. Whenever a single 64-slot cell runs out of room — for a wide buffer, a row-block matrix, or any table where you want to skip writing `i / 64` and `i % 64` by hand — `span` handles the block routing automatically. It moves zero data: at compile time it converts each logical address into "which block + which slot inside it," and hands the combined logical capacity `N * C` to the range checks of arrays, matrices, and containers. In this chapter, we will declare a span, check its capacity rules, walk through its lowered `select` chain, and review its exact boundaries.

## Declaration

Let's start with a minimal two-cell span and read from logical index `i`:

```text
span big "cell1 + cell2"
read x big i
```

The general declaration card syntax is:

```text
span <name> "<cell1 + cell3 + cell2>"
```

Inside the LogicSugar editor, the card displays as a single expression: `mem = cell1 + cell3 + cell2`. Here is how each part behaves:

- **Ordered concatenation**: the `+` sign means **concatenate in written order** — it is pure layout syntax and emits zero `op` instructions.
- **Logical address layout**: the first block owns addresses `0 .. C - 1`, the second starts at `C`, the third at `2C`, and so on (where `C` is the per-block capacity).
- **Block count and uniform size**: list at least two blocks (any count from 2 upward works), and keep every block at the exact same capacity; mixed sizes trigger a compile error.
- **Drop-in memory name**: use `mem` directly in `read x mem i` / `write v mem i`, or pass it into the `memory` field of an `array`, `matrix`, `stack`, `queue`, `deque`, `bitset`, `map`, `uset`, `list`, `heap`, or `chain` card — for example `array buf big 0 128`.

LogicSugar resolves per-block capacity `C` in strict priority order:

1. **Linked block first**: checks the block the variable is **actually linked to in the processor** (`memoryCapacity`, so a `world-cell` counts its real 512 slots).
2. **Name fallback second**: only when no link resolves does it fall back to the name table (`cellN` = 64, `bankN` / `worldN` = 512 — the same table used by every other card).
3. **Definite divisor required**: a name that resolves nowhere and matches no link pattern triggers a compile error, because addressing needs an exact divisor `C`.

## Pitfalls

Before wiring spans across your processor, watch out for these key rules and boundaries:

- **Equal capacities strictly enforced**: every block in a `span` must share the same slot count. `cell1 + cell2` (`64 + 64`) compiles cleanly, while `cell1 + bank1` (`64 + 512`) raises a compile error.
- **Avoid shadowing links or symbols**: choose a fresh span name — avoid `cell1`, `bank1`, `world1`, or any existing `array`, `matrix`, or function name.
- **Pure address alias**: a span moves zero data. Values stay physically inside their individual blocks, and save/map round trips preserve that exact physical layout.
- **Direct access vs. subscript sugar**: if you only want to address multiple blocks as one range, declaring the `span` and calling `read` / `write` is all you need. To unlock `buf[i]` subscript sugar, pair it with `array buf big 0 <size>` (`size <= N*C`).
- **Single-block scope of injected builtins**: every `__ls_builtin_*` helper other than `spanread` / `spanwrite` — including `array_sum`, `array_sort`, container pushes, bitset set/reset/count, and all `map_*` / `set_*` / `vector_*` / `heap_*` / `chain_*` operations — targets a single memory block and is rejected at compile time if passed a `span` name. Stick to direct `read` / `write` or `array` / `matrix` indexing on spans.
- **Reopening a save**: the `span` card lives strictly inside the Sugar carrier, so plain mlog stays plain mlog. An `Expr` card using `buf[i]` restores through the carrier via its `# @ls-expr-card` comment marker: a variable index restores from the multi-line address chain fold, while a constant index compiles to a single `read` that relies on that marker to separate it from a vanilla `read` on the same cell (the declaration card leaves raw lines untouched). Single-line subscript cards saved by `≤5.7.1` carry no marker and reopen as vanilla `read`/`write` blocks (with an identical compiled program); drag in a fresh `Expr` card to restore the Sugar card.
- **Multiplayer ready**: the compiled output consists exclusively of vanilla `op`, `select`, `read`, and `write` instructions, so other players need zero mods.

## Lowering

Let's inspect the exact vanilla mlog generated for our two-cell example (`C = 64`):

```text
span big "cell1 + cell2"
read x big i
```

```text
op idiv __ls_span_q i 64
op mod __ls_span_r i 64
select __ls_span_b equal __ls_span_q 0 cell1 0
select __ls_span_b equal __ls_span_q 1 cell2 __ls_span_b
read x __ls_span_b __ls_span_r
```

Reading this step by step:

1. `op idiv __ls_span_q i 64` computes the floor quotient to pick which block owns index `i`.
2. `op mod __ls_span_r i 64` computes the local slot offset inside that block.
3. The `select` chain maps the block index (`0` or `1`) to the actual linked block variable (`cell1` or `cell2`).
4. The final `read` (or `write`) accesses `__ls_span_b` at slot `__ls_span_r`.

Three practical behaviors worth remembering:

- **Constant folding**: constant addresses fold completely at compile time — `read x big 70` lowers directly to `read x cell2 6`.
- **Safe out-of-range handling**: if `i` is negative or `>= N*C`, no `select` branch matches, so `__ls_span_b` stays numeric `0` (the null building). The `read` yields nothing and any `write` is silently dropped, matching vanilla out-of-range `read`/`write` behavior.
- **Predictable instruction cost**: every variable-index access emits a fixed `N + 3` instructions. You trade a handful of fixed addressing instructions to eliminate manual quotient/remainder routing across blocks.

## Complexity

| Operation | Complexity |
| --- | --- |
| constant `read` / `write` | `O(1)`, one instruction (folded at compile time) |
| variable `read` / `write` | `O(1)`, fixed `N+3` instructions (`N` = block count) |

When you layer an `array`, `matrix`, or supported container on top of a span, its algorithmic complexity stays the same — each memory access simply carries those `N + 3` addressing instructions.

## Summary

- Use `span <name> "<block1 + block2 + ...>"` to combine two or more equal-capacity memory blocks into one logical address range of size `N * C`.
- Pair a `span` with `array` or `matrix` whenever you want `buf[i]` or `m[i][j]` indexing across multiple cells, and remember that constant indices fold to a single instruction.
- Keep injected `__ls_builtin_*` helpers (`array_sum`, `array_sort`, container builtins) on single memory blocks, and use direct `read`/`write` or `array`/`matrix` indexing on spans.

**Quick check**:
1. Given `span big "cell1 + cell2 + cell3"` (each 64 slots), which physical block and slot does `read x big 130` fold to?
2. How many mlog instructions does a variable-index `read x big i` emit on that 3-block span?

That wraps up the memory and data-structure track! Jump back to the [Tutorial index](README.md) anytime for the full selection guide, or pivot to fleet automation next with [Unit classification](unit-classification.md) and [Unit control](unit-control.md).

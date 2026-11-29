# Array (array)

> [Tutorial index](README.md) | Next: [Array bulk ops](array-bulk.md) | Chinese: [../array.md](../array.md)

## Overview

An **array** (`array`) is a named window over a contiguous range of memory slots that gives you instant random read and write access via `buf[i]`. Whenever your processor needs counter arrays, ring buffers, or lookup tables, calculating raw offsets like `10 + i` by hand gets tedious and error-prone fast. In this chapter, we will declare an array, walk through its fields and expression forms, flag the most common pitfalls, and inspect the exact vanilla mlog instructions it lowers into.

## Declaration

Let's start with the smallest working setup. Suppose you want an 8-slot buffer at the start of `cell1` and want to read slot 3:

```text
array buf cell1 0 8
x = buf[3]
```

The general declaration card syntax looks like this:

```text
array <name> <memory> <base> <size>
```

Here is what each field does:

| Field | Meaning |
| --- | --- |
| `name` | array name used in expressions, for example `buf` |
| `memory` | memory block variable, for example `cell1` or `bank1` |
| `base` | starting physical address, non-negative integer literal |
| `size` | element count, positive integer literal |

In our minimal example, `array buf cell1 0 8` maps `buf[0]..buf[7]` straight onto physical addresses `0..7`. Because the declaration card is pure compile-time metadata, it emits zero mlog lines.

Need more room than a single block holds? You can pass a `span` name into the `memory` field to combine several equal-sized blocks into one logical address space. Pair `span big "cell1 + cell2"` with `array buf big 0 128` and your `buf[i]` expressions keep working unchanged: the logical limit becomes `N*C`, and `SpanAccess` translates each access into "which block + which slot" automatically — see [Combined memory (span)](span.md).

## Expression forms

Once `buf` is declared, you have three clean ways to interact with it inside `Expr` cards:

| Form | Meaning | Result |
| --- | --- | --- |
| `buf[i]` | read index `i` | `null` when out of range (`v160.1+`; legacy `NaN`) |
| `buf[i] = expr` | write index `i` | no write when out of range |
| `len(buf)` | compile-time length | the literal `size` |

The index `i` can be any expression. Literal indices fold completely at compile time for zero address math, while variable indices compute the physical address at runtime.

## Pitfalls

Before we look at the generated mlog, watch out for these traps — I've seen plenty of experienced logic builders lose ten minutes to them:

- **Out-of-range indices**: literal out-of-range indices (like `buf[8]` on a size-8 array) are caught immediately as compile errors. Variable out-of-range reads return `null` (`Mindustry v160.1+`; legacy `NaN`), and out-of-range writes become silent no-ops in strip mode. In debug assert builds, LogicSugar inserts `assertBounds` right before the `read` / `write`. Always guard dynamic indices yourself when correctness matters.
- **Fixed compile-time layout**: both `base` and `size` must be integer literals, and the array length stays fixed at runtime.
- **Linked block capacity wins**: capacity is resolved from the memory block that `memory` is **actually linked to**; only when no link can be resolved does the fallback name table apply (`cellN` = 64, `bankN` / `worldN` = 512 — remember that a `world-cell` links as `cellN` while holding 512, and the linked block wins). Pushing `base + size` past capacity triggers a compile error, and any guessed capacity is clearly labelled as `inferred` in the message.
- **Name collisions**: keep array names distinct from other arrays, matrices, and user functions. Cross-module overlaps remain a known limitation and stay unchecked automatically, so plan your address ranges carefully across modules.
- **Numeric slots only**: memory cells store numbers. If you need to store unit or building info, extract numeric values with `sensor` / `op` first — see the [Architecture overview](../../architecture.md) for the memory object storage note.
- **Undeclared `x[i]` behavior**: when a program has zero array declarations, `x[i]` falls back to a plain `read x i`. The moment any `array` is declared in the program, indexing an undeclared name becomes an unknown-array compile error.
- **Shared names with other containers**: if an `array` shares a name with a `list`, `bitset`, or `chain`, `x[i]` resolves as an array first. Avoid relying on cross-module duplicate names — give every structure its own clear identifier.

## Lowering

Let's walk through what LogicSugar actually emits for each array operation. Every snippet below is written in Sugar source form (matching what lives inside the declaration card and `Expr` card). You can paste these lines straight into a processor's code field: the declaration line imports as a card, and a line like `x = buf[3]` imports directly as an `Expr` card.

> **Identity and reopen**: a declaration card leaves the identity of vanilla `read`/`write` blocks on the same cell untouched — `read x cell1 3` reopens as an `x = buf[3]` `Expr` card specifically when the `# @ls-expr-card x "buf[3]"` comment marker sits below it. Single-line subscript cards saved by `≤5.7.1` carry no marker and reopen as vanilla `read`/`write` blocks: the saved product is byte-identical and keeps running fine; simply drag in a fresh `Expr` card with `buf[3]` if you want the Sugar card back.

**1. Literal index** — folds straight to the physical slot:

```text
array buf cell1 0 8
x = buf[3]
```

```text
read x cell1 3
```

**2. Variable index with non-zero base** — emits one `op add` to offset by `base`:

```text
array buf cell1 10 8
x = buf[i]
```

```text
op add _0 10 i
read x cell1 _0
```

**3. Variable index with base `0`** — skips the addition completely and uses `i` as the address directly (prefer `base = 0` for your hottest array if you are pinching instructions):

```text
read x cell1 i
```

**4. Indexed write** — offsets `base` (when non-zero) and emits `write`:

```text
array buf cell1 10 8
buf[i] = 5
```

```text
op add _0 10 i
write 5 cell1 _0
```

**5. Compile-time length** — `len(buf)` folds straight into the literal `8`:

```text
array buf cell1 0 8
x = len(buf)
```

As an expression statement, the compiled output is simply:

```text
set x 8
```

## Complexity

| Operation | Complexity |
| --- | --- |
| read `buf[i]` | `O(1)`, one `read` |
| write `buf[i]` | `O(1)`, one `write` |
| `len(buf)` | `O(1)`, compile-time constant |

## Summary

- Use `array <name> <memory> <base> <size>` whenever you want clean, zero-overhead random access to a contiguous block of numeric memory.
- Prefer `base = 0` for your most frequently indexed array to save one `op add` on every variable-index access.
- Watch out for variable out-of-range indices (`null` on `v160.1+`, silent no-op writes) and avoid name collisions across modules.

**Quick check**:
1. Suppose you declare `array scores cell1 16 10`. What physical address does `scores[4]` fold to, and how many mlog instructions does `x = scores[4]` emit?
2. Why does `x = scores[i]` emit one extra instruction compared to an array declared at `base = 0`?

Now that you can read and write individual slots cleanly, what happens when you need to sum, sort, or search an entire array at once? Head over to [Array bulk ops](array-bulk.md) next to let LogicSugar's built-in routines do the heavy lifting for you.

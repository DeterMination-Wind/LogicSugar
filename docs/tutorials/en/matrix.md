# Matrix (matrix)

> [Tutorial index](README.md) | Previous: [Array bulk ops](array-bulk.md) | Next: [Record](record.md) | Chinese: [../matrix.md](../matrix.md)

## Overview

A **matrix** (`matrix`) is a 2-D table backed by a contiguous block of memory, giving you clean `m[i][j]` syntax for tile grids, game boards, unit formation tables, and row/column lookups. Under the hood, LogicSugar flattens it in **row-major order** using a compile-time address formula, so you get two-dimensional readability with zero manual `i * cols + j` math. In this chapter, we will declare a matrix, walk through its indexing rules, flag the key pitfalls, and inspect the exact vanilla mlog instructions it generates.

## Declaration

Let's start with a compact 2-row by 3-column grid stored at the beginning of `cell1`:

```text
matrix m cell1 0 2 3
x = m[1][2]
```

The general declaration card syntax is:

```text
matrix <name> <memory> <base> <rows> <cols>
```

Here is what each field sets:

| Field | Meaning |
| --- | --- |
| `name` | matrix name used in expressions, for example `m` |
| `memory` | memory block (or `span`) variable, for example `cell1` or `bank1` |
| `base` | starting physical address, non-negative integer literal |
| `rows` | number of rows, positive integer literal |
| `cols` | number of columns, positive integer literal |

In our minimal example, `matrix m cell1 0 2 3` has 2 rows by 3 columns and occupies addresses `[0, 6)`. Like all declaration cards, it is pure compile-time metadata and emits zero mlog lines.

## Expression forms

Once declared, you read and write cells using double-bracket indexing:

| Form | Meaning |
| --- | --- |
| `m[i][j]` | read row `i`, column `j` |
| `m[i][j] = expr` | write row `i`, column `j` |

LogicSugar translates coordinates into a flat slot using the **row-major address formula**:

```text
physical address = base + i * cols + j
```

> **Identity and reopen**: a constant subscript such as `x = m[1][2]` compiles to a single `read`, byte-identical to a vanilla `read` block on the same cell. The card's `# @ls-expr-card x "m[1][2]"` comment marker identifies it on reopen, while the `matrix` declaration card leaves raw `read` lines untouched. Single-line subscript cards saved by `≤5.7.1` carry no marker and reopen as vanilla `read`/`write` blocks (with a byte-identical compiled program); drag in a fresh `Expr` card whenever you want the Sugar card back.

## Pitfalls

Watch out for these common slip-ups when working with 2-D grids:

- **Always supply both indices**: a matrix requires two indices. Writing `m[i]` reports that a matrix needs two indices, and writing `m[i][j][k]` reports that an array accepts one index.
- **Bounds checking**: literal out-of-range rows or columns trigger compile errors immediately. Variable indices skip runtime bounds checks: out-of-range reads return `NaN` (`null` in Mindustry `v160.1+`) and out-of-range writes become silent no-ops. Always clamp or check dynamic `i` and `j` values first.
- **Compute total size with `rows * cols`**: `len()` applies exclusively to 1-D arrays. Whenever you need a matrix's element count, use `rows * cols` directly.
- **Row-major traversal order**: the slot right after `m[i][j]` is `m[i][j + 1]`, stepping to `(i + 1, 0)` at the end of each row. Array bulk operations (`array_sum`, `array_fill`, `array_copy`, etc.) flatten matrices in this exact row-major order.
- **Capacity resolution**: pushing `base + rows * cols` past the memory block's capacity triggers a compile error. Capacity comes from the block `memory` is **actually linked to**; only when a link cannot be resolved does the fallback name table apply (`cellN` = 64, `bankN` / `worldN` = 512), with guessed capacities labelled as `inferred`.
- **Unique names**: keep matrix names distinct from arrays, other matrices, and user functions. Cross-module overlaps remain a known limitation.

## Lowering

Let's trace what LogicSugar emits for literal vs. variable coordinates.

**1. Literal indices** — fold completely at compile time (`0 + 1*3 + 2 = 5`):

```text
matrix m cell1 0 2 3
x = m[1][2]
```

```text
read x cell1 5
```

Other literal folds follow the same math: `m[0][0]` folds to address `0`, and `m[1][0]` folds to address `3`.

**2. Variable indices with `base = 0`** — emits two arithmetic ops (`mul` and `add`) before `read`:

```text
matrix m cell1 0 2 3
x = m[i][j]
```

```text
op mul _0 i 3
op add _0 _0 j
read x cell1 _0
```

**3. Variable indices with a non-zero `base`** — adds one extra `op add` for the base offset (prefer `base = 0` for your hottest grid if you want to save an instruction per access):

```text
matrix m bank1 10 2 3
x = m[i][j]
```

```text
op mul _0 i 3
op add _0 _0 j
op add _0 10 _0
read x cell1 _0
```

**4. Literal write** — folds the address straight into `write`:

```text
matrix m cell1 0 2 3
m[1][2] = 5
```

```text
write 5 cell1 5
```

## Complexity

| Operation | Complexity |
| --- | --- |
| read `m[i][j]` | `O(1)`, folded address or 2 ops |
| write `m[i][j]` | `O(1)` |

## Summary

- Use `matrix <name> <memory> <base> <rows> <cols>` for any 2-D grid or table backed by a memory block.
- Remember the row-major formula `base + i * cols + j`, and prefer `base = 0` for frequently accessed grids to avoid an extra `op add`.
- Always pass two indices, validate dynamic coordinates yourself, and compute element counts with `rows * cols`.

**Quick check**:
1. For `matrix board cell1 8 4 5`, what physical address does `board[2][3]` fold to?
2. If you run `array_fill(board, 0)` on that same matrix, how many total slots get overwritten?

Memory blocks are great for grids and sequences, while sometimes you just want a lightweight bundle of named fields — like a unit's `hp`, `x`, and `y` — without spending a single memory cell. Let's look at [Record](record.md) next.

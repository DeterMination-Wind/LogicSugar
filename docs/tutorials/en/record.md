# Record (record)

> [Tutorial index](README.md) | Previous: [Matrix](matrix.md) | Next: [Stack](stack.md) | Chinese: [../record.md](../record.md)

## Overview

A **record** (`record`) is a compile-time struct that packs up to 8 related values under one clean object name — think unit stats (`hp`, `mp`, `x`, `y`), factory recipe parameters, or multiple return values from a helper routine. Every field lowers straight into an ordinary mlog processor variable with `O(1)` access and zero memory-cell usage. In this chapter, we will declare a record, walk through its token rules and dot-access syntax, highlight the traps to avoid, and inspect the lowered `set` instructions.

## Declaration

Let's start with a minimal two-field record and read one of its fields:

```text
record p f1 f2 ~ ~ ~ ~ ~ ~
x = p.f1
```

The declaration card always uses the following fixed-width layout:

```text
record <name> <f1> <f2> ... <f8>
```

Keep these four declaration rules handy:

| Rule | Detail |
| --- | --- |
| Field count | at least `1`, at most `8` |
| Empty slots | use `~`; the card always has `10` tokens |
| Field names | match `[A-Za-z_][A-Za-z0-9_]*`, case-sensitive |
| Reserved prefix | keep the record name and all field names free of the `__ls_` prefix |

For example, `record p hp mp x y ~ ~ ~ ~` defines four ordinary variables behind the scenes: `p_hp`, `p_mp`, `p_x`, and `p_y`. Just like every other declaration card, `record` is compile-time metadata and emits zero mlog instructions.

## Member access

Once declared, access fields with familiar dot syntax:

| Form | Meaning | Lowered |
| --- | --- | --- |
| `p.hp` | read field | `set <result> p_hp` |
| `p.hp = expr` | write field | compile `expr`, then `set p_hp <value>` |

Because each field compiles to a regular processor variable (`p_hp`, `p_mp`, etc.), all of your fields show up right inside Mindustry's in-game variable list — super handy when you are debugging live logic!

## Pitfalls

Records feel effortless, so keep an eye on these six boundaries:

- **Processor-local lifetime**: record fields live in ordinary processor variables, so reloading the processor resets them to `0`/`NaN`. Whenever you need values to survive saves or reloads, write them into a memory block or reach for `map` / `list`.
- **Case-sensitive field names**: `p.F1` and `p.f1` are distinct names. Accessing an undeclared or mistyped field immediately raises a compile error, catching typos before your code ever hits the processor.
- **8-field cap**: each record holds up to 8 fields. For larger bundles, split them into two logical records (for example `unit_pos` and `unit_stat`) or switch to an `array` / `list`.
- **Naming collisions**: generated field variables follow the `name_field` pattern, so make sure `name_field` stays distinct from your arrays, matrices, functions, and other record fields.
- **Clean separation from `sensor`**: record expansion activates strictly when the base name matches a declared `record`. Dot expressions on other bases — such as `unit.health` — continue through the vanilla `sensor` path. On a declared record, an unknown member triggers a compile-time typo error directly.
- **Flat scalar fields**: records store flat scalar values directly. If you need nested or hierarchical structures, combine separate records, arrays, or a `chain`.

## Lowering

Let's walk through how reads, combined expressions, and writes lower into plain `set` and `op` instructions.

**1. Reading a field**:

```text
record p f1 f2 ~ ~ ~ ~ ~ ~
x = p.f1
```

```text
set x p_f1
```

**2. Combining two fields in one expression**:

```text
x = p.f1 + p.f2
```

```text
set _0 p_f1
set _1 p_f2
op add x _0 _1
```

**3. Writing constants and computed expressions**:

```text
record p f1 f2 ~ ~ ~ ~ ~ ~
p.f1 = 5
p.f2 = a + 1
```

```text
set p_f1 5
op add _0 a 1
set p_f2 _0
```

Notice how readable the lowered output stays — every field maps 1-to-1 to `p_f1` and `p_f2` with zero memory `read`/`write` overhead.

## Complexity

| Operation | Complexity |
| --- | --- |
| read `p.f1` | `O(1)`, one `set` |
| write `p.f1 = v` | `O(1)`, one `set` |

## Summary

- Use `record <name> <f1> ... <f8>` (filling unused slots with `~`) to group up to 8 related variables under clean `obj.field` syntax with zero memory-cell cost.
- Remember that record fields reset on processor reload and stay flat (scalar values only).
- Rely on compile-time field checking to catch typos on declared records while vanilla `sensor` expressions like `unit.health` keep working seamlessly.

**Quick check**:
1. How many `~` placeholders do you need in a `record` declaration with 3 fields (`x`, `y`, `active`)?
2. You need to keep a target unit's `x`, `y`, and `hp` persistent across a processor reload. Should you store them in a `record` or in a memory-backed `array`?

With arrays, matrices, and records under your belt, we are ready to step into dynamic data structures. Up next is [Stack](stack.md), where we build our first last-in, first-out (LIFO) container.

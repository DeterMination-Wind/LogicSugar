# Unit classification (`unit_family` / `unit_tier` / `unit_planet`)

> Back to the [tutorial index](README.md) · See also [architecture](../../architecture.md), "Expression subsystem"

When you write logic that commands a mixed fleet, you often need to ask simple questions about whatever unit you just bound: which factory line built it, what tech tier it sits at, and which planet's tech tree it belongs to. LogicSugar gives you three built-in helpers—`unit_family`, `unit_tier`, and `unit_planet`—to answer those questions cleanly in expressions and conditions. In this chapter, we will look at how each helper works, which `@__` constants pair with them, how much instruction budget they take, and where their boundaries sit.

## Purpose

Reach for these getters whenever your processor needs to sort or filter units by their factory origin, tech level, or home planet:

- Filter units coming out of `unitfor` or `unitbind` (for example, commanding only Serpulo air units).
- Pick upgrade targets, escorts, or abilities based on tier.
- Keep Serpulo and Erekir unit logic cleanly separated.

All three helpers are **expression intrinsics**: the compiler expands them at compile time into ordinary `sensor` and `op` instructions, so the compiled output is plain vanilla mlog that runs identically in single player and on multiplayer servers. Always call them as functions and pass a **unit** obtained from `unitbind` or `unitfor`. Avoid passing a unit type or a building—Mindustry has no runtime sensor to distinguish a unit type, and block logic IDs share the same numbering space, so passing a building can quietly return a plausible-looking non-zero value.

## Quick examples

```text
f = unit_family(u)          # 0..8
t = unit_tier(u)            # 1..5, 0 = unknown
p = unit_planet(u)          # 1 Serpulo / 2 Erekir, 0 = unknown
```

With a condition card switched to **Expr mode** (source form `expr "..."`), you can compare the result directly against LogicSugar's built-in constants:

```text
unit_family(u) == @__AIR__
unit_tier(u) == @__T5__
unit_planet(u) == @__EREKIR__
```

Drop expressions like these straight into the **Expr mode** field of an `if` condition card in the editor—you never need to hand-write the underlying structural source.

## Family (`unit_family`)

| Value | Constant | Family | Vanilla logic ids | Examples (v160) |
| --- | --- | --- | --- | --- |
| 0 | `@__UNKNOWN__` | unknown | — | modded / future units, `null` |
| 1 | `@__GROUND__` | Serpulo ground factory | 0..14 | `dagger..reign` (attack), `nova..corvus` (support), `crawler..toxopid` (legs) |
| 2 | `@__AIR__` | Serpulo air factory | 15..24 | `flare..eclipse` (attack), `mono..oct` (support) |
| 3 | `@__NAVAL__` | Serpulo naval factory | 25..34 | `risso..omura` (attack), `retusa..navanax` (support) |
| 8 | `@__CORE__` | core units | 35..37 | alpha, beta, gamma |
| 4 | `@__TANK__` | Erekir tank fabricator | 38..42 | stell, locus, precept, vanquish, conquer |
| 5 | `@__MECH__` | Erekir mech fabricator | 43..47 | merui, cleroi, anthicus, tecta, collaris |
| 6 | `@__SHIP__` | Erekir ship fabricator | 48..52 | elude, avert, obviate, quell, disrupt |
| 7 | `@__SUPPORT__` | Erekir core support | 53..55 | evoke, incite, emanate |

Here, **family** refers strictly to the vanilla factory and tech-tree branch where the unit is produced. Inside each family, every run of five consecutive logic IDs forms an independent T1..T5 production line (Serpulo ground has attack, support, and legs; air and naval each have two lines). Because multiple lines share the same family, combining `unit_family` and `unit_tier` can match more than one unit—for example, `@__GROUND__` plus `@__T5__` matches `reign`, `corvus`, and `toxopid`. Whenever you need an exact unit match, prefer checking `u.type.Name` or `u.type.id`.

## Tier (`unit_tier`)

- Serpulo: `id % 5 + 1` (`0..37`).
- Erekir: `(id - 38) % 5 + 1` (`38..55`).
- Unknown / modded / out of range: `0`.

Here, **tier** measures a unit's tech level inside its own production line. The constants `@__T1__` through `@__T5__` map to `1..5`, while `0` always signals an unknown unit.

## Planet (`unit_planet`)

| Value | Constant | Range |
| --- | --- | --- |
| 1 | `@__SERPULO__` | logic id 0..37 |
| 2 | `@__EREKIR__` | logic id 38..55 |
| 0 | `@__UNKNOWN__` | anything else (modded / future / `null`) |

`unit_planet` reads the **unit type's logic ID**, so it tells you which planet's tech tree the unit belongs to. Bringing a Serpulo unit onto an Erekir map keeps its logic ID unchanged, so `unit_planet` still reports `@__SERPULO__`.

## Constants

LogicSugar provides named constants under its reserved `@__` prefix. Matching is case-insensitive, so `@__air__` works identically to `@__AIR__`:

| Constant | Value | Purpose |
| --- | --- | --- |
| `@__UNKNOWN__` | 0 | unknown family / planet / tier |
| `@__GROUND__` | 1 | ground family |
| `@__AIR__` | 2 | air family |
| `@__NAVAL__` | 3 | naval family |
| `@__TANK__` | 4 | tank family |
| `@__MECH__` | 5 | mech family |
| `@__SHIP__` | 6 | ship family |
| `@__SUPPORT__` | 7 | support family |
| `@__CORE__` | 8 | core family |
| `@__T1__` .. `@__T5__` | 1..5 | unit tier |
| `@__SERPULO__` | 1 | Serpulo |
| `@__EREKIR__` | 2 | Erekir |
| `@__EPS__` | `1e-6` | vanilla comparison tolerance |
| `@__TILESIZE__` | 8 | world units per tile |
| `@__TICKS_PER_SECOND__` | 60 | ticks per second |
| `@__SECONDS_PER_TICK__` | `1/60` | seconds per tick |

The compiler replaces every `@__` constant with its literal number at compile time, so these constants consume zero runtime variables. Any unregistered `@__...` name triggers a compile error right away, catching typos before your code ever hits a processor.

> **Cross-version sharing:** `@__` constants and the three getters live in Sugar source and expression conditions. An older LogicSugar release treats `@__` as an ordinary variable (and may flag a getter call as an unknown function), whereas the compiled processor output is plain vanilla mlog and runs anywhere. Sharing the compiled output is always safe; just verify the recipient's LogicSugar version before sharing raw Sugar source.

## Family and movement

A common trap on Erekir is assuming that a unit's family matches how it moves. In practice, factory branches and movement capabilities diverge:

- **elude** belongs to `@__SHIP__`, yet it hovers/moves on the ground and cannot fly.
- **avert**, **obviate**, **quell**, and **disrupt** belong to `@__SHIP__` and fly.
- **evoke**, **incite**, and **emanate** belong to `@__SUPPORT__` and fly.

We recommend keeping the two questions separate in your code:

- Need to know **"Can it fly?"** → check `u.type.Flying`.
- Need to know **"Which factory or tech tree built it?"** → call `unit_family(u)`.

Avoid inferring family from `@flying`, `@naval`, or `u.type.Flying`.

## Cost and caching

Because these getters expand inline into `sensor` and `op` chains, each call has a real instruction cost:

| Call | Approx. instructions | Notes |
| --- | --- | --- |
| `unit_family(u)` | about 24 | two `sensor`s (`@type`, `@id`) + range ladder + `null` / range guards |
| `unit_tier(u)` | about 14 | two `sensor`s + modulo + non-negative / range / `null` guards |
| `unit_planet(u)` | about 11 | two `sensor`s + range checks + guards |

The default processor speed (`@ipt`) is modest, and every getter call re-emits both `sensor` instructions and the entire calculation chain. Whenever you compare the same unit more than once, we strongly recommend caching the result in a variable first:

```text
f = unit_family(u)
t = unit_tier(u)

# condition card, Expr mode:
f == @__AIR__
```

Avoid writing `unit_family(u) == @__AIR__ || unit_family(u) == @__NAVAL__`, which duplicates the entire ~24-instruction expansion. Cache inside loops as well, and when scanning a large fleet, place your family filter in the outermost `unitfor` condition so you reject non-matching units as early as possible.

## Scope and limits

### Supported expression positions

You can use these getters and `@__` constants in three places:

- `Expr` cards (such as `x = unit_family(u)`).
- The **expression mode** of `if`, `elif`, `while`, and `for` condition cards (source form `expr "..."`).
- Function `return <expr>` expressions.

The compiler rejects `@__` constants and getter calls in all other positions, so a misplaced token never silently turns into a `null` variable. Watch out for these unsupported spots:

- Simple condition fields (value / operation / comparison triplets).
- Short-circuit conditions (`exprsc "..."`).
- The `switch` expression field—assign to a variable first (`f = unit_family(u)`), then run `switch f`.
- `case` values—use a numeric literal such as `case 2`, since constants expand only inside expression fields.
- Raw `jump` operands and the value fields of ordinary `set` or `op` cards.

Any `@__` token or getter call that survives lowering triggers a hard compile error, making mistakes obvious immediately. Unused function bodies and unused library functions skip lowering altogether; their constants and getter calls are checked only when the body is actually used, so dormant library code leaves unrelated saves untouched.

### Function-call syntax only

Only the function forms (`unit_family(u)`, `unit_tier(u)`, `unit_planet(u)`) exist; member forms like `u.family`, `u.tier`, or `u.planet` are unsupported. Member expansion behaves differently on a unit versus a unit type, and the compiler has no reliable way to tell the receiver apart at compile time. Watch out for name collisions too: a user `funcdef` with one of these names shadows the built-in intrinsic, so avoid naming your own functions `unit_family`, `unit_tier`, or `unit_planet`.

### Reopening multi-line `Expr` cards

Because `unit_family(u)` expands into multiple instructions, a multi-line `Expr` card saves as its expanded text. When you reopen that card later, the generic op-chain rebuild displays an **equivalent long formula**, and the original `unit_family` call name may disappear. Condition and structural cards preserve their original source text and continue showing `unit_family(u)` cleanly. If keeping a readable call name matters to you, prefer placing the getter in a condition card—or simply expect the expanded formula when reopening an `Expr` card.

## Modded and future units

The built-in classification table is **frozen to the vanilla v160 logic ID list**:

- Modded units typically receive logic ID `-1`, or an ID outside the vanilla range.
- Vanilla v160 assigns IDs `0..55`; future vanilla units with higher IDs also fall outside the frozen table.
- In every out-of-table case, `unit_family`, `unit_tier`, and `unit_planet` return `0` (`@__UNKNOWN__`) without guessing.

To match a modded unit reliably, compare its name with a vanilla sensor:

```text
u.type.Name == "my-mod-unit"
```

If you want to build your own custom mapping, `u.type.id` gives you direct access to the same logic ID. Treat `0` strictly as "outside the v160 table" and avoid assigning it to any specific family.

> **A note on table stability:** Never widen or repurpose the v160 table in place. Saved conditions and carrier source are recompiled on load, and a changed instruction stream fails `verifyRestore`, dropping the save back into the vanilla view. Whenever future units need support, add a new intrinsic name or versioned helper.

## Vanilla sensors

Before reaching for a classification getter, remember that Mindustry already gives you direct vanilla `sensor` reads for unit stats and capabilities:

| Expression | Meaning |
| --- | --- |
| `u.type.Flying` | whether it flies (movement) |
| `u.type.Size` | unit size |
| `u.type.Health` | max health |
| `u.type.Armor` | armor |
| `u.type.Range` | attack range |
| `u.type.Speed` | movement speed |
| `u.type.PayloadCapacity` | payload capacity |
| `u.type.ItemCapacity` | item capacity |
| `u.type.Name` | unit type name (string) |
| `u.type.id` | vanilla logic id |

`unit_family`, `unit_tier`, and `unit_planet` simply classify those raw IDs at compile time; they leave runtime data and saved-program semantics completely vanilla.

## Lowering check

Want to see the compiled output with your own eyes? Try this quick three-step check:

1. Write `f = unit_family(u)` in an `Expr` card, save, and switch to the **Original** view.
2. Confirm that you see two `sensor` instructions (`@type`, `@id`) followed by `op` instructions, with zero `@__` tokens and zero `unit_family` calls left behind.
3. Paste the compiled code into a vanilla client without LogicSugar and verify that it parses and runs cleanly.

## Summary and questions

`unit_family`, `unit_tier`, and `unit_planet` compile down to pure vanilla `sensor` and `op` chains using the frozen v160 logic ID table, paired with compile-time `@__` constants that cost zero runtime variables. Cache their results in a variable whenever you test the same unit twice, use `u.type.Flying` for movement checks, and check `u.type.Name` for modded units.

Two quick questions to test your intuition:

1. Why does `unit_family(u) == @__SHIP__` still match an `elude`, and which expression should you use if you only want flying units?
2. If you write `unit_family(u) == @__AIR__ || unit_family(u) == @__NAVAL__`, roughly how many instructions does that single condition cost, and how can you cut that cost in half?

Once you know how to classify units, the next step is claiming and commanding them safely across multiple processors—head over to [unit-control.md](unit-control.md) to pick up the four unit-control cards.

# Unit-control cards (`unitbind` / `unitnext` / `unitfor` / `unitfree`)

> [Tutorial index](README.md) | Want every instruction explained: [compilation companion](unit-control-compilation.md) | Chinese: [../unit-control.md](../unit-control.md)

Picture a classic Mindustry logic headache: you write `ubind @poly` followed by `ucontrol move`, and it runs smoothly on one processor. Then you copy that exact program onto a second processor, and suddenly the two processors start playing tug-of-war over the same `@poly`—one binds it on this tick, the other steals it on the next, and their orders overwrite each other. Vanilla `ubind` only points `@unit` at a unit; it leaves ownership completely up to you. LogicSugar's four **unit-control cards** solve this by stamping each claimed unit with a processor-specific flag, letting every card on that processor recognize and manage its own fleet cleanly. In this chapter, we will cover when to pick each card, how the processor flag works, hands-on examples for all four cards, common pitfalls to watch out for, and how much instruction budget they take.

## When to use

Reach for the unit-control cards whenever your logic needs real ownership over units:

- Keep stable control of the same units across ticks without re-rolling your target every cycle.
- Run several processors side by side so each one holds its own squad without stealing from its neighbors.
- Process a counted group in a loop, such as "up to 8 `@poly`, check each one's health."
- Hand units back cleanly so other processors can pick them up.

If you only need a quick one-off peek at a unit's stats, plain vanilla `ubind` is simpler and cheaper.

## Card overview

| Card (UI name) | Source form | What it does | Use it when |
| --- | --- | --- | --- |
| Control One Unit | `unitbind <type> <variable>` | Reuses the unit this card claimed last time; otherwise scans the type and reuses or claims one | You want one stable unit for repeated commands |
| Control Next Idle Unit | `unitnext <type> <variable>` | Scans past units that already carry a flag and looks for the next idle one | Rotating through idle units, one at a time |
| Release Unit | `unitfree <variable>` | Releases a unit only if its flag belongs to this processor | Handing a unit back, changing shifts, cleaning up |
| Control Units | `unitfor <count> <type> <variable>` … `blockend` | Runs the body for up to `count` owned units per pass, claiming idle ones to fill the slots | Reading or commanding a group |

> UI names follow your game language, while the source form is what Sugar text and the card's `write()` produce. In the editor, `unitfor` displays only `count`, `type`, and `variable`; pasted text carries a trailing internal destination index, which we will explain in the `unitfor` section below.

## Processor flag

All four cards rely on one shared identity: the **processor flag**. Think of it as a name tag stamped onto every unit your processor claims, derived from the processor's map coordinates. The compiler recomputes it at the top of every card:

```mlog
op mul myFlag @thisx 100000
op add myFlag myFlag @thisy
op add myFlag myFlag 1
```

To keep our listings easy to read, we write the compiler's `__ls_ub_uid` as `myFlag` and shorten the other hidden variables throughout this guide. In the **Original** view you will still see the full `__ls_ub_*` names; the complete rename table lives in the [compilation companion](unit-control-compilation.md).

Here is what those three lines do:

- `@thisx` and `@thisy` give the processor's tile coordinates.
- Multiplying `@thisx` by `100000` shifts the x coordinate into the high digits, and adding `@thisy` packs y into the lower digits.
- Adding `1` at the end ensures that even a processor built at `(0, 0)` gets a nonzero flag, leaving `0` strictly reserved for "unowned."

Three practical rules follow directly from this design:

1. **Flag `0` means unclaimed.** Any nonzero flag marks a unit as taken; only a flag equal to this processor's `myFlag` counts as yours.
2. **All cards on one processor share `myFlag`.** A unit claimed by `unitbind` is immediately recognized as yours by `unitfor` and `unitfree` on the same processor.
3. **Different processors get different flags.** On any normal map their coordinates differ, so neighboring processors leave each other's squads alone.

Because a unit's flag is just a plain number—with no global registry behind it—each card scans with `ubind`, reads `@flag`, and compares. Keep that in mind, because it is the exact reason we warn against writing your own custom flags onto units managed by these cards.

## `unitbind`: one stable unit

In the editor, this card is **Control One Unit**:

```text
unitbind @poly unit
```

| Field | Meaning |
| --- | --- |
| `type` | Unit type, such as `@poly` or `@flare` |
| `variable` | Ordinary variable that receives the unit object, here `unit` |

When execution enters `unitbind`, it walks through three steps:

1. It checks the `held` unit remembered by this card and runs `ubind held` to bind that exact **unit object**. If the unit is still alive and still carries `myFlag`, the card reuses it immediately without scanning.
2. Otherwise, it scans the unit list via `ubind @poly`: dead units are skipped, a unit already carrying `myFlag` is accepted immediately, units with another nonzero flag are skipped, and an idle unit (flag `0`) is skipped whenever `@controlled` is nonzero. Once it finds a free idle unit, it claims it.
3. On success, it stores the unit in `unit`; if no usable unit exists, it sets `unit` to `null`.

Each `unitbind` card owns its own `held` variable (tagged with its statement index), so two `unitbind` cards that both write into `unit` still remember separate units independently.

Here is the smallest working example:

```text
unitbind @poly unit
print unit
health = unit.health
print health
```

The first line is the card; the next three are a plain `print`, an `Expr` assignment, and another `print`. Notice that `health = unit.health` lowers to `sensor health unit @health`, which reads from your `unit` variable directly. If no usable unit is available (neither an idle one nor one already carrying `myFlag`), `unit` becomes `null`—so we recommend checking for `null` before issuing commands.

When the card claims a fresh idle unit, the handshake excerpt looks like this:

```mlog
set held @unit
ucontrol flag myFlag 0 0 0 0
end
end
end
end
```

This snippet shows only the "remember the candidate, stamp the flag, and end the current pass" core; the full compiled card wraps scanning, confirmation, and jumps around it. Watch out for how `end` works here: the first `end` immediately sends execution back to the top of the program. At the default one instruction per tick, the next tick restarts from instruction `0`, and confirmation happens when execution reaches the card again; at a higher instructions-per-tick setting, the processor can restart from the top within the same tick. The trailing three `end` lines have no jump pointing at them. The real confirmation happens on the next entry into the card through the `held` branch: `ubind held`, read `@flag`, and jump to `take` if it still equals `myFlag`. We walk through every single line of this handshake in the [compilation companion](unit-control-compilation.md).

## `unitnext`: the next idle unit

In the editor, this card is **Control Next Idle Unit**:

```text
unitnext @flare scout
```

`unitnext` shares the same scan, skip, and claim machinery as `unitbind`, with a different goal: `unitbind` sticks to one unit, while `unitnext` rotates through idle units and hands you a fresh one each time.

Here is how it pulls that off:

- It uses a one-shot `held` confirmation branch at the top: if the previous pass claimed a candidate and has yet to deliver it, `ubind held` rebinds it, checks that `@flag` still equals `myFlag`, and writes it into `scout`.
- Right after handing the unit over, it runs `set held null`, clearing its memory so the next call scans fresh.
- Its scan skips every unit with a nonzero flag—including units you already own—and claims only a flag-`0` unit with `@controlled == 0`.

Calling `unitnext` repeatedly walks the vanilla `ubind` cursor and claims one new idle unit per round; units you already claimed remain in your fleet and stay out of future `unitnext` results until you release them with `unitfree`. If every `@flare` is already taken, the card takes the failure branch and sets `scout` to `null`.

> **One-shot vs. sticky:** `unitbind` keeps `held` as long-term memory so it keeps returning to the same unit, while `unitnext` treats `held` as a one-shot receipt—confirming the unit on the next entry, delivering it, and clearing `held` so the following call moves on to the next idle unit.

## `unitfree`: release only your own

In the editor, this card is **Release Unit**:

```text
unitfree unit
```

`unitfree` binds the unit stored in `unit` via `ubind unit`, then checks three conditions: the unit exists, it is alive (`@dead == 0`), and its flag equals `myFlag` exactly. When all three hold, it performs three cleanup steps:

- Sets the unit's flag back to `0`.
- Runs `ucontrol unbind` to drop logic control.
- Sets your variable to `null`.

Any unit outside your processor's ownership is left completely untouched:

- `null` variable: skipped.
- Dead unit: skipped.
- Flag `0` (idle) or another processor's flag: skipped.
- A custom flag you wrote manually with `ucontrol flag`: differs from `myFlag`, so skipped.

Keep that last case in mind: `unitfree` only releases units stamped with this processor's `myFlag`. If you wrote a custom flag yourself, bind the unit manually and run `ucontrol flag 0 0 0 0 0` to return it to idle.

## `unitfor`: a counted group

In the editor, this card is **Control Units**:

```text
unitfor <count> <type> <variable> <destIndex>
    ...
blockend
```

| Field | Meaning |
| --- | --- |
| `count` | Maximum units processed per pass, here `8` |
| `type` | Unit type, for example `@poly` |
| `variable` | Loop variable, pointing at one unit per iteration |
| Body | Your loop body; `break` and `continue` work |

The trailing `<destIndex>` is an internal destination index hidden by the editor card. Text import expects an integer at the end (such as `0`), and the compiler always recomputes it from `blockend`, so you can safely ignore its value.

Under the hood, `unitfor` runs in **two phases**: first it counts how many units of that type you already own, and then it delivers up to `count` units to your loop body, claiming idle units to fill any remaining slots. We break down every jump of the two-phase loop in the [compilation companion](unit-control-compilation.md).

Here is a practical example:

```text
unitfor 8 @poly unit 42
    print unit
    health = unit.health
    print health
blockend
```

(That `42` is just the internal destination index; the compiler recomputes it from `blockend`, and the editor card hides it.)

This loop runs the body for up to 8 owned `@poly` units—printing each unit, reading its health, and printing the health. If you own zero `@poly` and no idle ones exist, the body is skipped completely. Whenever idle units are available to fill open slots, claiming one triggers `end` and sends execution back to the top; at the default one instruction per tick, the next tick restarts from instruction `0`, recounts your fleet, and then delivers the units to the body.

Inside the body, `break` exits the entire `unitfor` block immediately, while `continue` skips the rest of the current iteration and still counts that unit as processed (jumping straight to the counter increment, as shown in the compilation companion).

Watch out for one subtle side effect: **claiming a new unit restarts the program mid-pass.** `unitfor` cleanly recomputes its own internal state on re-entry, which means your loop body can visit already-processed units again before a pass finishes. We recommend writing idempotent loop bodies (issuing movement/target commands or reading live state) and avoiding one-shot accumulators right inside the loop. If you need to tally totals across the fleet, guard or tag counted units inside the body, or structure your accumulator to handle restarts gracefully.

Also note that when zero units are available, `unitfor` leaves the loop variable holding its previous value (an unset variable reads as `0`). Avoid testing `unit == null` to detect an empty fleet; if you need to know whether the body ran, set a flag variable before the loop and flip it inside the body.

## Processor state

| Name | What it is | When it changes |
| --- | --- | --- |
| `@unit` | Vanilla's currently bound unit | On `ubind` or any card that switches units |
| `unit` | Your ordinary variable holding a unit object | Written on card success; `unitbind` sets it to `null` on failure |
| `unit.flag` / `@flag` | The unit's flag | When a card or your code writes `ucontrol flag` |
| `unit.dead` / `@dead` | Whether the unit is dead/invalid | When the unit dies |
| `unit.controlled` / `@controlled` | `0` means no logic/player/command controller; nonzero means controlled | When control changes |
| `@thisx` / `@thisy` | Processor tile coordinates | When the processor is placed elsewhere |

Pay close attention to the difference between `@unit` and your variable `unit`:

- `@unit` is vanilla Mindustry's currently bound unit; every `ubind` and unit-control card updates it.
- `unit` is your ordinary variable; only a card's assignment or your own code changes it.
- A later `ubind` moves `@unit` elsewhere while `unit` keeps pointing at the unit you stored.
- `ucontrol` always acts on `@unit`. To issue orders to the unit stored in `unit`, run `ubind unit` first; to read its properties, you can access the variable directly (for example, `unit.health`).

When `unitbind` fails to find a unit, it guarantees that your variable `unit` is set to `null`, whereas `@unit` may still hold whichever unit was scanned last. Always check your variable before issuing commands, and rebind with `ubind unit` when needed.

## Pitfalls

- **Avoid writing custom flags on managed units.** The protocol treats every nonzero flag as owned by someone. If you stamp a custom flag on a unit, `unitfor` sees it as foreign and skips it, and `unitfree` skips it too. To recover, bind the unit manually and clear its flag to `0`.
- **Remember sticky vs. one-shot behavior.** Both `unitbind` and `unitnext` use `held` to confirm a claim on the next entry. `unitbind` keeps `held` pointing at the unit after confirmation so it sticks to that unit, whereas `unitnext` clears `held` inside `take` so the following call scans for the next idle unit and skips units you already own.
- **Keep `unitfree`'s scope in mind.** `unitfree` releases only live units carrying this processor's `myFlag`; foreign flags, custom flags, and dead units are skipped.
- **Watch how `@controlled` interacts with ownership.** A unit already carrying `myFlag` is reused by `unitbind` and delivered by `unitfor` even if a player or command order has taken over—`@controlled` is checked only when considering an unowned unit for a fresh claim. Keep in mind that owning the flag differs from holding active control: `ucontrol` commands sent to a player-controlled unit have no effect.
- **Release units before moving a processor.** Because `myFlag` comes from `@thisx` and `@thisy`, tearing down a processor and rebuilding it on another tile gives it a brand-new flag. Any units still carrying the old flag now look like another processor's fleet. Release them with `unitfree` first, or clear their flags manually.
- **Check your variables before `ucontrol`.** `unitbind` sets your variable to `null` when nothing is found, while `unitfor` keeps whatever value the variable held before. Guard your commands accordingly.
- **In-place `@time` claim yield (no `end` reset):** Current claim handshakes wait across two `@time` frame boundaries in place (`emitClaimYield`, replacing the legacy four `end` lines), keeping `@counter` intact inside loops and functions while preventing same-tick multi-processor claim races. `myFlag` uses `floor(@thisx) * 1000 + floor(@thisy) + 1` with `strictEqual`.
- **O(1) jump-table fast path for constant `unitfor` (1..16):** Constant `count` values in `1..16` compile to a cached slot `@counter` jump table with a 500ms `@time` refill cooldown.
- **Advanced: `unitpool` & `flaglayout`:** Use `unitpool` for random-index unit pools and `flaglayout` for 53-bit binary or 15-digit decimal bitfields on `@unit.flag` (both include built-in Quick Guide entries, first-add hints, and Code View Ctrl+Click guides):
  - **Card fields & toggles:** The `UnitPool` card has `name [squad]`, `size [4]` (compile-time positive integer `>= 1`, no variables), a **`unit` / `value`** toggle (default `unit`: optimizes bind-only pools to a direct-`ubind` jump table; `value`: pure register table sharing a single `get` jump table), and a **`raw` / `bounds`** toggle (default **`raw`**; Code View signature `unitpool(size[, "unit"|"value"[, "raw"|"bounds"]])`). The `FlagLayout` card labels `name [wf]` and `fields [owner:16, slot:6, state:4]`.
  - **Block-mode card, autocomplete & automatic single-operand specialization:** Block mode includes a dedicated **`Pool Op` (`unitpoolop`)** card cycling `bind` / `set` / `get` / `readFlag` / `writeFlag` / `syncTo` / `syncFrom` with lossless round-tripping to Code View; Code View provides full autocomplete for `unitpool` / `flaglayout` constructors and `.` member methods. In addition, the compiler automatically detects when all dynamic calls to a pool share a single index variable (e.g. `i`) or a single `set` value (e.g. `@unit`): the jump table reads them directly (without mutating the index variable), omitting `set __ls_up_*_idx` / `set __ls_up_*_val` so each dynamic call site compiles to just **2 instructions** (`op add ret @counter 1` + `jump`). Constant reads/binds access slots in 1 instruction and dynamic large-pool reads consume `__ls_up_<name>_val` directly with zero temp copy.
  - **Jump-table optimization & raw mode:** `size <= 4` lowers to a branchless `select` chain; `size >= 5` emits a `@counter` jump table. When a `size >= 5` `unit` pool is only read via `bind(i)` (no `get`/`read`/`syncTo`), it emits a dedicated direct-`ubind` jump table (`ubind slot_k; set @counter ret`). `raw` (default) omits `floor`, bounds jumps, and `oob` fallbacks (saving 5–6 instructions and 2 labels per table); switching to `bounds` enables `floor` + `NaN`-safe checks.
- **Know what vanilla clients see.** The compiled output is 100% vanilla mlog, so teammates in multiplayer need no mod to run your processor. In a vanilla editor, however, they will see the full expanded mlog instructions while LogicSugar users see the four compact cards.
- **Do not treat a processor reload as a release.** `held` and the other `__ls_ub_*` helpers are ordinary mlog variables; reloading or moving the code resets those variables to their initial values, while the unit flags themselves remain stamped on the units in the world.

## Budget

Every Mindustry processor has a hard cap of **1000 instructions**. Because each unit-control card expands into a complete flag-claiming protocol, stacking several cards eats through that budget quickly.

At this chapter's example sizes (one card, its example body, and the program-level `set @counter 0`, excluding the carrier), the compiled line counts come out to roughly:

- `unitbind`: ~53 lines
- `unitnext`: ~51 lines
- `unitfree`: ~14 lines
- `unitfor`: ~65 lines

Treat those numbers as a rough reading aid: unit type names, variable names, and your loop body all shift the total. Label lines take zero instruction slots, whereas every executable instruction—including every `jump`—counts toward the 1000-line limit. Every statement inside a `unitfor` body adds its own lowered instructions, so nesting or stacking multiple unit-control cards adds up fast.

Watch out for a second limit as well: vanilla `LParser` caps jump labels at **500**, and every internal label generated by these cards counts against that cap. Heavy card stacking can hit the 500-label ceiling even before you reach 1000 instructions.

Exceeding either limit fails at compile time, and LogicSugar provides no switch to bypass vanilla caps. When a program grows tight, switch to the **Original** view to inspect the exact instruction count or check the compiler error directly.

## Verification

Try these five quick checks in-game to build confidence in how the cards behave:

1. Place one unit-control card in the editor and save once.
2. Switch to the **Original** view and compare it against the full listing in the [compilation companion](unit-control-compilation.md)—start with the three `myFlag` lines at the top, then follow `ubind`, `sensor`, `ucontrol`, and `jump`.
3. Click the editor's copy-compiled-code button and paste the output into a plain vanilla processor. When it parses and runs cleanly, you have proof it has zero mod dependency.
4. Reopen the save to confirm the carrier restores your cards. Then delete both the trailing `set __ls_sugar "..."` line and the `# @logic-sugar-v2` marker block and reopen again to test inference: LogicSugar matches the `__ls_ub_*` names and exact instruction sequence to rebuild the cards, and falls back to vanilla instructions whenever the pattern differs.
5. Run the same `unitbind @poly unit` program on two processors side by side and watch them settle on two different `@poly` units without stealing from each other.

## Summary and questions

The real value of these four cards lies in their shared **flag-claim protocol**:

- `unitbind` claims and sticks to one stable unit.
- `unitnext` uses a one-shot `held` confirmation, clears `held` after delivery, and scans for the next idle unit on the following call.
- `unitfree` releases only live units carrying this processor's `myFlag`.
- `unitfor` manages a counted group in two phases and claims idle units to fill open slots.

The compiled output is plain vanilla mlog, while card identity travels inside the carrier. When the carrier is absent, LogicSugar attempts to infer the cards from the fixed `__ls_ub_*` lowering and keeps the code as vanilla instructions if anything deviates.

Two questions to check your understanding:

1. Why does `unitfor` run a census phase to count owned units first, and wait until the second phase to claim idle units?
2. Suppose you write `total = 0` right before a `unitfor` and add to `total` inside the loop body. What happens to `total` if claiming an idle unit sends execution back to the top mid-pass?

Ready to read every single lowered instruction, label, and jump? Continue to the [compilation companion](unit-control-compilation.md).

## Related docs

- [Compilation companion](unit-control-compilation.md): full renamed lowering, the two-phase loop, and the `end` reading.
- [Architecture overview](../../architecture.md): carrier restore, decompiler inference, and where unit-control fits.
- [Reconstruction rules](../../reconstruction.md): the `unit-control` inference and rejection rules.
- [Glossary](../../glossary.md): unit-control cards, carrier, hidden state variables.
- [Testing guide](../../testing.md): `unitControlTest` and the manual checklist.
- [Chinese](../unit-control.md).

> **Compiler optimization**: Consecutive `flaglayout.get(...)` calls targeting the same unit (with no intervening label, jump, `ubind`, `ucontrol`, or reassignment to the target unit variable) automatically reuse the already-loaded `__ls_fl_f` register and elide redundant `sensor @flag` instructions.

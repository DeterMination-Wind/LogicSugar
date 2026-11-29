# Stack (stack)

> [Tutorial index](README.md) | Previous: [Record](record.md) | Next: [Queue](queue.md) | Chinese: [../stack.md](../stack.md)

Picture a pile of plates on a workbench: every time you set a new plate down, it lands on top, and whenever you grab one, you lift the top plate first. That is a **stack**—a **Last-In, First-Out (LIFO)** container backed by a slice of Mindustry memory. You reach for a stack whenever your logic needs an undo history, depth-first search (DFS), bracket matching, or a quick scratchpad for temporary values. In this chapter, we will declare a `stack`, walk through its five core operations and shorthand syntax, flag the traps that trip up new builders, and inspect the lowered `mlog` instructions under the hood.

## Declaration

Let's start with the smallest working declaration. To carve out a stack inside a memory block, place a `stack` declaration card:

```text
stack <name> <memory> <base> <size>
```

For example, `stack s cell1 0 8` reserves `cell1` addresses `0..7` for a stack named `s` that can hold up to 8 values.

Here is what each parameter sets:

- `<name>`: the identifier you use in every later call. Keep it unique across all data structures and user functions, and keep the `__ls_` prefix reserved for LogicSugar internals.
- `<memory>`: the linked memory block (such as `cell1`).
- `<base>`: the starting slot address inside `<memory>`.
- `<size>`: the maximum number of elements. The occupied slice is `[base, base+size)`.

The declaration card itself emits zero `mlog` instructions—it registers the layout at compile time. At runtime, LogicSugar tracks the element count in a single hidden variable:

- `__ls_stk_s_top`: the current number of items in `s` (for a stack named `<name>`, the variable is `__ls_stk_<name>_top`).

> A quick tip from experience: sketch your memory map on paper or in a comment block before placing multiple structures in the same `cell1`. Half of all mysterious memory bugs vanish the moment you know which address range belongs to which structure.

## Operations

Once `s` is declared, you have five operations ready to go:

| Function | Arguments | Returns | Notes |
| --- | --- | --- | --- |
| `stack_push(s, v)` | stack, value | new size or -1 | full: returns -1 and leaves memory untouched |
| `stack_pop(s)` | stack | top value | empty: NaN; removes the value |
| `stack_top(s)` | stack | top value | empty: NaN; keeps the value in place |
| `stack_size(s)` | stack | element count | O(1) |
| `stack_clear(s)` | stack | 0 | sets top to 0 |

> Note: the editor menus and cards use the new names (e.g. `stack_push`); the old short names (e.g. `spush`) still parse in existing saves, and new cards are always written with the new names.

If you prefer concise dot syntax, LogicSugar also gives you method shorthands:

- `s.top()` and `s.peek()` compile to `stack_top(s)`
- `s.size()` and `s.count()` compile to `stack_size(s)`

Notice how `stack_pop(s)` and `stack_top(s)` split responsibilities cleanly:

| Operation | Return value | Effect on `s` | Best used when |
| --- | --- | --- | --- |
| `stack_top(s)` | current top value (or `NaN` when empty) | leaves `__ls_stk_s_top` unchanged | you want to inspect the top item before deciding what to do |
| `stack_pop(s)` | current top value (or `NaN` when empty) | removes the top item and clamps top to `max(top-1, 0)` | you are consuming the item and moving on |

We recommend preferring `stack_top(s)` whenever you need to branch on the top value before committing to removing it—it saves you from having to push a value right back on.

## Pitfalls

Before we look at the generated `mlog`, watch out for these six gotchas:

- **Empty reads return `NaN`**: calling `stack_pop(s)` or `stack_top(s)` on an empty stack returns `NaN`. `stack_pop(s)` safely keeps `__ls_stk_s_top` at `max(top-1, 0)`, so it never underflows into negative counts. We recommend checking `stack_size(s) > 0` before popping whenever `NaN` would corrupt downstream math.
- **Full pushes return `-1`**: when `s` reaches `<size>`, `stack_push(s, v)` returns `-1` and leaves memory untouched—it preserves every existing element. Always check the return value if dropping an item matters to your build.
- **Volatile runtime state**: `__ls_stk_s_top` resets to `0` whenever the world reloads or the processor resets, while the old numbers in `cell1` remain in place. Starting empty is completely safe, and we recommend calling `stack_clear(s)` at startup if you want an explicit reset point.
- **Block capacity bounds**: the stack occupies `[base, base+size)`. Setting `base + size` past the memory block's capacity triggers a compile error right away.
- **Manual overlap discipline**: the compiler checks each structure against the block size, while leaving cross-structure overlap checks to you. Avoid placing two structures on intersecting address ranges inside the same memory block.
- **Naming collisions**: pick a name distinct from every other structure and user function, and avoid starting any identifier with `__ls_`.

## Lowered mlog

Now let's tighten up and walk through the exact `mlog` LogicSugar generates. Understanding the lowering makes it easy to estimate your instruction budget in tight processor loops.

### Size

Reading the size simply copies `__ls_stk_s_top`:

```text
stack s cell1 0 8
x = stack_size(s)
```

```text
op add x __ls_stk_s_top 0
```

### Peek

`stack_top(s)` uses a **branchless empty guard** so it runs in straight-line code with zero jumps:

```text
x = stack_top(s)
```

```text
op sub _0 __ls_stk_s_top 1
op add _1 0 _0
op lessThanEq _2 __ls_stk_s_top 0
op mul _2 _2 0
op sub _1 _1 _2
read x cell1 _1
```

Let's trace that together. First, `_0` computes `top - 1` and `_1` adds `base` (`0` here). When `top <= 0`, `_2` becomes `1`, and the guard folds the final address `_1` down to `-1`. Reading address `-1` from `cell1` yields `NaN` automatically. For a non-zero `base`, the guard multiplies by `base` to pull `base - 1` all the way back to `-1`.

### Push

Pushing delegates the full check and memory write to a shared helper function injected once per processor:

```text
x = stack_push(s, 5)
```

```text
funccall __ls_builtin_stkpush "cell1, 0, 8, __ls_stk_s_top, 5" __ls_stk_s_top
op add x __ls_stk_s_top 0
```

Because the bounds check and `write` live inside `__ls_builtin_stkpush`, calling `stack_push` in ten places keeps your compiled instruction count compact.

## Complexity

Every stack operation runs in constant time:

| Operation | Complexity |
| --- | --- |
| stack_push / stack_pop / stack_top / stack_size / stack_clear | O(1) |

## Summary

A `stack` gives you fast `O(1)` **LIFO** storage over a fixed `[base, base+size)` memory slice, backed by a single hidden counter `__ls_stk_<name>_top`. Remember to guard against `NaN` on empty reads, check `-1` on full pushes, and keep your memory slices disjoint.

**Quick check:**
1. Suppose you declare `stack s cell1 4 8` and `s` is currently empty. What address does the branchless guard in `stack_top(s)` compute for the `read` instruction, and what value lands in `x`?
2. If you reload your map while `s` held 3 items, what does `stack_size(s)` return immediately after reload?

Ready to flip the order around? When you need items processed in the exact order they arrived—first come, first served—head over to [Queue](queue.md).

# Deque (deque)

> [Tutorial index](README.md) | Previous: [Queue](queue.md) | Next: [Bitset](bitset.md) | Chinese: [../deque.md](../deque.md)

Imagine a tunnel with doors at both ends: you can slide items in or pull them out from the front or the back at any time. That is a **deque** (**double-ended queue**), a ring-buffer container that gives you fast push, pop, and peek operations on both ends. You reach for a `deque` when building sliding windows, monotonic queues, 0-1 BFS, or task queues where high-priority jobs need to cut straight to the front. In this chapter, we will declare a `deque`, walk through its eight operations and shorthands, call out common pitfalls, and inspect how front and back operations lower to `mlog`.

## Declaration

Declaring a `deque` uses the same compact card layout as `queue`:

```text
deque <name> <memory> <base> <size>
```

For example, `deque d cell2 0 4` reserves `cell2` addresses `0..3` for a deque named `d` holding up to 4 elements.

Each parameter maps directly to your memory layout:

- `<name>`: the deque identifier used in every operation.
- `<memory>`: the linked memory block (such as `cell2`).
- `<base>`: the starting slot address in `<memory>`.
- `<size>`: the maximum capacity, occupying `[base, base+size)`.

Just like `queue`, a `deque` stores its ring-buffer state in three hidden variables:

```text
__ls_deq_d_head    physical head index
__ls_deq_d_tail    physical tail index (next write position)
__ls_deq_d_count   current element count
```

And it keeps the exact same **invariant**:

```text
tail == (head + count) % size
```

## Operations

Because both ends are open for business, a `deque` provides eight operations:

| Function | Arguments | Returns | Notes |
| --- | --- | --- | --- |
| `deque_push_front(d, v)` | deque, value | new size or -1 | front push; full returns -1 and leaves memory untouched |
| `deque_push_back(d, v)` | deque, value | new size or -1 | back push; full returns -1 and leaves memory untouched |
| `deque_pop_front(d)` | deque | front value | empty: NaN |
| `deque_pop_back(d)` | deque | back value | empty: NaN |
| `deque_front(d)` | deque | front value | empty: NaN |
| `deque_back(d)` | deque | back value | empty: NaN |
| `deque_size(d)` | deque | element count | O(1) |
| `deque_clear(d)` | deque | 0 | clears head/tail/count |

> Note: the editor menus and cards use the new names (e.g. `deque_push_front`); the old short names (e.g. `dpushf`) still parse in existing saves, and new cards are always written with the new names.

For quick reads, LogicSugar provides dot shorthands:

- `d.front()` and `d.peekFront()` compile to `deque_front(d)`
- `d.back()` and `d.peekBack()` compile to `deque_back(d)`
- `d.size()` and `d.count()` compile to `deque_size(d)`

Keep the front/back naming straight with this quick reference:

| End | Suffix / letter | Position in ring | Operations |
| --- | --- | --- | --- |
| Front (`head`) | `_front` (`f`) | `head` | `deque_push_front`, `deque_pop_front`, `deque_front` |
| Back (`tail`) | `_back` (`b`) | `(head + count + size - 1) % size` | `deque_push_back`, `deque_pop_back`, `deque_back` |

> Tip from experience: if your logic only pushes at the back and pops at the front, prefer `queue` so your code communicates its intent clearly; reach for `deque` the moment you actually need two-ended access.

## Pitfalls

Watch out for these six details when using a `deque`:

- **Empty reads return `NaN`**: every pop and peek (`deque_pop_front`, `deque_pop_back`, `deque_front`, `deque_back`) returns `NaN` on an empty deque and leaves all three state variables unchanged.
- **Full pushes return `-1`**: both `deque_push_front` and `deque_push_back` return `-1` when the deque is full and leave memory untouched. Always check the return value if you need to handle overflow.
- **Front vs. back index math**: `f` stands for front (`head`), and `b` stands for back (`tail`). Because `tail` points to the *next* write slot, the last occupied element sits at `(head + count + size - 1) % size`.
- **Volatile runtime state**: the three hidden variables reset to `0` on world reload. Call `deque_clear(d)` if you want an explicit clear to discard old memory contents.
- **Capacity bounds**: the deque occupies `[base, base+size)`, and setting `base + size` beyond the block's capacity triggers a compile error.
- **Shared memory blocks**: queues and deques can peacefully share the same memory block as long as their `[base, base+size)` slices stay disjoint. Cross-module overlaps require your own tracking, because the compiler leaves overlap checks to you.

## Lowered mlog

Let's inspect the generated `mlog` for `deque d cell2 0 4` so you can see how LogicSugar reuses ring-buffer machinery and handles two-ended updates cleanly.

### Size

Reading the count copies `__ls_deq_d_count`:

```text
op add x __ls_deq_d_count 0
```

### Back peek

`deque_back(d)` computes `(head + count + size - 1) % size` (adding `size` keeps the dividend positive before `% 4`), then applies the same branchless empty guard to fold empty reads to `-1`:

```text
op lessThanEq _0 __ls_deq_d_count 0
op add _3 __ls_deq_d_head __ls_deq_d_count
op add _3 _3 4
op sub _3 _3 1
op mod _3 _3 4
op add _1 0 _3
op add _2 _1 1
op mul _0 _0 _2
op sub _1 _1 _0
read x cell2 _1
```

### Back push

Pushing to the back reuses the exact same `__ls_builtin_quepush` helper as `queue`, then refreshes `__ls_deq_d_tail`:

```text
funccall __ls_builtin_quepush "cell2, 0, 4, __ls_deq_d_head, __ls_deq_d_count, 7" __ls_deq_d_count
op add __ls_deq_d_tail __ls_deq_d_head __ls_deq_d_count
op mod __ls_deq_d_tail __ls_deq_d_tail 4
op add x __ls_deq_d_count 0
```

### Front push

Pushing to the front calls `__ls_builtin_deqpushf` to step `head` backward and write the value first, then increments and clamps `count` to `4` and updates `tail`:

```text
funccall __ls_builtin_deqpushf "cell2, 0, 4, __ls_deq_d_head, __ls_deq_d_count, 7" __ls_deq_d_head
op add _0 __ls_deq_d_count 1
op min __ls_deq_d_count _0 4
op add __ls_deq_d_tail __ls_deq_d_head __ls_deq_d_count
op mod __ls_deq_d_tail __ls_deq_d_tail 4
op add x __ls_deq_d_count 0
```

## Complexity

Every deque operation runs in constant time:

| Operation | Complexity |
| --- | --- |
| deque_push_front / deque_push_back / deque_pop_front / deque_pop_back / deque_front / deque_back / deque_size / deque_clear | O(1) |

## Summary

A `deque` extends the ring buffer to both ends with `O(1)` push, pop, and peek at front and back, backed by `__ls_deq_<name>_head`, `__ls_deq_<name>_tail`, and `__ls_deq_<name>_count`. Keep `f` (front/`head`) and `b` (back/`tail`) straight, watch for `NaN` and `-1`, and keep shared memory slices disjoint.

**Quick check:**
1. Why does the lowered `deque_back(d)` formula add `size` (`+ 4`) before subtracting `1` and taking `% 4`?
2. You want to put a `queue` of size 8 and a `deque` of size 8 inside the same `cell1` (capacity 64). What `[base, base+size)` ranges would you assign to keep them safely disjoint?

So far every slot in memory has held one full number. What if you only need hundreds of yes/no flags and want to pack 64 of them into a single slot? Let's pack bits tightly in [Bitset](bitset.md).

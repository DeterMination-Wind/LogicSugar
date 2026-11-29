# Queue (queue)

> [Tutorial index](README.md) | Previous: [Stack](stack.md) | Next: [Deque](deque.md) | Chinese: [../queue.md](../queue.md)

Think of a conveyor belt feeding a factory line: the first item that enters is the first item that comes out the other end. That is a **queue**—a **First-In, First-Out (FIFO)** container built on top of a fixed memory slice. You reach for a queue whenever order of arrival matters: breadth-first search (BFS), task scheduling, ordered event streams, and pipeline buffers. In this chapter, we will declare a `queue`, see how its circular layout works under the hood, review every operation and pitfall, and walk through the lowered `mlog` instructions.

## Declaration

Let's start with a minimal declaration card:

```text
queue <name> <memory> <base> <size>
```

For example, `queue q cell2 0 4` claims `cell2` addresses `0..3` for a queue named `q` with capacity 4.

Here is what each parameter controls:

- `<name>`: the queue identifier used in all function calls and shorthands.
- `<memory>`: the linked memory block (such as `cell2`).
- `<base>`: the starting address inside `<memory>`.
- `<size>`: the maximum number of queued elements, occupying `[base, base+size)`.

Internally, a `queue` runs as a **ring buffer** (circular buffer): when the read or write position reaches the end of the slice, it wraps cleanly back to `0` using `% size`. LogicSugar maintains three hidden variables to track that ring:

```text
__ls_que_q_head    physical head index
__ls_que_q_tail    physical tail index (next write position)
__ls_que_q_count   current element count
```

Every queue operation preserves one core **invariant**:

```text
tail == (head + count) % size
```

> Side note: if you are new to ring buffers, picture a clock face with `<size>` positions. `__ls_que_q_head` points to the oldest item waiting to leave, `__ls_que_q_tail` points to the next empty slot for incoming items, and `__ls_que_q_count` tells us how many slots are occupied so an empty ring and a full ring stay unmistakable.

## Operations

Here are all five operations for working with a `queue`:

| Function | Arguments | Returns | Notes |
| --- | --- | --- | --- |
| `queue_push(q, v)` | queue, value | new size or -1 | full: returns -1 and leaves memory untouched |
| `queue_pop(q)` | queue | head value | empty: NaN; removes it |
| `queue_front(q)` | queue | head value | empty: NaN; keeps it in place |
| `queue_size(q)` | queue | element count | O(1) |
| `queue_clear(q)` | queue | 0 | clears head/tail/count |

> Note: the editor menus and cards use the new names (e.g. `queue_push`); the old short names (e.g. `qpush`) still parse in existing saves, and new cards are always written with the new names.

LogicSugar also supports dot shorthands for quick reads:

- `q.front()` and `q.peek()` compile to `queue_front(q)`
- `q.size()` and `q.count()` compile to `queue_size(q)`

If you are deciding between a `stack` and a `queue` for your build, here is the quick side-by-side breakdown:

| Structure | Order | Hidden state | Ideal for |
| --- | --- | --- | --- |
| `stack` | LIFO (newest out first) | 1 counter (`top`) | undo stacks, DFS, temporary scratchpads |
| `queue` | FIFO (oldest out first) | 3 variables (`head`, `tail`, `count`) | BFS, task queues, ordered pipelines |

## Pitfalls

Keep these six points on your radar when wiring a `queue` into your processor:

- **Empty reads return `NaN`**: `queue_pop(q)` and `queue_front(q)` both return `NaN` when the queue is empty, leaving `head` and `count` unchanged. We recommend checking `queue_size(q) > 0` before popping whenever `NaN` could leak into your logic.
- **Full pushes return `-1`**: when `count == size`, `queue_push(q, v)` returns `-1` and leaves memory untouched. Watch out for silent drops—check the return value if you need backpressure or retry logic.
- **Wrap-around and cached `tail`**: both `head` and `tail` wrap modulo `size`, and `__ls_que_q_tail` acts as a cached value of `(head + count) % size`. Avoid modifying these hidden variables manually, or you will break the invariant.
- **Volatile runtime state**: `head`, `tail`, and `count` all reset to `0` on world reload. Starting empty is safe, and we recommend calling `queue_clear(q)` if you want to discard stale memory slots explicitly.
- **Capacity check**: the queue occupies `[base, base+size)`. Exceeding the memory block's capacity with `base + size` is a compile error.
- **Manual overlap checks**: overlapping ranges with other structures in the same memory block require your own address planning, since the compiler allows multiple structures to reference the same block.

## Lowered mlog

Let's walk through the compiled `mlog` for `queue q cell2 0 4` so you can see how the ring buffer stays branchless and fast.

### Size

Reading the element count copies `__ls_que_q_count` directly:

```text
op add x __ls_que_q_count 0
```

### Peek

`queue_front(q)` reads from `base + head`, with a branchless guard that folds the address to `-1` whenever `count <= 0`:

```text
op lessThanEq _0 __ls_que_q_count 0
op add _1 0 __ls_que_q_head
op add _2 _1 1
op mul _0 _0 _2
op sub _1 _1 _0
read x cell2 _1
```

When `count > 0`, `_0` is `0`, so `_1` stays `0 + head` and reads the front slot. When `count <= 0`, `_0` becomes `1`, `_1 - (_1 + 1)` evaluates to `-1`, and `read` returns `NaN`.

### Pop

`queue_pop(q)` performs the exact same guarded read first, then advances `head` modulo `4` and decrements `count` safely down to a floor of `0`:

```text
op min _3 __ls_que_q_count 1
op add _4 __ls_que_q_head _3
op mod __ls_que_q_head _4 4
op sub __ls_que_q_count __ls_que_q_count 1
op max __ls_que_q_count __ls_que_q_count 0
```

Notice the clever trick on the first line: `op min _3 __ls_que_q_count 1` yields `1` when the queue holds elements and `0` when it is empty, so `head` only advances when an item is actually removed.

### Push

Pushing calls the shared builtin `__ls_builtin_quepush`, then refreshes the cached `tail` and copies the new count into `x`:

```text
funccall __ls_builtin_quepush "cell2, 0, 4, __ls_que_q_head, __ls_que_q_count, 7" __ls_que_q_count
op add __ls_que_q_tail __ls_que_q_head __ls_que_q_count
op mod __ls_que_q_tail __ls_que_q_tail 4
op add x __ls_que_q_count 0
```

## Complexity

All five queue operations execute in constant time:

| Operation | Complexity |
| --- | --- |
| queue_push / queue_pop / queue_front / queue_size / queue_clear | O(1) |

## Summary

A `queue` gives you constant-time `O(1)` **FIFO** buffering via a ring buffer over `[base, base+size)`, tracked by `__ls_que_<name>_head`, `__ls_que_<name>_tail`, and `__ls_que_<name>_count`. Check for `NaN` on empty reads, watch for `-1` on full pushes, and keep memory slices disjoint.

**Quick check:**
1. In `queue q cell2 0 4`, suppose `head == 3` and `count == 2`. What physical slot index does `tail` hold according to `tail == (head + count) % size`?
2. Why does `queue_pop(q)` compute `op min _3 __ls_que_q_count 1` before adding to `head`?

Sometimes a one-way conveyor belt is too rigid—you need to push urgent tasks to the front or trim stale entries from the back. Next up, we open both ends of the ring buffer in [Deque](deque.md).

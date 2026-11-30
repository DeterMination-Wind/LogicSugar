# Multi-Processor Concurrency

When your array hits hundreds of elements or you are scanning units and sorting every frame, a single micro/logic processor quickly turns into a slideshow. V6.0.0's **Multi-Processor Concurrency** lets you write one program on a **Master Processor** and automatically compile and deploy worker kernels to linked **Worker Processors** on save—all outputting 100% vanilla-compatible `mlog`, each independently respecting the `1,000`-instruction cap.

> 中文版：[../multithread.md](../multithread.md). Make sure you are comfortable with linked memory blocks (`cell1`/`bank1`) from [README.md](README.md).

## Minimal Runnable Example: Parallel Loop (`pfor`)

Link `processor1`, `processor2`, and `cell1` to your master processor, then write:

```text
workers pool "processor1 + processor2"
shared total cell1 0
pforbegin i 0 8 pool
  op add total total i
blockend
```

You can also open `Quick Reference -> Multi-Processor Concurrency` in-game to inspect the interactive mini-block preview and insert the template in one click:

![Quick Reference Multi-Processor Concurrency mini-block preview](../images/v6.0.0/en/08_quickref_drawer.png)

### Parameter Breakdown

1. **`workers <poolName> "<worker1 + worker2>"`**: Groups linked processors into a worker pool. Leave the optional 3rd `commMem` slot empty—V6.0.0 uses `v160+` direct processor messaging and marks non-empty `commMem` invalid.
2. **`shared <var> [memory] [slot]`**: Declares shared state across processors (see the critical distinction below).
3. **`pforbegin <var> <start> <end> <pool>` ... `blockend`**: Splits `[start, end)` evenly across the master + all pool workers and joins automatically when all workers finish.

## Critical Distinction: Memory-Backed vs Direct `shared`

| Aspect | Memory-backed `shared x cell1 0` | Direct `shared x` (no memory block) |
| --- | --- | --- |
| Storage | `cell1` slot `0` | Master processor variable via direct worker read/write |
| Allowed contexts | Master, `workerbegin`, `pforbegin`, `offloaddef` (**everywhere**) | **Master and resident `workerbegin` ONLY** |
| Allowed in `pfor` / `offloaddef`? | **Yes (recommended)** | **No — rejected at compile time** |

> Warning: **Never** use a direct (non-memory-backed) `shared` variable inside `pforbegin` or `offloaddef`. The compiler explicitly rejects it to prevent silent lost updates.

## Choosing the Right Concurrency Pattern

- **Resident background worker (`workerbegin <processor>`)**: Best for a dedicated loop (e.g., display rendering or continuous unit patrol) running alongside the master.
- **Async offload (`offloaddef` + `asynccall` + `await`)**: Fire off a heavy calculation to a dedicated worker, keep doing master work, and `await` the result later.
- **Auto Parallel Ciura Shell Sort**: Enable **Auto Parallel Data Operations** (`logicsugar.autoDataParallel`) in Settings and declare a `workers` pool—`array_sort` will automatically parallelize across your pool with zero extra code.

## Pitfalls & Multiplayer Deployment Rules

- **No double-booking**: A single worker processor cannot belong to a `workers` pool, a `workerbegin` block, and/or an `offloaddef` simultaneously.
- **Keep `pfor` bodies pure**: Avoid `printfmt`, nested concurrency blocks, or raw `jump` instructions escaping the loop body.
- **Multiplayer reach**: `SugarMultiThread.deployWorkers` respects vanilla `Units.canInteract` range, team ownership, and privileged world-processor guards—if a worker is out of reach, the master still saves and warns you to move closer and re-save.

> **Next**: Check out [Compiler Sugar, IDE Tools & MDT Coexistence](compiler-and-ide.md) for `const`, `printfmt`, ternary `?:`, diagnostics, and MDT/Foo's Client compatibility.

# 多处理器并发

当你把数组开到上百格、每帧既要扫描全图单位又要做排序统计时，单台原版微处理器（每 tick 仅 2 条指令）或者逻辑处理器很快就会让你体会到什么叫“PPT 级刷新率”。V6.0.0 引入的**多处理器并发**（Multi-Processor Concurrency）就是把几台链接在一起的处理器拧成一股绳——你只需要在**主处理器**（Master Processor）里写一份代码，编译保存时 LogicSugar 会自动把拆出来的子程序分发部署到链接好的**工作处理器**（Worker Processors）上并行跑起来。本节我们覆盖 `workers` 处理器池、`shared` 共享变量、`workerbegin` 常驻线程、`pforbegin` 并行循环、`offloaddef` 异步卸载以及自动并行排序。

> English version: [en/multithread.md](en/multithread.md)。如果对处理器链接、内存块 `cell1`/`bank1` 还不熟，先回 [README.md](README.md) 的「内存块、地址与容量」补一下课。

## 核心直觉：一台发号施令，多台同步干活

动手写卡片之前，我们先搞清楚“多处理器并发在 Mindustry 里是怎么落地的”。Mindustry 原版并没有操作系统线程，LogicSugar 的做法是利用 `v160+` 处理器之间的直接读写通信（以及可选的内存块共享）：

- 你把 `processor1`、`processor2` 等工作处理器链接到主处理器上。
- 保存主处理器时，`SugarCompiler.compileBundle` 会一口气编出**主程序** + **每台工作处理器的独立内核程序**，并通过 `SugarMultiThread.deployWorkers` 自动把代码写入各个工作处理器。
- 每台处理器编译出来的依然是 100% 原版兼容的 `mlog`，并且**每一台都独立受 1000 条指令上限约束**。

## 最小可运行示例：并行循环 `pfor`

我们先用一个最直观的场景上手——把 `0..7` 共 8 轮循环分给主处理器 + `processor1` + `processor2` 一起跑，并把结果汇总到内存块共享变量里：

```text
workers pool "processor1 + processor2"
shared total cell1 0
pforbegin i 0 8 pool
  op add total total i
blockend
```

在游戏内打开「速查手册 → 多处理器并发」，也能看到交互式的迷你积木预览，点一下就能把最小模板插进画布：

![速查手册中的多处理器并发迷你积木预览](../images/v6.0.0/zh/08_quickref_drawer.png)

### 逐项拆解

1. **`workers <池名> "<工作处理器列表>"`**（处理器池声明）：把用 `+` 连接的多个已链接处理器编成一个**工作池**（Worker Pool），例如 `"processor1 + processor2"`。注意第 3 槽 `commMem` 目前必须留空（走 `v160+` 直连通信），填了非空内存名会在编辑器直接标红拦截。
2. **`shared <变量名> [内存块] [槽位]`**（共享变量声明）：声明跨处理器共享的状态。它有两种完全不同的工作模式，务必分清（见下文对比表）。
3. **`pforbegin <循环变量> <起点> <终点> <池名>` ... `blockend`**（并行循环）：把 `[起点, 终点)` 区间自动按核心数（主处理器 + 池内全部工作处理器）切块并发执行，全部完成后主处理器自动汇合并继续往下走。

## 关键辨析：`shared` 内存块模式 vs 直连模式

这是多处理器里最容易写混的一对概念，我们在动手写复杂逻辑前先把边界划死：

| 对比项 | 内存块型 `shared x cell1 0` | 直连型 `shared x`（不填内存块） |
| --- | --- | --- |
| 底层存储 | 读写 `cell1` 第 `0` 槽 | 存储在主处理器变量，由工作处理器跨处理器直读/直写 |
| 允许使用的场景 | 主程序、常驻 `workerbegin`、并行 `pforbegin`、异步 `offloaddef` **全场景通用** | **仅限主程序与常驻 `workerbegin`** |
| 能否在 `pfor` / `offloaddef` 中使用 | **推荐，完全支持** | **禁止！编译期会直接报错拦截** |
| 适用场景 | 多核并行计算、归约、跨核交换数组/标量 | 主控与单台常驻后台线程之间的轻量信号量 |

> 警告：**绝对不要**试图在 `pforbegin` 或 `offloaddef` 里读写不绑内存块的直连型 `shared` 变量！V6.0.0 编译器会在 `analyze()` / `rejectDirectSharedAccess()` 阶段直接拒绝这种写法，防止出现看似没报错、实际结果被静默丢弃的并发幽灵 Bug。

## 三种并发模型怎么选？

除了上面演示的 `pforbegin`，LogicSugar 还提供了常驻后台核与异步函数卸载。不要看到哪个顺眼就乱用，按场景对号入座：

### 1. 常驻后台线程：`workerbegin`

适合“主控管生产/调度，另一台处理器死循环盯屏幕绘图或巡检单位”的场景：

```text
workers pool "processor1"
shared alertFlag
workerbegin processor2
  ifbegin alertFlag notEqual 0
    print "WARNING"
    printflush message1
  blockend
blockend
```

### 2. 异步函数卸载：`offloaddef` + `asynccall` + `await`

适合“某段纯计算太重，我想先扔给 `processor3` 算着，主处理器顺手干点别的，等一会儿再拿返回值”的场景：

```text
offloaddef heavyCalc x,y value processor3
  op pow _r x y
  return "_r"
blockend
asynccall heavyCalc "3, 4"
print "主处理器不用干等"
await heavyCalc ans
```

### 3. 自动并行排序（Auto Parallel Ciura Shell Sort）

如果你在设置里打开了**数据结构操作自动多线程加速**（`logicsugar.autoDataParallel`），且程序里已经声明了 `workers` 处理器池，那么调用 `array_sort` 对大数组排序时，编译器会自动启用**并行 Ciura 希尔排序**（Parallel Ciura Shell Sort），把排序任务自动分发给池内处理器协同完成，你连一行并发代码都不用多写！

## 易错点与联机部署须知

- **处理器冲突红线**：同一台工作处理器**不能**同时属于 `workers` 池、常驻 `workerbegin` 或多个 `offloaddef` 的宿主，否则编译期会直接报错。
- **禁止在 `pfor` 内使用有副作用或跨块跳转语句**：`pforbegin` 循环体里不要放 `printfmt`、嵌套并发块或跳出循环边界的裸 `jump`，编译器会拦截这类不安全操作。
- **多人联机交互距离**：联机模式下自动部署工作处理器受原版 `Units.canInteract` 交互半径限制——如果某台工作处理器离你太远，主处理器仍会保存成功，但会弹出警告提示你“走近一点再保存一次”。
- **跨阵营与特权处理器保护**：普通处理器不能自动往敌方处理器或特权世界处理器（World Processor）里写代码，会被自动跳过并给提示。

## 小结与思考

多处理器并发的核心心法就三句：**分工清晰（一台处理器只干一类活）、共享靠内存（`pfor`/`offloaddef` 一律用内存块型 `shared`）、每核守预算（单核不超 1000 指令）**。

> **思考题**：假设你链接了 3 台逻辑处理器做 `pfor` 并行计算，为什么把累加变量写成 `shared sum cell1 0` 在极高并发下仍可能出现竞态？如果要做到零竞态，你会怎么把每轮结果先写进 `array partial cell1 0 8` 再由主处理器汇总？
>
> **下一节预告**：写完多核并发还想把代码再压缩得更优雅、同时和 Mlog Dev Tools 愉快共存？下一节我们去看 [V6.0.0 编译器糖、IDE 效率工具与 MDT 共存](compiler-and-ide.md)。

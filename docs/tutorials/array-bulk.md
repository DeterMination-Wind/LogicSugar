# 数组批量运算（array bulk）

> 返回 [教程目录](README.md) · 上一章 [一维数组](array.md) · 下一章 [矩阵](matrix.md)

上一章我们学会了用 `buf[i]` 读写单个元素，但实战里你肯定经常遇到更头疼的需求：给整段内存求和、找最大值、一键清零，或者按大小排个序。要是每次都自己手撸 `for` 循环，既费时间又占指令数。**数组批量运算**（Array Bulk Operations）就是专门替你包办这类整段操作的内置函数全家桶。本节我们会一次性过完 14 个常用批量函数的速查表、底层注入函数的转译方式、复杂度预算，以及几个必须留神的版本断代说明。

## 什么时候用

当你需要一次性处理整段数组——包括求和、求平均值、找最值、计数、查找、批量填充、整段复制、升序/降序排序、反转、批量替换、交换两个元素，以及在有序数组里做二分查找——直接调用这组函数就行，**不要**再手写冗长的 `for` 循环去硬扫。

用起来也很省事：这组函数直接复用你已有的 `array` 或 `matrix` 声明卡，不需要额外放新的声明卡，只要把已声明的数组名传进去即可。传入矩阵时，编译器会自动按行主序把它摊平成 `rows*cols` 个连续元素来处理。

## 函数速查表

下面这张表收齐了全部 14 个数组批量运算函数，建议写逻辑时随手对照：

| 函数 | 参数 | 返回 | 说明 |
| --- | --- | --- | --- |
| `array_sum(buf)` | 数组 | 总和 | 全部元素相加 |
| `array_avg(buf)` | 数组 | 平均值 | `array_sum / size` |
| `array_min(buf)` | 数组 | 最小值 | 1 参 `array_min` 是数组运算 |
| `array_max(buf)` | 数组 | 最大值 | 1 参 `array_max` 是数组运算 |
| `array_count(buf, v)` | 数组, 值 | 出现次数 | 无匹配返回 0 |
| `array_find(buf, v)` | 数组, 值 | 首个下标 | 无匹配返回 -1 |
| `array_fill(buf, v)` | 数组, 值 | 无意义哨兵 | 把整段写成 v |
| `array_copy(dst, src)` | 目标, 源 | 无意义哨兵 | 要求两者长度相同 |
| `array_sort(buf)` | 数组 | 无意义哨兵 | 升序排序（原地） |
| `array_sort_desc(buf)` | 数组 | 无意义哨兵 | 降序排序（原地） |
| `array_reverse(buf)` | 数组 | 无意义哨兵 | 原地反转 |
| `array_replace(buf, old, neu)` | 数组, 旧值, 新值 | 替换次数 | 等于 old 的写成 neu |
| `array_swap(buf, i, j)` | 数组, 下标 i, 下标 j | 无意义哨兵 | 交换两个下标 |
| `array_lower_bound(buf, v)` | 数组, 值 | 下标或 -1 | 要求数组已升序 |

> 提示：编辑器菜单与积木里显示的是新名字（如 `array_sum`）；旧短名（如 `sum`）为了兼容旧存档仍能正常解析，但新写的卡片一律用新名。

动手调用前，先把这三条边界划清楚：

- **单参 vs 双参 `min` / `max`**：`min(a, b)` / `max(a, b)` 传两个参数时走的是原版数学内置运算，用来比两个数大小；只有单参形式（以及明确的 `array_min` / `array_max`）才走数组批量运算。
- **`len(buf)` 独立于批量运算**：`len(buf)` 是编译期直接折叠的数组长度（见 [array.md](array.md)），归属于数组基础表达式，不走本页的批量注入函数。
- **区分返回值与无意义哨兵**：`array_fill` / `array_copy` / `array_sort` / `array_sort_desc` / `array_reverse` / `array_swap` 属于“积木型”原地修改操作，本身没有有意义的表达式返回值；如果在 `Expr` 里硬拿变量去接它，拿到的只是实现层面的哨兵值，**千万不要**读取或依赖它。

## 转译示例

所有数组批量运算都会编译成对**注入函数**（Injected Function）`__ls_builtin_arr*` 的 `funccall` 调用，传进去的参数就是内存块名加上字面量 `base` 和 `size`。在 `normal` 模式下，同一个子程序全程序只生成一份、到处共享，非常省指令。

先看一个最小可跑的求和示例：

```text
array buf cell1 0 8
x = array_sum(buf)
```

编译产物极其清爽：

```text
funccall __ls_builtin_arrsum "cell1, 0, 8" x
```

其余常用批量运算的转译对照如下，你可以一眼看清各自对应的底层子程序名与参数顺序：

```text
x = array_avg(buf)           -> funccall __ls_builtin_arravg     "cell1, 0, 8" x
x = array_min(buf)           -> funccall __ls_builtin_arrmin     "cell1, 0, 8" x
x = array_max(buf)           -> funccall __ls_builtin_arrmax     "cell1, 0, 8" x
x = array_count(buf, 3)      -> funccall __ls_builtin_arrcount   "cell1, 0, 8, 3" x
x = array_find(buf, i)       -> funccall __ls_builtin_arrindexof "cell1, 0, 8, i" x
array_fill(buf, 5)           -> funccall __ls_builtin_arrfill    "cell1, 0, 8, 5" x
array_sort(buf)              -> funccall __ls_builtin_arrsort    "cell1, 0, 8, 1" x
array_sort_desc(buf)         -> funccall __ls_builtin_arrsort    "cell1, 0, 8, -1" x
array_reverse(buf)           -> funccall __ls_builtin_arrrev     "cell1, 0, 8" x
array_replace(buf, 1, 9)     -> funccall __ls_builtin_arrrepl    "cell1, 0, 8, 1, 9" x
array_swap(buf, i, j)        -> funccall __ls_builtin_arrswap    "cell1, 0, i, j" x
array_lower_bound(buf, 3)    -> funccall __ls_builtin_arrbsearch "cell1, 0, 8, 3" x
```

如果是矩阵，编译器会自动按行主序摊平，把 `rows * cols` 当成总长度传进去：

```text
matrix m cell1 0 2 3
x = array_sum(m)
```

产物里长度自动变成了 `6`：

```text
funccall __ls_builtin_arrsum "cell1, 0, 6" x
```

再看 `array_copy(a, b)`，它要求目标和源的长度完全一致（矩阵与数组混用时，按矩阵摊平后的 `rows * cols` 来比对）：

```text
array a cell1 0 8
array b cell1 8 8
array_copy(a, b)
```

产物：

```text
funccall __ls_builtin_arrcopy "cell1, 0, cell1, 8, 8" x
```

## 复杂度

处理器每个 tick 能跑的指令数有限，调用批量运算前先瞄一眼它们的复杂度：

| 操作 | 复杂度 | 说明 |
| --- | --- | --- |
| `array_sum` / `array_avg` / `array_min` / `array_max` | O(n) | 一遍扫描 |
| `array_count` / `array_replace` | O(n) | 一遍扫描 |
| `array_find` | O(n) 最坏；命中即停 | 找到第一个匹配后不再读取后续元素 |
| `array_fill` / `array_copy` / `array_reverse` | O(n) | 每个元素一次 |
| `array_sort` / `array_sort_desc` | O(n^1.5) ~ O(n²) | 希尔排序（间隔 `size/2, size/4, …, 1`）；大数组要注意 1000 条指令与运行时间 |
| `array_swap` | O(1) | 固定 4 条读写 |
| `array_lower_bound` | O(log n) | 要求升序；未命中返回 -1 |

## 使用须知

这部分进入机制与避坑深水区，建议逐条扫一遍再上生产：

- **参数必须是已声明的数组名**：这里只认已声明的 `array` / `matrix` 名字，不能传表达式或其他数据结构的名字，否则编译期直接报错。
- **`array_copy` 要求等长**：两个参数的元素总数必须严丝合缝；矩阵和数组混用时，按矩阵摊平后的 `rows*cols` 与数组 `size` 比较。
- **`array_sort` / `array_sort_desc` 采用原地希尔排序**：算法每轮对间隔 `size/2, size/4, …, 1` 的子序列做插入排序，最后一轮退化成普通插入排序。它胜在原地排序、零辅助内存，而且整个子程序固定只占约 33 条指令；面对随机或逆序数据比过去的普通插入排序快得多，但几百个元素的数组跑起来依然会明显变慢（毕竟处理器每 tick 只执行固定条数指令）。
- **断代说明（`v5.0.0` → 下一版）**：排序内置函数体的指令序列发生了变更。如果你在旧版本保存过、且用过 `sortasc` / `sortdesc` 的处理器，重开时载体校验会失败，编辑器会自动回落到原版视图——`array` 声明卡和排序卡片会显示成原始 `mlog` 指令。不用紧张，重新放一次排序卡片就能恢复正常。这是「反编译安全门逐指令比对产物」机制下的预期行为，属于正常保护措施。
- **断代说明（`v5.1.1` → 下一版）**：`indexof` 的内置函数体为了实现“命中即停”新增了一条跳出循环的 `jump` 指令，`copy` 修复了读/写基址写反的 bug（同块 `copy` 不再反向、跨块不再写错区域）。因此在 `v5.1.1` 及更早版本保存过、且用过这两个内置的处理器，重开时载体校验同样会失败并回落到原版视图；重新放一次对应的数组运算卡片即可恢复。这是修复正确性的必要代价。
- **`array_lower_bound` 必须喂升序数组**：它只在升序数组上保证结果正确；数组没排好序时结果未定义。如果你手里是降序数组，记得先调一次 `array_sort` 再查。
- **别读取无返回值操作的哨兵**：`array_fill` / `array_copy` / `array_sort` / `array_sort_desc` / `array_reverse` / `array_swap` 都没有有意义的返回值，直接当语句积木用就好，不要在表达式里依赖它们的返回。
- **越界不额外兜底**：`array_lower_bound` / `array_swap` 等函数运行时不做额外的越界检查，调用 `array_swap` 时务必确保传入的下标合法。
- **容量与内存区间**：沿用数组本身的规则，详见 [array.md](array.md) 的容量与重名说明。

## 本节小结

这一章我们把 14 个数组批量运算函数摸了一遍，弄清了它们如何统一转译为共享的 `__ls_builtin_arr*` 子程序，也看明白了原地希尔排序的性能特点、二分查找的升序前提以及两次版本断代的恢复办法。

**思考题**：
1. 为什么在同一个处理器里多次调用 `array_sort(buf)`，`normal` 模式下并不会让指令数成倍暴涨？
2. 如果你手头有一个长度 64 的数组，需要先做一次降序展示，随后又要高频判断某个数字在不在数组里，直接拿降序数组调 `array_lower_bound` 会出什么问题？应该怎么处理？

一维数组和它的批量工具都配齐了，但如果你的数据天生带着“行”和“列”——比如棋盘、网格地图或者状态矩阵——全靠自己算 `i * cols + j` 还是容易算晕。下一章 [矩阵](matrix.md) 我们就来让编译器接管二维寻址。

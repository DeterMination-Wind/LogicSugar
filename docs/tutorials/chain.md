# 链表（chain）

> 返回 [教程目录](README.md) · 上一章 [小顶堆](heap.md) · 下一章 [合并内存](span.md)

前面几章的数据结构都帮你把存储规则定死了，但遇到邻接表、LRU 缓存、空闲节点池或者复杂图结构时，你需要亲手掌控「哪个节点连向哪个节点」。LogicSugar 为此提供了**链表**（Linked List，声明关键字 `chain`）。它会帮你把内存切成一个个「值槽 + `next` 槽」的节点，并内置一条用来回收和分配节点的**空闲链**（Free List）；至于节点怎么串联、表头指到哪里，则交给你用 `chain_link` 和 `chain_set_head` 自由编排。本章会带你从零初始化链表、跑通分配与链接流程、拆解底层转译产物，并把成环、重复释放这类致命坑点提前标红。

## 适用场景

当你需要自己管理节点生命周期和链接关系时，选用 `chain`：比如图的邻接表、LRU 双向/单向淘汰链、对象/空闲节点池以及各种自定义图结构。如果你只需要按顺序存一组数，回头用 `list` 会省心得多。

## 声明与布局

声明一条链表的语法如下：

```text
chain <name> <memory> <base> <size>
```

其中 `<size>` 是节点总数。因为每个节点 `i` 都要存一个数值和一个指向下一节点的下标，所以节点 `i` 占用两个连续槽：

```text
value 槽：base + 2*i
next  槽：base + 2*i + 1      next = -1 表示链尾
占用区间：[base, base + 2*size)
```

如果 `base + 2*size` 超出内存块容量，编译期会直接报错。

除了内存块里的节点数组，`chain` 还维护了两个隐藏状态变量：

```text
__ls_chn_c_head     链表头节点下标，-1 = 空链
__ls_chn_c_free     空闲链头，-1 = 无空闲节点
```

这里必须先立一条铁律，千万别踩坑：

> **注意：首次使用前必须调用 `chain_init(c)` 或 `chain_clear(c)`！**
> 在 mlog 里未赋值的变量默认读作 `0`。如果你跳过初始化直接调用 `chain_alloc`，底层会把 `__ls_chn_c_free = 0` 误当成「0 号节点空闲」，把整条空闲链和表头全搞乱。而且**处理器重载后 `head` 和 `free` 都会回到 `0`**，同样需要重新初始化。

## 最小示例

我们先一起走一遍标准的手工建链流程：初始化空闲链 -> 申请两个节点 -> 写入值 -> 用 `chain_link` 串起来 -> 用 `chain_set_head` 设好表头：

```text
chain c cell1 2 4
chain_init(c)

a = chain_alloc(c)
b = chain_alloc(c)
chain_set(c, a, 10)
chain_set(c, b, 20)

chain_link(c, a, b)
chain_set_head(c, a)

// 现在链表为：a(10) -> b(20) -> -1
head = chain_head(c)
next_id = chain_next(c, head)
n = chain_len(c)
```

注意看顺序：`chain_alloc` 只是从空闲链里摘一个空节点给你（分配出来的节点 `next` 槽会自动置为 `-1`），它不会自动帮你接进链表；真正把节点挂上链，全靠你显式调用 `chain_link` 和 `chain_set_head`。

## 函数速查

链表的操作颗粒度很细，10 个函数各司其职：

| 函数 | 参数 | 返回 | 说明 |
| --- | --- | --- | --- |
| `chain_init(c)` / `chain_clear(c)` | 链 | `size`（哨兵） | `head = -1`，空闲链重建为 `0→1→…→size-1→-1` |
| `chain_alloc(c)` | 链 | 节点下标或 `-1` | 从空闲链摘一个节点；空闲链空返回 `-1` |
| `chain_free(c, i)` | 链, 下标 | `1` / `-1` | 从链表摘掉节点 `i` 并挂回空闲链；非法下标返回 `-1` |
| `chain_get(c, i)` | 链, 下标 | 节点值或 `NaN` | 越界返回 `NaN` |
| `chain_set(c, i, v)` | 链, 下标, 值 | `1` / `-1` | 越界不写入，返回 `-1` |
| `chain_next(c, i)` | 链, 下标 | `next` 或 `-1` | 越界返回 `-1` |
| `chain_link(c, i, next)` | 链, 下标, 下一个 | `1` / `-1` | 把 `i` 的 `next` 设为 `next`；`next` 可以是 `-1`（链尾）；`index` 无效返回 `-1` |
| `chain_set_head(c, i)` | 链, 下标 | `1` | 设置链表头；任何值都接受 |
| `chain_head(c)` | 链 | 头下标或 `-1` | 读隐藏 `head` |
| `chain_len(c)` | 链 | 节点个数 | 从 `head` 遍历计数；空链 `0` |

> 提示：编辑器菜单与积木显示的是新名字（如 `chain_init`）；旧短名（如 `cinit`）仍能解析已有存档，但新写的卡片一律推荐使用新名。

为了写遍历代码时更顺手，你可以用下面这些**方法糖**：

- 读节点值：`c[i]` 或 `c.get(i)` 等价于 `chain_get(c, i)`
- 读表头：`c.head()` 等价于 `chain_head(c)`
- 读后继：`c.next(i)` 等价于 `chain_next(c, i)`
- 算长度：`c.len()` 或 `c.length()` 等价于 `chain_len(c)`

> **易错提醒**：`chain_get(c, i)` 和 `chain_set(c, i, v)` 都是直接**按节点下标**读写，它们不会沿着链表数第 `i` 个节点。如果你想按链表顺序遍历，请老老实实配合 `chain_head` 和 `chain_next` 一步步往后走。

## 转译示例

接下来我们收紧一下视角，拆开几段典型操作的 mlog 产物，看看隐藏状态和越界守卫到底是怎么落地的。

### 初始化

```text
chain c cell1 2 4
x = chain_init(c)
```

产物：

```text
op sub __ls_chn_c_head 0 1
op add __ls_chn_c_free 0 0
funccall __ls_builtin_chninit "cell1, 2, 4" x
```

先直接把 `__ls_chn_c_head` 写成 `-1`、`__ls_chn_c_free` 写成 `0`，再调用 `__ls_builtin_chninit` 把整条空闲链串成 `0→1→…→size-1→-1` 并返回 `size`。

### 读取头下标

```text
x = chain_head(c)
```

产物：

```text
op add x __ls_chn_c_head 0
```

单条指令直接读隐藏变量，零额外开销。

### 分配节点

```text
x = chain_alloc(c)
```

产物：

```text
op add _1 __ls_chn_c_free 0
funccall __ls_builtin_chnnew "cell1, 2, __ls_chn_c_free" __ls_chn_c_free
op add x _1 0
```

先把当前空闲链头暂存到 `_1`，接着让 `__ls_builtin_chnnew` 把 `__ls_chn_c_free` 推进到下一个空闲节点，最后把旧链头作为新节点下标返回。

### 读取节点值（带越界守卫）

```text
x = chain_get(c, i)
```

产物：

```text
op lessThan _1 i 0
op greaterThanEq _2 i 4
op or _3 _1 _2
op mul _4 i 2
op add _4 2 _4
op add _5 _4 1
op mul _3 _3 _5
op sub _4 _4 _3
read x cell1 _4
```

这段无分支守卫非常干净：正常情况下地址算出来是 `base + 2*i`；一旦 `i < 0` 或 `i >= size`，`_3` 变为 `1`，后面的减法会把目标地址 `_4` 精准拉到 `-1`，最终 `read` 越界读出 `NaN`，既不破坏内存也不需要跳转分支。

### 其它操作

```text
x = chain_set(c, i, 5)     -> funccall __ls_builtin_chnset  "cell1, 2, 4, i, 5" x
x = chain_next(c, i)       -> funccall __ls_builtin_chnnext "cell1, 2, 4, i" x
x = chain_link(c, i, j)    -> funccall __ls_builtin_chnlink "cell1, 2, 4, i, j" x
x = chain_len(c)           -> funccall __ls_builtin_chnlen  "cell1, 2, __ls_chn_c_head" x
```

至于 `chain_free`，它的展开会相对复杂：产物会先计算有效标志，再调用内置函数从链表中摘除节点并返回新的头下标，最后在调用点回写 `head` 与 `free`，并返回 `1`（成功）或 `-1`（失败）。

## 复杂度

因为 `chain` 是单向链表，按节点下标直接读写都是常数时间，而需要顺着链找前驱或数长度的操作则是线性的：

| 操作 | 复杂度 | 说明 |
| --- | --- | --- |
| `chain_init` / `chain_clear` | `O(size)` | 重建整条空闲链 |
| `chain_alloc` | `O(1)` | 摘空闲链头 |
| `chain_free` | `O(n)` | 需要在 `next` 链上找 `i` 的**前驱节点**（Predecessor）（`i` 是头时 `O(1)`） |
| `chain_get` / `chain_set` / `chain_next` / `chain_set_head` / `chain_head` / `chain_link` | `O(1)` | 直接读写 |
| `chain_len` | `O(n)` | 从头遍历计数 |

## 避坑指南

链表给了你极高的自由度，但也把结构安全性的责任交到了你手里。写代码时请死守下面这几条红线：

- **必须先初始化**：首次使用前务必调用一次 `chain_init(c)` 或 `chain_clear(c)`；处理器重载后 `head` 与 `free` 会回到 `0`，必须重新初始化。
- **`chain_get` / `chain_set` 按下标访问**：它们直接定位 `base + 2*i`，不会顺着 `next` 指针走；按链表顺序遍历请配合 `chain_head` + `chain_next`。
- **严防链表成环**：`chain_link` 不会替你检查环。一旦把 `next` 指回已经在链上的节点，整条链就形成死环，`chain_len` 和 `chain_free` 都会陷入死循环永不终止。链表不变量必须由使用者自己维护。
- **严禁重复释放**：`chain_free` 不会检测重复释放。对已经在空闲链上的节点再次调用 `chain_free`，会把空闲链自己绕成环，之后每次分配都会出错。节点一旦释放，就不要再碰它，更不要二次 `chain_free`。
- **节点分配与接入分离**：`chain_alloc` 负责分配、`chain_free` 负责回收；刚分配出来的节点 `i`，其 `next` 槽会被置为 `-1`，记得用 `chain_link` 和 `chain_set_head` 把它真正接入链表。
- **容量与越界**：占用区间 `[base, base + 2*size)`，`base + 2*size` 超出内存块容量时编译期报错。
- **重名与跨模块**：禁止与其它链、数组/矩阵、用户函数或其它数据结构声明卡重名；跨模块区间重叠属于已知限制，请手动错开内存段。

## 本节小结

`chain` 用 `2 * size` 的双槽布局搭配 `head`、`free` 两个隐藏变量，为你提供了一套轻量级的手工节点池与单向链表。日常使用牢记四件事：**先调 `chain_init`、区分下标访问与顺序遍历、绝不成环、绝不重复释放**，就能安全搭出邻接表和 LRU 等高阶结构。

**思考题：**

1. 为什么释放链表头节点时 `chain_free` 只需要 `O(1)`，而释放链尾节点却要 `O(n)`？
2. 假设你用 `chain` 维护了一个节点池，想要从空闲链拿到一个新节点并把它插到链表最前面（头插法），需要依次调用哪几个函数？

到此为止，我们已经把单个内存块上的主流数据结构都逛了一遍。如果某天一块 `cell1` 的 64 个槽或者 `bank1` 的 512 个槽装不下你的数据，怎么办？下一章我们来看如何把多块内存无缝拼成一整片大地址空间——[合并内存](span.md)。

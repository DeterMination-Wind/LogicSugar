# 双端队列（deque）

> 返回 [教程目录](README.md) · 上一章 [队列](queue.md) · 下一章 [位集](bitset.md)

学完栈和队列，你很快会遇到更刁钻的活：平时按顺序排队干活，偶尔冒出一条高优先级警报得直接插到队首；或者写滑动窗口、单调队列时，既要从队尾淘汰过期元素，又要从队首读取极值。栈只开一头，队列一进一出各管一头，碰到两头都要进出的场景就捉襟见肘了。本章要讲的 **双端队列**（Deque, Double-Ended Queue）把两者的本事合二为一——队首和队尾都能在 `O(1)` 时间内插拔。接下来我们先用最小示例把 `deque` 跑起来，对照看清它的声明卡、8 个核心函数与方法糖、高频踩坑点，最后拆解它如何复用队列内核并完成队首前插。

## 什么时候用

你可以把双端队列想成一条两头都开了门的单行道车库：车可以从前门进出，也能从后门进出。

只要你的逻辑碰到下面这些玩法，直接上 `deque`：

- **滑动窗口与单调队列**：新元素从队尾进、把不如它的旧元素从队尾踢掉，过期的老元素从队首淘汰。
- **双端 BFS（0-1 BFS）**：代价为 0 的边塞进队首优先走，代价为 1 的边塞进队尾慢慢排。
- **支持插队的任务队列**：普通任务走队尾排队，紧急修复任务直接 `deque_push_front` 插到最前面。

## 声明卡

我们先跑一个最小示例，把一个元素塞到队尾，再把一个紧急元素插到队首，最后看一眼队尾是谁：

```text
deque d cell2 0 4
a = deque_push_back(d, 7)
b = deque_push_front(d, 99)
last = deque_back(d)
```

第一行就是双端队列的 **声明卡**（Declaration Card）：

```text
deque <name> <memory> <base> <size>
```

四个字段和队列完全一致：`name` 是双端队列名，`memory` 是内存块，`base` 是起始地址，`size` 是容量上限。示例 `deque d cell2 0 4` 占用 `cell2` 地址 `0..3`（区间 `[0, 4)`）。

底层它和队列一样采用 **环形缓冲**（Ring Buffer），状态保存在三个隐藏变量里（注意前缀换成了 `__ls_deq_`）：

```text
__ls_deq_d_head     队首物理下标
__ls_deq_d_tail     队尾物理下标（下一个可写位置）
__ls_deq_d_count    当前元素个数
```

同样严格维护不变式：`tail == (head + count) % size`。

## 函数速查表

因为两头都能读写，双端队列一共提供了 8 个函数。记名字的时候抓牢一个规律：`front` 永远对应队首，`back` 永远对应队尾，写起来就不会左右互搏：

| 函数 | 参数 | 返回 | 说明 |
| --- | --- | --- | --- |
| `deque_push_front(d, v)` | 双端队列, 值 | 新元素个数或 -1 | 队首插入；满时返回 -1 且不写入 |
| `deque_push_back(d, v)` | 双端队列, 值 | 新元素个数或 -1 | 队尾插入；满时返回 -1 且不写入 |
| `deque_pop_front(d)` | 双端队列 | 队首元素 | 空时返回 NaN |
| `deque_pop_back(d)` | 双端队列 | 队尾元素 | 空时返回 NaN |
| `deque_front(d)` | 双端队列 | 队首元素 | 空时返回 NaN，不出队 |
| `deque_back(d)` | 双端队列 | 队尾元素 | 空时返回 NaN，不出队 |
| `deque_size(d)` | 双端队列 | 元素个数 | O(1) |
| `deque_clear(d)` | 双端队列 | 0 | 清空 head/tail/count |

> 提示：编辑器菜单与积木显示的是新名字（如 `deque_push_front`）；旧短名（如 `dpushf`）仍能解析已有存档，但新写的卡片一律用新名。

读取和计数同样配有 **方法糖**（Method Sugar）：

- `d.front()` / `d.peekFront()` 等价于 `deque_front(d)`
- `d.back()` / `d.peekBack()` 等价于 `deque_back(d)`
- `d.size()` / `d.count()` 等价于 `deque_size(d)`

## 常见易错点与使用须知

双端队列的接口比队列多一倍，动手写业务前先把下面几条边界钉死，免得调 bug 调到怀疑人生：

- **空 deque**：`deque_pop_front` / `deque_pop_back` / `deque_front` / `deque_back` 统统返回 `NaN`，且三个隐藏状态变量保持不变。
- **满 deque**：`deque_push_front` / `deque_push_back` 返回 `-1` 且拒绝写入，已有元素不受影响。
- **两端语义要分清**：`front` 代表前端（队首，对应 `deque_push_front` / `deque_pop_front`），`back` 代表后端（队尾，对应 `deque_push_back` / `deque_pop_back`）。底层读取时，`deque_front` 读的是 `head`，而 `deque_back` 读的是 `(head + count + size - 1) % size`（因为 `tail` 指向的是下一个可写空位，真正的最后一个有效元素在它前一格）。
- **状态不持久化**：三个隐藏变量在处理器重载后都会回到 `0`；如果内存块里还残留着旧数据，开局先调一次 `deque_clear(d)`。
- **容量**：占用区间 `[base, base+size)`，`base + size` 超出内存块容量会在编译期报错。
- **共用内存块**：队列与双端队列可以共用同一内存块的不同区间（只要区间互不重叠就行），但跨模块的重叠不会被自动拦截，地址规划务必自己把关。

## 转译示例

下面我们切入底层产物，重点观察三件事：看队尾怎么避免负数取模、队尾插入怎么偷懒复用队列代码、队首插入怎么倒退 `head`。

### 大小

```text
deque d cell2 0 4
x = deque_size(d)
```

产物：

```text
op add x __ls_deq_d_count 0
```

一如既往，单条指令直接读 `__ls_deq_d_count`。

### 看队尾

队尾有效元素的物理下标是 `(head + count + size - 1) % size`（多加一个 `size` 是为了防止减 1 时出现负数）：

```text
x = deque_back(d)
```

产物：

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

前 5 行算出队尾元素的物理下标 `_3`，后 5 行则和队列的空守卫如出一辙：为空时把 `_1` 拉到 `-1`，越界 `read` 返回 `NaN`。

### 队尾插入

```text
x = deque_push_back(d, 7)
```

产物：

```text
funccall __ls_builtin_quepush "cell2, 0, 4, __ls_deq_d_head, __ls_deq_d_count, 7" __ls_deq_d_count
op add __ls_deq_d_tail __ls_deq_d_head __ls_deq_d_count
op mod __ls_deq_d_tail __ls_deq_d_tail 4
op add x __ls_deq_d_count 0
```

眼尖的你一定注意到了：队尾插入直接复用了队列的注入函数 `__ls_builtin_quepush`！如果你的程序里同时用到了 `queue` 和 `deque`，两家还能共享同一份注入函数体，非常省指令空间。

### 队首插入

```text
x = deque_push_front(d, 7)
```

产物：

```text
funccall __ls_builtin_deqpushf "cell2, 0, 4, __ls_deq_d_head, __ls_deq_d_count, 7" __ls_deq_d_head
op add _0 __ls_deq_d_count 1
op min __ls_deq_d_count _0 4
op add __ls_deq_d_tail __ls_deq_d_head __ls_deq_d_count
op mod __ls_deq_d_tail __ls_deq_d_tail 4
op add x __ls_deq_d_count 0
```

队首插入走的是专用注入函数 `__ls_builtin_deqpushf`：它会先把 `head` 往前挪一格并写入值，将新的 `head` 返回回来；调用点紧接着用 `min(count + 1, size)` 修正 `count`，最后再按不变式重新同步 `tail`。

## 复杂度

| 操作 | 复杂度 |
| --- | --- |
| `deque_push_front` / `deque_push_back` / `deque_pop_front` / `deque_pop_back` / `deque_front` / `deque_back` / `deque_size` / `deque_clear` | O(1) |

全部 8 个操作都是 `O(1)`。如果你拿不定主意某个场景到底要当栈用还是当队列用，甚至中途要切换方向，直接上 `deque` 也不会带来额外的复杂度负担。

## 本节小结

这一节我们学会了两端皆可进出的 **双端队列**（Deque）：通过 `deque <name> <memory> <base> <size>` 声明环形缓冲，靠 `front`/`back` 两套对称接口在 `O(1)` 时间内完成头尾插拔；队尾插入复用 `__ls_builtin_quepush`，队首插入调用 `__ls_builtin_deqpushf` 先动 `head` 再同步 `count` 与 `tail`。

留两道思考题检验一下理解：
1. 在 `deque_back(d)` 的公式 `(head + count + size - 1) % size` 里，既然 `(head + count - 1) % size` 看起来更短，为什么要多加一个 `size`？
2. 如果你只使用 `deque_push_back` 和 `deque_pop_back`，它其实等价于哪一种数据结构？

到这里，线性缓冲三兄弟（栈、队列、双端队列）就全部凑齐了。不过要是你手里有上百个开关或已访问标记要存，每个布尔值都独占一整个内存槽就太奢侈了——下一章我们去看看能把 1 个槽掰成 64 个开关用的 [位集](bitset.md)。

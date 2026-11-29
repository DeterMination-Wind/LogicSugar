# 队列（queue）

> 返回 [教程目录](README.md) · 上一章 [栈](stack.md) · 下一章 [双端队列](deque.md)

上一章我们用栈搞定了“后来者居上”的场景，但更多时候我们需要讲规矩、按先来后到排队——比如建筑修理队列、按顺序派发给单位的任务列表，或者一层层往外扩散的广度优先搜索。如果硬拿普通数组从头删元素，每出队一次就得把后面所有数据往前挪一格，处理器早卡爆了。本章要讲的 **队列**（Queue）在底层做成了一个首尾相接的环形缓冲区，出队入队统统 `O(1)`。接下来我们会先跑通一个最小队列，理清它的三个隐藏状态变量、函数与方法糖、避坑要点，再深入看一遍它的无分支守卫和环形回绕转译产物。

## 什么时候用

队列就像工厂传送带，或者食堂打饭的队伍：最先排进去的永远最先出来。这种顺序叫 **先进先出**（FIFO, First-In First-Out）。

碰到下面这些需求，直接优先用 `queue`：

- **广度优先搜索（BFS）**：按距离由近及远逐层扩展地图格子。
- **任务调度**：单位请求补给或维修时，按提交顺序依次响应。
- **按顺序处理事件**：把突发信号先接进缓冲区，主循环每 tick 稳稳消化一条。
- **流水线缓冲区**：上下游逻辑板子节奏不一致时，用队列削峰填谷最舒服。

## 声明卡

先来个最小可跑示例，建一个容量为 4 的队列，塞一个数进去再看一眼队首：

```text
queue q cell2 0 4
x = queue_push(q, 7)
first = queue_front(q)
```

第一行就是队列的 **声明卡**（Declaration Card），语法格式和栈一脉相承：

```text
queue <name> <memory> <base> <size>
```

各字段含义非常直白：

- `name`：队列名，例如 `q`。
- `memory`：绑定的内存块，例如 `cell2`。
- `base`：起始地址。
- `size`：最大容量（最多能放几个元素）。

拿示例 `queue q cell2 0 4` 来说，它使用的就是 `cell2` 的地址 `0..3`（区间 `[0, 4)`）。

声明卡只负责在编译期登记元数据，本身零 mlog 产出。为了让队首和队尾能在固定内存里循环复用，队列底层采用 **环形缓冲**（Ring Buffer）设计，状态保存在三个隐藏变量里：

```text
__ls_que_q_head     队首物理下标
__ls_que_q_tail     队尾物理下标（下一个可写位置）
__ls_que_q_count    当前元素个数
```

这三个变量之间永远守着一条核心 **不变式**（Invariant）：

```text
tail == (head + count) % size
```

记住这条公式，后面看转译产物时你一眼就能看懂编译器每一步在算什么。

## 函数速查表

队列同样提供 5 个常用操作，接口风格和栈高度一致，迁移起来几乎零成本：

| 函数 | 参数 | 返回 | 说明 |
| --- | --- | --- | --- |
| `queue_push(q, v)` | 队列, 值 | 新元素个数或 -1 | 满时返回 -1 且不写入 |
| `queue_pop(q)` | 队列 | 队首元素 | 空队列返回 NaN，并出队 |
| `queue_front(q)` | 队列 | 队首元素 | 空队列返回 NaN，不出队 |
| `queue_size(q)` | 队列 | 元素个数 | O(1) |
| `queue_clear(q)` | 队列 | 0 | 清空 head/tail/count |

> 提示：编辑器菜单与积木显示的是新名字（如 `queue_push`）；旧短名（如 `qpush`）仍能解析已有存档，但新写的卡片一律用新名。

同样支持 **方法糖**（Method Sugar），写表达式时可以省掉不少括号：

- `q.front()` / `q.peek()` 等价于 `queue_front(q)`
- `q.size()` / `q.count()` 等价于 `queue_size(q)`

## 常见易错点与使用须知

把队列搬进正式逻辑板子前，下面这几条规矩建议你逐条核对：

- **空队列**：调用 `queue_pop` / `queue_front` 会返回 `NaN`，同时 `head` 和 `count` 保持原样，绝不会把指针弄乱。
- **满队列**：调用 `queue_push` 会返回 `-1` 且拒绝写入，不会悄悄覆盖掉队里原本排队的元素。如果你的缓冲区可能被上游灌满，务必检查返回值是否等于 `-1`。
- **环形回绕**：`head` 和 `tail` 都靠 `% size` 回绕到区间开头。特别提醒：`tail` 仅仅是一个缓存值，真正的队尾写入位置永远以 `(head + count) % size` 为准，不要手痒去直接改 `__ls_que_q_tail`。
- **状态不持久化**：`head` / `tail` / `count` 都是普通处理器变量，处理器重载后统统归 `0`。默认从空队列开始运行很安全；如果内存块里还留着上次的残留数据，开局先跑一遍 `queue_clear(q)` 清场。
- **容量**：队列占用区间 `[base, base+size)`，`base + size` 超过内存块容量会在编译期直接报错。
- **内存区间重叠**：和其它数据结构放在同一块内存上时，编译器不会自动拦截区间重叠，自己规划好地址边界，避免互相覆盖。

## 转译示例

接下来我们换上严谨视角，顺着四段转译产物，把环形缓冲和无分支空队列守卫的 mlog 细节摸透。

### 大小

```text
queue q cell2 0 4
x = queue_size(q)
```

产物：

```text
op add x __ls_que_q_count 0
```

直接读取 `__ls_que_q_count`，单指令 `O(1)` 完成。

### 看队首（带空队列守卫）

```text
x = queue_front(q)
```

产物：

```text
op lessThanEq _0 __ls_que_q_count 0
op add _1 0 __ls_que_q_head
op add _2 _1 1
op mul _0 _0 _2
op sub _1 _1 _0
read x cell2 _1
```

这里同样采用了无分支守卫：先算出物理地址 `base + head`（存进 `_1`）；同时准备一个偏移量 `bump = _1 + 1`（存进 `_2`）。当 `count <= 0`（空队列）时，`_0` 为 `1`，用 `bump` 把 `_1` 直接拉到 `-1`，最后的 `read` 越界并返回 `NaN`；队列非空时 `_0` 为 `0`，`_1` 原封不动，顺利读出队首元素。

### 出队

```text
x = queue_pop(q)
```

产物：

```text
op lessThanEq _0 __ls_que_q_count 0
op add _1 0 __ls_que_q_head
op add _2 _1 1
op mul _0 _0 _2
op sub _1 _1 _0
op min _3 __ls_que_q_count 1
op add _4 __ls_que_q_head _3
op mod __ls_que_q_head _4 4
op sub __ls_que_q_count __ls_que_q_count 1
op max __ls_que_q_count __ls_que_q_count 0
read x cell2 _1
```

这段产物很值得细看：前半段和 `queue_front` 一模一样，先把要读的地址 `_1` 算好（空队列时已经拉成 `-1`）；后半段再更新状态——出队时按 `head = (head + min(count,1)) % size` 推进队首，这样空队列时 `min(0, 1) == 0`，`head` 纹丝不动；`count` 减 1 后再取 `max(..., 0)` 兜底，最后再执行 `read x cell2 _1` 把元素取出来。全程没有一条条件跳转。

### 入队

```text
x = queue_push(q, 7)
```

产物：

```text
funccall __ls_builtin_quepush "cell2, 0, 4, __ls_que_q_head, __ls_que_q_count, 7" __ls_que_q_count
op add __ls_que_q_tail __ls_que_q_head __ls_que_q_count
op mod __ls_que_q_tail __ls_que_q_tail 4
op add x __ls_que_q_count 0
```

`queue_push` 的内存写入和满队列判断集中在注入函数 `__ls_builtin_quepush` 里；函数返回更新后的 `count`，调用点紧接着按不变式 `(head + count) % size` 刷新 `__ls_que_q_tail`。

## 复杂度

| 操作 | 复杂度 |
| --- | --- |
| `queue_push` / `queue_pop` / `queue_front` / `queue_size` / `queue_clear` | O(1) |

全套操作均为 `O(1)`，彻底告别了出队搬运元素的性能焦虑。

## 本节小结

这一节我们掌握了基于环形缓冲的 **队列**（Queue）：用 `queue <name> <memory> <base> <size>` 划出 `[base, base+size)`，靠 `__ls_que_q_head`、`__ls_que_q_tail`、`__ls_que_q_count` 三个隐藏变量与不变式 `tail == (head + count) % size` 维持首尾循环，所有操作保持 `O(1)`，空队列安全返 `NaN`，满队列拒写返 `-1`。

留两道思考题热热身：
1. 在 `queue_pop` 的产物里，为什么空队列时 `head` 不会错位前进 1 格？是哪两条指令起到了关键作用？
2. 为什么队列要单独存一个 `__ls_que_q_count`，而不用 `head == tail` 来判断空和满？

普通队列只能从队尾进、队首出，万一来了个紧急插队任务，或者你想做滑动窗口两头都能操作呢？下一章我们直接升级到两端通吃的 [双端队列](deque.md)。

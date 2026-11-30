# LogicSugar 进阶教程

如果你已经能顺手写出 LogicSugar 的 `if` / `for` / `while` 和 `Expr` 表达式，却常常在动手前卡壳——“手头这个活到底该上哪个数据结构、放哪张卡才顺手？”——那这份进阶教程就是为你准备的。笔者建议您把它当成一本边写逻辑边翻的实战路书：先看清每个工具擅长干什么，再按需跳转。

这里每章只啃透一个主题，固定走同一套节奏：先建立场景直觉（什么时候用），再看声明卡或卡片写法、函数速查表、转译后的 `mlog` 解释、复杂度与指令预算，最后把踩坑须知一次性交代清楚。所有示例默认你已经熟悉怎么放积木、怎么在 `Original` / `Sugar` 视图之间来回切；教程里的 Sugar 源码也可以直接整段复制粘贴进处理器（像 `x = expr` 这类赋值行会自动导入成 `Expr` 卡）。

> English version: [en/README.md](en/README.md)。还没上手基础语法的话，推荐先读 [README_zh.md](../../README_zh.md) 的「功能」部分打底；想深挖表达式语义和编译器内部机制，可以随时去翻 [架构总览](../architecture.md) 的「表达式子系统」和「数据子系统」。

## 章节导航

| 结构 / 专题 | 一句话 | 典型操作 | 章节 |
| --- | --- | --- | --- |
| 代码视图（V6.0.0） | 积木 ↔ TS / C++ / Python 文本代码互转、补全与实时诊断 | `TS` / `C++` / `Python`、`__raw`、`__debug` | [code-view.md](code-view.md) |
| 多处理器并发（V6.0.0） | 多处理器协同、并行循环、异步卸载与自动并行排序 | `workers` `shared` `pforbegin` `offloaddef` | [multithread.md](multithread.md) |
| 编译器糖与 IDE / MDT（V6.0.0） | `const`、`printfmt`、三元 `?:`、诊断/大纲/重命名与 MDT 共存 | `const` `printfmt` `?:` `QuickRef` | [compiler-and-ide.md](compiler-and-ide.md) |
| 一维数组 | 一段连续内存的随机访问容器 | `buf[i]`、`len(buf)` | [array.md](array.md) |
| 数组批量运算 | 对整段数组求值/变换 | `array_sum` `array_fill` `array_sort` `array_lower_bound` | [array-bulk.md](array-bulk.md) |
| 矩阵 | 行主序的二维数组 | `m[i][j]` | [matrix.md](matrix.md) |
| 记录 | 编译期的结构体（命名字段） | `p.hp`、`p.hp = x` | [record.md](record.md) |
| 栈 | 后进先出 | `stack_push` `stack_pop` `stack_top` | [stack.md](stack.md) |
| 队列 | 先进先出 | `queue_push` `queue_pop` `queue_front` | [queue.md](queue.md) |
| 双端队列 | 两端都能进出的环形缓冲 | `deque_push_front` `deque_pop_back` `deque_front` | [deque.md](deque.md) |
| 位集 | 大量布尔位的紧凑存储 | `bitset_set` `bitset_reset` `bitset_test` `bitset_count` | [bitset.md](bitset.md) |
| 哈希表 | 数字键到值的映射 | `map_set` `map_get` | [map.md](map.md) |
| 无序集合 | 只关心在不在的数字集合 | `set_add` `set_contains` `set_remove` | [uset.md](uset.md) |
| 列表 | 紧凑的顺序表，可按下标插入/删除 | `vector_push_back` `vector_at` `vector_erase` | [list.md](list.md) |
| 小顶堆 | 反复取最小值的优先队列 | `heap_push` `heap_pop` | [heap.md](heap.md) |
| 链表 | 空闲链加节点链接 | `chain_init` `chain_alloc` `chain_get` `chain_link` | [chain.md](chain.md) |
| 合并内存 | 把多块等容量内存拼成一段逻辑地址 | `read x mem i`、`buf[i]`（数组的内存填 mem） | [span.md](span.md) |
| 单位分类 | 按原版工厂家族 / 等级 / 星球筛选单位 | `unit_family` `unit_tier` `unit_planet` | [unit-classification.md](unit-classification.md) |
| 单位控制 | 用 flag 认领、绑定、循环和解控单位 | `unitbind` `unitnext` `unitfor` `unitfree` | [unit-control.md](unit-control.md) |
| 单位控制编译 | 四张单位控制卡生成的原版指令详解 | — | [unit-control-compilation.md](unit-control-compilation.md) |
| 语言规范 | 词法、控制流、Expr/exprsc 文法与 v5 ABI | 完整形式化参考 | [../spec.md](../spec.md) |

> 提示：编辑器菜单与积木界面现在统一展示新名字（例如 `stack_push`）。旧短名（例如 `spush`）为了兼容已有存档仍能正常解析，但强烈建议你在新写的卡片里一律用新名，省得日后自己看着犯迷糊。

要是你对上面这些数据结构本身还比较眼生，别急着硬啃具体章节——先往下翻到「选择指南」，对号入座后再点进去看会轻松很多。

## 共同概念

进入具体容器之前，我们先把所有结构共用的一套底层规矩摸透。这些规则只需要理解一次，后面十几章全都能直接复用。

### 声明卡的本质

在 Mindustry 逻辑里，最容易让人担心的就是“加了一堆高大上的容器，联机时没装模组的队友会不会炸？”。放心，像 `array` / `matrix` / `span` / `record` / `stack` / `queue` / `deque` / `bitset` / `map` / `uset` / `list` / `heap` / `chain` 这类卡片，全都是**编译期元数据**（Compile-time Metadata），它们本身**一条 `mlog` 指令都不会产出**。

它们只负责在编译阶段告诉 LogicSugar“哪个名字对应哪块内存、按什么布局算地址”；真正落进处理器里跑的，清一色是 `op` / `read` / `write` / `jump` / `funccall` / `sensor` / `end` 这些原版指令。

由此直接带来三个很实用的特性：

- 保存后的程序在任何原版客户端都能直接解析、照常运行；联机（含自建服）和单机体验完全一致。
- 下次重开处理器时，声明卡会通过 Sugar 载体还原出来；如果你导入的是一段纯原版 `mlog`（没有携带载体），编辑器里自然不会凭空长出声明卡。
- 声明的名字和地址区间只存在于编译期，零运行时内存开销。

### 内存块、地址与容量

每张基于内存块的声明卡里都有一个 `memory` 字段，填的就是承载数据的内存块变量名。编译器检查容量时，**优先看这个变量在处理器里实际链接到的方块**（也就是你点击链接方块后得到的变量名）；只有在完全拿不到处理器上下文时，才会退一步按名字规则来猜：

| 名字 | 例子 | 猜的容量（槽） | 备注 |
| --- | --- | --- | --- |
| `cellN` | `cell1` | 64 | 最常见；**`world-cell` 也叫 `cellN` 但实际 512 格**，此时以链接到的方块为准 |
| `bankN` | `bank1` | 512 | 大容量 |
| `worldN` | `world1` | 512 | 世界处理器可能受权限限制；原版几乎不会产生这种名字 |
| 其它名字 | `mem` | 不检查 | 名字猜不出容量，编译期跳过校验 |

再看区间字段：`base` 是起始物理地址，`size` / `capacity` / `words` / `rows`×`cols` 是占用长度。只要 `base + 占用长度` 超过容量，编译期直接报错拦截。能解析到链接方块时一律按真实容量算（所以 `world-cell` 和各种模组内存块都会按各自的实际格子数判定）；只有在彻底解析不到链接时，才会按上表的推断值校验，且报错信息里会明确标注容量是 `inferred from the variable name`（推断值）。

所有基于内存块的结构（数组、矩阵以及各类容器），读写都会严格落在这段区间里（`record` 比较特别，它直接展开成普通变量，不占内存块）。注意，不同模块之间的内存区间重叠目前不会被自动拦截，规划地址时要自己留神（详见每章的使用须知）。另外，从 Mindustry `v160.1` 起，原版内存越界 `read`（包括空容器的哨兵地址 `-1`）统一返回 `null`（旧版 Mindustry 返回 `NaN`）。

顺带一提，`memory` 里还可以直接填一个 `span` 名（把多块内存拼成一段连续逻辑地址）：比如写 `array buf big 0 128`，这里的 `big` 就是 `span` 名，下标糖 `buf[i]` 照常写，底层读写由 `SpanAccess` 自动换算成“第几块 + 格内偏移”，总逻辑容量为 `N * C`；而 `span` 里面每块成员的容量同样走上面那张表（详见 [span.md](span.md)）。

### 名字与保留前缀

起名字这件事别太放飞，记住三条红线就行：

- 同一模块内所有声明名必须唯一；不同结构之间的冲突由集成阶段尽量拦截，但跨模块的区间重叠和重名属于已知限制，务必自己错开。
- 声明名不能与 `array` / `matrix` / 用户函数重名。
- `__ls_` 前缀专门留给 LogicSugar 的隐藏状态变量和注入函数，自己起名时**绝对不要**用 `__ls_` 开头。

### Expr 模式里的两种写法

在 `Expr` 表达式里调用容器读取操作，通常有两套完全等价的写法——你可以叫它们**内建函数写法**（Intrinsic）和**语法糖写法**（Getter Sugar）：

```text
intrinsic 写法:  stack_top(s)      vector_at(list, i)     map_get(m, 1)
getter 糖写法:   s.top()           list[i] / list.get(i)
```

方法糖和下标糖目前覆盖所有只读 getter，连走注入函数的 `map.get` / `set.has` / `vector_find` / `bitset_count` / `chain_next` / `chain_len` 也都支持（完整清单见下文表格）。至于写入、`push` / `pop` / `clear` 这些会改状态的操作，一律老老实实用函数写法。

### 隐藏状态变量

像栈、队列、双端队列、列表、堆、链表这类动态结构，运行时必须记着当前长度、队头、队尾或者表头位置。LogicSugar 把这些状态放进了普通的 `mlog` 变量里，统一冠以 `__ls_` 前缀，我们叫它们**隐藏状态变量**（Hidden State Variables）：

```text
stack s        -> __ls_stk_s_top
queue q        -> __ls_que_q_head / _tail / _count
deque d        -> __ls_deq_d_head / _tail / _count
list l         -> __ls_lst_l_count
heap h         -> __ls_hep_h_count
chain c        -> __ls_chn_c_head / _free
```

在游戏右侧的变量列表里，这些变量默认被藏起来了（对应「隐藏 `__ls_*` 内部变量」设置），免得把你的调试面板刷屏；真想查它们的值时，随时切到 `Original` 视图就能看个清清楚楚。

### 状态不随存档持久化

这是一个新手十有八九会踩的大坑，我们提前划重点：**隐藏状态变量本质上就是普通处理器变量**。只要处理器重新载入、存档读档或者换了一台处理器，这些变量都会归零回到未赋值状态，但你插在旁边的内存块里，旧数据可还原封不动躺着呢！

因此写程序时请养成这两个习惯：

- **栈 / 队列 / 双端队列 / 列表 / 堆**：默认从长度 0 起步是安全的；但要是内存块里可能残留上次跑完的旧数据，记得先调一次 `stack_clear` / `queue_clear` / `deque_clear`，或者自己手动重设计数。
- **哈希表 / 集合 / 链表**：未赋值的 0 很容易被误认成有效数据（比如 0 号槽或 0 号节点），首次使用前**必须**显式调用 `map_clear(m)` / `set_clear(s)` / `chain_init(c)`。
- 补充一句，`map` / `uset` 虽然没有隐藏计数变量、键值也能跟着内存块一起进存档，但首次建表前依然需要显式初始化，不要偷懒省掉这一步。

### 复杂度和指令预算

Mindustry 处理器有个铁打的硬上限：**1000 条指令**。写逻辑前心里得有本账，算法复杂度直接决定了你的程序会不会一脚撞上天花板，或者跑到天荒地老：

| 复杂度 | 含义 | 例子 |
| --- | --- | --- |
| O(1) | 固定几条指令 | `vector_at`、`stack_top`、`queue_push`、`bitset_test` |
| O(log n) | 每次减半/树高 | `heap_push`、`heap_pop` |
| O(n) | 遍历全部元素 | `vector_find`、`vector_insert`、`vector_erase`、`chain_len` |
| O(n^1.5) ~ O(n²) | 希尔排序 | `array_sort` / `array_sort_desc` |
| O(capacity) | 扫描整张表 / 整段内存 | `map_size`、`map_clear`、`set_size`、`set_clear`、`chain_init` |

> 注意：`map_get` / `map_contains` / `set_add` / `set_contains` 在**命中**时平均接近 `O(1)`；但**未命中与新键插入恒为 `Θ(capacity)`**——探测遇到空槽时无法提前停下，必须扫完一整张表。

> 关于编译模式：循环型算法（哈希探测、排序、堆调整、链表遍历等）在 `normal` 模式下会编译成全程序共享一份的 `__ls_builtin_*` 子程序，非常省指令；而 `inline` 模式会在每个调用点直接把整段函数体复制一份，写长程序时一定要盯紧 1000 条指令上限，优先用 `normal` 模式。

### 方法糖与下标糖

下面这张表收齐了目前所有只读语法糖，建议收藏备查：

| 结构 | 可用写法 | 等价于 |
| --- | --- | --- |
| list | `l[i]`、`l.get(i)` | `vector_at(l, i)` |
| list | `l.find(v)` / `l.indexOf(v)` | `vector_find(l, v)` |
| list / heap | `l.size()` / `l.length()` / `l.count()`、`h.size()` | `vector_size(l)` / `heap_size(h)` |
| stack | `s.top()`、`s.peek()`、`s.size()` / `s.count()` | `stack_top(s)` / `stack_size(s)` |
| queue | `q.front()`、`q.peek()`、`q.size()` / `q.count()` | `queue_front(q)` / `queue_size(q)` |
| deque | `d.front()`、`d.back()`、`d.size()` / `d.count()` | `deque_front(d)` / `deque_back(d)` / `deque_size(d)` |
| bitset | `b[i]`、`b.test(i)`、`b.get(i)`、`b.count()` | `bitset_test(b, i)` / `bitset_count(b)` |
| chain | `c[i]`、`c.get(i)`、`c.head()`、`c.next(i)`、`c.len()` | `chain_get(c, i)` / `chain_head(c)` / `chain_next(c, i)` / `chain_len(c)` |
| map | `m[k]`、`m.get(k)`、`m.has(k)`、`m.size()` | `map_get(m, k)` / `map_contains(m, k)` / `map_size(m)` |
| uset | `s.has(v)`、`s.size()` | `set_contains(s, v)` / `set_size(s)` |

用糖之前，盯紧这三条规矩：

- 如果程序里已经声明了同名的 `array` / `matrix`，`x[i]` 会优先按数组解释。
- 容器下标糖目前**只读**：直接写 `l[i] = v` 会当场报错，修改元素请老老实实用 `vector_set(l, i, v)` / `bitset_set(b, i)` / `chain_set(c, i, v)`。
- `map` / `uset` 的方法糖接收者名字必须和声明卡完全一致；比如声明了 `uset s ...`，调用时就写 `s.has(v)`。

### 编辑器里的文本预览

当你在编辑器里点进文本输入框时，字段旁边会自动浮出一个只读预览气泡，提前给你看游戏最终渲染出来的样子（它只负责展示，不会改动你写的源码）：

- 转义字符：支持 `\n`、`\"`、`\\`、`\uXXXX`，例如输入 `"\u4F60\u597D"` 会直接预览成 `"你好"`。
- 内建图标：支持 `:name:` 形式的游戏内建图标，直接查游戏自己的图标表做替换，例如 `":duo:"` 会在预览里亮出对应的双管炮（方块）图标（`print` 输出和留言板走的是同一套替换）。

小细节：预览只对完整的引号字符串生效；遇到游戏认不出来的图标名时，游戏本身会原样保留文本，所以预览气泡也不会弹出；如果当前游戏版本不支持 `\uXXXX`，预览会明确提示「当前游戏版本不支持」（此时 `\n` 依然正常预览）。

## 选择指南

拿不准该上哪种结构？直接按你手头的业务需求对号入座：

| 你想要 | 用 |
| --- | --- |
| 按下标随机读写一段数字 | [array.md](array.md) |
| 对整段数组求和、排序、查找 | [array-bulk.md](array-bulk.md) |
| 二维表（网格、地图、矩阵乘法） | [matrix.md](matrix.md) |
| 一块内存装不下、想把多块拼成一段地址 | [span.md](span.md) |
| 把几个相关的值打包成一个对象 | [record.md](record.md) |
| 后进先出（撤销、DFS、括号匹配） | [stack.md](stack.md) |
| 先进先出（任务队列、BFS） | [queue.md](queue.md) |
| 两端进出（滑动窗口、双端 BFS） | [deque.md](deque.md) |
| 很多开关 / 访问标记 | [bitset.md](bitset.md) |
| 数字键查表（计数器、映射） | [map.md](map.md) |
| 去重 / 存在性判断 | [uset.md](uset.md) |
| 顺序表，中间要插入/删除 | [list.md](list.md) |
| 反复取最小值（Dijkstra、合并） | [heap.md](heap.md) |
| 自己管理节点与链接（邻接表、LRU） | [chain.md](chain.md) |
| 控制一个/多个单位，按处理器分队 | [unit-control.md](unit-control.md) |
| 按工厂家族 / 科技等级 / 星球筛选单位 | [unit-classification.md](unit-classification.md) |

## 单位控制卡

上面的选择指南主角都是数据结构；单位控制属于另一条独立的主线，我们把它单独列在这里方便你查找：

| 主题 | 一句话 | 章节 |
| --- | --- | --- |
| 单位控制 | 用 flag 认领、绑定、循环和解控单位 | [unit-control.md](unit-control.md) |
| 编译展开 | 四张卡各自生成了哪些原版指令 | [unit-control-compilation.md](unit-control-compilation.md) |

## 单位分类

单位分类属于表达式专题（独立于数据容器体系）：`unit_family` / `unit_tier` / `unit_planet` 会在编译期按原版 `logic id` 直接展开成普通的 `sensor` / `op` 指令，产物照样是纯原版 `mlog`。关于家族、等级、星球语义、常量与使用限制，详见 [unit-classification.md](unit-classification.md)。

## 自己验证转译结果

学编译器语法糖最好的办法，就是亲眼看看它到底吐出了什么原版代码。推荐按这三步动手验货：

1. 在编辑器里放一张声明卡，再配一张操作卡（或者直接写 `Expr` 表达式）。
2. 保存一次，切到 `Original` 视图，对着本章里的转译示例逐行核对生成的指令。
3. 想确认“没装模组也能稳跑”时，点一下复制编译后代码，把纯原版 `mlog` 粘贴进普通原版客户端里直接导入测试。

## 当前边界与限制

动手前顺便了解一下当前版本的边界，免得写一半撞墙：

- 方法糖已经覆盖走注入函数的 `map_get` / `set_contains` / `vector_find` / `bitset_count` / `chain_next` / `chain_len`（`analyze` 阶段会先做声明预扫描，再补齐注入函数的可达性）。写入/修改类的 mutator 方法糖（比如 `s.push()` / `l.append()` / `m.set()` 等）目前暂未提供，继续用函数形式即可。
- 数组的 `buf[i] = x` 下标赋值已经支持；`list` / `bitset` / `chain` 的下标赋值暂不支持。

## 相关文档

- [架构总览](../architecture.md)：编译器、表达式子系统、数据子系统的实现细节。
- [术语表](../glossary.md)：intrinsic、注入函数、载体、隐藏状态变量等名词。
- [测试指南](../testing.md)：每个数据结构对应的自测任务和手测清单。
- [README_zh.md](../../README_zh.md)：功能总览与安装。

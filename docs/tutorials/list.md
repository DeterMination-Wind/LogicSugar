# 列表（list）

> 返回 [教程目录](README.md) · 上一章 [无序集合](uset.md) · 下一章 [小顶堆](heap.md)

前面聊过只管两头的栈、队列和双端队列，也聊过专存开关的位集和哈希集合。但写日常逻辑时，我们最常怀念的还是那种“想按第几个拿就按第几个拿、中间插一条删一条、还能顺手搜一下某个值在哪”的万能动态数组。手写紧凑数组最烦的地方在于：删掉中间一个元素后，还得自己写循环把后面的元素一格格往前搬。本章要讲的 **列表**（List）就是 LogicSugar 内置的紧凑顺序表，把随机访问、中间插删和顺序查找全包圆了。接下来我们先用最小示例把列表跑起来，理清声明卡、函数与方法糖、高频踩坑点，再逐一拆解它的越界守卫与插删转译产物。

## 什么时候用

你可以把列表当成一排贴着号码牌的紧凑储物格：所有元素永远老老实实排在 `base .. base+count-1` 这段连续地址里，中间绝不会留空洞。

符合下面这些场景时，优先考虑 `list`：

- **按下标随机读写**：随时通过索引 `0, 1, 2...` 直接取出或改写对应位置的值。
- **按顺序插入或删除**：在指定位置插队、或者删掉某个元素并自动把后面的补齐。
- **顺序查找元素**：手里拿着一个目标值，想找它在列表里第一次出现的下标。

## 声明卡

我们先写一个最小可跑示例：在 `cell1` 地址 `2..5` 建一个最多装 4 个元素的列表，追加一个值进去，再按下标读出来：

```text
list l cell1 2 4
n = vector_push_back(l, 7)
first = vector_at(l, 0)
```

第一行就是列表的 **声明卡**（Declaration Card）：

```text
list <name> <memory> <base> <size>
```

四个字段对应如下：

- `name`：列表名，例如 `l`。
- `memory`：绑定的内存块，例如 `cell1`。
- `base`：起始地址。
- `size`：最大元素个数（容量上限）。

拿示例 `list l cell1 2 4` 来说，它使用 `cell1` 的地址 `2..5`（区间 `[2, 6)`），最多容纳 4 个元素。

列表的状态保存在隐藏变量 `__ls_lst_l_count`（当前元素个数）里。由于 Mindustry 里未赋值变量默认读作 `0`，列表默认从空开始运行是完全安全的。

## 函数速查表

注意一个小细节：声明卡关键字叫 `list`，而操作函数统一以 `vector_` 开头（借鉴了 C++ 里动态顺序表的命名习惯），一共 7 个核心函数：

| 函数 | 参数 | 返回 | 说明 |
| --- | --- | --- | --- |
| `vector_push_back(l, v)` | 列表, 值 | 新元素个数或 -1 | 满时返回 -1 且不写入 |
| `vector_at(l, i)` | 列表, 下标 | 元素或 NaN | 越界返回 NaN |
| `vector_set(l, i, v)` | 列表, 下标, 值 | 1 / -1 | 越界不写入，返回 -1 |
| `vector_insert(l, i, v)` | 列表, 下标, 值 | 1 / -1 | 在 i 处插入，元素右移；满/越界返回 -1 |
| `vector_erase(l, i)` | 列表, 下标 | 被删元素或 NaN | 删除后元素左移；越界返回 NaN |
| `vector_find(l, v)` | 列表, 值 | 下标或 -1 | 首个匹配；未找到 -1 |
| `vector_size(l)` | 列表 | 元素个数 | O(1) |

> 提示：编辑器菜单与积木显示的是新名字（如 `vector_push_back`）；旧短名（如 `lappend`）仍能解析已有存档，但新写的卡片一律用新名。

读写、查找和计数都配有顺手的 **方法糖**（Method Sugar）：

- `l[i]` / `l.get(i)` 等价于 `vector_at(l, i)`
- `l.find(v)` / `l.indexOf(v)` 等价于 `vector_find(l, v)`
- `l.size()` / `l.length()` / `l.count()` 等价于 `vector_size(l)`

## 常见易错点与使用须知

列表功能全，但踩坑点也比栈和队列多几处。上线前建议你把下面这 6 条过一遍：

- **越界语义分两派**：读和删（`vector_at` / `vector_erase`）越界时返回 `NaN`；写和插（`vector_set` / `vector_insert`）越界时返回 `-1` 且拒绝写入。写错误处理时别把 `NaN` 和 `-1` 搞混了。
- **满列表**：`vector_push_back` 满时返回 `-1` 且不写入；`vector_insert` 只要遇到 `count >= size` 或者下标越界，同样返回 `-1`。
- **紧凑存储**：有效元素永远紧挨着放在 `[base, base+count)` 里；`vector_erase` 会把后面的元素整体左移，`vector_insert` 会把元素整体右移。**不要**自己绕过列表去 `base + count` 之后偷写数据，下一次追加或插入分分钟把它覆盖掉。
- **状态不持久化**：`__ls_lst_l_count` 属于普通处理器变量，处理器重载后回到 `0`，而内存块里的旧数据其实还在。默认空列表开始运行很安全；如果你想在运行中途清空列表，把 `count` 归零即可（可以先 `vector_erase` 全部元素，或者直接用 `stack_clear` 风格的归零赋值思路处理）。
- **容量**：列表区间为 `[base, base+size)`，`base + size` 超出内存块容量会在编译期直接报错。
- **跨模块**：与其它数据结构重名会直接报错；内存区间重叠同样不会被自动拦截，地址规划要自己留心。

## 转译示例

下面我们进入底层产物分析，重点看清楚列表的越界守卫、末尾追加、原地改写，以及中间插入和删除分别是怎么生成 mlog 的。

### 大小

```text
list l cell1 2 4
x = vector_size(l)
```

产物：

```text
op add x __ls_lst_l_count 0
```

单条指令直接读 `__ls_lst_l_count`，零额外开销。

### 按下标读取（带越界守卫）

```text
x = vector_at(l, i)
```

产物：

```text
op lessThan _0 i 0
op lessThanEq _1 __ls_lst_l_count i
op or _2 _0 _1
op add _3 2 i
op add _4 _3 1
op mul _2 _2 _4
op sub _3 _3 _2
read x cell1 _3
```

这段无分支守卫的逻辑很清晰：先算无效条件 `invalid = (i < 0) || (count <= i)`（存进 `_2`）；再算目标地址 `base + i`（存进 `_3`）；只要下标无效，就把 `_3` 减去 `_3 + 1` 拉到 `-1`，最后的 `read` 越界读直接返回 `NaN`。

### 追加

```text
x = vector_push_back(l, 7)
```

产物：

```text
funccall __ls_builtin_lstappend "cell1, 2, 4, __ls_lst_l_count, 7" __ls_lst_l_count
op add x __ls_lst_l_count 0
```

注入函数 `__ls_builtin_lstappend` 负责检查容量并写入新元素，返回值是新的 `count`（满时返回旧 `count`）；调用点据此判断成败：成功时把新计数写入 `result`，失败时写入 `-1`。

### 写入

```text
x = vector_set(l, i, 5)
```

产物：

```text
funccall __ls_builtin_lstset "cell1, 2, __ls_lst_l_count, i, 5" x
```

`vector_set` 直接交给注入函数 `__ls_builtin_lstset` 处理越界检查与写入，成功返回 `1`，越界返回 `-1`。

### 插入与删除

先看中间插入：

```text
x = vector_insert(l, i, 5)
```

产物形状：

```text
op add _0 __ls_lst_l_count 0
funccall __ls_builtin_lstinsert "cell1, 2, 4, __ls_lst_l_count, i, 5" __ls_lst_l_count
op notEqual _1 __ls_lst_l_count _0
op add x _1 0
```

再看中间删除：

```text
x = vector_erase(l, i)
```

产物形状：

```text
op add _0 __ls_lst_l_count 0
op lessThan _1 i 0
op greaterThanEq _2 i _0
op or _3 _1 _2
op sub _4 1 _3
op sub __ls_lst_l_count _0 _4
funccall __ls_builtin_lstremove "cell1, 2, _0, i" x
```

语义上记住最终对外表现即可：`vector_insert` 返回 `1`（成功）或 `-1`（失败），`vector_erase` 返回被删除的值或空哨兵。

## 复杂度

| 操作 | 复杂度 | 说明 |
| --- | --- | --- |
| `vector_push_back` / `vector_at` / `vector_set` / `vector_size` | O(1) | 直接读写或固定守卫 |
| `vector_insert` / `vector_erase` | O(n) | 需要右移/左移元素 |
| `vector_find` | O(n) | 顺序扫描 |

选型时务必看一眼这张表：末尾追加和随机读写都是 `O(1)`，放心高频调用；一旦涉及中间插删或 `vector_find` 线性扫描，耗时就会随着当前元素数量 `n` 线性增加。如果你的业务主要是“频繁拿最小值/最大值”，用列表每次 `vector_find` 就太吃亏了。

## 本节小结

这一节我们拿下了紧凑顺序表 **列表**（List）：通过 `list <name> <memory> <base> <size>` 划出 `[base, base+size)`，靠隐藏变量 `__ls_lst_l_count` 维持 `[base, base+count)` 的无空洞排布；随机读写与末尾追加保持 `O(1)`，中间插删与查找为 `O(n)`，且所有越界访问都有守卫兜底。

留两道思考题收个尾：
1. 如果你只需要删掉列表里第 `i` 个元素，并且完全不在乎剩下元素的先后顺序，有没有办法避免 `vector_erase` 带来的 `O(n)` 整体左移？（提示：想想最后一个元素！）
2. 对比 `vector_at` 和 `vector_set` 越界时的返回值，为什么一个给 `NaN`、另一个给 `-1`？

如果哪天你不再关心按位置顺序存数据，而是想每次一伸手就能在 `O(1)` 看到当前最小（最紧急、最近、血量最低）的那一项，下一章的 [小顶堆](heap.md) 就是为你准备的。

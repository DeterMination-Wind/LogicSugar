# 单位控制卡（`unitbind` / `unitnext` / `unitfor` / `unitfree`）

> 返回 [教程目录](README.md) · 想看清每一条指令：[编译展开详解](unit-control-compilation.md) · English: [en/unit-control.md](en/unit-control.md)

## 适用场景

先回想一个每个 Mindustry 逻辑玩家几乎都踩过的翻车现场：你写了一段 `ubind @poly` 加 `ucontrol move`，单机测试跑得顺风顺水；结果把同一份逻辑往第二台处理器一贴，两台处理器当场开始抢同一只 `@poly`——这一 tick 被你拉去修建筑，下一 tick 被隔壁拽去采矿，指令来回覆盖，小飞机在半空疯狂抽搐。

根源在于原版 `ubind` 只管“把 `@unit` 指向某只单位”，根本不管“这只单位此刻归谁”。LogicSugar 的**单位控制卡**（Unit-Control Cards）补上的正是后半块拼图：它用处理器坐标算出一张专属的**标志位**（flag），像贴工牌一样贴在单位身上，随后同一台处理器的卡片都凭这张工牌来认领（claim）和管理同一批单位。本节会带你上手全部四张卡片的选型、字段写法、常见坑位与预算评估。

当你遇到下面这些场景时，直接上这四张卡：

- 需要长期稳定控制同一批单位，避免每 tick 重新抓一只新单位；
- 多台处理器各带一队，彼此井水不犯河水；
- 按固定名额批量调度，比如“最多拉 8 只 `@poly`，逐只检查血量”；
- 用完把单位放回空闲池，方便别的处理器随时接手。

如果你只是临时 `ubind` 一下读个属性就走，直接用原版 `ubind` 即可，没必要上这套认领协议。

## 卡片选型

四张卡分工非常明确，挑卡时对照这张表就行：

| 卡片（UI 名） | 源码写法 | 做什么 | 什么时候用 |
| --- | --- | --- | --- |
| 控制一个单位（Control One Unit） | `unitbind <type> <variable>` | 优先复用上次认领的那只；否则扫描该类型，复用或认领一只 | 固定一只单位，反复给它发命令 |
| 控制下一个空闲单位（Control Next Idle Unit） | `unitnext <type> <variable>` | 扫描并跳过已有 flag 的单位，找下一只空闲的 | 设计用途是轮换/逐个领取空闲单位 |
| 解控（Release Unit） | `unitfree <variable>` | 只把 flag 是本处理器的单位放回空闲 | 交还单位、换岗、清理自己的队伍 |
| 控制多个单位（Control Units） | `unitfor <count> <type> <variable>` … `blockend` | 每轮对最多 `count` 只自己的单位执行循环体，不够就认领 | 批量读状态、批量发命令 |

> 卡片标题以游戏内语言为准。源码写法对应 Sugar 文本以及卡片 `write()` 的格式。`unitfor` 在编辑器卡片里只展示 `count`、`type`、`variable` 三个字段；文本形式末尾还会带一个内部目标下标，后面讲到 `unitfor` 时我们会专门拆解。

## 处理器工牌：`myFlag`

四张卡之所以能协同作战，靠的是同一个身份标识——**处理器 flag**（Processor Flag）。每张卡在开头都会先重算一次：

```mlog
op mul myFlag @thisx 100000
op add myFlag myFlag @thisy
op add myFlag myFlag 1
```

为了让你读起来更轻松，本文把编译器生成的 `__ls_ub_uid` 简写成 `myFlag`，其它隐藏变量也换成易懂的短名；你切到 Original 视图时看到的依然是 `__ls_ub_*`。完整的原名对照表放在了[编译篇](unit-control-compilation.md)。

我们逐行拆一下这三条指令在算什么：

- `@thisx` / `@thisy` 是当前处理器所在的格子坐标；
- `* 100000` 把横坐标挪到高位，再用 `+ @thisy` 把纵坐标拼进低位；
- 最后必须 `+ 1`，因为放在地图原点 `(0, 0)` 的处理器只做乘加会算出 `0`，而 `0` 被协议专门留给了“无主空闲单位”。

记牢由此推出来的三条实用结论：

1. **flag 为 `0` 代表未认领。** 非 `0` 代表“已经有主”；只有严格等于本处理器 `myFlag` 的单位，才归你管。
2. **同一台处理器的四张卡共用同一个 `myFlag`。** `unitbind` 认领回来的单位，`unitfor` 同样认得出来。
3. **不同坐标的处理器天然拥有不同 `myFlag`。** 正常地图上不会撞号，别人家的卡不会来抢你的队伍，你的卡也不会去撬别人墙角。

还要明白一点：单位身上的 flag 终归只是个数字。处理器手里没有任何全局花名册，每张卡都在靠 `ubind` 一只只扫过去、用 `sensor` 读出 flag 再做比对。这也是为什么后面我会反复提醒你：**千万别自己手写 `ucontrol flag` 去篡改同一批单位的 flag。**

## `unitbind`：稳定控制一只

卡片 UI 名为“控制一个单位”（Control One Unit），源码写法如下：

```text
unitbind @poly unit
```

| 字段 | 说明 |
| --- | --- |
| `type` | 单位类型，例如 `@poly`、`@flare` |
| `variable` | 接收单位对象的普通变量，示例里是 `unit` |

它按三步工作：

1. 先检查这张卡上次记下的候选 `held`：用 `ubind held` 直接绑回那个**单位对象**。只要它还活着、没消失，且 flag 依然是 `myFlag`，就原地复用，省去整轮扫描。
2. 如果复用落空，就扫描该类型：用 `ubind @poly` 沿着原版单位游标逐只查看；死单位跳过；flag 刚好等于 `myFlag` 的直接拿下；带着别人非零 flag 的跳过；准备认领空闲单位（flag 为 `0`）时，如果发现 `@controlled` 非零也跳过。前面都没命中，就认领一只空闲单位。
3. 成功后把单位写入 `unit`；如果一只都没找到，就把 `unit` 设为 `null`。

注意，`held` 是这张卡独享的隐藏变量（底层名字里带有语句下标），按卡片实例隔离，和变量名 `unit` 无关。哪怕你在同一台处理器里放两张 `unitbind` 且目标变量都写 `unit`，它们各自也维护着独立的 `held`。

来看一个能直接跑的最小例子：

```text
unitbind @poly unit
print unit
health = unit.health
print health
```

第一行是单位控制卡，后三行是普通的 `print` 和 Expr 卡。`health = unit.health` 会编译成 `sensor health unit @health`，读取的是变量 `unit` 所指单位的生命值，和当前的 `@unit` 游标无关。如果场上既没有空闲单位、也没有带 `myFlag` 的单位，`unit` 会被设为 `null`，这时去读生命值毫无意义——**发命令前务必先判空。**

下面节选了一段认领握手指令，先混个眼熟：

```mlog
set held @unit
ucontrol flag myFlag 0 0 0 0
set __ls_ub_t_0 @time
__ls_ub_y1_0_0:
jump __ls_ub_y1_0_0 equal @time __ls_ub_t_0
set __ls_ub_t_0 @time
__ls_ub_y2_0_0:
jump __ls_ub_y2_0_0 equal @time __ls_ub_t_0
```

这里截出的是“记下候选、写 flag、原地等 2 帧再复核”的核心片段（`myFlag` 由 `floor(@thisx) * 1000 + floor(@thisy) + 1` 生成并以 `strictEqual` 校验）。当前版本已**不再发射 `end`**，而是原地等待两次 `@time` 变化，既防多处理器同帧抢单位，又不会重置 `@counter`，因此可以在循环和函数内无缝使用。逐行拆解详见[编译篇](unit-control-compilation.md)。

## `unitnext`：换下一只空闲单位

卡片 UI 名为“控制下一个空闲单位”（Control Next Idle Unit），源码写法如下：

```text
unitnext @flare scout
```

它和 `unitbind` 共用同一套扫描、过滤与认领骨架，但定位截然不同：`unitbind` 盯着“我就死磕这一只”，`unitnext` 要的是“给我换下一只空闲的”。

具体执行逻辑分三点：

- 卡片开头同样有一段一次性的 `held` 复核分支：若上一轮刚贴完 flag 还没交付，先用 `ubind held` 绑回这只候选，确认 flag 仍是 `myFlag` 就把它交给 `scout`；
- 交付成功后立刻执行 `set held null`，这样下一次运行绝不会粘在这只单位上，而是继续往下扫；
- 扫描阶段跳过所有非零 flag 的单位（包括你这台处理器自己已经拥有的单位），只认 flag 为 `0` 且 `@controlled` 为 `0` 的纯空闲单位。

因此，反复执行 `unitnext` 会沿着原版 `ubind` 游标一只接一只地领取新空闲单位；领到手里的单位留在你队里，不会再次交付。想放回空闲池就配合 `unitfree`。当场上所有 `@flare` 都已被各路处理器认领完时，扫描走入失败分支，`scout` 会被设为 `null`。

> 这里的“一次性”是区分两张卡的关键：`unitbind` 把 `held` 当成长期记忆，`unitnext` 把 `held` 当成一次性收据——确认交付后立刻销毁，下次重新扫描。两者都依赖下一次进入卡片来完成复核，但只有 `unitbind` 会持续复用同一只单位。

## `unitfree`：只解自己的

卡片 UI 名为“解控”（Release Unit），源码写法如下：

```text
unitfree unit
```

它会先 `ubind unit`，随后只有在同时满足“单位存在、存活、flag 恰好等于 `myFlag`”三个条件时才动手解控：

- 把单位的 flag 清成 `0`；
- 执行 `ucontrol unbind`，解除逻辑控制；
- 把变量 `unit` 设成 `null`。

只要单位不属于本处理器，它一概放过，绝不乱动 flag：

- 变量本身为 `null`：跳过；
- 单位已经死亡：跳过；
- flag 为 `0`（空闲）或别人的 flag：跳过；
- 你自己手写 `ucontrol flag` 贴上去的自定义 flag：和 `myFlag` 对不上号，照样跳过。

所以请认清它的边界：**`unitfree` 专职归还本处理器按协议认领的单位，无法充当万能清 flag 工具。** 之前手写过自定义 flag 的单位，得先自己 `ubind` 过去，再手动执行 `ucontrol flag 0 0 0 0 0` 才能恢复空闲。

## `unitfor`：按数量批量处理

卡片 UI 名为“控制多个单位”（Control Units），源码写法如下：

```text
unitfor <count> <type> <variable> <destIndex>
    ...
blockend
```

| 字段 | 说明 |
| --- | --- |
| `count` | 每轮最多处理几只，示例用 `8` |
| `type` | 单位类型，例如 `@poly` |
| `variable` | 循环变量，每轮指向一只单位 |
| 正文 | 你的循环体，`break` / `continue` 可用 |

末尾的 `<destIndex>` 是编译器内部使用的目标下标，编辑器卡片界面不会显示它。当你从文本导入时，行尾保留一个整数（比如 `0`）即可，编译器会按 `blockend` 的位置自动重算，不用你费心去数。

`unitfor` 采用**两阶段扫描**（Two-Phase Scan）机制：第一阶段先数清楚你手里已经有几只该类型单位，第二阶段再按名额把单位逐只送进循环体。底层细节在[编译篇](unit-control-compilation.md)里有完整拆解；上手阶段你先记住一条核心规则就够了——每轮最多处理 `count` 只，名额不够就拉空闲单位补齐。

来看一个完整例子：

```text
unitfor 8 @poly unit 42
    print unit
    health = unit.health
    print health
blockend
```

这里的 `42` 就是上面提到的内部目标下标，编译器会按 `blockend` 重算，对程序运行没有任何影响，在卡片视图里也完全隐藏。

这段代码每轮最多对 8 只属于你的 `@poly` 执行循环体：打印单位、读生命、打印生命。如果场上你一只都没有、也没有可认领的空闲单位，循环体一次都不会跑；如果有空闲单位，卡片会先发起认领，而认领时的 `end` 会让本轮执行提前回到程序顶部。在默认 1 条/tick 下，下一 tick 从头再跑，等执行流再次进入这张卡并重新统计完毕，这些新单位才会被送进循环体。

循环体内部支持 `break` 和 `continue`：`break` 直接跳出整个 `unitfor` 块；`continue` 跳过本轮剩余正文，但当前这只单位依然计入已处理名额（在编译篇里你能看到它正好跳到 `delivered++` 计数那一步）。

这里有一个新手极容易忽略的坑：**程序本身会一轮轮从头重跑，认领新单位还会让本轮提前打断回到顶部。** 卡片每次重入都会重新统计自己的队伍状态，但你的循环体可能会再次遇到前面已经处理过的单位。**推荐把循环体写成幂等、可重复执行的操作（比如发指令、读状态）**，不要在里面做“假设每只只进一次”的累加；确实需要统计时，自己做好去重标记，或把累计放到能承受重入的位置。

另外提醒一句：场上没有可用单位时，`unitfor` 不会清空循环变量，它会保持上一次的值（如果从未赋值，则是数字 `0`）。**千万不要**靠“循环结束后检查变量是否为 `null`”来判断有没有抓到单位。

## 核心状态值对照

写单位逻辑时，处理器眼里最关键的几个值放在一张表里对照，边界一目了然：

| 名字 | 是什么 | 什么时候变 |
| --- | --- | --- |
| `@unit` | 原版当前绑定的单位 | `ubind` 或任何卡认领/切换单位时 |
| `unit` | 你写在卡片里的普通变量，保存一个单位对象 | 卡片成功时写入；`unitbind` 失败时设成 `null` |
| `unit.flag` / `@flag` | 单位身上的 flag | 卡写 `ucontrol flag` 时，或你自己写时 |
| `unit.dead` / `@dead` | 单位是否已死/无效 | 单位死亡时 |
| `unit.controlled` / `@controlled` | `0` 表示没有逻辑/玩家/指挥接管；非零表示已被接管 | 控制权变化时 |
| `@thisx` / `@thisy` | 处理器所在格坐标 | 处理器换位置时 |

这里最容易混为一谈的是 `@unit` 和 `unit`：

- `@unit` 是原版内置的“当前绑定单位”，任何 `ubind` 和四张控制卡都会改写它；
- `unit` 是你自己声明的普通变量，只有对应卡片或你自己的赋值语句才会改它；
- 后面只要再来一次 `ubind`，`@unit` 就会指向新单位，但 `unit` 里存的还是原来那只；
- `ucontrol` 这类原版控制指令永远作用于 `@unit`，所以想让 `unit` 指向的那只单位执行动作，必须先 `ubind unit` 把它绑回 `@unit`；如果只是读属性，直接写 `unit.health` 这种以变量作为 `from` 的传感器表达式就行。

还要留意：`unitbind` 失败时只保证把你的变量 `unit` 设为 `null`，**不保证 `@unit` 也是 `null`**——`@unit` 很可能还停留在最后扫描过的某只单位上。发命令前一定先检查 `unit`，必要时重新 `ubind`。

## 易错点

下面 9 条都是实战里最常中招的地方，建议写完逻辑逐条核对：

- **不要自己给同一批单位写 flag。** 协议把所有非零 flag 都视作“已归属”。你一旦手写自定义 flag，`unitfor` 会既不认它归自己、也不认它空闲，直接跳过；`unitfree` 也不会替你清理。真写乱了，只能先手动把 flag 清回 `0`。
- **`unitbind` 会粘住同一只，`unitnext` 不会。** 两张卡都靠 `held` 跨轮复核；`unitbind` 确认后会继续把 `held` 留在当前单位上，下次优先复用；`unitnext` 在 `take` 交付后立刻把 `held` 清空，下次重新扫描，且扫描时直接跳过自己已拥有的单位。
- **`unitfree` 只管解控自己的单位。** 别人的 flag、自定义 flag、已经死亡的单位一律跳过，别把它当成全局清 flag 开关。
- **`@controlled` 只拦截“认领”，不拦截“复用”。** 已经贴上 `myFlag` 的单位，哪怕被玩家或指挥系统接管，`unitbind` 照样复用、`unitfor` 照样投递；只有在“决定要不要拉一只陌生单位入队”时才会查 `@controlled`。另外要清楚，flag 归你和实际控制权归你是两码事——被玩家接管的单位会直接忽略你的 `ucontrol` 指令。
- **挪动处理器位置会改变 `myFlag`。** `myFlag` 由 `@thisx` 和 `@thisy` 实时算出来；把处理器拆掉换个格子重建后，旧单位身上还贴着旧工牌，新位置的卡片会把它们当成别人家的队伍。搬家前记得先解控，或手动清一次 flag。
- **变量可能为 `null` 或保留旧值。** `unitbind` 找不到单位时把变量置为 `null`；`unitfor` 没单位时变量保持旧值。发 `ucontrol` 之前一定要做判空保护。
- **原地 `@time` 等帧不重置 `@counter`**：当前认领握手采用 2 次原地 `@time` 等帧（已取代早期的 4 个 `end`），只在首次抓新单位或阵亡补员时触发，稳态复用缓存槽位时 0 等待开销。
- **常量 `unitfor`（1..16）自动走 O(1) `@counter` 槽位跳表**：当 `count` 为 `1..16` 常量时，`unitfor` 会直接缓存各槽位单位句柄并按跳表 O(1) 切换，缺员补扫带 500ms `@time` 冷却；动态 `count` 或超过 16 时走两阶段扫描。
- **进阶：单位池（`unitpool`）与标记布局（`flaglayout`）**：若需要在多处按编号随机读写/切换单位，或把 53-bit `@unit.flag` 拆成多字段结构体（如 `owner:16, slot:6, state:4, task:7, tx:10, ty:10` 或十进制 `dec owner:6, slot:2, state:2, task:5`），可使用 `unitpool` 与 `flaglayout` 卡片（均已接入积木内置速查 Guide、首次添加轻提示与代码视图 Ctrl+点击指南）：
  - **卡片参数与编译期常量规则**：`单位池` 卡片依次为 `名称 [squad]`、`类型 [@poly]`、`数量 [4]`、`标记 [raw]`（附 `切换` 按钮循环 `raw / none / auto`，也可手填已声明的 `flaglayout` 名称）。其中 **类型**（`@...`）与 **数量**（正整数 `>= 1`）均为编译期常量，不能填变量；`标记布局` 卡片为 `名称 [wf]`、`字段 [owner:16, slot:6, state:4]`。
  - **常用方法与虚拟内存**：`unitpool` 支持 `bind(i)`、`get(i)`、`set(i, u)`、`readFlag(i)`、`writeFlag(i, v)`、`syncTo(mem, base)`、`syncFrom(mem, base)`，且可作为与 `span` 平级的虚拟内存源直接 `read`/`write` 单位 `@flag`（零 `ubind` 读 flag）；槽位本身是普通变量，也可存任意值。`flaglayout` 支持 `get(u, "字段")`、`extract(f, "字段")`、`set(u, "字段", v)`、`pack(...)`。
  - **跳表优化**：`size <= 4` 展开为无分支 `select` 链；`size >= 5` 发射防 `NaN` 越界的共享 `@counter` 跳表子程序；若整段代码中对该池**仅调用 `bind(i)`**（无 `get`/`read`/`syncTo` 等读取），会自动生成**直绑 `ubind` 专用跳表**（槽位内直接 `ubind __ls_up_<name>_k; set @counter ret`），常量索引 `bind(2)` 更直接降级为单条 `ubind`。
- **联机与原版完全兼容，但视图不同。** 保存产物是纯原版 mlog，联机队友无需安装模组；但四张卡片界面只存在于 LogicSugar 编辑器中，纯原版客户端打开时会看到展开后的一长串原版指令。
- **重载处理器不会保留隐藏变量，也不会清单位 flag。** `held` 等 `__ls_ub_*` 只是普通变量，处理器重新载入或更换后会归零重置，但单位身上的 flag 依然留在那里。千万别把“重载处理器”当成解控手段。

## 指令与标签预算

原版处理器的硬上限是 **1000 条指令**。这四张卡背后展开的是一整套完整的认领协议，绝非简单的一条 `ubind` 封装，写起来非常吃预算。

以本章示例的体量估算（单张卡片 + 示例正文 + 程序级 `set @counter 0`，不含载体），`unitbind`、`unitnext`、`unitfree`、`unitfor` 分别大约占 **53 / 51 / 14 / 65 行**。请把这组数字当成直观量级来看：单位类型名、变量名和循环体内容都会改变最终行数；标签行本身不占指令槽，真正消耗预算的是可执行指令，而且每条 `jump` 都算一条。`unitfor` 循环体里每多写一行语句，产物就会按那条语句自身的 lowering 增长，嵌套或者多张卡一叠，行数飙升得很快。

还有一个容易被忽视的暗礁：原版 `LParser` 设有 **500 个跳转位置（标签）的上限**，卡片内部生成的标签同样占名额。大量堆叠单位控制卡时，往往会比 1000 条指令更早撞上 500 个标签的天花板。

一旦超过上限，LogicSugar 会直接报错，不提供任何绕过开关。写完逻辑记得切到 Original 视图数一数，或者留意编译报错信息。

## 自检步骤

想亲眼确认这套机制在你的存档里跑得对不对，按下面 5 步走一遍：

1. 在编辑器里只放一张单位控制卡，保存一次。
2. 切到 Original 视图，对照[编译篇](unit-control-compilation.md)的完整指令清单，先核对开头三行 `myFlag` 计算，再顺着看 `ubind`、`sensor`、`ucontrol`、`jump` 的顺序。
3. 用编辑器的“复制编译后代码”把产物粘进一台普通处理器里，能正常解析和运行就证明完全不依赖模组。
4. 验证载体与推断：保存后重开编辑器，卡片应该原样在场。如果想专门测试无载体推断，把末尾的 `set __ls_sugar "..."` 和 `# @logic-sugar-v2` 标记块一并删掉再重开——LogicSugar 会尝试根据 `__ls_ub_*` 命名和固定指令序列还原卡片，对不上则显示原版指令。
5. 验证防抢单位：放两台处理器跑完全相同的 `unitbind @poly unit`，观察它们最终锁定的单位是否为互不干扰的两只。

## 小结与思考

四张单位控制卡的灵魂在于这套基于坐标工牌的 flag 认领协议：

- `unitbind` 靠长期 `held` 稳定复用同一只单位；
- `unitnext` 用一次性 `held` 完成复核，交付即清空，下次继续寻找新空闲单位；
- `unitfree` 严格只解控属于本处理器的单位；
- `unitfor` 按名额批量调度，缺额自动用空闲单位补齐。

最终产物是纯原版 mlog，卡片形态由**载体**（carrier）保存；缺失载体时，LogicSugar 会按 `__ls_ub_*` 的固定 lowering 尝试反推，结构对不上就老实保持原版指令。

留两个问题给你琢磨：

1. 为什么 `unitfor` 要先把已拥有数量数完再决定认领，而不采用“边扫边认领”的做法？
2. 如果你在 `unitfor` 之前写了 `total = 0`，并在循环体里累加 `total`，当认领新单位触发 `end` 让程序提前回到顶部时，结果会变成什么样？

想彻底看穿这四张卡背后的每一条原版指令、标签跳转和四个 `end` 的门道，下一章我们直接钻进底层——继续阅读 [编译展开详解](unit-control-compilation.md)。

## 相关文档

- [编译展开详解](unit-control-compilation.md)：四张卡的完整 renamed lowering、两段式循环和 `end` 读法。
- [架构总览](../architecture.md)：载体还原、反编译推断和单位控制卡的位置。
- [重建规则](../reconstruction.md)：`unit-control` 一节的推断与拒绝规则。
- [术语表](../glossary.md)：单位控制卡、载体、隐藏状态变量等名词。
- [测试指南](../testing.md)：`unitControlTest` 的手测与自测清单。
- [English](en/unit-control.md)。

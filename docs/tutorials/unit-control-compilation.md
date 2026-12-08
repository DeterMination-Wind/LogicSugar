# 单位控制卡编译展开详解

> 返回 [教程目录](README.md) · 玩家向教程 [unit-control.md](unit-control.md) · English: [en/unit-control-compilation.md](en/unit-control-compilation.md)

## 核心结论

本节面向希望彻底看清底层指令流的玩家与开发者，完整拆解 `unitbind`、`unitnext`、`unitfree`、`unitfor` 四张单位控制卡的**编译展开**（Lowering）。当你准备排查多处理器竞态、评估指令与标签预算，或者审计无载体推断规则时，直接对照这里的逐行指令与分段解析就能定位问题。全文涵盖符号改名表、四张卡的完整 mlog 产物、尾部载体结构、原版 v160.1 `EndI` 的精确语义以及一套可复现的审计步骤。

先把底层定位说透：四张单位控制卡展开的是一整套完整的**标志位认领协议**（Flag Claim Protocol），远超单条 `ubind` 的轻量封装。它们会依次完成“计算本处理器 flag → 扫描并过滤单位 → 写入 flag 并回到顶部 → 在下一次进入卡片时完成复核”，最终才把单位交付给你的变量或循环体。

编译产物只使用原版 mlog 指令：`op`、`set`、`ubind`、`sensor`、`ucontrol`、`jump`、`end`，外加你写在循环体中的语句。原版客户端可以直接解析并运行，无需安装任何模组。相应的代价是代码体量较大——下面我们将逐张拆解四张卡的完整展开，你可以直观看到它们对处理器 1000 条指令预算（以及 `LParser` 500 个跳转位置上限）的实际消耗。

## 符号改名对照

真实编译产物里，编译器生成的内部符号统一使用 `__ls_ub_*` 前缀，直接通读会显得非常嘈杂。为了方便我们逐段推演，下文把这些符号统一替换为简短易读的别名，并在下表保留完整的“原名 → 短名 → 含义”映射；你在游戏内切到 Original 视图时看到的依然是左列原名。

| 原名 | 短名 | 含义 |
| --- | --- | --- |
| `__ls_ub_uid` | `myFlag` | 本处理器的单位 flag |
| `__ls_ub_h_0` | `held` | 记住的候选单位 |
| `__ls_ub_f_0` | `flag` | 临时读出的 `@unit.@flag` |
| `__ls_ub_d_0` | `dead` | 临时读出的 `@unit.@dead` |
| `__ls_ub_c_0` | `controlled` | 临时读出的 `@unit.@controlled` |
| `__ls_ub_a_0` | `anchor` | 本轮扫描看到的第一只单位 |
| `__ls_ub_s_0` | `steps` | 扫描步数 |
| `__ls_ub_n_0` | `delivered` | `unitfor`：本轮已经交给循环体的数量 |
| `__ls_ub_p_0` | `phase` | `unitfor`：`0` 统计，`1` 投递 |
| `__ls_ub_o_0` | `owned` | `unitfor`：已经拥有的数量 |
| `__ls_ub_r_0` | `room` | `unitfor`：本轮还能认领几个 |
| `__ls_ub_scan_0` | `scan` | 扫描入口 |
| `__ls_ub_loop_0` | `loop` | 扫描循环头 |
| `__ls_ub_keep_0` | `keep` | 单位通过存活检查 |
| `__ls_ub_take_0` | `take` | 认领/复用成功 |
| `__ls_ub_lost_0` | `lost` | 复用的单位丢了 |
| `__ls_ub_fail_0` | `fail` | 没找到单位 |
| `__ls_ub_ok_0` | `ok` | 卡片完成 |
| `__ls_ub_ours_0` | `ours` | `unitfor`：这只已经是我的 |
| `__ls_ub_count_0` | `count` | `unitfor`：统计已有单位 |
| `__ls_ub_give_0` | `give` | `unitfor`：把单位交给循环体 |
| `__ls_ub_wrap_0` | `wrap` | `unitfor`：扫描回到起点/列表末尾 |
| `__ls_ub_mark_0` | `mark` | `unitfor`：记下第一只单位 |
| `__ls_ub_free_0` | `free` | `unitfree`：跳过解控 |
| `__ls_stmt_3` | `afterLoop` | `unitfor` 块之后的语句位置 |
| `__ls_ub_step_<i>` | `step` | `unitfor` 的 `continue` 落点（有 `continue` 时才生成） |

读这张表时，有两处命名细节需要提前留意：

- 后缀 `_0` 对应的是**语句下标**（Statement Index），与“第几张单位控制卡”无直接绑定。同一个程序里的第二条语句若也是控制卡会用 `_1`，第三条用 `_2`，依此类推。
- `afterLoop` 对应的原名随位置动态变化，格式为 `__ls_stmt_<destIndex + 1>`，指向 `blockend` 之后的下一条语句。下文 `unitfor` 示例中，`unitfor` 本身下标为 `0`、正文为 `1`、`blockend` 为 `2`，因此出口标签恰好是 `__ls_stmt_3`；换到程序别的位置，数字会跟着变。

`__ls_` 前缀属于 LogicSugar 编译器保留命名空间，**不要**在用户代码里手动占用这些名字。

## 共同前缀：`myFlag`

每张单位控制卡的入口都会先重算一次本处理器的身份标识：

```mlog
op mul myFlag @thisx 100000
op add myFlag myFlag @thisy
op add myFlag myFlag 1
```

`@thisx` 和 `@thisy` 分别是当前处理器所在的网格坐标。`@thisx * 100000` 把横坐标推入高位，`+ @thisy` 拼入纵坐标，末尾再执行 `+ 1`。

末尾 `+ 1` 的理由很直接：地图原点 `(0, 0)` 上的处理器只做乘加会得到 `0`，而协议把 `0` 保留给了“未认领的空闲单位”。加上 `1` 之后，原点处理器也能获得合法的非零 flag。

这套编码带来三个核心性质：

- 同一台处理器内的所有单位控制卡共享同一个 `myFlag`，彼此识别同一支队伍；
- 不同坐标的处理器拥有互不相同的 `myFlag`，天然隔离认领范围；
- `myFlag` 存放在普通变量里，每次进入卡片都会按当前坐标重新计算，因此挪动处理器位置会直接改变 `myFlag`。

## `unitbind`：完整 53 行（卡片 51 行）

示例源码为 `unitbind @poly unit`，后接一条 `print unit`。下面列出的是卡片本身的 51 行 lowering；标题中的 53 行指完整示例产物，即 51 行卡片 + 1 行正文 `print unit` + 1 行程序级入口跳过 `set @counter 0`（载体另计）。

### 卡片 lowering（已改名）

```mlog
op mul myFlag @thisx 100000
op add myFlag myFlag @thisy
op add myFlag myFlag 1
jump scan equal held null
ubind held
jump lost equal @unit null
sensor dead @unit @dead
jump lost notEqual dead 0
sensor flag @unit @flag
jump take equal flag myFlag
lost:
set held null
scan:
set steps 0
set anchor null
loop:
op add steps steps 1
jump fail greaterThan steps 8192
ubind @poly
jump fail equal @unit null
jump fail equal @unit anchor
jump keep notEqual anchor null
set anchor @unit
keep:
sensor dead @unit @dead
jump loop notEqual dead 0
sensor flag @unit @flag
jump take equal flag myFlag
jump loop notEqual flag 0
sensor controlled @unit @controlled
jump loop notEqual controlled 0
sensor flag @unit @flag
jump loop notEqual flag 0
set held @unit
ucontrol flag myFlag 0 0 0 0
end
end
end
end
ubind held
jump loop equal @unit null
sensor flag @unit @flag
jump loop notEqual flag myFlag
take:
set unit @unit
set held @unit
jump ok always x false
fail:
set unit null
set held null
ok:
```

下面我们把这 51 行拆成 A、B、C、D 四段，逐段核对逻辑。

### A. 复用 `held`

```mlog
jump scan equal held null
ubind held
jump lost equal @unit null
sensor dead @unit @dead
jump lost notEqual dead 0
sensor flag @unit @flag
jump take equal flag myFlag
lost:
set held null
```

`held` 保存着这张卡上一次认领或复用的候选单位。注意 `ubind held` 直接按**单位对象**绑定（区别于按单位类型轮询），只要这只单位仍在场上，处理器就能一步精确切回它。

进入 `take` 前，这一段会依次做三项校验：

- 检查 `@unit` 是否为 `null`：单位可能已阵亡、被移除，或者变量尚未指向有效实例；
- 检查 `@dead` 是否非零：确认单位存活；
- 检查 `@flag` 是否仍等于 `myFlag`：排除单位被其他处理器抢占或被 `unitfree` 释放的情况。

任意一项未通过就会跳到 `lost:`，把 `held` 置空并转入扫描；三项全部通过则直接跳到 `take:`，把 `unit` 和 `held` 同步为 `@unit`，零扫描、零写 flag。

**注意**：复用分支只校验 `@dead` 与 `@flag`，不检查 `@controlled`。已经贴着 `myFlag` 的单位即便被玩家或指挥系统接管，依然会被正常复用；`@controlled` 守卫只在准备认领陌生单位时生效。

### B. 扫描

```mlog
scan:
set steps 0
set anchor null
loop:
op add steps steps 1
jump fail greaterThan steps 8192
ubind @poly
jump fail equal @unit null
jump fail equal @unit anchor
jump keep notEqual anchor null
set anchor @unit
keep:
sensor dead @unit @dead
jump loop notEqual dead 0
sensor flag @unit @flag
jump take equal flag myFlag
jump loop notEqual flag 0
sensor controlled @unit @controlled
jump loop notEqual controlled 0
sensor flag @unit @flag
jump loop notEqual flag 0
```

`ubind @poly` 沿着原版单位游标逐只取出该类型单位，抵达末尾后会自动回绕。`anchor` 记下本轮扫描见到的第一只单位；当再次撞见 `anchor` 时，说明整个列表已经完整绕完一圈且无可用候选，直接跳往 `fail:`。

`steps` 是一道硬保险：扫描超过 `8192` 步仍未绕回 `anchor` 时强制终止。由于扫描过程中单位可能随时阵亡或新出生，没有这道步数上限，游标在极端情况下可能陷入死循环。

扫描体内部的过滤顺序经过刻意编排：

- `@dead != 0`：跳过死单位；
- `flag == myFlag`：遇到已归属本处理器的单位，直接跳 `take:`；
- `flag != 0`：带有他人 flag，跳过；
- `@controlled != 0`：虽无主但已被玩家、指挥或其他逻辑控制，跳过；
- 第二次读取 `flag`：复查在此间隙内是否被别的处理器插队写走，若已非零则跳过。

这里对 `@flag` 做了两次读取：第一次用于判定是否归己或归人，第二次放在 `@controlled` 检查之后。这样做的意图是将“读 flag 与写 flag 之间被竞态插队”的时间窗口压到最窄；它属于缩窄窗口的防御手段，在 mlog 语义下无法构成真正的原子操作。

留意 `jump take equal flag myFlag` 排在跳过非零 flag 之前——这意味着 `unitbind` 在扫描阶段会直接回收**已经带有本处理器 flag** 的单位。这也是它与 `unitnext` 的核心分水岭：`unitnext` 在扫描阶段会跳过一切非零 flag（含本处理器自己的），只认领纯空闲单位，仅在顶部 `held` 分支里确认上一轮刚贴完 flag 的那一只。

### C. 认领握手

```mlog
set held @unit
ucontrol flag myFlag 0 0 0 0
end
end
end
end
ubind held
jump loop equal @unit null
sensor flag @unit @flag
jump loop notEqual flag myFlag
```

这段认领逻辑在代码形态上分为四步：

1. 将当前候选存入 `held`；
2. 执行 `ucontrol flag myFlag 0 0 0 0` 写下工牌，并把单位纳入逻辑控制；
3. 连续排列四个 `end`；
4. 紧跟 `ubind held` / `sensor flag` / `jump loop` 的复核语句。

读这段展开时，第 3、4 步最容易引起误解。按照原版 v160.1 `EndI` 的实现，`end` 的唯一动作是把 `@counter` 置为指令总数，立即结束本轮执行；下一次 `runOnce` 检测到计数器越界，将其归零并从第 0 条指令重新开始。在默认 1 条/tick 下，“下一次”即下一 tick；若处理器每 tick 指令数更高且当前 tick 仍有剩余额度，则在同一 tick 内从顶部接着跑。因此，第一个 `end` 落地后，紧随其后的 `ubind held` 不会顺序执行，后三个 `end` 也没有任何跳转指向——四个 `end` 既不代表四个 tick，也不提供固定延时。

真正的复核发生在**下一次进入这张卡时的 A 段**：由于 `held` 已经记录了候选，`ubind held` 会重新绑回该单位并重读 `@flag`；若此时仍等于 `myFlag`，便正式跳入 `take:`。这就是**延迟确认**（Deferred Confirmation）在运行时的真实落点。

之所以必须采用延迟确认，是因为另一台处理器可能在同一刻同样读到 `flag == 0` 并紧接着写入它自己的 flag。写完后立刻回到顶部，等下一轮重入时再读一次，才能裁定最终胜出者；落败方读到的 flag 已经变成对手的编号，于是放弃该单位并继续扫描。

### D. 成功与失败

```mlog
take:
set unit @unit
set held @unit
jump ok always x false
fail:
set unit null
set held null
ok:
```

命中 `take:` 时，把单位同时写入用户变量 `unit` 和隐藏变量 `held`，随后跳过 `fail:`；命中 `fail:` 时，将两者一并清空为 `null`。

请始终区分用户变量 `unit` 与原版内置变量 `@unit`：成功时二者指向同一只单位；失败时 `unit` 严格保证为 `null`，而 `@unit` 往往还停留在扫描结束前最后触碰到的单位上。

## `unitnext`：完整 51 行（卡片 50 行）

示例源码为 `unitnext @flare scout`。下方 50 行为卡片本身的 lowering；加上程序级入口跳过 `set @counter 0` 共 51 行。

### 卡片 lowering（已改名）

```mlog
op mul myFlag @thisx 100000
op add myFlag myFlag @thisy
op add myFlag myFlag 1
jump scan equal held null
ubind held
jump lost equal @unit null
sensor dead @unit @dead
jump lost notEqual dead 0
sensor flag @unit @flag
jump take equal flag myFlag
lost:
set held null
scan:
set steps 0
set anchor null
loop:
op add steps steps 1
jump fail greaterThan steps 8192
ubind @flare
jump fail equal @unit null
jump fail equal @unit anchor
jump keep notEqual anchor null
set anchor @unit
keep:
sensor dead @unit @dead
jump loop notEqual dead 0
sensor flag @unit @flag
jump loop notEqual flag 0
sensor controlled @unit @controlled
jump loop notEqual controlled 0
sensor flag @unit @flag
jump loop notEqual flag 0
set held @unit
ucontrol flag myFlag 0 0 0 0
end
end
end
end
ubind held
jump loop equal @unit null
sensor flag @unit @flag
jump loop notEqual flag myFlag
take:
set scout @unit
set held null
jump ok always x false
fail:
set scout null
set held null
ok:
```

将它与 `unitbind` 逐行对照，差异精准地落在三处：

- 入口同样包含 `held` 复核分支，但 `take:` 分支改为 `set held null`——确认并交付给 `scout` 后立即清空 `held`，下一次运行强制重新扫描，绝不粘在原单位上；
- 扫描段去掉了 `jump take equal flag myFlag`，所有非零 flag（含本处理器已拥有的单位）一律跳过，只有入口 `held` 分支会接纳“上一轮刚认领的那一只”；
- `fail:` 分支将 `scout` 与 `held` 同时清空为 `null`。

### 一次性确认

虽然 `take:` 在文本顺序上排在认领握手之后，但和 `unitbind` 一样，控制流抵达 `take:` 靠的是下一次进入卡片时的入口 `held` 分支，遵循下面 5 步：

1. 认领阶段执行 `set held @unit`，写入 `myFlag`，触发 `end` 回到程序顶部；
2. 下一次执行流进入卡片，`jump scan equal held null` 检测到 `held` 非空，顺序落入复核；
3. `ubind held` 绑回候选单位，校验 `@dead == 0` 且 `flag == myFlag`；
4. 校验通过则跳至 `take:`，执行 `set scout @unit`，紧接着执行 `set held null`；
5. 再下一次调用 `unitnext` 时，`held` 已为 `null`，直接跳进 `scan:` 寻找下一只空闲单位。

概括地说，`unitnext` 的 `held` 是一张**一次性收据**（One-Shot Receipt），专用于核销上一轮刚认领的候选，交付即毁；而 `unitbind` 的 `held` 是**长期记忆**，交付后持续绑定该单位。两者的延迟确认机制完全一致，差异全在交付后的状态处置上。

## `unitfree`：完整 14 行（卡片 13 行）

示例源码为 `unitfree unit`。下方 13 行为卡片本身的 lowering；加上程序级入口跳过 `set @counter 0` 共 14 行。

### 卡片 lowering（已改名）

```mlog
op mul myFlag @thisx 100000
op add myFlag myFlag @thisy
op add myFlag myFlag 1
ubind unit
jump free equal @unit null
sensor dead @unit @dead
jump free notEqual dead 0
sensor flag @unit @flag
jump free notEqual flag myFlag
ucontrol flag 0 0 0 0 0
ucontrol unbind 0 0 0 0 0
set unit null
free:
```

`unitfree` 的职责单一且严格：只把归属本处理器的单位放回空闲池。以下三个前置条件必须同时成立才会执行释放：

1. `ubind unit` 之后 `@unit` 非 `null`；
2. `@dead` 等于 `0`；
3. `@flag` 严格等于 `myFlag`。

条件全部满足后，依次执行三条清理动作：

- `ucontrol flag 0 0 0 0 0` 将单位的 flag 清零；
- `ucontrol unbind 0 0 0 0 0` 解除逻辑控制；
- `set unit null` 清空用户变量。

只要有任何一项不满足，控制流就会直接跳到 `free:`，flag 和用户变量均保持原样。需要留心一个副作用：由于前面已经执行过 `ubind unit`，即便跳到了 `free:`，`@unit` 仍已被改写为指向该单位。别人的单位、原本空闲的单位，以及你手写自定义 flag 的单位，都会在守卫处直接跳过。

此外，`unitfree` 刻意不检查 `@controlled`：只要 `@flag == myFlag`，它就按协议清零。因此这里的“解控”解除的是 flag 协议上的归属关系，无法把正在手操单位的玩家赶下驾驶位。

## `unitfor`：完整 65 行（卡片 64 行）

示例源码为 `unitfor 2 @poly unit`，循环体为 `print unit`。这是卡片形态的写法；从文本导入时行尾还会带一个内部 `destIndex`，编译器按 `blockend` 重算后不会把它留在展开产物里。下方 64 行包含示例正文 `print unit`；加上程序级入口跳过 `set @counter 0` 共 65 行。

### 卡片 lowering（已改名）

```mlog
op mul myFlag @thisx 100000
op add myFlag myFlag @thisy
op add myFlag myFlag 1
set delivered 0
set phase 0
set owned 0
set anchor null
set steps 0
scan:
op add steps steps 1
jump afterLoop greaterThan steps 8192
ubind @poly
jump wrap equal @unit null
jump mark equal anchor null
jump wrap equal @unit anchor
jump keep always x false
mark:
set anchor @unit
keep:
sensor dead @unit @dead
jump scan notEqual dead 0
sensor flag @unit @flag
jump ours equal flag myFlag
jump scan equal phase 0
jump scan notEqual flag 0
sensor controlled @unit @controlled
jump scan notEqual controlled 0
sensor flag @unit @flag
jump scan notEqual flag 0
jump scan greaterThanEq delivered 2
jump scan lessThanEq room 0
set held @unit
ucontrol flag myFlag 0 0 0 0
end
end
end
end
ubind held
jump scan equal @unit null
sensor flag @unit @flag
jump scan notEqual flag myFlag
op sub room room 1
jump give always x false
ours:
jump count equal phase 0
jump scan greaterThanEq delivered 2
jump give always x false
count:
op add owned owned 1
jump scan always x false
wrap:
jump afterLoop notEqual phase 0
set phase 1
set delivered 0
set steps 0
op sub room 2 owned
jump scan equal @unit null
jump keep always x false
give:
set unit @unit
print unit
op add delivered delivered 1
jump scan always x false
afterLoop:
```

清单里的 `print unit` 代表用户循环体。你换成其他语句时，`give:` 下的 `print unit` 就会替换成对应的展开指令，而 `set unit @unit` 与 `op add delivered delivered 1` 始终由卡片负责维护。代码里的立即数 `2` 来自示例的 `count`；若把名额改成 `8`，所有涉及 `2` 的比较和 `op sub` 立即数都会同步变为 `8`。

下面我们按执行阶段拆解这份**两阶段扫描**（Two-Phase Scan）协议。

### 初始化与统计（`phase 0`）

入口首先重置五个局部状态变量：

```mlog
set delivered 0
set phase 0
set owned 0
set anchor null
set steps 0
```

进入 `scan:` 后，前段做的是与 `unitbind` 同源的安全扫描：`steps` 步数上限、`ubind @poly`、`anchor` 判环、`@dead` 过滤以及 `@flag` 读取。随后进入阶段分流：

```mlog
jump ours equal flag myFlag
jump scan equal phase 0
jump scan notEqual flag 0
```

当 `flag == myFlag` 时，控制流跳往 `ours:`。此时由于 `phase == 0`，`ours:` 会立刻转到 `count:`，只执行 `owned++` 并回到 `scan:`——这一步纯做人数清点，绝不触发循环体投递。

当 `flag` 与 `myFlag` 不等且仍处于 `phase 0` 时，直接 `jump scan`，连空闲单位也一概跳过。也就是说，**第一阶段只统计当前已拥有的单位总数，对场上任何单位保持只读。**

### 从统计切到投递（`wrap`）

当扫描绕回 `anchor` 或 `ubind` 返回 `null` 时，控制流落入 `wrap:`：

```mlog
wrap:
jump afterLoop notEqual phase 0
set phase 1
set delivered 0
set steps 0
op sub room 2 owned
jump scan equal @unit null
jump keep always x false
```

如果此时 `phase` 已经为 `1`，说明第二轮投递扫描也已绕完，直接跳往 `afterLoop:` 结束整个 `unitfor` 块。否则将 `phase` 切换为 `1`，重置 `delivered` 与 `steps`，并计算本轮可补招的名额：

```text
room = count - owned
```

`room` 表示“本轮最多还能认领几只新单位”。若已有数量 `owned` 已经超过上限 `count`，`room` 会变成负数，随后认领路径里的 `jump scan lessThanEq room 0` 会把它稳稳拦住，避免超额认领。

切换完阶段后，若当前 `@unit` 为 `null` 则回 `scan:`；否则直接 `jump keep`，不浪费当前已绑定的这只单位，立即按 `phase 1` 规则处理它。

### 投递与认领（`phase 1`）

进入 `phase 1` 后，`ours:` 分支负责投递已拥有的单位：

```mlog
ours:
jump count equal phase 0
jump scan greaterThanEq delivered 2
jump give always x false
```

只要本轮已投递数 `delivered` 尚未达到 `count`（此处为 `2`），就跳往 `give:` 把单位送入循环体；已达上限则跳过。

**注意**：`ours:` 分支位于 `@controlled` 检查之前。因此已经带有 `myFlag` 的单位即便正被玩家或指挥系统接管，依然会被照常投递；`@controlled` 守卫只拦截陌生单位的认领。

对于非本处理器拥有的单位，`phase 1` 会走入下方的认领路径：

```mlog
jump scan equal phase 0
jump scan notEqual flag 0
sensor controlled @unit @controlled
jump scan notEqual controlled 0
sensor flag @unit @flag
jump scan notEqual flag 0
jump scan greaterThanEq delivered 2
jump scan lessThanEq room 0
set held @unit
ucontrol flag myFlag 0 0 0 0
end
end
end
end
ubind held
jump scan equal @unit null
sensor flag @unit @flag
jump scan notEqual flag myFlag
op sub room room 1
jump give always x false
```

执行顺序可以拆成 5 步：

1. 跳过所有非零 flag 与 `@controlled` 非零的单位；
2. 再次读取 `@flag`，压窄竞态窗口；
3. 检查是否已投递满 `count` 只，或 `room <= 0`，任一成立即放弃认领；
4. 走完与 `unitbind` 相同的认领握手（写 `held`、写 `myFlag`、四个 `end`）；
5. 握手末尾虽然写着 `op sub room room 1` 与 `jump give`，但按 `end` 的语义，程序会直接从顶部重来，下一轮 `phase 0` 会重新清点 `owned` 并用 `count - owned` 重算 `room`。真正守住名额上限的是重入后的重新统计，而非这两条排在 `end` 后的指令。

`give:` 是实际的循环体投递点：

```mlog
give:
set unit @unit
print unit
op add delivered delivered 1
jump scan always x false
```

先把 `@unit` 赋给循环变量，再执行用户正文，最后执行 `delivered++` 并返回 `scan:`。`delivered` 在单轮内严格以 `count` 封顶；一旦达到上限，后续遇到的 `ours` 分支和认领分支都会直接跳过。

### `break` 与 `continue`

`break` 由通用块控制流处理，直接跳转到 `__ls_stmt_<destIndex + 1>`（即 `afterLoop:`），立刻离开整个 `unitfor`。

`continue` 则跳转到 `__ls_ub_step_<i>`。该标签生成在 `blockend` 位置、紧贴 `delivered++` 之前：

```mlog
step:
op add delivered delivered 1
jump scan always x false
```

因此执行 `continue` 会跳过循环体剩余语句，但**当前这只单位依然计入本轮已处理名额**（`delivered` 照常加一）。如果循环体里没有出现 `continue`，编译器不会生成这个标签，顺手省下一个宝贵的跳转位置名额。

### 两阶段设计原理

假如我们试图把扫描和认领揉进同一趟循环，立刻会撞上两个结构性矛盾：在还没数清自己手里已有多少只单位之前就开始补招，新认领的单位会动态改写“已拥有总数”，极易超招突破 `count`；同时统计与投递缠在一起，循环体的触发时机和执行次数都会变得难以预测。

两阶段扫描把职责切得干干净净：

- `phase 0` 只统计 `owned`，不认领、不投递；
- 扫描绕回 `wrap:` 后，用 `room = count - owned` 算出精确缺额；
- `phase 1` 才投递已有单位、按 `room` 补招空闲单位，并用 `delivered` 封顶。

更重要的是，这套结构天然扛得住 `end` 带来的重入：每认领一只新单位都会结束本轮、回到程序顶部（默认 1 条/tick 下于下一 tick 重跑）。重新进入卡片时，`phase 0` 自动把刚刚抢到手的单位计入 `owned`，随后 `phase 1` 正常投递。整个过程完全不依赖“上一轮停在第几行”这类脆弱状态。

## 协议设计动机

把前面四张卡的细节收束起来，背后的工程权衡主要有七条：

- **防止多处理器重复认领同一只单位。** 遵循“读 flag → 写 flag → `end` 回顶 → 重入复核”的流程（`unitbind` / `unitnext` 走 `held` 分支，`unitfor` 走 `phase 0` 重数）。少了这层重入复核，两台处理器在同一刻读到 flag `0` 后会同时以为自己认领成功。
- **避免抢占已被接管的单位。** 认领陌生单位前严格检查 `@controlled != 0` 并跳过，确保不把玩家、指挥或其他逻辑正占用的单位硬拉入队；已归属本处理器的单位跳过此项检查，复用与投递不受干扰。
- **应对动态变化的单位列表。** 扫描期间单位随时可能阵亡或出生，游标也会移动；`anchor` 负责检测完整绕环，`steps > 8192` 兜底防止死循环。
- **优先排除死单位。** `@dead` 校验排在 `@flag` 之前，死单位直接出局，不参与后续判断。
- **确保产物 100% 符合原版语法。** 仅输出 `op`、`set`、`ubind`、`sensor`、`ucontrol`、`jump`、`end`，不引入自定义指令，所有变量与标签名均遵循原版规则。
- **全部状态托管于普通变量。** `myFlag`、`held`、`phase` 等均存放在普通 mlog 变量中，零模组运行时依赖；处理器重载后变量归零，卡片自动通过重新扫描恢复状态。
- **符号携带语句下标以支撑反推。** `__ls_ub_*_<i>` 与 `__ls_stmt_<n>` 提供了稳定的结构指纹，使无载体程序也能按固定 lowering 逐条比对还原为卡片；一旦结构偏离则安全退回原版显示。

## 尾部结构：`set @counter 0` 与载体

在所有卡片的 lowering 之后，编译产物末尾还会附带**入口跳过**（Entry Skip）、**标记块**（Marker Block）与**载体**（Carrier）。以 `unitbind @poly unit` 加 `print unit` 为例，完整产物的尾部形态如下：

```text
set @counter 0
# @logic-sugar-v2 begin
# @logic-sugar-line unitbind @poly unit
# @logic-sugar-line print unit
# @logic-sugar-line set @counter 0
# @logic-sugar-v2 end
set __ls_sugar "<Base64 of the Sugar source>"
```

`set @counter 0` 属于程序级的入口跳过（全程序统一生成，无需每张卡各附一条），作用是把执行流直接送回第 0 行，确保排在后面的 `set __ls_sugar` 永远不参与运行。

`# @logic-sugar-v2 begin` 到 `# @logic-sugar-v2 end` 之间的标记块是纯注释，既不执行也不占指令预算，每行 `# @logic-sugar-line` 对应一条 Sugar 源码。由于原版客户端保存处理器时会丢弃注释，编译器同时写入一条真正的 `set` 指令：将 Sugar 源码经 Base64 编码后存入 `set __ls_sugar "..."`，靠它挺过原版的 parse/save 往返。（上方最后一行引号里的文字仅为示意，真实产物是一整行长 Base64 字符串。）

实际使用中还有五种常见情形需要心里有数：

- 当源码较长时，单条 `set __ls_sugar` 会自动拆分为 `set __ls_sugar_1`、`set __ls_sugar_2`……连续编号的分片，读取时按编号拼接还原。
- 若程序调用了函数库，尾部还会附加 `set __ls_lib "..."`（或 `set __ls_lib_N` 分片），专门保存实际用到的库函数子集。
- 老存档里可能见到 `# @logic-sugar-v1 begin` / `# @logic-sugar-v1 end` 标记块；当前版本仍兼容读取，新保存的存档统一写入 v2。
- 标记注释零指令开销，但 `set __ls_sugar`、`set __ls_lib` 这类载体行属于真实指令，会连同入口跳过一起占用 1000 条指令预算；源码越长、分片越多，占用越大。
- 若源码大到连分片都塞不下 1000 条上限，编译器会退回“不保存载体”并给出警告：程序照常运行，只是这份存档不再随身携带可还原的 Sugar 源码。

如果你主动删掉尾部载体，编辑器会按以下规则处理：

- 程序执行完全不受影响，因为实际运行的指令段毫无变动；
- 如果只删 `set __ls_sugar` 而保留标记块，`SugarCompiler.restore` 依然能读出标记块；但编辑器开屏只信任 `set __ls_sugar` 载体，因此会转走推断路径，无法保证整份源码原样还原。想要彻底测试推断路径，务必把标记块一并删掉；
- 载体与标记块双双缺失（或被原版保存丢掉）时，LogicSugar 会尝试根据 `__ls_ub_*` 符号名与固定指令序列反推回单位控制卡；
- 只要符号名、指令顺序或语句位置对不上（例如你手动改过跳转或重命名了变量），推断就会果断拒绝，老实展示原版指令；
- 玩家手写的普通 `ubind` / `@flag` 逻辑绝不会被误判为控制卡，推断器只认编译器生成的标准 lowering。

最后提醒一句：`set @counter 0` 同样属于产物契约的一部分。删掉它会导致指令流与编译器预期失配，引发载体校验失败，无载体推断通常也会拒绝还原。除非你在做专门调试，否则**不要**手动改动尾部结构。

## 认领让出：2 次原地 `@time` 等帧（已取代早期四个 `end`）

> **版本同步说明**：早期版本曾在认领段生成 4 条连续 `end`，现已全面替换为 `SugarFunctions.emitClaimYield` 的 **2 次原地 `@time` 等帧**（`set t @time; y1: jump y1 equal @time t; set t @time; y2: jump y2 equal @time t`），不再重置 `@counter`；同时 `myFlag` 改为 `floor(@thisx) * 1000 + floor(@thisy) + 1`（`strictEqual` 校验），常量 `count ∈ [1..16]` 的 `unitfor` 新增 O(1) `@counter` 槽位跳表快路径（带 500ms `@time` 补员冷却）。下方保留原四 `end` 历史分析供旧存档对照：

### 历史参考：早期四个 `end` 的语义读法

这里是阅读整份 lowering 时最容易卡壳的地方，笔者建议您务必结合原版执行器机制来读，切忌按高级语言的顺序执行直觉硬套。

在原版 v160.1 中，`EndI` 的 `run` 方法只干一件事：把 `@counter` 设为当前程序的总指令数。下一次 `runOnce` 发现计数器越界，便将其重置为 `0` 并从第 0 条指令重新开跑。默认处理器的速率是 1 条指令/tick，“下一次”通常就是下一 tick；如果调高了每 tick 指令数且本 tick 还有剩余额度，则会直接在同一 tick 内从顶部继续执行。总之，**`end` 的语义是“立刻结束本轮并回顶”，与“暂停一拍再执行下一行”毫无关系。**

由此可以直接推出三条铁律：

- 第一个 `end` 执行完毕后，紧挨着它的下一条指令不会执行，控制流已经回到程序顶部；
- 后三个 `end` 没有任何跳转指令指向它们，正常路径永远不会触达；
- 四个 `end` 既不等于等待四个 tick，也不提供任何固定延时。

那么 `unitbind` 的认领确认究竟在哪里完成？回到前面的 A 段：

```mlog
jump scan equal held null
ubind held
jump lost equal @unit null
sensor dead @unit @dead
jump lost notEqual dead 0
sensor flag @unit @flag
jump take equal flag myFlag
```

认领前已经把候选写进了 `held`。下一次程序从第 0 行重新执行并再次走进这张卡时，A 段会优先 `ubind held` 并重读 `@flag`；如果此时 flag 依然等于 `myFlag`，就直接跳入 `take:`。这就是延迟确认真正跑通的路径。

因此，排在 `end` 后面那几行 `ubind held` / `sensor flag` / `jump loop` 在正常路径上根本不会顺序执行——这是原版 `end` 语义与当前 lowering 形态并存时的客观读法。`unitbind` 和 `unitnext` 都借由下一次进入卡片时的 `held` 分支完成复核，区别只在交付后的 `held` 处置：`unitbind` 持续保留，`unitnext` 在 `take:` 里清空；`unitfor` 则靠下一次进入时的 `phase 0` 重新统计来把刚认领的单位纳入 `owned`，随后在 `phase 1` 投递，完全不依赖“上次停在哪一行”。

如果你在逻辑里需要真正的延时，请直接使用等待或计时类积木，**不要**指望靠数 `end` 的个数来凑时间。

## 自行审计清单

想亲手验证这份文档与真实编译器产物是否逐行一致，推荐按以下 8 步走一遍完整审计：

1. 在编辑器里单独放一张单位控制卡，保存后切到 Original 视图。
2. 对照本文的完整指令清单，逐行核对 `myFlag`、`ubind`、`sensor`、`ucontrol`、`jump` 的顺序；确认实际产物里的符号名均为 `__ls_ub_*` 形式。
3. 将产物交给原版处理器或 `LAssembler.read` 校验，确认每一行都可合法解析。仓库中的 `unitControlTest.productIsVanilla` 正是做这项检查：只放行 `op`、`set`、`ubind`、`sensor`、`ucontrol`、`jump`、`end` 与用户正文，并拒绝任何 `InvalidStatement`。
4. 重点抽查几处安全守卫：`@controlled` 仅拦截认领、`@flag` 双读、`steps > 8192`、`anchor` 判环，以及复核代码位于 `end` 之后、不会顺序执行这一事实；同时核对 `unitbind` / `unitnext` 的 `take:` 重入、`unitfor` 的 `phase 0` 重数，以及 `unitnext` 在 `take:` 中清空 `held`。
5. 核对 `unitfor` 的两阶段结构：`phase 0` 仅执行 `owned++`，`wrap:` 计算 `room = count - owned`，`phase 1` 才触发 `give:` 与认领，且由 `delivered` 封顶。
6. 同时删掉 `set __ls_sugar "..."` 与 `# @logic-sugar-v2` 标记块后重开处理器，观察无载体推断能否正确还原卡片；接着故意改动任意一条扫描守卫或变量名，确认推断器会安全拒绝并保持原版视图。
7. 想直观验证 `end` 行为，可以写一段“`end` 后面紧跟赋值语句”的极简程序放进 `LExecutor` 单步调试，亲眼观察 `@counter` 越界归零、后续行完全未执行的现象——这是理解四个 `end` 最直接的实证。
8. 参与开发时可运行 `.\gradlew.bat unitControlTest`。该测试会验证 lowering 结构形状（flag 拼接、四个 `end`、`unitbind` / `unitnext` 的 `take:` 重入、`unitnext` 的一次性 `held` 清空、`unitfor` 的 `break`/`continue`、原版可解析性以及载体往返），但不模拟运行时；运行时行为仍按第 7 步实测。

## 小结与思考

四张单位控制卡共享同一套基于 flag 的认领协议，并全部展开为纯原版 mlog：

- `myFlag = @thisx * 100000 + @thisy + 1`，保留 `0` 作为未认领标记；
- `unitbind` 优先复用长期 `held`，失效后再扫描或认领；
- `unitnext` 借助一次性 `held` 完成复核，交付即清空，扫描时跳过所有非零 flag 以持续领取新空闲单位；
- `unitfree` 严格只清理归属本处理器的单位；
- `unitfor` 按“统计 `owned` → 计算 `room` → 投递/认领并用 `delivered` 封顶”的两阶段执行；
- 载体负责无损保存卡片身份，缺失载体时推断器只认标准 lowering，结构偏离则保持原版。

留三个思考题帮你巩固底层直觉：

1. 为什么 `unitfor` 必须把统计和投递拆成两个阶段？如果改成边扫边认领，`room` 的计算会出现什么偏差？
2. 扫描阶段为什么要在 `@controlled` 检查前后各读一次 `@flag`？这种写法是压窄竞争窗口，还是彻底消除了并发竞争？
3. 在原版 `end` 的语义下，`unitbind` 与 `unitnext` 的认领确认究竟发生在哪一段？为什么无法按行号顺序去读 `end` 后面的几行指令？`unitnext` 在交付后立即清空 `held` 的目的是什么？

读完这一章，你已经掌握了 LogicSugar 单位子系统的全套底层协议。如果你想继续深入了解词法、表达式文法与 v5 ABI，可以转向 [语言规范](../spec.md)，或者返回 [教程目录](README.md) 挑选其他数据结构专题。

## 相关文档

- [玩家向教程](unit-control.md)：四张卡怎么选、字段和易错点。
- [重建规则](../reconstruction.md)：`unit-control` 的推断与拒绝规则。
- [术语表](../glossary.md)：单位控制卡、载体、隐藏状态变量。
- [架构总览](../architecture.md)：载体重建与反编译推断的位置。

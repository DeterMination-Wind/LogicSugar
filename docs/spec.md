# LogicSugar 语言规范（Language Specification）

> 适用基线：**LogicSugar v5.13+** / **Mindustry v160.1+**（兼容 v154+ 处理器运行时，特权传感器自动适配 v160 拆分表）。  
> 本文档以仓库源码为唯一事实源，定义 LogicSugar 的词法、控制流、表达式（`Expr`）、短路谓词（`exprsc`）、数据子系统内存布局、v5 ABI、编译产物契约与反编译重建安全门。

---

## 1. 设计目标与硬约束

1. **原版多人兼容（Vanilla Compatibility）**：保存到处理器的编译产物必须是任何未安装 LogicSugar 的原版 Mindustry 客户端均可直接解析、执行的标准 mlog 指令流。
2. **处理器指令硬上限**：`InstructionBudget.VANILLA_LIMIT = 1000`（强制取 `min(LExecutor.maxInstructions, 1000)`，不受第三方模组抬高影响）。因主程序末尾默认追加 1 条 `set @counter 0`（Entry Skip），有效可执行主体上限为 999 条（含跳过指令与持久化载体总计 ≤ 1000 条）。
3. **全局函数库上限**：`functions.txt` 适用独立上限 `SugarFunctions.libraryInstructionLimit = 10000` 条语句；保存处理器时仅按调用可达性嵌入被调用的库函数子集，并计入处理器的 1000 条预算。
4. **单机门禁边界**：不改变保存产物语义的编辑辅助（如自动补全、高亮、转义预览）无联机限制；会改变保存产物语义的调试选项（当前仅 `AssertEmit = emit`）在联机（`Vars.net.active()`）下强制回落为 `strip`。
5. **重建安全门（Verify Gate）**：任何从载体或纯原版 mlog 恢复为 LogicSugar 视图的结果，必须通过「重新编译并与原程序归一化可执行流逐条一致」的安全门；验证失败时一律保守回退为原版视图。

---

## 2. 词法结构、标识符与字面量

### 2.1 语句分隔与注释

- 语句以换行或 `;` 分隔（沿用原版 `LParser`）；`#` 至行尾为注释，注释与空行不计入 1000 条指令预算。
- 编译器保留注释标记：
  - 源标记块：`# @logic-sugar-v2 begin` / `# @logic-sugar-line <src>` / `# @logic-sugar-v2 end`（向后兼容读取 v1）。
  - 单行 Expr 卡自描述标记：`# @ls-expr-card <dest> "<escaped-expr>"`（紧跟在展开行之后）。
  - 多行 Expr 链标记：`# @ls-expr-card-chain <dest> "<escaped-expr>"`（紧跟在展开链尾之后；不替换任何行，载入时由折叠器在链逐行重编译一致后把整条链还原成同一张 Expr 卡，用于布尔 `||` / 三元等 select 链保留源码表达式）。
  - 跨处理器剪贴板片段头：`# @ls-fragment`。

### 2.2 标识符与保留命名空间

| 类别 | 词法规则 | 说明 |
| --- | --- | --- |
| 数据声明 / 函数标识符 | `[A-Za-z_][A-Za-z0-9_]*` | 由 `LiteralParse` 校验；禁止以保留前缀开头 |
| Expr 标识符 | `@?[A-Za-z_][A-Za-z0-9_]*` | 允许 `@health`、`@unit`、`@counter`、`@__AIR__` 等 |
| 地图数据补丁常量 | `@dp-<名称>`、`@status-dp-<名称>` | 用于 Expr、代码视图和 `exprsc` 的值位置。名称可含字母、汉字、数字、下划线和连字符，区分大小写 |
| `exprsc` 值 token | 带引号字符串 / `[-+]?(?:\d+(?:\.\d*)?\|\.\d+)` / `[@A-Za-z_][@A-Za-z0-9_.]*` | 仅接受已求值操作数，不嵌套算术或函数调用 |
| 空槽占位符 | `~` | 用于定长线格式卡片的空字段，防止 `LParser` 静态 token 数组串行污染 |

**保留命名空间（用户禁止定义或写入）**：
- `__ls_*`：编译器、内置函数与数据结构隐藏状态前缀（含 `__ls_sugar*`、`__ls_lib*`、`__ls_func_*`、`__ls_i_<callId>_*`、`__ls_builtin_*`、`__ls_ub_*`、`__ls_span_q|r|b`、`__ls_stk_*`、`__ls_que_*`、`__ls_deq_*`、`__ls_lst_*`、`__ls_hep_*`、`__ls_chn_*`、`__ls_import_*`）。
- `_0`, `_1`, `_2`, ...：Expr 栈式临时变量。
- `@__*`：编译期常量保留前缀（大小写不敏感）。未登记名称或出现在非 Expr 位置（如裸 `set`、简单条件、`case`、`exprsc`）均触发编译错误。

### 2.3 字面量与字符串转义

- **数值字面量**：Expr 支持十进制整数与小数（含 `.5` 形式；不含科学计数法词法，负号由一元 `-` 解析）。数据声明卡的 `base`、`size`、`rows`、`cols`、`capacity`、`words` 仅接受十进制整数字面量。
- **字符串转义**（对齐 Mindustry v160.1 `LParser.string()`）：支持 `\\`、`\"`、`\n`、`\uXXXX`。

### 2.4 编译期常量全表（表冻结，20 项）

仅在 Expr 卡、`expr` 表达式条件与 `return <expr>` 中合法，编译期直接替换为数值字面量：

| 类别 | 常量名 | 数值 |
| --- | --- | --- |
| 单位家族（`unit_family`） | `@__UNKNOWN__`, `@__GROUND__`, `@__AIR__`, `@__NAVAL__`, `@__TANK__`, `@__MECH__`, `@__SHIP__`, `@__SUPPORT__`, `@__CORE__` | `0` .. `8` |
| 单位等级（`unit_tier`） | `@__T1__`, `@__T2__`, `@__T3__`, `@__T4__`, `@__T5__` | `1` .. `5` |
| 单位星球（`unit_planet`） | `@__SERPULO__`, `@__EREKIR__` | `1`, `2` |
| 引擎常量 | `@__EPS__`, `@__TILESIZE__`, `@__TICKS_PER_SECOND__`, `@__SECONDS_PER_TICK__` | `1e-6`, `8`, `60`, `1.0/60.0` |

---

## 3. 结构化控制流、函数与单位控制

带 `c` 后缀的开始语句（如 `ifbeginc`）表示编辑器折叠态，编译语义与展开态完全相同。历史开发版闭合 token（`forend`、`whileend`、`switchend`）仅作只读解析，等价于 `blockend`。

### 3.1 分支与循环

| 语法（线格式） | 语义与编译说明 |
| --- | --- |
| `ifbegin[c] <val> <op> <cmp> <destIndex>`<br>`ifbegin[c] expr\|exprsc "<cond>" <destIndex>` | 条件分支起点；简单比较（除 `strictEqual` 外）取反条件单跳；`expr` 求值后判 `equal 0`；`exprsc` 编译为纯跳转短路控制流 |
| `elif <val> <op> <cmp>` / `elif expr\|exprsc "<cond>"` | 仅合法位于 `ifbegin` 顶层体内且在 `else` 之前 |
| `else` | 仅合法位于 `ifbegin` 顶层体内，每个 `if` 至多一个 |
| `whilebegin[c] <val> <op> <cmp> <destIndex>`<br>`whilebegin[c] expr\|exprsc "<cond>" <destIndex>` | 循环（动态边界编译为守卫式底部倒置，`while(true)` 编译为 `whilebegin x always false` 0 头部跳）；支持 `break` 与 `continue` |
| `forbegin[c] <var> <init\|~> <step\|~> <op> <cmp> <destIndex>`<br>`forbegin[c] <var> <init\|~> <step\|~> expr\|exprsc "<cond>" <destIndex>` | 计数循环（静态非空为底部单跳倒置，动态边界为守卫式底部倒置）；`init`/`step` 可省略（`~`）；`if` + 单行 `continue`/`break` 折叠为单条正向条件跳 |
| `switchbegin[c] <val> <destIndex> [raw \| stride <n> <tmp> abs\|rel]` | 多分支分发；`case <val>` 与 `default`（至多一个）仅合法位于 `switch` 内 |
| `break` / `continue` / `blockend` | `break` 跳出最近循环或 `switch`；`continue` 仅用于循环；`blockend` 闭合最近结构块 |

**代码视图 `iterlinks()` 语法糖**（仅代码视图）：Python `for link in iterlinks():`（可选同行过滤 `if <cond>:`，`where <cond>:` 为等价别名）、TS `for (const link of iterlinks())`、C++ `for (auto link : iterlinks())` 在解析/脱糖时改写为既有卡片组合：`forbegin __lsi_iterlinks_<n> 0 1 lessThan @links` + `getlink link <idx>` + `ifbegin link strictEqual null`（置 `continue` 跳过空项）；Python 过滤写法再把循环体包进 `ifbegin <cond>`，不满足条件时不执行循环体（TS/C++ 的 `for..of` 不支持该过滤子句）。隐藏下标 `__lsi_iterlinks_<n>` 避开保留前缀 `__ls_` 并逐循环递增，嵌套/多个循环互不冲突；未新增卡片或载体格式，旧版可读。产物不保证跨 tick 快照：循环期间链接被拆除导致 `@links` 压缩时，后续元素左移，循环可能跳过紧邻元素；`strictEqual null` 仅防护空项/越界。重开时载体保存的是脱糖后的块语法，因此代码视图/积木视图显示等价的普通循环。

**`SwitchStrategy` 策略**：
- `auto`（默认）：对整数 `case` 且值域跨度 `<= 255` 的普通 `switch`，自动对比比较链与带 `1e-6` 整数守卫 `@counter` 跳转表的指令数并择优。
- `chainOnly`：强制生成比较链。
- `raw` 与 `stride` 属于程序内显式声明属性，不受本机策略影响。

### 3.2 函数与函数库

- **定义**：`funcdef[c] <name\|~> <params\|~> [~\|void\|none\|value\|val] <destIndex>`（参数逗号分隔；不支持递归）。
- **调用**：`funccall <name> "<args>" <result\|~>`（也可在 Expr 内以 `name(args...)` 调用）。
- **返回**：`return "<expr>"`（空串 `""` 表示无返回值）。
- **两种展开模式**：
  - `FuncMode.normal`（默认）：将可达函数提升至主程序尾部共享子程序，调用点保存返回地址已合并为 2 行 `op add __ls_func_<f>_ret @counter 1` → `jump __ls_func_<f>_entry`（反编译器同时兼容旧 3 行前导），返回 `set @counter __ls_func_<f>_ret`。
  - `FuncMode.inline`：按调用点原地展开，局部临时名添加 `__ls_i_<callId>_` 前缀以避免冲突。
- **库函数隔离**：库函数内部写入的变量与参数自动重整为 `__ls_func_<fn>_<var>`；`@` 系统变量及 `cellN`/`bankN`/`memoryN` 链接设备豁免重整。

### 3.3 单位控制原语

LogicSugar **不提供通用 `foreach` 语句**；单位控制由四张专用语句提供，并通过处理器坐标唯一 flag `__ls_ub_uid = @thisx * 100000 + @thisy + 1`（`0` 表示空闲）避免多处理器争抢同一单位：
- `unitbind <type> <var>`：绑定并持久认领 1 个空闲单位（重入时优先复核已持有单位）。
- `unitnext <type> <var>`：认领下一个空闲单位并在交付后释放本地引用（一次性分派）。
- `unitfor[c] <count> <type> <var> <destIndex>`：在循环体内依次遍历并认领至多 `count` 个指定类型单位（常量 `1..16` 走 O(1) `@counter` 槽位跳表 + 500ms 补员冷却；认领让出采用 2 次原地 `@time` 等帧，不再发射 `end`）。
- `unitpoolop <pool> <op> <arg1> <arg2|~> <result|~>`：积木模式单位池操作卡（`bind`/`set`/`get`/`readFlag`/`writeFlag`/`syncTo`/`syncFrom`），与代码视图 `pool.op(...)` 双向无损互转，支持全程序单索引变量/单写入值自动特化（调用点省掉 `set idx`/`set val` 仅需 2 条指令）。
- `unitpool <name> <size> <unit|value> [bounds]`：声明编译期单位/数值寄存器池（0 运行时指令；`size <= 4` 用无分支 `select` 链，`size >= 5` 用共享 `@counter` 跳表子程序；`unit` 模式下若全程序仅用 `bind(i)` 则自动生成直绑 `ubind` 专用跳表，`value` 模式作为纯数值表统一复用 `get` 跳表；常量索引读写/绑定直连槽位变量，大表动态读写直接消费 `__ls_up_<name>_val` 零中转拷贝；默认走 **`裸表`** 去掉 `floor` 与越界保护，每张表省 5~6 条指令与 2 个标签，末尾带 `bounds` 或卡片切换 `带边界` 时开启防 `NaN` 越界保护），可作为与 `span` 平级的虚拟内存源直接 `read`/`write`，并支持 `bind`/`get`/`set`/`readFlag`/`writeFlag`/`syncTo`/`syncFrom`。
- `flaglayout <name> "<spec>"`：声明 `@unit.flag` 53 位二进制或 `dec` 15 位十进制位段布局（0 运行时指令），支持 `get`/`extract`/`set`/`pack` 安全位段读写。
- `unitfree <var>`：释放指定单位的 flag（清零为 `0`）。

---

## 4. 表达式语言（`Expr`）与短路逻辑（`exprsc`）

### 4.1 Expr 文本导入形式

在文本导入或编辑器独立行中，以下赋值形式被 `ExprTextImport` 识别为 `ExprStatement`：
- `<var> = <expr>`
- `@counter = <expr>`（`@` 开头左值仅允许 `@counter`）
- `<array>[<idx>] = <expr>`、`<matrix>[<r>][<c>] = <expr>`
- `<record>.<field> = <expr>`

### 4.2 Expr 运算符优先级与结合性（从低到高，共 12 级）

| 优先级 | 运算符 | 结合性 | 编译目标 / 语义说明 |
| --- | --- | --- | --- |
| 1 | `\|\|` | 左结合 | 逻辑或：先对左右操作数各做 `land` 归一到 0/1 再 `op or`（非按位或） |
| 2 | `&&` | 左结合 | 逻辑与：`op land` |
| 3 | `==`, `!=`, `===` | 左结合 | `equal`, `notEqual`, `strictEqual` |
| 4 | `<`, `>`, `<=`, `>=` | 左结合 | `lessThan`, `greaterThan`, `lessThanEq`, `greaterThanEq` |
| 5 | `xor` | 左结合 | 按位异或关键字（大小写不敏感） |
| 6 | `&` | 左结合 | 按位与 `and` |
| 7 | `<<`, `>>`, `>>>` | 左结合 | `shl`, `shr`, `ushr` |
| 8 | `+`, `-` | 左结合 | `add`, `sub` |
| 9 | `*`, `/`, `//`, `%`, `%%` | 左结合 | `mul`, `div`, `idiv`, `mod`, `emod` |
| 10 | `-x`, `!x`, `~x` | 前缀一元 | `op sub 0 x`、`op equal x 0`、`op not x 0` |
| 11 | `^` | **右结合** | `pow`（优先级高于右侧一元前缀） |
| 12 | 原子与后缀 | 左结合 | 字面量、常量、变量、`(expr)`、`fn(args...)`、`.prop`、`.method(args...)`、`[idx]` |

**显式未支持语法（非目标 / 已知边界）**：
- **不支持**三元条件运算符 `cond ? a : b`（`select` 目前仅由 `SpanAccess` 内部发射）。
- **不支持**按位或运算符 `|`（分词器保留该字符但解析器未开放此分支）。
- **不支持** `foreach` 循环语句（单位遍历请使用 `unitfor`）。

### 4.3 内建函数与名称解析优先级

名称解析按严格顺序分派：
1. `DataCallStatement` 固定根节点（忽略用户函数遮蔽）
2. 数学内建：
   - 一元（16 个）：`not`, `abs`, `sign`, `log`, `log10`, `floor`, `ceil`, `round`, `sqrt`, `rand`, `sin`, `cos`, `tan`, `asin`, `acos`, `atan`
   - 二元函数型（7 个）：`max`, `min`, `angle`, `angleDiff`, `len`, `noise`, `logn`
   - 特殊重载：1 参 `len(buf)` 折叠为数组声明长度；1 参 `min(a)` / `max(a)` 走数组批量运算
3. `ExprIntrinsics`（含数据模块操作与 `unit_family`/`unit_tier`/`unit_planet`；若存在同名用户 `funcdef` 或库函数则被用户函数遮蔽）
4. 本地 `funcdef` 或全局函数库 `SugarFunctions.library()`

### 4.4 成员访问、Sensor、单位分类与只读 Getter 糖

- **Record 成员**：若基底已声明为 `record`，`p.f` 读/写均直接编译为 `set` 读写 `p_f`；访问未声明字段报错。
- **Sensor 属性**：非 `record` 基底的 `obj.prop` 或 `obj.@prop`（大小写不敏感）查 `LAccess.senseable`（特权处理器额外含 `LAccess.senseablePrivileged`），编译为 `sensor <tmp> obj @<canonical>`。`obj.type` 返回内容对象（如方块 `@switch`）而非字符串：`link.type == "switch"` 对对象与字符串比较恒为 `false`，代码视图给出 `ts.sem.type-string-compare` 警告并建议改用 `@switch` 等内容常量；`type` 本身可作为变量名（如 `type = link.type`），仅当语句以 `type <Ident> …` 开头时才按 TS 类型别名跳过。
- **地图数据补丁**的物品、液体、方块、单位、天气由 `@dp-名称` 引用，状态效果使用游戏实际注册的逻辑名（160.7、160.8 为 `@status-dp-名称`，160.4 为 `@dp-名称`）。常量可用于比较、赋值和实参。只有地图加载了对应内容时，游戏才能解析出实际对象。原版 `lookup` 的数字 ID 表保持不变。
- **补丁成员读取**使用当前地图的逻辑名，点后的 `@` 可省略。`vault1.dp-ore` 生成 `sensor <tmp> vault1 @dp-ore`。物品和液体可读库存，方块与单位可读载荷，`@unit.status-dp-frost` 读取状态剩余秒数。可读取的值取决于原版目标类型。天气交给世界处理器的 `weathersense` / `weatherset`。
- 显式常量中的连字符始终属于名称。省略成员前的 `@` 时，优先识别已加载的完整名称。例如 `vault1.dp-ore-2` 优先读取名为 `dp-ore-2` 的物品。要减去 2，写成 `vault1.dp-ore - 2`。普通表达式 `dp-ore` 仍表示两个变量相减。
- **单位分类内建**：`unit_family(u)`、`unit_tier(u)`、`unit_planet(u)` 按 v160 `logicids.dat`（0..55）无分支展开，未知/模组单位或 `null` 返回 `0`。
- **只读 Getter 方法糖与下标糖**（大小写不敏感；所有数据结构下标糖均只读，赋值报编译错误）：
  - `list`：`l[i]` / `l.get(i)` / `l.at(i)`、`l.find(v)` / `l.indexOf(v)`、`l.size()` / `l.length()` / `l.count()`
  - `heap`：`h.size()` / `h.length()` / `h.count()`
  - `stack`：`s.top()` / `s.peek()`、`s.size()` / `s.count()`
  - `queue`：`q.front()` / `q.peek()`、`q.size()` / `q.count()`
  - `deque`：`d.front()` / `d.peekFront()`、`d.back()` / `d.peekBack()`、`d.size()` / `d.count()`
  - `bitset`：`b[i]` / `b.test(i)` / `b.get(i)`、`b.count()`
  - `map`：`m[k]` / `m.get(k)` / `m.lookup(k)`、`m.has(k)` / `m.contains(k)` / `m.containsKey(k)`、`m.size()` / `m.length()` / `m.count()`
  - `uset`：`s.has(v)` / `s.contains(v)`、`s.size()` / `s.length()` / `s.count()`
  - `chain`：`c[i]` / `c.get(i)`、`c.head()`、`c.next(i)`、`c.len()` / `c.length()` / `c.size()` / `c.count()`

### 4.5 短路逻辑子语言（`exprsc`）

- 文法：`Or -> And ('||' And)*`，`And -> Not ('&&' Not)*`，`Not -> '!' Not | Primary`，`Primary -> '(' Or ')' | Atom`，`Atom -> Value (CompOp Value)?`（单操作数等价于 `Value != 0`）。
- 比较符：`==`, `!=`, `===`, `<`, `>`, `<=`, `>=`。`===`（`strictEqual`）的逻辑否定通过交换真/假跳转目标完成，不降级为有损 `notEqual`。
- 不允许在 `exprsc` 内嵌套算术、函数调用或 `@__` 编译期常量。

---

## 5. 数据子系统内存布局与 v5 ABI

所有数据声明卡均为纯编译期元数据，降级阶段完全剥离（0 指令）。

| 结构 | 声明卡语法 | 内存占用区间 | 隐藏状态变量 | 备注 |
| --- | --- | --- | --- | --- |
| `array` | `array <name> <mem> <base> <size>` | `[base, base+size)` | 无 | 支持 `buf[i]` 读写与 `len(buf)` 折叠 |
| `matrix` | `matrix <name> <mem> <base> <rows> <cols>` | `[base, base+rows*cols)` | 无 | 行主序 `base + i*cols + j` |
| `span` | `span <name> "<c0 + c1 + ...>"` | ≥2 块等容量内存，总容 `N*C` | `__ls_span_q/r/b` | 仅支持 `read`/`write`、`array`/`matrix` 下标与 `arrayinit`；**禁止传入非 `spanread`/`spanwrite` 的 `__ls_builtin_*`** |
| `record` | `record <name> <f1>..<f8>`（空槽 `~`） | **不占内存** | 无（展开为 `<name>_<field>`） | 读写均用 `set`，完整保留对象/字符串/`null` |
| `stack` | `stack <name> <mem> <base> <size>` | `[base, base+size)` | `__ls_stk_<n>_top` | LIFO 栈 |
| `queue` | `queue <name> <mem> <base> <size>` | `[base, base+size)` | `__ls_que_<n>_head/_tail/_count` | 环形 FIFO 队列 |
| `deque` | `deque <name> <mem> <base> <size>` | `[base, base+size)` | `__ls_deq_<n>_head/_tail/_count` | 环形双端队列 |
| `bitset` | `bitset <name> <mem> <base> <words>` | `[base, base+words)` | 无 | 每槽 64 位，LSB 为位 0 |
| `map` | `map <name> <mem> <base> <cap>` | `[base, base+2*cap)`（前半键、后半值） | `__ls_map_<n>_count` | 开放寻址线性探测，NaN 空槽/墓碑；使用前须 `map_clear` |
| `uset` | `uset <name> <mem> <base> <cap>` | `[base, base+cap)` | `__ls_set_<n>_count` | 开放寻址集合；使用前须 `set_clear` |
| `list` | `list <name> <mem> <base> <size>` | `[base, base+size)` | `__ls_lst_<n>_count` | 动态顺序表（`vector_*`） |
| `heap` | `heap <name> <mem> <base> <size>` | `[base, base+size)` | `__ls_hep_<n>_count` | 0-indexed 二叉小顶堆 |
| `chain` | `chain <name> <mem> <base> <size>` | `[base, base+2*size)` | `__ls_chn_<n>_head/_free` | 节点 `i` 值在 `base+2*i`、next 在 `base+2*i+1`；使用前须 `chain_init`/`chain_clear` |

### v5 值与返回码 ABI（`docs/api-v5.md`）

1. **值拷贝**：统一使用 `set`（`CopyLine`），保证单位/建筑/字符串/`null` 不被 `op add ... 0` 退化为数字。
2. **错误码统一**：可失败操作失败时统一返回 **`-1`**；布尔查询（`map_contains`、`set_contains`、`bitset_test`）返回 **`0` / `1`**；成功/失败状态型操作（`vector_insert`、`heap_push`、`chain_free` 等）返回 **`1` / `-1`**。
3. **空容器 / 越界读取（Mindustry v160.1）**：v160.1 起原版 `MemoryBuild.read` 越界（含地址 `-1`）返回 **`null`**（旧版 Mindustry 为 `NaN`）；空容器读取哨兵跟随游戏运行时返回。
4. **无结果数据调用卡**：`datacall <operation> <dest\|~> "<args>"` 支持 68 个规范操作（旧短名解析时自动归一化）；14 个纯副作用操作（`array_fill/copy/sort/sort_desc/reverse/swap`、`stack/queue/deque/map/set_clear`、`bitset_set/reset`、`chain_set_head`）允许目标槽填 `~`。

---

## 6. 编译产物、持久化载体与重建契约

1. **Entry Skip**：普通保存模式下主程序末尾追加 `set @counter 0`，跳过尾部的持久化载体行，防止处理器执行到 Base64 字符串赋值。
2. **持久化载体与分片**：
   - `set __ls_sugar "<base64>"`（存储压缩后的 Sugar 源码）与 `set __ls_lib "<base64>"`（存储被调用的库源码快照）。
   - 单片字符上限 `60000`（避开原版 `LParser` 65535 token 限制），超限时自动分片为 `__ls_sugar_1`, `__ls_sugar_2`, ...（`__ls_lib_N` 同理）。分片行与 lowered 指令一起计入 1000 条指令上限；超限时拒绝保存，绝不丢弃载体静默丢失源码。
3. **16KB 压缩存储上限**：Mindustry 处理器存档压缩字节上限为 `16384` bytes。当带注释标记的产物超限时，保存管线自动剥离冗余注释标记块（`stripMarkers`）仅保留载体再重试压缩；仍超限时报错并保留本地草稿。
4. **反编译与载体校验门**：
   - 有载体时：`SugarCompiler.verifyRestore` 将载体恢复出的 Sugar 重新编译，经 `matchesStoredStream`（剥离载体与标记、`canonicalizeCopies` 归一 `set` 与旧版 `op add ... 0`、幂等无条件跳转穿线）比对可执行指令流；通过即打开 Sugar 视图，否则降级至纯原版反编译。
   - 无载体时：`SugarDecompiler` 执行贪心 + 有界回溯（`MAX_VETO_RETRIES = 8`）结构恢复，并对每个候选执行跨维度 `verify` 安全门；任一未过门均安全回退为原版语句。

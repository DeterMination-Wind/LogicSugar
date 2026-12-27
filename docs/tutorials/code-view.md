# 代码视图

你有没有过这种体验：在 Mindustry 里写到三四十行逻辑的时候，光是用鼠标在积木之间上下拖拉、点开输入框改个变量名，手腕就开始抗议了？V6.0.0 新增的**代码视图**（Code View）就是为了解决这个痛点而生的——它让你在原版 `SugarLogicDialog` 里一键从**积木模式**（Blocks Mode）切到纯文本代码编辑器，而且还贴心地准备了 **TypeScript**、**C++**、**Python** 三种语言风格任你挑。本节我们将带你走完代码视图的开启与切换、三种语言风格的写法对照、补全与诊断排错，以及高级积木和 MDT 调试行如何无损往返。

> English version: [en/code-view.md](en/code-view.md)。如果你还没接触过 LogicSugar 的基础积木，推荐先看 [README.md](README.md) 了解声明卡与指令预算，再回来用代码视图起飞。

## 切换入口与语言风格

先建立一个最核心的直觉：**代码视图不是另一门独立的新语言，而是同一份 LogicSugar 程序的“文本皮肤”**。无论你在积木模式拖卡片，还是在代码视图里敲 TS / C++ / Python，点下保存或切回积木时，底层都会经由 `TsBridge` 双向无损转换成同一套 Sugar 源码，最后编译成 100% 原版兼容的 `mlog`（指令数依然严格受 `1000` 条原版上限约束）。

![积木模式与顶部代码视图切换栏](../images/v6.0.0/zh/01_blocks_mode.png)

打开任意逻辑处理器，你在顶部状态栏最左侧就能看到 `[积木模式 | 代码视图]` 分段按钮：

- **临时切换语言风格**：切进代码视图后，点一下旁边的语言按钮（默认显示 `TS`），它会在 `TS` → `C++` → `Python` 之间循环切换，并**实时把当前编辑器里的代码翻译成对应风格**，不用手动重写。
- **固定默认模式与风格**：打开游戏「设置 → 逻辑语法糖」，把**默认逻辑编辑器模式**（`logicsugar.editorDefaultMode`）设为「代码视图」，把**代码视图语言风格**（`logicsugar.codeStyle`）改成你最顺手的 `TypeScript`、`C++` 或 `Python`（Neon 模组聚合设置页里也有完全一致的选项）。

![LogicSugar V6.0.0 代码视图设置项](../images/v6.0.0/zh/09_settings_v6.png)

> 推荐：平时写超过 20 行逻辑、或者需要大量改公式时，**优先**切进代码视图批量敲完，再切回积木模式扫一眼结构；刚接触某个新卡片（比如数据结构声明卡）时，先在积木模式拖一张出来，再切进代码视图看它长什么样，学习成本最低。

> **表达式与临时变量**：代码视图里需要多条指令才能算完的表达式（例如 `enable = (flags & bit) != 0`、`x = a || b`、复杂三元 `x = a > 0 ? b + 1 : c - 1`、`if (u.health > 0)` 的条件、函数里的 `return (flags & bit) != 0`）在切到积木模式时会保留为 Expr 表达式卡、`expr` 模式条件或 Return 表达式，再切回代码视图仍是原表达式，不会展开成 `_tmp0` / `_t0` 临时变量，`if` 条件也不会被降级成原版 op 比较。只有表达式语言无法直接表达的参数或 Java 风格方法（例如 `print(a + b)` 的实参、`u.within(...)`、`items.get(...)`）才会在积木里生成临时变量；`read(...)`、`getlink(...)` 等会返回值但本质是命令的调用会正确回落为原生命令（`if (read(cell1, 0) > 0)` 不会变成无法编译的 `expr` 条件）。依赖声明上下文的数组/矩阵/span/record 表达式卡在切回代码视图时会显示为展开后的物理 `read`/`write` 写成（例如 `array buf cell1 0 8` 的 `x = buf[3]` 显示为 `read(cell1, 3)`），避免切回积木时把别名 `buf` 误当成内存块。切回代码视图时 Sugar 表达式会按 TS/C/Python 的运算符优先级补全括号（例如积木里的 `flags&bit!=0` 显示为 `(flags & bit) != 0`、`(-a) ^ b` 显示为 `(-a) ** b`、`a % b` 保持 `%`、`//`/`%%` 显示为 `Math.floor`/`Math.emod`），避免 `&` 与 `!=`、一元与幂等优先级差异改变语义；`@__EPS__` 等编译期常量保留名称，数字不会写成不可回读的科学计数法。

## 三种语言风格对照

为了让你一眼看清“同一段逻辑在三种风格下分别怎么写”，我们把下面这段包含函数、循环、三元判断、`printfmt`、单位控制和绘图的最小可运行程序分别展开来看。

### 1. TypeScript 风格（默认）

![TypeScript 代码视图](../images/v6.0.0/zh/02_code_ts.png)

```ts
__raw("const LIMIT 10");
function add(a, b): any {
  let _r = a + b;
  return _r;
}
let sum = 0;
for (let i = 0; i < 5; i++) {
  sum = add(sum, i);
}
if (sum > LIMIT ? 1 : 0) {
  printfmt("sum={sum}");
  printflush(message1);
}
ubind(@poly);
ucontrol.approach(@thisx, @thisy, 8);
```

### 2. C++ 风格

![C++ 代码视图](../images/v6.0.0/zh/03_code_cpp.png)

```cpp
__raw("const LIMIT 10");
auto add(auto a, auto b) {
  auto _r = a + b;
  return _r;
}
auto sum = 0;
for (int i = 0; i < 5; i++) {
  sum = add(sum, i);
}
if (sum > LIMIT ? 1 : 0) {
  printfmt("sum={sum}");
  printflush(message1);
}
ubind(@poly);
ucontrol.approach(@thisx, @thisy, 8);
```

### 3. Python 风格

![Python 代码视图](../images/v6.0.0/zh/04_code_python.png)

```python
__raw("const LIMIT 10")
def add(a, b):
  _r = a + b
  return _r
sum = 0
for i in range(0, 5):
  sum = add(sum, i)
if sum > LIMIT ? 1 : 0:
  printfmt("sum={sum}")
  printflush(message1)
ubind(@poly)
ucontrol.approach(@thisx, @thisy, 8)
```

### 三种风格核心差异速查

概念看着多，其实落到日常写法上就这几个固定对应关系，我们直接做成对照表帮你划清边界：

| 语法元素 | TypeScript (`TS`) | C++ (`C++`) | Python (`Python`) |
| --- | --- | --- | --- |
| 注释 | `// 单行` | `// 单行` | `# 单行` |
| 函数定义 | `function f(a, b): any { ... }` | `auto f(auto a, auto b) { ... }` | `def f(a, b):` + 缩进 |
| 变量赋值 | `let x = 0;` | `auto x = 0;` / `int x = 0;` | `x = 0` |
| 布尔与空值 | `true` / `false` / `null` | `true` / `false` / `null` | `True` / `False` / `None` |
| 逻辑与/或/非 | `&&` / `\|\|` / `!` | `&&` / `\|\|` / `!` | `and` / `or` / `not` |
| 计数循环 | `for (let i = 0; i < 5; i++) { ... }` | `for (int i = 0; i < 5; i++) { ... }` | `for i in range(0, 5):` |
| 遍历链接 | `for (const link of iterlinks()) { ... }` | `for (auto link : iterlinks()) { ... }` | `for link in iterlinks():` |
| 遍历链接（带过滤） | — | — | `for link in iterlinks() if (link.type != @switch):` |
| 多返回值解构 | `[x, y, found] = ulocate.ore(@copper);` | `auto [x, y, found] = ulocate.ore(@copper);` | `x, y, found = ulocate.ore(@copper)` |
| 分支匹配 | `switch (v) { case 1: ... break; }` | `switch (v) { case 1: ... break; }` | `match v:` / `case 1:` |

> **`iterlinks()`**：按 `@links` 索引 `0 .. @links - 1` 调用 `getlink` 遍历处理器链接；`null` 项会被跳过（`strictEqual null` 后 `continue`）。Python 写法还支持在同行追加过滤条件 `if <cond>:`（`where <cond>:` 为等价别名，例如 `for link in iterlinks() if (link.type != @switch):`），脱糖后循环体包在 `ifbegin <cond>` 中，不满足条件时不执行；TS/C++ 的 `for..of` 不支持该过滤子句。它是代码视图语法糖，脱糖为现有的 `forbegin` + `getlink` + 条件跳过卡片，因此重开代码/积木视图会显示等价的普通循环，且旧版 LogicSugar 也能读取。循环跨 tick 运行时若链接被拆除导致 `@links` 压缩，后续元素左移，循环可能跳过紧邻元素。
>
> **`.type` 比较**：`link.type` 返回方块内容对象（如 `@switch`），不是字符串；写 `link.type == "switch"` 在运行期恒为 `false`，代码视图会给出警告并建议改用 `@switch`。`type` 本身仍可作变量名（`type = link.type`），只有 `type <标识符> …` 才会按 TS 类型别名跳过。

> 注意：**不要**把代码视图当成完整的 Node.js、GCC 或 CPython 解释器！这里没有类（`class`）、泛型、闭包、指针或标准库 `import`。你在代码视图里写的一切最终都要编译成 Mindustry 处理器指令，所以字段名、方法名、内置变量名（如 `@thisx`、`@poly`、`ucontrol.approach`、`draw.rect`）全都**严格沿用 Mindustry / LogicSugar 原版命名**。

## 补全、实时诊断与 mlog 预览

手敲代码最怕两件事：一是记不住子命令拼写，二是写错一个字母要等保存退出才爆雷。代码视图把 IDE 的三件套直接搬进了游戏里：

1. **智能补全**（Autocomplete）：敲出 `ucontrol.`、`draw.`、`ulocate.`、`Math.` 或者按 `Ctrl + Space`，光标下方会弹出带类别色标与参数签名的补全菜单；上下键选择，`Tab` 或 `Enter` 上屏，`Esc` 关闭。
2. **实时诊断与问题面板**（Diagnostics & Problems Panel）：写代码时后台会实时跑词法、语法与语义检查——比如试图给只读内置变量 `@thisx = 10` 赋值，或者把 `ucontrol.approach` 拼错成 `ucontrol.unknownCmd`，行号槽立刻亮红点、代码下方画红波浪线，点顶栏的「错误计数」按钮即可展开底部问题面板，点任意条目直接跳到出错行。
3. **编译后原版 mlog 预览**：点顶栏最右侧的 `预览 mlog`，随时查看当前代码编译后的纯原版 `mlog` 与精确指令数（如 `29 / 1,000`），还能一键复制发给没装模组的联机队友。

![代码视图智能补全弹窗](../images/v6.0.0/zh/05_autocomplete.png)

![代码视图实时诊断与问题面板](../images/v6.0.0/zh/06_diagnostics.png)

![编译后原版 mlog 预览弹窗](../images/v6.0.0/zh/07_mlog_preview.png)

### 读取当前地图的 DP 内容

进入带数据补丁的地图，在代码视图或积木参数里输入 `@dp-` 查看当前地图新增的物品、液体、方块、单位和天气。状态效果在 160.7 和 160.8 上请输 `@status-dp-`，160.4 上也使用 `@dp-`。也可以用 `@` 加本地化名称搜索。选中后插入的是游戏使用的内部名。

下面假设地图添加了物品 `ore`、液体 `brine`、单位 `drone` 和状态 `frost`，并已连接仓库、水罐和绑定单位。请用补全列表里的实际名称替换示例。

```ts
let ore = vault1.@dp-ore;
let brine = tank1.dp-brine;
let isDrone = @unit.type == @dp-drone;
let seconds = @unit.@status-dp-frost;
```

在支持载荷的目标上，`@unit.dp-drone` 表示装载的这种单位的数量。判断当前绑定的单位类型请用例子中的 `@unit.type`。天气由世界处理器读取，例如 `let active = weathersense(@dp-dust);`。分享蓝图时请确认目标地图也加载了对应的补丁。

### 容易踩的坑（避坑清单）

- **代码有红错时强行切回积木**：如果当前代码存在语法或语义错误，点击切回「积木模式」时编辑器会弹窗拦截，让你选择「留下来修复」或「放弃本次代码修改回到积木」——**不要慌，你的旧积木画布不会被静默覆盖或破坏**。
- **使用中文变量名和颜色标签**：代码视图原生支持中文标识符（如 `let 血量 = 100;`）及其中文前缀智能补全，字符串里的 Mindustry 颜色标签（如 `print("[red]Alert![]")`）也会按字面安全渲染，不会吞字或闪退。
- **注释保存规则**：由于 mlog 仅支持整行独立注释，代码行末尾的同行注释（如 `let x = 1; // 备注`）会触发黄色警告提示不会随保存保留，请将需要保留的注释单独写在一行。
- **Python 风格的缩进**：Python 风格靠 2 空格或 4 空格缩进划定代码块，空代码块记得写 `pass`；**不要**在同一文件里把 Tab 和空格混着敲。
- **撤销 / 重做与查找替换**：支持 `Ctrl + Z` / `Ctrl + Y` 多步撤销重做、`Ctrl + F` 查找、`Ctrl + H`（或点搜索栏右侧编辑图标）展开**替换 / 全部替换**（每次替换均支持一键撤销）、`Tab` 缩进与 `Enter` 自动对齐。
- **Ctrl + 左键内联指南（Guide）**：按住 `Ctrl` 点击任意指令、关键字、数据结构或 `unitpool` / `flaglayout`（含 `squad.bind`、`wf.pack` 等成员方法），右侧即展开对应语言的专属语法速查、示例与避坑提示。

## 进阶：`__raw(...)` 与 `__debug(...)` 无损透传

看到前面示例第 1 行的 `__raw("const LIMIT 10");` 了吗？你可能会问：“为什么有些卡片会包在 `__raw(...)` 里？”

答案很干脆：**原生优先、未知原样透传，绝不悄悄丢数据**。现在 `const`、`array`/`matrix`/`span`、`unitpool`/`flaglayout`、多处理器并发块（`workers`/`shared`/`pforbegin`/`workerbegin`/`offloaddef`/`asynccall`/`await`）以及 `select` 均已在 TS / C++ / Python 三种风格中实现**零 `__raw()` 原生语法往返**；仅未知第三方模组指令会以 `__raw("原始 Sugar 行")` 保留，**Mlog Dev Tools（MDT）** 调试语句以 `__debug("原始调试行")` 透传。

### 编辑器增强与诊断
- **持久化草稿（`TsDraftStore`）**：存在语法错误时可选择「存为草稿并关闭」，按处理器坐标/函数库持久化到 `Core.settings`（最多 32 条 LRU），下次打开自动恢复。
- **括号配对高亮 & 代码块垂直辅助线**：光标位于或紧邻 `()` / `{}` / `[]` 时自动跳过字符串与注释高亮成对括号（交错括号自动拒绝误配）；在 Python 缩进块与 TS/C++ 花括号块绘制当前块高亮 + 外层淡线，颜色预设与自定义 `#RRGGBB` 可在编辑器「更多」菜单切换并持久化。
- **切回积木自动定位光标行**：从代码模式切回积木模式时，通过 `TsSourceMap` 自动将积木画布滚动到当前光标所在代码行对应的积木位置（无论代码是否修改过）。
- **精准递归定位 & Python 互转**：AST 阶段直接标红直接/间接递归调用行（Python 模式附带误缩进提示）；Python 模式完整支持 `goto`、`is`/`is not`、连字符标签/函数名/循环变量。

## 小结与思考

这一节我们把代码视图的切换逻辑、TS / C++ / Python 三种语言风格的对应写法、补全/诊断/mlog 预览三件套以及 `__raw`/`__debug` 无损透传都摸了一遍。笔者建议您挑一个自己以前写过的小型单位控制处理器，切进代码视图分别转成 TS、C++ 和 Python 看一遍，立刻就能建立肌肉记忆。

> **提示**：`forbegin i 0 2 lessThanEq 10` 切到 Python 风格时会直接生成 `for i in range(0, 10 + 1, 2):`（步进 `continue` 不会死循环）；只有递减或无法映射到 `range` 的循环（如 `greaterThan`）才会自动回落为 `while` 并保留步进更新。
>
> **下一节预告**：单台处理器跑 1000 条指令还嫌不够快？下一节我们直接上多核——进入 [多处理器并发与自动并行排序](multithread.md)，让多台处理器帮你一起干活。

> **移动端布局与提示条**：窄屏/竖屏积木模式下，指令数与字节计数位于顶栏右上角，底部操作区整合为两行（第一行纯图标：返回、函数库、撤销、重做；第二行：变量、编辑、添加）。当处理器被原版客户端外部修改过时，提示条以独立布局行显示在编辑区上方，不再悬浮遮挡代码首行。

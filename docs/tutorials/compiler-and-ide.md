# 编译器糖、IDE 工具与兼容共存

光有大杀器还不够，写 Mindustry 逻辑真正决定幸福感的，往往是每天要敲几十遍的小顺手功能：常量不想手写魔数、拼字符串不想拖五张 `print` 卡、重命名变量不想满屏肉眼找、装了 **Mlog Dev Tools（MDT）** 或 **Foo's Client** 又怕互相打架。本节我们一次性把 V6.0.0 新增的**编译器语法糖**、**IDE 效率工具**、**新手速查体系**和**第三方模组共存规则**全部理顺。

> English version: [en/compiler-and-ide.md](en/compiler-and-ide.md)。如果你更关心纯文本写逻辑，推荐先看 [代码视图（TS / C++ / Python）](code-view.md)。

## 1. 三颗立刻能省一半指令的新语法糖

### 编译期常量：`const`

以前为了给阈值起个名字，你可能得写一句 `set MAX_HP 500`——白白占掉一条运行时指令和一个变量槽。现在直接上 `const` 卡片（**编译期常量**，Compile-time Constant）：

```text
const LIMIT 10
const RATIO 0.75
```

`const` 本身**零运行时指令开销**，编译时 `ConstRegistry` 会自动把表达式和条件里的 `LIMIT` 内联替换成字面量 `10`。记住：**不要**试图在后面给 `const` 常量重新赋值，它不是变量。

### 模板格式化输出：`printfmt`

以前想打印 `HP: 80 / 100`，得连拖四张 `print` 卡；现在一张 `printfmt` 搞定：

```text
printfmt "HP: {hp} / {maxHp}"
printflush message1
```

编译器会在编译期把它自动拆成多条原版 `print` 指令，运行时完全零额外解析开销。想输出字面量花括号 `{` 或 `}` 时，用双写 `{{` / `}}` 转义即可。

### 条件三元运算符：`?:`

在 `Expr` 表达式以及 `ifbegin expr` 条件里，现在可以直接写 `cond ? a : b`：

```text
tier = hp > 500 ? 2 : 1
```

它会在底层优先编译成 Mindustry `v160` 原生的 `select` 指令（单条指令搞定分支赋值，比 `jump` 更省预算！）。你可以点开代码视图的「预览 mlog」亲眼看看 `select __ls_cond_5 greaterThan sum 10 1 0` 的生成效果。

## 2. 编辑器 IDE 效率工具与新手速查

写长逻辑时，别再靠肉眼一行行翻卡片了，V6.0.0 给积木模式也装上了准 IDE 能力：

- **Expr 智能补全与预算缓存**（`AutocompleteController` + `InstructionBudget`）：在 `Expr` 输入框打字时自动联想当前程序里声明过的变量、数组、函数和内置 `@` 符号，同时底部指令预算条采用缓存增量刷新，几百行卡片拖动也不卡顿。
- **地图补丁内容**也可以直接写进 Expr。例如 `left = vault1.dp-ore - 2` 读取物品后减 2。给减号两侧留空格，避免与 `dp-ore-2` 这样的物品名混淆。详见[代码视图教程](code-view.md)。
- **程序诊断、大纲与符号重命名**（`ProgramDiagnostics` / `ProgramOutline` / `SymbolRefactor`）：
  - **诊断**：自动揪出未初始化的 `map`/`uset`/`chain`、未定义函数调用、重复声明、越界风险与非法多线程用法。
  - **大纲**：一键列出全部函数定义、数据结构声明与并发块，长程序秒跳定位。
  - **重命名**：修改变量、数组或函数名时自动同步全程序引用，不再怕漏改一处查半天。
- **新手轻提示与迷你积木速查抽屉**（`FirstAddHintBar` + `QuickRefDrawer` + `MiniBlockPreview`）：
  - 第一次添加陌生卡片时顶部会出现轻量提示条，点击即可打开**速查手册**（Quick Reference），里面自带可点击查看字段说明的**迷你积木预览**，在积木模式下还能「一键插入示例」。
  - 如果你已经是老玩家，随时可以在「设置 → 逻辑语法糖」里关掉「新手轻提示」，或者点「打开速查手册」把所有卡片模板当字典翻。
- **不可读处理器代码优雅兜底**（`SugarDecompiler.openableSource`）：打开被外部工具改坏、或包含损坏语法糖注释的处理器时，LogicSugar 不再直接弹窗报错甚至闪退，而是安全回退到可读的编译后代码并给出明确提示，保住你的存档不丢逻辑。

## 3. 与 Mlog Dev Tools（MDT）和 Foo's Client 共存指南

很多高阶逻辑玩家会同时装 **LogicSugar** 和 **Mlog Dev Tools（MDT）**（用来设断点、单步调试、看 `assert` / `log` / `profile`），或者在 **Foo's Client** 下联机。我们把最关键的兼容边界直接挑明：

### 与 Mlog Dev Tools（MDT）共存

| 特性 | LogicSugar V6.0.0 行为 | 玩家需要注意什么 |
| --- | --- | --- |
| **指令数上限** | 即使 MDT 把 `LExecutor.maxInstructions` 放宽到 `5000`，LogicSugar 的保存预算依然**严格钉死在原版 `1000` 条**（`InstructionBudget.vanillaLimit()`） | 确保你保存的蓝图和处理器发给原版/联机队友永远不会因超限被截断 |
| **调试语句透传** | 全部 13 类 MDT 调试语句（`assert`、`log`、`breakpoint`、`profile`、`watch` 等）由 `SugarDebugLines` 负责在积木模式与 TS/C++/Python 代码视图中无损往返 | 在设置里切换「调试构建（Debug Build）」即可一键决定编译产物是保留调试行还是剥离为纯净发布版 |
| **版本与共存弹窗** | 推荐配合 **MDT ≥ 0.12.3** 使用；首次同时检测到两个编辑器时，可在「逻辑编辑器冲突」设置中自由选择优先哪边或每次启动询问 | 不抢占 MDT 的原生调试卡片注册（先到先得） |

### 与 Foo's Client 兼容

V6.0.0 通过 `ClientCompat` 反射探测 Foo's Client 的 `JumpButton` 构造签名与 `JumpCurve` 布局接口，避免跨客户端版本导致的 `NoSuchMethodError` 崩溃。**注意**：如果 Foo's Client 自身启用了激进的逻辑画布 UI 覆写，优先检查设置中的跳转线着色与紧凑卡片开关是否冲突。

## 小结与思考

到这一步，V6.0.0 从“怎么写得快（代码视图 + 语法糖 + 补全）”、到“怎么跑得快（多处理器并发）”、再到“怎么调得稳（IDE 诊断 + 速查抽屉 + MDT 共存）”的整条工具链就全部拼齐了。

> **思考题**：你在开发阶段用了 MDT 的 `assert` 和 `log` 调试一条 960 条指令的复杂逻辑，准备分享蓝图给纯原版服务器之前，应该动哪一个设置项，才能既保留你的调试语句源码、又让最终产出的 `mlog` 瘦身并安全控制在 1000 条以内？
>
> **返回目录**：想继续查具体数据结构（数组、哈希表、堆、位集、链表等），随时回到 [进阶教程总目录](README.md)。

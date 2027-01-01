# 架构总览

改 `src/` 下的任何代码前先读本文。它解释 LogicSugar 的组织方式：Sugar 结构如何编译成 mlog、程序如何在保存后还原、以及为什么跨类加载器访问与反编译安全门是两条硬约束。模块级“改这里要注意什么”见 [mindustry/logic AGENTS](../src/mindustry/logic/AGENTS.md)、[assist/expr AGENTS](../src/logicsugar/assist/expr/AGENTS.md)、[assist/data AGENTS](../src/logicsugar/assist/data/AGENTS.md)；重建细节见[重建规则](reconstruction.md)。

## 双形态：独立运行 / 并入 Neon 聚合

LogicSugar 是独立模组，同时也是 Neon 聚合模组的子模组之一（id `ls`）。两种形态共用同一套代码，由主类上的静态标记切换：

- `logicsugar.LogicSugarMod#bekBundled`：宿主（Neon）注入时置 `true`。
- **独立运行**：`init()` 在 `ClientLoadEvent` 后调用 `LogicSugarSettings.setup(true)`，注册自己的 `@logicsugar.settings` 设置分类（函数模式、Switch 分派策略、调试构建、编辑器冲突、函数库入口、单位 flag 显示/按 flag 着色、框选、紧凑卡片、跳转线着色、使用统计开关、反馈入口）。
- **Neon 聚合态**：宿主调用 `bekBuildSettings(SettingsTable)` 把设置行挂进 Neon 总设置页；模组自建分类被整体跳过（`if(!bekBundled)`），避免重复条目。注意 `bekBuildSettings` 当前聚合的设置行与独立态 `build()` 保持一致（含函数模式、Switch 分派策略 `SwitchStrategySetting`、调试构建、编辑器冲突、函数库入口、单位 flag 显示/按 flag 着色、框选、紧凑卡片、跳转线着色与底部的反馈入口）。**刻意例外**：独立态的 `logicsugar-telemetry-enabled` 开关不在聚合页重复——聚合形态不安装 LogicSugar 自己的 reporter，遥测由 Neon 宿主的 `neon-telemetry-enabled` 开关与 `PostHogUsageReporter` 负责。

除设置入口与下述遥测安装策略外，两种形态的行为完全一致；不存在单独的聚合分支代码。

**每个改动都要过一遍 Neon 兼容性（项目所有者明文要求）**：任何用户能看见、能改的东西，必须在**两种形态下都看得见、都能改**。`bekBuildSettings(SettingsTable)` 就是聚合态用户能碰到的完整清单——`bekBundled` 为 `true` 时 `LogicSugarSettings.setup(...)` 根本不执行，所以只在 `setup()` 里注册的设置对聚合态用户**不存在**：没有设置行、没有报错、也没有任何入口能改它。提 PR / 宣布功能完成前先回答两件事：

- 新增的设置行 / 调色板条目 / 按钮 / 浮层 / 偏好项，是否在 `LogicSugarSettings.setup(...)` 与 `bekBuildSettings(...)` **两处**都有注册行？只注册一处就是同一个改动里的 bug；若某处确实是刻意不提供的，必须在同一次改动里写进本文与 Neon 侧，而不是只在评审口头说明。只挂在 `bekBuildSettings` 的行同样需要这个理由。
- 它的**默认值**对「够不到这个设置的用户」安全吗？破坏性默认值 + 漏注册行是最坏组合：聚合态用户被静默锁死在那个默认档上。
- 不要为了绕开这一点再自建一个 `@logicsugar.settings` 分类；也不要在设置/安装路径之外分支 `bekBundled`——编译产物、持久化与编辑器行为在两种形态下必须一致。
- 改 `bekBundled` / `bekBuildSettings` 的契约（改名、加行、改行语义）时，与 Neon 仓 `tools/submods.json` 的同步断言放在同一个改动里完成。

反例（`editorConflict`，PR #15）：该设置只在 `LogicSugarSettings.setup(...)` 注册，聚合形态下完全不可达，而它的默认档 `takeover` 会摘掉第三方逻辑编辑器 UI —— 聚合态用户既没有入口切走，也不会收到任何提示。修法只是 `bekBuildSettings(...)` 加一行 + Neon 侧同步断言；这条兼容性要求就是为了不再出现这一类问题。

## 入口与生命周期

入口类 `logicsugar.LogicSugarMod`（`mod.json` 的 `main`），初始化流程：

1. **注册语句**：`registerStatements()` 把全部 `SugarStatements` 卡片（含控制流、函数、`Array` / `Matrix` / `Span` / `Const` / `Comment`、多线程 `Workers` / `Shared` / `WorkerBegin` / `ParallelForBegin` / `OffloadDef` / `AsyncCall` / `Await`、以及单位控制 `UnitBind` / `UnitNext` / `UnitForBegin` / `UnitFree` / `UnitPool` / `FlagLayout`，连同数据模块共 54 张模组卡；`ArrayInit` 仅保留解析兼容）加入 `LogicIO.allStatements`；随后注册数据子系统模块（`DataModules.register(new ArrayBulkModule/RecordModule/ContainerModule/BitsetModule/MapModule/SetModule/ListHeapModule/ChainModule())`，同时注册表达式 intrinsic provider），再调用 `SugarStatements.installParsers()` 与 `DataModules.registerParsers()` 向 `LAssembler.customParsers` 注册全部 token 解析器（含 `forend` / `whileend` / `switchend` 三个旧开发版本标记的只读兼容，以及 `record` / `stack` / `queue` / `deque` / `bitset` / `map` / `uset` / `list` / `heap` / `chain` 十张数据声明卡）。整个 `registerStatements()` 由静态 `registered` 守卫，重复 `init()` 不会重复添加卡片或解析器。这是与反编译器、自测共享的唯一注册点。
2. **接管编辑器**：`ClientLoadEvent` 后把 `Vars.ui.logic` 换成 `SugarLogicDialog`（构造函数内使用 `SugarCanvas`）。替换前把旧对话框上除 canvas/buttons 外的子元素（如 MindustryX 的逻辑辅助浮层）按 z 顺序迁移到新对话框。
3. **挂辅助功能**：`BoxSelect.init()`（框选）、`ExprHook.init()`（表达式语句）、`VarDisplayFilter.init()`（隐藏 `__ls_*` 内部变量）、`UnitFlags.init()`（单位 flag 叠加），并注册关闭对话框时清空跳转线着色缓存。调试行解析器不在这里注册，见下面「MDT 调试行直通」。

## 使用统计（本地哈希标识）与反馈（PostHog）

`logicsugar.PostHogReporter` 只做客户端观测，不触碰处理器产物、编辑器状态或联机逻辑；初始化失败被 `LogicSugarMod.init()` 的 `ClientLoadEvent` 回调吞掉，不能影响编辑器与编译。独立形态可通过设置项 `logicsugar-telemetry-enabled`（默认开启）关闭遥测；聚合形态（`bekBundled=true`）不在 `LogicSugarMod.init()` 的 `ClientLoadEvent` 回调里安装该 reporter，由 Neon 宿主的 `PostHogUsageReporter` 与 `neon-telemetry-enabled` 负责。

- **每日活跃**：`logicsugar_daily_active`，属性 `active_date`（设备本地日期 `YYYY-MM-DD`）、`telemetry_version`（当前 `2`）、`game_version`、`mod_version`、`player_id`、`bundled`、`locale`、`platform`（使用事件不含 `player_name`）。玩家进入真实游玩（`Vars.state.isPlaying()` 且非编辑器）即按本地日期记一次并立即尝试上传，不受游玩时长门槛限制；时间戳取当天首次活跃时刻，上传失败重试仍沿用原时间戳。已记录日期与待上传日期分别持久化在 `logicsugar.posthog.reportedActiveDates.v2` / `logicsugar.posthog.pendingActive.v2`（保留最近 16 天），重装/同日重开不会重复记当天活跃。
- **使用时长**：`logicsugar_session_end`（事件名沿用历史命名，实际语义是**周期性使用检查点分片**而非单次会话结束），属性 `usage_minutes`、`active_date`、`telemetry_version:2` 及 `game_version`、`mod_version`、`player_id`、`bundled`、`locale`、`platform`（不含 `player_name`）。事件时间戳取本次检查点/上传时刻的 UTC 当前时间，`active_date` 仍是本地日期分桶键。计时用 `System.nanoTime()` 墙钟差，只在未暂停且非编辑器的游玩状态累计（超过 `maxTickGapNanos` 的卡顿/挂起间隔丢弃），不再使用帧 delta；因此帧率、暂停菜单、编辑器和 MindustryX 倍速都不影响分钟数。秒数按本地日期分桶到 `logicsugar.posthog.pendingUsage.v2`（每 30 秒检查点落盘），仅在 15 分钟活跃检查点（`uploadIntervalSeconds`）、离开游玩/应用暂停/`dispose`/关窗 flush，以及此前上传**确实失败**后满 60 秒（`retryPendingMillis`）时增量上传；持续游玩时新累计的时长本身不会触发每分钟上传。上传成功只扣掉已发送的整分钟秒数、余数保留，分钟数用 `long` 且桶有上限，不再有 `int` 饱和/溢出。
- **触发点与可靠性**：`Trigger.update` 只读墙钟；离开游玩/暂停/flush 时 `rollActiveForExitLocked()` 结算整秒并丢弃不足 1 秒的余数（`activeNanos = 0`），因此非活跃状态只触发一次落盘/离开上传，不会每帧进入分支或 `forceSave()`；失败上传在非活跃状态不轮询，恢复活跃后走同一 60 秒失败重试门（`onAppResume` 也经过该门，与 Neon 一致）。`Core.app.addListener(ApplicationListener)` 的 `pause()` 在移动端做有界同步 flush（约 1 秒），桌面失焦只落盘并异步上传；`DisposeEvent` 与 JVM shutdown hook 在约 1.3 秒总预算内同步等待（单请求 1.2 秒超时）。上传由单个 daemon 线程串行执行，失败会置 `lastUploadFailed` 并释放 in-flight 标记保留待发状态，只有该失败标志为真且距上次尝试满 60 秒才重试（整批成功清零）；下次启动或离开游玩仍会尝试发送；`Vars.headless` 直接跳过。
- **使用统计开关**：`logicsugar-telemetry-enabled` 默认 `true`，在 `onClientLoad`、`onUpdate`、`onAppPause`、`onAppResume`、`flushSync`、`scheduleAsyncUpload` 以及上传任务 `UploadTask.run` 发送每个请求前动态检查。启动时关闭则不创建上传线程、不注册 `Trigger.update`/应用监听器/shutdown hook，也不发起任何上传；**若启动时已关闭，本次会话中重新开启不会安装监听器，需重启游戏后生效**（设置描述已注明）。运行中关闭后，主线程不再累计/落盘/调度，已提交批次也会在发送下一个请求前中止并释放剩余 in-flight 标记。用户主动提交的 `logicsugar_feedback` 不受该开关影响。独立形态设置页在 `LogicSugarSettings.build` 注册 `addTelemetryPref` 复选框；聚合形态刻意不注册（见「双形态」说明，由 Neon 的 `neon-telemetry-enabled` 控制）。
- **bundled 策略**：聚合形态不安装 LogicSugar 的 `PostHogReporter`（`LogicSugarMod.init()` 的 `ClientLoadEvent` 回调在 `bekBundled` 时直接返回，`PostHogReporter.onClientLoad` 也做同样的防御性跳过），遥测由 Neon 宿主的 `PostHogUsageReporter`（`mod_daily_active` / `mod_session_end`）负责；独立形态才会上报 `logicsugar_daily_active` / `logicsugar_session_end`。聚合形态仍可发送用户主动提交的 `logicsugar_feedback`，其 `mod_version` 取宿主发布号、`bundled=true`。
- **distinct_id**：优先 `Vars.player.uuid()`，其次 `Vars.platform.getUUID()`，两者都不可用（单机 `[LOCAL]`）时生成一个 `ls-<UUID>`。原始标识只在本地参与 `sha256:<hex>` 哈希，上传的 `distinct_id` / `player_id` 永远是哈希值；结果缓存到 `logicsugar.posthog.playerId`，旧版本缓存的原始 UUID 会在首次读取时被改写为哈希（`hashId()` 幂等，已带 `sha256:` 前缀的值不再重复哈希）。这样离线单机用户不会被合并成同一个 `unknown` 人，遥测也不再持有原始 UUID。
- **mod_version**：独立形态读 LogicSugar 自己的 `LoadedMod.meta.version`；聚合形态（`bekBundled`）下的用户反馈读同一 class loader 下宿主 `LoadedMod.meta.version`，因此 Neon 发布号（如 `180003`）会作为宿主版本上报，现有仪表盘的 N/B 拆解规则正好处理它（聚合形态的使用事件由宿主 reporter 上报）。
- **国家**：模组不上报国家；PostHog 从请求 IP 自动补 `$geoip_country_name`（项目未开启 IP 匿名化）。
- **反馈**：设置页最底部的 `FeedbackButtonSetting`（`LogicSugarSettings.build` 与 `LogicSugarMod.bekBuildSettings` 两处都注册）打开 `FeedbackDialog`，把自由文本作为特殊事件 `logicsugar_feedback` 的 `message` 属性发送；同时附带版本、玩家名（仅反馈事件包含 `player_name`）、`bundled`、`locale`、`platform`。HTTP 在 daemon 线程执行，失败时保留对话框内容并提示重试。反馈与用量都不读取存档或处理器程序。
- **实现位置**：事件 JSON 由 `sessionPayload` / `dailyActivePayload` / `feedbackPayload` 纯函数拼装，待发状态由 `encodePendingUsage` / `decodePendingUsage` / `encodePendingActive` / `decodePendingActive` / `decodeReportedDates` 纯函数读写（自测 `postHogTest` 钉住事件名、属性名、JSON 转义、墙钟计时、待发状态往返与单位换算），HTTP 使用与 Neon 相同的 `https://us.i.posthog.com/i/v0/e/` 和项目 token。

## 编译器：Sugar → mlog

`mindustry.logic.SugarCompiler` 是唯一编译入口（`compile(...)` 重载链）。核心不变式：**保存到处理器的永远是原版可解析的 mlog**。

- 结构语句（`ifbegin` / `forbegin` / … / `blockend`）被 lowering 成 `jump` / `op` / 标签注释组合；`SugarStatement.build()` 返回 `NoopI`，结构语句本身不产生指令。
- 函数由 `SugarFunctions.analyze` + `lower` 处理：本地函数（处理器内定义）与库函数走同一条管线。`FuncMode.normal` 生成共享 `@counter` 子程序（函数体 hoist 到程序尾部）；`FuncMode.inline` 按调用点展开副本，编译器临时名带 `__ls_i_<callId>_` 前缀。函数体里的表达式调用（`return f(x)`、条件表达式、嵌套实参、数据调用实参）与普通 `funccall` 走同一套调用边收集：库函数在 `buildLibrary` 对用户库校验一次，`analyze` 再对合并了注入 `__ls_builtin_*` 的库解析一次，因此普通函数与 intrinsic 背后的内置函数都会进入可达集合并被 normal 模式 hoist。
- `SwitchStrategy` 决定 `switch` 的下降形态：`auto` 在整数 case、值域跨度 ≤255 时按实际可执行指令成本在比较链与 `@counter` 跳转表之间二选一；`chainOnly` 恒用比较链（与 2.3.1 之前输出逐字节一致）。带守卫的跳转表在派发前先把下标收到与 `jump equal` 相同的 1e-6 容差里：离某个整数 case 不超过这个容差才进该槽，否则进 `default`，因此 `auto` 与 `chainOnly` 选中同一分支。裸表不收口。lowering 之后还有无条件跳转链穿线（`threadAlwaysJumpTargets`，带环检测）。**例外是裸表**：`switchbegin … raw`（恢复出来的手写跳转表）无视策略恒发跳转表，因为它是程序属性而非本机偏好。**`default:`** 卡片是"没有 case 命中"的目标：比较链里是末尾跳转的目标，跳转表里是所有空槽行（带守卫形态下还有两条边界守卫）的目标；每个 switch 至多一张，validation 与标红共用 `SugarFunctions.defaultViolations`。
- **持久化载体（carrier）**：Sugar 源码以 `set __ls_sugar "<base64>"` 载体行存回程序末尾，程序用到的库函数子集以 `set __ls_lib "<base64>"` 一并嵌入（跨机器可重编译）。载体是真实 `set` 语句，能挺过原版 parse/save 往返；单条载体不超过 60000 字符（LParser 字符串 token 上限 65535 UTF 字节以下）。**载体分片**：编码后超限的载荷自动切分为连续编号的多条语句 `set __ls_sugar_1/2/…`（`__ls_lib_N` 同理），每片 ≤60000 字符，restore 侧按"从末尾锚定、向前连续递减到 1"重拼后一次 decode（避免劈开 UTF-8 序列）；≤ 阈值时保持单条形状字节不变。分片行计入指令预算；连同分片超过 1000 条上限时**拒绝保存**（抛出 `IllegalArgumentException`，编辑器保留草稿、处理器保留上一份有效程序），不再像旧实现那样丢弃超限载体静默降级——保存成功即保证源码/库载体可恢复。lowering 结束后、拼接 marker 与载体前还会执行符号标签断言：每个 `jump` 目标必须存在对应标签，函数 `entry/exit` 成对、inline 的 `ret/exit` 成对（动态 `set @counter <ret 变量>` 由运行期嵌套调用测试覆盖）。v2.0.0 旧程序回退到注释标记块 `# @logic-sugar-v1 begin` / `# @logic-sugar-line ` / `# @logic-sugar-v1 end`。
- 编译器保留前缀 `__ls_` 是用户不可用的命名空间；表达式临时变量用 `_0, _1, …` 栈式编号。
- **载体不执行（entry skip）**：编译产物在 main 末尾统一多一条 `set @counter 0`（`SugarCompiler.entrySkipLine`，配 `hasEntrySkip()` / `withEntrySkip()` / `withoutEntrySkip()`），让紧随其后的几 KB 载体 `set __ls_sugar` 永不执行——否则 MDTX 逻辑面板的值列会把载体当成一条运行中的赋值显示出来。等价性依据：`runOnce()` 在 `@counter` 越界时本就「置 0 执行指令 0」，跳过条不改变任何语义。**这条 skip 是被存储的糖源码的一部分**（随 `# @logic-sugar-line` 一起进载体，编译期不额外 append），因此旧版本重编译这段文本能原样复现，`verifyRestore` 仍然通过；代价是旧版编辑器多显示一行 `set @counter 0`（显示层，不影响数据与再保存），以及**有效指令上限变成 `maxInstructions - 1`**（skip 与载体一起计入末尾的上限检查，顶格程序会抛 `IllegalArgumentException`）。反编译侧 `isEntrySkip` 带位置约束：跳过至多一条 hoist `jump` 之后必须只剩载体行——既不能简化成「必须是最后一条」，也不能要求「其后一定有载体」（`stripGenerated()` 会剥掉载体的程序里它照样在）。设计取舍与跨版本双向实测结论记在 `entrySkipLine` 的 javadoc。**解析上限（源文本超窗口）与现状**：skip 是「拼到糖源码末尾再交给 `LAssembler.read` 解析」，而原版 `LParser` 只解析前 `LExecutor.maxInstructions`(1000) 条语句、其余**静默丢弃**（上限按**语句数**计，注释与空行免费——实测 1000 行注释 + 3 条语句仍解析出 3 条）。糖源码的语句数可以在指令数 ≤1000 的前提下突破 1000（例如 500 个空 `if` 块 = 1000 条语句、只编译出 500 条指令）。窗口一旦关闭就有两种丢失，`compile` 都在 `containsSugar` 早返回**之前**拦住并抛 `IllegalArgumentException`（消息说明是解析上限）：① 头部带糖却没有 skip 落地 —— 载体重新每周期执行，正是 skip 要防的那个 bug；② 头部无糖而整份源码在提升上限下含糖 —— 糖整体落在窗口之后，原实现会把糖文本当成「产物」原样存下，存进处理器的代码原版解析器根本读不了。判 ② 要拿提升到 `libraryInstructionLimit` 的上限重解析整份源码（丢尾巴的正是同一个窗口，不重解析看不见）。**纯 vanilla 的长程序不拦**：那是原版解析器自己的截断，且没有载体需要保活。

## 表达式子系统

`logicsugar.assist.expr` 包（部分思路致谢 mindcode 项目）：

- `ExprCompiler`：表达式字符串 ↔ `op` 语句链的双向转换。临时变量统一 `_0, _1, …`、一次写一次读形成线性链，是逆向重建的前提。
- `ExprStatement`：表达式语句卡片，折叠态显示 `dest = expr`，`write()` 输出 `op` 链文本（保证保存结果仍是标准 mlog），编译错误当场标红。**单行表达式的自描述标记**：`x = 0` / `x = a` / `x = a + b` / `x = cos(a)` 各自只编译出一条指令，在保存文本里与普通 `set`/`op` 积木逐字相同，而 `foldAll` 的单行链一律不折（`ExprHook.foldableChain` 要求 ≥2 行，`read`/`write` 也一样）——不给证据的话，单行表达式卡保存一次、撤销一次就会退化成普通积木。`write()` 因此在展开行之后追加一行注释 `# @ls-expr-card <dest> "<expr>"`（`ExprStatement.cardMarkerPrefix`，表达式按 `escapeQuoted` 转义）；注释被原版 `LParser` 直接忽略，**可执行流、语句条数与 jump 下标都不受影响**，标记随载体（与 `# @logic-sugar-line` 注释块）一起保存，加载时由 `ExprTextImport` 把紧邻它上面的那一行按其记录的 dest/expr 还原成卡片。多行卡片靠 `foldAll` 的 ≥2 门槛折回，不写标记；**单行卡一律写标记**，数组 `read`/`write` 卡（`x = buf[3]`、`buf[i] = 5`）也一样——数组声明只说明这些 cell 归数组所有，不能说明哪一行是下标访问，而声明卡的默认区间 `cell1 0 8` 与原版读写积木的默认目标 `cell1`/地址 `0` 本来就重合（靠声明表猜会把用户手拖的原版积木改写成下标卡，2026-10 报告）。≤5.7.1 存档里的单行下标卡没有标记，重开会显示成原版读写积木：产物逐字节不变，重新拖一张 Expr 卡即可（不做迁移猜折叠）。标记一对一替换也保证了语句条数不变。
- `ExprHook`：把 `ExprStatement` 注入语句列表；`SugarCanvas.load()` 走 `foldAll()` 把展开文本折回卡片，`save()` 走 **纯文本读取** `unfoldedText()`（在文本层展开多行卡并把 jump/begin 记的画布语句下标换算到文本下标，一个积木元素都不动——`save()` 被周期性调用：指令预算横幅每 24 帧、共存档第三方编辑器每帧，unfold/fold 会重建 `StatementElem` 让正在编辑的表达式输入框失焦，折回失败还会把卡片永久退化成裸 op）；折叠/展开全程固定在同一份画布数组注册表上（`ArrayRegistry.enter/restore`），`foldAll` 额外把注册表命中的原版 `read`/`write` 行作为链节点参与折叠（`rebuildAssignment` 折回 `buf[i] = x` 赋值卡）。**展开必须无损**：`unfoldAll` 只在链里每一行都有对应原版卡片时才移除表达式卡（`hasUnmappableLine`），并且**单行卡一律不展开**（`keepsCard`）——单行链在保存文本里本来就只占一条语句，展开没有结构收益，却会因为折叠门槛（单行链不折）而无法折回；跳过展开后 `write()` 输出的文本与展开逐字相同（`exprCardTest` 钉住这一等价），因此产物与所有下标都不变。

  **积木 → 代码视图走卡片形态文本**：`SugarCanvas.saveSourceText()` → `ExprHook.sourceText()` 按画布语句 1:1 写出源码形态，多行/单行 `ExprStatement` 通常保留为一行 `dest = expr`（`ExprStatement.writeSource`），不展开成 op 链；`SugarLogicDialog.switchToCodeMode()` 与语言切换（未修改时）用它喂 `SugarToTs`，而处理器产物/载体仍走 `save()` 的展开文本。`sourceText` 与 `unfoldedText` 一样进入声明上下文（宽松 `ArrayRegistry`/`ConstRegistry` + `DataModules.declaredKinds/collectAll`，finally 恢复）；依赖声明上下文的表达式卡（数组/矩阵/span 名、`const` 名、record/容器等结构变量）不写成内联源码，退回 `write()` 编译成正确的物理 `read`/`write` 行——代码视图脱糖没有这些声明上下文，否则 `x = buf[3]` 再切回积木会把 memory 错写成别名 `buf`。这样在代码视图写 `enable = (flags & bit) != 0`、切到积木再切回代码时，不会退化成 `_tmp0 = flags & bit; enable = _tmp0 != 0`；条件卡的 `expr` 模式与 `return "<expr>"` 也原样保留。`TsToSugar` 对需要多条指令的赋值额外在链尾写 `# @ls-expr-card-chain` 标记：`SugarCanvas.load()` 先经 `ExprTextImport.plan` 收集 `Hint`，`foldAll` 在链逐行与重编译结果一致后折回带**原始源码表达式**的 `ExprStatement`（`applyHints` 倒序处理并拒绝重叠/错配提示；布尔 `||`、复杂三元等以 `select` 结尾的链也能折回，且 `foldPlan` 对含 select 的链强制逐行重编译比对）；单行赋值仍走 `# @ls-expr-card` 哨兵路径。`foldPlan` 的 `rebuild` 同样能重建多行 `select` 链（单条原版 select 仍不折），因此无链标记的保存产物重开也会退回等价 `||`/三元表达式卡。`SugarLogicDialog.cycleCodeLanguage()` 在代码已修改时先把 `res.sugarCode` 经 `canvas.load()` 折回卡片，再把 `saveSourceText()` 喂 `SugarToTs`，避免脏代码切换语言时把链直接渲染成 `_tmpN`。`TsToSugar` 对 `if` 条件、`return` 表达式先尝试直接用 `ExprCompiler` 编译（`compilesAsExpr`，函数检查器只接受本地 `funcdef` 与表达式/数据 intrinsic，排除 `read`/`getlink`/`sensor` 等 flat 命令），能编译就以 `expr` 模式/表达式返回，不再为了包一层传感器/调用而 hoist 出 `_t0` 临时变量；表达式语言无法表达的 Java 风格方法（如 `u.within(...)`、`items.get(...)`）与 flat 命令才回退到临时变量/原生命令。`@__` 编译期常量在赋值脱糖时跳过 raw set/op 快速路径，交给 `ExprCompiler` 折叠并保留卡片 marker 的源码表达式。`TsExprBridge.fromSugarExpr` 用 `ExprCompiler.formatCodeExpression` 按 TS/C/Python 优先级重排并补括号（Sugar 里 `&`/`xor` 比比较运算绑定更紧，直接文本替换会把 `(flags & bit) != 0` 写成语义不同的 `flags&bit!=0`；`%` 输出 `%`、`idiv`/`emod` 输出 `Math.floor`/`Math.emod`、幂保持一元底数与结合性括号、保留 `@__`/const 标识符、数字用非科学计数法）。带连字符的变量接收者由 `ExprCompiler` 反引号语法原生支持，不再把整个成员表达式 hoist：只有 content sensor，或接收者自身需要 hoist 的已识别 sensor/alias 成员才落到临时变量；未识别成员（如输入中的 `rec-block.max`）直接回落 `ExprCompiler` 报未知成员错误，不产生悬空临时量。`hoistForExprCompiler` 带按 AST 节点身份的防重入守卫，避免部分输入在 hoist 与 `emitAssignToVar` 之间无限递归。回归见 `tsEditorTest.testIssue44ExpressionPreservation`、`tsEditorTest.testPartialHyphenMemberNoStackOverflow`、`exprTextImportTest.chainMarkerHints` 与 `canvasSourceTest` 的源码钉子。

  **折叠的可测决定层与数据模块反向层（2026-10 复核：Expr 里的 getter 重建不出来）**：`foldAll` 的判定被拆成可无头运行的三段——`ExprHook.isChainLine`（一行能不能入链）、`ExprHook.collectChain`（从某条语句开始收集链）、`ExprHook.foldPlan`（链外读取检查 + 折回重建 + `verifyArrayFold` 重编译安全门）。画布版只剩元素增删与画布专有的 jump 目标检查，`containerTest` / `spanTest` 用 `ExprFoldHarness` 跑同一份判定。之所以要拆：多行表达式卡的保存文本就是展开后的原版指令（不带自描述标记），重开时唯一还原途径是折叠，而只把展开文本交给 `rebuild` 的测试看不见链在哪里断，容器 getter 与 span 变量下标因此长期折不回来而测试照绿。数据模块把「展开的一段行 → 源代码节点」注册进 `ExprIntrinsics.Provider.foldAt`（配 `declaresMemory` 决定落在结构内存块上的 `read` 是否入链），`ExprCompiler.resolveArrayFolds` 在数组/矩阵/span 视角都解释不了之后调用它：被认领窗口里末行之前的行记为已消费，末行换成节点。`ExprHook.hasExternalReads` 扫的是**表达式卡的源码**（`expr` / `dest`）而不是它的展开文本——卡片展开行里的 `_0/_1…` 是卡片自己的 scratch，按文本扫会让先折回的那张卡把后面所有同名临时的链判成链外读取，第二张卡永远折不回来。
- `ExprTextImport`：文本导入层的表达式语句识别。原版 `LParser` 只按 `tokens[0]` 查表（`LogicIO.read` + `LAssembler.customParsers`），`x = buf[3]` 这类行没有任何解析器认领，会被静默换成 `InvalidStatement`（`noop`）。`SugarCanvas.load()` 先把它一对一换成哨兵 `set __ls_import_N 0`（语句条数不变，标签/jump 下标不受影响），加载完成后把哨兵原位换成 `ExprStatement` 卡，之后完全走 `unfoldAll`/`foldAll` 既有路径——产物与手拖 Expr 卡一致，仍是纯原版 mlog，联机兼容性不变。首 token 已被原版/custom parser 认领的行、含顶层 `;`、字符串内文本、`==` 等比较一律不动。`@` 开头的目标只认唯一可写的内建变量 `@counter`（`@counter = 0`、`@counter = @counter + 1`；`@unit = 5` 这类写不进去的语句继续留给原版解析器），剪贴板的内联形态（`canWriteInline`）仍拒 `@` 目标——载荷可能被旧版读到，那边的文本导入不认它，会落成无效卡。回归见 `exprTextImportTest`（`logicsugar.assist.expr.ExprTextImportSelfTest`）。标记认领时刻意不看当前画布，而是用文本自带的声明上下文（`textDeclarations` → `ArrayRegistry.lenientRegistry`，来源是正文声明语句与注释标记块里的源文本）：重开/推断时画布还是上一份程序（声明卡在产物里又只以注释形态存在），没有上下文时 `buf[3]` 会编译成 `read x buf 3`、与恢复出的 `read x cell1 3` 对不上，数组卡静默退化成原版 read 积木。同一次扫描还负责 `ExprStatement.cardMarkerPrefix` 自描述标记（见上）：标记认领紧邻它上面的那一行，把它换成哨兵并按标记里的 dest/expr 还原成卡片；没有标记的普通 `set`/`op` 文本一律不受影响。回归见 `exprCardTest`（`logicsugar.assist.expr.ExprCardSelfTest`）。

  **标记在重写文本的路径上必须活下来（2026-10 报告：单行卡重开后退化成普通积木）**：单行卡的展开行与普通积木逐字相同，标记是唯一证据，而两处重写都按语句重新序列化文本。① `SugarCompiler.rewriteStaleBlockDests`（载体里 destIndex 过期时）改为**原位**重写（`writeStatementsKeepingComments`），注释/标签/空行不再被丢掉；② 反编译器推断（`SugarDecompiler.infer`）通过 `ExprTextImport.attachCardMarkers` 把标记放回去——只在被恢复的文本里确实存在该标记所展开成的那一条语句（`ExprCompiler.compile` 单行结果，逐字比较、宽松函数名校验）时才认领，每条语句至多一次；过期标记匹配不到任何语句、直接丢弃，绝不会把一条语句改写成它从来不是的卡。插入的都是注释行，重编译门直接忽略，因此放在验证之后也成立。存档产物里标记只以注释标记块的嵌套形态存在（`# @logic-sugar-line # @ls-expr-card …`），而 `plan` 只认紧跟在语句下面的独立标记行，所以 `SugarCanvas.load` 先做一次提升（`attachCardMarkers(asm, asm)`，幂等：已经有标记的语句不再补）；格式序列化只有 `ExprTextImport.cardMarker` 一处，`ExprStatement.write` 与恢复路径共用。回归：`exprCardTest` 的 `markerSurvivesTextRewrites`（重写/提升/幂等/过期标记拒绝）、`decompileTest` 的 `expressionCardMarkersSurviveRecovery`、`reconstructionMatrixTest` 的 `decl.exprcard.staleDest` fixture。
- `ArrayRegistry`：`array` 声明卡的编译期注册表（程序级，静态上下文 enter/restore 传递）。数组是纯 sugar 抽象——卡片 lower 时剥离，下标 `buf[i]` 按声明区间（内存块 + [base, base+size)）换算物理地址发射原版 `read`/`write`；严格口径（编译路径）拒绝重名/同内存块重叠/非法字面量，宽松口径（编辑器路径）供折叠、标红与文本还原使用（`lenientRegistry(Seq<LStatement>)` 是画布与文本两条路径共用的建表入口）。v0 仅支持整数字面量的 base/size；纯原版 mlog 无声明卡时不做数组推断，`read`/`write` 原样保留。
- `ShortCircuitCompiler`：把 `&&` / `||` 谓词下降为条件 `jump`，按控制流顺序发射（不产生先行求值的布尔临时变量）；不依赖任何 Mindustry 类，便于在编译期与反编译恢复两侧复用。`whilebegin exprsc …` 等带 `c` 后缀的解析变体对应"折叠式表达式条件"（collapsed）。
- `SugarConstants` + `UnitIntrinsics`：表达式/条件字段的编译期常量与单位分类 getter。`SugarConstants` 把 `@__...` 名字（大小写不敏感）在 `ExprCompiler` 里替换成数字字面量；`UnitIntrinsics` 提供 `unit_family` / `unit_tier` / `unit_planet`，按原版 v160 `logicids.dat` 的 logic id 展开成普通 `sensor`/`op` 链，产物仍是纯原版 mlog。两者都只存在于编译器：常量不占运行时变量，分类表冻结（扩范围会改变已保存条件/载体源的重编译指令流并让 `verifyRestore` 失败，语义变更应新增名字/版本）；只支持 Expr 卡、`expr` 表达式条件与函数 `return <expr>`；简单条件字段、`case` 值与裸 `jump` 操作数由 `rejectUnresolved` 拒绝，`exprsc` 短路条件在 `ShortCircuitCompiler` 解析阶段就拒绝函数调用（避免变成运行时 null 变量或惰性 token）。
- `RecoveryPredicate`：无依赖的谓词树模型（`EAGER` / `SHORT_CIRCUIT` / `UNKNOWN` 求值方式、loss/score 度量），供恢复代码在触碰游戏 API 之前构建与打分候选。

## 数据子系统（数组批量运算 / 矩阵 / 记录 / 容器 / 位集 / 哈希表 / 集合 / 列表 / 堆 / 链表）

> 玩家向教程（每种结构的声明、函数、转译、复杂度、使用须知）：[高级数据类型教程](tutorials/README.md)。

数据子系统把「内存块上的结构化数据」做成纯编译期抽象：声明卡只是元数据，lower 阶段整体跳过、不产指令；所有运算降级为原版 `read` / `write` / `op` / `funccall` / `jump`，产物仍是原版可解析的 mlog，联机（含自建服）与单机行为一致。

### 框架：ExprIntrinsics + DataModules + 注入函数

- **`ExprIntrinsics`**（`logicsugar.assist.expr`）：表达式函数名 → 原版指令链的展开点。Provider 实现必须放在 `expr` 包（`Node` / `Line` 是 `ExprCompiler` 的包私有类型）。`ExprCompiler` 的 `compileNode(Call)` / `compileNode(Member)` / 成员赋值路径先查 provider，未命中退回普通 `funccall` / sensor 路径。用户 `funcdef` / 库函数同名时优先（`enterUserFunctions` 遮蔽 intrinsic），数组最值用 `array_min` / `array_max`，旧短名 `min` / `max` 仍按实参个数分派（1 参 = 数组运算，2 参 = 原版内置），名字匹配大小写不敏感。
- **`DataModule` / `DataModules`**（`logicsugar.assist.data`）：每个数据结构一个模块（`id()` 去重）。`LogicSugarMod.registerStatements()` 注册全部模块（同时把 `intrinsics()` 注册进 `ExprIntrinsics`）并调用 `DataModules.registerParsers()` 安装声明卡解析器与调色板卡片；`SugarCompiler.compile` 在 `analyze` 之后、`lower` 之前 `DataModules.collectAll(...)` 建立程序级注册表，`finally` 里 `restore()` 清理——配对标记在 `collectAll` 之前置位，任一模块 `collect` 抛异常也会恢复，不把注册表泄漏给下一次编译或编辑器渲染。`markInvalid` 供编辑期标红，`builtinSugar()` 提供注入函数源文本。
- 数据 intrinsic 还通过 `DataModule.PaletteCall` 提供 palette metadata。`DataModules` 统一注册 `datacall <operation> <destination> "<arguments>"`，每个 intrinsic 都可编辑、可持久化；lower 阶段把卡的调用转回既有 `ExprIntrinsics` 链，最终只输出原版 mlog。**一张卡一个结构**：选板从 68 张运算卡收敛为 10 张（同族的卡挨着），卡内按钮切换该结构的运算，切换时把实参重设成该运算的默认形状。**参数元数据不另建表**——`PaletteCall.arguments` 的默认实参串逐位就是参数名，`splitArgs` 做括号感知拆分，UI 与编译路径共用同一套拆分规则；尾部空槽丢弃、中间空槽保留（`array_swap(buf, , j)` 与 `array_swap(buf, j)` 语义不同，宁可如实报参数错误），实参数多于参数量或运算名未知则退回单框。`argumentSlots()` 把判定逻辑外提（`build()` 需要 GL，无头测不了）。`PaletteCall` 同时记录源代码形参默认值和 `returnsValue`：有返回值的卡默认显示 `result = op(args)`，结果写入左侧可编辑变量；无返回值的卡只显示 `op(args)`，lower 时把实现内部的兼容哨兵丢入每个调用专用的 `__ls_*datacall_discard` 变量。当前无返回值的操作是数组原地变换 `array_fill/array_copy/array_sort/array_sort_desc/array_reverse/array_swap`，以及各容器的 `stack_clear/queue_clear/deque_clear/map_clear/set_clear`；其余操作的返回值/失败哨兵均保留并在卡片提示中说明。卡内运算按钮的悬停键是 `logicsugar.hint.datacall.operation`，每组一张卡对应一个 `lst.datacall.group.<族>` 说明；实参输入框的灰色占位取 `logicsugar.datacall.arg.<参数名>`（全部运算共用的 19 个词）。按模块/结构族分别进入 Stack/Queue/Deque/Array Algorithms/Bitset/Hash Map/Set/List/Heap/Linked List Operations 分类，避免把模块细节硬编码在编译器中；这些分组标签与**选板栏**是两件事，见「调色板分类」。
- **注入函数**：模块把循环型 / 写内存型操作写成 `funcdef __ls_builtin_*`，由 `SugarCompiler` 经 `SugarFunctions.withBuiltins` 并入本次编译的 `LibraryIndex`。normal 模式全程序共享一份子程序，未使用不进产物；`extractLibrarySource` 只处理用户库文本，内置函数不会进入 `__ls_lib` 载体、也不会出现在用户函数库。inline 模式按调用点展开函数体。
- **内置函数体版本与旧存档断代（重要）**：注入函数体是**编译期烘焙进产物**的普通 mlog，会随处理器一起保存。`SugarCompiler.verifyRestore` 用 `matchesStoredStream` 把载体里的 sugar 重新编译后与存档指令流**逐条比对**（`executableStream` 剥掉 carrier 后经 `read → write` 归一化，其中包含 hoist 的函数体），任何一行不同都会判失败。因此**改动任一 `__ls_builtin_*` 的函数体，都会让旧版本保存过、且用过该内置的处理器重开时落到 vanilla 视图**：`SugarLogicDialog` 回退到 `SugarDecompiler` 推断，而 `array` / `sortasc` 这类只活在载体里的卡片不会被凭空恢复（既不能进载体、也不能被推断 → 按规则显示原版）。已确认的断代：`sortasc` / `sortdesc` 由插入排序改为希尔排序（`ArrayBulkIntrinsics.sort()`，函数体 27 → 33 条指令）；`indexof` 为「命中即停」新增一条跳出循环的 `jump`；`copy` 修正读/写基址交叉（`ArrayBulkIntrinsics.copy()` / `indexof()`，见 `dataRuntimeTest` 的对应用例）。这类改动属于产品决策级的兼容性变更：要么接受断代并在教程与发布说明写明，要么给内置函数体做版本化、让 `verifyRestore` 额外尝试旧 body（框架级改动，成本高于改算法本身）。

### 语法与降级

| 结构 | 声明卡（token 定长，空槽 `~`） | 表达式用法 | 降级目标 |
| --- | --- | --- | --- |
| 数组 | `array <name> <memory> <base> <size>` | `buf[i]`、`len(buf)` | `read` / `write`；`len` 折叠为 `size` |
| 数组填充 | 复用 `array` | `array_fill(buf, value)`（独立积木） | 类似 C++ `fill`：把声明区间整体写成同一值，降级到 `__ls_builtin_arrfill` |
| 旧数组初始化（兼容） | `arrayinit <name> <v0>…<v7>` | 不再出现在新增面板 | 旧 carrier 仍可解析、显示和原样降级，token 数不变 |
| 矩阵 | `matrix <name> <memory> <base> <rows> <cols>` | `m[i][j]` 读 / 写 | 地址 = `base + i*cols + j`；字面量编译期折叠，越界报错 |
| 批量数组运算 | 复用 `array` / `matrix` | `array_sum` `array_avg` `array_min` `array_max` `array_count` `array_find` `array_fill` `array_copy` `array_sort` `array_sort_desc` `array_reverse` `array_replace` `array_swap` `array_lower_bound` | 注入函数 `__ls_builtin_arr*` |
| 记录 | `record <name> <f1>…<f8>` | `p.f1` 读 / `p.f1 = expr` 写 | 普通变量 `<name>_<field>` |
| 栈 | `stack <name> <memory> <base> <size>` | `stack_push` `stack_pop` `stack_top` `stack_size` `stack_clear` | `read` / `write` + `__ls_stk_<name>_top` |
| 队列 | `queue <name> <memory> <base> <size>` | `queue_push` `queue_pop` `queue_front` `queue_size` `queue_clear` | `read` / `write` + `__ls_que_<name>_head/_tail/_count` |
| 双端队列 | `deque <name> <memory> <base> <size>` | `deque_push_front` `deque_push_back` `deque_pop_front` `deque_pop_back` `deque_front` `deque_back` `deque_size` `deque_clear` | 与队列同一环形缓冲；前端 push 走 `__ls_builtin_deqpushf`，后端 push 复用队列 builtin；状态 `__ls_deq_<name>_head/_tail/_count` |
| 位集 | `bitset <name> <memory> <base> <words>` | `bitset_set` `bitset_reset` `bitset_test` `bitset_count` | 每 word 64 位，`and` / `or` / `shl` / `shr` + `read` / `write` |
| 哈希表 | `map <name> <memory> <base> <capacity>` | `map_set` `map_get` `map_contains` `map_erase` `map_size` `map_clear` | 开放寻址；键区 `[base, base+capacity)`、值区 `[base+capacity, base+2*capacity)`；`hash = abs(key) % capacity`，线性探测 |
| 集合 | `uset <name> <memory> <base> <capacity>` | `set_add` `set_contains` `set_remove` `set_size` `set_clear` | 只占用键区 `[base, base+capacity)`，探测与哈希表相同；token 不能是 `set`（原版 opcode） |
| 列表 | `list <name> <memory> <base> <size>` | `vector_push_back` `vector_at` `vector_set` `vector_insert` `vector_erase` `vector_find` `vector_size` | `read` / `write` + `__ls_lst_<name>_count` |
| 堆（小顶） | `heap <name> <memory> <base> <size>` | `heap_push` `heap_pop` `heap_size` | `read` / `write` + `__ls_hep_<name>_count` |
| 链表 | `chain <name> <memory> <base> <size>` | `chain_init` `chain_clear` `chain_alloc` `chain_free` `chain_get` `chain_set` `chain_next` `chain_link` `chain_set_head` `chain_head` `chain_len` | 节点 i 的值槽 `base+2*i`、next 槽 `base+2*i+1`（`next = -1` 为链尾）；`read` / `write` + `__ls_chn_<name>_head/_free` |
| span | 卡片上写成 `mem = cell1 + cell3 + cell2`；存档是 `span <name> "<expr>"` | 把这个名字当作一块内存来 `read`/`write`，或用于 `array`/`matrix` 下标访问 | 见上一节「多格 span」。`record` 不包含；所有非 `spanread`/`spanwrite` 的 `__ls_builtin_*` 调用均会拒绝 span |

- **getter 语法糖（只读）**：已声明结构在 Expr 模式下可用下标/方法写法替代 getter intrinsic——`list` 的 `l[i]` / `l.get(i)`，`list`/`heap` 的 `.size()`/`.length()`/`.count()`，`stack` 的 `.top()`/`.peek()`，`queue` 的 `.front()`/`.peek()`，`deque` 的 `.front()`/`.back()`，`bitset` 的 `b[i]`/`.test(i)`/`.get(i)`，`chain` 的 `c[i]`/`.get(i)`/`.head()`。实现走 `ExprIntrinsics.Provider` 的 `kindOf` / `methodIntrinsic` / `indexIntrinsic` 扩展点，由 `compileNode(Method)` / `compileNode(Index)` 分派；语义与对应 intrinsic 完全一致，已声明数组优先于同名结构的 `[i]`。映射覆盖只读 getter，既包括无注入函数的 `vector_at` / `stack_top` / `bitset_test` / `chain_get` / `chain_head` / `*size`，也包括走注入函数的 `map_get` / `set_contains` / `vector_find` / `bitset_count` / `chain_next` / `chain_len`。`SugarCompiler.compile` 在 `analyze` 之前用 `DataModules.declaredKinds(statements)` 安装轻量声明表；`collectCallNodes` 据此把方法/下标解析成 intrinsic 并发出 root-intrinsic `CallSite`，`registerExprCalls` 再用 `calleesOfRoot` 登记 `__ls_builtin_*` 可达性（否则 normal 模式会漏 hoist）。下标糖只读：`l[i] = v` 显式报编译错误并提示使用 `vector_set` / `bitset_set` / `chain_set`，避免静默降级为 `write <v> l <i>`。

  **重建**：多行 getter（`stack.top()` / `queue.front()` / `deque.back()`）的展开以一条落在容器声明内存块上的 `read` 结尾，折叠链必须把它算作链元素（`ExprIntrinsics.Provider.declaresMemory`），再由 `ContainerIntrinsics.foldAt` 把整段折回——形状表不手写：用正向展开重新编译候选 getter（`s.top()` / `s.size()` / `q.front()` / `d.front()` / `d.back()`）再逐行比对，正向 lowering 改了反向层立刻失配而不是静默失效。别名（`peek` / `peekfront` / …）与函数形式（`speek(s)` / `qpeek(q)`）的展开逐字相同，折回统一收敛到规范写法（表达式文本按重建器的规范空白输出，不留用户原样的空格）；单行的 `size` 类展开单独一张卡走 `ExprStatement.cardMarkerPrefix` 自描述标记，混在别的 getter 链里（`x = q.front() + q.size()`）时由同一条反向层折回。会写隐藏状态的变更类操作（`spop`/`qpop`/`dpopf`/`dpopb` 与各 push）**故意不在反向表里**：它们的链会写隐藏状态变量，容器在别处再被用到时链外读取判定就会拦下，重开仍是裸指令（这是显式接受的“显示原版”口径，见[重建规则](reconstruction.md)「container getter」）。回归见 `containerTest` 的 `getterFold`（全表 + getter 当数组下标 + 两张卡 + 载体 restore 端到端 + 反例）。
- **容量检查**：容量优先取**处理器当前链接的方块**——解析 `memory` 变量到 `LogicBuild.optionalLink`，命中原版 `MemoryBlock` 就用它的真实 `memoryCapacity`（模组内存块、world-cell 都由此得到正确值）。解析不到时才回落按名字猜的 `<cellN>` = 64、`<bankN>` / `<worldN>` = 512（大小写不敏感）；解析到方块但不是内存块则确定不限制、跳过检查。`base+size`（矩阵为 `base+rows*cols`，哈希表为 `base+2*capacity`，集合为 `base+capacity`）超容量编译期报错；猜出来的容量在错误信息里明确标注 `inferred from the variable name`。名字不是证据：原版 `LogicBlock.getLinkName` 取方块名最后一个 `-` 之后的部分，所以 **world-cell（512 格）的变量名同样是 `cellN`**，纯按名字判断会把它错限成 64。`ArrayRegistry.capacityOf` / `capacitySource` 是唯一口径，各模块不得自己读 `memoryCapacity`。
- **多格 span**：声明卡在编辑器里是一行表达式 `mem = cell1 + cell3 + cell2`。`+` 只表示按书写顺序拼接，第一项是地址 0，个数不限（没有 `op rand`）。存档收成定长 3 token `span <name> "<expr>"`，因为 LParser 复用静态 token 数组，可变个数的 cell 名不能各占一个 token。卡片不产指令。成员必须至少两块、容量相同；每格容量优先取链接上的 `memoryCapacity`，解析不到的成员与数组侧同一口径回落名字启发式（`cellN`=64、`bankN`/`worldN`=512，见「容量检查」），猜不出来（既无链接、名字也不像链接名）才是编译错误——span 的 `idiv`/`mod` 需要一个确定的除数，不能像数组容量那样「不限制」；混合容量、特权内存块挂在非特权处理器上、以及不足两格也是编译错误。猜测口径对齐数组侧是 2026-09 复核的修正：在此之前只接受全 `cellN`，共享/换图后未链接的 `bank1 + bank2` 直接编译失败，而编译失败会让编辑器回落 vanilla 视图，用户下次保存就丢掉只存在于载体里的 span/array 卡。逻辑容量是 `N * C`，`capacityOf(span 名)` 把这个和交给数组、矩阵、容器、位集、哈希表、集合、列表、堆和链表的区间检查。`record` 仍是处理器变量，不走 span。变量逻辑地址在 `SpanAccess` 一处展开：`idiv` / `mod`、`N` 条 `select equal q k`（第一条失败分支是数字 `0`），最后一条 `read` 或 `write`，共 `N+3` 条（N=2 时 5 条）。`idiv` 是 `Math.floor`，负数的商 `<= -1`，和 `q >= N` 一样对不上 `0..N-1`，留在数字 `0` 上；常量地址折叠成指向选中成员的一条 `read`/`write`。前导段的三个临时量（`__ls_span_q/r/b`）是程序级固定 scratch：它们不像表达式临时变量那样会进条件/函数/数据内联的命名空间，所以**前导段必须与它自己的 read/write 紧邻发射**，任何把 `relocate()`/`appendRead()` 结果延后使用的改法都会让两次展开互相覆盖（`spanTest` 把产物形状钉在固定名上，改名字是显式决定）；折叠链的「链外读取」检查必须忽略这三个 scratch，否则画布上两张 span 表达式卡会互相判成外部读取、谁都折不回来。**重建分两半**：反编译器不把 `idiv`/`select` 这个形状推断回 span 卡；而编辑器侧 `ExprHook.foldAll` 必须把展开文本折回 `buf[i]`——`ExprCompiler` 的 span 视角把「成员 + 格内地址」还原成 `k*C + local`，把前导段按「成员序列 + 每格容量」反查 span 别名并以 idiv 的被除数当逻辑地址，前导段行随折叠一起消费，安全门仍是 `verifyArrayFold` 重编译比对；前导段 select 参与折叠链（`ExprHook.foldsSpanPrologue`）但没有对应的原版积木，因此 `statementFor` 不映射它、`unfoldAll` 遇到它就保留表达式卡。变量逻辑地址的两端也都要能进折叠链（2026-10 复核修正）：前导段的 `idiv`/`mod` 写的是固定 scratch 名（不是临时变量形态），不能让它结束链；`read`/`write` 的内存名是 building scratch 而不是 span 成员块，`isArrayMemory` 认不出来，要由 `ExprHook.foldsMemoryLine` 的 scratch 分支放行——两者缺一，载体里的展开文本重开时都折不回 `buf[i]`（常量下标那种单行 `read` 不受影响，因此这个缺口在文本层的折叠测试里看不出来）。回归见 `spanTest` 的 `variableReadFoldsOnReopen`。旧的 `__ls_builtin_*` 函数体不改；内存名是 span 时，批量运算若仍会只读第一格，编译直接报错。新的 `__ls_builtin_spanread` / `__ls_builtin_spanwrite` 是另加的函数，目前没有发射点（给以后的批量算法），但和 data 模块内置函数一样并进编辑器可识别的函数名集合，避免「编辑器标红、编译器却接受」。内置函数只并进本次编译的 `LibraryIndex`，不写进载体；`withBuiltins(null, …)` 仍标 `userMissing`，所以缺库时的调用错误照旧指向设置里的函数库，不会被内置函数顶成「函数不存在」。
- **越界断言**：仅 `AssertEmit=emit` 的调试构建下、下标为非常量时，在 `read` / `write` 前发射 `assertBounds`（LogicSugar 自己的发射器，线格式签名由 `SugarDebugLines.isGeneratedBoundsMessage` 定义，KEEP(P4)）；`strip` 模式不发射。表达式卡保存的是扁平 mlog 链，因此 emit 口径的展开（画布与保存文本）把这一行作为纯文本写回原位（`SugarDebugLines.Line.fromBounds`，下标计算之后、read/write 之前，无卡片类型、不依赖 MDT）；strip 与联机一律不写。以表达式形式留在糖里的位置（条件/实参/return/数据调用）在 lowering 时重新生成。反编译保留该行，安全门在输入带生成行时对两边做同一签名过滤（strip 重编译会丢掉它们），折叠时透明跳过。数组/矩阵字面量越界始终是编译错误。
- **空容器语义**：pop / peek 在空时返回 NaN（`op div <tmp> 0 0` 或越界 `read`）；可失败操作（push / append / insert / delete / set / free）失败时按 v5 API 统一返回 **-1**，且不写入（`vector_push_back` / `vector_insert` / `heap_push` / `vector_set` / `chain_set` / `chain_link` / `chain_free` / `map_erase` / `set_remove` 同理；`bitset_set` / `bitset_reset` 越界不写入但恒返回 1，是无结果卡，见 [api-v5.md](api-v5.md) 第 3、4 节）；`vector_at` 越界返回 NaN，`vector_erase` 越界返回 NaN、成功返回被删除值，`vector_find` 未找到返回 -1，`map_get` 未命中返回 NaN，`map_set` / `set_add` 在 NaN/±Inf 键上返回 -1，查询类 `map_contains` / `set_contains` / `bitset_test` 恒为 0/1（`bitset_test` 越界也是 0）；链表 `chain_get` 越界返回 NaN，`chain_next` 越界返回 -1，`chain_alloc` 在空闲链为空时返回 -1，`chain_len` 空链返回 0。`array_lower_bound` 在升序数组上未命中返回 -1。
- **保留命名空间**：隐藏状态变量与注入函数名都以 `__ls_` 开头（`VarDisplayFilter` 自动隐藏，用户声明名使用该前缀会被模块拒绝）。记录字段变量 `<name>_<field>` 是普通用户变量，不隐藏、可调试。

### 单机 / 联机与 1000 指令约束

- 声明卡不产指令，全部运算都是原版指令：产物在任何原版客户端可解析、可运行，联机（含自建服）与单机一致；数据子系统不引入任何 `AssertEmit` 例外。
- 1000 条上限沿用 `SugarCompiler` 既有检查（lowered 指令 + 载体行一起计数），新功能不绕过。**这是硬不变式**：`LExecutor.maxInstructions` 是可被其它 mod（MDT 的滑条）抬高的 mutable static，所有**执行**口径（编辑器拦截、`InstructionBudget`、编译拒绝、反编译输入检查、框选/粘贴）一律用 `Math.min(LExecutor.maxInstructions, InstructionBudget.VANILLA_LIMIT)`，报错文本也只写这个数字；只有函数库文本的解析窗口（`SugarFunctions.libraryInstructionLimit`）允许更大，因为它不是处理器产物。保存产物还必须落在原版 `LParser` 的 500 个跳转标签以内：lowering 之后若标签超过 500，编译直接拒绝，避免写出原版读不了的 mlog。没有 `continue` 的 `for` 不再发射空的 `for_continue_` 标签。循环型操作（push / sort / find / 哈希探测等）在 normal 模式做成共享 `funcdef`，指令预算与调用点数量线性、与结构数量无关；inline 模式会复制函数体，长程序需切回 normal（编译器在超限报错里提示）。
- **函数库文件不受 1000 条限制**：`functions.txt` 不是保存到处理器的程序，`SugarFunctions.libraryInstructionLimit`（当前 10000 条语句）是库文件自身的安全上限。处理器仍然只能保存 ≤1000 条；调用库函数时只通过 `extractLibrarySource` 嵌入用到的子集，子集与主程序一起计入 1000 条预算。

### 已知限制

- **跨模块校验未统一**：每个模块只严格校验「自己声明的结构 + `array`/`matrix`」。不同模块之间（如 `stack` 与 `list` 共用同一内存块且区间重叠，或跨结构重名）不做统一校验，需要用户自行避免；统一程序级名字/区间表需要改各模块的 `collect` 口径，属后续工作。
- **哈希表 / 集合**：不支持字符串键；键比较沿用原版 `equal` 的 1e-6 容差；首次使用前必须调用 `map_clear(m)` / `set_clear(s)`（未初始化槽读回数字 0，会被当作「已占用且 key = 0」）；删除是墓碑策略——只把 key 槽写成 NaN，探测是整表环形扫描因此墓碑不会截断探测链。集合只占用 `capacity` 个槽，没有 value 区。
- **链表**：首次使用前必须调用一次 `chain_init(c)` / `chain_clear(c)`——未赋值变量读作 0，不初始化直接 `chain_alloc` 会把 0 号节点当成空闲节点；`chain_free` 不检测重复释放，把已在空闲链上的节点再次释放会让空闲链成环；`chain_len` / `chain_free` 的遍历在用户手工 `chain_link` 造出环时不会终止，链表不变量（next 槽只由本模块写入、指向合法下标或 -1）由使用者维护。
- **状态变量不随存档持久化**：隐藏计数是普通 mlog 变量，处理器代码重新载入（存档往返 / 重编译 / 换处理器）后归零，而内存块内容保留；跨存档运行的结构需要在程序开头显式重建状态（`stack_clear` / `queue_clear` / `deque_clear` / 重新初始化内存或计数）。
- 矩阵不支持 `len()`（用 `rows*cols`）；`len(a, b)` 仍是原版向量长度。

## MDT 调试行直通（`SugarDebugLines`）

`mindustry.logic.SugarDebugLines` 只做一件事：把 Mlog Dev Tools（MDT，原名 MlogAssertions）的调试 opcode
当成**文本**保留下来，使存档里已有的这些行仍能打开、往返、再保存。opcode 家族固定为 13 个：

`assert` / `assertBounds` / `assertequals` / `assertflush` / `assertprints` / `asserttype` / `error` /
`log` / `systemlog` / `breakpoint` / `snapshot` / `profile` / `restart`

- **只有文本，没有语义**：`parse` 按 opcode 的定长 arity 截取 token，`Line.write` 逐 token 原样输出，
  `Line.build` 返回 `NoopI`。断言失败、断点、快照、Profiler 的运行时由 MDT 自己的指令执行——本仓库不再
  移植，也不再解释这些 token（原因与历史线格式见[上游基线](upstream.md)）。
- **绝不允许变成**：① 调色板卡片（`installParsers()` 只写 `LAssembler.customParsers`，不碰
  `LogicIO.allStatements`）；② 运行时指令（`build(LAssembler)` 只能是 `NoopI`）；③ `build()` 返回
  `null`（`LAssembler` 会丢掉 null 指令，之后每个跳转目标都会错位）。
- **解析器注册先到先得**：`installParsers()` 跳过已在 `LAssembler.customParsers` 里的 opcode，因此装了
  MDT 时永远是 MDT 的解析器。它**不**在 `SugarStatements.installParsers()`（模组 `init()`）里调用，而是
  在 `ClientLoadEvent` 之后的 `Core.app.post` 步骤（`LogicSugarMod.installEditor`）与反编译安全门的预检
  （`SugarDecompiler.installSugarParsers`）里调用——那时其它 mod 都已注册完毕。
- **保存口径**：`SugarFunctions.lower` 遇到 `SugarDebugLines.Line` 时，`AssertEmit=emit` 原样写出，
  `strip`（默认、联机强制）编掉。糖源码始终在载体里，所以 strip 产物重开仍是同一行。
- **arity 与旧形状**：`snapshot` 4/5 token、`log` 12/13 token 靠「判别槽的写法」分流（`~` / 引号 /
  `null` / 空 = 旧式），其余 opcode 定长。原版 `LParser` 交给自定义解析器的是复用的 16 槽数组且不给 token
  数量（`src/mindustry/logic/SugarDebugLines.java:209`），所以数量只能由定长表 + 判别槽得出。旧形状清单见
  [上游基线](upstream.md)「历史线格式例外」。
- **编译/反编译预扫描**：`containsDebugLine(text)` 是 `SugarCompiler` / `SugarDecompiler` 用的廉价行首
  匹配；含调试行时 verify 矩阵扩展一维 `AssertEmit`（否则恢复出的源码重编译形状对不上）。
- **生成式越界检查也在这一类里**：`isGeneratedBoundsMessage` / `isGeneratedBoundsLine` 定义 LogicSugar
  自己在 `AssertEmit=emit` 下发射的数组/矩阵越界检查的文本签名，见[重建规则](reconstruction.md)「生成式
  越界检查」。它不是卡片，也不是 MDT 的功能；用户手写的同 opcode 行不受影响。

## 保存预算钉（1000 条）

处理器保存产物恒 ≤1000 条指令是硬不变式。`LExecutor.maxInstructions` 是**可被其它 mod 改写的 public
static**（MDT 的滑条就会抬高它），所以执行口径不能直接读它：`InstructionBudget.VANILLA_LIMIT = 1000`，
`vanillaLimit()` 返回 `Math.min(LExecutor.maxInstructions, VANILLA_LIMIT)`。

- **所有强制点都走 `vanillaLimit()`**：编辑器「添加积木」的禁用判断与框选/复制/粘贴上限
  （`BoxSelect`）、`InstructionBudget.of` 的实时读数与关闭拦截（`SugarLogicDialog`）、`SugarCompiler` 的
  源码解析窗口与编译后指令计数、`SugarDecompiler.validateInput` 的输入检查。用户可见的报错文本只写这个
  数字，不回声被抬高的 static。
- **唯一的例外是函数库文本**：`SugarFunctions.libraryInstructionLimit`（10000 条语句）不是处理器产物，
  解析期间需要临时抬高 static；用完必须还原，且还原时要尊重别人在此期间写过的值。
- **被抬高时提示一次**：`SugarLogicDialog.noticePinnedBudget` 在预算标签的周期刷新里发现
  `LExecutor.maxInstructions != VANILLA_LIMIT` 时，用 `logicsugar.budget.pinned` 说明「仍按 1000 条执行」。
- **超预算的逃生口**：关闭编辑器时超预算仍是拒绝保存；唯一支持的出口是确认框里的「丢弃修改并关闭」
  （`SugarLogicDialog.showOverBudgetClosePrompt`），它不写糖源码、保留处理器原有程序。没有「仍然保存」
  选项——那等于把别人抬高的 static 变成可分享的超标产物。
- 回归：`debugPassthroughTest` 把 `LExecutor.maxInstructions` 抬到 2000，断言 1000 条可保存、1001 条被拒
  且报错写 1000。

## 函数与全局函数库

- 库文件：`<game data>/mods/config/LogicSugar/functions.txt`，只含 `funcdef … blockend` 对。`FunctionLibrary` 按 lastModified + 内容哈希缓存解析索引；损坏文件按函数逐个抢救，得到部分索引并在日志列出修复警告。
- 库语义（方案2）：库函数不得改写调用方变量——函数体写入的每个名字（含参数）都被重整为 `__ls_func_<name>_<name>`；`@` 系统变量与 `cellN` / `bankN` / `memoryN` 存储设备豁免，只读名字不动。
- 编辑入口 `FunctionLibraryDialog` 复用逻辑处理器编辑器（不绑定处理器），关闭时自动校验保存；保存失败会重开编辑器且修改不丢（`passThroughSugarOnError` + `discardButton` 逃生口）。
- **行数上限（当前 10000 条语句）**：`LAssembler.read` 会静默截断在 `LExecutor.maxInstructions`，所以库文本统一走 `SugarFunctions.readLibrary`（解析期间临时抬高、`finally` 还原，处理器的 1000 条预算不受影响）；库编辑会话里原版 `LCanvas.load` 也走 `SugarFunctions.withLibraryLimit`。`FunctionLibrary.save` 与 `FunctionLibraryDialog.editInProcessor` 用 `libraryOverLimit` 在超限时明确拒绝，避免静默丢尾部；编辑器预算条显示「库源码行数 / 上限」。库文本整体存在本地 `functions.txt`，进入 `__ls_lib` 载体的仍只是被调用的函数子集。
- **载体子集 vs. 本地库的合并（`SugarCompiler.effectiveLibrary`）**：`__ls_lib` 只含**保存时真正内联过**的子集，所以重开处理器时要把它与本地 `functions.txt` 里其余函数合并成本次会话的有效库（否则用户新加一个「以前没调用过」的库函数调用就会撞上 `calls undefined function`）。`funcdef`/`begin`/`jump` 的 `destIndex` 是**目标库文本里的绝对语句下标**（"must point to a block end below it"），因此追加在载体子集之后的那一段必须整体平移前缀语句数——`SugarFunctions.extractLibrarySource(text, usedNames, outBase)` 的第三个参数就是这个前缀长度，`effectiveLibrary` 用它传入已写入的语句数。漏掉这次 rebase 的后果不是报错而是**静默丢函数**：`buildLibrary` 抛出的 "must point to a block end below it" 会被 `sanitizedLibrary` 的抢救路径吞掉，被追加的函数从有效库里消失。`SugarCompilerSelfTest.libraryMergeRebasesAppendedFunctions` 钉住这条路径（旧用例只传空本地库，覆盖不到）。

## 重建（reconstruction）：打开已保存程序

玩家重开处理器时，编辑器要把已存的原版 mlog 尽量还原成当初的 Sugar 积木。这是功能是否「完成」的一部分：**只要新增积木/功能会改变编译出的原版 mlog，或修改现有 lowering 会改变产物，就必须在同一次改动里补齐对应的从原版代码重建逻辑；只改 lowering 不算完成。** 两条路径都要过安全门；失败方向永远是「多显示原版代码」。

完整细节（安全门、两次归一化、开屏决策、raw/stride、unit-control、span、getter、Expr 卡持久化）见[重建规则](reconstruction.md)；本节保留流水线概览。

```text
打开处理器
  │
  ├─ 1. 载体还原（优先、无损）
  │     decode __ls_sugar / __ls_lib
  │     按 begin/blockend 嵌套重配对过期 destIndex（跳转注释）
  │     再 compile，与可执行 mlog 比对（剥掉载体/标记块）
  │     通过 → 显示 Sugar（含数据声明卡）
  │
  └─ 2. 反编译推断（载体缺失或与指令不一致）
        剥掉陈旧载体 → CFG 分诊 → 恢复 if/for/while/switch/函数
        重编译比对通过才采用；否则 flat 原版
        不发明 array/stack/… 声明卡，不把 __ls_builtin_* 当成用户函数
```

### 路径 1：载体还原

`SugarCompiler.restore` + `verifyRestore`。`ifbegin`/`forbegin`/`whilebegin`/`switchbegin`/`funcdef` 行尾的 `destIndex` 只是跳转注释：嵌套仍然完好、注释指向越界或交叉时，按最内层 `blockend` 重配对后再编译。`matchesStoredStream` 比较的是剥掉载体之后的规范化指令流，所以注释本身的 Base64 差异不会误判「被外部改过」。

数据子系统的声明卡（`array` / `matrix` / `span` / `record` / `stack` / `queue` / `deque` / `bitset` / `map` / `uset` / `list` / `heap` / `chain`）**只存在于载体里的 Sugar 源码**，lowering 时整张剥离，原版 mlog 里看不到它们。因此：

- 有载体且验证通过 → 声明卡和表达式一并回来（编辑器再 `foldAll` 折回 `buf[i]` / `stack_push` 等）。
- 没有载体（别人用手写 mlog、或载体被删）→ **不猜测**声明卡，只显示 `read`/`write`/`op`/`jump`。注入函数 `__ls_builtin_*` 的蹦床也不得恢复成用户 `funcdef`。
- 单位控制卡（`unitbind` / `unitnext` / `unitfor` / `unitfree`）的卡片身份在载体里，lowering 由编译器私有的 `__ls_ub_*` 临时变量构成（认领让出采用 2 次原地 `@time` 等帧而非 `end`，常量 `1..16` 的 `unitfor` 采用 O(1) `@counter` 槽位跳表）；无载体时按名字逐条比对推断恢复，规则见[重建规则](reconstruction.md)「unit-control」。
- **`UnitPoolRegistry`（单位/数值池与 Flag 位段）**：在 `SugarCompiler.compile` 中与 `ArrayRegistry` / `ConstRegistry` 同级 `enter`/`restore`（`try/finally` 配对清理）。`unitpool <name> <size> <unit|value> [bounds]` 可作为与 `span` 平级的虚拟内存源接入 `ReadStatement`/`WriteStatement`；支持 `UnitPoolOpStatement` 积木操作卡与代码视图成员自动补全；通过 `emitPoolGetRef` 与全程序单索引/单写入值自动特化（`analyzePoolUsage`）消除调用点 `set idx`/`set val` 及多余中转拷贝（常量索引直接返回槽位变量、大表动态索引直接返回跳表输出变量 `__ls_up_<name>_val`）；`size <= 4` 走无分支 `select` 链，`size >= 5` 在程序尾声按需发射共享 `@counter` 跳表子程序（默认 `裸表` 模式省略 `floor`、越界 `jump` 与 `oob` 兜底，切换 `带边界` / `bounds` 时加上 `floor` 与 `NaN` 安全边界检查；`unit` 模式下若编译期扫描发现该池仅被 `bind(i)` 读取，则生成直绑 `ubind` 专用跳表，`value` 模式复用共享 `get` 跳表）；`flaglayout` 校验二进制 ≤ 53 bit / 十进制 ≤ 15 位并在写入前执行 `floor` + `max 0` 钳位。

反编译预检必须走 `LogicSugarMod.registerStatements()`（模块 + 解析器），否则载体里的声明卡会被当成未知行。

### 路径 2：反编译推断

`mindustry.logic.SugarDecompiler` 把已存的 mlog 反向呈现为 Sugar 视图，流程：

1. 先按原版规则解析输入；带有效载体（`SugarCompiler.isSugarProgram` + `verifyRestore`）的程序优先走载体无损路径。
2. 载体过期（程序被外部编辑过）时剥掉载体变量，在裸指令流上重试推断。
3. **CFG 分诊**：用 `MlogCFG`（零依赖控制流图 IR）扫描可达指令，出现"已知安全形状"之外的动态 `@counter` 写入（跳表派发 `op add @counter @counter x` 与 `set @counter __ls_*` 蹦床除外）即认定程序不可静态恢复，直接保留 vanilla 并注明位置——这类程序本来就会验证失败，分诊只是更快、更明确。
4. 结构恢复：`recoverFunctions()` + `parseMain()` 生成候选 Sugar 源。函数区先过静态验证（区间外 jump 不得跳入、区间内 jump 不得跳出；嵌套调用前导跳向其他函数入口的 always 跳转豁免）。同一位置可能有多个候选帧（`tryFrames`），按 `RecoveryPredicate` 的 loss 排序取最优；贪心选择验证失败时，`backtrack()` 会在记录的决策点上逐个提升次优候选重试（有次数预算），每次仍走同一道门。
5. **安全门（必须保留）**：候选先重新编译，再与输入的规范化指令流比对，比对通过才允许返回恢复结果。验证矩阵覆盖 FuncMode × SwitchStrategy 全部组合（`verify`）——程序可能在另一台机器、另一个 switch 策略设置下保存，不能因本机设置不同而误判。任何识别不了的内容回退为原样保留的 vanilla 语句（`matchedMode = "flat"`）。

**门与开屏**：两次归一化（入口 skip 两个纪元、数字 + 标签跳转穿线）、`openingSource` 的 `stored`/`inferred`/`raw` 决策、`openableSource` 的草稿回退，以及卡片 write/parse 闭合（清空/乱填是卡片状态、LParser `~` 占位、`funcdef` 引号写回）是手写/第三方程序能开成 Sugar 的前提；完整规则、失败方向与测试见[重建规则](reconstruction.md)「门的两次归一化」「开屏决策」「卡片 write/parse 闭合」。

`reconstructionTest` 钉住：过期 destIndex 的世界处理器样例走载体还原、数据声明卡随载体回来、剥掉载体后不发明 `stack`/`funcdef __ls_builtin_*`。`reconstructionMatrixTest` 用 100+ fixture（测试运行时打印实际数量；测试强制 ≥100）覆盖当前全部控制积木、全部声明卡、全部 `datacall` 操作和 MDT 调试行：每个新积木至少补一个 carrier fixture，可推断的新控制流形状还要补 inference fixture；矩阵自动检查每个已注册 `datacall` 操作都有 fixture，且不得只改数字。调试行 fixture 断言整行文本（含 `snapshot` 4/5 槽与 `log` 12/13 槽）原样穿过载体与反编译，见[上游基线](upstream.md)「历史线格式例外」。

**裸表 / 步长表 / 单位控制卡的源码形态与推断规则**（`switchbegin … raw`、`switchbegin … stride`、`default`、`tryBareSwitchTable`、`unitIndexMatches`、`Candidate.unitCards`）集中在[重建规则](reconstruction.md)「raw leap table 与 default」「stride table」「unit-control」；本节不再重复。

短路守卫恢复（`tryShortCircuitFrames`）是这套机制的核心用户：`ShortCircuitCompiler` 的 lowering 是若干 `[条件 jump, fallback jump]` 原子对的连续拼接（内部续接标签都落在原子对起点），守卫解析器从对的目标关系重建布尔树（`parseGuardTree`，带换目标环检测的备忘递归），为同一片守卫区域同时给出 `if` / `while` / `for` 候选。由此单原子守卫、顶层 `!`、任意嵌套 `&&`/`||` 树以及 `whilebegin`/`forbegin` 的 `exprsc` 条件都能恢复，不再限于固定四指令布局。体内跳回 while 守卫头的 always 跳转就是 `continue` 的 lowering 形状，由循环上下文恢复为 `continue` 语句。

辅助组件：`MlogCFG`（`cfgTest`）是反编译器共享的 CFG/数据流只读视图；`MlogLint`（`lintTest`，Bang logic_lint 风格）是 advisory 的编译后 MLog 静态检查器（未知 op、参数个数、对字面量赋值、自/越界跳转等，规则事实全部转录自 Mindustry-master 源码），当前独立于编译管线，供工具与测试使用。

## 跨类加载器访问约束（实现规则见 [src/mindustry/logic/AGENTS.md](../src/mindustry/logic/AGENTS.md)）

以下是运行时成因说明；落地规则（子类实例方法 / 反射 / 静态扫描）与检查入口以模块文件为准。

运行时本模组类经 mod class loader 加载，`mindustry.logic.*` 游戏类在 app loader——同包名、**不同运行时包**：

- 游戏类的 `protected` / 包私有成员（`LStatement.field`、`LogicDialog.privileged` 等）只能：① 在本模组的子类实例方法内访问（`SugarStatement.fieldsHint` / `addCompactOp` 即此模式）；② 经 `Field.setAccessible(true)` 反射访问（`SugarLogicDialog.privilegedField` 是既定范式）。
- 静态辅助方法触碰这些成员**能编译通过**，运行时 UI 渲染时才抛 `IllegalAccessError`。
- **实例字段同理**：`LogicDialog.globalsDialog` 是包私有的，`SugarLogicDialog.openVars` 直接读它编得过，
  点一次「内置变量」就崩（2026-10 报告）。同名的 `executor` 因为被本类自己声明的同名字段遮蔽（源码解析
  落在子类字段上）反而绕开了陷阱，`privileged` / `consumer` 则一直走反射。
- 缓解策略分级：编辑器赖以工作的字段用硬反射（无降级模式，`SugarLogicDialog` 的 `consumer` / `privileged`）；锦上添花的功能字段用 `optionalField`/`optionalMethod`（`SugarCanvas`，以及 `SugarLogicDialog.globalsDialogField`——上游改名时退化为自建实例），上游改名时功能退化而不是整个编辑器崩溃。
- `crossLoaderTest` 两层防守：child-first 加载器无头复现该拓扑（行为层），以及直接读全部已编译类的常量池
  成员引用、按 JVM 规则（解析到真正声明该成员的类，再看 public / protected-且是子类 / 同加载器）逐条判可访问性
  （形状层）。形状层不需要有人点到那颗按钮：`globalsDialog` 这类字段引用在提交前就会失败。

## 编辑器接管与共存（`logicsugar.editorConflict` 四档）

逻辑编辑器是**一个全局引用**（`Vars.ui.logic`），而扩展 `LogicDialog` 的模组都可以替换它，于是「两个模组只能有一个生效」。本模组不再假设「不是我的就替换」，而是显式判定当前 owner：

- `LogicSugarMod.classify(LogicDialog)` 返回 `EditorOwner`：`null` 与游戏自带的 `LogicDialog` 都是 `vanilla`（可安全替换），自家 `SugarLogicDialog` **及其子类**是 `sugar`，其余 `LogicDialog` 子类一律 `foreign`——把 foreign 误判成 sugar 正是旧实现的失效点。
- **安装顺序是确定的**：对方模组（如 逻辑工具）在**构造函数**里注册 `ClientLoadEvent` 监听，本模组在 `init()` 里注册，而 `Core.app.post` 是 FIFO ⇒ 对方总是先安装，本模组总是看到一个外来对话框。旧守卫只拿 `SugarLogicDialog` 比较，别的模组不可能是它，于是它替换掉对方对话框、把对方面板搬到自己的画布上，而那些面板仍指向已脱离的实例。
- 四档 `logicsugar.editorConflict`：`ask`(默认) / `takeover` / `stepaside` / `coexist`，`EditorConflict.parse` 大小写不敏感，缺失/空/未知值一律回落 `ask`（**绝不回落到「编辑器被停用」**）。默认档不是 `takeover` 是因为它带不可逆的副作用：接管走 `replaceEditor(foreign, false)`，不搬运对方的子元素，于是对方模组的面板此后指向被拆掉的实例。用户没做选择时不该发生这种事。设置按钮走单个 `next()` 遍历，`editorConflictTest` 断言一圈恰好访问全部状态并回到默认档——漏一个状态就是用户够不到的档。设置键 `logicsugar.editorConflict` 决定 `setting.<key>.name` 能否解析，改名会静默丢标题。切换后立即生效，不需要重启。
- **`ask` 档**（默认）：启动时弹一次选择框，三个答案（用 LogicSugar / 保留对方 / 两者共存）都要有接线；**点掉弹窗不答 = 让位**，因为「没做选择」不能落进破坏性的接管。设置页的聚合表单（`bekBuildSettings`）也必须带上这一行、且与独立设置项用同一个默认值——聚合表单曾经默认接管，两处默认值不一致时用户看到的默认档取决于从哪个入口进设置。回答不写回设置：设置仍停在 `ask`，所以下次启动还会问，答一次只对本次会话生效。
- **`coexist` 档**（`mindustry.logic.SugarCoexist`）：保留对方整套编辑器界面，把 LogicSugar 的画布**跑在对方的编辑器里**。需要跨 classloader 反射读写 `LCanvas` / `LogicDialog` 的包级字段（`Field.setAccessible(true)` 可跨 loader 生效），统一走 `SugarCoexist.field(Class,String)`；同时把 MDTX 的逻辑辅助面板重新绑定到新画布上，对方的面板照常可用。跨逻辑复制不在对方对话框的 `update` 里，由 `CoexistCanvas` 每帧调用 `SelectionClipboardUi.tick` 装上「复制选区 / 粘贴选区」和 Ctrl+C/V。放置失败时退回接管（`logicsugar.conflict.coexistfailed`）。
- **跑在别人的关闭路径上**：`SugarCoexist.push` 挂在对方对话框关闭时的原版 `hidden(...)` 出口上，因此必须捕 `RuntimeException`、绝不逃逸——对方的关闭流程不该被本模组打断；退出共存时要把对方的画布还原回去。
- **共存的残余风险**：① **会话中途切档（已加保护）**——若在对话框**正开着**时换掉画布，本次会话的保存回调仍是对方的裸 consumer（`arm()` 只在当次 `show()` 时 `dialog.canvas` 已是 `CoexistCanvas` 才包装），于是关闭时 `consumer.get(canvas.save())` 会写入我们**空的**画布 → 空程序。`SugarCoexist.install()` 现在遇到 `dialog.isShown()` 直接返回 `false`（调用方按既有约定回落接管档并留一条 warn），不再只靠「进设置页必须先关掉逻辑编辑器」这条 UI 流程兜底。② **第三方在构造期缓存画布（未闭环，需真机验证）**——`CoexistCanvas` 把原画布存进 `original` 字段，第三方浮层面板若在构造时抓住那个 `LCanvas`，此后 `captured.save()` 拿到的是从未被 `load` 过的空画布 → 把空程序写回处理器；目前只反射重绑了 MindustryX 的 `LogicSupport`，对其它面板没有通用答案（哪些面板在构造期缓存画布、哪些每帧现读，取决于对方 mod 的实现，只能实测）。③ **加载顺序晚于本模组 `Core.app.post` 的第三方编辑器**——`installEditor` 只在 `ClientLoadEvent` 后跑一次，之后没有观测点；若对方的安装晚于本模组，`Vars.ui.logic` 会变成对方的对话框，而糖语句卡仍留在 `LogicIO.allStatements` 里（插得进、编译不了）。对「逻辑工具」的现有顺序有效（其监听在构造函数注册，早于本模组 `init()`）。

## 编辑器辅助功能

| 功能 | 类 | 要点 |
| --- | --- | --- |
| 框选/批量操作 | `assist.BoxSelect` + `BoxSelectDragPolicy` | capture 监听器事件驱动；拖动阈值为纯函数（桌面 8px slop；移动端位移 ≥ `Scl.scl(16f)` 立即拖动——快速滑动不必等长按，小位移才需 430ms 长按 + 8px 精准微调）便于自测 |
| 跨处理器剪贴板 | `assist.StatementClipboard` + `assist.SelectionClipboardUi` | 编辑菜单「复制选区 / 粘贴选区」，Ctrl+C/V 驱动同一实现。**剪贴板放糖源码而不是编译后的 mlog**，片段落进另一个处理器后仍可继续编辑；唯一必须区别对待的是 `jump`——跨程序时旧的数字目标是另一程序的指令下标，因此复制与粘贴**双侧拒绝**。块配对由 `pairBlockEnds` 在插入前校验，之后每帧 `syncStatementIndices` 自愈。全程只有语句与字符串，无画布依赖（`statementClipboardTest` 无头跑）。入口不绑死在自家对话框上：接管档由 `SugarLogicDialog` 每帧 `tick`，共存档由 `CoexistCanvas` 对对方对话框 `tick`——否则不切到接管就没有这项功能。让位档不挂。快捷键只能轮询不能事件驱动：`UI.update()` 会把焦点清成 `null`，挂在对话框上的 capture 监听器再也收不到，而 arc 的 `handle()` 不停止冒泡、`TextField` 也保护不了自己；两件事由 `Core.scene.hasField()` 一次问清（原版无 Ctrl+C/V 键位）。后打开的对话框盖住时，快捷键只交给最上面那张 |
| 提示折行 | `assist.TextWrap` + `assist.SugarTooltip` | arc 的 `Tooltip` 只把容器**位置**夹进舞台，比屏幕宽的容器仍会两边溢出 ⇒ 提前把**文字**折行（按 `min(屏宽×0.5, 560 design)` 预折、resize 时重折）。规则是纯函数（测量函数可替换，`textWrapTest` 用字符数精确断言）：只在空格断、超长单词硬断不丢字符、markup 标签绝不拆开、幂等 |
| 跳转线着色 | `assist.JumpLineColor` | 按目标着色三模式：关闭 / 分散色 / 积木色 |
| 隐藏内部变量 | `assist.VarDisplayFilter` | 过滤 MindustryX 变量浏览器里的 `__ls_*` 与 `_N`；只动展示用的 `allVars`，绝不碰 `executor.vars`（`sync` 指令的索引空间）；原版无 `allVars`，自动不生效。读取的设置键 `logicsugar.hideVars`（默认 `true`）**保留但没有 UI 行**：MDT 解耦时 Vars 设置页一起删了，读取/恢复逻辑仍在，删键会让老存档静默改行为。 |
| 复制变量/打印缓冲 | `assist.VarClipboard` | 全精度 TSV 变量导出（按名排序）+ 打印缓冲；executor 经反射读取，失败则不显示入口。**入口在编辑菜单，不在底部按钮行**——原先两个固定宽按钮正是把底栏顶出窄窗口的原因，能力由 `SugarLogicDialog.installInspectionCopy()` 装配（旧的 public `VarClipboard.addButtons(Table, LogicDialog)` 已移除，能力迁到私有装配点） |
| 单位 flag 显示 | `assist.UnitFlags` | 设置可选；drawOver 遍历 `Groups.unit`，在单位正上方绘制逻辑 `flag`。默认使用红色；打开 `logicsugar.colorizeUnitFlags` 后，不同 flag 按首次遇到顺序优先使用 10 种高对比度颜色，超出后分配高饱和度随机色；默认 0 / 非有限值不显示，视野外与迷雾中的单位跳过。纯展示，不改保存产物 |
| 结构引导线 | `SugarCanvas.StructureController` | 块结构竖线与折叠；`load()` 后必须重装引导层 |
| 卡片左侧序号 | `SugarCanvas` | 用户看到的是 Sugar 视图。`updateMlogAddresses()` 把左侧标签写成 **mlog 指令下标**（多行 Expr 卡写指令区间 `1->2`），覆盖原版的积木序号；`Stopped at #N` 才是 `LExecutor.counter` |
| 编辑期标红 | `SugarCanvas.invalidSignature()` | 标红刷新走**签名门控**：`SugarCanvas` 比较语句的 `invalidSignature()` 是否变化来决定重标，不再按 `if`/`while`/`for` 显式列 `conditionExpr`——原实现漏掉声明卡与运算卡，改字段后不重标红；新增卡种从此不需要再改 `SugarCanvas` |
| 撤销/重做 | `assist.EditHistory` + `SugarLogicDialog` | 快照栈（最多 80 层）记录 `canvas.save()`（展开态程序文本：折叠态文本里多行卡的语句序号与 jump/begin 记的画布下标不一致，回灌会改掉跳转目标）；桌面 Ctrl+Z / Ctrl+Y，移动端底部 Undo/Redo 按钮。纯编辑器状态，不改保存产物 |

### 底部按钮行布局

逻辑编辑器底栏的单元宽度是固定的：普通按钮 `160x64`（与上游 `setup()` 的 `buttons.defaults().size(160f, 64f)` 一致），指令预算标签为 `180px` 内容加左右各 `8px` 内边距（合计 196px）。`SugarLogicDialog.layoutBottomButtons()`（`BottomBarLayout` 提供纯函数行打包，`bottomBarLayoutTest` 钉住）按可用宽度二选一：

1. **单行居中**（`available >= centered + 2*(debug + 12) + 16`）：操作组居中、检查控件贴右，两组是同一个 `Stack` 的两层，互不重叠。
2. **按行打包**：放不下时逐单元贪心装行，宁可多行也不把相邻单元挤在一起；行本身仍居中，因此窄屏下不会出现单行居中、多行左对齐的混搭观感。行数由真实可用宽度决定，不再有「上游两行形态」这一档——它只在应用组和检查组各自都放得下的宽度上生效，而那个宽度下打包本来也只得到两行。

**宽度判定不分设备。** `layoutBottomButtons()` 早期版本在 `Vars.mobile || isPortrait()` 时直接 return，保留上游那条固定宽度行；这正是手机端截断报告（2026-09）的成因：arc 的 `TextButton` 把 label 的 `minWidth` 钉成文字宽度（`add(label).expand().fill().wrap().minWidth(getMinWidth())`），整行因此压不到屏幕宽度以下，比屏幕还宽的那一行被 `Element.keepInStage()` 推到可见区之外（`centerWindow()` 之后它会把越界的右边缘拉回舞台内），返回键 / 打开函数库这类首尾控件就被裁掉。现在手机、竖屏、窄桌面窗口走同一条宽度驱动的路径，`update()` 里也按宽度变化（而非 `Vars.mobile`）触发重排。

**宽度必须只用一种单位：声明单位换算成场景单位后再比较。** arc 会把 `Cell` 的 `size` / `pad` / `margin` 全部乘上 UI 缩放（`Scl.scl(1f)`：桌面取设置值，手机按密度取 1.5 的整数倍档），所以源码里写的 `160` 是**声明单位**，2.5 倍缩放的手机上真实占 400 场景单位；而 `buttons.getWidth()`、`getPrefWidth()`、`Core.graphics.getWidth()` 量到的都是**场景单位**。行打包前必须把声明宽度过一遍 `BottomBarLayout.scaledWidths(Scl.scl(1f), widths)`，可用宽度、`barRowPad`、单行判定里的 `12f` 边距和预算标签的 `barBudgetWidth` 同样要 `Scl.scl`。2026-09 的第二次手机报告就是混用单位：七格按 `160` 计算"放得下" 1260px 的一行，真实那一行宽 2800 场景单位，居中溢出后首尾按钮（返回 / 添加）整颗落到屏幕外（截图里只剩中间三格）。桌面缩放为 1 时两者相等，所以这类错误只在手机和桌面 UI 缩放 > 100% 时显形。

两个必须保留的约束：① 上游 `setup()` 留在按钮行上的 `defaults().size(160f, 64f)` 同时设了**正的最大宽度**，落在该行的容器（`Stack`/换行 `Table`）会被压到单个按钮宽，固定宽度的子控件随即溢出并互相覆盖（2026-09 按钮重叠报告）；容器必须先把继承的最大宽度清掉（`Table` 的布局把 `maxWidth <= 0` 当作无上限）。② 改单元宽度或内边距时必须同步 `barButtonWidth` / `barBudgetWidth` / `barRowPad`，否则单行判定与行打包都会算错；改完还要确认它们仍只以声明单位出现在 `Cell` 上（实际布局）或经 `Scl.scl` 后进入比较（`scaledWidths`），两处不能对调。

窄屏不放指令预算标签：它是最宽的一格（196px），且在 640px 这类宽度上会独占一行——多出来的整行高度只为显示一个「超限有 toast 兜底」的读数。**只有这一格会让位**：其余可按的按钮在任何宽度下都保留（最坏一格独占一行），因为按不到的按钮是真实损失，读数是可替代信息。

**原版 Add 按钮是无名的，只能按形状认。** 上游 `setup()` 给 `back` / `edit` / `variables` 都起了名字，唯独 `@add` 没有，而每次显示都会 `clearChildren()` 重建整行，所以只剩一个抓手：行里**唯一没有名字的 `Button` 子元素**就是它（`BottomBarLayout.claimAddButton`，`bottomBarLayoutTest` 钉住形状、幂等性与歧义处理）。行里出现**两个**无名 `Button`（例如 fork 自己加了一个）时什么都不认：猜错会把别人的控件改名又丢掉真正的 Add，而返回 null 只会让调用方重建自己的同名按钮。这段声明必须跑在 `layoutBottomButtons()` 开头、清行之前：2026-10 的报告就是位置猜测跑在一个「摘掉变量按钮、再把替身接到行尾」的步骤之后——位置猜测于是认到了函数库按钮，真正的 Add 随整行一起被清掉（底栏直接少了「添加积木」）。那个替身已随 MDT 重叠功能移除（原版变量按钮现在原样保留），但按形状认人的结论不变：后续再往行里加按钮也不会重演；真认不出来时（fork 改名或换了控件）就地重建一个同名同行为的按钮，绝不静默丢掉控件。

### 调色板分类

Sugar 卡片不再全部挤在原版 Flow Control 里：

| 分类 id | 文案 | 卡片 |
| --- | --- | --- |
| `advcontrol` | Advanced Flow Control | FuncDef / FuncCall / Return / If / For / Switch / Elif / Continue / Case / Else / While / Default / BlockEnd / Break（默认按 3 列逐行排成 `Func Def·Func Call·Return` / `If Begin·For Begin·Switch Start` / `Elif·Continue·Case` / `Else·While Begin·Default` / `}·Break`） |
| 原版 `unit` | Unit Control | 原版 Unit Bind / Unit Control / Unit Radar / Unit Locate，随后是 UnitPool / PoolOp / FlagLayout / Control One Unit / Control Next Idle Unit / Control Units / Release Unit（七张糖卡都返回 `LCategory.unit`，调色板与画布积木同用单位控制配色） |
| `datastruct` | Data Structures | record / stack / queue / deque / bitset / map / uset / list / heap / chain |
| `arrayalgo` | Array Algorithms | array / matrix，以及**一张**批量运算卡（卡内按钮切换求和、平均值、最小值、最大值等 14 个运算）；旧 `arrayinit` 仅兼容读取 |
| 原版 `control` / `operation` | Flow Control / Operations | 原版 jump/end 与 `ExprStatement` |

**默认顺序与配色（issue #42）**：`SugarLogicDialog.showAddDialog` 按 3 列逐行铺开，分类内顺序就是 `LogicSugarMod.registerStatements()` 的注册顺序（原版单位卡由游戏先行注册，糖卡追加在后）。画布积木颜色取 `st.category().color`（`SugarCanvas.applyStructure`），所以把额外单位控制卡归入单位控制分类必须改它们的 `category()`；只改 `PaletteCustomization` 的跨分类归类只影响调色板，不会改变积木视图颜色。旧版 `logicsugar.paletteCustom.v1` 自定义快照在首次读取时一次性迁移到 `logicsugar.paletteCustom.v2`：从 `advcontrol` 的 `order`/`hidden` 中剔除四张已划归 Unit Control 的旧默认键（保留其余自定义与其他分类），避免升级后同一张卡同时出现在两栏或继续被旧分类隐藏。

**栏位 ≠ 分组**（`DataModules.paletteColumn`）：分组键（`DataModules.groupKey`，即各族 `LCategory` 的名字 `stackops` / `mapops` / …）只用来回答「哪几个运算属于同一结构」，它本身**不是选板栏**，只作分组标签与悬停标题；运算卡该进哪一栏由**该结构的声明卡在哪一栏**决定。规则表 `DataModules.GROUP_COLUMNS` 目前只登记数组组（`arrayAlgo`），未登记的结构一律落在 `dataStructures`——因为数组/矩阵是三处例外，它们的声明卡在「数组算法」栏，若不登记就会把声明卡与运算卡拆到两栏、跳转行滚动条配色也跟着错。**新结构若不在数据结构栏，必须在这张表里补一行**（`DataCallStatement.category()` 取用该查询）。

### 结构语句布局

`SugarStatements` 中的 `For`、`If`、`While` 和 `ElseIf` 将条件标签、条件编辑器和 `OP/Expr` 切换分别放在安全行；`For` 的循环变量、初值、步长和 `until` 也各自换行，折叠按钮单独放在末行。这样嵌套卡片只增加垂直高度，不依赖横向滚动，也不会让行尾控件被结构缩进推出卡片。条件字段使用紧凑宽度，`SugarCanvas.SugarStatementElem` 则按卡片实际宽度计算可用缩进，避免使用固定嵌套层数上限。布局行为需在不同方向、UI scale、语言和 MindustryX LogicSupport 侧栏状态下手测。

## 上游版本适配笔记（v160）

本分支运行口径是 Mindustry v160.1（`mod.json` 的 `minGameVersion`）；本节记录上游 v160 的 Logic 相关改动及本分支的兼容策略。默认 Gradle 依赖仍是工作区 `../Mindustry-master/desktop/build/libs/Mindustry.jar`，也可用 `-PmindustryJar=<path>` 指定另一份 API 包。每条给出上游变化、对 LogicSugar 的影响与适配动作；涉及 `mindustry.logic.*` 的成员访问以代码与[模块 AGENTS](../src/mindustry/logic/AGENTS.md)为准；实现/命令事实以代码、`build.gradle`、docs 为准，AGENTS 只约束代理行为与流程，发现文档过时同步修正。

### 地图数据补丁的内容访问

`TsCatalog` 从当前 `Vars.content` 收集物品、液体、单位、方块、状态和天气。补丁状态的逻辑名在 160.4 为 `@dp-名称`，160.7 和 160.8 为 `@status-dp-名称`。按 `Vars.logicVars` 中的对象身份选择已注册名称并排除冲突，不改写用户已有的显式引用。补全条目、名称索引和可感知的补丁内容使用同一份缓存。原版 `DataPatcher.apply` 会向加载器追加内容，`unapply` 会换回副本。加载器身份、六类内容数量或语言变化时重建索引，因此条目数量相同的两张地图也能切换。

`LiteralParse` 识别数据补丁名称，供短路条件和恢复谓词使用。`TsCatalog.dataPatchEnd` 在 Expr 和代码视图中区分成员、显式常量及数字减法。函数展开和重命名使用同一词法边界，避免把名称的一段当作局部变量。生成的程序只使用原版操作数与指令，世界处理器权限不变。

### 内存对象存储（上游 #12459，fac33d08d）

- **上游变化**：`MemoryBlock` 改为双数组（数字数组 + 对象数组 + 哨兵），logic 的 `read` / `write` 可存取对象（单位、方块等）；存档经 `TypeIO.writeObject` 序列化并带 version 迁移（旧存档全按数字读回）。**行为变化：越界 `read` 从返回 NaN 改为返回 null**。2026-09-09 的 Anuken/Mindustry master 已落地：`MemoryBuild.read` 越界走 `output.setobj(null)`。
- **影响/风险**：v155.4 / v159.7 的内存 cell 只存数字、越界 `read` 返回 NaN，LogicSugar 的产物与测试目前都建立在这套语义上。栈/队列/双端队列的空 pop/peek 用越界 `read` 地址 −1 作为 NaN 哨兵，因此在已含 #12459 的 BE/master 上会读回 **null** 而不是 NaN；哈希表/集合的空槽仍靠 `op div 0 0` 写出 NaN 再用 `strictEqual` 判定，不受越界语义影响。`MlogLint` 当前只做 token 形状检查、不涉及内存语义。
- **适配动作**：v160.1 已确定含 #12459；空容器哨兵改为不依赖越界 `read`（例如 `op div 0 0`），并为 `MlogLint` 引入按版本分叉的越界语义。空槽判定保持 `strictEqual`，不要改成 `equal`。

### 本批功能与 BE 新 logic（deque / uset / 数组算法 / 撤销）

- **结论**：不依赖 BE 新增 opcode。声明卡与 bulk 运算仍降级为 `read`/`write`/`op`/`jump`/`funccall`；撤销/重做只改编辑器内存里的 sugar 文本，保存产物不变。结构卡文案走 `logicsugar.*`，原版菜单按 `logiclocalization` 使用 `localizedName()` / `statementKey()`。
- **本地化**：上游 `LStatement.statementKey()` 默认是 `typeName().toLowerCase()`；数据声明卡的 `typeName()` 是 token，因此键是 `instruction.deque` / `instruction.uset` 等，而不是类名 `dequedecl`。集合声明 token 必须是 `uset`，避免与原版 opcode `set` 冲突。
- **适配动作**：现在无需为这些功能分叉 v159.7 / v160 API。Sugar 自有卡片继续用 `name()`；原版语句菜单按 `localizedName()` / `statementKey()` 搜索与显示。bundle 同时保留 `instruction.<token>` 与旧的 `instruction.*decl` 别名。bump `minGameVersion` 时按上一节复查 MemoryBlock 对象存储即可。

### LAccess cleanup（b9189a5570 + 023a4ff1）

- **上游变化**：`LAccess.isPrivileged()` 方法删除，改为公共字段 `privileged`；可传感列表拆为普通 `senseable` 与特权 `senseablePrivileged`。
- **影响/风险**：`ExprCompiler` 不直接链接新增字段，而是反射读取 `senseablePrivileged`；旧版没有该字段时回退到完整 `senseable`，避免最低版本链接失败。编译上下文按当前处理器的 privileged 状态安装并在 `finally` 恢复。
- **适配动作**：新增或变更传感器列表时继续通过反射探测并保留旧版回退；运行 `v160SensorAccessTest` 与 `crossLoaderTest`。

### 新逻辑规则与 marker 控制

- **上游变化**：新增规则 `unitLight`（`set rule unitLight <bool>`，`LogicRule.unitLight`），开关单位灯光；marker 新增 `light` 控制（`LMarkerControl.light`）；world/minimap 的参数标签 "true/false" 改名 "truefalse"（纯 UI bundle key 变化）。
- **影响/风险**：均为新增枚举项/规则项，不改既有 opcode 与线格式；`truefalse` 改名只影响上游自身 UI 文案。Sugar 保存产物是原版可解析的 mlog，这类新字面量经原版 parse/save 往返即可携带。
- **适配动作**：现在无需改动；升级后新规则与新 marker 控制自动可用。

### 逻辑语句本地化（上游 #12158 + #12569）

- **上游变化**：新增设置 `logiclocalization`（默认开）；`LStatement` 增加 `bundle()` / `localizedName()` / `statementKey()`，卡片标题、语句菜单与搜索文案走 bundle，约定键 `instruction.<statementKey小写>`。
- **影响/风险**：LogicSugar 卡片标题跟随同一个 `logiclocalization` 开关；不再维护重复的 `logicsugar.localizeCards`。原生语句菜单搜索使用 `localizedName()`，提示键使用 `statementKey()`，Sugar 自有文案仍走 `logicsugar.*` bundle 键。
- **适配动作**：保持 `instruction.<statementKey小写>` 键名约定一致，升级时复查上游方法签名与菜单搜索行为。

### 语句卡片自动换行（上游 v160）

- **上游变化**：`LStatement.useWrapping()` 默认返回 `true`，`LCanvas` 对启用的语句使用 `WrapTable`；紧凑布局查询从 `useRows()` 迁移为 `isCompact()`。
- **影响/风险**：`WrapTable` 不保证显式 `row()`、`grow` 或 `colspan` 与普通 `Table` 相同。LogicSugar 的结构化卡片统一继承 `SugarStatement.useWrapping() == false`，保留自有行布局；`ExprStatement` 同样 opt-out。`ForBegin` 在自身普通表格内部按新版 `isCompact()`/旧版 `useRows()` 选择布局，两个方法均通过反射探测，失败时按上游宽度阈值回退。
- **适配动作**：新卡片默认继承 opt-out；只有完全由原子控件组成并验证过 `WrapTable` 行为的卡片才显式 opt-in。

### 字符串转义与图标预览

- **适用范围**：`EscapePreview` 是只读浮层，只观察当前聚焦且仍在 Sugar 画布内的 `TextField`；仅接受完整 quoted mlog token，因此不会把变量名或表达式误报为字符串。浮层显示的是游戏要渲染的那段文本，`print` 输出与留言板走的正是同样两步（转义 → 图标）。
- **解码规则**：严格匹配上游的 `\\n`、`\\"`、`\\\\`、`\\uXXXX`；未知转义原样保留，坏的四位 Unicode 转义显示错误，Unicode 按 UTF-16 code unit 追加。现代能力通过反射实际调用运行时 `LAssembler.unescape` 探测，而不是只检测方法存在。
- **图标替换**：直接调游戏自己的 `UI.formatIcons`（`LExecutor` 打印、`MessageBlock` 渲染用的同一条），所以 `:name:` 的解析宽度与游戏一致（只认前导冒号，`x:duo` 也命中），不做更严的语法；图标名不存在时游戏原样保留，预览也就不弹层。
- **必须去引号后再替换**：外层引号只是源 token 的外壳（预览显示时才加回去），游戏拿到的是内部正文。头一版实现把带引号的 token 交给 `formatIcons`，末尾图标名会多出一个闭引号而解不出来（`"x:duo"` 在游戏里正常、预览里不显示），与游戏渲染不一致——自测的 `x:name` 用例就是这条。
- **前缀与状态**：只有图标命中时用 `logicsugar.icons.preview`（“图标预览”），含转义时用 `logicsugar.escape.preview`（键与回退文案由 `EscapePreview.previewPrefix` 这个纯函数给出，`escapePreviewTest` 连同两个键一起钉住，而不是只活在标签代码里）；`\\uXXXX` 在当前版本不支持时仍是橙色的 unsupported 提示，但文本里已替换出的图标照常显示。图标字形来自游戏字体，无需 mod 侧绘制。
- **浮层限制**：预览不改写源文本、不参与卡片布局；单行显示且超 48 字符截断；滚动窗内无完整位置时隐藏，失焦、字段/画布不可见或画布销毁时清理。

### 无新 opcode 与逻辑显示器修复

- **上游变化**：`LogicIO` 无改动（无新 opcode）；`logicids.dat` 仅新增 target-dummy 方块条目（既有内容逻辑 ID 的稳定映射不受影响）；逻辑显示器修复：拼接大屏统一 `rootDisplay.buffer`（#12514）、图源屏强制刷新（#12418）。
- **影响/风险**：线格式稳定，Sugar 载体、反编译器与调试行直通（`SugarDebugLines`）均不受影响。
- **适配动作**：无需动作。

### 升级 checklist

bump 到新上游版本时按序执行：

1. `build.gradle` bump `mindustryVersion`，同步 CI 检出的 Mindustry 固定 commit 与 [development.md](development.md) / [release.md](release.md) 的版本表述；按需 bump `mod.json` 的 `minGameVersion`。
2. 在 `Mindustry-master` 工作区重建配套 `Mindustry.jar`（`desktop:dist`，需配套 Arc 检出）。
3. `./gradlew check` 全绿；重点盯 `crossLoaderTest`（跨类加载器访问模式）、`lintTest`、`debugPassthroughTest`（调试行线格式与 1000 条预算钉）。
4. 逐条核对上文各节标记为「升级时做」的适配动作：MlogLint 内存/越界语义按新版本分叉、`instruction.*` 键与上游 `statementKey()` 约定仍对齐、上游成员签名变化未破坏既有反射目标。
5. 按 [testing.md](testing.md) 的手测清单上游戏验证（卡片渲染、本地化开关），并按工作区默认模式产出 `构建/LogicSugar/LogicSugar-dev.jar` 做本地确认。

## 目录速查

```text
src/logicsugar/           模组侧：入口与编辑器所有权判定（LogicSugarMod）、设置、函数库、FunctionLibraryDialog
src/logicsugar/assist/    编辑器辅助：BoxSelect、StatementClipboard、JumpLineColor、VarDisplayFilter、MlogLint、
                          VarClipboard、TextWrap/SugarTooltip、UnitFlags、EditHistory、InstructionBudget
src/logicsugar/assist/expr/  表达式子系统：ExprCompiler、ExprStatement、ExpressionEditor、ExprTextImport、ExprHook、
                          ArrayRegistry、SpanAccess、SugarConstants、UnitIntrinsics、ShortCircuitCompiler、ExprIntrinsics 与各 *Intrinsics
src/logicsugar/assist/data/  数据子系统：DataModule/DataModules/DataDeclaration/DataCallStatement 框架（含 paletteColumn 栏位查询）+
                          ArrayBulkModule、RecordModule、ContainerModule、BitsetModule、MapModule、SetModule、ListHeapModule、ChainModule
src/logicsugar/assist/PaletteCustomization*.java 积木选板自定义排序与增删持久化及弹窗
src/logicsugar/assist/autocomplete/ 编辑器自动补全与移动端字段输入：CompletionItem、CaretContext、ProgramSymbolIndex、CompletionEngine、AutocompleteController、BlockFieldValidator、MobileBlockFieldDialog
src/mindustry/logic/      与游戏同包名的扩展层：SugarCompiler、SugarDecompiler、SugarStatements、SugarDebugLines、
                          SugarCanvas、SugarLogicDialog、SugarCoexist、SugarFunctions、
                          RecoveryPredicate、MlogCFG
test/                     与 src 同构的 main() 式自测（无 JUnit）
assets/bundles/           bundle.properties / bundle_zh_CN / bundle_zh_TW（用户可见文案）
```

注意源码目录是非标准布局：Gradle `sourceSets` 直接把 `src/`、`test/` 当根目录，没有 `src/main/java` 层级。

## 设计约束（务必保持）

- **兼容底线（项目所有者明文要求）：多人联机环境下必须兼容原版客户端**——保存到处理器的代码在任何原版客户端上都要能解析、能运行，优先级高于一切新功能。调试类功能（目前是 AssertEmit=emit）只在单机/编辑器（`!Vars.net.active()`）生效，联机会话一律回落原版行为，门禁在代码层强制（`SugarCompiler.currentAssertEmit`）。不提供改变处理器指令预算的能力：指令上限覆盖曾试做后被移除（处理器保存产物恒 ≤1000 条是硬不变式）。全局函数库文件 `functions.txt` 不是处理器产物，另有 `SugarFunctions.libraryInstructionLimit`（当前 10000 条语句）上限，见"函数与全局函数库"。残余风险：单机创建的调试构建若分享到多人环境，原版客户端仍会静默降级，代码无法阻止分享，只能靠设置描述与文档讲清。
- 用户可见文案一律走 `logicsugar.*` bundle key，不硬编码。
- 受保护游戏成员访问只走子类实例方法或反射（见上），静态辅助代码只用 public 游戏 API。
- 反编译恢复必须留在重编译/规范化流比对门后，失败方向是"多显示原版代码"。
- **新功能必须考虑重建**：会进存档的语法/卡片/注入函数，要能走载体还原（声明卡只活在 Sugar 源码里），或说明推断路径做不到、重开只显示原版。`destIndex` 是跳转注释，不以它为结构的唯一真相。
- 上游 API 依赖尽量做成可降级：核心路径硬反射，外围功能 optional 反射。

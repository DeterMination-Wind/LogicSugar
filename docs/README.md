# LogicSugar 文档

LogicSugar 的分类文档。文档以中文为主，功能名保留英文本名（`ifbegin` / `ExprCompiler` / `SugarDecompiler` 等），便于与代码和编辑器界面对照。

## 从哪里开始

| 你是 | 从这里开始 |
| --- | --- |
| 玩家 | [README_zh.md](../README_zh.md)（功能与安装说明） |
| 想了解 LogicSugar 怎么组织的人 | [架构总览](architecture.md) |
| 想学进阶玩法 | [中文教程](tutorials/README.md) / [English tutorial](tutorials/en/README.md)（每章一个主题：数据结构、单位控制、单位分类；含声明卡或卡片字段、函数表、转译、复杂度或预算、使用须知） |
| 想改 LogicSugar 代码 | [开发指南](development.md) 与[架构总览](architecture.md) |
| 改动需要验证 | [测试指南](testing.md) |
| 想知道 v5 的值 / 失败 / 版本语义 | [v5 API 契约](api-v5.md) |
| 想查阅完整词法、文法与 ABI 定义 | [语言规范](spec.md) |
| 准备发版 | [版本与发布](release.md) |
| 遇到不认识的词 | [术语表](glossary.md) |

## 文档地图

```text
docs/
|-- README.md            本页：文档导航
|-- tutorials/           进阶教程：中文在根目录, English 在 en/（每章一个主题，含数据结构、单位控制与单位分类）
|-- architecture.md      架构总览：双形态、编译器、重建（载体/反编译）、表达式子系统、数据子系统、使用统计（本地哈希标识）与反馈、跨类加载器约束、上游版本适配笔记
|-- reconstruction.md    重建规则：载体还原、反编译推断、raw/stride、unit-control、span/getter 折叠、Expr 卡持久化
|-- upstream.md          上游基线：Mlog Dev Tools 解耦决定、文本直通边界、历史线格式例外
|-- development.md       开发指南：环境、构建命令、代码风格、调试建议
|-- release.md           版本与发布：版本号体系、构建产物链、Release 资产安全
|-- testing.md           测试指南：JavaExec 自测任务、新增测试约定、手测清单
|-- api-v5.md           v5 API 契约：logic-sugar-v2 标记、set 值拷贝、失败 -1、无结果卡、函数返回声明、老存档兼容
|-- spec.md              语言规范：词法、控制流、Expr/exprsc 文法、数据内存布局、v5 ABI 与重建契约
`-- glossary.md          术语表
```

## 相关文件

- [README.md](../README.md) / [README_zh.md](../README_zh.md)：面向玩家的功能与安装说明（英文 / 中文）。
- [AGENTS.md](../AGENTS.md)：根路由与硬约束（重建完成定义、多人兼容底线、构建入口）。
- 模块 AGENTS：[mindustry/logic](../src/mindustry/logic/AGENTS.md)、[assist/expr](../src/logicsugar/assist/expr/AGENTS.md)、[assist/data](../src/logicsugar/assist/data/AGENTS.md)。
- [重建规则](reconstruction.md) / [上游基线](upstream.md)：从原版 mlog 恢复的完整约束 / MDT 解耦后的直通边界与线格式例外。
- [mod.json](../mod.json)：模组描述符（入口 `logicsugar.LogicSugarMod`、最低 Mindustry `v160.1`）。
- [build.gradle](../build.gradle)：编译依赖、自测任务（清单以 `check.dependsOn` 为准）与 Android 打包管线的唯一事实来源。
- 发布说明：每个版本的双语（中文/English）正文随 GitHub Release 发布，仓库不再保留副本；写作范式见 [版本与发布](release.md)。

## 维护约定

- 架构文档描述"怎么实现"，README 描述"用"。同一主题两边都出现时，README 从玩家操作视角写，架构文档从代码结构写。
- 实现与命令事实以代码、`build.gradle`、docs 为准；AGENTS 只约束代理行为与流程，发现文档过时同步修正。
- AGENTS 写路由、硬约束与本作用域操作规则，不复制 docs 长文；根 ≤100 行、模块 ≤100 行。实现叙述以 docs/代码为准。
- 自测任务名以 `build.gradle` 为准；新增或删除任务后必须更新 [测试指南](testing.md) 的任务表。
- 版本相关数字（当前版本号、产物文件名）以 `build.gradle` 与 `mod.json` 为准，文档只写规则不写快照，避免过期。

# Compiler Sugar, IDE Tools & Compatibility

Big features grab headlines, but day-to-day productivity comes from the small things that save instructions and prevent typos. This guide covers V6.0.0's new **compiler sugar** (`const`, `printfmt`, ternary `?:`), **IDE tools** (Expr autocomplete, diagnostics, outline, rename, onboarding quick-reference, unreadable code fallback), and **coexistence with Mlog Dev Tools (MDT) and Foo's Client**.

> 中文版：[../compiler-and-ide.md](../compiler-and-ide.md). Looking for text-based editing? See [Code View (TS / C++ / Python)](code-view.md).

## 1. Three New Sugar Features That Save Instructions Immediately

- **Compile-time Constants (`const`)**: `const LIMIT 10` emits **zero runtime instructions**—`ConstRegistry` inlines `10` directly into expressions and conditions. Do not try to reassign a `const`.
- **Template Formatting (`printfmt`)**: `printfmt "HP: {hp} / {maxHp}"` expands at compile time into vanilla `print` instructions with zero runtime parsing cost. Escape literal braces with `{{` / `}}`. Everything else follows vanilla string rules verbatim: a backslash is written once (`printfmt "C:\{dir}"` prints `C:\7`—do **not** double it, that prints two backslashes), and a newline becomes `\n`, the only sequence the vanilla assembler undoes. Vanilla mlog strings have no escapes at all, so a template cannot carry a literal `"` (type `~q` in the card; compiling it reports that the literal is not representable).
- **Ternary Operator (`?:`)**: `tier = hp > 500 ? 2 : 1` lowers to Mindustry `v160`'s native `select` instruction—faster and more compact than `if`/`else` jumps.

## 2. IDE Tools, Onboarding & Safe Fallback

- **Expr Autocomplete & Cached Instruction Budget** (`AutocompleteController`, `InstructionBudget`): Suggests declared variables, arrays, functions, and `@` built-ins as you type while keeping large canvases smooth.
- **Program Diagnostics, Outline & Symbol Refactor** (`ProgramDiagnostics`, `ProgramOutline`, `SymbolRefactor`): Catches uninitialized `map`/`uset`/`chain` containers, undefined calls, and invalid concurrency blocks; lets you jump via Outline and rename symbols safely across the whole program.
- **Starter Hints & Quick Reference Drawer** (`FirstAddHintBar`, `QuickRefDrawer`, `MiniBlockPreview`): First-time cards show a lightweight hint bar linked to an interactive mini-block preview with one-click example insertion (in Blocks Mode). You can toggle hints anytime in `Settings -> Logic Sugar`.
- **Graceful Unreadable Code Fallback** (`SugarDecompiler.openableSource`): Processors modified by external tools or containing corrupted Sugar metadata open safely in compiled form with a clear notice instead of crashing.

## 3. Coexistence with Mlog Dev Tools (MDT) & Foo's Client

### Mlog Dev Tools (MDT)

| Capability | LogicSugar V6.0.0 Behavior | Takeaway |
| --- | --- | --- |
| **Instruction Budget** | Even when MDT raises `LExecutor.maxInstructions` to `5000`, LogicSugar pins saved code to the vanilla `1,000`-instruction cap (`InstructionBudget.vanillaLimit()`) | Schematics remain 100% safe for vanilla/multiplayer clients |
| **Debug Statements** | All 13 MDT debug shapes (`assert`, `log`, `breakpoint`, `profile`, `watch`, etc.) round-trip losslessly across Blocks and TS/C++/Python Code View via `SugarDebugLines` | Toggle **Debug Build** in Settings to keep debug lines during dev or strip them for clean release builds |
| **Coexistence & Version** | Recommended with **MDT ≥ 0.12.3**; never steals MDT's own card registrations | Configure editor priority under **Logic editor conflict** in Settings |

### Foo's Client

`ClientCompat` dynamically detects Foo's Client `JumpButton` and `JumpCurve` signatures via reflection so LogicSugar loads cleanly without cross-loader errors.

> **Back to index**: Return to the [LogicSugar Advanced Tutorials](README.md) to browse all data-structure guides.

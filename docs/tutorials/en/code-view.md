# Code View

If you have ever written a 40-line Mindustry processor and felt your wrist complain from dragging cards up and down just to rename one variable, V6.0.0's **Code View** is built for you. Inside the native `SugarLogicDialog`, you can toggle seamlessly between **Blocks Mode** and a real text-based code editor—with your choice of **TypeScript**, **C++**, or **Python** syntax styles. In this guide, we walk through switching modes and language styles, comparing all three syntaxes side by side, using autocomplete and live diagnostics, and understanding how advanced cards and MDT debug lines round-trip without losing a single instruction.

> 中文版：[../code-view.md](../code-view.md). New to LogicSugar declarations and the 1,000-instruction budget? Start with [README.md](README.md) first.

## Switching Modes & Language Styles

Keep one core mental model in mind: **Code View is not a separate runtime language—it is a lossless text skin over the exact same LogicSugar program.** Whether you drag blocks or type TS / C++ / Python, `TsBridge` converts cleanly to and from Sugar source, which compiles down to 100% vanilla-compatible `mlog` under the strict `1,000`-instruction vanilla cap.

![Blocks Mode with Code View switcher](../images/v6.0.0/en/01_blocks_mode.png)

Open any logic processor and look at the top-left segmented toggle (`[Blocks | Code View]`):

- **On-the-fly style switching**: Inside Code View, click the language button (`TS` by default) to cycle `TS` → `C++` → `Python` and **instantly re-render the current program in that style**.
- **Persistent defaults**: Go to `Settings -> Logic Sugar` (also mirrored in Neon's unified settings) to set **Default Logic Editor Mode** (`logicsugar.editorDefaultMode`) and **Code View Language Style** (`logicsugar.codeStyle`).

![Logic Sugar V6.0.0 Code View settings](../images/v6.0.0/en/09_settings_v6.png)

> Tip: For anything over 20 lines or heavy formula editing, **prefer** Code View; when learning an unfamiliar declaration card, drop it in Blocks Mode first and flip to Code View to see its exact textual shape.

> **Expressions and temporary variables**: Multi-instruction expressions written in Code View—such as `enable = (flags & bit) != 0`, `x = a || b`, a complex ternary `x = a > 0 ? b + 1 : c - 1`, an `if (u.health > 0)` condition, or `return (flags & bit) != 0`—round-trip as Expr expression cards, `expr`-mode conditions, or Return expressions. Switching to Blocks and back keeps the original expression instead of expanding it into `_tmp0` / `_t0` temporaries, and `if` conditions are no longer lowered into a `_t0` temp with a vanilla op comparison. Temporaries only appear where the expression language has no direct form (for example a `print(a + b)` argument, `u.within(...)`, or `items.get(...)`); value-returning commands such as `read(...)` and `getlink(...)` fall back to their native command forms instead of becoming uncompilable `expr` conditions (so `if (read(cell1, 0) > 0)` works). Expression cards that depend on declaration context—arrays, matrices, spans, records—render as their expanded physical `read`/`write` code when returning to Code View (for example `x = buf[3]` with `array buf cell1 0 8` displays as `read(cell1, 3)`), so switching back cannot mistake the alias `buf` for the memory block. When Blocks are rendered back to Code View, Sugar expressions are re-emitted with TS/C/Python operator precedence and parentheses where needed (the card text `flags&bit!=0` displays as `(flags & bit) != 0`, `(-a) ^ b` as `(-a) ** b`, `a % b` stays `%`, and `//`/`%%` become `Math.floor`/`Math.emod`), preventing precedence differences from changing semantics; compile-time constants such as `@__EPS__` keep their names and numbers avoid unparseable scientific notation.

## Side-by-Side: TypeScript, C++, and Python

Here is the same runnable program—featuring a `const`, a helper function, a `for` loop, a ternary `?:` check, `printfmt`, unit control, and drawing—in all three styles.

### 1. TypeScript Style (Default)

![TypeScript Code View](../images/v6.0.0/en/02_code_ts.png)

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

### 2. C++ Style

![C++ Code View](../images/v6.0.0/en/03_code_cpp.png)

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

### 3. Python Style

![Python Code View](../images/v6.0.0/en/04_code_python.png)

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

### Quick Syntax Comparison

| Construct | TypeScript (`TS`) | C++ (`C++`) | Python (`Python`) |
| --- | --- | --- | --- |
| Comment | `// line` | `// line` | `# line` |
| Function | `function f(a, b): any { ... }` | `auto f(auto a, auto b) { ... }` | `def f(a, b):` + indent |
| Variable | `let x = 0;` | `auto x = 0;` / `int x = 0;` | `x = 0` |
| Booleans / Null | `true` / `false` / `null` | `true` / `false` / `null` | `True` / `False` / `None` |
| Logical ops | `&&` / `\|\|` / `!` | `&&` / `\|\|` / `!` | `and` / `or` / `not` |
| Counting loop | `for (let i = 0; i < 5; i++) { ... }` | `for (int i = 0; i < 5; i++) { ... }` | `for i in range(0, 5):` |
| Iterate links | `for (const link of iterlinks()) { ... }` | `for (auto link : iterlinks()) { ... }` | `for link in iterlinks():` |
| Filtered links | — | — | `for link in iterlinks() if (link.type != @switch):` |
| Multi-return unpack | `[x, y, found] = ulocate.ore(@copper);` | `auto [x, y, found] = ulocate.ore(@copper);` | `x, y, found = ulocate.ore(@copper)` |
| Branch match | `switch (v) { case 1: ... break; }` | `switch (v) { case 1: ... break; }` | `match v:` / `case 1:` |

> **`iterlinks()`** iterates the processor's links at indexes `0 .. @links - 1` through `getlink`; `null` entries are skipped with a `strictEqual null` guard and `continue`. Python also accepts an inline filter `if <cond>:` on the same line (`where <cond>:` is an equivalent alias, e.g. `for link in iterlinks() if (link.type != @switch):`); the loop body is wrapped in `ifbegin <cond>`, so it runs only when the filter holds. TS/C++ `for..of` does not support this filter clause. It is Code View syntax sugar desugared into the existing `forbegin` + `getlink` + conditional-skip cards, so reopening either Code View or Blocks shows the equivalent plain loop, and older LogicSugar versions can read the save. Links removed across ticks compact `@links` and can shift following elements; the guard only skips null/out-of-range entries.
>
> **`.type` comparisons**: `link.type` returns a content object (such as `@switch`), not a string. `link.type == "switch"` is always `false` at runtime; Code View warns and suggests comparing with `@switch` instead. `type` itself remains usable as a variable name (`type = link.type`); only `type <Identifier> …` is treated as a TS type-alias declaration.

> Warning: **Do not** treat Code View as full Node.js, GCC, or CPython. There are no classes, closures, pointers, or `import` modules. All built-in names (`@thisx`, `@poly`, `ucontrol.approach`, `draw.rect`) intentionally preserve their exact Mindustry / LogicSugar source identifiers.

## Autocomplete, Live Diagnostics & mlog Preview

1. **Autocomplete & Ctrl+Click Guide**: Type `ucontrol.`, `draw.`, `ulocate.`, `Math.`, or press `Ctrl + Space` to open a Mindustry-styled popup with category badges and parameter signatures (`Up/Down`, `Tab`/`Enter`, `Esc`); hold `Ctrl` and left-click any command, keyword, container, or `unitpool` / `flaglayout` symbol (including methods like `squad.bind` and `wf.pack`) to open the right-side language-aware Quick Guide.
2. **Live Diagnostics & Problems Panel**: Writing to a read-only built-in like `@thisx = 10` or mistyping `ucontrol.unknownCmd` immediately flags the gutter and underlines the token; click the error pill in the top bar to open the Problems panel and jump straight to any line.
3. **Vanilla mlog Preview**: Click `mlog` on the top right to inspect the compiled vanilla `mlog` and exact instruction count (`29 / 1,000`) at any time.

![Code View autocomplete popup](../images/v6.0.0/en/05_autocomplete.png)

![Code View live diagnostics and Problems panel](../images/v6.0.0/en/06_diagnostics.png)

![Compiled vanilla mlog preview](../images/v6.0.0/en/07_mlog_preview.png)

### Access map data patch content

On a map with a data patch, type `@dp-` in code view or a block field to find items, liquids, blocks, unit types and weather. For status effects, type `@status-dp-` on 160.7 and 160.8, or `@dp-` on 160.4. You can also search by typing `@` followed by a localized name. Completion inserts the internal name used by the game.

This example assumes the map adds an item called `ore`, a liquid called `brine`, a unit type called `drone` and a status called `frost`. Link the vault and tank, bind a unit and substitute the names offered on your map.

```ts
let ore = vault1.@dp-ore;
let brine = tank1.dp-brine;
let isDrone = @unit.type == @dp-drone;
let seconds = @unit.@status-dp-frost;
```

On a unit that carries payloads, `@unit.dp-drone` counts drones in its payload. Use the `@unit.type` comparison above to check the bound unit’s type. A world processor can check weather with `let active = weathersense(@dp-dust);`. A shared schematic needs the same content on the destination map.

### Common Pitfalls

- **Switching back to Blocks with errors**: The editor will never silently wipe your blocks—if there is a syntax/semantic error, it prompts you either to stay and fix it or explicitly discard code edits.
- **Unicode identifiers & Mindustry color tags**: Non-ASCII identifiers (including Chinese variable names with live autocomplete) and literal color tags like `print("[red]Alert![]")` render safely without eating markup or crashing.
- **Standalone comments**: Because mlog only stores full-line comments, trailing inline comments after code emit a warning so you know to put preserved comments on their own line.
- **Python indentation**: Use consistent spaces (2 or 4) and write `pass` for empty blocks; **do not** mix tabs and spaces.

## Lossless Passthrough: `__raw(...)` & `__debug(...)`

Built-in LogicSugar constructs (`const`, `array`/`matrix`/`span`, `unitpool`/`flaglayout`, `select`, and multithread blocks `workers`/`shared`/`pforbegin`/`workerbegin`/`offloaddef`/`asynccall`/`await`) all round-trip natively across TS, C++, and Python with **zero `__raw()`**. Only unknown third-party mod opcodes fall back to `__raw("...")`, while **Mlog Dev Tools (MDT)** debug lines (`assert`, `log`, `breakpoint`, `profile`, `watch`) round-trip inside `__debug("...")`.

### Editor Enhancements
- **Persistent drafts (`TsDraftStore`)**: Save work-in-progress code with syntax errors to `Core.settings` (per processor or library, 32-entry LRU) and auto-restore on reopen.
- **Bracket matching & block vertical guides**: Highlights matching `()` / `{}` / `[]` (skipping strings/comments, rejecting interleaved mismatches) and draws vertical scope guides for Python indentation blocks and TS/C++ brace blocks with customizable colors in the editor More menu.
- **Auto-scroll to cursor line on Blocks switch**: Switching from Code View back to Blocks automatically scrolls the block canvas to the statement matching your current cursor line via `TsSourceMap`.
- **Find & Replace (`Ctrl + F` / `Ctrl + H`)**: Search bar includes a collapsible Replace row (`Replace` / `All`) with literal matching, mobile inline IME support, and full single-step undo.
- **Accurate recursion diagnostics & Python parity**: Direct/indirect recursion is flagged on the exact call line (with an indentation hint in Python mode); Python supports `goto`, `is`/`is not`, `range(init, cmp + 1, step)` for `<=`, and hyphenated identifiers/labels.

## Summary & Next Step

You can now switch freely between Blocks and TS / C++ / Python Code View with live autocomplete, diagnostics, and vanilla `mlog` preview.

> **Next**: Ready to run logic across multiple linked processors at once? Head over to [Multi-Processor Concurrency](multithread.md).

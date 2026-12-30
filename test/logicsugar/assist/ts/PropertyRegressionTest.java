package logicsugar.assist.ts;

import logicsugar.assist.autocomplete.BlockFieldValidator;
import logicsugar.assist.autocomplete.CaretContext;
import logicsugar.assist.autocomplete.CompletionEngine;
import logicsugar.assist.autocomplete.CompletionItem;
import arc.Core;
import arc.graphics.Color;
import arc.graphics.g2d.Font;
import arc.input.KeyCode;
import arc.scene.Element;
import arc.scene.Scene;
import arc.scene.event.InputEvent;
import arc.scene.style.Drawable;
import arc.scene.style.TextureRegionDrawable;
import arc.scene.ui.Dialog;
import arc.scene.ui.ImageButton;
import arc.scene.ui.Label;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.TextButton;
import arc.scene.ui.TextField;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Table;
import arc.util.viewport.ScreenViewport;
import logicsugar.assist.autocomplete.MobileBlockFieldDialog;
import logicsugar.assist.autocomplete.ProgramSymbolIndex;
import mindustry.Vars;
import mindustry.gen.Icon;
import mindustry.gen.Tex;
import mindustry.ui.Fonts;
import mindustry.ui.Styles;
import logicsugar.assist.data.DataModules;
import logicsugar.assist.SymbolRefactor;
import logicsugar.assist.VarDisplayFilter;
import logicsugar.assist.expr.ExprCompiler;
import logicsugar.assist.expr.UnitPoolRegistry;
import mindustry.logic.GlobalVars;
import mindustry.logic.LAssembler;
import mindustry.logic.LExecutor;
import logicsugar.assist.ts.ui.CodeTextArea;
import mindustry.logic.LStatement;
import mindustry.logic.LStatements.OperationStatement;
import mindustry.logic.LStatements.ReadStatement;
import mindustry.logic.LStatements.SensorStatement;
import mindustry.logic.LStatements.SetStatement;
import mindustry.logic.SugarCompiler;
import mindustry.logic.SugarDecompiler;
import mindustry.logic.SugarFunctions;
import mindustry.logic.SugarLogicDialog;
import mindustry.logic.SugarStatements;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Deterministic property-based regression suite covering every bug fixed and feature added:
 * <ol>
 *   <li>Carrier backward compatibility across pre-1730, 1730 (guarded bottom loops, no if-fold), and current compilers.</li>
 *   <li>{@code __ls_*} & {@code _0.._9} temp sanitization + EOF jump label generation without {@code __raw()}.</li>
 *   <li>Zero-arg void function round-trip bijection (never injects {@code (0)}).</li>
 *   <li>AST direct & indirect recursion detection at exact call-site line + Python indentation hint.</li>
 *   <li>{@code if} + single {@code continue}/{@code break} single-jump folding across all {@code ConditionOp}s.</li>
 *   <li>Bracket pair matching: symmetry, typed-stack rejection of interleaved mismatches, string/comment immunity.</li>
 *   <li>Block vertical guides: exact nesting count, unique active innermost block, monotone indentation.</li>
 *   <li>{@code unitpool} + {@code flaglayout} + {@code span} round-trip bijection, 53-bit/15-digit limits, and NaN-safe dispatch.</li>
 * </ol>
 */
public final class PropertyRegressionTest{
    private static final long SEED = 20261208L;
    private static int totalChecks = 0;

    public static void main(String[] args){
        SugarStatements.installParsers();
        DataModules.registerParsers();

        Random rng = new Random(SEED);
        prop1CarrierCompatAcrossGenerations(rng);
        prop2TempSanitizationAndEofJump(rng);
        prop3ZeroArgFunctionRoundTrip(rng);
        prop4RecursionExactLineAndPyHint(rng);
        prop5IfSingleJumpFolding(rng);
        prop6BracketMatchingSymmetryAndTypedStack(rng);
        prop7BlockGuidesNestingAndActiveUniqueness(rng);
        prop8UnitPoolFlagLayoutAndSpanInvariants(rng);
        prop9CodeToBlockScrollMapping(rng);
        prop10BlockFieldHyphenatedVarAutocomplete(rng);
        prop11JumpLabelPersistenceAndEofBoundary(rng);
        prop12UntouchedExitNoRerun(rng);
        prop13CodeViewHyphenatedCompletionAndMathTempDedup(rng);
        prop14DynamicStatementRebuildMobileFieldHook(rng);
        prop15NullCodeSafety();
        prop16HyphenatedVarsInConditionsAndExpressions(rng);
        prop17MathEmodLognIdivAndHyphenFloorDiv(rng);
        prop18LogicalOrAndSelectThreeLineOptimization(rng);
        prop19ForceRestartNeverSkipped(rng);
        prop20UnitPoolOpPopupListSelector();
        prop21MobileFieldDialogBottomTapNeverCancels(rng);
        prop22UnitPoolSlotVarsVisibleAndFullRange(rng);
        prop23LibraryExpressionCallGraph(rng);
        prop24TypeKeywordAndTypeStringWarning(rng);
        prop25IterLinksDesugarAndRuntime(rng);
        prop26CarrierBudgetFailClosedOrVerified(rng);
        prop27AtBuiltinDirectAssignNoTemp(rng);
        prop28UndoRedoCursorEndOfEdit(rng);
        prop29MultiOperandExprNoTempLeakInCodeView(rng);
        prop30UnknownUnitPoolReportsExactLine(rng);
        prop31MultipleUnmarkedExprChainsFoldWithoutTempLeak(rng);
        prop32CompoundBitwiseAndPowAssignments(rng);
        prop33PythonCondUnaryBangAndStrictEq();
        prop34DiagnosticsExactLineWithFuncDefAndMultiThread(rng);
        prop35Issues45_46_47AndReconstructSetting();
        prop36UnitPoolInlineJumpTable();
        prop37AuditEdgeCases();

        System.out.println("PropertyRegressionTest passed (" + totalChecks + " randomized property checks).");
    }

    /** Property 1: Processors saved under pre-1730, 1730, or current compiler MUST ALL pass verifyRestore(). */
    private static void prop1CarrierCompatAcrossGenerations(Random rng){
        String[] ops = {"equal", "notEqual", "lessThan", "greaterThan", "strictEqual"};
        String[] actions = {"continue", "break"};
        for(int trial = 0; trial < 30; trial++){
            String op = ops[rng.nextInt(ops.length)];
            String act = actions[rng.nextInt(actions.length)];
            String fnName = (trial % 2 == 0) ? ("fn_" + trial) : ("循环找回_" + trial);
            int bound = 3 + rng.nextInt(20);
            boolean dynamic = rng.nextBoolean();
            String cmp = dynamic ? "n" : Integer.toString(bound);
            String sugar = ""
                + "set n " + bound + "\n"
                + "funcdef " + fnName + " ~ 7\n"
                + "forbegin i 0 1 lessThan " + cmp + " 6\n"
                + "ifbegin @unit " + op + " null 4\n"
                + act + "\n"
                + "blockend\n"
                + "print i\n"
                + "blockend\n"
                + "blockend\n"
                + "funccall " + fnName + " \"\" ~\n"
                + "set @counter 0\n";

            // Generation A: current compiler
            String curCompiled = SugarCompiler.compile(sugar, SugarCompiler.FuncMode.normal);
            checkRestore(curCompiled, "current", trial);

            // Generation B: 1730 compiler (guarded bottom loop + 2-line func prelude, NO if-jump fold)
            boolean prevNoFold = SugarFunctions.enterLegacyNoIfJumpFold(true);
            String v1730Compiled;
            try{
                v1730Compiled = SugarCompiler.compile(sugar, SugarCompiler.FuncMode.normal);
            }finally{
                SugarFunctions.leaveLegacyNoIfJumpFold(prevNoFold);
            }
            checkRestore(v1730Compiled, "1730", trial);

            // Generation C: pre-1730 compiler (legacy 2-jump loop header + 3-line func prelude)
            boolean prevLegacy = SugarFunctions.enterLegacyTwoJumpLoopHeader(true);
            String pre1730Compiled;
            try{
                pre1730Compiled = SugarCompiler.compile(sugar, SugarCompiler.FuncMode.normal);
            }finally{
                SugarFunctions.leaveLegacyTwoJumpLoopHeader(prevLegacy);
            }
            checkRestore(pre1730Compiled, "pre-1730", trial);
        }
    }

    private static void checkRestore(String compiled, String gen, int trial){
        String restored = SugarCompiler.restore(compiled);
        assertTrue(restored != null, gen + " trial " + trial + ": restore() returned null");
        assertTrue(SugarCompiler.verifyRestore(compiled, restored),
            gen + " trial " + trial + ": verifyRestore() failed! (carrier dropped to vanilla)");
        totalChecks++;
    }

    /** Property 2: Any raw __ls_* (ASCII or Unicode) + _0.._9 + EOF jump sanitizes cleanly with 0 errors. */
    private static void prop2TempSanitizationAndEofJump(Random rng){
        String[] names = {"循环找回单位", "helper", "calc_1", "寻路模块", "foo"};
        TsDiagnosticsEngine.AnalysisContext pyCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.PYTHON);
        for(int trial = 0; trial < 30; trial++){
            String fn = names[rng.nextInt(names.length)] + "_" + trial;
            int tmpIdx = rng.nextInt(10);
            int extra = 1 + rng.nextInt(5);
            int eofLine = 2 + extra;
            StringBuilder raw = new StringBuilder();
            raw.append("op add __ls_func_").append(fn).append("_ret @counter 1\n");
            raw.append("jump ").append(eofLine).append(" always x false\n");
            for(int k = 0; k < extra; k++){
                raw.append("set _").append(tmpIdx).append(' ').append(k).append('\n');
            }
            SugarToTs.EmitResult em = TsBridge.sugarToCode(raw.toString(), false, CodeLanguage.PYTHON);
            assertTrue(!em.tsCode.contains("__ls_func_"), "Trial " + trial + ": leaked __ls_func_:\n" + em.tsCode);
            assertTrue(em.tsCode.contains("_ls_func_" + fn + "_ret"), "Trial " + trial + ": missing _ls_func_:\n" + em.tsCode);
            assertTrue(em.tsCode.contains("_tmp" + tmpIdx), "Trial " + trial + ": missing _tmp" + tmpIdx + ":\n" + em.tsCode);
            assertTrue(!em.tsCode.contains("__raw(") && em.tsCode.contains(":L" + eofLine),
                "Trial " + trial + ": EOF jump fell back to __raw:\n" + em.tsCode);
            TsDiagnosticsEngine.FastResult fast = TsDiagnosticsEngine.analyzeFast(em.tsCode, 1L, pyCtx, null);
            assertTrue(!fast.hasErrors(), "Trial " + trial + ": sanitized Python had errors: " + fast.diagnostics);
            totalChecks++;
        }
    }

    /** Property 3: Zero-arg void function calls NEVER inject `(0)` across TS / C++ / Python. */
    private static void prop3ZeroArgFunctionRoundTrip(Random rng){
        String[] prefixes = {"worker", "循环找回", "task_fn", "step_run", "扫描单位"};
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);
        for(int trial = 0; trial < 30; trial++){
            String fn = prefixes[rng.nextInt(prefixes.length)] + "_" + trial;
            CodeLanguage lang = CodeLanguage.values()[trial % 3];
            String src;
            if(lang == CodeLanguage.PYTHON){
                src = "def " + fn + "():\n  print(" + trial + ")\n" + fn + "()\n";
            }else if(lang == CodeLanguage.CPP){
                src = "void " + fn + "() {\n  print(" + trial + ");\n}\n" + fn + "();\n";
            }else{
                src = "function " + fn + "(): void {\n  print(" + trial + ");\n}\n" + fn + "();\n";
            }
            TsDiagnosticsEngine.AnalysisContext aCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, lang);
            TsDiagnosticsEngine.DeepResult res = TsBridge.compile(src, aCtx, cCtx);
            assertTrue(res.canSave(), "Trial " + trial + " (" + lang + ") failed compile: " + res.allDiagnostics);
            for(CodeLanguage target : CodeLanguage.values()){
                SugarToTs.EmitResult back = TsBridge.sugarToCode(res.sugarCode, false, target);
                assertTrue(back.tsCode.contains(fn + "()") && !back.tsCode.contains(fn + "(0)"),
                    "Trial " + trial + " (" + target + ") injected (0):\n" + back.tsCode);
            }
            totalChecks++;
        }
    }

    /** Property 4: Direct & indirect recursion always reports exact call-site line + Python indentation hint. */
    private static void prop4RecursionExactLineAndPyHint(Random rng){
        for(int trial = 0; trial < 30; trial++){
            int padLines = 1 + rng.nextInt(12);
            int expectedLine = 2 + padLines; // line 1: def/function, lines 2..1+pad: body, next: recursive call
            StringBuilder py = new StringBuilder("def rec_" + trial + "():\n");
            for(int k = 0; k < padLines; k++) py.append("  v").append(k).append(" = ").append(k).append('\n');
            py.append("  rec_").append(trial).append("()\n");
            TsDiagnosticsEngine.FastResult pyFast = TsDiagnosticsEngine.analyzeFast(
                py.toString(), 1L, TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.PYTHON), null);
            TsDiagnostic recDiag = findCode(pyFast.diagnostics, "ts.sem.recursion");
            assertTrue(recDiag != null && recDiag.line == expectedLine && "logicsugar.ts.diag.recursion_py".equals(recDiag.bundleKey),
                "Trial " + trial + ": expected Python recursion at line " + expectedLine + ", got: " + pyFast.diagnostics);

            // 3-node indirect cycle in TS
            String tsCycle = "function a" + trial + "() {\n  b" + trial + "();\n}\n"
                + "function b" + trial + "() {\n  c" + trial + "();\n}\n"
                + "function c" + trial + "() {\n  a" + trial + "();\n}\n";
            TsDiagnosticsEngine.FastResult tsFast = TsDiagnosticsEngine.analyzeFast(
                tsCycle, 1L, TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.TS), null);
            int recCount = 0;
            for(TsDiagnostic d : tsFast.diagnostics){
                if("ts.sem.recursion".equals(d.code)) recCount++;
            }
            assertTrue(recCount == 3, "Trial " + trial + ": 3-node cycle must flag all 3 call sites, got " + recCount);
            totalChecks++;
        }
    }

    /** Property 5: if + single continue/break folds to 1 forward jump for all ConditionOps. */
    private static void prop5IfSingleJumpFolding(Random rng){
        String[][] ops = {
            {"==", "equal"}, {"!=", "notEqual"}, {"<", "lessThan"}, {"<=", "lessThanEq"},
            {">", "greaterThan"}, {">=", "greaterThanEq"}, {"===", "strictEqual"}
        };
        TsDiagnosticsEngine.AnalysisContext aCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.TS);
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);
        for(int trial = 0; trial < 35; trial++){
            String[] pair = ops[trial % ops.length];
            String kw = rng.nextBoolean() ? "continue" : "break";
            int rhs = 1 + rng.nextInt(50);
            String src = "for (let i = 0; i < 100; i++) {\n  if (x " + pair[0] + " " + rhs + ") " + kw + ";\n  print(i);\n}\n";
            TsDiagnosticsEngine.DeepResult res = TsBridge.compile(src, aCtx, cCtx);
            assertTrue(res.canSave(), "Trial " + trial + ": compile failed: " + res.allDiagnostics);
            int jumps = 0;
            boolean hasDirect = false;
            for(String line : res.compiledMlog.split("\n")){
                String t = line.trim();
                if(t.startsWith("jump ")){
                    jumps++;
                    if(t.contains(" " + pair[1] + " x " + rhs)) hasDirect = true;
                }
            }
            assertTrue(hasDirect && jumps == 2,
                "Trial " + trial + " (" + pair[1] + " " + kw + "): expected 2 jumps total (1 folded if + 1 for back-edge), got "
                + jumps + ":\n" + res.compiledMlog);
            totalChecks++;
        }
    }

    /** Property 6: Bracket matching symmetry, interleaved mismatch rejection, string/comment immunity. */
    private static void prop6BracketMatchingSymmetryAndTypedStack(Random rng){
        String[] opens = {"(", "{", "["};
        String[] closes = {")", "}", "]"};
        String[] badInterleaved = {"([)]", "{(})", "[{]}", "({[}])", "[(])"};
        for(String bad : badInterleaved){
            TsTokenBuffer tb = new TsTokenBuffer();
            TsLexer.lexInto(bad, tb, new ArrayList<>(), CodeLanguage.TS);
            assertTrue(CodeTextArea.findMatchingBrackets(bad, tb, 1) == null,
                "Interleaved mismatch must return null: " + bad);
            totalChecks++;
        }
        for(int trial = 0; trial < 40; trial++){
            int depth = 1 + rng.nextInt(4);
            int[] kinds = new int[depth];
            StringBuilder sb = new StringBuilder();
            sb.append("let s = \"([{\"; // )]}\n");
            int[] openPos = new int[depth];
            int[] closePos = new int[depth];
            for(int d = 0; d < depth; d++){
                kinds[d] = rng.nextInt(3);
                openPos[d] = sb.length();
                sb.append(opens[kinds[d]]).append("x");
            }
            for(int d = depth - 1; d >= 0; d--){
                sb.append("y");
                closePos[d] = sb.length();
                sb.append(closes[kinds[d]]);
            }
            String src = sb.toString();
            TsTokenBuffer tb = new TsTokenBuffer();
            TsLexer.lexInto(src, tb, new ArrayList<>(), CodeLanguage.TS);
            for(int d = 0; d < depth; d++){
                int[] pOpen = CodeTextArea.findMatchingBrackets(src, tb, openPos[d] + 1);
                int[] pClose = CodeTextArea.findMatchingBrackets(src, tb, closePos[d] + 1);
                assertTrue(pOpen != null && pOpen[0] == openPos[d] && pOpen[1] == closePos[d],
                    "Trial " + trial + " depth " + d + ": open match failed");
                assertTrue(pClose != null && pClose[0] == openPos[d] && pClose[1] == closePos[d],
                    "Trial " + trial + " depth " + d + ": symmetry failed");
            }
            // Bracket inside string literal must not match
            int strBracket = src.indexOf("\"([{") + 1;
            assertTrue(CodeTextArea.findMatchingBrackets(src, tb, strBracket + 1) == null,
                "Trial " + trial + ": string bracket must be ignored");
            totalChecks++;
        }
    }

    /** Property 7: Block guides always match nesting depth with exactly 1 active innermost block. */
    private static void prop7BlockGuidesNestingAndActiveUniqueness(Random rng){
        for(int trial = 0; trial < 30; trial++){
            int depth = 1 + rng.nextInt(4);
            StringBuilder py = new StringBuilder();
            for(int d = 0; d < depth; d++){
                py.append("  ".repeat(d)).append("if a").append(d).append(" > 0:\n");
                if(rng.nextBoolean()) py.append("\n"); // blank line inside block
                if(rng.nextBoolean()) py.append("  ".repeat(d + 1)).append("# note\n");
            }
            int targetOff = py.length() + 2 * depth;
            py.append("  ".repeat(depth)).append("print(1)\n");
            TsTokenBuffer tb = new TsTokenBuffer();
            TsLexer.lexInto(py.toString(), tb, new ArrayList<>(), CodeLanguage.PYTHON);
            List<CodeTextArea.BlockGuide> guides = CodeTextArea.computeBlockGuides(py.toString(), tb, CodeLanguage.PYTHON, targetOff);
            assertTrue(guides.size() == depth, "Trial " + trial + ": expected " + depth + " Python guides, got " + guides.size());
            int active = 0;
            int maxStart = -1;
            int activeStart = -1;
            for(CodeTextArea.BlockGuide g : guides){
                if(g.startLine0 > maxStart) maxStart = g.startLine0;
                if(g.active){ active++; activeStart = g.startLine0; }
            }
            assertTrue(active == 1 && activeStart == maxStart,
                "Trial " + trial + ": innermost block must be uniquely active");
            totalChecks++;
        }
    }

    /** Property 8: UnitPool + FlagLayout + Span limits, NaN-safe dispatch, and 3-language lossless round-trip. */
    private static void prop8UnitPoolFlagLayoutAndSpanInvariants(Random rng){
        TsDiagnosticsEngine.AnalysisContext tsCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.TS);
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);
        for(int trial = 0; trial < 30; trial++){
            int poolSize = 1 + rng.nextInt(10); // covers both <=4 select and >=5 @counter jump table
            boolean dec = rng.nextBoolean();
            int f1 = dec ? (1 + rng.nextInt(5)) : (1 + rng.nextInt(20));
            int f2 = dec ? (1 + rng.nextInt(5)) : (1 + rng.nextInt(20));
            int f3 = dec ? (1 + rng.nextInt(5)) : (1 + rng.nextInt(13));
            String spec = (dec ? "dec " : "") + "owner:" + f1 + ", slot:" + f2 + ", state:" + f3;
            String src = ""
                + "const big = span(\"cell1 + cell2\");\n"
                + "const fl = flaglayout(\"" + spec + "\");\n"
                + "const sq = unitpool(" + poolSize + ");\n"
                + "let idx = 0;\n"
                + "sq.set(idx, @unit);\n"
                + "let f = read(sq, idx);\n"
                + "write(f, sq, idx);\n"
                + "let st = fl.get(@unit, \"state\");\n"
                + "fl.set(@unit, \"state\", 1);\n"
                + "sq.syncTo(big, 0);\n";
            TsDiagnosticsEngine.DeepResult res = TsBridge.compile(src, tsCtx, cCtx);
            assertTrue(res.canSave(), "Trial " + trial + " (size=" + poolSize + ", " + spec + ") failed: " + res.allDiagnostics);
            if(poolSize <= UnitPoolRegistry.SELECT_THRESHOLD){
                assertTrue(res.compiledMlog.contains("select __ls_up_u equal idx 0")
                    && !res.compiledMlog.contains("__ls_up_sq_get:"),
                    "Trial " + trial + ": size<=4 default raw must use branchless select without floor");
            }else{
                assertTrue(!res.compiledMlog.contains("op floor __ls_up_sq_idx")
                    && !res.compiledMlog.contains("_oob")
                    && !res.compiledMlog.contains("set __ls_up_u __ls_up_sq_val")
                    && res.compiledMlog.contains("sensor f __ls_up_sq_val @flag")
                    && res.compiledMlog.contains("op mul __ls_up_sq_idx __ls_up_sq_idx 2")
                    && res.compiledMlog.contains("set @counter __ls_up_sq_ret"),
                    "Trial " + trial + ": size>=5 default raw must use bare @counter jump table with zero temp copy");
            }
            // Exact Sugar IR round-trip bijection across TS / C++ / Python
            for(CodeLanguage lang : CodeLanguage.values()){
                SugarToTs.EmitResult code = TsBridge.sugarToCode(res.sugarCode, false, lang);
                assertTrue(!code.tsCode.contains("__raw("), "Trial " + trial + " (" + lang + ") leaked __raw()");
                TsToSugar.Result back = TsBridge.tsToSugar(code.tsCode, TsDiagnosticsEngine.AnalysisContext.simple(false, lang));
                assertTrue(back.diagnostics.isEmpty()
                    && normalizeSugar(back.sugarCode).equals(normalizeSugar(res.sugarCode)),
                    "Trial " + trial + " (" + lang + ") Sugar round-trip mismatch:\nORIG:\n" + res.sugarCode + "\nBACK:\n" + back.sugarCode);
            }
            totalChecks++;
        }

        // Overflow rejection: >53 binary bits and >15 decimal digits
        for(int over = 54; over <= 60; over++){
            boolean threw = false;
            try{ UnitPoolRegistry.parseFlagLayout("bad", "a:30, b:" + (over - 30)); }
            catch(IllegalArgumentException e){ threw = true; }
            assertTrue(threw, "Binary " + over + " bits must be rejected");
            totalChecks++;
        }
        for(int over = 16; over <= 20; over++){
            boolean threw = false;
            try{ UnitPoolRegistry.parseFlagLayout("bad", "dec a:8, b:" + (over - 8)); }
            catch(IllegalArgumentException e){ threw = true; }
            assertTrue(threw, "Decimal " + over + " digits must be rejected");
            totalChecks++;
        }

        // Dedicated ubind jump table for bind-only unit pools (size >= 5) vs shared get table when mixed or value mode
        for(int sz : new int[]{5, 8, 12}){
            String bindOnlySrc = ""
                + "const sq = unitpool(" + sz + ");\n"
                + "let i = 0;\n"
                + "sq.set(0, @unit);\n"
                + "sq.bind(2);\n"
                + "sq.bind(i);\n";
            TsDiagnosticsEngine.DeepResult bindOnlyRes = TsBridge.compile(bindOnlySrc, tsCtx, cCtx);
            assertTrue(bindOnlyRes.canSave(), "Bind-only unitpool (size=" + sz + ") failed: " + bindOnlyRes.allDiagnostics);
            assertTrue(bindOnlyRes.compiledMlog.contains("ubind __ls_up_sq_2"),
                "Constant bind(2) must lower directly to ubind __ls_up_sq_2");
            assertTrue(bindOnlyRes.compiledMlog.contains("__ls_up_sq_bind:")
                && bindOnlyRes.compiledMlog.contains("ubind __ls_up_sq_0")
                && !bindOnlyRes.compiledMlog.contains("op floor __ls_up_sq_idx")
                && !bindOnlyRes.compiledMlog.contains("_oob")
                && !bindOnlyRes.compiledMlog.contains("__ls_up_sq_get:"),
                "Bind-only size=" + sz + " default raw pool must emit bare dedicated ubind jump table without get table");

            String mixedSrc = ""
                + "const sq = unitpool(" + sz + ");\n"
                + "let i = 0;\n"
                + "let u = sq.get(i);\n"
                + "sq.bind(i);\n";
            TsDiagnosticsEngine.DeepResult mixedRes = TsBridge.compile(mixedSrc, tsCtx, cCtx);
            assertTrue(mixedRes.canSave(), "Mixed unitpool (size=" + sz + ") failed: " + mixedRes.allDiagnostics);
            assertTrue(mixedRes.compiledMlog.contains("__ls_up_sq_get:")
                && mixedRes.compiledMlog.contains("ubind __ls_up_sq_val")
                && !mixedRes.compiledMlog.contains("set __ls_up_u __ls_up_sq_val")
                && !mixedRes.compiledMlog.contains("__ls_up_sq_bind:"),
                "Mixed get+bind size=" + sz + " pool must reuse shared get jump table with direct ubind __ls_up_sq_val");

            // Value mode: always uses shared get jump table and round-trips across all 3 languages
            String valSrc = ""
                + "const regs = unitpool(" + sz + ", \"value\");\n"
                + "let i = 0;\n"
                + "regs.set(i, 42);\n"
                + "let v = regs.get(i);\n";
            TsDiagnosticsEngine.DeepResult valRes = TsBridge.compile(valSrc, tsCtx, cCtx);
            assertTrue(valRes.canSave()
                && valRes.compiledMlog.contains("__ls_up_regs_get:")
                && !valRes.compiledMlog.contains("__ls_up_regs_bind:"),
                "Value mode pool must use shared get jump table:\n" + valRes.compiledMlog);
            for(CodeLanguage lang : CodeLanguage.values()){
                SugarToTs.EmitResult code = TsBridge.sugarToCode(valRes.sugarCode, false, lang);
                assertTrue(!code.tsCode.contains("__raw("), "Value unitpool (" + lang + ") leaked __raw()");
                TsToSugar.Result back = TsBridge.tsToSugar(code.tsCode, TsDiagnosticsEngine.AnalysisContext.simple(false, lang));
                assertTrue(back.diagnostics.isEmpty()
                    && normalizeSugar(back.sugarCode).equals(normalizeSugar(valRes.sugarCode)),
                    "Value unitpool (" + lang + ") round-trip mismatch:\nORIG:\n" + valRes.sugarCode + "\nBACK:\n" + back.sugarCode);
            }

            // Explicit bounds mode: floor + NaN-safe _ok/_oob + ubind null + 3-language round-trip
            String boundedSrc = ""
                + "const sq = unitpool(" + sz + ", \"unit\", \"bounds\");\n"
                + "let i = 0;\n"
                + "sq.set(i, @unit);\n"
                + "sq.bind(i);\n";
            TsDiagnosticsEngine.DeepResult boundedRes = TsBridge.compile(boundedSrc, tsCtx, cCtx);
            assertTrue(boundedRes.canSave(), "Bounded unitpool (size=" + sz + ") failed: " + boundedRes.allDiagnostics);
            assertTrue(boundedRes.compiledMlog.contains("op floor __ls_up_sq_idx")
                && boundedRes.compiledMlog.contains("jump __ls_up_sq_bind_ok greaterThanEq __ls_up_sq_idx 0")
                && boundedRes.compiledMlog.contains("ubind null")
                && boundedRes.compiledMlog.contains("ubind __ls_up_sq_0"),
                "Bounded unitpool must emit floor + NaN-safe bounds checks:\n" + boundedRes.compiledMlog);
            for(CodeLanguage lang : CodeLanguage.values()){
                SugarToTs.EmitResult code = TsBridge.sugarToCode(boundedRes.sugarCode, false, lang);
                assertTrue(!code.tsCode.contains("__raw("), "Bounded unitpool (" + lang + ") leaked __raw()");
                TsToSugar.Result back = TsBridge.tsToSugar(code.tsCode, TsDiagnosticsEngine.AnalysisContext.simple(false, lang));
                assertTrue(back.diagnostics.isEmpty()
                    && normalizeSugar(back.sugarCode).equals(normalizeSugar(boundedRes.sugarCode)),
                    "Bounded unitpool (" + lang + ") round-trip mismatch:\nORIG:\n" + boundedRes.sugarCode + "\nBACK:\n" + back.sugarCode);
            }
            totalChecks += 4;
        }
    }

    /** Property 9: Code-to-block cursor line mapping via TsSourceMap.sugarIndexForTsLine is monotone & handles blank lines. */
    private static void prop9CodeToBlockScrollMapping(Random rng){
        for(int trial = 0; trial < 25; trial++){
            int count = 4 + rng.nextInt(12);
            StringBuilder sugar = new StringBuilder();
            for(int i = 0; i < count; i++){
                sugar.append("set v").append(i).append(' ').append(i).append('\n');
            }
            CodeLanguage lang = CodeLanguage.values()[trial % 3];
            SugarToTs.EmitResult em = TsBridge.sugarToCode(sugar.toString(), false, lang);
            int prevSugar = -1;
            int totalLines = em.tsCode.split("\r?\n", -1).length;
            for(int ln = 1; ln <= totalLines + 2; ln++){
                int mapped = em.sourceMap.sugarIndexForTsLine(ln);
                assertTrue(mapped >= 0 && mapped < count && mapped >= prevSugar,
                    "Trial " + trial + " line " + ln + ": non-monotone or OOB scroll index " + mapped);
                prevSugar = mapped;
            }
            totalChecks++;
        }
    }

    /** Property 10: Block-field autocomplete recognizes hyphenated variable names without breaking Expr subtraction. */
    private static void prop10BlockFieldHyphenatedVarAutocomplete(Random rng){
        String[] heads = {"var", "unit", "pos", "target", "速度", "核心", "my"};
        String[] mids = {"hp", "x", "max", "idx", "状态", "1", "a"};
        String[] tails = {"val", "out", "cur", "2", "上限", "flag"};

        for(int trial = 0; trial < 35; trial++){
            int segs = 2 + rng.nextInt(3); // 2..4 segments
            StringBuilder nameBuf = new StringBuilder(heads[rng.nextInt(heads.length)]);
            for(int s = 1; s < segs; s++){
                nameBuf.append('-');
                String[] pool = (s == segs - 1) ? tails : mids;
                nameBuf.append(pool[rng.nextInt(pool.length)]);
            }
            nameBuf.append('-').append(trial);
            String varName = nameBuf.toString();

            List<LStatement> stmts = new ArrayList<>();
            int kind = trial % 4;
            if(kind == 0){
                SetStatement st = new SetStatement();
                st.to = varName;
                stmts.add(st);
            }else if(kind == 1){
                OperationStatement op = new OperationStatement();
                op.dest = varName;
                stmts.add(op);
            }else if(kind == 2){
                SensorStatement sn = new SensorStatement();
                sn.to = varName;
                stmts.add(sn);
            }else{
                ReadStatement rd = new ReadStatement();
                rd.output = varName;
                stmts.add(rd);
            }
            // Invalid tokens that must NEVER be indexed
            SetStatement negNum = new SetStatement();
            negNum.to = "-" + (10 + rng.nextInt(90));
            stmts.add(negNum);
            SetStatement leadHyphen = new SetStatement();
            leadHyphen.to = "-bad" + trial;
            stmts.add(leadHyphen);

            ProgramSymbolIndex idx = new ProgramSymbolIndex();
            idx.rebuild(stmts, null);
            assertTrue(idx.variables.contains(varName),
                "Trial " + trial + ": ProgramSymbolIndex missed hyphenated var " + varName);
            assertTrue(!idx.variables.contains(negNum.to) && !idx.variables.contains(leadHyphen.to),
                "Trial " + trial + ": ProgramSymbolIndex accepted invalid leading-hyphen token");

            // Test prefixes: right on '-', right after '-', and full name
            int firstDash = varName.indexOf('-');
            String[] prefixes = {
                varName.substring(0, firstDash + 1),
                varName.substring(0, Math.min(varName.length(), firstDash + 2)),
                varName
            };
            for(String pfx : prefixes){
                CaretContext ctx = CaretContext.analyze(pfx, pfx.length(), false);
                assertTrue(ctx.mode == CaretContext.Mode.SYMBOL && ctx.replaceStart == 0 && pfx.equals(ctx.prefix),
                    "Trial " + trial + ": CaretContext broke hyphenated prefix '" + pfx + "' -> " + ctx.prefix + "@" + ctx.replaceStart);
                List<CompletionItem> items = CompletionEngine.complete(ctx, idx, 0, false, false);
                CompletionItem match = null;
                for(CompletionItem it : items){
                    if(varName.equals(it.label)){
                        match = it;
                        break;
                    }
                }
                assertTrue(match != null,
                    "Trial " + trial + ": CompletionEngine missed '" + varName + "' for prefix '" + pfx + "'");
                CompletionItem.ApplyResult applied = match.apply(pfx, pfx.length());
                assertTrue(varName.equals(applied.text),
                    "Trial " + trial + ": apply('" + pfx + "') produced '" + applied.text + "' instead of '" + varName + "'");
            }

            // Negative number in non-Expr field stays NONE
            CaretContext negCtx = CaretContext.analyze(negNum.to, negNum.to.length(), false);
            assertTrue(negCtx.mode == CaretContext.Mode.NONE,
                "Trial " + trial + ": negative number triggered autocomplete: " + negNum.to);

            // Expr mode must still split subtraction a-b while preserving @copper-wall
            String exprText = "lhs_" + trial + "-rhs";
            CaretContext exprCtx = CaretContext.analyze(exprText, exprText.length(), true);
            assertTrue(exprCtx.mode == CaretContext.Mode.SYMBOL && "rhs".equals(exprCtx.prefix)
                && exprCtx.replaceStart == exprText.indexOf('-') + 1,
                "Trial " + trial + ": Expr subtraction broken for " + exprText);
            CaretContext atCtx = CaretContext.analyze("@copper-w", 9, true);
            assertTrue(atCtx.mode == CaretContext.Mode.SYMBOL && atCtx.explicitAt
                && "@copper-w".equals(atCtx.prefix) && atCtx.replaceStart == 0,
                "Trial " + trial + ": Expr @copper-w broken");

            // Validator recognizes hyphenated variable as known symbol
            BlockFieldValidator.ValidationResult vr = BlockFieldValidator.validate(varName, false, false, idx, 0);
            assertTrue(vr.severity == BlockFieldValidator.Severity.OK && "logicsugar.field.val.knownSymbol".equals(vr.messageKey),
                "Trial " + trial + ": BlockFieldValidator failed to recognize " + varName + ": " + vr.messageKey);

            totalChecks++;
        }
    }

    /**
     * Property 11: Custom jump labels (including EOF label at idx == stmtCount) survive clipboard import,
     * compile/reopen, repeated code<->block switches across all 3 languages, and canvas rebuild() guard.
     */
    private static void prop11JumpLabelPersistenceAndEofBoundary(Random rng){
        String[] labelBases = {"loop_start", "done_end", "retry_step", "skip_mid", "跳转入口", "结束退出"};
        for(int trial = 0; trial < 35; trial++){
            int bodyCount = 2 + rng.nextInt(6); // statements before EOF
            // Layout: 0: set a 0, 1: jump <eof> equal a 1, 2..bodyCount: set vk k, total stmtCount = bodyCount + 1
            int stmtCount = bodyCount + 1;
            int midIdx = 1 + rng.nextInt(stmtCount - 1);
            String startLbl = labelBases[rng.nextInt(labelBases.length)] + "_s" + trial;
            String midLbl = labelBases[rng.nextInt(labelBases.length)] + "_m" + trial;
            String eofLbl = labelBases[rng.nextInt(labelBases.length)] + "_e" + trial;

            // 1. Test attachPersistedLabels boundary: 0, midIdx, EOF (stmtCount) kept; -1 and stmtCount+1 dropped
            StringBuilder plain = new StringBuilder();
            plain.append("set a 0\n");
            plain.append("jump ").append(stmtCount).append(" equal a 1\n");
            for(int k = 2; k < stmtCount; k++){
                plain.append("set v").append(k).append(' ').append(k).append('\n');
            }
            Map<Integer, String> labels = new LinkedHashMap<>();
            labels.put(0, startLbl);
            labels.put(midIdx, midLbl);
            labels.put(stmtCount, eofLbl);
            labels.put(-1, "oob_neg");
            labels.put(stmtCount + 1, "oob_hi");

            String persisted = SugarLogicDialog.attachPersistedLabels(plain.toString().trim(), labels);
            Map<Integer, String> extracted = SugarToTs.extractLabelNamesFromImport(persisted);
            assertTrue(startLbl.equals(extracted.get(0)) && midLbl.equals(extracted.get(midIdx))
                && eofLbl.equals(extracted.get(stmtCount)),
                "Trial " + trial + ": attachPersistedLabels dropped valid/EOF label: " + extracted);
            assertTrue(!extracted.containsKey(-1) && !extracted.containsKey(stmtCount + 1),
                "Trial " + trial + ": attachPersistedLabels kept out-of-bounds label: " + extracted);

            // 2. Test standalone vanilla `label:` import (clipboard paste without # @ls-label)
            String vanillaImport = startLbl + ":\n"
                + "set a 0\n"
                + "jump " + eofLbl + " equal a 1\n"
                + "print a\n"
                + eofLbl + ":\n";
            Map<Integer, String> fromVanilla = SugarToTs.extractLabelNamesFromImport(vanillaImport);
            assertTrue(startLbl.equals(fromVanilla.get(0)) && eofLbl.equals(fromVanilla.get(3)),
                "Trial " + trial + ": vanilla label: import failed: " + fromVanilla);

            // 3. Full clipboard -> compile -> reopen -> code-view -> round-trip across TS / C++ / Python
            String compiled = SugarCompiler.compile(persisted, SugarCompiler.FuncMode.normal);
            SugarDecompiler.Opening opened = SugarDecompiler.openingSource(compiled, false, false);
            Map<Integer, String> reopenLabels = SugarToTs.extractLabelNamesFromImport(opened.source);
            assertTrue(eofLbl.equals(reopenLabels.get(stmtCount)),
                "Trial " + trial + ": EOF label lost after compile+reopen: " + reopenLabels + "\nOPENED:\n" + opened.source);

            CodeLanguage lang = CodeLanguage.values()[trial % 3];
            SugarToTs.EmitResult em1 = SugarToTs.emit(opened.source, false, lang, reopenLabels);
            assertTrue(em1.tsCode.contains(eofLbl),
                "Trial " + trial + " (" + lang + "): code view lost EOF label " + eofLbl + ":\n" + em1.tsCode);

            // Simulate second round-trip: code -> sugar -> strip comments (like LCanvas.save) -> attachPersistedLabels -> code
            TsToSugar.Result back = TsBridge.tsToSugar(em1.tsCode, TsDiagnosticsEngine.AnalysisContext.simple(false, lang));
            assertTrue(back.diagnostics.isEmpty(),
                "Trial " + trial + " (" + lang + "): round-trip compile error: " + back.diagnostics);
            Map<Integer, String> roundLabels = SugarToTs.extractLabelNamesFromImport(back.sugarCode);
            String stripped = stripCommentLines(back.sugarCode);
            String repersisted = SugarLogicDialog.attachPersistedLabels(stripped, roundLabels);
            SugarToTs.EmitResult em2 = SugarToTs.emit(repersisted, false, lang, roundLabels);
            assertTrue(em2.tsCode.contains(eofLbl),
                "Trial " + trial + " (" + lang + "): second round-trip lost EOF label " + eofLbl + ":\n" + em2.tsCode);

            totalChecks++;
        }

        // 4. Source nail: SugarCanvas.rebuild() must guard afterLoad with `rebuilding`
        try{
            String canvasSrc = new String(Files.readAllBytes(Paths.get("src/mindustry/logic/SugarCanvas.java")), StandardCharsets.UTF_8);
            assertTrue(canvasSrc.contains("if(!rebuilding && afterLoad != null) afterLoad.get(asm);"),
                "SugarCanvas.load() must guard afterLoad with !rebuilding");
            assertTrue(canvasSrc.contains("rebuilding = true;") && canvasSrc.contains("rebuilding = prev;"),
                "SugarCanvas.rebuild() must wrap super.rebuild() with rebuilding flag");
            totalChecks++;
        }catch(Exception e){
            throw new AssertionError("Failed to verify SugarCanvas.java rebuild guard", e);
        }
    }

    /** Property 12: Untouched open-and-exit never re-submits (restarts) the processor, while real edits always submit. */
    private static void prop12UntouchedExitNoRerun(Random rng){
        for(int trial = 0; trial < 30; trial++){
            int n = 1 + rng.nextInt(6);
            StringBuilder sugar = new StringBuilder();
            for(int i = 0; i < n; i++){
                sugar.append("set x").append(i).append(' ').append(rng.nextInt(100)).append('\n');
            }
            if(rng.nextBoolean()){
                sugar.append("jump 0 equal x0 999\n");
                sugar.append("# @ls-label 0 entry_").append(trial).append('\n');
            }
            String editable = sugar.toString().trim();
            String snap = editable;
            String modified = editable + "\nset touched_" + trial + " 1";

            // Untouched exit on live processor: MUST skip submit
            assertTrue(SugarLogicDialog.shouldSkipUntouchedSubmit(true, false, false, editable, editable, snap),
                "Trial " + trial + ": untouched exit should skip submit");
            assertTrue(SugarLogicDialog.shouldSkipUntouchedSubmit(true, false, false, snap, editable + "\n", snap),
                "Trial " + trial + ": matching openedCanvasSnap should skip submit");

            // Real edit, draft recovery, library change, or library-editor (no executor): MUST NOT skip
            assertTrue(!SugarLogicDialog.shouldSkipUntouchedSubmit(true, false, false, modified, editable, snap),
                "Trial " + trial + ": modified code must submit");
            assertTrue(!SugarLogicDialog.shouldSkipUntouchedSubmit(true, true, false, editable, editable, snap),
                "Trial " + trial + ": draft session must submit");
            assertTrue(!SugarLogicDialog.shouldSkipUntouchedSubmit(true, false, true, editable, editable, snap),
                "Trial " + trial + ": library change must submit");
            assertTrue(!SugarLogicDialog.shouldSkipUntouchedSubmit(false, false, false, editable, editable, snap),
                "Trial " + trial + ": no-executor session must not skip");

            // Idempotent recompile invariant: compile(openingSource(compile(sugar))) == compile(sugar)
            String c1 = SugarCompiler.compile(editable, SugarCompiler.FuncMode.normal);
            SugarDecompiler.Opening open = SugarDecompiler.openingSource(c1, false, false);
            String c2 = SugarCompiler.compile(open.source, SugarCompiler.FuncMode.normal);
            assertTrue(c1.equals(c2),
                "Trial " + trial + ": untouched recompile drifted!\nC1:\n" + c1 + "\nC2:\n" + c2);

            totalChecks++;
        }
    }

    /** Property 13: Code-view hyphenated variable completion replaces full hyphen token & Math.* avoids redundant temp sets. */
    private static void prop13CodeViewHyphenatedCompletionAndMathTempDedup(Random rng){
        String[] mathOps = {"floor", "ceil", "abs", "sin", "cos", "sqrt"};
        for(int trial = 0; trial < 25; trial++){
            String varName = "my-var-" + trial;
            String pfx = "my-v";
            String src = "let " + varName + " = 1;\n" + pfx;
            TsCaretContext ctx = TsCaretContext.analyze(src, src.length(), null);
            assertTrue(ctx.hasHyphenPrefix() && pfx.equals(ctx.hyphenPrefix)
                && ctx.hyphenReplaceStart == src.length() - pfx.length(),
                "Trial " + trial + ": TsCaretContext missed hyphenPrefix for " + pfx);

            // Math.<op>(x) direct assignment must not emit redundant temp var copy
            String op = mathOps[rng.nextInt(mathOps.length)];
            String tsMath = "let x = " + (1 + rng.nextInt(50)) + ";\nlet out = Math." + op + "(x);\n";
            TsToSugar.Result res = TsBridge.tsToSugar(tsMath, TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.TS));
            assertTrue(res.diagnostics.isEmpty(), "Trial " + trial + ": Math." + op + " compile failed: " + res.diagnostics);
            assertTrue(res.sugarCode.contains("op " + op + " out x") || res.sugarCode.contains("expr out = " + op + "(x)"),
                "Trial " + trial + ": Math." + op + " emitted unexpected extra temp:\n" + res.sugarCode);
            assertTrue(!res.sugarCode.contains("__ls_expr_"),
                "Trial " + trial + ": Math." + op + " leaked redundant temp:\n" + res.sugarCode);

            totalChecks++;
        }
    }

    private static String stripCommentLines(String s){
        StringBuilder sb = new StringBuilder();
        for(String line : s.split("\r?\n", -1)){
            String t = line.trim();
            if(t.startsWith("#")) continue;
            if(sb.length() > 0) sb.append('\n');
            sb.append(line);
        }
        return sb.toString();
    }

    private static String normalizeSugar(String s){
        StringBuilder sb = new StringBuilder();
        for(String line : s.split("\r?\n")){
            String t = line.trim();
            if(t.isEmpty() || t.startsWith("#") || t.equals("set @counter 0")) continue;
            sb.append(t).append('\n');
        }
        return sb.toString();
    }

    private static TsDiagnostic findCode(List<TsDiagnostic> diags, String code){
        for(TsDiagnostic d : diags){
            if(code.equals(d.code)) return d;
        }
        return null;
    }

    /**
     * Property 14: Dynamically rebuilding a statement's inner Table (e.g. changing Jump condition
     * or Operation/UnitControl mode) must NEVER leave newly created TextFields falling back to
     * vanilla's input dialog on mobile.
     */
    private static void prop14DynamicStatementRebuildMobileFieldHook(Random rng){
        // Source-level nail: SugarCanvas.SugarStatementElem must override layout() to re-hook rebuilt fields
        try{
            String canvasSrc = new String(
                Files.readAllBytes(Paths.get("src/mindustry/logic/SugarCanvas.java")),
                StandardCharsets.UTF_8);
            int layoutIdx = canvasSrc.indexOf("public void layout(){");
            assertTrue(layoutIdx > 0, "prop14: SugarCanvas.SugarStatementElem must override layout()");
            String layoutSnippet = canvasSrc.substring(layoutIdx, Math.min(canvasSrc.length(), layoutIdx + 420));
            assertTrue(layoutSnippet.contains("MobileBlockFieldDialog.installOnStatement"),
                "prop14: SugarStatementElem.layout() must re-install MobileBlockFieldDialog hooks");
            totalChecks++;
        }catch(Exception e){
            throw new AssertionError("prop14: failed reading SugarCanvas.java: " + e.getMessage(), e);
        }

        // Minimal headless UI init for real TextField + Table event dispatch
        Scl.setProduct(1f);
        Font.FontData fd = new Font.FontData(){
            @Override public void setGlyphRegion(Font.Glyph glyph, arc.graphics.g2d.TextureRegion region){}
        };
        fd.lineHeight = 20f;
        fd.capHeight = 14f;
        fd.ascent = -4f;
        fd.descent = -4f;
        fd.down = -20f;
        fd.spaceXadvance = 8f;
        for(char c = 32; c < 127; c++){
            Font.Glyph g = new Font.Glyph();
            g.id = c; g.width = 8; g.height = 14; g.xadvance = 8;
            fd.setGlyph(c, g);
        }
        fd.missingGlyph = fd.getGlyph('?');
        Font font = new Font(fd, new arc.graphics.g2d.TextureRegion(), false);
        Fonts.def = font;
        Fonts.outline = font;
        TextureRegionDrawable stub = new TextureRegionDrawable(){
            @Override public Drawable tint(Color tint){ return this; }
            @Override public float imageSize(){ return 16f; }
            @Override public void draw(float x, float y, float width, float height){}
            @Override public void draw(float x, float y, float ox, float oy, float w, float h, float sx, float sy, float r){}
        };
        Tex.whiteui = stub;
        Styles.black6 = stub;
        Icon.cancelSmall = stub;
        Icon.trashSmall = stub;
        Styles.defaultLabel = new Label.LabelStyle(font, Color.white);
        Styles.nodeField = new TextField.TextFieldStyle();
        Styles.nodeField.font = font;
        Styles.nodeField.fontColor = Color.white;
        Styles.nodeField.background = stub;
        Styles.nodeField.cursor = stub;
        Styles.nodeField.selection = stub;
        Styles.cleart = new TextButton.TextButtonStyle();
        Styles.cleart.font = font;
        Styles.cleart.up = stub; Styles.cleart.over = stub; Styles.cleart.down = stub;
        Styles.clearNonei = new ImageButton.ImageButtonStyle();
        Styles.clearNonei.up = stub; Styles.clearNonei.over = stub; Styles.clearNonei.down = stub; Styles.clearNonei.imageUp = stub;
        Styles.noBarPane = new ScrollPane.ScrollPaneStyle();
        Styles.fullDialog = new Dialog.DialogStyle();
        Styles.fullDialog.titleFont = font;
        Styles.fullDialog.background = stub;

        Core.app = new arc.mock.MockApplication(){
            @Override public ApplicationType getType(){ return ApplicationType.android; }
            @Override public void post(Runnable r){ if(r != null) r.run(); }
        };
        Core.graphics = new arc.mock.MockGraphics(){
            @Override public int getWidth(){ return 360; }
            @Override public int getHeight(){ return 740; }
        };
        final int[] vanillaCalls = {0};
        Core.input = new arc.mock.MockInput(){
            @Override public void getTextInput(TextInput input){ vanillaCalls[0]++; }
        };
        Core.gl = Core.gl20 = (arc.graphics.GL20)java.lang.reflect.Proxy.newProxyInstance(
            arc.graphics.GL20.class.getClassLoader(),
            new Class<?>[]{arc.graphics.GL20.class},
            (proxy, method, mArgs) -> {
                Class<?> rt = method.getReturnType();
                if(rt == boolean.class) return false;
                if(rt == int.class) return 0;
                if(rt == float.class) return 0f;
                return null;
            }
        );
        Core.atlas = new arc.graphics.g2d.TextureAtlas(){
            private final AtlasRegion dummy = new AtlasRegion();
            @Override public boolean has(String s){ return false; }
            @Override public AtlasRegion find(String name){ return dummy; }
            @Override public AtlasRegion white(){ return dummy; }
        };
        Scene scene = new Scene(new ScreenViewport());
        scene.resize(360, 740);
        Core.scene = scene;

        boolean prevMobile = Vars.mobile;
        Vars.mobile = true;
        try{
            for(int trial = 0; trial < 25; trial++){
                Table card = new Table();
                Table inner = new Table();
                card.add(inner);
                scene.add(card);
                MobileBlockFieldDialog.installOnContainer(null, null, card);

                int rebuilds = 2 + rng.nextInt(4);
                for(int step = 0; step < rebuilds; step++){
                    inner.clearChildren();
                    int fieldCount = 1 + rng.nextInt(4);
                    List<TextField> rebuilt = new ArrayList<>();
                    for(int f = 0; f < fieldCount; f++){
                        TextField tf = new TextField("v" + trial + "_" + step + "_" + f, Styles.nodeField);
                        tf.addInputDialog();
                        inner.add(tf);
                        rebuilt.add(tf);
                    }
                    card.setBounds(0, 0, 320, 80);
                    card.validate();

                    if(rng.nextBoolean()){
                        // Test capture-phase hook BEFORE layout re-install
                        TextField target = rebuilt.get(rng.nextInt(rebuilt.size()));
                        InputEvent down = new InputEvent();
                        down.type = InputEvent.InputEventType.touchDown;
                        down.targetActor = target;
                        down.pointer = 0;
                        down.keyCode = KeyCode.mouseLeft;
                        target.fire(down);
                        assertTrue(MobileBlockFieldDialog.isFieldHooked(target),
                            "prop14: capture hook must attach on first tap (trial " + trial + " step " + step + ")");

                        InputEvent up = new InputEvent();
                        up.type = InputEvent.InputEventType.touchUp;
                        up.targetActor = target;
                        up.pointer = 0;
                        up.keyCode = KeyCode.mouseLeft;
                        target.fire(up);
                        assertTrue(vanillaCalls[0] == 0,
                            "prop14: vanilla getTextInput must never fire on rebuilt field (trial " + trial + ")");
                        for(Element child : scene.root.getChildren().copy()){
                            if(child instanceof MobileBlockFieldDialog d) d.cancelAndClose();
                        }
                    }

                    // Test layout-phase re-install hooks all remaining fields
                    MobileBlockFieldDialog.installOnContainer(null, null, card);
                    for(TextField tf : rebuilt){
                        assertTrue(MobileBlockFieldDialog.isFieldHooked(tf),
                            "prop14: post-layout re-install must hook all rebuilt fields (trial " + trial + ")");
                    }
                }
                card.remove();
                totalChecks++;
            }
        }finally{
            Vars.mobile = prevMobile;
        }
    }

    /**
     * Property 15: MapObjectivesDialog and other callers may pass {@code code == null} to
     * {@code SugarLogicDialog.show(...)} or compiler/decompiler entry points; none may throw NPE.
     */
    private static void prop15NullCodeSafety(){
        assertTrue("".equals(SugarCompiler.restore(null)), "prop15: restore(null) must return empty string");
        assertTrue("".equals(SugarCompiler.restore(null, true)), "prop15: restore(null, true) must return empty string");
        assertTrue(SugarCompiler.libraryFromCode(null) == null, "prop15: libraryFromCode(null) must return null");
        assertTrue("".equals(SugarCompiler.stripMarkers(null)), "prop15: stripMarkers(null) must return empty string");
        assertTrue(SugarCompiler.storedFormat(null) == 0, "prop15: storedFormat(null) must return 0");
        assertTrue(SugarCompiler.verifyRestore(null, ""), "prop15: verifyRestore(null, \"\") must return true");
        assertTrue(!SugarCompiler.isSugarProgram(null), "prop15: isSugarProgram(null) must return false");
        assertTrue(SugarCompiler.emittedInstructionCount(null) == 0, "prop15: emittedInstructionCount(null) must return 0");
        SugarCompiler.EffectiveLibrary eff = SugarCompiler.effectiveLibrary(null, SugarFunctions.library(), "");
        assertTrue(eff != null, "prop15: effectiveLibrary(null, ...) must not throw");

        SugarDecompiler.Opening op = SugarDecompiler.openingSource(null, true, false);
        assertTrue("".equals(op.source), "prop15: openingSource(null) must return empty source");
        SugarDecompiler.OpenDecision od = SugarDecompiler.openableSource(null, null, true, false);
        assertTrue("".equals(od.source) && !od.unreadable, "prop15: openableSource(null, null) must open empty canvas");
        assertTrue("".equals(SugarDecompiler.stripMetadata(null)), "prop15: stripMetadata(null) must return empty string");
        assertTrue(SugarDecompiler.decompile(null, true) != null, "prop15: decompile(null) must not throw");

        // Source-level nail: SugarLogicDialog.show must normalize null code before downstream calls
        try{
            String dlgSrc = new String(
                Files.readAllBytes(Paths.get("src/mindustry/logic/SugarLogicDialog.java")),
                StandardCharsets.UTF_8);
            int showIdx = dlgSrc.indexOf("public void show(String code, LExecutor executor, boolean privileged, Cons<String> modified){");
            assertTrue(showIdx > 0, "prop15: SugarLogicDialog.show signature not found");
            String head = dlgSrc.substring(showIdx, Math.min(dlgSrc.length(), showIdx + 240));
            assertTrue(head.contains("if(code == null) code = \"\";"),
                "prop15: SugarLogicDialog.show must normalize code == null to empty string");
        }catch(Exception e){
            throw new AssertionError("prop15: failed reading SugarLogicDialog.java: " + e.getMessage(), e);
        }
        totalChecks += 14;
    }

    /**
     * Property 16: Hyphenated variable names in {@code if}/{@code elif}/{@code while} conditions and
     * arithmetic expressions must NOT spill into {@code _t0}/{@code _t1} temporaries across Python, TS, and C++.
     */
    private static void prop16HyphenatedVarsInConditionsAndExpressions(Random rng){
        String[] prefixes = {"u", "v", "my", "cnt", "flag", "hp", "pos"};
        String[] suffixes = {"a", "a2", "b", "x1", "cur", "max", "val"};
        String[] cmps = {"==", "!=", "<", "<=", ">", ">="};

        for(int trial = 0; trial < 36; trial++){
            CodeLanguage lang = CodeLanguage.values()[trial % 3];
            String v1 = prefixes[rng.nextInt(prefixes.length)] + "-" + suffixes[rng.nextInt(suffixes.length)];
            String v2 = prefixes[rng.nextInt(prefixes.length)] + "-" + suffixes[rng.nextInt(suffixes.length)] + "2";
            if(v1.equals(v2)) v2 = v2 + "b";
            String c1 = cmps[rng.nextInt(cmps.length)];
            String c2 = cmps[rng.nextInt(cmps.length)];
            int k1 = rng.nextInt(10);
            int k2 = rng.nextInt(10);
            boolean useOr = rng.nextBoolean();
            String logicOp = lang == CodeLanguage.PYTHON
                ? (useOr ? "or" : "and")
                : (useOr ? "||" : "&&");

            String src;
            if(lang == CodeLanguage.PYTHON){
                src = v1 + " = " + k1 + "\n"
                    + v2 + " = " + k2 + "\n"
                    + "if (" + v1 + " " + c1 + " " + k1 + ") " + logicOp + " (" + v2 + " " + c2 + " " + k2 + "):\n"
                    + "  print(1)\n"
                    + "elif (" + v1 + " == " + (k1 + 1) + ") " + logicOp + " (" + v2 + " != " + k2 + "):\n"
                    + "  print(2)\n"
                    + "while (" + v1 + " < " + (k1 + 3) + ") " + logicOp + " (" + v2 + " >= 0):\n"
                    + "  " + v1 + " = " + v1 + " + 1\n";
            }else if(lang == CodeLanguage.TS){
                src = "let " + v1 + " = " + k1 + ";\n"
                    + "let " + v2 + " = " + k2 + ";\n"
                    + "if((" + v1 + " " + c1 + " " + k1 + ") " + logicOp + " (" + v2 + " " + c2 + " " + k2 + ")){\n"
                    + "  print(1);\n"
                    + "} else if((" + v1 + " == " + (k1 + 1) + ") " + logicOp + " (" + v2 + " != " + k2 + ")){\n"
                    + "  print(2);\n"
                    + "}\n"
                    + "while((" + v1 + " < " + (k1 + 3) + ") " + logicOp + " (" + v2 + " >= 0)){\n"
                    + "  " + v1 + " = " + v1 + " + 1;\n"
                    + "}\n";
            }else{
                src = "auto " + v1 + " = " + k1 + ";\n"
                    + "auto " + v2 + " = " + k2 + ";\n"
                    + "if((" + v1 + " " + c1 + " " + k1 + ") " + logicOp + " (" + v2 + " " + c2 + " " + k2 + ")){\n"
                    + "  print(1);\n"
                    + "} else if((" + v1 + " == " + (k1 + 1) + ") " + logicOp + " (" + v2 + " != " + k2 + ")){\n"
                    + "  print(2);\n"
                    + "}\n"
                    + "while((" + v1 + " < " + (k1 + 3) + ") " + logicOp + " (" + v2 + " >= 0)){\n"
                    + "  " + v1 + " = " + v1 + " + 1;\n"
                    + "}\n";
            }

            TsToSugar.Result res = TsBridge.tsToSugar(src, TsDiagnosticsEngine.AnalysisContext.simple(false, lang));
            assertTrue(res.diagnostics.isEmpty(),
                "prop16 trial " + trial + " (" + lang + ") diagnostics: " + res.diagnostics + "\nSRC:\n" + src);
            assertTrue(!res.sugarCode.contains("_t0") && !res.sugarCode.contains("_t1") && !res.sugarCode.contains("_tmp0"),
                "prop16 trial " + trial + " (" + lang + ") leaked temp hoist:\n" + res.sugarCode);

            // Round-trip back to code view must also never contain _t0 / _t1
            SugarToTs.EmitResult rt = SugarToTs.emit(res.sugarCode, false, lang);
            assertTrue(!rt.tsCode.contains("_t0") && !rt.tsCode.contains("_t1") && !rt.tsCode.contains("_tmp0"),
                "prop16 trial " + trial + " (" + lang + ") round-trip leaked temp:\n" + rt.tsCode);
            assertTrue(rt.tsCode.contains(v1) && rt.tsCode.contains(v2),
                "prop16 trial " + trial + " (" + lang + ") round-trip lost hyphenated vars:\n" + rt.tsCode);

            // Full compile to Mindustry logic must succeed and reference the hyphenated vars directly
            String compiled = SugarCompiler.compile(res.sugarCode, SugarCompiler.FuncMode.normal);
            assertTrue(!compiled.contains("set _t0") && !compiled.contains("set _t1"),
                "prop16 trial " + trial + " (" + lang + ") compiled logic hoisted hyphenated vars:\n" + compiled);
            assertTrue(compiled.contains(v1) && compiled.contains(v2),
                "prop16 trial " + trial + " (" + lang + ") compiled logic missing vars:\n" + compiled);
            for(String cl : compiled.split("\n")){
                if(!cl.trim().startsWith("#")){
                    assertTrue(!cl.contains("`"),
                        "prop16 trial " + trial + " (" + lang + ") leaked backticks into executable mlog line: " + cl);
                }
            }
            // Execute a minimal hyphenated-var if condition on LExecutor to verify real var binding
            String execSrc = "set " + v1 + " 0\nset " + v2 + " 1\nset hit 0\n"
                + "ifbegin expr \"(`" + v1 + "` == 0) || (`" + v2 + "` == 0)\" 4\n"
                + "set hit 1\nblockend\n";
            String execCompiled = SugarCompiler.compile(execSrc, SugarCompiler.FuncMode.normal);
            for(String cl : execCompiled.split("\n")){ if(!cl.trim().startsWith("#")) assertTrue(!cl.contains("`"), "prop16 execCompiled leaked backtick: " + cl); }
            StringBuilder eb = new StringBuilder();
            for(String ln : execCompiled.split("\n")){
                String t = ln.trim();
                if(t.isEmpty() || t.startsWith("#") || t.equals("set @counter 0") || t.startsWith("set __ls_sugar ")) continue;
                eb.append(ln).append('\n');
            }
            assertTrue(evalLogic(eb.toString(), "hit") == 1.0,
                "prop16 trial " + trial + ": hyphenated var condition evaluated wrong on LExecutor:\n" + execCompiled);

            // SymbolRefactor must preserve/rename backtick-quoted hyphenated vars inside expr/ifexpr
            SymbolRefactor.RenameResult rr = SymbolRefactor.renameSymbol(res.sugarCode, v1, "new-name");
            assertTrue(rr.replacements() > 0 && rr.updatedSource().contains("new-name") && rr.updatedSource().contains(v2),
                "prop16 trial " + trial + ": SymbolRefactor broke backtick ident:\n" + rr.updatedSource());

            totalChecks++;
        }
    }

    /**
     * Property 17: {@code Math.floor(a / b)}, {@code //}, {@code Math.idiv(a, b)}, {@code Math.emod(a, b)},
     * {@code %%}, and {@code Math.logn(a, b)} compile to single {@code op idiv}/{@code op emod}/{@code op logn}
     * instructions without {@code _t0}/{@code _tmp0} even when one or both operands contain hyphens.
     */
    private static void prop17MathEmodLognIdivAndHyphenFloorDiv(Random rng){
        String[] hyphenNames = {"a-b", "u-a", "x-a1", "num-cur", "den-val"};
        String[] plainNames = {"b", "a", "x", "den", "k"};

        for(int trial = 0; trial < 36; trial++){
            CodeLanguage lang = CodeLanguage.values()[trial % 3];
            // Vary: (hyphen, plain), (plain, hyphen), (hyphen, hyphen)
            int mode = trial % 3;
            String lhs = mode == 1 ? plainNames[rng.nextInt(plainNames.length)]
                : hyphenNames[rng.nextInt(hyphenNames.length)];
            String rhs = mode == 0 ? plainNames[rng.nextInt(plainNames.length)]
                : hyphenNames[rng.nextInt(hyphenNames.length)];
            if(lhs.equals(rhs)) rhs = rhs + "2";
            String decl = lang == CodeLanguage.PYTHON ? "" : (lang == CodeLanguage.TS ? "let " : "auto ");
            String semi = lang == CodeLanguage.PYTHON ? "" : ";";

            // 1. Math.floor(lhs / rhs) -> single op idiv, zero _t0/_tmp0
            String floorDivSrc = decl + lhs + " = 7" + semi + "\n"
                + decl + rhs + " = 3" + semi + "\n"
                + decl + "c = Math.floor(" + lhs + " / " + rhs + ")" + semi + "\n";
            TsToSugar.Result rFloor = TsBridge.tsToSugar(floorDivSrc, TsDiagnosticsEngine.AnalysisContext.simple(false, lang));
            assertTrue(rFloor.diagnostics.isEmpty(),
                "prop17 floorDiv trial " + trial + " (" + lang + ") diags: " + rFloor.diagnostics);
            assertTrue(rFloor.sugarCode.contains("op idiv c " + lhs + " " + rhs),
                "prop17 floorDiv trial " + trial + " did not emit single op idiv:\n" + rFloor.sugarCode);
            assertTrue(!rFloor.sugarCode.contains("_t0") && !rFloor.sugarCode.contains("_tmp0"),
                "prop17 floorDiv trial " + trial + " leaked temp:\n" + rFloor.sugarCode);

            // 2. Math.idiv(lhs, rhs) and Python //
            String idivExpr = (lang == CodeLanguage.PYTHON && rng.nextBoolean())
                ? (lhs + " // " + rhs)
                : ("Math.idiv(" + lhs + ", " + rhs + ")");
            String idivSrc = decl + lhs + " = 9" + semi + "\n"
                + decl + rhs + " = 4" + semi + "\n"
                + decl + "q = " + idivExpr + semi + "\n";
            TsToSugar.Result rIdiv = TsBridge.tsToSugar(idivSrc, TsDiagnosticsEngine.AnalysisContext.simple(false, lang));
            assertTrue(rIdiv.diagnostics.isEmpty(),
                "prop17 idiv trial " + trial + " (" + lang + ") diags: " + rIdiv.diagnostics);
            assertTrue(rIdiv.sugarCode.contains("op idiv q " + lhs + " " + rhs),
                "prop17 idiv trial " + trial + " did not emit single op idiv:\n" + rIdiv.sugarCode);
            assertTrue(!rIdiv.sugarCode.contains("_t0") && !rIdiv.sugarCode.contains("_tmp0"),
                "prop17 idiv trial " + trial + " leaked temp:\n" + rIdiv.sugarCode);

            // 3. Math.emod(lhs, rhs) and %% operator + round-trip via SugarToTs
            String emodExpr = rng.nextBoolean()
                ? ("Math.emod(" + lhs + ", " + rhs + ")")
                : (lhs + " %% " + rhs);
            String emodSrc = decl + lhs + " = -1" + semi + "\n"
                + decl + rhs + " = 5" + semi + "\n"
                + decl + "m = " + emodExpr + semi + "\n";
            TsToSugar.Result rEmod = TsBridge.tsToSugar(emodSrc, TsDiagnosticsEngine.AnalysisContext.simple(false, lang));
            assertTrue(rEmod.diagnostics.isEmpty(),
                "prop17 emod trial " + trial + " (" + lang + ") diags: " + rEmod.diagnostics);
            assertTrue(rEmod.sugarCode.contains("op emod m " + lhs + " " + rhs),
                "prop17 emod trial " + trial + " did not emit single op emod:\n" + rEmod.sugarCode);
            assertTrue(!rEmod.sugarCode.contains("_t0") && !rEmod.sugarCode.contains("_tmp0"),
                "prop17 emod trial " + trial + " leaked temp:\n" + rEmod.sugarCode);
            SugarToTs.EmitResult emodRt = SugarToTs.emit(rEmod.sugarCode, false, lang);
            assertTrue(emodRt.tsCode.contains("Math.emod(" + lhs + ", " + rhs + ")"),
                "prop17 emod trial " + trial + " round-trip missed Math.emod:\n" + emodRt.tsCode);

            // 4. Math.logn(lhs, rhs) + round-trip via SugarToTs
            String lognSrc = decl + lhs + " = 8" + semi + "\n"
                + decl + rhs + " = 2" + semi + "\n"
                + decl + "lg = Math.logn(" + lhs + ", " + rhs + ")" + semi + "\n";
            TsToSugar.Result rLogn = TsBridge.tsToSugar(lognSrc, TsDiagnosticsEngine.AnalysisContext.simple(false, lang));
            assertTrue(rLogn.diagnostics.isEmpty(),
                "prop17 logn trial " + trial + " (" + lang + ") diags: " + rLogn.diagnostics);
            assertTrue(rLogn.sugarCode.contains("op logn lg " + lhs + " " + rhs),
                "prop17 logn trial " + trial + " did not emit single op logn:\n" + rLogn.sugarCode);
            SugarToTs.EmitResult lognRt = SugarToTs.emit(rLogn.sugarCode, false, lang);
            assertTrue(lognRt.tsCode.contains("Math.logn(" + lhs + ", " + rhs + ")"),
                "prop17 logn trial " + trial + " round-trip missed Math.logn:\n" + lognRt.tsCode);

            // 5. Compound expression with Math.floor(lhs / rhs) + Math.emod(lhs, rhs)
            String compSrc = decl + lhs + " = 11" + semi + "\n"
                + decl + rhs + " = 4" + semi + "\n"
                + decl + "r = Math.floor(" + lhs + " / " + rhs + ") + Math.emod(" + lhs + ", " + rhs + ")" + semi + "\n";
            TsToSugar.Result rComp = TsBridge.tsToSugar(compSrc, TsDiagnosticsEngine.AnalysisContext.simple(false, lang));
            assertTrue(rComp.diagnostics.isEmpty(),
                "prop17 compound trial " + trial + " diags: " + rComp.diagnostics);
            assertTrue(!rComp.sugarCode.contains("_t0") && !rComp.sugarCode.contains("_tmp0"),
                "prop17 compound trial " + trial + " leaked temp:\n" + rComp.sugarCode);
            String compiledComp = SugarCompiler.compile(rComp.sugarCode, SugarCompiler.FuncMode.normal);
            assertTrue(compiledComp.contains("op idiv") && compiledComp.contains("op emod"),
                "prop17 compound trial " + trial + " did not lower to idiv+emod:\n" + compiledComp);

            totalChecks++;
        }
    }

    /**
     * Property 18: {@code if (a cmp1 k1 || b cmp2 k2)} and {@code if (a cmp1 k1 && b cmp2 k2)} lower to
     * 3 instructions total ({@code op}, {@code select}, {@code jump}), preserve fractional truthiness on
     * bare operands, and rebuild cleanly back to {@code ||} / {@code &&}.
     */
    private static void prop18LogicalOrAndSelectThreeLineOptimization(Random rng){
        Vars.logicVars = new GlobalVars();
        Vars.logicVars.putEntry("false", 0);
        Vars.logicVars.putEntry("true", 1);

        String[] cmps = {"==", "!=", "<", "<=", ">", ">="};

        for(int trial = 0; trial < 40; trial++){
            String c1 = cmps[rng.nextInt(cmps.length)];
            String c2 = cmps[rng.nextInt(cmps.length)];
            int k1 = rng.nextInt(5) - 2;
            int k2 = rng.nextInt(5) - 2;
            boolean isOr = rng.nextBoolean();
            String op = isOr ? "||" : "&&";
            String expr = "a " + c1 + " " + k1 + " " + op + " b " + c2 + " " + k2;

            List<ExprCompiler.Line> ops = ExprCompiler.compile("op0", expr);
            assertTrue(ops.size() == 2,
                "prop18 trial " + trial + ": '" + expr + "' must compile to 2 ops (3 lines with jump), got " + ops.size() + ": " + ops);
            StringBuilder sb = new StringBuilder();
            for(ExprCompiler.Line st : ops){
                sb.append(st.toText()).append('\n');
            }
            String opText = sb.toString();
            assertTrue(opText.contains("select op0 "),
                "prop18 trial " + trial + ": '" + expr + "' must use select, got:\n" + opText);

            // Rebuild must recover || / &&
            String rebuilt = ExprCompiler.rebuild(ops);
            assertTrue(rebuilt != null && rebuilt.contains(op),
                "prop18 trial " + trial + ": rebuild lost '" + op + "', got: " + rebuilt + "\nOPS:\n" + opText);

            // End-to-end if statement in Code View must emit exactly 3 condition+jump lines before body
            String tsIf = "if(" + expr + "){\n  hit = 1;\n}\n";
            TsToSugar.Result tsRes = TsBridge.tsToSugar(tsIf, TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.TS));
            assertTrue(tsRes.diagnostics.isEmpty(), "prop18 trial " + trial + " tsIf diags: " + tsRes.diagnostics);
            String compiled = SugarCompiler.compile(tsRes.sugarCode, SugarCompiler.FuncMode.normal);
            int nonMetaLines = 0;
            StringBuilder execBody = new StringBuilder();
            for(String line : compiled.split("\n")){
                String t = line.trim();
                if(t.isEmpty() || t.startsWith("#")) continue;
                if(t.equals("set @counter 0") || t.startsWith("set __ls_sugar ")) continue;
                execBody.append(line).append('\n');
                if(t.endsWith(":")) continue;
                nonMetaLines++;
            }
            // 2 condition ops + 1 jump + 1 set hit 1 = 4 instructions total!
            assertTrue(nonMetaLines == 4,
                "prop18 trial " + trial + ": if(" + expr + ") should be 4 instructions (3 cond+jump + 1 body), got "
                    + nonMetaLines + ":\n" + compiled);

            // Execute compiled logic against Java ground truth across boundary & fractional values
            double[] testVals = {k1 - 1, k1, k1 + 1, k2 - 1, k2, k2 + 1, 0.0, 0.5, -0.5};
            for(int t = 0; t < 6; t++){
                double av = testVals[rng.nextInt(testVals.length)];
                double bv = testVals[rng.nextInt(testVals.length)];
                boolean left = evalCmp(av, c1, k1);
                boolean right = evalCmp(bv, c2, k2);
                double expected = (isOr ? (left || right) : (left && right)) ? 1.0 : 0.0;
                double actual = evalLogic("set a " + av + "\nset b " + bv + "\nset hit 0\n" + execBody, "hit");
                assertTrue(actual == expected,
                    "prop18 trial " + trial + " (" + expr + ") at a=" + av + ", b=" + bv
                        + ": expected " + expected + " got " + actual + "\nCODE:\n" + compiled);
            }

            // Bare fractional truthiness for a || b
            List<ExprCompiler.Line> bareOr = ExprCompiler.compile("res", "a || b");
            assertTrue(bareOr.size() == 2, "prop18 bare a || b must be 2 ops, got " + bareOr.size());
            StringBuilder bsb = new StringBuilder();
            for(ExprCompiler.Line st : bareOr){
                bsb.append(st.toText()).append('\n');
            }
            double f1 = evalLogic("set a 0.5\nset b 0\n" + bsb, "res");
            double f2 = evalLogic("set a 0\nset b -0.25\n" + bsb, "res");
            double f3 = evalLogic("set a 0\nset b 0\n" + bsb, "res");
            assertTrue(f1 == 1.0 && f2 == 1.0 && f3 == 0.0,
                "prop18 fractional truthiness failed: " + f1 + "," + f2 + "," + f3);

            totalChecks++;
        }
    }

    private static boolean evalCmp(double a, String cmp, double b){
        switch(cmp){
            case "==": return a == b;
            case "!=": return a != b;
            case "<": return a < b;
            case "<=": return a <= b;
            case ">": return a > b;
            case ">=": return a >= b;
            default: throw new IllegalArgumentException(cmp);
        }
    }

    private static double evalLogic(String code, String varName){
        if(Vars.logicVars == null){
            Vars.logicVars = new GlobalVars();
            Vars.logicVars.putEntry("false", 0);
            Vars.logicVars.putEntry("true", 1);
        }
        LExecutor exec = new LExecutor();
        exec.load(LAssembler.assemble(code, false));
        for(int i = 0; i < 64 && exec.counter.numval < exec.instructions.length; i++){
            exec.runOnce();
        }
        mindustry.logic.LVar v = exec.optionalVar(varName);
        return v == null ? Double.NaN : v.numval;
    }

    /**
     * Property 19: Clicking {@code @logic.restart} ("重新运行") sets {@code forceRestart = true};
     * {@code SugarLogicDialog.submit} must NEVER skip submitting/restarting even when code is untouched.
     */
    private static void prop19ForceRestartNeverSkipped(Random rng){
        for(int trial = 0; trial < 25; trial++){
            String code = "set x " + rng.nextInt(100) + "\nprint x";
            assertTrue(SugarLogicDialog.shouldSkipUntouchedSubmit(true, false, false, false, code, code, code),
                "prop19 trial " + trial + ": untouched exit without forceRestart should skip");
            assertTrue(!SugarLogicDialog.shouldSkipUntouchedSubmit(true, false, false, true, code, code, code),
                "prop19 trial " + trial + ": forceRestart=true must NOT skip submit");
            totalChecks++;
        }
        try{
            String dlgSrc = new String(
                Files.readAllBytes(Paths.get("src/mindustry/logic/SugarLogicDialog.java")),
                StandardCharsets.UTF_8);
            assertTrue(dlgSrc.contains("boolean restart = consumeForceRestart();"),
                "prop19: SugarLogicDialog.submit must consume forceRestart");
            assertTrue(dlgSrc.contains("if(!restart && executor != null && !bundle.hasWorkers() && finalCompiled.equals(currentCode(executor)))"),
                "prop19: SugarLogicDialog.submit must bypass equal-code short-circuit when restart=true");
            totalChecks++;
        }catch(Exception e){
            throw new AssertionError("prop19 failed reading SugarLogicDialog.java", e);
        }
    }

    /**
     * Property 20: {@code UnitPoolOpStatement} must use a popup list selector ({@code showSelect})
     * rather than cycling one-by-one via {@code nextOp}, and serialize/parse all 7 operations cleanly.
     */
    private static void prop20UnitPoolOpPopupListSelector(){
        try{
            String stmtSrc = new String(
                Files.readAllBytes(Paths.get("src/mindustry/logic/SugarStatements.java")),
                StandardCharsets.UTF_8);
            int idx = stmtSrc.indexOf("public static class UnitPoolOpStatement");
            assertTrue(idx > 0, "prop20: UnitPoolOpStatement not found");
            String body = stmtSrc.substring(idx, Math.min(stmtSrc.length(), idx + 4500));
            assertTrue(body.contains("showSelect(b, OPS, op,"),
                "prop20: UnitPoolOpStatement must open showSelect popup list for OPS");
            assertTrue(!body.contains("op = nextOp(op)"),
                "prop20: UnitPoolOpStatement must no longer cycle via nextOp(op)");
            totalChecks++;
        }catch(Exception e){
            throw new AssertionError("prop20 failed reading SugarStatements.java", e);
        }
        String[] ops = {"bind", "set", "get", "readFlag", "writeFlag", "syncTo", "syncFrom"};
        for(String op : ops){
            SugarStatements.UnitPoolOpStatement st = new SugarStatements.UnitPoolOpStatement();
            st.pool = "squad";
            st.op = op;
            st.arg1 = ("syncTo".equals(op) || "syncFrom".equals(op)) ? "cell1" : "0";
            st.arg2 = ("syncTo".equals(op) || "syncFrom".equals(op)) ? "0" : "@unit";
            st.result = "u";
            StringBuilder sb = new StringBuilder();
            st.write(sb);
            LStatement parsed = SugarStatements.parseUnitPoolOp(sb.toString().split(" "));
            assertTrue(parsed instanceof SugarStatements.UnitPoolOpStatement up && op.equals(up.op),
                "prop20: round-trip failed for op " + op + " -> " + sb);
            totalChecks++;
        }
    }

    /**
     * Property 21: Tapping below the mobile input sheet (thumb-slip under the Apply/Cancel buttons)
     * must NEVER cancel the dialog; only taps strictly above the sheet top edge cancel.
     */
    private static void prop21MobileFieldDialogBottomTapNeverCancels(Random rng){
        for(int trial = 0; trial < 30; trial++){
            float sheetY = 160f + rng.nextFloat() * 240f;
            float sheetH = 110f + rng.nextFloat() * 120f;
            Table sheet = new Table();
            sheet.setBounds(10f, sheetY, 340f, sheetH);
            float sheetTop = sheetY + sheetH;

            // Taps below sheet (e.g. slipping under "确定" button) must NOT cancel
            float belowY = sheetY - 1f - rng.nextFloat() * 60f;
            assertTrue(!MobileBlockFieldDialog.shouldCancelForBackdropTap(belowY, sheet),
                "prop21 trial " + trial + ": tap below sheet (" + belowY + " < " + sheetY + ") must not cancel");
            // Taps at sheet height/sides must NOT cancel
            assertTrue(!MobileBlockFieldDialog.shouldCancelForBackdropTap(sheetY + sheetH * 0.5f, sheet),
                "prop21 trial " + trial + ": tap beside sheet must not cancel");
            // Taps strictly above sheet top edge MUST cancel
            float aboveY = sheetTop + 1f + rng.nextFloat() * 200f;
            assertTrue(MobileBlockFieldDialog.shouldCancelForBackdropTap(aboveY, sheet),
                "prop21 trial " + trial + ": tap above sheet (" + aboveY + " > " + sheetTop + ") must cancel");
            totalChecks++;
        }
    }

    /**
     * Property 22: UnitPool slot variables ({@code __ls_up_<pool>_<idx>}) must remain visible in
     * {@code VarDisplayFilter} while internal scratch vars stay hidden, and all {@code 0..n-1}
     * slots must store/retrieve accurately for both small ({@code <= 4}) and large ({@code >= 5}) pools.
     */
    private static void prop22UnitPoolSlotVarsVisibleAndFullRange(Random rng){
        String[] poolNames = {"squad", "miners", "u_pool", "air1", "harvesters"};
        for(int trial = 0; trial < 30; trial++){
            String pool = poolNames[rng.nextInt(poolNames.length)];
            int idx = rng.nextInt(32);
            String slotVar = "__ls_up_" + pool + "_" + idx;
            assertTrue(!VarDisplayFilter.isSugarInternal(slotVar),
                "prop22 trial " + trial + ": unitpool slot var must be visible: " + slotVar);

            // Scratch / internal compiler vars must stay hidden
            String[] hidden = {
                "__ls_up_" + pool + "_idx",
                "__ls_up_" + pool + "_val",
                "__ls_up_" + pool + "_ret",
                "__ls_up_saved_u",
                "__ls_up_si",
                "__ls_up_u",
                "__ls_up_i",
                "__ls_cond_0",
                "_0",
                "_12"
            };
            for(String h : hidden){
                assertTrue(VarDisplayFilter.isSugarInternal(h),
                    "prop22 trial " + trial + ": internal scratch var must stay hidden: " + h);
            }
            totalChecks++;
        }

        // Verify all 0..n-1 slots round-trip accurately on LExecutor (both select <=4 and jump-table >=5)
        int[] sizes = {2, 4, 5, 8};
        for(int n : sizes){
            StringBuilder sugar = new StringBuilder();
            sugar.append("unitpool p ").append(n).append(" value\n");
            sugar.append("set sum 0\n");
            sugar.append("forbegin i 0 1 lessThan ").append(n).append(" 4\n");
            sugar.append("op add v i 10\n");
            sugar.append("unitpoolop p set i v ~\n");
            sugar.append("blockend\n");
            sugar.append("forbegin j 0 1 lessThan ").append(n).append(" 8\n");
            sugar.append("unitpoolop p get j ~ got\n");
            sugar.append("op add sum sum got\n");
            sugar.append("blockend\n");
            String compiled = SugarCompiler.compile(sugar.toString(), SugarCompiler.FuncMode.normal);
            StringBuilder eb = new StringBuilder();
            for(String ln : compiled.split("\n")){
                String t = ln.trim();
                if(t.isEmpty() || t.startsWith("#") || t.startsWith("set __ls_sugar ")) continue;
                if(t.equals("set @counter 0")){
                    eb.append("stop\n");
                    continue;
                }
                eb.append(ln).append('\n');
            }
            LExecutor exec = new LExecutor();
            exec.load(LAssembler.assemble(eb.toString(), false));
            for(int step = 0; step < 500 && exec.counter.numval < exec.instructions.length; step++){
                exec.runOnce();
            }
            double expectedSum = 0;
            for(int k = 0; k < n; k++) expectedSum += (k + 10);
            mindustry.logic.LVar sv = exec.optionalVar("sum");
            assertTrue(sv != null && sv.numval == expectedSum,
                "prop22 unitpool size=" + n + " expected sum=" + expectedSum + " got=" + (sv == null ? "null" : sv.numval)
                    + "\nCODE:\n" + compiled);
            totalChecks++;
        }
    }

    /**
     * Property 23: Library functions whose calls live only in return expressions (including
     * nested calls in arguments) must enter the callee graph, hoist the reachable closure (plus
     * injected builtins when an intrinsic is used), embed exactly the used subset in
     * {@code __ls_lib}, exclude unreachable functions, and pass verifyRestore in both modes;
     * malformed expression calls (undefined / arity / direct or mutual recursion) are rejected
     * when the library is built.
     */
    private static void prop23LibraryExpressionCallGraph(Random rng){
        DataModules.register(new logicsugar.assist.data.ContainerModule());
        DataModules.registerParsers();
        for(int trial = 0; trial < 24; trial++){
            int depth = 2 + rng.nextInt(4);
            StringBuilder lib = new StringBuilder();
            int stmt = 0;
            String base = "prop_fn_" + trial + "_0";
            lib.append("funcdef ").append(base).append(" a ").append(stmt + 2).append('\n');
            lib.append("return \"a\"\nblockend\n");
            stmt += 3;
            String prev = base;
            for(int i = 1; i < depth; i++){
                String name = "prop_fn_" + trial + "_" + i;
                lib.append("funcdef ").append(name).append(" a ").append(stmt + 2).append('\n');
                boolean nested = rng.nextBoolean();
                String expr = nested ? prev + "(" + prev + "(a))" : prev + "(a)";
                lib.append("return \"").append(expr).append("\"\nblockend\n");
                stmt += 3;
                prev = name;
            }
            String decoy = "prop_fn_" + trial + "_unused";
            lib.append("funcdef ").append(decoy).append(" a ").append(stmt + 2).append('\n');
            lib.append("return \"a\"\nblockend\n");

            SugarFunctions.LibraryIndex library = SugarFunctions.buildLibrary(LAssembler.read(lib.toString(), true));
            String call = "set x " + (1 + rng.nextInt(20)) + "\nfunccall " + prev + " \"x\" out\nend\n";
            SugarCompiler.FuncMode mode = SugarCompiler.FuncMode.values()[rng.nextInt(2)];
            String compiled = SugarCompiler.compile(call, mode, library, lib.toString());
            String restored = SugarCompiler.restore(compiled);
            assertTrue(SugarCompiler.verifyRestore(compiled, restored),
                "prop23 trial " + trial + " (" + mode + "): verifyRestore failed");
            String embedded = SugarCompiler.libraryFromCode(compiled);
            assertTrue(embedded != null && embedded.contains("funcdef " + base) && embedded.contains("funcdef " + prev),
                "prop23 trial " + trial + " (" + mode + "): embedded library missed reachable expression callees");
            assertTrue(!embedded.contains("funcdef " + decoy),
                "prop23 trial " + trial + " (" + mode + "): unreachable decoy leaked into embedded library");
            String lowered = loweredPart(compiled);
            if(mode == SugarCompiler.FuncMode.normal){
                assertTrue(lowered.contains("__ls_func_" + base + "_entry:")
                        && lowered.contains("__ls_func_" + prev + "_entry:"),
                    "prop23 trial " + trial + ": reachable library expression callees were not hoisted");
                assertTrue(!lowered.contains("__ls_func_" + decoy + "_entry"),
                    "prop23 trial " + trial + ": unreachable decoy was hoisted");
            }
            totalChecks++;
        }

        // Intrinsic behind a library return expression must hoist its injected builtin.
        String stackLib = "funcdef push v 2\nreturn \"stack_push(s, v)\"\nblockend\n";
        SugarFunctions.LibraryIndex stackIndex = SugarFunctions.buildLibrary(LAssembler.read(stackLib, true));
        String stackProgram = "stack s cell1 0 4\nfunccall push \"7\" out\nend\n";
        for(SugarCompiler.FuncMode mode : SugarCompiler.FuncMode.values()){
            String compiled = SugarCompiler.compile(stackProgram, mode, stackIndex, stackLib);
            assertTrue(SugarCompiler.verifyRestore(compiled, SugarCompiler.restore(compiled)),
                "prop23 builtin (" + mode + "): verifyRestore failed");
            if(mode == SugarCompiler.FuncMode.normal){
                assertTrue(loweredPart(compiled).contains("__ls_func___ls_builtin_stkpush_entry:"),
                    "prop23: injected builtin behind library expression was not hoisted");
            }
            totalChecks++;
        }

        // Invalid expression calls are rejected at library build time.
        for(int trial = 0; trial < 12; trial++){
            String bad;
            switch(trial % 4){
                case 0 -> bad = "funcdef bad_" + trial + " a 2\nreturn \"missing_" + trial + "(a)\"\nblockend\n";
                case 1 -> bad = "funcdef bad_" + trial + " a 2\nreturn \"helper_" + trial + "(a, a)\"\nblockend\n"
                    + "funcdef helper_" + trial + " a 5\nreturn \"a\"\nblockend\n";
                case 2 -> bad = "funcdef rec_" + trial + " a 2\nreturn \"rec_" + trial + "(a)\"\nblockend\n";
                default -> bad = "funcdef r1_" + trial + " a 2\nreturn \"r2_" + trial + "(a)\"\nblockend\n"
                    + "funcdef r2_" + trial + " a 5\nreturn \"r1_" + trial + "(a)\"\nblockend\n";
            }
            boolean threw = false;
            try{
                SugarFunctions.buildLibrary(LAssembler.read(bad, true));
            }catch(IllegalArgumentException expected){
                threw = true;
            }
            assertTrue(threw, "prop23 trial " + trial + ": invalid library expression call was accepted (" + (trial % 4) + ")");
            totalChecks++;
        }
    }

    /**
     * Property 24: {@code type} is a normal variable in TS/Python code view, type alias
     * declarations still skip cleanly, and comparing {@code .type} with a string literal emits
     * exactly the {@code ts.sem.type-string-compare} warning while content constants do not.
     */
    private static void prop24TypeKeywordAndTypeStringWarning(Random rng){
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);
        TsDiagnosticsEngine.AnalysisContext tsCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.TS);
        TsDiagnosticsEngine.AnalysisContext pyCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.PYTHON);
        String[] strings = {"switch", "router", "message", "door", "conveyor", ""};
        String[] ops = {"==", "!=", "===", "!=="};

        for(int trial = 0; trial < 24; trial++){
            int value = rng.nextInt(80);
            boolean python = (trial % 2) == 0;
            String src = python
                ? "type = link.type\n"
                    + "if type is None:\n  print(" + value + ")\n"
                    + "type = " + value + "\nprint(type)\n"
                : "type = link.type;\n"
                    + "if (type === null) { print(" + value + "); }\n"
                    + "type = " + value + ";\nprint(type);\n";
            TsToSugar.Result res = TsBridge.tsToSugar(src, python ? pyCtx : tsCtx);
            for(TsDiagnostic d : res.diagnostics){
                assertTrue(d.severity != TsDiagnostic.Severity.ERROR,
                    "prop24 trial " + trial + ": type-variable error " + d);
            }
            assertTrue(res.sugarCode != null && res.sugarCode.contains("sensor type link @type"),
                "prop24 trial " + trial + ": .type assignment was not lowered: " + res.diagnostics);
            assertTrue(res.sugarCode.contains("ifbegin type strictEqual null"),
                "prop24 trial " + trial + ": type null check missing: " + res.sugarCode);
            assertTrue(res.sugarCode.contains("set type " + value),
                "prop24 trial " + trial + ": type scalar assignment missing: " + res.sugarCode);
            String compiled = SugarCompiler.compile(res.sugarCode);
            assertTrue(SugarCompiler.verifyRestore(compiled, SugarCompiler.restore(compiled)),
                "prop24 trial " + trial + ": type-variable program failed verifyRestore");
            totalChecks++;
        }

        // Generic type aliases remain skipped and do not swallow the next statement.
        for(int trial = 0; trial < 10; trial++){
            int value = rng.nextInt(50);
            String alias = "prop_Alias_" + trial;
            String src = "type " + alias + "<T> = number;\nlet x = " + value + ";\n";
            TsToSugar.Result res = TsBridge.tsToSugar(src, tsCtx);
            for(TsDiagnostic d : res.diagnostics){
                assertTrue(d.severity != TsDiagnostic.Severity.ERROR,
                    "prop24 alias trial " + trial + ": unexpected error " + d);
            }
            assertTrue(res.sugarCode != null && res.sugarCode.contains("set x " + value),
                "prop24 alias trial " + trial + ": alias swallowed following statement: " + res.sugarCode);
            totalChecks++;
        }

        // `.type` compared with a string literal warns in both operand orders and all equality ops.
        for(int trial = 0; trial < 24; trial++){
            String op = ops[rng.nextInt(ops.length)];
            String lit = strings[rng.nextInt(strings.length)];
            boolean reversed = rng.nextBoolean();
            String cmp = reversed ? "\"" + lit + "\" " + op + " link.type" : "link.type " + op + " \"" + lit + "\"";
            String warnSrc = "if (" + cmp + ") { print(1); }\n";
            TsDiagnosticsEngine.FastResult warn = TsDiagnosticsEngine.analyzeFast(warnSrc, 1L, tsCtx, null);
            assertTrue(findCode(warn.diagnostics, "ts.sem.type-string-compare") != null,
                "prop24 trial " + trial + ": missing .type string warning for " + cmp + ": " + warn.diagnostics);
            assertTrue(warn.errorCount == 0,
                "prop24 trial " + trial + ": .type warning must not produce errors: " + warn.diagnostics);
            String positiveSrc = "if (link.type " + op + " @switch) { print(1); }\n";
            TsDiagnosticsEngine.FastResult positive = TsDiagnosticsEngine.analyzeFast(positiveSrc, 1L, tsCtx, null);
            assertTrue(findCode(positive.diagnostics, "ts.sem.type-string-compare") == null,
                "prop24 trial " + trial + ": @switch comparison must not warn: " + positive.diagnostics);
            totalChecks++;
        }
    }

    /**
     * Property 25: {@code iterlinks()} in Python / TS / C++ lowers to the existing loop cards
     * with a unique hidden index per loop, skips null entries via strictEqual/continue, compiles
     * and verifies in both function modes, rejects arguments, and iterates exactly {@code @links}
     * times on LExecutor while null link slots keep the user body from running.
     */
    private static void prop25IterLinksDesugarAndRuntime(Random rng){
        String[] varNames = {"link", "bld", "target", "节点", "sensorUnit"};
        for(int trial = 0; trial < 24; trial++){
            CodeLanguage lang = CodeLanguage.values()[trial % 3];
            String v = varNames[rng.nextInt(varNames.length)];
            String stmt;
            if(lang == CodeLanguage.PYTHON){
                stmt = "print(" + v + ")";
            }else{
                stmt = "print(" + v + ");";
            }
            String src;
            if(lang == CodeLanguage.PYTHON){
                src = "for " + v + " in iterlinks():\n  " + stmt + "\n";
            }else if(lang == CodeLanguage.TS){
                src = "for (const " + v + " of iterlinks()) {\n  " + stmt + "\n}\n";
            }else{
                src = "for (auto " + v + " : iterlinks()) {\n  " + stmt + "\n}\n";
            }
            TsDiagnosticsEngine.AnalysisContext ctx =
                TsDiagnosticsEngine.AnalysisContext.simple(false, lang);
            TsToSugar.Result lowered = TsBridge.tsToSugar(src, ctx);
            for(TsDiagnostic d : lowered.diagnostics){
                assertTrue(d.severity != TsDiagnostic.Severity.ERROR,
                    "prop25 trial " + trial + " (" + lang + "): iterlinks error " + d);
            }
            assertTrue(lowered.sugarCode != null
                    && lowered.sugarCode.contains("forbegin __lsi_iterlinks_0 0 1 lessThan @links")
                    && lowered.sugarCode.contains("getlink " + v + " __lsi_iterlinks_0")
                    && lowered.sugarCode.contains("ifbegin " + v + " strictEqual null")
                    && lowered.sugarCode.contains("continue"),
                "prop25 trial " + trial + " (" + lang + "): malformed desugar:\n" + lowered.sugarCode);
            SugarCompiler.FuncMode mode = SugarCompiler.FuncMode.values()[rng.nextInt(2)];
            String compiled = SugarCompiler.compile(lowered.sugarCode, mode);
            assertTrue(SugarCompiler.verifyRestore(compiled, SugarCompiler.restore(compiled)),
                "prop25 trial " + trial + " (" + lang + "/" + mode + "): iterlinks failed verifyRestore");
            totalChecks++;
        }

        // Nested and sequential loops get distinct indexes; break/continue remain compressible.
        String nested = "for a in iterlinks():\n"
            + "  for b in iterlinks():\n"
            + "    if b is None:\n      continue\n    break\n"
            + "for c in iterlinks():\n  print(c)\n";
        TsToSugar.Result nestedRes = TsBridge.tsToSugar(nested,
            TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.PYTHON));
        assertTrue(nestedRes.sugarCode.contains("__lsi_iterlinks_0")
                && nestedRes.sugarCode.contains("__lsi_iterlinks_1")
                && nestedRes.sugarCode.contains("__lsi_iterlinks_2"),
            "prop25: nested/sequential iterlinks indexes were not unique:\n" + nestedRes.sugarCode);
        totalChecks++;

        // iterlinks(...) arguments are rejected.
        for(int trial = 0; trial < 6; trial++){
            String src = "for link in iterlinks(" + trial + "):\n  print(link)\n";
            TsToSugar.Result bad = TsBridge.tsToSugar(src,
                TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.PYTHON));
            assertTrue(findCode(bad.diagnostics, "ts.parse.iterlinks-args") != null,
                "prop25: iterlinks with arguments was not rejected: " + bad.diagnostics);
            totalChecks++;
        }

        // Runtime: @links = 0/1/2/5 with null link slots iterates the guard and skips the body.
        String runtimeSource = "count = 0\nfor link in iterlinks():\n  count += 1\n";
        TsToSugar.Result runtimeRes = TsBridge.tsToSugar(runtimeSource,
            TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.PYTHON));
        String runtimeMlog = SugarCompiler.compile(runtimeRes.sugarCode);
        GlobalVars previousVars = Vars.logicVars;
        try{
            Vars.logicVars = new GlobalVars();
            Vars.logicVars.put("null", null, false, true);
            Vars.logicVars.putEntry("false", 0);
            Vars.logicVars.putEntry("true", 1);
            for(int links : new int[]{0, 1, 2, 5}){
                LExecutor executor = new LExecutor();
                executor.load(LAssembler.assemble(runtimeMlog, true));
                mindustry.logic.LVar linksVar = executor.optionalVar("@links");
                assertTrue(linksVar != null, "prop25: @links missing");
                linksVar.setnum(links);
                executor.links = new mindustry.gen.Building[links];
                for(int step = 0; step < 20000; step++){
                    if(executor.counter.numval < 0 || executor.counter.numval >= executor.instructions.length) break;
                    if(step > 0 && executor.counter.numval == 0) break;
                    executor.runOnce();
                }
                mindustry.logic.LVar idx = executor.optionalVar("__lsi_iterlinks_0");
                assertTrue(idx != null && Math.abs(idx.num() - links) < 1e-9,
                    "prop25: @links=" + links + " ended with idx=" + (idx == null ? "missing" : idx.num()));
                mindustry.logic.LVar count = executor.optionalVar("count");
                assertTrue(count != null && Math.abs(count.num()) < 1e-9,
                    "prop25: null links entered loop body, count=" + (count == null ? "missing" : count.num()));
                totalChecks++;
            }
        }finally{
            Vars.logicVars = previousVars;
        }
    }

    /**
     * Property 26: Near the 1000-instruction budget, sharded carriers must either compile into a
     * fully recoverable program (restore + verifyRestore) or fail closed with an instruction
     * budget error mentioning the source carrier — never silently drop the carrier.
     */
    private static void prop26CarrierBudgetFailClosedOrVerified(Random rng){
        String alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        boolean sawSuccess = false, sawFailure = false, sawCarrierHint = false;
        for(int trial = 0; trial < 10; trial++){
            boolean heavy = (trial % 2) == 1;
            int n = heavy ? 995 + rng.nextInt(2) : 984 + rng.nextInt(6);
            int payloadLen = heavy ? 280 + rng.nextInt(50) : 30 + rng.nextInt(70);
            StringBuilder src = new StringBuilder("comment \"seed\"\n");
            for(int i = 0; i < n; i++){
                src.append("set v").append(i).append(" \"");
                for(int j = 0; j < payloadLen; j++){
                    src.append(alphabet.charAt(rng.nextInt(alphabet.length())));
                }
                src.append("\"\n");
            }
            String source = src.toString();
            try{
                String compiled = SugarCompiler.compile(source);
                sawSuccess = true;
                String restored = SugarCompiler.restore(compiled);
                assertTrue(source.equals(restored),
                    "prop26 trial " + trial + ": successful compile lost/changed the sugar source");
                assertTrue(SugarCompiler.verifyRestore(compiled, restored),
                    "prop26 trial " + trial + ": successful compile failed verifyRestore");
                totalChecks++;
            }catch(IllegalArgumentException expected){
                sawFailure = true;
                String msg = String.valueOf(expected.getMessage());
                assertTrue(msg.contains("instructions"),
                    "prop26 trial " + trial + ": unexpected rejection message: " + msg);
                if(msg.contains("carrier") || msg.contains("shard")) sawCarrierHint = true;
                totalChecks++;
            }
        }
        assertTrue(sawSuccess, "prop26: no trial succeeded near the budget");
        assertTrue(sawFailure, "prop26: no oversize trial was refused");
        assertTrue(sawCarrierHint, "prop26: oversize refusal did not explain the carrier/shard reason");
    }


    /**
     * Property 27: Assigning a binary/unary op directly to @counter (e.g. {@code @counter = @counter + 1})
     * lowers to a single {@code op ... @counter ...} instruction with zero {@code _t0} temporaries.
     */
    private static void prop27AtBuiltinDirectAssignNoTemp(Random rng){
        String[] ops = {"+", "-", "*"};
        String[] mlogOps = {"add", "sub", "mul"};
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);
        for(int trial = 0; trial < 30; trial++){
            CodeLanguage lang = CodeLanguage.values()[trial % 3];
            int opIdx = rng.nextInt(ops.length);
            int delta = 1 + rng.nextInt(15);
            String semi = lang == CodeLanguage.PYTHON ? "" : ";";
            String srcCode = "@counter = @counter " + ops[opIdx] + " " + delta + semi;
            TsDiagnosticsEngine.AnalysisContext aCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, lang);
            TsDiagnosticsEngine.DeepResult res = TsBridge.compile(srcCode, aCtx, cCtx);
            assertTrue(res.errorCount == 0 && res.sugarCode != null,
                "prop27 trial " + trial + " (" + lang + ") failed: " + res.allDiagnostics);
            assertTrue(!res.sugarCode.contains("_t0") && !res.sugarCode.contains("_tmp0"),
                "prop27 trial " + trial + " leaked temp for '" + srcCode + "':\n" + res.sugarCode);
            String expected = "op " + mlogOps[opIdx] + " @counter @counter " + delta;
            assertTrue(res.sugarCode.trim().equals(expected),
                "prop27 trial " + trial + ": expected '" + expected + "', got:\n" + res.sugarCode);
            totalChecks++;
        }
    }

    /**
     * Property 28: Undo/redo cursor placement always lands at the exact end of the undone/redone
     * content across randomized insertions, deletions, replacements, and repeated-char edits.
     */
    private static void prop28UndoRedoCursorEndOfEdit(Random rng){
        String alpha = "abcdefxyz0123456789 _\n";
        for(int trial = 0; trial < 60; trial++){
            int preLen = rng.nextInt(18);
            int midOldLen = rng.nextInt(14);
            int midNewLen = rng.nextInt(14);
            int sufLen = rng.nextInt(18);
            StringBuilder pre = new StringBuilder();
            for(int i = 0; i < preLen; i++) pre.append(alpha.charAt(rng.nextInt(alpha.length())));
            StringBuilder suf = new StringBuilder();
            for(int i = 0; i < sufLen; i++) suf.append(alpha.charAt(rng.nextInt(alpha.length())));
            StringBuilder midOld = new StringBuilder();
            for(int i = 0; i < midOldLen; i++) midOld.append(alpha.charAt(rng.nextInt(alpha.length())));
            StringBuilder midNew = new StringBuilder();
            for(int i = 0; i < midNewLen; i++) midNew.append(alpha.charAt(rng.nextInt(alpha.length())));
            // Guarantee boundary distinctness when both mids are non-empty or one is empty
            String before = pre + "P" + midOld + "Q" + suf;
            String after = pre + "P" + midNew + "Q" + suf;
            int expectedRedo = pre.length() + 1 + midNew.length();
            int expectedUndo = pre.length() + 1 + midOld.length();
            if(!midOld.toString().equals(midNew.toString())){
                int redoPos = logicsugar.assist.ts.ui.TsCodeEditorView.computeEditEndCursor(before, after);
                int undoPos = logicsugar.assist.ts.ui.TsCodeEditorView.computeEditEndCursor(after, before);
                assertTrue(redoPos >= 0 && redoPos <= after.length(),
                    "prop28 redoPos out of bounds: " + redoPos);
                assertTrue(undoPos >= 0 && undoPos <= before.length(),
                    "prop28 undoPos out of bounds: " + undoPos);
                // Because of possible matching suffix inside midOld/midNew, redoPos <= expectedRedo
                assertTrue(redoPos <= expectedRedo && redoPos >= pre.length() + 1,
                    "prop28 redoPos=" + redoPos + " outside [" + (pre.length() + 1) + "," + expectedRedo + "]");
                assertTrue(undoPos <= expectedUndo && undoPos >= pre.length() + 1,
                    "prop28 undoPos=" + undoPos + " outside [" + (pre.length() + 1) + "," + expectedUndo + "]");
                totalChecks++;
            }
        }
        // Exact deterministic sanity checks
        assertTrue(logicsugar.assist.ts.ui.TsCodeEditorView.computeEditEndCursor("a = 1", "a = 123") == 7, "append end");
        assertTrue(logicsugar.assist.ts.ui.TsCodeEditorView.computeEditEndCursor("a = 123", "a = 1") == 5, "undo append");
        assertTrue(logicsugar.assist.ts.ui.TsCodeEditorView.computeEditEndCursor("x = foo + 1", "x =  + 1") == 4, "delete mid");
        assertTrue(logicsugar.assist.ts.ui.TsCodeEditorView.computeEditEndCursor("x =  + 1", "x = foo + 1") == 7, "undo delete mid");
        assertTrue(logicsugar.assist.ts.ui.TsCodeEditorView.computeEditEndCursor("aaa", "aaaa") == 4, "repeat char insert");
        assertTrue(logicsugar.assist.ts.ui.TsCodeEditorView.computeEditEndCursor("aaaa", "aaa") == 3, "repeat char undo");
        totalChecks += 6;
    }

    /**
     * Property 29: 3+ operand arithmetic expressions containing variables/builtins (e.g.
     * {@code a = @thisx * 2 + 1}) never expose {@code _tmp0} temporaries when round-tripped
     * through {@code SugarToTs} (both with {@code # @ls-expr-card-chain} markers and without).
     */
    private static void prop29MultiOperandExprNoTempLeakInCodeView(Random rng){
        String[] lhsVars = {"a", "res", "pos", "val"};
        String[] baseVars = {"@thisx", "@thisy", "x", "speed"};
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);
        for(int trial = 0; trial < 36; trial++){
            CodeLanguage lang = CodeLanguage.values()[trial % 3];
            String dst = lhsVars[rng.nextInt(lhsVars.length)];
            String base = baseVars[rng.nextInt(baseVars.length)];
            int k1 = 2 + rng.nextInt(9);
            int k2 = 1 + rng.nextInt(9);
            String semi = lang == CodeLanguage.PYTHON ? "" : ";";
            String decl = lang == CodeLanguage.PYTHON ? "" : (lang == CodeLanguage.CPP ? "auto " : "let ");
            String srcCode = (trial == 0)
                ? ("a = @thisx * 2 + 1" + semi)
                : ((base.startsWith("@") ? "" : (decl + base + " = 3" + semi + "\n"))
                    + decl + dst + " = " + base + " * " + k1 + " + " + k2 + semi);
            TsDiagnosticsEngine.AnalysisContext aCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, lang);
            TsDiagnosticsEngine.DeepResult res = TsBridge.compile(srcCode, aCtx, cCtx);
            assertTrue(res.errorCount == 0 && res.sugarCode != null,
                "prop29 trial " + trial + " compile failed: " + res.allDiagnostics);

            // 1) Round-trip with # @ls-expr-card-chain marker intact
            SugarToTs.EmitResult markedRt = TsBridge.sugarToCode(res.sugarCode, false, lang);
            assertTrue(!markedRt.tsCode.contains("_tmp") && !markedRt.tsCode.contains("_t0"),
                "prop29 trial " + trial + " (marked) leaked temp:\n" + markedRt.tsCode);

            // 2) Round-trip with markers stripped (unmarked op _0 chain, e.g. raw mlog / canvas.save())
            StringBuilder stripped = new StringBuilder();
            for(String ln : res.sugarCode.split("\r?\n")){
                if(!ln.trim().startsWith("# @ls-expr-card")) stripped.append(ln).append('\n');
            }
            SugarToTs.EmitResult unmarkedRt = TsBridge.sugarToCode(stripped.toString(), false, lang);
            assertTrue(!unmarkedRt.tsCode.contains("_tmp") && !unmarkedRt.tsCode.contains("_t0"),
                "prop29 trial " + trial + " (unmarked) leaked temp:\n" + unmarkedRt.tsCode);

            // Re-compiling the round-tripped code must still succeed cleanly
            TsDiagnosticsEngine.DeepResult recompiled = TsBridge.compile(unmarkedRt.tsCode, aCtx, cCtx);
            assertTrue(recompiled.errorCount == 0,
                "prop29 trial " + trial + " recompile failed: " + recompiled.allDiagnostics + "\ncode:\n" + unmarkedRt.tsCode);
            totalChecks++;
        }
    }

    /**
     * Property 30: Operating on a non-existent unitpool in Code View reports the error on the
     * exact offending line (never mis-attributed to line 1).
     */
    private static void prop30UnknownUnitPoolReportsExactLine(Random rng){
        String[] poolNames = {"missingPool", "ghost_squad", "u_missing", "noSuchPool"};
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);
        for(int trial = 0; trial < 30; trial++){
            CodeLanguage lang = CodeLanguage.values()[trial % 3];
            String semi = lang == CodeLanguage.PYTHON ? "" : ";";
            String decl = lang == CodeLanguage.PYTHON ? "" : (lang == CodeLanguage.CPP ? "auto " : "let ");
            int prefixLines = 2 + rng.nextInt(8);
            StringBuilder sb = new StringBuilder();
            for(int k = 0; k < prefixLines; k++){
                sb.append(decl).append("v").append(k).append(" = ").append(k).append(semi).append('\n');
            }
            String badPool = poolNames[rng.nextInt(poolNames.length)];
            int expectedLine = prefixLines + 1;
            int opKind = trial % 5;
            switch(opKind){
                case 0: sb.append(badPool).append(".bind(0)").append(semi); break;
                case 1: sb.append(badPool).append(".set(0, @unit)").append(semi); break;
                case 2: sb.append(decl).append("u = ").append(badPool).append(".get(0)").append(semi); break;
                case 3: sb.append(badPool).append(".writeFlag(0, 123)").append(semi); break;
                default: sb.append(decl).append("f = ").append(badPool).append(".readFlag(0)").append(semi); break;
            }
            TsDiagnosticsEngine.AnalysisContext aCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, lang);
            TsDiagnosticsEngine.DeepResult res = TsBridge.compile(sb.toString(), aCtx, cCtx);
            assertTrue(res.errorCount > 0,
                "prop30 trial " + trial + ": expected error for unknown unitpool '" + badPool + "'");
            boolean matchedExactLine = false;
            for(TsDiagnostic d : res.allDiagnostics){
                if(d.severity == TsDiagnostic.Severity.ERROR && d.line == expectedLine){
                    matchedExactLine = true;
                    break;
                }
            }
            assertTrue(matchedExactLine,
                "prop30 trial " + trial + " (opKind=" + opKind + ", " + lang + "): expected error on line "
                    + expectedLine + ", got: " + res.allDiagnostics);
            totalChecks++;
        }
    }

    private static String loweredPart(String compiled){
        StringBuilder out = new StringBuilder();
        for(String line : compiled.replace("\r\n", "\n").split("\n", -1)){
            if(SugarCompiler.isMarkerBeginLine(line)) break;
            out.append(line).append('\n');
        }
        return out.toString();
    }

    private static void assertTrue(boolean cond, String msg){
        if(!cond) throw new AssertionError(msg);
    }

    private static void prop31MultipleUnmarkedExprChainsFoldWithoutTempLeak(Random rng){
        String[] lhsVars = {"a", "b", "c", "d"};
        String[] srcVars = {"@thisx", "x", "y", "z"};
        for(int t = 0; t < 15; t++){
            int count = 2 + rng.nextInt(3);
            StringBuilder mlog = new StringBuilder();
            for(int k = 0; k < count; k++){
                String v = srcVars[(t + k) % srcVars.length];
                int m = 2 + rng.nextInt(7);
                int add = 1 + rng.nextInt(9);
                mlog.append("op mul _0 ").append(v).append(' ').append(m).append('\n');
                mlog.append("op add ").append(lhsVars[k]).append(" _0 ").append(add).append('\n');
            }
            for(CodeLanguage lang : new CodeLanguage[]{CodeLanguage.TS, CodeLanguage.PYTHON}){
                String code = SugarToTs.emit(mlog.toString(), false, lang).tsCode;
                assertTrue(!code.contains("_tmp0") && !code.contains("_tmp1"),
                    "prop31: multiple unmarked chains leaked temp in " + lang + ":\n" + code);
                for(int k = 0; k < count; k++){
                    assertTrue(code.contains(lhsVars[k] + " ="),
                        "prop31: missing folded target " + lhsVars[k] + " in " + lang + ":\n" + code);
                }
                totalChecks++;
            }
        }
        String sensorChain = "sensor _0 @unit @x\nop mul _1 _0 2\nop add res _1 1\n";
        String sensorCode = SugarToTs.emit(sensorChain, false, CodeLanguage.TS).tsCode;
        assertTrue(!sensorCode.contains("_tmp0") && !sensorCode.contains("_tmp1"),
            "prop31: unmarked sensor chain leaked temp:\n" + sensorCode);
        totalChecks++;
    }

    private static void prop32CompoundBitwiseAndPowAssignments(Random rng){
        String[][] ops = {
            {"**=", "pow"},
            {"&=", "and"},
            {"|=", "or"},
            {"^=", "xor"},
            {"<<=", "shl"},
            {">>=", "shr"}
        };
        String[] vars = {"x", "mask", "u-val"};
        TsDiagnosticsEngine.AnalysisContext aCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.TS);
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);
        for(String[] pair : ops){
            for(String v : vars){
                int n = 1 + rng.nextInt(5);
                String src = "let " + v + " = 4;\n" + v + " " + pair[0] + " " + n + ";\n";
                TsDiagnosticsEngine.DeepResult r = TsBridge.compile(src, aCtx, cCtx);
                assertTrue(r.errorCount == 0,
                    "prop32: unexpected diagnostics for " + pair[0] + " on " + v + ": " + r.allDiagnostics);
                assertTrue(r.sugarCode.contains("op " + pair[1] + " " + v + " " + v + " " + n),
                    "prop32: expected 'op " + pair[1] + " " + v + " " + v + " " + n + "', got:\n" + r.sugarCode);
                totalChecks++;
            }
        }
    }

    private static void prop33PythonCondUnaryBangAndStrictEq(){
        String mlog = "ifbegin expr \"!x && y\" 2\nprint 1\nblockend\n";
        String py = SugarToTs.emit(mlog, false, CodeLanguage.PYTHON).tsCode;
        assertTrue(py.contains("not x and y") && !py.contains("!x") && !py.contains("  and  "),
            "prop33: Python pyCond failed to convert !x && y cleanly:\n" + py);
        totalChecks++;

        String mlog2 = "ifbegin expr \"a === b\" 2\nprint 1\nblockend\n";
        String py2 = SugarToTs.emit(mlog2, false, CodeLanguage.PYTHON).tsCode;
        assertTrue(!py2.contains("==="),
            "prop33: Python pyCond leaked ===:\n" + py2);
        totalChecks++;
    }

    private static void prop34DiagnosticsExactLineWithFuncDefAndMultiThread(Random rng){
        TsDiagnosticsEngine.AnalysisContext aCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.TS);
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);

        // 1. Error inside called funcdef must report exact line inside funcdef (never line 1/2)
        for(int pad = 0; pad < 4; pad++){
            StringBuilder sb = new StringBuilder();
            for(int k = 0; k < pad; k++) sb.append("let p").append(k).append(" = ").append(k).append(";\n");
            sb.append("function f() {\n");
            sb.append("  let c = 3;\n");
            int expectedLine = pad + 3;
            sb.append("  noSuchFunc_prop34();\n");
            sb.append("}\n");
            sb.append("f();\n");
            TsDiagnosticsEngine.DeepResult deep = TsBridge.compile(sb.toString(), aCtx, cCtx);
            assertTrue(deep.errorCount > 0, "prop34: expected compile error inside funcdef");
            boolean matchedLine = false;
            for(TsDiagnostic d : deep.allDiagnostics){
                if(d.severity == TsDiagnostic.Severity.ERROR && d.line == expectedLine) matchedLine = true;
            }
            assertTrue(matchedLine,
                "prop34: error inside funcdef should report line " + expectedLine + ", got: " + deep.allDiagnostics);
            totalChecks++;
        }

        // 2. unitpool declared inside a function used earlier must NOT emit false-positive unknown-unitpool
        String nestedPool = "function useIt() {\n  p.bind(0);\n}\nfunction makeIt() {\n  const p = unitpool(4);\n}\nuseIt();\n";
        TsDiagnosticsEngine.DeepResult poolDeep = TsBridge.compile(nestedPool, aCtx, cCtx);
        for(TsDiagnostic d : poolDeep.allDiagnostics){
            assertTrue(!"ts.sem.unknown-unitpool".equals(d.code),
                "prop34: false positive ts.sem.unknown-unitpool for nested unitpool: " + d);
        }
        totalChecks++;

        // 3. Nested worker inside worker on line 3+ must report exact line (not line 1)
        String nestedWorker = "let a = 1;\nlet b = 2;\nworker(processor1, () => {\n  worker(processor2, () => {\n    print(1);\n  });\n});\n";
        TsDiagnosticsEngine.DeepResult mtDeep = TsBridge.compile(nestedWorker, aCtx, cCtx);
        assertTrue(mtDeep.errorCount > 0, "prop34: expected nested worker error");
        boolean mtLineOk = false;
        for(TsDiagnostic d : mtDeep.allDiagnostics){
            if(d.severity == TsDiagnostic.Severity.ERROR && d.line == 3) mtLineOk = true;
        }
        assertTrue(mtLineOk,
            "prop34: nested worker error should report line 3, got: " + mtDeep.allDiagnostics);
        totalChecks++;

        // 4. Direct Sugar unitpool(0) and flaglayout("badspec") at statement 2 include "at statement 2"
        for(String sugar : new String[]{
            "set a 1\nset b 2\nunitpool p 0\n",
            "set a 1\nset b 2\nflaglayout fl \"badspec\"\n"
        }){
            boolean threwWithIdx = false;
            try{
                mindustry.logic.SugarCompiler.compile(sugar);
            }catch(IllegalArgumentException e){
                threwWithIdx = e.getMessage() != null && e.getMessage().contains("at statement 2");
            }
            assertTrue(threwWithIdx, "prop34: expected 'at statement 2' for Sugar:\n" + sugar);
            totalChecks++;
        }
    }

    /**
     * Issue #47: hyphenated @ identifiers in conditions/expressions/ternary/return must never split into subtraction.
     * Issue #45: match sensor getters, return sensor getters, Python ternary/and, array assignments, compound +=.
     * New setting: logicsugar.reconstructMlog default-true gating in SugarDecompiler.openingSource.
     */
    private static void prop35Issues45_46_47AndReconstructSetting(){
        TsDiagnosticsEngine.AnalysisContext pyCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.PYTHON);
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);

        // === Issue #47: @pyratite-mixer in if / return / ternary ===
        String py47 = ""
            + "if link.type == @pyratite-mixer:\n"
            + "  a = 1\n"
            + "x = 1 if link.type == @pyratite-mixer else 2\n"
            + "def isMixer(b):\n"
            + "  return b.type == @pyratite-mixer\n";
        TsDiagnosticsEngine.DeepResult r47 = TsBridge.compile(py47, pyCtx, cCtx);
        assertTrue(r47.errorCount == 0, "prop35(#47): compile errors: " + r47.allDiagnostics);
        assertTrue(!r47.sugarCode.contains("op sub"), "prop35(#47): must not split @pyratite-mixer into op sub:\n" + r47.sugarCode);
        String rt47 = SugarToTs.emit(r47.sugarCode, false, CodeLanguage.PYTHON).tsCode;
        assertTrue(rt47.contains("if link.type == @pyratite-mixer:"), "prop35(#47): if condition lost @pyratite-mixer:\n" + rt47);
        assertTrue(!rt47.contains("@pyratite - mixer"), "prop35(#47): split into subtraction:\n" + rt47);
        assertTrue(rt47.contains("return b.type == @pyratite-mixer"), "prop35(#47): return lost @pyratite-mixer:\n" + rt47);
        assertTrue(rt47.contains("1 if link.type == @pyratite-mixer else 2") || rt47.contains("1 if (link.type == @pyratite-mixer) else 2"),
            "prop35(#47): ternary lost Python syntax or @pyratite-mixer:\n" + rt47);
        String mlog47 = mindustry.logic.SugarCompiler.stripMarkers(mindustry.logic.SugarCompiler.compile(r47.sugarCode));
        assertTrue(!mlog47.contains("op sub"), "prop35(#47): compiled mlog split @pyratite-mixer:\n" + mlog47);
        assertTrue(mlog47.contains("notEqual __ls_cond_0 @pyratite-mixer"), "prop35(#47): fused jump missing @pyratite-mixer:\n" + mlog47);
        totalChecks += 7;

        // === Issue #45a: match sensor getter + case return sensor getter ===
        String py45a = ""
            + "def itemIndex(item):\n"
            + "  match item.config:\n"
            + "    case @coal:\n"
            + "      return 0\n"
            + "    case _:\n"
            + "      return null\n"
            + "def itemCount(link, index):\n"
            + "  match index:\n"
            + "    case 0:\n"
            + "      return link.coal\n"
            + "    case 1:\n"
            + "      return link.sand\n"
            + "    case _:\n"
            + "      return -1\n";
        TsDiagnosticsEngine.DeepResult r45a = TsBridge.compile(py45a, pyCtx, cCtx);
        assertTrue(r45a.errorCount == 0, "prop35(#45a): compile errors: " + r45a.allDiagnostics);
        String rt45a = SugarToTs.emit(r45a.sugarCode, false, CodeLanguage.PYTHON).tsCode;
        assertTrue(rt45a.contains("match item.config:"), "prop35(#45a): match sensor getter unfolded:\n" + rt45a);
        assertTrue(rt45a.contains("return link.coal"), "prop35(#45a): return link.coal unfolded:\n" + rt45a);
        assertTrue(rt45a.contains("return link.sand"), "prop35(#45a): return link.sand unfolded:\n" + rt45a);
        assertTrue(!rt45a.contains("_t0"), "prop35(#45a): leaked _t0 temp:\n" + rt45a);
        totalChecks += 5;

        // === Issue #45b: Python ternary + `and` in return ===
        String py45b = ""
            + "def itemNeeds(link, count):\n"
            + "  return link.itemCapacity - count if count >= 0 and count <= link.itemCapacity else 0\n";
        TsDiagnosticsEngine.DeepResult r45b = TsBridge.compile(py45b, pyCtx, cCtx);
        assertTrue(r45b.errorCount == 0, "prop35(#45b): compile errors: " + r45b.allDiagnostics);
        String rt45b = SugarToTs.emit(r45b.sugarCode, false, CodeLanguage.PYTHON).tsCode;
        assertTrue(!rt45b.contains("&&") && !rt45b.contains("?"),
            "prop35(#45b): leaked JS && or ? : in Python mode:\n" + rt45b);
        assertTrue(rt45b.contains(" and ") && rt45b.contains(" if ") && rt45b.contains(" else "),
            "prop35(#45b): expected Python and / if-else ternary:\n" + rt45b);
        totalChecks += 3;

        // === Issue #45c: Array assignments + Blocks->Code without expr hints ===
        String py45c = ""
            + "for i in range(0, 6):\n"
            + "  counts[i] = 0\n"
            + "if needs != 0:\n"
            + "  counts[i] += needs\n"
            + "counts[3 + index] = 1 if counts[index] != 0 else 0\n";
        TsDiagnosticsEngine.DeepResult r45c = TsBridge.compile(py45c, pyCtx, cCtx);
        assertTrue(r45c.errorCount == 0, "prop35(#45c): compile errors: " + r45c.allDiagnostics);
        String rt45c = SugarToTs.emit(r45c.sugarCode, false, CodeLanguage.PYTHON).tsCode;
        assertTrue(rt45c.contains("counts[i] = 0"), "prop35(#45c): counts[i] = 0 unfolded:\n" + rt45c);
        assertTrue(rt45c.contains("counts[i] += needs"), "prop35(#45c): counts[i] += needs unfolded:\n" + rt45c);
        assertTrue(rt45c.contains("counts[3 + index] = ") && !rt45c.contains("write(") && !rt45c.contains("?"),
            "prop35(#45c): counts[3 + index] unfolded or leaked ? : :\n" + rt45c);
        // Simulate Blocks->Code switch without `# @ls-expr-card-chain` hints:
        String strippedHints = r45c.sugarCode.replaceAll("(?m)^# @ls-expr-card.*\n?", "");
        String rt45cNoHint = SugarToTs.emit(strippedHints, false, CodeLanguage.PYTHON).tsCode;
        assertTrue(!rt45cNoHint.contains("_tmp0") && !rt45cNoHint.contains("write("),
            "prop35(#45c no-hint): Blocks->Code leaked _tmp0 or write():\n" + rt45cNoHint);
        totalChecks += 5;

        // === Issue #45d: Compound assignment `num += 1` ===
        String py45d = "num = 0\nnum += 1\n";
        TsDiagnosticsEngine.DeepResult r45d = TsBridge.compile(py45d, pyCtx, cCtx);
        assertTrue(r45d.errorCount == 0, "prop35(#45d): compile errors: " + r45d.allDiagnostics);
        String rt45d = SugarToTs.emit(r45d.sugarCode, false, CodeLanguage.PYTHON).tsCode;
        assertTrue(rt45d.contains("num += 1"), "prop35(#45d): num += 1 unfolded:\n" + rt45d);
        totalChecks += 2;

        // === New Setting: logicsugar.reconstructMlog default true ===
        assertTrue(logicsugar.LogicSugarSettings.reconstructMlog(),
            "prop35(setting): reconstructMlog must default to true");
        totalChecks++;
    }

    /**
     * Property 36: UnitPool inline jump-table mode (default remains shared @counter subroutine).
     * Verifies TS/Python/C++ round-trip bijection, zero subroutine emission, 4-instruction raw
     * variable read/write/bind, and exact LExecutor runtime semantics for both raw and bounds modes.
     */
    private static void prop36UnitPoolInlineJumpTable(){
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);
        TsDiagnosticsEngine.AnalysisContext tsCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.TS);

        // 1. Round-trip bijection across TS / Python / C++ for all 4 inline combinations
        String[] decls = {
            "const sq = unitpool(6, \"inline\");\nlet i = 2;\nsq.set(i, @unit);\nsq.bind(i);\n",
            "const sq = unitpool(6, \"value\", \"inline\");\nlet i = 2;\nsq.set(i, 42);\nlet v = sq.get(i);\n",
            "const sq = unitpool(6, \"unit\", \"bounds\", \"inline\");\nlet i = 2;\nsq.set(i, @unit);\nsq.bind(i);\n",
            "const sq = unitpool(6, \"value\", \"bounds\", \"inline\");\nlet i = 2;\nsq.set(i, 42);\nlet v = sq.get(i);\n"
        };
        for(String src : decls){
            TsDiagnosticsEngine.DeepResult res = TsBridge.compile(src, tsCtx, cCtx);
            assertTrue(res.canSave(), "prop36 inline unitpool failed: " + res.allDiagnostics);
            assertTrue(!res.compiledMlog.contains("_ret") && !res.compiledMlog.contains("set @counter __ls_up_"),
                "prop36 inline unitpool must not emit @counter subroutine:\n" + res.compiledMlog);
            assertTrue(res.compiledMlog.contains("op mul __ls_up_i ") && res.compiledMlog.contains("op add @counter @counter __ls_up_i"),
                "prop36 inline unitpool must emit inline jump table:\n" + res.compiledMlog);
            for(CodeLanguage lang : CodeLanguage.values()){
                SugarToTs.EmitResult rt = SugarToTs.emit(res.sugarCode, false, lang);
                assertTrue(!rt.tsCode.contains("__raw(") && rt.tsCode.contains("\"inline\""),
                    "prop36 (" + lang + ") lost inline option or leaked __raw:\n" + rt.tsCode);
                TsDiagnosticsEngine.DeepResult back = TsBridge.compile(
                    rt.tsCode, TsDiagnosticsEngine.AnalysisContext.simple(false, lang), cCtx);
                assertTrue(back.canSave() && res.sugarCode.trim().equals(back.sugarCode.trim()),
                    "prop36 (" + lang + ") round-trip mismatch:\nORIG:\n" + res.sugarCode + "\nBACK:\n" + back.sugarCode);
            }
            totalChecks += 6;
        }

        // 2. Runtime execution on LExecutor (raw + bounds) + verify 4-instruction dynamic get/set in raw mode
        for(boolean bounded : new boolean[]{false, true}){
            String modeTok = bounded ? "bounds inline" : "raw inline";
            StringBuilder sugar = new StringBuilder();
            sugar.append("unitpool p 6 value ").append(modeTok).append("\n");
            sugar.append("set sum 0\n");
            sugar.append("forbegin i 0 1 lessThan 6 4\n");
            sugar.append("op add v i 10\n");
            sugar.append("unitpoolop p set i v ~\n");
            sugar.append("blockend\n");
            sugar.append("forbegin j 0 1 lessThan 6 8\n");
            sugar.append("unitpoolop p get j ~ got\n");
            sugar.append("op add sum sum got\n");
            sugar.append("blockend\n");
            if(bounded){
                sugar.append("set badNeg -1\n");
                sugar.append("unitpoolop p get badNeg ~ oob1\n");
                sugar.append("set badHi 6\n");
                sugar.append("unitpoolop p get badHi ~ oob2\n");
                sugar.append("set fracIdx 2.9\n");
                sugar.append("unitpoolop p get fracIdx ~ fracOut\n");
            }
            String compiled = SugarCompiler.compile(sugar.toString(), SugarCompiler.FuncMode.normal);
            StringBuilder eb = new StringBuilder();
            for(String ln : compiled.split("\n")){
                String t = ln.trim();
                if(t.isEmpty() || t.startsWith("#") || t.startsWith("set __ls_sugar ")) continue;
                if(t.equals("set @counter 0")){
                    eb.append("stop\n");
                    continue;
                }
                eb.append(ln).append('\n');
            }
            LExecutor exec = new LExecutor();
            exec.load(LAssembler.assemble(eb.toString(), false));
            for(int step = 0; step < 500 && exec.counter.numval < exec.instructions.length; step++){
                exec.runOnce();
            }
            mindustry.logic.LVar sv = exec.optionalVar("sum");
            assertTrue(sv != null && sv.numval == 75.0,
                "prop36 inline (" + modeTok + ") expected sum=75 got=" + (sv == null ? "null" : sv.numval)
                    + "\nCODE:\n" + compiled);
            if(bounded){
                for(String oobName : new String[]{"oob1", "oob2"}){
                    mindustry.logic.LVar ov = exec.optionalVar(oobName);
                    assertTrue(ov != null && ov.isobj && ov.objval == null,
                        "prop36 inline bounds expected null for " + oobName);
                }
                mindustry.logic.LVar fv = exec.optionalVar("fracOut");
                assertTrue(fv != null && fv.numval == 12.0,
                    "prop36 inline bounds expected floor(2.9)->slot2=12, got=" + (fv == null ? "null" : fv.numval));
                totalChecks += 3;
            }
            totalChecks++;
        }

        // 3. Measure exact dynamic instruction count for a single raw inline set + get (must be <= 4 each)
        String benchSugar = ""
            + "unitpool p 6 value raw inline\n"
            + "set idx 2\n"
            + "unitpoolop p set idx 99 ~\n"
            + "unitpoolop p get idx ~ out\n";
        String benchCompiled = SugarCompiler.compile(benchSugar, SugarCompiler.FuncMode.normal);
        StringBuilder bb = new StringBuilder();
        for(String ln : benchCompiled.split("\n")){
            String t = ln.trim();
            if(t.isEmpty() || t.startsWith("#") || t.startsWith("set __ls_sugar ")) continue;
            if(t.equals("set @counter 0")){ bb.append("stop\n"); continue; }
            bb.append(ln).append('\n');
        }
        LExecutor bExec = new LExecutor();
        bExec.load(LAssembler.assemble(bb.toString(), false));
        int steps = 0;
        while(steps < 50 && bExec.counter.numval < bExec.instructions.length){
            int before = (int)bExec.counter.numval;
            bExec.runOnce();
            steps++;
            if(bExec.counter.numval == before) break; // stop instruction reached
        }
        mindustry.logic.LVar outVar = bExec.optionalVar("out");
        assertTrue(outVar != null && outVar.numval == 99.0, "prop36 bench expected out=99");
        // 1 (set idx 2) + 4 (inline set) + 4 (inline get) + 1 (stop) = 10 steps
        assertTrue(steps <= 10, "prop36 bench expected <= 10 total steps (4 per inline set/get), got " + steps + "\n" + benchCompiled);
        totalChecks += 2;
    }

    /**
     * Property 37: Strict audit regression tests covering:
     * (1) @thisx-a subtraction vs @pyratite-mixer identifier;
     * (2) Python bitwise vs comparison precedence;
     * (3) SugarToTs Case 4b temp dependency hazard, non-ident read, switchbeginc sensor, non-commutative Case 3;
     * (4) UnitPool inline inside inlined funcdef (multi-call label uniqueness), aliasing (dst==idx, u==__ls_up_i),
     *     size==4 select retention, and invalid/duplicate option diagnostics;
     * (5) logicsugar.reconstructMlog=false gating for vanilla Mlog, valid stored Sugar, and stale carriers.
     */
    private static void prop37AuditEdgeCases(){
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);
        TsDiagnosticsEngine.AnalysisContext tsCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.TS);

        // 1. @thisx-a must compile as subtraction, NOT single identifier
        java.util.List<logicsugar.assist.expr.ExprCompiler.Line> subLines =
            logicsugar.assist.expr.ExprCompiler.compile("d", "@thisx-a");
        assertTrue(subLines.size() == 1 && subLines.get(0) instanceof logicsugar.assist.expr.ExprCompiler.OpLine op
            && "sub".equals(op.op) && "@thisx".equals(op.a) && "a".equals(op.b),
            "prop37(1): @thisx-a must tokenize as subtraction, got: " + subLines);
        totalChecks++;

        // 2. Python bitwise vs comparison precedence: (a == b) & c must keep parens
        String pyBitCmp = logicsugar.assist.expr.ExprCompiler.formatCodeExpression("(a == b) & c", true);
        assertTrue(pyBitCmp.contains("(a == b) & c"),
            "prop37(2): Python bitwise & binds tighter than ==, must preserve parens, got: " + pyBitCmp);
        totalChecks++;

        // 3a. SugarToTs Case 4b temp dependency hazard: producer 2 reads d1[0]
        String hazard = "op add _t0 a 1\nop mul _t1 _t0 2\nwrite _t1 mem _t0\n";
        String hazardOut = SugarToTs.emit(hazard, false, CodeLanguage.TS).tsCode;
        assertTrue(!hazardOut.contains("mem[a + 1] = _t0 * 2"),
            "prop37(3a): Case 4b leaked undefined _t0:\n" + hazardOut);
        // 3b. Raw ReadLine with numeric mem must not fold to 0[i]
        String numRead = "read _0 0 i\nop add x _0 1\n";
        String numReadOut = SugarToTs.emit(numRead, false, CodeLanguage.TS).tsCode;
        assertTrue(!numReadOut.contains("0[i]"),
            "prop37(3b): non-identifier ReadLine folded to 0[i]:\n" + numReadOut);
        // 3c. Collapsed switchbeginc with sensor temp folds cleanly
        String swc = "sensor _t0 item @config\nswitchbeginc _t0 3\ncase @coal\nset r 1\nblockend\n";
        String swcPy = SugarToTs.emit(swc, false, CodeLanguage.PYTHON).tsCode;
        assertTrue(swcPy.contains("match item.config:") && !swcPy.contains("_t0"),
            "prop37(3c): switchbeginc sensor peephole failed:\n" + swcPy);
        // 3d. Non-commutative op sub _t0 rhs _t0 (temp on RIGHT) must NOT fold to mem[i] -= rhs
        String nonComm = "read _t0 mem i\nop sub _t0 10 _t0\nwrite _t0 mem i\n";
        String nonCommOut = SugarToTs.emit(nonComm, false, CodeLanguage.TS).tsCode;
        assertTrue(!nonCommOut.contains("mem[i] -= 10"),
            "prop37(3d): non-commutative sub with temp on right mis-folded:\n" + nonCommOut);
        totalChecks += 4;

        // 4a. UnitPool inline inside a funcdef called twice under FuncMode.inline -> unique labels & exact runtime
        String fnInlineSugar = ""
            + "unitpool p 6 value raw inline\n"
            + "funcdef writeAndRead idx,val 5\n"
            + "unitpoolop p set idx val ~\n"
            + "unitpoolop p get idx ~ r\n"
            + "return r\n"
            + "blockend\n"
            + "set i1 1\n"
            + "funccall writeAndRead \"i1, 20\" a\n"
            + "set i2 4\n"
            + "funccall writeAndRead \"i2, 35\" b\n"
            + "op add total a b\n";
        String fnCompiled = SugarCompiler.compile(fnInlineSugar, SugarCompiler.FuncMode.inline);
        StringBuilder fb = new StringBuilder();
        for(String ln : fnCompiled.split("\n")){
            String t = ln.trim();
            if(t.isEmpty() || t.startsWith("#") || t.startsWith("set __ls_sugar ")) continue;
            if(t.equals("set @counter 0")){ fb.append("stop\n"); continue; }
            fb.append(ln).append('\n');
        }
        LExecutor fExec = new LExecutor();
        fExec.load(LAssembler.assemble(fb.toString(), false));
        for(int step = 0; step < 300 && fExec.counter.numval < fExec.instructions.length; step++) fExec.runOnce();
        mindustry.logic.LVar tv = fExec.optionalVar("total");
        assertTrue(tv != null && tv.numval == 55.0,
            "prop37(4a): inline unitpool inside 2x inlined funcdef expected total=55 got=" + (tv == null ? "null" : tv.numval));

        // 4b. Aliasing: set(idx, __ls_up_i) and get(idx) into idx (dst == idx)
        String aliasSugar = ""
            + "unitpool p 6 value raw inline\n"
            + "set __ls_up_i 77\n"
            + "set idx 3\n"
            + "unitpoolop p set idx __ls_up_i ~\n"
            + "unitpoolop p get idx ~ idx\n";
        String aliasCompiled = SugarCompiler.compile(aliasSugar, SugarCompiler.FuncMode.normal);
        StringBuilder ab = new StringBuilder();
        for(String ln : aliasCompiled.split("\n")){
            String t = ln.trim();
            if(t.isEmpty() || t.startsWith("#") || t.startsWith("set __ls_sugar ")) continue;
            if(t.equals("set @counter 0")){ ab.append("stop\n"); continue; }
            ab.append(ln).append('\n');
        }
        LExecutor aExec = new LExecutor();
        aExec.load(LAssembler.assemble(ab.toString(), false));
        for(int step = 0; step < 100 && aExec.counter.numval < aExec.instructions.length; step++) aExec.runOnce();
        mindustry.logic.LVar iv = aExec.optionalVar("idx");
        assertTrue(iv != null && iv.numval == 77.0,
            "prop37(4b): aliasing set(idx, __ls_up_i) + get(idx)->idx expected 77 got=" + (iv == null ? "null" : iv.numval));

        // 4c. Small pool (size=4) with inline still uses select (no @counter jump table)
        TsDiagnosticsEngine.DeepResult smallInl = TsBridge.compile(
            "const sq = unitpool(4, \"value\", \"inline\");\nlet i = 1;\nsq.set(i, 5);\nlet x = sq.get(i);\n", tsCtx, cCtx);
        assertTrue(smallInl.canSave() && smallInl.compiledMlog.contains("select ") && !smallInl.compiledMlog.contains("op add @counter"),
            "prop37(4c): size=4 inline pool should keep branchless select:\n" + smallInl.compiledMlog);

        // 4d. Invalid / duplicate / conflicting unitpool options emit ts.sem.unitpool-option error
        for(String bad : new String[]{
            "const sq = unitpool(6, \"inlnie\");\n",
            "const sq = unitpool(6, \"bounds\", \"raw\");\n",
            "const sq = unitpool(6, \"inline\", \"sub\");\n",
            "const sq = unitpool(6, \"unit\", \"value\");\n"
        }){
            TsDiagnosticsEngine.DeepResult badRes = TsBridge.compile(bad, tsCtx, cCtx);
            boolean hasOptErr = false;
            for(TsDiagnostic d : badRes.allDiagnostics){
                if("ts.sem.unitpool-option".equals(d.code)) hasOptErr = true;
            }
            assertTrue(hasOptErr, "prop37(4d): expected ts.sem.unitpool-option for: " + bad + " got: " + badRes.allDiagnostics);
        }
        totalChecks += 7;

        // 5. logicsugar.reconstructMlog = false gating
        arc.Settings prevSettings = arc.Core.settings;
        try{
            if(arc.Core.settings == null) arc.Core.settings = new arc.Settings();
            arc.Core.settings.put(logicsugar.LogicSugarSettings.settingReconstructMlog, false);
            assertTrue(!logicsugar.LogicSugarSettings.reconstructMlog(), "prop37(5): setting should read false");

            // 5a. Vanilla Mlog with if-jump must stay raw when reconstructMlog=false
            String vanillaIf = "jump 2 notEqual a 1\nset x 1\nprint x\n";
            mindustry.logic.SugarDecompiler.Opening rawOpen =
                mindustry.logic.SugarDecompiler.openingSource(vanillaIf, false, false);
            assertTrue(rawOpen.mode == mindustry.logic.SugarDecompiler.OpeningMode.raw
                && !rawOpen.source.contains("ifbegin"),
                "prop37(5a): vanilla Mlog should not reconstruct when reconstructMlog=false, got mode=" + rawOpen.mode);

            // 5b. Valid stored Sugar program must STILL restore normally
            String sugarIf = SugarCompiler.compile("ifbegin a equal 1 2\nset x 1\nblockend\n");
            mindustry.logic.SugarDecompiler.Opening storedOpen =
                mindustry.logic.SugarDecompiler.openingSource(sugarIf, false, false);
            assertTrue(storedOpen.mode == mindustry.logic.SugarDecompiler.OpeningMode.stored
                && storedOpen.source.contains("ifbegin"),
                "prop37(5b): valid stored Sugar must still restore when reconstructMlog=false, got mode=" + storedOpen.mode);

            // 5c. Stale/corrupted Sugar carrier must NOT fall back to infer() when reconstructMlog=false
            String staleCarrier = "jump 2 notEqual a 1\nset x 99\nprint x\nset __ls_sugar \"aWZiZWdpbiBhIGVxdWFsIDEgMgpzZXQgeCAxCmJsb2NrZW5kCg==\"\n";
            mindustry.logic.SugarDecompiler.Result staleRes =
                mindustry.logic.SugarDecompiler.decompile(staleCarrier, false);
            assertTrue(!staleRes.verified && !staleRes.sugar.contains("ifbegin"),
                "prop37(5c): stale carrier must not infer when reconstructMlog=false, got: " + staleRes.matchedMode);
            totalChecks += 4;
        }finally{
            if(arc.Core.settings != null){
                arc.Core.settings.put(logicsugar.LogicSugarSettings.settingReconstructMlog, true);
            }
            arc.Core.settings = prevSettings;
        }
    }
}

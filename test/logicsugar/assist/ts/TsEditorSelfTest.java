package logicsugar.assist.ts;

import mindustry.logic.SugarCompiler;
import mindustry.logic.SugarStatements;
import mindustry.logic.GlobalVars;
import mindustry.logic.LAssembler;
import mindustry.logic.LExecutor;
import mindustry.logic.LVar;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Headless self-test covering the LogicSugar TypeScript editor backend:
 * lexer (@-hyphen disambiguation), recovering parser, semantic/type checker,
 * TS <-> LogicSugar <-> vanilla mlog bidirectional compilation, and context-aware autocomplete.
 */
public final class TsEditorSelfTest{
    public static void main(String[] args){
        mindustry.logic.SugarStatements.installParsers();
        logicsugar.assist.data.DataModules.registerParsers();

        testLexerAtHyphenAndErrors();
        testParserRecovery();
        testTsToSugarAndVanillaMlogCompile();
        testBidirectionalRoundTrip();
        testCarrierAndDebugPassthrough();
        testSemanticAndTypeDiagnostics();
        testContextAwareAutocomplete();
        testFormatterAndScheduler();
        testReviewRegressions();
        testTypeKeywordAndIterLinks();
        testCppAndPythonStyles();
        testReleaseAuditRegressions();
        testDualJavaSourceAndLogicSyntax();
        testIssue44ExpressionPreservation();
        testPartialHyphenMemberNoStackOverflow();
        testMobileImeBridgeDecisions();


        // Real-compiler Python assertions: and/or -> &&/||, True -> true (NOT false), for<= -> while with step, pyCond word-boundary
        TsDiagnosticsEngine.AnalysisContext pyRealCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.PYTHON);
        TsToSugar.Result pyReal = TsBridge.tsToSugar(
            "flag = True\nif flag and total > 5:\n  print(\"ok\")\n",
            pyRealCtx
        );
        assertTrue(pyReal.diagnostics.isEmpty(), "Python True + and should lower without errors: " + pyReal.diagnostics);
        assertTrue(pyReal.sugarCode.contains("set flag true"), "Python True must lower to true, got: " + pyReal.sugarCode);
        assertTrue(pyReal.sugarCode.contains("&&"), "Python and must lower to &&, got: " + pyReal.sugarCode);
        assertTrue(!pyReal.sugarCode.contains(" and "), "Python and must not leak raw 'and': " + pyReal.sugarCode);
        String pyMlog = mindustry.logic.SugarCompiler.compile(pyReal.sugarCode);
        assertTrue(pyMlog != null && pyMlog.contains("jump ") && !pyMlog.contains("\nifbegin ") && !pyMlog.contains(" and "), "compiledMlog must be real compiled mlog, not raw sugar: " + pyMlog);

        SugarToTs.EmitResult pyForLe = TsBridge.sugarToCode("forbegin i 0 2 lessThanEq 10 2\nprint i\nblockend\n", false, CodeLanguage.PYTHON);
        assertTrue(pyForLe.tsCode.contains("for i in range(0, 10 + 1, 2):"),
            "Python lessThanEq for should emit range(0, 10 + 1, 2): " + pyForLe.tsCode);
        SugarToTs.EmitResult pyForGt = TsBridge.sugarToCode("forbegin i 10 -2 greaterThan 0 2\nprint i\nblockend\n", false, CodeLanguage.PYTHON);
        assertTrue(pyForGt.tsCode.contains("for i in range(10, 0, -2):"),
            "Python greaterThan negative-step for should emit range(10, 0, -2): " + pyForGt.tsCode);

        // Multi-round-trip stability: Sugar ForStatement <-> Python/TS/C++ must NOT degenerate to set+while+op
        String[] forCases = {
            "forbegin i 0 1 lessThanEq 10 2\nprint i\nblockend\n",
            "forbegin i 10 -2 greaterThan 0 2\nprint i\nblockend\n",
            "forbegin i 10 -1 greaterThanEq 0 2\nprint i\nblockend\n"
        };
        for(String fc : forCases){
            String curSugar = fc;
            for(int pass = 0; pass < 3; pass++){
                SugarToTs.EmitResult em = TsBridge.sugarToCode(curSugar, false, CodeLanguage.PYTHON);
                assertTrue(em.tsCode.contains("for i in range("), "Pass " + pass + " should stay Python for-range: " + em.tsCode);
                TsToSugar.Result back = TsBridge.tsToSugar(em.tsCode, pyRealCtx);
                assertTrue(back.sugarCode != null && back.sugarCode.contains("forbegin i ") && !back.sugarCode.contains("whilebegin "),
                    "Pass " + pass + " must not degenerate ForStatement to whilebegin: " + back.sugarCode);
                curSugar = back.sugarCode;
            }
        }
        // TS/C++ for loop with omitted init or step must preserve forbegin
        for(CodeLanguage lang : new CodeLanguage[]{CodeLanguage.TS, CodeLanguage.CPP}){
            String omitSugar = "forbegin i ~ 1 lessThan 10 2\nprint i\nblockend\n";
            SugarToTs.EmitResult em = TsBridge.sugarToCode(omitSugar, false, lang);
            TsToSugar.Result back = TsBridge.tsToSugar(em.tsCode, TsDiagnosticsEngine.AnalysisContext.simple(false, lang));
            assertTrue(back.sugarCode != null && back.sugarCode.contains("forbegin i ~ 1 lessThan 10 "),
                lang + " omitted-init for loop must round-trip as forbegin: " + back.sugarCode);
            String omitBoth = "forbegin i ~ ~ lessThan 10 2\nprint i\nblockend\n";
            SugarToTs.EmitResult em2 = TsBridge.sugarToCode(omitBoth, false, lang);
            TsToSugar.Result back2 = TsBridge.tsToSugar(em2.tsCode, TsDiagnosticsEngine.AnalysisContext.simple(false, lang));
            assertTrue(back2.sugarCode != null && back2.sugarCode.contains("forbegin i ~ ~ lessThan 10 "),
                lang + " omitted-init+step for loop must round-trip as forbegin: " + back2.sugarCode);
        }
        // Audit regressions: Python nested switch, inner-loop break inside switch, // floor div, expr range round-trip, offloaddef void, select always
        String nestedSwitch = "switchbegin x 11\ncase 1\nswitchbegin y 7\ncase 2\nprint 2\nbreak\ndefault\nprint 3\nblockend\nbreak\ndefault\nprint 0\nblockend\n";
        SugarToTs.EmitResult pySw = TsBridge.sugarToCode(nestedSwitch, false, CodeLanguage.PYTHON);
        TsToSugar.Result pySwBack = TsBridge.tsToSugar(pySw.tsCode, pyRealCtx);
        assertTrue(pySwBack.diagnostics.isEmpty() && pySwBack.sugarCode.contains("switchbegin y "),
            "Python nested switch must round-trip cleanly: " + pySw.tsCode + " -> " + pySwBack.diagnostics);

        String swLoopBreak = "switchbegin x 9\ncase 1\nwhilebegin y lessThan 5 4\nbreak\nblockend\nbreak\ndefault\nprint 0\nblockend\n";
        SugarToTs.EmitResult pySwBrk = TsBridge.sugarToCode(swLoopBreak, false, CodeLanguage.PYTHON);
        assertTrue(pySwBrk.tsCode.contains("break"), "Python inner-loop break inside switch must not be stripped: " + pySwBrk.tsCode);

        TsToSugar.Result pyIdiv = TsBridge.tsToSugar("x = a // b\n", pyRealCtx);
        assertTrue(pyIdiv.diagnostics.isEmpty() && pyIdiv.sugarCode.contains("op idiv x a b"),
            "Python // must compile to op idiv: " + pyIdiv.sugarCode);
        TsToSugar.Result pyLineComment = TsBridge.tsToSugar("  // leading comment\nx = 1\n", pyRealCtx);
        assertTrue(pyLineComment.diagnostics.isEmpty() && pyLineComment.sugarCode.contains("set x 1"),
            "Python leading // must be treated as comment: " + pyLineComment.diagnostics);
        TsDiagnosticsEngine.FastResult pyDanglingIdiv = TsDiagnosticsEngine.analyzeFast("result = a + b //\n", 0L, pyRealCtx, null);
        assertTrue(pyDanglingIdiv.errorCount > 0,
            "Python dangling // without RHS must report a syntax error");
        assertTrue(!TsCatalog.MATH_FUNCTIONS.containsKey("atan2"),
            "Non-existent Math.atan2 must not be in TsCatalog.MATH_FUNCTIONS");
        // Chinese variable name autocomplete across Python and TS
        String zhPyCode = "生命值 = 100\n生";
        TsDiagnosticsEngine.FastResult zhFast = TsDiagnosticsEngine.analyzeFast(zhPyCode, 0L, pyRealCtx, null);
        List<TsCompletionItem> zhItems = TsCompletionEngine.complete(zhPyCode, zhPyCode.length(), zhFast, pyRealCtx, false);
        boolean foundZhVar = false;
        for(TsCompletionItem it : zhItems){ if("生命值".equals(it.label)){ foundZhVar = true; break; } }
        assertTrue(foundZhVar, "Chinese variable name must appear in Code View autocomplete");

        String exprRange = "for i in range(0, n - 1):\n  print(i)\n";
        TsToSugar.Result er1 = TsBridge.tsToSugar(exprRange, pyRealCtx);
        SugarToTs.EmitResult erC1 = TsBridge.sugarToCode(er1.sugarCode, false, CodeLanguage.PYTHON);
        assertTrue(erC1.tsCode.contains("for i in range("), "Python expr range must not degenerate to while: " + erC1.tsCode);

        for(CodeLanguage lang : CodeLanguage.values()){
            String ov = "offloaddef job \"a,b\" void processor1 2\nprint a\nblockend\n";
            SugarToTs.EmitResult ovEm = TsBridge.sugarToCode(ov, false, lang);
            TsToSugar.Result ovBack = TsBridge.tsToSugar(ovEm.tsCode, TsDiagnosticsEngine.AnalysisContext.simple(false, lang));
            assertTrue(ovBack.sugarCode.contains("offloaddef job a,b void processor1 "),
                lang + " offloaddef void must stay void: " + ovEm.tsCode + " -> " + ovBack.sugarCode);

            String selAlways = "select res always a b 1 0\n";
            SugarToTs.EmitResult saEm = TsBridge.sugarToCode(selAlways, false, lang);
            assertTrue(!saEm.tsCode.contains("=="), lang + " select always must not become ==: " + saEm.tsCode);
        }

        SugarToTs.EmitResult pyWordBoundary = TsBridge.sugarToCode("ifbegin expr \"is_true && msg == \\\"true\\\"\" 2\nprint 1\nblockend\n", false, CodeLanguage.PYTHON);
        assertTrue(pyWordBoundary.tsCode.contains("is_true") && pyWordBoundary.tsCode.contains("\"true\""),
            "pyCond must not corrupt identifiers or string literals: " + pyWordBoundary.tsCode);


        // Test TsZhGloss Chinese gloss dictionary & CommentStatement 0-instruction + TS/C++/Python round-trip
        assertTrue("靠近目标".equals(TsZhGloss.lookup(new TsCompletionItem("approach", "approach", "", "void", "", TsCompletionItem.Kind.SUBCOMMAND, 0, 0, 0))),
            "TsZhGloss must map approach -> 靠近目标");
        assertTrue("绘制线段".equals(TsZhGloss.lookup(new TsCompletionItem("line", "line", "", "void", "", TsCompletionItem.Kind.SUBCOMMAND, 0, 0, 0))),
            "TsZhGloss must map line -> 绘制线段");
        assertTrue("处理器X".equals(TsZhGloss.lookup(new TsCompletionItem("@thisx", "@thisx", "", "num", "", TsCompletionItem.Kind.AT_VAR, 0, 0, 0))),
            "TsZhGloss must map @thisx -> 处理器X");

        String cmtSugar = "comment \"初始化计数器\"\nset x 1\n";
        String cmtMlog = mindustry.logic.SugarCompiler.compile(cmtSugar);
        assertTrue(cmtMlog != null && cmtMlog.contains("set x 1") && !cmtMlog.contains("\ncomment "),
            "CommentStatement must emit 0 runtime mlog instructions: " + cmtMlog);
        SugarToTs.EmitResult cmtTs = TsBridge.sugarToCode(cmtSugar, false, CodeLanguage.TS);
        assertTrue(cmtTs.tsCode.contains("// 初始化计数器"), "TS must emit // comment: " + cmtTs.tsCode);
        SugarToTs.EmitResult cmtPy = TsBridge.sugarToCode(cmtSugar, false, CodeLanguage.PYTHON);
        assertTrue(cmtPy.tsCode.contains("# 初始化计数器"), "Python must emit # comment: " + cmtPy.tsCode);
        TsToSugar.Result cmtBackTs = TsBridge.tsToSugar(cmtTs.tsCode, TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.TS));
        assertTrue(cmtBackTs.sugarCode.contains("comment \"初始化计数器\""), "TS // comment must round-trip to CommentStatement: " + cmtBackTs.sugarCode);
        TsToSugar.Result cmtBackPy = TsBridge.tsToSugar(cmtPy.tsCode, TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.PYTHON));
        assertTrue(cmtBackPy.sugarCode.contains("comment \"初始化计数器\""), "Python # comment must round-trip to CommentStatement: " + cmtBackPy.sugarCode);


        // Verify ZERO __raw() for const, array, matrix, workers, shared, pfor, select, worker, offloaddef, asynccall, await across TS / C++ / Python!
        String fullNativeSugar = ""
            + "const MAX_HP 500\n"
            + "array scores cell1 0 16\n"
            + "matrix grid cell1 16 4 4\n"
            + "workers pool \"processor1 + processor2\" ~\n"
            + "shared total cell1 32\n"
            + "pforbegin k 0 8 pool 6\n"
            + "op add total total k\n"
            + "blockend\n"
            + "select tier greaterThanEq hp 500 3 1\n"
            + "workerbegin processor3 10\n"
            + "print 1\n"
            + "blockend\n"
            + "offloaddef calc a,b value processor4 13\n"
            + "op add _r a b\n"
            + "return \"_r\"\n"
            + "blockend\n"
            + "asynccall calc \"1, 2\"\n"
            + "await calc ans\n";
        for(CodeLanguage lang : CodeLanguage.values()){
            SugarToTs.EmitResult em = TsBridge.sugarToCode(fullNativeSugar, false, lang);
            assertTrue(!em.tsCode.contains("__raw("), "Native syntax should not fall back to __raw in " + lang + ":\n" + em.tsCode);
            TsToSugar.Result rt = TsBridge.tsToSugar(em.tsCode, TsDiagnosticsEngine.AnalysisContext.simple(false, lang));
            assertTrue(rt.sugarCode != null, "rt.sugarCode null in " + lang + " diags=" + rt.diagnostics + "\nCODE:\n" + em.tsCode);
            assertTrue(rt.sugarCode.contains("const MAX_HP 500"), "const round-trip failed in " + lang + ":\n" + rt.sugarCode);
            assertTrue(rt.sugarCode.contains("array scores cell1 0 16"), "array round-trip failed in " + lang + ":\n" + rt.sugarCode);
            assertTrue(rt.sugarCode.contains("matrix grid cell1 16 4 4"), "matrix round-trip failed in " + lang + ":\n" + rt.sugarCode);
            assertTrue(rt.sugarCode.contains("workers pool \"processor1 + processor2\""), "workers round-trip failed in " + lang + ":\n" + rt.sugarCode);
            assertTrue(rt.sugarCode.contains("shared total cell1 32"), "shared round-trip failed in " + lang + ":\n" + rt.sugarCode);
            assertTrue(rt.sugarCode.contains("pforbegin k 0 8 pool "), "pfor round-trip failed in " + lang + ":\n" + rt.sugarCode);
            assertTrue(rt.sugarCode.contains("select tier greaterThanEq hp 500 3 1"), "select round-trip failed in " + lang + ":\n" + rt.sugarCode);
            assertTrue(rt.sugarCode.contains("workerbegin processor3 "), "workerbegin round-trip failed in " + lang + ":\n" + rt.sugarCode);
            assertTrue(rt.sugarCode.contains("offloaddef calc a,b value processor4 "), "offloaddef round-trip failed in " + lang + ":\n" + rt.sugarCode);
            assertTrue(rt.sugarCode.contains("asynccall calc \"1, 2\""), "asynccall round-trip failed in " + lang + ":\n" + rt.sugarCode);
            assertTrue(rt.sugarCode.contains("await calc ans"), "await round-trip failed in " + lang + ":\n" + rt.sugarCode);
        }


        // Test TsCodeGuideCatalog for TS, C++, and Python Ctrl+Click right-side guide
        assertTrue("ucontrol.approach".equals(TsCodeGuideCatalog.extractSymbolAt("  ucontrol.approach(ox, oy, 6);", 14)),
            "extractSymbolAt should extract dotted ucontrol.approach");
        TsCodeGuideCatalog.GuideDoc cppPfor = TsCodeGuideCatalog.resolve("pfor", CodeLanguage.CPP);
        assertTrue(cppPfor.syntax.contains("for (auto k : pfor("), "C++ pfor guide must show C++ syntax: " + cppPfor.syntax);
        TsCodeGuideCatalog.GuideDoc pyPfor = TsCodeGuideCatalog.resolve("pfor", CodeLanguage.PYTHON);
        assertTrue(pyPfor.syntax.contains("for k in pfor("), "Python pfor guide must show Python syntax: " + pyPfor.syntax);
        TsCodeGuideCatalog.GuideDoc cppOverview = TsCodeGuideCatalog.resolve("", CodeLanguage.CPP);
        assertTrue(cppOverview.syntax.contains("constexpr"), "C++ fallback overview must show C++ syntax");
        TsCodeGuideCatalog.GuideDoc pyOverview = TsCodeGuideCatalog.resolve("", CodeLanguage.PYTHON);
        assertTrue(pyOverview.syntax.contains("Final") && pyOverview.syntax.contains("def "), "Python fallback overview must show Python syntax");

        System.out.println("TsEditorSelfTest passed.");
    }

    private static void testLexerAtHyphenAndErrors(){
        List<TsDiagnostic> diags = new ArrayList<>();
        TsTokenBuffer buf = TsLexer.lex("const a = @silicon-smelter;\nconst b = @thisx-1;\nconst c = @phase-", diags);
        assertTrue(diags.isEmpty(), "Expected 0 lex errors, got: " + diags);

        List<String> atTokens = new ArrayList<>();
        for(int i = 0; i < buf.count; i++){
            if(buf.kinds[i] == TsTokenBuffer.AT_IDENT){
                atTokens.add(buf.text(i));
            }
        }
        assertEquals(Arrays.asList("@silicon-smelter", "@thisx", "@phase-"), atTokens,
            "Deterministic @ident-hyphen rule failed");

        // Unclosed string & comment errors
        List<TsDiagnostic> errDiags = new ArrayList<>();
        TsLexer.lex("let s = \"unterminated\n/* unclosed", errDiags);
        assertTrue(hasCode(errDiags, "ts.lex.unclosed-string"), "Missing unclosed-string diagnostic");
        assertTrue(hasCode(errDiags, "ts.lex.unclosed-comment"), "Missing unclosed-comment diagnostic");
    }

    private static void testParserRecovery(){
        List<TsDiagnostic> diags = new ArrayList<>();
        TsTokenBuffer buf = TsLexer.lex("let x: \nucontrol.\ndraw.rect(1, 2", diags);
        TsAst.Program prog = TsParser.parse(buf, diags);
        assertTrue(prog != null && prog.statements.size() >= 2, "Recovering parser should preserve partial statements");
        assertTrue(!diags.isEmpty(), "Incomplete syntax should emit diagnostics");
    }

    private static void testTsToSugarAndVanillaMlogCompile(){
        String ts = ""
            + "function add(a: number, b: number): number {\n"
            + "  return a + b;\n"
            + "}\n"
            + "let sum: number = 0;\n"
            + "for (let i: number = 0; i < 5; i++) {\n"
            + "  sum = add(sum, i);\n"
            + "}\n"
            + "if (sum > 5) {\n"
            + "  print(\"ok\");\n"
            + "  printflush(message1);\n"
            + "} else {\n"
            + "  wait(0.5);\n"
            + "}\n"
            + "ubind(@poly);\n"
            + "let near = ucontrol.within(@thisx, @thisy, 8);\n"
            + "let [btype, bld, flr] = ucontrol.getBlock(@thisx, @thisy);\n"
            + "draw.clear(0, 0, 0);\n"
            + "draw.rect(0, 0, 20, 20);\n"
            + "draw.print(10, 10, \"center\");\n"
            + "drawflush(display1);\n";

        TsDiagnosticsEngine.AnalysisContext aCtx = TsDiagnosticsEngine.AnalysisContext.simple(false);
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);
        TsDiagnosticsEngine.DeepResult res = TsBridge.compile(ts, aCtx, cCtx);

        assertTrue(res.errorCount == 0, "Expected 0 errors, got: " + res.allDiagnostics);
        assertTrue(res.canSave(), "Expected canSave() == true");
        assertTrue(res.sugarCode != null && res.sugarCode.contains("funcdef add a,b value"), "Missing funcdef in sugar: " + res.sugarCode);
        assertTrue(res.sugarCode.contains("forbegin i 0 1 lessThan 5"), "Missing forbegin in sugar: " + res.sugarCode);
        assertTrue(res.sugarCode.contains("ucontrol getBlock @thisx @thisy btype bld flr"), "Missing ucontrol getBlock: " + res.sugarCode);
        assertTrue(res.sugarCode.contains("draw print 10 10 center"), "Missing 3-arg draw print: " + res.sugarCode);
        assertTrue(res.compiledMlog != null && res.instructionCount > 0 && res.instructionCount <= 1000,
            "Compiled vanilla mlog invalid or out of budget: " + res.instructionCount);
    }

    private static void testBidirectionalRoundTrip(){
        String originalTs = ""
            + "let count = 0;\n"
            + "while (count < 3) {\n"
            + "  count += 1;\n"
            + "}\n"
            + "switch (count) {\n"
            + "  case 1:\n"
            + "    print(\"one\");\n"
            + "    break;\n"
            + "  default:\n"
            + "    print(\"other\");\n"
            + "    break;\n"
            + "}\n"
            + "let target = radar(turret1, \"enemy\", \"any\", \"any\", \"distance\", 1);\n"
            + "let hp = target.health;\n"
            + "for (const u of unitfor(2, @poly)) {\n"
            + "  ucontrol.move(@thisx, @thisy);\n"
            + "  unitfree(u);\n"
            + "}\n";

        TsDiagnosticsEngine.AnalysisContext aCtx = TsDiagnosticsEngine.AnalysisContext.simple(false);
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);

        TsDiagnosticsEngine.DeepResult pass1 = TsBridge.compile(originalTs, aCtx, cCtx);
        assertTrue(pass1.canSave(), "Pass 1 compile failed: " + pass1.allDiagnostics);
        assertTrue(pass1.sugarCode.contains("radar enemy any any distance turret1 1 target"),
            "Radar field order mismatch: " + pass1.sugarCode);
        assertTrue(pass1.sugarCode.contains("sensor hp target @health"),
            "Sensor shorthand mismatch: " + pass1.sugarCode);
        assertTrue(pass1.sugarCode.contains("unitfor 2 @poly u"),
            "unitfor lowering mismatch: " + pass1.sugarCode);

        // Sugar -> TS -> Sugar -> mlog
        SugarToTs.EmitResult emitted = TsBridge.sugarToTs(pass1.sugarCode, false);
        assertTrue(emitted.tsCode.contains("radar(turret1, \"enemy\", \"any\", \"any\", \"distance\", 1)"),
            "SugarToTs radar mismatch: " + emitted.tsCode);
        assertTrue(emitted.tsCode.contains("for (const u of unitfor(2, @poly))"),
            "SugarToTs unitfor mismatch: " + emitted.tsCode);

        TsDiagnosticsEngine.DeepResult pass2 = TsBridge.compile(emitted.tsCode, aCtx, cCtx);
        assertTrue(pass2.canSave(), "Pass 2 round-trip compile failed: " + pass2.allDiagnostics + "\nTS:\n" + emitted.tsCode);
        assertEquals(pass1.instructionCount, pass2.instructionCount,
            "Round-trip instruction count drifted");
    }

    private static void testCarrierAndDebugPassthrough(){
        String sugarWithCarrier = ""
            + "set x 1\n"
            + "assert equal x 1 \"ok\"\n"
            + "set @counter 0\n"
            + "set __ls_sugar \"encoded\"\n";
        SugarToTs.EmitResult emitted = TsBridge.sugarToTs(sugarWithCarrier, false);
        assertTrue(!emitted.tsCode.contains("__ls_sugar"), "Carrier line must be stripped in SugarToTs");
        assertTrue(!emitted.tsCode.contains("@counter = 0"), "Entry skip must be stripped after carrier removal: " + emitted.tsCode);
        assertTrue(emitted.tsCode.contains("__debug(\"assert equal x 1 \\\"ok\\\"\")"),
            "MDT debug line must round-trip via __debug: " + emitted.tsCode);

        TsToSugar.Result lowered = TsBridge.tsToSugar(emitted.tsCode, TsDiagnosticsEngine.AnalysisContext.simple(false));
        assertTrue(lowered.sugarCode != null && lowered.sugarCode.contains("assert equal x 1 \"ok\""),
            "MDT debug line lost during lowering: " + lowered.sugarCode);
    }

    private static void testSemanticAndTypeDiagnostics(){
        String badTs = ""
            + "const c: number = 1;\n"
            + "c = 2;\n"
            + "@thisx = 10;\n"
            + "let __ls_bad = 1;\n"
            + "let _0 = 2;\n"
            + "break;\n"
            + "continue;\n"
            + "return 1;\n"
            + "function f(): void { return 5; }\n"
            + "ucontrol.unknownCmd(1);\n"
            + "ucontrol.move(1);\n"
            + "setrate(10);\n"
            + "if (c == 1) { @counter = 0; }\n";

        TsDiagnosticsEngine.FastResult fast = TsDiagnosticsEngine.analyzeFast(
            badTs, 1L, TsDiagnosticsEngine.AnalysisContext.simple(false), null);
        assertTrue(hasCode(fast.diagnostics, "ts.sem.const-reassign"), "Missing const-reassign");
        assertTrue(hasCode(fast.diagnostics, "ts.sem.readonly-builtin"), "Missing readonly-builtin");
        assertTrue(hasCode(fast.diagnostics, "ts.sem.reserved-ident"), "Missing reserved-ident");
        assertTrue(hasCode(fast.diagnostics, "ts.sem.illegal-break"), "Missing illegal-break");
        assertTrue(hasCode(fast.diagnostics, "ts.sem.illegal-continue"), "Missing illegal-continue");
        assertTrue(hasCode(fast.diagnostics, "ts.sem.illegal-return"), "Missing illegal-return");
        assertTrue(hasCode(fast.diagnostics, "ts.sem.void-return-value"), "Missing void-return-value");
        assertTrue(hasCode(fast.diagnostics, "ts.sem.unknown-subcommand"), "Missing unknown-subcommand");
        assertTrue(hasCode(fast.diagnostics, "ts.sem.arity-mismatch"), "Missing arity-mismatch");
        assertTrue(hasCode(fast.diagnostics, "ts.sem.privileged-only"), "Missing privileged-only warning");
        assertTrue(hasCode(fast.diagnostics, "ts.sem.counter-in-block"), "Missing counter-in-block warning");
    }

    private static void testContextAwareAutocomplete(){
        Set<String> links = new HashSet<>(Arrays.asList("vault1", "message1"));
        Set<String> libFns = new HashSet<>(Collections.singletonList("clampVal"));
        Map<String, Integer> libArity = new HashMap<>();
        libArity.put("clampVal", 3);
        TsDiagnosticsEngine.AnalysisContext ctx = new TsDiagnosticsEngine.AnalysisContext(false, false, links, libFns, libArity);

        // 1. Namespace member completion: ucontrol.app -> approach
        String s1 = "ucontrol.app";
        List<TsCompletionItem> c1 = TsCompletionEngine.complete(s1, s1.length(), null, ctx, false);
        assertTrue(hasLabel(c1, "approach"), "Expected ucontrol.approach completion");

        // 2. draw.print signature check (3 params)
        String s2 = "draw.pri";
        List<TsCompletionItem> c2 = TsCompletionEngine.complete(s2, s2.length(), null, ctx, false);
        TsCompletionItem drawPrint = findLabel(c2, "print");
        assertTrue(drawPrint != null && drawPrint.signature.contains("(x, y, align)"),
            "Expected draw.print(x, y, align), got: " + (drawPrint == null ? "null" : drawPrint.signature));

        // 3. Sensor property completion: vault1.hea -> health
        String s3 = "vault1.hea";
        List<TsCompletionItem> c3 = TsCompletionEngine.complete(s3, s3.length(), null, ctx, false);
        assertTrue(hasLabel(c3, "health"), "Expected LAccess health completion");

        // 4. @ completion: @sil -> @silicon
        String s4 = "let x = @sil";
        List<TsCompletionItem> c4 = TsCompletionEngine.complete(s4, s4.length(), null, ctx, false);
        assertTrue(hasLabel(c4, "@silicon"), "Expected @silicon completion");

        // 5. Type annotation completion: let x: num -> number
        String s5 = "let x: num";
        List<TsCompletionItem> c5 = TsCompletionEngine.complete(s5, s5.length(), null, ctx, false);
        assertTrue(hasLabel(c5, "number"), "Expected number type completion");

        // 6. Local variable + linked building + library function completion
        String s6 = "let myCounter = 1;\nmy";
        TsDiagnosticsEngine.FastResult fast = TsDiagnosticsEngine.analyzeFast(s6, 1L, ctx, null);
        List<TsCompletionItem> c6 = TsCompletionEngine.complete(s6, s6.length(), fast, ctx, false);
        assertTrue(hasLabel(c6, "myCounter"), "Expected local var myCounter");

        String s7 = "cla";
        List<TsCompletionItem> c7 = TsCompletionEngine.complete(s7, s7.length(), fast, ctx, false);
        assertTrue(hasLabel(c7, "clampVal"), "Expected library function clampVal");

        // 7. Multiline snippet auto-indent
        String s8 = "  if";
        List<TsCompletionItem> c8 = TsCompletionEngine.complete(s8, s8.length(), null, ctx, false);
        TsCompletionItem ifSnip = findLabel(c8, "if");
        assertTrue(ifSnip != null, "Expected if snippet");
        TsCompletionItem.ApplyResult applied = ifSnip.apply(s8, s8.length());
        assertTrue(applied.text.contains("\n  }"), "Multiline snippet must preserve leading indent: " + applied.text);
    }

    private static void testFormatterAndScheduler(){
        String messy = "if (a == 1) {\nprint(\"hi\");\n}\n";
        String formatted = TsBridge.format(messy, false);
        assertTrue(formatted.contains("  print(\"hi\");"), "Formatter should indent body: " + formatted);

        TsAssistScheduler sched = new TsAssistScheduler();
        final int[] counts = {0, 0};
        TsAssistScheduler.Listener listener = new TsAssistScheduler.Listener(){
            @Override public void onFastReady(TsDiagnosticsEngine.FastResult r){ counts[0]++; }
            @Override public void onDeepReady(TsDiagnosticsEngine.DeepResult r){ counts[1]++; }
        };
        TsDiagnosticsEngine.AnalysisContext aCtx = TsDiagnosticsEngine.AnalysisContext.simple(false);
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);
        sched.onDocumentEdited("let x = 1;", 1000L);
        sched.tick(1100L, aCtx, cCtx, listener);
        assertEquals(0, counts[0], "Phase A should not fire before 150ms");
        sched.tick(1200L, aCtx, cCtx, listener);
        assertEquals(1, counts[0], "Phase A should fire after 150ms");
        assertEquals(0, counts[1], "Phase B should not fire before 350ms");
        sched.tick(1400L, aCtx, cCtx, listener);
        assertEquals(1, counts[1], "Phase B should fire after 350ms");
    }

    private static boolean hasCode(List<TsDiagnostic> list, String code){
        for(TsDiagnostic d : list){
            if(code.equals(d.code)) return true;
        }
        return false;
    }

    private static boolean hasLabel(List<TsCompletionItem> list, String label){
        return findLabel(list, label) != null;
    }

    private static TsCompletionItem findLabel(List<TsCompletionItem> list, String label){
        for(TsCompletionItem it : list){
            if(label.equals(it.label)) return it;
        }
        return null;
    }

    private static void testMobileImeBridgeDecisions(){
        logicsugar.assist.ts.ui.MobileImeBridge bridge = logicsugar.assist.ts.ui.MobileImeBridge.get();
        assertTrue(!bridge.isAvailable(), "MobileImeBridge must be no-op in headless desktop tests");
        assertTrue(bridge.getKeyboardHeightPx() == 0, "headless keyboard height must be 0");

        // Enter ACTION_DOWN (repeat=0) consumes & fires once; ACTION_UP consumes without double-firing.
        logicsugar.assist.ts.ui.MobileImeBridge.EnterDecision down =
            logicsugar.assist.ts.ui.MobileImeBridge.EnterDecision.of(0, 66, 0, 0);
        assertTrue(down.consume && down.fire, "Enter ACTION_DOWN must consume and fire");

        logicsugar.assist.ts.ui.MobileImeBridge.EnterDecision up =
            logicsugar.assist.ts.ui.MobileImeBridge.EnterDecision.of(0, 66, 1, 0);
        assertTrue(up.consume && !up.fire, "Enter ACTION_UP must consume without firing a second newline");

        logicsugar.assist.ts.ui.MobileImeBridge.EnterDecision repeat =
            logicsugar.assist.ts.ui.MobileImeBridge.EnterDecision.of(0, 66, 0, 1);
        assertTrue(repeat.consume && !repeat.fire, "Enter repeat must not double-fire");

        logicsugar.assist.ts.ui.MobileImeBridge.EnterDecision imeDone =
            logicsugar.assist.ts.ui.MobileImeBridge.EnterDecision.of(6, null, null, 0);
        assertTrue(imeDone.consume && imeDone.fire, "IME_ACTION_DONE without KeyEvent must consume and fire");

        logicsugar.assist.ts.ui.MobileImeBridge.EnterDecision imeNone =
            logicsugar.assist.ts.ui.MobileImeBridge.EnterDecision.of(1, null, null, 0);
        assertTrue(!imeNone.consume && !imeNone.fire, "IME_ACTION_NONE without KeyEvent must not consume or fire");
    }

    private static final class ViewRoundTrip{
        String sugar;
        String source;
        String backCode;
        String mlog1;
        String mlog2;
        boolean mlogSame;
    }

    /**
     * Issue #44: expressions that need compiler temporaries must survive Code View -> Blocks -> Code View
     * without leaving _0/_t0/_tmp0 temporaries in the visible code. Assignment expressions (including
     * select-based || / ternary chains), If Begin conditions (expr mode instead of op mode + temp), and
     * Return expressions stay as source expressions. Also covers the Sugar/TS precedence fix so
     * {@code (flags & bit) != 0} is never emitted as {@code flags&bit!=0} (which TS reads differently).
     */
    private static void testIssue44ExpressionPreservation(){
        TsDiagnosticsEngine.AnalysisContext tsCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.TS);
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);

        String basic = "bit = 1 << i;\nenable = (flags & bit) != 0;\n";
        ViewRoundTrip r = roundTripThroughBlocks(basic, tsCtx, cCtx);
        assertTrue(r.sugar.contains(logicsugar.assist.expr.ExprStatement.chainMarkerPrefix),
            "multi-line expression assignment should carry a chain marker:\n" + r.sugar);
        assertTrue(r.source.contains("enable = (flags & bit) != 0"),
            "card-preserving source text must keep the expression, got:\n" + r.source);
        assertTrue(r.backCode.contains("enable = (flags & bit) != 0;"),
            "expression must survive Blocks -> Code View, got:\n" + r.backCode);
        assertTrue(!r.backCode.contains("_tmp0") && !r.backCode.contains("_t0"),
            "Code View must not show temporary variables:\n" + r.backCode);
        assertTrue(r.mlogSame, "round-trip changed compiled mlog:\n" + r.mlog1 + "\n---\n" + r.mlog2);
        String carrierProduct = SugarCompiler.compile(r.sugar);
        assertTrue(SugarCompiler.verifyRestore(carrierProduct, SugarCompiler.restore(carrierProduct)),
            "chain marker sugar must still pass carrier verifyRestore");

        for(String selSrc : new String[]{"x = a || b;\n", "x = a > 0 ? b + 1 : c - 1;\n"}){
            ViewRoundTrip t = roundTripThroughBlocks(selSrc, tsCtx, cCtx);
            assertTrue(t.backCode.contains(selSrc.substring(0, selSrc.length() - 2)),
                "select-based expression lost across views:\n" + t.backCode);
            assertTrue(!t.backCode.contains("_tmp") && !t.backCode.contains("_t0"),
                "select-based expression leaked temp into Code View:\n" + t.backCode);
            assertTrue(t.mlogSame, "select-based expression round-trip changed mlog:\n" + t.mlog1 + "\n---\n" + t.mlog2);
        }
        // Even without the chain marker (e.g. reopened from a saved carrier), the op+select chain folds.
        String foldedOr = logicsugar.assist.expr.ExprFoldHarness.bodyOf(
            "op notEqual _0 a 0\nselect x notEqual b 0 1 _0\n");
        assertTrue(foldedOr.equals("x = a||b"), "generic fold should rebuild || chain, got: " + foldedOr);

        // If Begin: sensor/member/call conditions stay in expression mode instead of op mode + _t0.
        String ifSrc = "if (u.health > 0) {\n  print(\"on\");\n}\n";
        TsToSugar.Result ifSugar = TsBridge.tsToSugar(ifSrc, tsCtx);
        assertTrue(ifSugar.sugarCode != null && ifSugar.sugarCode.contains("ifbegin expr \"u.@health > 0\""),
            "If Begin must keep expr mode for sensor comparison:\n" + ifSugar.sugarCode);
        assertTrue(!ifSugar.sugarCode.contains("_t0"), "If Begin must not hoist sensor into _t0:\n" + ifSugar.sugarCode);
        ViewRoundTrip ifRt = roundTripThroughBlocks(ifSrc, tsCtx, cCtx);
        assertTrue(ifRt.backCode.contains("if (u.health > 0) {"), "If condition lost across views:\n" + ifRt.backCode);
        assertTrue(ifRt.mlogSame, "If condition round-trip changed mlog:\n" + ifRt.mlog1 + "\n---\n" + ifRt.mlog2);

        for(String callSrc : new String[]{"if (u.isFlying()) {\n  print(1);\n}\n", "if (!u.isFlying()) {\n  print(1);\n}\n"}){
            TsToSugar.Result callSugar = TsBridge.tsToSugar(callSrc, tsCtx);
            assertTrue(callSugar.sugarCode != null && callSugar.sugarCode.contains("ifbegin expr"),
                "If Begin call condition must keep expr mode:\n" + callSugar.sugarCode);
            assertTrue(!callSugar.sugarCode.contains("_t0"), "If Begin call condition leaked temp:\n" + callSugar.sugarCode);
            ViewRoundTrip callRt = roundTripThroughBlocks(callSrc, tsCtx, cCtx);
            assertTrue(!callRt.backCode.contains("_t0") && callRt.mlogSame,
                "If Begin call round-trip failed:\n" + callRt.backCode + "\n" + callRt.mlog1 + "\n---\n" + callRt.mlog2);
        }

        // Return: expression-capable returns stay verbatim (no _t0 hoist).
        String retSrc = "function f(): any {\n  return (flags & bit) != 0;\n}\n";
        TsToSugar.Result retSugar = TsBridge.tsToSugar(retSrc, tsCtx);
        assertTrue(retSugar.sugarCode != null && retSugar.sugarCode.contains("return \"(flags & bit) != 0\"")
                && !retSugar.sugarCode.contains("_t0"),
            "Return expression must not be hoisted:\n" + retSugar.sugarCode);
        ViewRoundTrip retRt = roundTripThroughBlocks(retSrc, tsCtx, cCtx);
        assertTrue(retRt.backCode.contains("return (flags & bit) != 0;"), "Return expression lost across views:\n" + retRt.backCode);
        assertTrue(retRt.mlogSame, "Return round-trip changed mlog:\n" + retRt.mlog1 + "\n---\n" + retRt.mlog2);
        // Java-source methods the expression language cannot express still fall back to a temp (and compile).
        TsToSugar.Result withinSugar = TsBridge.tsToSugar("function f(): any { return u.within(1, 2, 3); }\n", tsCtx);
        assertTrue(withinSugar.sugarCode != null && withinSugar.sugarCode.contains("return \"_t0\"")
                && withinSugar.sugarCode.contains("ucontrol within 1 2 3 _t0 0"),
            "unsupported expression-language method should still hoist and compile:\n" + withinSugar.sugarCode);

        // Sugar -> TS precedence: & binds tighter than != in Sugar but looser in TS/C, so parens must stay.
        assertEquals("(flags & bit) != 0", TsExprBridge.fromSugarExpr("flags&bit!=0"), "bit-and vs != precedence");
        assertEquals("(a ^ b) == c", TsExprBridge.fromSugarExpr("a xor b == c"), "xor vs == precedence");
        assertEquals("a == (b & c)", TsExprBridge.fromSugarExpr("a == b & c"), "== vs bit-and precedence");
        // % (mod) must stay a TS/C operator, not the Sugar word "mod" (which is an identifier in TS).
        assertEquals("a % b", logicsugar.assist.expr.ExprCompiler.formatCodeExpression("a % b"), "mod formatting");
        assertEquals("a * (b % c)", logicsugar.assist.expr.ExprCompiler.formatCodeExpression("a * (b % c)"), "mod precedence");
        SugarToTs.EmitResult modIf = SugarToTs.emit("ifbegin expr \"i % 2 == 0\" 2\nprint 1\nblockend\n", false);
        assertTrue(modIf.tsCode.contains("if (i % 2 == 0) {"), "mod expr must render with % in Code View:\n" + modIf.tsCode);
        assertTrue(sameMlog("if (i % 2 == 0) { print(1); }", modIf.tsCode), "mod condition round-trip changed mlog");
        ViewRoundTrip modRt = roundTripThroughBlocks("x = (a % b) + c;\n", tsCtx, cCtx);
        assertTrue(!modRt.backCode.contains(" mod ") && modRt.backCode.contains("%"), "assignment mod must not leak 'mod':\n" + modRt.backCode);
        assertTrue(modRt.mlogSame, "mod assignment round-trip changed mlog:\n" + modRt.mlog1 + "\n---\n" + modRt.mlog2);

        // pow associativity and unary base: (a^b)^c / (-a)^b / a^(b^c) / a^-b must keep their grouping.
        assertEquals("(a ** b) ** c", logicsugar.assist.expr.ExprCompiler.formatCodeExpression("(a ^ b) ^ c"), "pow left grouping");
        assertEquals("(-a) ** b", logicsugar.assist.expr.ExprCompiler.formatCodeExpression("(-a) ^ b"), "neg pow base");
        assertEquals("(!a) ** b", logicsugar.assist.expr.ExprCompiler.formatCodeExpression("(!a) ^ b"), "lnot pow base");
        assertEquals("a ** b ** c", logicsugar.assist.expr.ExprCompiler.formatCodeExpression("a ^ (b ^ c)"), "pow right assoc");
        for(String powSrc : new String[]{"x = (a ** b) ** c;\n", "x = (-a) ** b;\n", "x = a ** (b ** c);\n", "x = a ** -b;\n"}){
            ViewRoundTrip powRt = roundTripThroughBlocks(powSrc, tsCtx, cCtx);
            assertTrue(!powRt.backCode.contains("_tmp") && !powRt.backCode.contains("_t0"),
                "pow expression leaked temp:\n" + powRt.backCode);
            assertTrue(powRt.mlogSame, "pow round-trip changed mlog for " + powSrc.trim() + ":\n"
                + powRt.mlog1 + "\n---\n" + powRt.mlog2);
        }
        logicsugar.assist.expr.ExprStatement powCard = new logicsugar.assist.expr.ExprStatement();
        powCard.dest = "x"; powCard.expr = "(-a) ^ b";
        String powCardSource = logicsugar.assist.expr.ExprHook.sourceText(java.util.Collections.singletonList(powCard));
        String powCardCode = TsBridge.sugarToTs(powCardSource, false).tsCode;
        assertTrue(powCardCode.contains("(-a) ** b"), "unary pow base lost in Code View:\n" + powCardCode);
        assertTrue(sameMlog("x = (-a) ** b;", powCardCode), "unary pow base round-trip changed mlog");

        // Commands that return a value (read/getlink/...) are not expression functions: If Begin
        // must hoist them into native read/getlink statements instead of emitting an expr that fails.
        for(String cmdSrc : new String[]{
            "if (read(cell1, 0) > 0) { print(1); }\n",
            "if (read(cell1, 0)) { print(1); }\n",
            "if (getlink(0) == null) { print(1); }\n"
        }){
            TsToSugar.Result cmdSugar = TsBridge.tsToSugar(cmdSrc, tsCtx);
            assertTrue(cmdSugar.sugarCode != null && !cmdSugar.sugarCode.contains("ifbegin expr \"read(")
                    && !cmdSugar.sugarCode.contains("ifbegin expr \"getlink("),
                "command call must not be emitted as expr condition:\n" + cmdSugar.sugarCode);
            TsDiagnosticsEngine.DeepResult cmdCompiled = TsBridge.compile(cmdSrc, tsCtx, cCtx);
            assertTrue(cmdCompiled.canSave(), "command condition must compile:\n" + cmdCompiled.allDiagnostics + "\n" + cmdSugar.sugarCode);
        }

        // Array/matrix Expr cards depend on declaration context: sourceText must emit the compiled
        // physical read/write lines (cell1), not an inline alias that TsToSugar would misread as memory.
        List<mindustry.logic.LStatement> arrayCards = parseExpressionCards("array buf cell1 0 8\nx = buf[3]");
        String arraySource = logicsugar.assist.expr.ExprHook.sourceText(arrayCards);
        assertTrue(!arraySource.contains("x = buf[3]") && arraySource.contains("read x cell1 3"),
            "array card source must resolve physical memory:\n" + arraySource);
        String arrayCode = TsBridge.sugarToTs(arraySource, false).tsCode;
        assertTrue(!arrayCode.contains("read(buf"), "array card code must not read alias memory:\n" + arrayCode);
        assertTrue(sameMlog("let buf = array<cell1>(0, 8);\nlet x = read(cell1, 3);\n", arrayCode),
            "array card code round-trip changed mlog:\n" + arrayCode);

        List<mindustry.logic.LStatement> matrixCards = parseExpressionCards("matrix m cell1 0 4 4\nx = m[1][2]");
        String matrixSource = logicsugar.assist.expr.ExprHook.sourceText(matrixCards);
        assertTrue(!matrixSource.contains("x = m[1][2]") && matrixSource.contains("read x cell1 6"),
            "matrix card source must resolve physical memory:\n" + matrixSource);
        String matrixCode = TsBridge.sugarToTs(matrixSource, false).tsCode;
        assertTrue(sameMlog("let m = matrix<cell1>(0, 4, 4);\nlet x = read(cell1, 6);\n", matrixCode),
            "matrix card code round-trip changed mlog:\n" + matrixCode);

        // Complex ternary chains fold generically even without a chain marker (reopen from a saved carrier).
        String ternaryChain = chainText("x", "a > 0 ? b + 1 : c - 1");
        String ternaryFolded = logicsugar.assist.expr.ExprFoldHarness.bodyOf(ternaryChain);
        assertTrue(ternaryFolded.equals("x = a>0 ? b+1 : c-1"),
            "complex ternary must fold without marker, got: " + ternaryFolded);
        String nestedTernary = logicsugar.assist.expr.ExprFoldHarness.bodyOf(chainText("x", "a > 10 ? 3 : a > 5 ? 2 : 1"));
        assertTrue(nestedTernary.equals("x = a>10 ? 3 : a>5 ? 2 : 1"),
            "nested ternary must fold without marker, got: " + nestedTernary);

        // Compile-time @__ constants keep their identifier in Code View and recompile without scientific notation.
        SugarToTs.EmitResult epsIf = SugarToTs.emit("ifbegin expr \"@__EPS__ * a > 0\" 2\nprint 1\nblockend\n", false);
        assertTrue(epsIf.tsCode.contains("@__EPS__ * a > 0") && !epsIf.tsCode.contains("E-6"),
            "@__EPS__ condition must keep its constant name:\n" + epsIf.tsCode);
        assertTrue(sameMlog("if (@__EPS__ * a > 0) { print(1); }", epsIf.tsCode), "constant condition round-trip changed mlog");
        assertEquals("0.000001 * a", logicsugar.assist.expr.ExprCompiler.formatCodeExpression("0.000001 * a"), "plain decimal");
        ViewRoundTrip epsAssign = roundTripThroughBlocks("x = @__EPS__ * a;\n", tsCtx, cCtx);
        assertTrue(epsAssign.backCode.contains("@__EPS__ * a") && epsAssign.mlogSame,
            "compile constant assignment round-trip failed:\n" + epsAssign.backCode);

        // @__ constants in simple if/elif/while conditions, compound assignment, @counter target,
        // index target and const initializer must never leak raw @__ tokens into set/op/jump/const.
        for(String constCond : new String[]{
            "if (@__EPS__ > 0) { print(1); }\n",
            "if (@__TILESIZE__ == 8) { print(1); }\n",
            "while (@__TILESIZE__ > 0) { print(1); }\n"
        }){
            TsToSugar.Result constSugar = TsBridge.tsToSugar(constCond, tsCtx);
            assertTrue(constSugar.sugarCode != null
                    && (constSugar.sugarCode.contains("ifbegin expr \"@__") || constSugar.sugarCode.contains("whilebegin expr \"@__")),
                "constant condition must use expr mode:\n" + constSugar.sugarCode);
            TsDiagnosticsEngine.DeepResult constCompiled = TsBridge.compile(constCond, tsCtx, cCtx);
            assertTrue(constCompiled.canSave(), "constant condition must compile:\n" + constSugar.sugarCode + "\n" + constCompiled.allDiagnostics);
            ViewRoundTrip constRt = roundTripThroughBlocks(constCond, tsCtx, cCtx);
            assertTrue(constRt.backCode.contains("@__") && sameExecutableMlog(constRt.mlog1, constRt.mlog2),
                "constant condition round-trip failed:\n" + constRt.backCode + "\n" + constRt.mlog1 + "\n---\n" + constRt.mlog2);
        }
        for(String constAssign : new String[]{
            "x += @__EPS__;\n",
            "arr[i] += @__EPS__;\n",
            "if (x) { x += @__EPS__; }\n",
            "@counter = @__TILESIZE__;\n",
            "@counter += @__TILESIZE__;\n",
            "const K = @__TILESIZE__;\n"
        }){
            TsToSugar.Result constSugar = TsBridge.tsToSugar(constAssign, tsCtx);
            assertTrue(constSugar.sugarCode != null && !constSugar.sugarCode.matches("(?s).*\\b(?:set|op|jump|const)\\b[^\\n]*@__.*"),
                "raw @__ constant leaked into non-expression line for " + constAssign.trim() + ":\n" + constSugar.sugarCode);
            TsDiagnosticsEngine.DeepResult constCompiled = TsBridge.compile(constAssign, tsCtx, cCtx);
            assertTrue(constCompiled.canSave(), "constant assignment must compile for " + constAssign.trim() + ":\n"
                + constSugar.sugarCode + "\n" + constCompiled.allDiagnostics);
        }
        ViewRoundTrip constCounterRt = roundTripThroughBlocks("@counter = @__TILESIZE__;\n", tsCtx, cCtx);
        assertTrue(constCounterRt.backCode.contains("@counter = 8") && sameExecutableMlog(constCounterRt.mlog1, constCounterRt.mlog2),
            "@counter constant round-trip failed:\n" + constCounterRt.backCode);
        ViewRoundTrip constDeclRt = roundTripThroughBlocks("const K = @__TILESIZE__;\n", tsCtx, cCtx);
        assertTrue(constDeclRt.backCode.contains("@__TILESIZE__") && sameExecutableMlog(constDeclRt.mlog1, constDeclRt.mlog2),
            "const initializer constant round-trip failed:\n" + constDeclRt.backCode);

        // Flat expression functions/intrinsics as top-level assignment calls must go through
        // ExprCompiler (not emitCall's funccall default): sin/abs/max/unit_family.
        logicsugar.assist.expr.ExprIntrinsics.register(new logicsugar.assist.expr.UnitIntrinsics());
        for(String flatSrc : new String[]{"x = sin(a);\n", "x = abs(a);\n", "x = max(a, b);\n", "x = unit_family(u);\n"}){
            TsDiagnosticsEngine.DeepResult flatCompiled = TsBridge.compile(flatSrc, tsCtx, cCtx);
            assertTrue(flatCompiled.canSave(), "flat expression function must compile " + flatSrc.trim() + ":\n"
                + flatCompiled.sugarCode + "\n" + flatCompiled.allDiagnostics);
            assertTrue(!flatCompiled.sugarCode.contains("funccall sin") && !flatCompiled.sugarCode.contains("funccall max")
                    && !flatCompiled.sugarCode.contains("funccall abs") && !flatCompiled.sugarCode.contains("funccall unit_family"),
                "flat expression function degraded to funccall " + flatSrc.trim() + ":\n" + flatCompiled.sugarCode);
            ViewRoundTrip flatRt = roundTripThroughBlocks(flatSrc, tsCtx, cCtx);
            String call = flatSrc.substring(flatSrc.indexOf('=') + 2, flatSrc.length() - 2);
            assertTrue(flatRt.backCode.contains(call) && flatRt.mlogSame,
                "flat expression function round-trip failed for " + call + ":\n" + flatRt.backCode + "\n"
                    + flatRt.mlog1 + "\n---\n" + flatRt.mlog2);
        }

        // Card-preserving source text: multi-line Expr card is one `dest = expr` line, not an op chain.
        logicsugar.assist.expr.ExprStatement card = new logicsugar.assist.expr.ExprStatement();
        card.dest = "enable";
        card.expr = "(flags & bit) != 0";
        String cardSource = logicsugar.assist.expr.ExprHook.sourceText(java.util.Collections.singletonList(card));
        assertTrue(cardSource.equals("enable = (flags & bit) != 0\n"), "sourceText must keep Expr card as source: " + cardSource);
    }

    private static boolean sameMlog(String tsA, String tsB){
        TsDiagnosticsEngine.AnalysisContext aCtx = TsDiagnosticsEngine.AnalysisContext.simple(false);
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);
        TsDiagnosticsEngine.DeepResult a = TsBridge.compile(tsA, aCtx, cCtx);
        TsDiagnosticsEngine.DeepResult b = TsBridge.compile(tsB, aCtx, cCtx);
        return a.canSave() && b.canSave() && a.compiledMlog != null && a.compiledMlog.equals(b.compiledMlog);
    }

    /** Executable stream only (drops carrier/comment lines whose source text may normalize differently). */
    private static String executableMlog(String mlog){
        if(mlog == null) return null;
        StringBuilder sb = new StringBuilder();
        for(String line : mlog.split("\n")){
            String t = line.trim();
            if(t.startsWith("#") || t.startsWith("set __ls_sugar") || t.startsWith("set __ls_lib")) continue;
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    private static boolean sameExecutableMlog(String mlogA, String mlogB){
        return mlogA != null && mlogB != null && executableMlog(mlogA).equals(executableMlog(mlogB));
    }

    private static String chainText(String dest, String expr){
        StringBuilder sb = new StringBuilder();
        for(logicsugar.assist.expr.ExprCompiler.Line line : logicsugar.assist.expr.ExprCompiler.compile(dest, expr)){
            if(sb.length() > 0) sb.append('\n');
            sb.append(line.toText());
        }
        return sb.toString();
    }

    private static List<mindustry.logic.LStatement> parseExpressionCards(String sugar){
        logicsugar.assist.expr.ExprTextImport.Plan plan = logicsugar.assist.expr.ExprTextImport.plan(sugar);
        arc.struct.Seq<mindustry.logic.LStatement> seq = LAssembler.read(plan.text(), true);
        logicsugar.assist.expr.ExprTextImport.applyToStatements(seq, plan);
        List<mindustry.logic.LStatement> out = new ArrayList<>();
        for(int i = 0; i < seq.size; i++) out.add(seq.get(i));
        return out;
    }

    private static ViewRoundTrip roundTripThroughBlocks(String ts, TsDiagnosticsEngine.AnalysisContext aCtx,
                                                       TsDiagnosticsEngine.CompileContext cCtx){
        ViewRoundTrip rt = new ViewRoundTrip();
        TsToSugar.Result lowered = TsBridge.tsToSugar(ts, aCtx);
        rt.sugar = lowered.sugarCode;
        if(rt.sugar == null) throw new AssertionError("TS lowering failed: " + lowered.diagnostics + "\n" + ts);

        // Simulate SugarCanvas.load: ExprTextImport plan/apply + chain-marker hints (production
        // ExprHook.matchedHintLength check) + generic ExprHook fold, then read card-preserving source.
        logicsugar.assist.expr.ExprTextImport.Plan plan = logicsugar.assist.expr.ExprTextImport.plan(rt.sugar);
        arc.struct.Seq<mindustry.logic.LStatement> seq = LAssembler.read(plan.text(), true);
        logicsugar.assist.expr.ExprTextImport.applyToStatements(seq, plan);
        List<mindustry.logic.LStatement> statements = new ArrayList<>();
        for(int i = 0; i < seq.size; i++) statements.add(seq.get(i));
        List<logicsugar.assist.expr.ExprTextImport.Hint> hints = new ArrayList<>(plan.hints());
        hints.sort((a, b) -> Integer.compare(b.endStatement(), a.endStatement()));
        for(logicsugar.assist.expr.ExprTextImport.Hint hint : hints){
            int len = logicsugar.assist.expr.ExprHook.matchedHintLength(statements, hint);
            if(len < 0) continue;
            int start = hint.endStatement() - len + 1;
            logicsugar.assist.expr.ExprStatement card = new logicsugar.assist.expr.ExprStatement();
            card.dest = hint.dest();
            card.expr = hint.expr();
            for(int k = 0; k < len; k++) statements.remove(start);
            statements.add(start, card);
        }
        List<mindustry.logic.LStatement> folded = logicsugar.assist.expr.ExprFoldHarness.fold(statements);
        rt.source = logicsugar.assist.expr.ExprHook.sourceText(folded);
        rt.backCode = TsBridge.sugarToCode(rt.source, false, CodeLanguage.TS).tsCode;
        TsDiagnosticsEngine.DeepResult orig = TsBridge.compile(ts, aCtx, cCtx);
        TsDiagnosticsEngine.DeepResult back = TsBridge.compile(rt.backCode, aCtx, cCtx);
        rt.mlog1 = orig.compiledMlog;
        rt.mlog2 = back.compiledMlog;
        rt.mlogSame = rt.mlog1 != null && rt.mlog1.equals(rt.mlog2);
        return rt;
    }

    private static void assertTrue(boolean cond, String msg){
        if(!cond) throw new AssertionError(msg);
    }

    private static void assertEquals(Object expected, Object actual, String msg){
        if(expected == null ? actual != null : !expected.equals(actual)){
            throw new AssertionError(msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }
    private static void testReviewRegressions(){
        TsDiagnosticsEngine.AnalysisContext aCtx = TsDiagnosticsEngine.AnalysisContext.simple(false);
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);

        // P0-1: Complex expressions & index assignment must compile to real mlog ops (no silent noop)
        String complexTs = ""
            + "let a = 3;\n"
            + "let b = 4;\n"
            + "let y = (a + b) * 2;\n"
            + "let s = Math.sin(90);\n"
            + "cell1[0] = y;\n"
            + "if (a !== b) { print(y); }\n";
        TsDiagnosticsEngine.DeepResult cr = TsBridge.compile(complexTs, aCtx, cCtx);
        assertTrue(cr.canSave(), "Complex expr compile failed: " + cr.allDiagnostics);
        assertTrue(cr.compiledMlog != null && cr.compiledMlog.contains("op mul ") && cr.compiledMlog.contains("op sin ")
            && cr.compiledMlog.contains("write "), "Complex expr lowered to noop: " + cr.compiledMlog);

        // P0-3: Mindustry default destructure names [type, building, floor] must round-trip cleanly
        String defaultVars = "ucontrol getBlock 0 0 type building floor\nulocate building core true @copper outx outy found building";
        SugarToTs.EmitResult em = TsBridge.sugarToTs(defaultVars, false);
        TsDiagnosticsEngine.DeepResult rt = TsBridge.compile(em.tsCode, aCtx, cCtx);
        assertTrue(rt.canSave(), "Default var names [type, building, floor] failed round-trip: " + rt.allDiagnostics + "\nTS:\n" + em.tsCode);

        // P0-7: Multiline snippet exact $0 caret placement at 0-indent and 2-space indent
        List<TsCompletionItem> c0 = TsCompletionEngine.complete("if", 2, null, aCtx, false);
        TsCompletionItem ifItem = findLabel(c0, "if");
        assertTrue(ifItem != null, "Missing if snippet");
        TsCompletionItem.ApplyResult r0 = ifItem.apply("if", 2);
        assertEquals("if () {\n  \n}", r0.text, "if snippet text mismatch");
        assertEquals(4, r0.caret, "if snippet caret should land inside () at 0-indent");

        TsCompletionItem ifItem2 = findLabel(TsCompletionEngine.complete("  if", 4, null, aCtx, false), "if");
        TsCompletionItem.ApplyResult r2 = ifItem2.apply("  if", 4);
        assertEquals("  if () {\n    \n  }", r2.text, "if snippet 2-space indent mismatch");
        assertEquals(6, r2.caret, "if snippet caret should land inside () at 2-space indent");

        // P1-1: x%100000 must lex as modulo, not COLOR literal
        TsTokenBuffer modBuf = TsLexer.lex("let m = x%100000; let col = %ff00aa;", null);
        boolean sawPercent = false, sawColor = false;
        for(int i = 0; i < modBuf.count; i++){
            if(modBuf.kinds[i] == TsTokenBuffer.PERCENT) sawPercent = true;
            if(modBuf.kinds[i] == TsTokenBuffer.COLOR) sawColor = true;
        }
        assertTrue(sawPercent && sawColor, "Modulo vs color literal disambiguation failed");

        // P1-4 & P1-6: @counter += 2 and const c++
        TsToSugar.Result cntRes = TsBridge.tsToSugar("@counter += 2;", aCtx);
        assertTrue(cntRes.sugarCode != null && cntRes.sugarCode.contains("op add @counter @counter 2"),
            "@counter += 2 lowering failed: " + cntRes.sugarCode);

        TsDiagnosticsEngine.FastResult constInc = TsDiagnosticsEngine.analyzeFast("const c = 1; c++;", 1L, aCtx, null);
        assertTrue(hasCode(constInc.diagnostics, "ts.sem.const-reassign"), "const c++ must report const-reassign");

        // P1-7: comment end must not auto-trigger completion
        TsTokenBuffer cmtBuf = TsLexer.lex("// hello", null);
        assertTrue(!TsCompletionEngine.shouldAutoTrigger("// hello", 8, 'o', cmtBuf),
            "Comment end must not auto-trigger completion");
    }
    private static void testTypeKeywordAndIterLinks(){
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);
        TsDiagnosticsEngine.AnalysisContext tsCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.TS);
        TsDiagnosticsEngine.AnalysisContext pyCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.PYTHON);

        // `type` is an ordinary variable name: assignment, member, comparison and typed declaration.
        TsToSugar.Result pyType = TsBridge.tsToSugar(
            "type = link.type\nif type is None:\n  print(\"none\")\n", pyCtx);
        assertTrue(pyType.diagnostics.isEmpty(), "Python type variable failed: " + pyType.diagnostics);
        assertTrue(pyType.sugarCode != null && pyType.sugarCode.contains("sensor type link @type"),
            "Python type assignment was not lowered: " + pyType.sugarCode);
        assertTrue(pyType.sugarCode.contains("ifbegin type strictEqual null"),
            "Python type null check missing: " + pyType.sugarCode);

        String tsTypeSrc = "type = link.type;\nif (type === null) { print(\"none\"); }\n";
        TsDiagnosticsEngine.DeepResult tsType = TsBridge.compile(tsTypeSrc, tsCtx, cCtx);
        assertTrue(tsType.canSave(), "TS type variable failed: " + tsType.allDiagnostics);
        assertTrue(tsType.compiledMlog != null && tsType.compiledMlog.contains("sensor type link @type"),
            "TS type sensor missing: " + tsType.compiledMlog);
        assertTrue(tsType.compiledMlog.contains("strictEqual type null"),
            "TS type strictEqual check missing: " + tsType.compiledMlog);

        // `type <Ident> ...` remains a skipped type alias declaration, including generic aliases.
        TsToSugar.Result alias = TsBridge.tsToSugar("type Foo<T> = number;\nlet x = 1;\n", tsCtx);
        assertTrue(alias.diagnostics.isEmpty(), "type alias should be skipped without errors: " + alias.diagnostics);
        assertTrue(alias.sugarCode != null && alias.sugarCode.contains("set x 1"),
            "type alias swallowed the following statement: " + alias.sugarCode);

        // `.type` compared with a string literal is constant-false at runtime: warn, suggest @switch.
        TsDiagnosticsEngine.FastResult typeWarn = TsDiagnosticsEngine.analyzeFast(
            "if (link.type == \"switch\") { print(1); }\n", 1L, tsCtx, null);
        assertTrue(hasCode(typeWarn.diagnostics, "ts.sem.type-string-compare"),
            "missing .type/string comparison warning: " + typeWarn.diagnostics);
        assertTrue(typeWarn.errorCount == 0, "comparison warning must not be an error: " + typeWarn.diagnostics);
        TsDiagnosticsEngine.FastResult atSwitch = TsDiagnosticsEngine.analyzeFast(
            "if (link.type == @switch) { print(1); }\n", 1L, tsCtx, null);
        assertTrue(!hasCode(atSwitch.diagnostics, "ts.sem.type-string-compare"),
            "@switch comparison must not warn: " + atSwitch.diagnostics);

        // iterlinks(): Python for-in, TS for-of and C++ range-for all desugar to the existing loop cards.
        String[] iterSources = {
            "for link in iterlinks():\n  if link != switch1:\n    print(link)\n",
            "for (const link of iterlinks()) { print(link); }\n",
            "for (auto link : iterlinks()) { print(link); }\n"
        };
        CodeLanguage[] iterLangs = {CodeLanguage.PYTHON, CodeLanguage.TS, CodeLanguage.CPP};
        for(int i = 0; i < iterSources.length; i++){
            TsDiagnosticsEngine.AnalysisContext ictx = TsDiagnosticsEngine.AnalysisContext.simple(false, iterLangs[i]);
            TsToSugar.Result iter = TsBridge.tsToSugar(iterSources[i], ictx);
            assertTrue(iter.diagnostics.isEmpty(), iterLangs[i] + " iterlinks failed: " + iter.diagnostics);
            assertTrue(iter.sugarCode != null && iter.sugarCode.contains("forbegin __lsi_iterlinks_0 0 1 lessThan @links"),
                iterLangs[i] + " iterlinks loop header missing: " + iter.sugarCode);
            assertTrue(iter.sugarCode.contains("getlink link __lsi_iterlinks_0"),
                iterLangs[i] + " iterlinks getlink missing: " + iter.sugarCode);
            assertTrue(iter.sugarCode.contains("ifbegin link strictEqual null"),
                iterLangs[i] + " iterlinks null guard missing: " + iter.sugarCode);
            assertTrue(iter.sugarCode.contains("continue"),
                iterLangs[i] + " iterlinks null skip continue missing: " + iter.sugarCode);
            for(SugarCompiler.FuncMode mode : SugarCompiler.FuncMode.values()){
                String compiled = SugarCompiler.compile(iter.sugarCode, mode);
                assertTrue(SugarCompiler.verifyRestore(compiled, SugarCompiler.restore(compiled)),
                    iterLangs[i] + " " + mode + " iterlinks program failed verification");
            }
        }

        // Python-only optional filter after iterlinks(): `if` and `where` both guard the body.
        String[] filteredIterSources = {
            "for link in iterlinks() if (link.type != @switch):\n  print(link)\n",
            "for link in iterlinks() where (link.type != @switch):\n  print(link)\n"
        };
        for(int i = 0; i < filteredIterSources.length; i++){
            TsDiagnosticsEngine.AnalysisContext fctx = TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.PYTHON);
            TsToSugar.Result fres = TsBridge.tsToSugar(filteredIterSources[i], fctx);
            assertTrue(fres.diagnostics.isEmpty(), "filtered iterlinks[" + i + "] failed: " + fres.diagnostics);
            assertTrue(fres.sugarCode != null
                    && fres.sugarCode.contains("forbegin __lsi_iterlinks_0 0 1 lessThan @links")
                    && fres.sugarCode.contains("getlink link __lsi_iterlinks_0")
                    && fres.sugarCode.contains("ifbegin link strictEqual null")
                    && fres.sugarCode.contains("expr \"link.@type != @switch\"")
                    && !fres.sugarCode.contains("_t0")
                    && fres.sugarCode.contains("print link"),
                "filtered iterlinks[" + i + "] malformed: " + fres.sugarCode);
            for(SugarCompiler.FuncMode mode : SugarCompiler.FuncMode.values()){
                String compiled = SugarCompiler.compile(fres.sugarCode, mode);
                assertTrue(SugarCompiler.verifyRestore(compiled, SugarCompiler.restore(compiled)),
                    "filtered iterlinks[" + i + "] " + mode + " failed verification");
            }
        }

        // Nested iterlinks get distinct hidden indexes; break/continue stay with the innermost loop.
        String nested = "for a in iterlinks():\n"
            + "  for b in iterlinks():\n"
            + "    if b is None:\n"
            + "      continue\n"
            + "    break\n";
        TsToSugar.Result nestedRes = TsBridge.tsToSugar(nested, pyCtx);
        assertTrue(nestedRes.diagnostics.isEmpty(), "nested iterlinks failed: " + nestedRes.diagnostics);
        assertTrue(nestedRes.sugarCode != null && nestedRes.sugarCode.contains("__lsi_iterlinks_0")
            && nestedRes.sugarCode.contains("__lsi_iterlinks_1"),
            "nested iterlinks did not allocate distinct indexes: " + nestedRes.sugarCode);
        String nestedCompiled = SugarCompiler.compile(nestedRes.sugarCode);
        assertTrue(SugarCompiler.verifyRestore(nestedCompiled, SugarCompiler.restore(nestedCompiled)),
            "nested iterlinks failed round-trip verification");

        // Runtime: @links=0/1/3 with null link slots iterates the loop guard and skips the body via continue.
        TsToSugar.Result runtimeSource = TsBridge.tsToSugar(
            "count = 0\nfor link in iterlinks():\n  count += 1\n", pyCtx);
        assertTrue(runtimeSource.diagnostics.isEmpty(), "runtime iterlinks source failed: " + runtimeSource.diagnostics);
        String runtimeMlog = SugarCompiler.compile(runtimeSource.sugarCode);
        GlobalVars previousVars = mindustry.Vars.logicVars;
        try{
            mindustry.Vars.logicVars = new GlobalVars();
            mindustry.Vars.logicVars.put("null", null, false, true);
            mindustry.Vars.logicVars.putEntry("false", 0);
            mindustry.Vars.logicVars.putEntry("true", 1);
            for(int links : new int[]{0, 1, 3}){
                LExecutor executor = new LExecutor();
                executor.load(LAssembler.assemble(runtimeMlog, true));
                LVar linksVar = executor.optionalVar("@links");
                assertTrue(linksVar != null, "@links variable missing from lowered program");
                linksVar.setnum(links);
                executor.links = new mindustry.gen.Building[links];
                for(int step = 0; step < 20000; step++){
                    if(executor.counter.numval < 0 || executor.counter.numval >= executor.instructions.length) break;
                    if(step > 0 && executor.counter.numval == 0) break;
                    executor.runOnce();
                }
                LVar idxVar = executor.optionalVar("__lsi_iterlinks_0");
                assertTrue(idxVar != null && Math.abs(idxVar.num() - links) < 1e-9,
                    "iterlinks with links=" + links + " ended at idx=" + (idxVar == null ? "missing" : idxVar.num()));
                LVar countVar = executor.optionalVar("count");
                assertTrue(countVar != null && Math.abs(countVar.num()) < 1e-9,
                    "null links must not enter iterlinks body: count=" + (countVar == null ? "missing" : countVar.num()));
            }

            // Runtime filter: non-null links enter the guarded body only when the filter is true.
            String filteredRuntimeSource = "count = 0\nfor link in iterlinks() if (allow == 1):\n  count += 1\n";
            TsToSugar.Result filteredRuntime = TsBridge.tsToSugar(filteredRuntimeSource, pyCtx);
            assertTrue(filteredRuntime.diagnostics.isEmpty(),
                "runtime filtered iterlinks source failed: " + filteredRuntime.diagnostics);
            String filteredMlog = SugarCompiler.compile(filteredRuntime.sugarCode);
            for(int allow : new int[]{0, 1}){
                LExecutor executor = new LExecutor();
                executor.load(LAssembler.assemble(filteredMlog, true));
                LVar allowVar = executor.optionalVar("allow");
                assertTrue(allowVar != null, "filter variable missing from lowered program");
                allowVar.setnum(allow);
                LVar linksVar = executor.optionalVar("@links");
                assertTrue(linksVar != null, "@links variable missing from filtered program");
                linksVar.setnum(3);
                executor.links = new mindustry.gen.Building[]{new DummyBuilding(), new DummyBuilding(), new DummyBuilding()};
                for(int step = 0; step < 20000; step++){
                    if(executor.counter.numval < 0 || executor.counter.numval >= executor.instructions.length) break;
                    if(step > 0 && executor.counter.numval == 0) break;
                    executor.runOnce();
                }
                LVar countVar = executor.optionalVar("count");
                int expected = allow == 1 ? 3 : 0;
                assertTrue(countVar != null && Math.abs(countVar.num() - expected) < 1e-9,
                    "filtered iterlinks allow=" + allow + " expected count=" + expected
                        + " got=" + (countVar == null ? "missing" : countVar.num()));
            }
        }finally{
            mindustry.Vars.logicVars = previousVars;
        }
    }

    private static final class DummyBuilding extends mindustry.gen.Building{
        DummyBuilding(){
            super();
        }
    }

    private static void testCppAndPythonStyles(){
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);

        // 1. C++ style: types, functions, range-for unitfor, :: scope resolution, structured bindings
        String cpp = ""
            + "int add(int a, int b) {\n"
            + "  return a + b;\n"
            + "}\n"
            + "auto sum = 0;\n"
            + "for (int i = 0; i < 5; i++) {\n"
            + "  sum = add(sum, i);\n"
            + "}\n"
            + "for (auto u : unitfor(2, @poly)) {\n"
            + "  ucontrol::move(@thisx, @thisy);\n"
            + "  unitfree(u);\n"
            + "}\n"
            + "auto [t, b, f] = ucontrol.getBlock(@thisx, @thisy);\n";
        TsDiagnosticsEngine.AnalysisContext cppCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.CPP);
        TsDiagnosticsEngine.DeepResult cppRes = TsBridge.compile(cpp, cppCtx, cCtx);
        assertTrue(cppRes.canSave(), "C++ compile failed: " + cppRes.allDiagnostics);
        assertTrue(cppRes.compiledMlog != null && cppRes.instructionCount > 0, "C++ produced empty mlog");

        // Sugar -> C++ -> Sugar round-trip
        SugarToTs.EmitResult cppEmit = TsBridge.sugarToCode(cppRes.sugarCode, false, CodeLanguage.CPP);
        assertTrue(cppEmit.tsCode.contains("auto add(") && cppEmit.tsCode.contains("for (auto u : unitfor(2, @poly))"),
            "SugarToCode C++ mismatch:\n" + cppEmit.tsCode);
        TsDiagnosticsEngine.DeepResult cppRt = TsBridge.compile(cppEmit.tsCode, cppCtx, cCtx);
        assertTrue(cppRt.canSave(), "C++ round-trip compile failed: " + cppRt.allDiagnostics + "\nCPP:\n" + cppEmit.tsCode);

        // 2. Python style: def, indentation blocks, range(), unitfor(), match/case, tuple unpack, # comment
        String py = ""
            + "# Python logic example\n"
            + "def add(a: int, b: int) -> int:\n"
            + "  return a + b\n"
            + "total = 0\n"
            + "for i in range(0, 5):\n"
            + "  total = add(total, i)\n"
            + "if total > 5 and True:\n"
            + "  print(\"ok\")\n"
            + "  printflush(message1)\n"
            + "else:\n"
            + "  wait(0.5)\n"
            + "for u in unitfor(2, @poly):\n"
            + "  ucontrol.move(@thisx, @thisy)\n"
            + "  unitfree(u)\n"
            + "btype, bld, flr = ucontrol.getBlock(@thisx, @thisy)\n"
            + "match total:\n"
            + "  case 10:\n"
            + "    print(\"ten\")\n"
            + "  case _:\n"
            + "    print(\"other\")\n";
        TsDiagnosticsEngine.AnalysisContext pyCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.PYTHON);
        TsDiagnosticsEngine.DeepResult pyRes = TsBridge.compile(py, pyCtx, cCtx);
        assertTrue(pyRes.canSave(), "Python compile failed: " + pyRes.allDiagnostics);
        assertTrue(pyRes.sugarCode.contains("funcdef add a,b value") && pyRes.sugarCode.contains("forbegin i 0 1 lessThan 5")
            && pyRes.sugarCode.contains("unitfor 2 @poly u") && pyRes.sugarCode.contains("switchbegin total"),
            "Python lowering mismatch:\n" + pyRes.sugarCode);

        // Sugar -> Python -> Sugar round-trip
        SugarToTs.EmitResult pyEmit = TsBridge.sugarToCode(pyRes.sugarCode, false, CodeLanguage.PYTHON);
        assertTrue(pyEmit.tsCode.contains("def add(") && pyEmit.tsCode.contains("for i in range(0, 5):")
            && pyEmit.tsCode.contains("match total:"), "SugarToCode Python mismatch:\n" + pyEmit.tsCode);
        TsDiagnosticsEngine.DeepResult pyRt = TsBridge.compile(pyEmit.tsCode, pyCtx, cCtx);
        assertTrue(pyRt.canSave(), "Python round-trip compile failed: " + pyRt.allDiagnostics + "\nPY:\n" + pyEmit.tsCode);

        // 3. Language-aware completion check
        List<TsCompletionItem> pySnips = TsCompletionEngine.complete("de", 2, null, pyCtx, false);
        assertTrue(hasLabel(pySnips, "def"), "Python completion should suggest def");
        List<TsCompletionItem> cppSnips = TsCompletionEngine.complete("au", 2, null, cppCtx, false);
        assertTrue(hasLabel(cppSnips, "auto"), "C++ completion should suggest auto");
    }

    private static void testReleaseAuditRegressions(){
        TsDiagnosticsEngine.AnalysisContext aCtx = TsDiagnosticsEngine.AnalysisContext.simple(false);
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);

        // B-03: multi-step ExprStatement using _0 register must round-trip cleanly without reserved_ident error
        SugarToTs.EmitResult exprEm = TsBridge.sugarToTs("op mul _0 a b\nop add x _0 c", false);
        TsDiagnosticsEngine.DeepResult exprRt = TsBridge.compile(exprEm.tsCode, aCtx, cCtx);
        assertTrue(exprRt.canSave(), "_0 register sanitization failed: " + exprRt.allDiagnostics + "\nTS:\n" + exprEm.tsCode);

        // B-04: multithread block (pforbegin + blockend) must not emit stray '}'
        String mtSugar = "workers pool \"processor1\" ~\npforbegin i 0 8 pool 3\nset a i\nblockend";
        SugarToTs.EmitResult mtEm = TsBridge.sugarToTs(mtSugar, false);
        TsDiagnosticsEngine.FastResult mtFast = TsDiagnosticsEngine.analyzeFast(mtEm.tsCode, 1L, aCtx, null);
        assertTrue(!mtFast.hasErrors(), "Multithread block produced TS syntax error: " + mtFast.diagnostics + "\nTS:\n" + mtEm.tsCode);

        // B-09: user function inside complex expression
        String fnExprTs = "function add1(a: number): number { return a + 1; }\nlet x = add1(5) * 2;\n";
        TsDiagnosticsEngine.DeepResult fnExprRes = TsBridge.compile(fnExprTs, aCtx, cCtx);
        assertTrue(fnExprRes.canSave(), "User function in complex expr failed: " + fnExprRes.allDiagnostics);

        // M-03: Chinese/Unicode identifier support
        String zhTs = "let 血量 = 100;\nif (血量 > 50) { print(血量); }\n";
        TsDiagnosticsEngine.DeepResult zhRes = TsBridge.compile(zhTs, aCtx, cCtx);
        assertTrue(zhRes.canSave(), "Chinese variable name failed: " + zhRes.allDiagnostics);

        // M-07: dynamic sensor(vault1, itemVar) must NOT force @itemVar
        String dynSenTs = "let itemVar = lookup.item(0);\nlet amt = sensor(vault1, itemVar);\n";
        TsToSugar.Result dynSen = TsBridge.tsToSugar(dynSenTs, aCtx);
        assertTrue(dynSen.sugarCode != null && dynSen.sugarCode.contains("sensor amt vault1 itemVar"),
            "Dynamic sensor forced @ onto variable: " + dynSen.sugarCode);

        // M-09: ignored 0 slot in destructure round-trip
        SugarToTs.EmitResult ignEm = TsBridge.sugarToTs("ucontrol getBlock x y type 0 floor", false);
        TsDiagnosticsEngine.DeepResult ignRt = TsBridge.compile(ignEm.tsCode, aCtx, cCtx);
        assertTrue(ignRt.canSave() && ignRt.sugarCode.contains("ucontrol getBlock x y type 0 floor"),
            "Ignored 0 slot destructure failed: " + ignRt.allDiagnostics + "\nTS:\n" + ignEm.tsCode);

        // B-10: // in Sugar expr must not become TS line comment
        String cleanExpr = TsExprBridge.fromSugarExpr("a // 2 == 1");
        assertTrue(!cleanExpr.contains("//"), "fromSugarExpr leaked // comment: " + cleanExpr);
    }

    private static void testDualJavaSourceAndLogicSyntax(){
        TsDiagnosticsEngine.AnalysisContext aCtx = TsDiagnosticsEngine.AnalysisContext.simple(false);
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);

        // 1. Mixed Java-source + classic Logic syntax in the same program compiles cleanly to vanilla mlog
        String mixed = ""
            + "let u: Unit = @unit;\n"
            + "let b: Building = vault1;\n"
            + "let vx = u.vel.x;\n"
            + "let vy = u.vel.y;\n"
            + "let carried = u.stack.amount;\n"
            + "let itemType: Item = u.stack.item;\n"
            + "let hs = u.hitSize;\n"
            + "let mx = u.mineTile.x;\n"
            + "let cap = u.type.itemCapacity;\n"
            + "let pcnt = u.payloads.size;\n"
            + "let tid = u.team.id;\n"
            + "let flying = u.isFlying();\n"
            + "let alive = u.isValid();\n"
            + "let flyLogic = u.flying;\n"
            + "let totalItems = b.items.total();\n"
            + "let copperCount = b.items.get(@copper);\n"
            + "let blk: Block = b.block;\n"
            + "b.enabled = false;\n"
            + "b.configure(@copper);\n"
            + "b.shoot(10, 20, true);\n"
            + "if (u.isFlying()) { @unit.flag(42); }\n"
            + "@unit.move(10, 20);\n"
            + "let near = @unit.within(10, 20, 4);\n"
            + "control.enabled(b, 1);\n";

        TsDiagnosticsEngine.DeepResult res = TsBridge.compile(mixed, aCtx, cCtx);
        assertTrue(res.canSave(), "Mixed Java-source + Logic compile failed: " + res.allDiagnostics);
        String sugar = res.sugarCode;
        assertTrue(sugar.contains("sensor vx u @velocityX"), "u.vel.x lowering failed:\n" + sugar);
        assertTrue(sugar.contains("sensor vy u @velocityY"), "u.vel.y lowering failed:\n" + sugar);
        assertTrue(sugar.contains("sensor carried u @totalItems"), "u.stack.amount lowering failed:\n" + sugar);
        assertTrue(sugar.contains("sensor itemType u @firstItem"), "u.stack.item lowering failed:\n" + sugar);
        assertTrue(sugar.contains("sensor hs u @size"), "u.hitSize lowering failed:\n" + sugar);
        assertTrue(sugar.contains("sensor mx u @mineX"), "u.mineTile.x lowering failed:\n" + sugar);
        assertTrue(sugar.contains("sensor cap u @itemCapacity"), "u.type.itemCapacity lowering failed:\n" + sugar);
        assertTrue(sugar.contains("sensor pcnt u @payloadCount"), "u.payloads.size lowering failed:\n" + sugar);
        assertTrue(sugar.contains("sensor tid u @team"), "u.team.id lowering failed:\n" + sugar);
        assertTrue(sugar.contains("sensor flying u @flying"), "u.isFlying() lowering failed:\n" + sugar);
        assertTrue(sugar.contains("u @dead") && sugar.contains("op strictEqual alive "), "u.isValid() lowering failed:\n" + sugar);
        assertTrue(sugar.contains("sensor flyLogic u @flying"), "Classic u.flying lowering failed:\n" + sugar);
        assertTrue(sugar.contains("sensor totalItems b @totalItems"), "b.items.total() lowering failed:\n" + sugar);
        assertTrue(sugar.contains("sensor copperCount b @copper"), "b.items.get(@copper) lowering failed:\n" + sugar);

        // Item/liquid direct sensor property (e.g. let sen = vault1.copper;) must compile & save cleanly
        // Hyphenated variables (a-if) & Mindustry building names (memory-cell1, item-source1, logic-display1)
        // must work natively WITHOUT breaking compact subtraction (a-b)!
        String hyphSrc = ""
            + "a-if = 123;\n"
            + "let next = a-if + 1;\n"
            + "let cop = item-source1.copper;\n"
            + "let cellVal = memory-cell1[0];\n"
            + "memory-cell1[0] = a-if;\n"
            + "drawflush(logic-display1);\n"
            + "let a = 10;\n"
            + "let b = 3;\n"
            + "let diffVal = a-b;\n";
        TsDiagnosticsEngine.DeepResult hyphRes = TsBridge.compile(hyphSrc, aCtx, cCtx);
        assertTrue(hyphRes.canSave(), "Hyphenated ident/building compile failed: " + hyphRes.allDiagnostics);
        assertTrue(hyphRes.sugarCode.contains("set a-if 123"), "a-if assign failed:\n" + hyphRes.sugarCode);
        assertTrue(hyphRes.sugarCode.contains("op add next a-if 1"), "a-if read failed:\n" + hyphRes.sugarCode);
        assertTrue(hyphRes.sugarCode.contains("sensor cop item-source1 @copper"), "item-source1.copper failed:\n" + hyphRes.sugarCode);
        assertTrue(hyphRes.sugarCode.contains("read cellVal memory-cell1 0"), "memory-cell1[0] read failed:\n" + hyphRes.sugarCode);
        assertTrue(hyphRes.sugarCode.contains("write a-if memory-cell1 0"), "memory-cell1[0] write failed:\n" + hyphRes.sugarCode);
        assertTrue(hyphRes.sugarCode.contains("drawflush logic-display1"), "logic-display1 arg failed:\n" + hyphRes.sugarCode);
        assertTrue(hyphRes.sugarCode.contains("op sub diffVal a b"), "Compact subtraction a-b must still work:\n" + hyphRes.sugarCode);

        // Sugar -> TS -> Sugar round-trip preserves a-if & memory-cell1 verbatim
        SugarToTs.EmitResult hyphEmit = TsBridge.sugarToTs("set a-if 123\nread v memory-cell1 0", false);
        TsDiagnosticsEngine.DeepResult hyphRt = TsBridge.compile(hyphEmit.tsCode, aCtx, cCtx);
        assertTrue(hyphRt.canSave() && hyphEmit.tsCode.contains("a-if") && hyphEmit.tsCode.contains("memory-cell1"),
            "Hyphenated round-trip failed: " + hyphRt.allDiagnostics + "\nTS:\n" + hyphEmit.tsCode);

        TsDiagnosticsEngine.DeepResult senRes = TsBridge.compile("let sen = vault1.copper;\nlet w = tank1.water;\n", aCtx, cCtx);
        assertTrue(senRes.canSave() && senRes.sugarCode.contains("sensor sen vault1 @copper")
            && senRes.sugarCode.contains("sensor w tank1 @water"),
            "vault1.copper / tank1.water sensor failed: " + senRes.allDiagnostics + "\n" + senRes.sugarCode);

        // Critical-review regressions:
        String subSrc = ""
            + "let count = 10;\n"
            + "let y1 = count-1;\n"
            + "let y2 = x-10;\n"
            + "let y3 = hp-1.5;\n"
            + "let y4 = a-u.health;\n"
            + "let a-if = 10;\n"
            + "let y5 = a-if * 2 + 1;\n"
            + "let pf = vault1.phase-fabric;\n"
            + "let copPlus = vault1.copper + 1;\n"
            + "let copper = @lead;\n"
            + "let dynItem = vault1.items.get(copper);\n"
            + "while (u.isFlying()) { u.flag = 7; }\n"
            + "if (u.isFlying() && u.health > 50) { let s = Math.sqrt(u.vel.x * u.vel.x + u.vel.y * u.vel.y); }\n";
        TsDiagnosticsEngine.DeepResult subRes = TsBridge.compile(subSrc, aCtx, cCtx);
        assertTrue(subRes.canSave(), "Critical-review compiler regressions failed: " + subRes.allDiagnostics);
        assertTrue(subRes.sugarCode.contains("op sub y1 count 1"), "count-1 hijacked!\n" + subRes.sugarCode);
        assertTrue(subRes.sugarCode.contains("op sub y2 x 10"), "x-10 hijacked!\n" + subRes.sugarCode);
        assertTrue(subRes.sugarCode.contains("op sub y3 hp 1.5"), "hp-1.5 hijacked!\n" + subRes.sugarCode);
        assertTrue(subRes.sugarCode.contains("sensor pf vault1 @phase-fabric"), "vault1.phase-fabric failed!\n" + subRes.sugarCode);
        assertTrue(subRes.sugarCode.contains("sensor dynItem vault1 copper"), "local var copper hijacked to @copper!\n" + subRes.sugarCode);
        assertTrue(subRes.sugarCode.contains("ucontrol flag 7 0 0 0 0"), "u.flag = 7 failed!\n" + subRes.sugarCode);

        // Round-2 critical review regression suite:
        String r2Src = ""
            + "let x1 = 1; let x2 = 5; let dx = x2-x1;\n"
            + "let a = 10; let cell1 = 3; let d = a-cell1;\n"
            + "let mval = memory-cell1[0] + 1;\n"
            + "let my-unit: Unit = @unit;\n"
            + "let uv = my-unit.vel.x + 1;\n"
            + "let uf = my-unit.isFlying() + 1;\n"
            + "let a-if = 5;\n"
            + "let ter = a-if > 0 ? a-if + 1 : 0;\n"
            + "let b: Building = vault1;\n"
            + "let bs = b.sense(@copper) + 1;\n"
            + "let out = 0;\n"
            + "if (x1 > 99) { out = 1; } else if (vault1.copper > 0) { out = 2; }\n"
            + "while (vault1.copper > 0) { out = 3; break; }\n"
            + "while (vault1.items.get(@copper) > 0) { out = 4; break; }\n"
            + "while (a-if + 1 > 0) { out = 5; break; }\n"
            + "function f(): number { let a-if = 5; return a-if + 1; }\n";
        TsDiagnosticsEngine.DeepResult r2Res = TsBridge.compile(r2Src, aCtx, cCtx);
        assertTrue(r2Res.canSave(), "Round-2 compiler regressions failed: " + r2Res.allDiagnostics);
        assertTrue(r2Res.compiledMlog != null, "Round-2 compiledMlog was null");
        assertTrue(r2Res.sugarCode.contains("op sub dx x2 x1"), "x2-x1 hijacked!\n" + r2Res.sugarCode);
        assertTrue(r2Res.sugarCode.contains("op sub d a cell1"), "a-cell1 hijacked!\n" + r2Res.sugarCode);
        assertTrue(!r2Res.compiledMlog.contains("op sub _0 memory"), "memory-cell1[0] split into op sub!\n" + r2Res.compiledMlog);
        assertTrue(!r2Res.compiledMlog.contains("op sub _0 my"), "my-unit split into op sub!\n" + r2Res.compiledMlog);
        assertTrue(!r2Res.compiledMlog.contains("op sub _0 a if"), "a-if split into op sub!\n" + r2Res.compiledMlog);
        assertTrue(sugar.contains("sensor blk b @type"), "b.block lowering failed:\n" + sugar);
        assertTrue(sugar.contains("control enabled b false 0 0 0") || sugar.contains("control enabled b 0 0 0 0"),
            "b.enabled = false lowering failed:\n" + sugar);
        assertTrue(sugar.contains("control config b @copper 0 0 0"), "b.configure(@copper) lowering failed:\n" + sugar);
        assertTrue(sugar.contains("control shoot b 10 20"), "b.shoot lowering failed:\n" + sugar);
        assertTrue(sugar.contains("ucontrol flag 42 0 0 0 0"), "@unit.flag(42) lowering failed:\n" + sugar);
        assertTrue(sugar.contains("ucontrol move 10 20 0 0 0"), "@unit.move lowering failed:\n" + sugar);
        assertTrue(sugar.contains("ucontrol within 10 20 4 near 0"), "@unit.within lowering failed:\n" + sugar);

        // 2. Arity checking on Java-source methods
        String badArity = "let b: Building = vault1;\nb.configure();\n";
        TsDiagnosticsEngine.FastResult badFast = TsDiagnosticsEngine.analyzeFast(badArity, 1L, aCtx, null);
        assertTrue(badFast.hasErrors(), "b.configure() with 0 args should emit arity error");

        // 3. Type annotation completion offers PascalCase Mindustry Java types (Unit, Building, Item, Block...)
        String typeSrc = "let u: ";
        List<TsCompletionItem> typeItems = TsCompletionEngine.complete(typeSrc, typeSrc.length(), null, aCtx, false);
        assertTrue(hasLabel(typeItems, "Unit") && hasLabel(typeItems, "Building") && hasLabel(typeItems, "UnitType"),
            "Type completions should include Unit/Building/UnitType: " + typeItems);

        // 4. Type-aware dual member completion on Unit (filters out Building-only powerNetStored!)
        String unitSrc = "let u: Unit = @unit;\nu.";
        TsDiagnosticsEngine.FastResult unitFast = TsDiagnosticsEngine.analyzeFast(unitSrc, 1L, aCtx, null);
        List<TsCompletionItem> unitMembers = TsCompletionEngine.complete(unitSrc, unitSrc.length(), unitFast, aCtx, true);
        assertTrue(hasLabel(unitMembers, "vel") && hasLabel(unitMembers, "isFlying()"),
            "Unit member completion should include Java-source vel & isFlying(): " + unitMembers);
        assertTrue(!hasLabel(unitMembers, "powerNetStored"),
            "Unit member completion must NOT leak Building-only powerNetStored");

        // 5. Chained member completion on u.vel. offers ONLY Vec2 (x, y)
        String velSrc = "let u: Unit = @unit;\nu.vel.";
        TsDiagnosticsEngine.FastResult velFast = TsDiagnosticsEngine.analyzeFast(velSrc, 1L, aCtx, null);
        List<TsCompletionItem> velMembers = TsCompletionEngine.complete(velSrc, velSrc.length(), velFast, aCtx, false);
        assertTrue(velMembers.size() == 2 && hasLabel(velMembers, "x") && hasLabel(velMembers, "y"),
            "u.vel. should complete only x and y, got: " + velMembers);

        // 6. Chained member completion on b.items. offers ItemModule (total, first(), get())
        String itemsSrc = "let b: Building = vault1;\nb.items.";
        TsDiagnosticsEngine.FastResult itemsFast = TsDiagnosticsEngine.analyzeFast(itemsSrc, 1L, aCtx, null);
        List<TsCompletionItem> itemMembers = TsCompletionEngine.complete(itemsSrc, itemsSrc.length(), itemsFast, aCtx, false);
        assertTrue(hasLabel(itemMembers, "get()") && hasLabel(itemMembers, "first()"),
            "b.items. should complete ItemModule methods, got: " + itemMembers);

        // 7. Labels + goto / jump lowering, validation, autocomplete & reverse SugarToTs
        String jmpSrc = ""
            + "let x = 0;\n"
            + "loop:\n"
            + "x = x + 1;\n"
            + "jump(done, x >= 5);\n"
            + "if (x < 10) goto loop;\n"
            + "done:\n"
            + "print(x);\n";
        TsDiagnosticsEngine.DeepResult jmpRes = TsBridge.compile(jmpSrc, aCtx, cCtx);
        assertTrue(jmpRes.canSave(), "label/goto/jump compile failed: " + jmpRes.allDiagnostics);
        assertTrue(jmpRes.sugarCode.contains("jump 4 greaterThanEq x 5"),
            "jump(done, x >= 5) should point to exact index 4:\n" + jmpRes.sugarCode);
        assertTrue(jmpRes.sugarCode.contains("jump 1 lessThan x 10"),
            "if (x < 10) goto loop should optimize to 1-instruction jump:\n" + jmpRes.sugarCode);

        // P0-1: jump across complex expression card (# @ls-expr-card comment must NOT shift destIndex!)
        String exprJmpSrc = "let a = 1; let b = 2;\ngoto after;\nlet x = (a + b) * (a - b) + Math.sin(a);\nafter:\nprint(a);\n";
        TsDiagnosticsEngine.DeepResult exprJmpRes = TsBridge.compile(exprJmpSrc, aCtx, cCtx);
        assertTrue(exprJmpRes.canSave(), "jump across complex expr failed: " + exprJmpRes.allDiagnostics);
        assertTrue(exprJmpRes.compiledMlog != null && exprJmpRes.compiledMlog.contains("print a"),
            "jump across complex expr lost target:\n" + exprJmpRes.compiledMlog);

        // P0-2: Python mode label + jump
        TsDiagnosticsEngine.AnalysisContext pyCtx = new TsDiagnosticsEngine.AnalysisContext(
            false, false, aCtx.linkedBuildings, aCtx.libraryFunctions, aCtx.libraryArity, CodeLanguage.PYTHON);
        String pyJmp = "x = 0\nloop:\nx = x + 1\njump(loop, x < 5)\n";
        TsDiagnosticsEngine.DeepResult pyRes = TsBridge.compile(pyJmp, pyCtx, cCtx);
        assertTrue(pyRes.canSave(), "Python label/jump failed: " + pyRes.allDiagnostics);

        // P0-3: EOF label emits `end` instead of wrapping to 0
        String eofJmp = "let x = 1;\nif (x > 0) goto finish;\nprint(x);\nfinish:\n";
        TsDiagnosticsEngine.DeepResult eofRes = TsBridge.compile(eofJmp, aCtx, cCtx);
        assertTrue(eofRes.canSave() && eofRes.sugarCode.contains("end") && !eofRes.sugarCode.contains("jump 0 "),
            "EOF label must jump to end, not 0:\n" + eofRes.sugarCode);

        // P0-5: Function-local labels with same name in two functions must NOT collide
        String twoFn = "function f1(): void { retry: print(1); goto retry; }\nfunction f2(): void { retry: print(2); goto retry; }\nf1();\n";
        TsDiagnosticsEngine.DeepResult twoFnRes = TsBridge.compile(twoFn, aCtx, cCtx);
        assertTrue(twoFnRes.canSave(), "Per-function local labels collided: " + twoFnRes.allDiagnostics);

        // P0-4 & P1-6: Penetration into for loop or across functions must be blocked by TsTypeChecker
        TsDiagnosticsEngine.FastResult intoFor = TsDiagnosticsEngine.analyzeFast(
            "goto mid;\nfor (let i = 0; i < 5; i++) { mid: print(i); }\n", 1L, aCtx, null);
        assertTrue(intoFor.hasErrors(), "Jumping into for loop should be rejected");
        TsDiagnosticsEngine.FastResult dupLbl = TsDiagnosticsEngine.analyzeFast(
            "a:\nprint(1);\na:\nprint(2);\n", 1L, aCtx, null);
        assertTrue(dupLbl.hasErrors(), "Duplicate label in same scope should be rejected");

        // Unknown label must emit error
        TsDiagnosticsEngine.FastResult badLbl = TsDiagnosticsEngine.analyzeFast("goto nope;\n", 1L, aCtx, null);
        assertTrue(badLbl.hasErrors(), "goto nope should emit unknown-label error");

        // Reverse SugarToTs converts vanilla jump to L<n>: + goto / if (...) goto
        String rawSugar = "set x 0\nop add x x 1\njump 1 lessThan x 10\njump 0 always x false\n";
        SugarToTs.EmitResult rev = SugarToTs.emit(rawSugar, false, CodeLanguage.TS);
        assertTrue(rev.tsCode.contains(":L0") && rev.tsCode.contains(":L1") && rev.tsCode.contains("if (x < 10) goto L1;") && rev.tsCode.contains("goto L0;"),
            "SugarToTs vanilla jump conversion failed:\n" + rev.tsCode);
        TsDiagnosticsEngine.DeepResult revBack = TsBridge.compile(rev.tsCode, aCtx, cCtx);
        assertTrue(revBack.canSave(), "Round-trip vanilla jump failed: " + revBack.allDiagnostics);

        // Prefix-colon `:myLoop` label syntax + custom label name preservation across Code -> Sugar -> Code
        String prefixLblSrc = "let k = 0;\n:myLoop\nk = k + 1;\nif (k < 5) goto myLoop;\n";
        TsDiagnosticsEngine.DeepResult prefixRes = TsBridge.compile(prefixLblSrc, aCtx, cCtx);
        assertTrue(prefixRes.canSave() && "myLoop".equals(prefixRes.labelNamesByIndex.get(1)),
            "Prefix-colon :myLoop failed: " + prefixRes.allDiagnostics + " labels=" + prefixRes.labelNamesByIndex);
        SugarToTs.EmitResult preserved = TsBridge.sugarToCode(prefixRes.sugarCode, false, CodeLanguage.TS, prefixRes.labelNamesByIndex);
        assertTrue(preserved.tsCode.contains(":myLoop") && preserved.tsCode.contains("goto myLoop;"),
            "Custom label name should be preserved instead of L1:\n" + preserved.tsCode);

        // Full processor save -> reload persistence (simulating restart / schematic share via set __ls_sugar carrier)
        mindustry.logic.SugarDecompiler.Opening reopened = mindustry.logic.SugarDecompiler.openingSource(prefixRes.compiledMlog, false, false);
        SugarToTs.EmitResult reopenedCode = SugarToTs.emit(reopened.source, false, CodeLanguage.TS);
        assertTrue(reopenedCode.tsCode.contains(":myLoop") && reopenedCode.tsCode.contains("goto myLoop;"),
            "Custom label name must survive full processor save/reopen/restart!\n" + reopenedCode.tsCode);

        // Dedicated printraw(...) raw plain-text statement + strict print(...) + rustc-style error formatting
        TsDiagnosticsEngine.FastResult strictPrint = TsDiagnosticsEngine.analyzeFast("print(\"a\", 1);\n", 1L, aCtx, null);
        assertTrue(strictPrint.hasErrors(), "Strict print should reject 2 args");
        String formattedErr = strictPrint.diagnostics.get(0).formatDetailed("print(\"a\", 1);\n");
        assertTrue(formattedErr.contains("1 | print(\"a\", 1);") && formattedErr.contains("^"),
            "High-level diagnostic caret snippet missing:\n" + formattedErr);

        // Lossless __raw round-trip for unquoted block-mode print tokens (never adds/strips quotes)
        String blockUnquotedPrint = "print 启停6合1：(优先级从左至右)\nprint \"quoted\"\n";
        SugarToTs.EmitResult unqCode = TsBridge.sugarToCode(blockUnquotedPrint, false, CodeLanguage.TS);
        assertTrue(unqCode.tsCode.contains("__raw(\"print 启停6合1：(优先级从左至右)\")") && unqCode.tsCode.contains("print(\"quoted\")"),
            "Unquoted block print must use __raw while quoted stays print():\n" + unqCode.tsCode);
        TsDiagnosticsEngine.DeepResult unqRes = TsBridge.compile(unqCode.tsCode, aCtx, cCtx);
        assertTrue(unqRes.canSave() && unqRes.sugarCode.contains("print 启停6合1：(优先级从左至右)"),
            "Unquoted block print round-trip failed:\n" + unqRes.sugarCode);

        // Zero-temp jump on hyphenated variable: `if (防爆-res == 1) goto loop;` must emit 1 jump, NO `set _t`
        String hyphenJmp = "let 防爆-res = 1;\n:loop\nif (防爆-res == 1) goto loop;\n";
        TsDiagnosticsEngine.DeepResult hjRes = TsBridge.compile(hyphenJmp, aCtx, cCtx);
        assertTrue(hjRes.canSave() && hjRes.sugarCode.contains("jump 1 equal 防爆-res 1") && !hjRes.sugarCode.contains("set _t"),
            "Hyphenated var jump emitted redundant temp!\n" + hjRes.sugarCode);

        // Persistent TsDraftStore round-trip (Unicode, newlines, pipes, language preservation)
        java.util.Map<String, TsDraftStore.Entry> draftMap = new java.util.LinkedHashMap<>();
        draftMap.put("proc:map:测试|图:micro-processor:12,34",
            new TsDraftStore.Entry("jump()\nprint(\"草稿|测试\")", "print \"old\"\nend", CodeLanguage.PYTHON));
        draftMap.put("lib", new TsDraftStore.Entry("function foo() {", "", CodeLanguage.CPP));
        String serialized = TsDraftStore.serialize(draftMap);
        java.util.Map<String, TsDraftStore.Entry> restored = TsDraftStore.deserialize(serialized);
        assertTrue(restored.size() == 2, "TsDraftStore size mismatch: " + restored.size());
        TsDraftStore.Entry e1 = restored.get("proc:map:测试|图:micro-processor:12,34");
        assertTrue(e1 != null && e1.language == CodeLanguage.PYTHON
            && "jump()\nprint(\"草稿|测试\")".equals(e1.tsCode)
            && "print \"old\"\nend".equals(e1.baseOpenedCode),
            "TsDraftStore processor entry corrupted");
        TsDraftStore.Entry e2 = restored.get("lib");
        assertTrue(e2 != null && e2.language == CodeLanguage.CPP && "".equals(e2.baseOpenedCode),
            "TsDraftStore library entry corrupted");

        // Comments preserved across TS & Python (top-level and inside blocks)
        String cmtTs = "let a = 1;\n// top comment\nif (a > 0) {\n  // inside if\n  print(a);\n}\n";
        TsDiagnosticsEngine.DeepResult cmtTsRes = TsBridge.compile(cmtTs, aCtx, cCtx);
        assertTrue(cmtTsRes.canSave() && cmtTsRes.sugarCode.contains("comment \"top comment\"")
            && cmtTsRes.sugarCode.contains("comment \"inside if\""),
            "TS comments must survive into Sugar comment blocks:\n" + cmtTsRes.sugarCode);
        String cmtPy = "a = 1\n# py top\nif a > 0:\n    # py inner\n    print(a)\n";
        TsDiagnosticsEngine.DeepResult cmtPyRes = TsBridge.compile(cmtPy, pyCtx, cCtx);
        assertTrue(cmtPyRes.canSave() && cmtPyRes.sugarCode.contains("comment \"py top\"")
            && cmtPyRes.sugarCode.contains("comment \"py inner\""),
            "Python comments must survive into Sugar comment blocks:\n" + cmtPyRes.sugarCode);

        // Hyphenated var in if/while emits ZERO _t0 temp + empty else: pass emits NO dead jump
        String pyHyphen = "rec-u = null\nif @unit != rec-u:\n    ubind(@navanax)\nelse:\n    pass\n";
        TsDiagnosticsEngine.DeepResult pyHyphenRes = TsBridge.compile(pyHyphen, pyCtx, cCtx);
        assertTrue(pyHyphenRes.canSave()
            && !pyHyphenRes.sugarCode.contains("_t0")
            && !pyHyphenRes.sugarCode.contains("\nelse\n")
            && pyHyphenRes.sugarCode.contains("ifbegin @unit notEqual rec-u"),
            "Hyphenated if/empty-else emitted redundant temp or else:\n" + pyHyphenRes.sugarCode);

        // Bottom-tested 1-jump loop inversion for statically non-empty `for (let i = 0; i <= 10; i++)`
        String loopSrc = "for (let i = 0; i <= 10; i++) {\n  print(i);\n}\n";
        TsDiagnosticsEngine.DeepResult loopRes = TsBridge.compile(loopSrc, aCtx, cCtx);
        assertTrue(loopRes.canSave() && loopRes.compiledMlog.contains("lessThanEq i 10")
            && !loopRes.compiledMlog.contains("always x false") && !loopRes.compiledMlog.contains("for_body_"),
            "statically non-empty for loop should compile to 1-jump bottom-tested loop:\n" + loopRes.compiledMlog);

        // Dynamic-bound `for (let i = 0; i < n; i++)` uses 1-jump negated exit header (no 2-jump header)
        String dynLoopSrc = "let n = 5;\nfor (let i = 0; i < n; i++) {\n  print(i);\n}\n";
        TsDiagnosticsEngine.DeepResult dynLoopRes = TsBridge.compile(dynLoopSrc, aCtx, cCtx);
        assertTrue(dynLoopRes.canSave() && dynLoopRes.compiledMlog.contains("greaterThanEq i n")
            && dynLoopRes.compiledMlog.contains("lessThan i n"),
            "dynamic-bound for loop should compile to guarded bottom-tested loop (1 jump/iter):\n" + dynLoopRes.compiledMlog);

        // Phase 1+2 regression tests:
        // 1) Python goto + is / is not
        String pyGoto = "x = 0\n:loop-top\nx = x + 1\nif x < 5:\n  goto loop-top\n";
        TsDiagnosticsEngine.DeepResult pyGotoRes = TsBridge.compile(pyGoto, pyCtx, cCtx);
        assertTrue(pyGotoRes.canSave() && pyGotoRes.sugarCode.contains("jump 1 lessThan x 5")
            && pyGotoRes.sugarCode.contains("# @ls-label 1 loop-top"),
            "Python goto + hyphenated label failed:\n" + pyGotoRes.sugarCode);
        String pyIsNone = "u = @unit\nif u is None:\n  print(1)\n";
        TsDiagnosticsEngine.DeepResult pyIsRes = TsBridge.compile(pyIsNone, pyCtx, cCtx);
        assertTrue(pyIsRes.canSave() && pyIsRes.sugarCode.contains("ifbegin u strictEqual null"),
            "Python `is None` failed:\n" + pyIsRes.sugarCode);

        // 2) Inline trailing comment right before '}' must not fail parsing
        String inlineCmtBlock = "let a = 1;\nif (a > 0) {\n  let x = 1; // note\n}\n";
        TsDiagnosticsEngine.DeepResult icRes = TsBridge.compile(inlineCmtBlock, aCtx, cCtx);
        assertTrue(icRes.canSave(), "Inline trailing comment before '}' failed: " + icRes.allDiagnostics);

        // 3) while (true) emits zero-overhead `whilebegin x always false` (no dead header jump!)
        String infWhile = "while (true) {\n  print(1);\n  break;\n}\n";
        TsDiagnosticsEngine.DeepResult infRes = TsBridge.compile(infWhile, aCtx, cCtx);
        assertTrue(infRes.canSave() && infRes.sugarCode.contains("whilebegin x always false")
            && !infRes.compiledMlog.contains("equal true false"),
            "while(true) emitted dead header jump:\n" + infRes.compiledMlog);

        // 4) Bare ident & unary ! conditions + ternary !== select (1 instruction!)
        String directCond = "let flag = 1;\nlet u = @unit;\nif (flag) { print(1); }\nif (!flag) { print(2); }\nlet r = (u !== null) ? 1 : 0;\n";
        TsDiagnosticsEngine.DeepResult dcRes = TsBridge.compile(directCond, aCtx, cCtx);
        assertTrue(dcRes.canSave() && dcRes.sugarCode.contains("ifbegin flag notEqual 0")
            && dcRes.sugarCode.contains("ifbegin flag equal 0")
            && dcRes.sugarCode.contains("select r strictEqual u null 0 1"),
            "Direct bare/! condition or !== select failed:\n" + dcRes.sugarCode);

        // 5) Hyphenated for loop stays canonical `forbegin`
        String hypFor = "for (let rec-i = 0; rec-i < 5; rec-i++) {\n  print(rec-i);\n}\n";
        TsDiagnosticsEngine.DeepResult hfRes = TsBridge.compile(hypFor, aCtx, cCtx);
        assertTrue(hfRes.canSave() && hfRes.sugarCode.contains("forbegin rec-i 0 1 lessThan 5"),
            "Hyphenated for loop degraded to while:\n" + hfRes.sugarCode);

        // Batch 2 regression tests:
        // B2-1) Direct & indirect recursion detected at exact call-site line with Python indentation hint
        String pyRec = "def find_unit():\n  x = 1\n  y = 2\n  z = 3\n  find_unit()\n";
        TsDiagnosticsEngine.FastResult pyRecFast = TsDiagnosticsEngine.analyzeFast(pyRec, 1L, pyCtx, null);
        assertTrue(pyRecFast.hasErrors(), "Python direct recursion must produce error");
        TsDiagnostic pyRecDiag = null;
        for(TsDiagnostic d : pyRecFast.diagnostics){
            if("ts.sem.recursion".equals(d.code)){ pyRecDiag = d; break; }
        }
        assertTrue(pyRecDiag != null && pyRecDiag.line == 5 && "logicsugar.ts.diag.recursion_py".equals(pyRecDiag.bundleKey),
            "Python recursion must point to line 5 with recursion_py key, got: " + pyRecFast.diagnostics);

        String tsIndirect = "function fa() {\n  fb();\n}\nfunction fb() {\n  fa();\n}\n";
        TsDiagnosticsEngine.FastResult tsIndFast = TsDiagnosticsEngine.analyzeFast(tsIndirect, 1L, aCtx, null);
        boolean foundLine2 = false, foundLine5 = false;
        for(TsDiagnostic d : tsIndFast.diagnostics){
            if("ts.sem.recursion".equals(d.code)){
                if(d.line == 2) foundLine2 = true;
                if(d.line == 5) foundLine5 = true;
            }
        }
        assertTrue(foundLine2 && foundLine5, "Indirect recursion must flag exact call lines 2 and 5: " + tsIndFast.diagnostics);

        // B2-2) if + single continue / break folds to a single forward conditional jump
        String foldSrc = "for (let i = 0; i < 10; i++) {\n  if (@unit === null) continue;\n  if (i == 5) break;\n  print(i);\n}\n";
        TsDiagnosticsEngine.DeepResult foldRes = TsBridge.compile(foldSrc, aCtx, cCtx);
        assertTrue(foldRes.canSave(), "Folded if+continue/break must compile cleanly: " + foldRes.allDiagnostics);
        int jumpCount = 0;
        boolean hasStrictEqJump = false, hasBreakEqJump = false;
        for(String line : foldRes.compiledMlog.split("\n")){
            String t = line.trim();
            if(t.startsWith("jump ")){
                jumpCount++;
                if(t.contains(" strictEqual @unit null")) hasStrictEqJump = true;
                if(t.contains(" equal i 5")) hasBreakEqJump = true;
            }
        }
        assertTrue(hasStrictEqJump && hasBreakEqJump && jumpCount == 3,
            "if+continue/break should fold to 1 jump each (+1 bottom-tested for back-edge = 3 jumps total), got "
            + jumpCount + ":\n" + foldRes.compiledMlog);

        // B2-3) Zero-arg void function call must NOT inject `0` on round-trip
        String zeroArgPy = "def helper():\n  print(1)\nhelper()\n";
        TsDiagnosticsEngine.DeepResult zaPy = TsBridge.compile(zeroArgPy, pyCtx, cCtx);
        assertTrue(zaPy.canSave(), "Zero-arg Python function should compile: " + zaPy.allDiagnostics);
        SugarToTs.EmitResult zaBackPy = TsBridge.sugarToCode(zaPy.sugarCode, false, CodeLanguage.PYTHON);
        assertTrue(zaBackPy.tsCode.contains("helper()") && !zaBackPy.tsCode.contains("helper(0)"),
            "Zero-arg Python call must round-trip as helper(), not helper(0):\n" + zaBackPy.tsCode);
        SugarToTs.EmitResult zaBackTs = TsBridge.sugarToCode(zaPy.sugarCode, false, CodeLanguage.TS);
        assertTrue(zaBackTs.tsCode.contains("helper();") && !zaBackTs.tsCode.contains("helper(0)"),
            "Zero-arg TS call must round-trip as helper();, not helper(0):\n" + zaBackTs.tsCode);

        // B2-4) Bracket pair matching skips strings & comments and handles adjacent & enclosing cursors
        String brSrc = "let s = \"(\"; // (\nfoo(arr[0], bar(1));\n";
        TsTokenBuffer brBuf = new TsTokenBuffer();
        TsLexer.lexInto(brSrc, brBuf, new ArrayList<>(), CodeLanguage.TS);
        int fooOpen = brSrc.indexOf("foo(") + 3;
        int fooClose = brSrc.lastIndexOf(')');
        int[] p1 = logicsugar.assist.ts.ui.CodeTextArea.findMatchingBrackets(brSrc, brBuf, fooOpen + 1);
        assertTrue(p1 != null && p1[0] == fooOpen && p1[1] == fooClose, "Cursor after '(' should match outer pair");
        int[] p2 = logicsugar.assist.ts.ui.CodeTextArea.findMatchingBrackets(brSrc, brBuf, fooClose + 1);
        assertTrue(p2 != null && p2[0] == fooOpen && p2[1] == fooClose, "Cursor after ')' should match outer pair");
        int afterBracket = brSrc.indexOf(", bar");
        int[] p3Adj = logicsugar.assist.ts.ui.CodeTextArea.findMatchingBrackets(brSrc, brBuf, afterBracket);
        assertTrue(p3Adj != null && p3Adj[0] == brSrc.indexOf('[') && p3Adj[1] == brSrc.indexOf(']'),
            "Cursor right after ']' should match '[0]'");
        int[] p3 = logicsugar.assist.ts.ui.CodeTextArea.findMatchingBrackets(brSrc, brBuf, afterBracket + 1);
        assertTrue(p3 != null && p3[0] == fooOpen && p3[1] == fooClose, "Cursor inside foo(...) should match enclosing pair");
        int insideStrParen = brSrc.indexOf("\"(\"") + 1;
        int[] p4 = logicsugar.assist.ts.ui.CodeTextArea.findMatchingBrackets(brSrc, brBuf, insideStrParen + 1);
        assertTrue(p4 == null, "Bracket inside string literal must not match");

        // B2-5) Block vertical guide lines (Python indent & TS/C++ braces) + color settings
        String pyGuideSrc = "def outer():\n  if a > 0:\n    print(a)\n  print(1)\n";
        TsTokenBuffer pyGBuf = new TsTokenBuffer();
        TsLexer.lexInto(pyGuideSrc, pyGBuf, new ArrayList<>(), CodeLanguage.PYTHON);
        int innerPrintOff = pyGuideSrc.indexOf("print(a)");
        List<logicsugar.assist.ts.ui.CodeTextArea.BlockGuide> pyGuides =
            logicsugar.assist.ts.ui.CodeTextArea.computeBlockGuides(pyGuideSrc, pyGBuf, CodeLanguage.PYTHON, innerPrintOff);
        assertTrue(pyGuides.size() == 2, "Python nested block should yield 2 guides, got: " + pyGuides.size());
        int activeCount = 0;
        for(logicsugar.assist.ts.ui.CodeTextArea.BlockGuide g : pyGuides){
            if(g.active){
                activeCount++;
                assertTrue(g.startLine0 == 1 && g.indentCols == 2, "Inner Python guide should start at line 1, col 2");
            }else{
                assertTrue(g.startLine0 == 0 && g.indentCols == 0, "Outer Python guide should start at line 0, col 0");
            }
        }
        assertTrue(activeCount == 1, "Exactly one Python guide must be active");

        String tsGuideSrc = "function f() {\n  if (a > 0) {\n    print(a);\n  }\n}\n";
        TsTokenBuffer tsGBuf = new TsTokenBuffer();
        TsLexer.lexInto(tsGuideSrc, tsGBuf, new ArrayList<>(), CodeLanguage.TS);
        int tsInnerOff = tsGuideSrc.indexOf("print(a)");
        List<logicsugar.assist.ts.ui.CodeTextArea.BlockGuide> tsGuides =
            logicsugar.assist.ts.ui.CodeTextArea.computeBlockGuides(tsGuideSrc, tsGBuf, CodeLanguage.TS, tsInnerOff);
        assertTrue(tsGuides.size() == 2, "TS nested braces should yield 2 guides, got: " + tsGuides.size());

        assertTrue(logicsugar.assist.ts.ui.CodeTextArea.setBlockGuideColorHex("#ff8800"), "Valid custom hex should be accepted");
        assertTrue("ff8800".equals(logicsugar.assist.ts.ui.CodeTextArea.getBlockGuideColorHex()), "Custom hex must persist");
        assertTrue(!logicsugar.assist.ts.ui.CodeTextArea.setBlockGuideColorHex("zzzzzz"), "Invalid hex must be rejected");
        assertTrue(logicsugar.assist.ts.ui.CodeTextArea.setBlockGuideColorHex("none") && !logicsugar.assist.ts.ui.CodeTextArea.isBlockGuideEnabled(),
            "'none' should disable block guides");
        logicsugar.assist.ts.ui.CodeTextArea.setBlockGuideColorHex(logicsugar.assist.ts.ui.CodeTextArea.DEFAULT_BLOCK_GUIDE_HEX);

        // B3-1) Screenshot 3 fix: __ls_* sanitization (including Chinese func names) + EOF jump label
        String rawLsFunc = "op add __ls_func_循环找回单位_ret @counter 1\njump 3 always x false\nprint 1\n";
        SugarToTs.EmitResult rawLsPy = TsBridge.sugarToCode(rawLsFunc, false, CodeLanguage.PYTHON);
        assertTrue(!rawLsPy.tsCode.contains("__ls_func_") && rawLsPy.tsCode.contains("_ls_func_循环找回单位_ret"),
            "__ls_* must be sanitized to _ls_* instead of shadowed by _0.._9 check:\n" + rawLsPy.tsCode);
        assertTrue(!rawLsPy.tsCode.contains("__raw(") && rawLsPy.tsCode.contains("jump(L3)") && rawLsPy.tsCode.contains(":L3"),
            "EOF jump target must emit jump(L3) + :L3 without __raw():\n" + rawLsPy.tsCode);
        TsDiagnosticsEngine.FastResult rawLsFast = TsDiagnosticsEngine.analyzeFast(rawLsPy.tsCode, 1L, pyCtx, null);
        assertTrue(!rawLsFast.hasErrors(), "Sanitized __ls_ + EOF label Python code must have 0 errors: " + rawLsFast.diagnostics);

        // B3-2) UnitPool (size<=4 select chain vs size>=5 @counter subroutine) + virtual memory read/write + span sync + FlagLayout
        String upSmallTs = ""
            + "const bigmem = span(\"cell1 + cell2\");\n"
            + "const wf = flaglayout(\"owner:16, slot:6, state:4, task:7, tx:10, ty:10\");\n"
            + "const decf = flaglayout(\"dec owner:6, slot:2, state:2, task:5\");\n"
            + "const squad = unitpool(4);\n"
            + "let idx = 1;\n"
            + "squad.set(idx, @unit);\n"
            + "let f0 = read(squad, 0);\n"
            + "let f = read(squad, idx);\n"
            + "write(f, squad, idx);\n"
            + "let st = wf.get(@unit, \"state\");\n"
            + "wf.set(@unit, \"tx\", 123);\n"
            + "let packed = wf.pack(1, 2, 3, 4, 5, 6);\n"
            + "let dp = decf.pack(100, 2, 3, 45);\n"
            + "let dst = decf.extract(dp, \"state\");\n"
            + "squad.syncTo(bigmem, 0);\n"
            + "squad.syncFrom(bigmem, 0);\n";
        TsDiagnosticsEngine.DeepResult upSmallRes = TsBridge.compile(upSmallTs, aCtx, cCtx);
        assertTrue(upSmallRes.canSave(), "Small unitpool + flaglayout + span sync must compile cleanly: " + upSmallRes.allDiagnostics);
        assertTrue(upSmallRes.compiledMlog.contains("sensor f0 __ls_up_squad_0 @flag"),
            "Constant read(squad, 0) must emit 1-line direct sensor without temp copy:\n" + upSmallRes.compiledMlog);
        assertTrue(upSmallRes.compiledMlog.contains("select __ls_up_u equal idx 0 __ls_up_squad_0"),
            "size=4 default raw unitpool must use branchless select chain without op floor:\n" + upSmallRes.compiledMlog);
        assertTrue(upSmallRes.compiledMlog.contains("sensor f __ls_up_u @flag"),
            "read(squad, idx) must emit zero-ubind sensor @flag:\n" + upSmallRes.compiledMlog);
        assertTrue(upSmallRes.compiledMlog.contains("op and __ls_fl_f __ls_fl_f 8998411751653375"),
            "53-bit binary clearMask for tx must be exact:\n" + upSmallRes.compiledMlog);
        assertTrue(upSmallRes.compiledMlog.contains("op idiv __ls_span_q"),
            "syncTo/syncFrom with span must route through SpanAccess:\n" + upSmallRes.compiledMlog);

        // Large unitpool (size=6) uses shared @counter jump-table subroutine
        String upLargeTs = "const fleet = unitpool(6);\nlet k = 2;\nfleet.set(k, @unit);\nfleet.bind(k);\n";
        TsDiagnosticsEngine.DeepResult upLargeRes = TsBridge.compile(upLargeTs, aCtx, cCtx);
        assertTrue(upLargeRes.canSave(), "Large unitpool must compile cleanly: " + upLargeRes.allDiagnostics);
        assertTrue(upLargeRes.compiledMlog.contains("op add __ls_up_fleet_ret @counter 1")
            && upLargeRes.compiledMlog.contains("set @counter __ls_up_fleet_ret")
            && upLargeRes.compiledMlog.contains("op add @counter @counter __ls_up_fleet_idx")
            && !upLargeRes.compiledMlog.contains("set __ls_up_fleet_idx")
            && !upLargeRes.compiledMlog.contains("set __ls_up_fleet_val")
            && upLargeRes.compiledMlog.contains("op mul __ls_up_fleet_idx k 2")
            && upLargeRes.compiledMlog.contains("set __ls_up_fleet_0 @unit"),
            "size=6 unitpool with single idx/val must specialize jump table and omit call-site idx/val copies:\n" + upLargeRes.compiledMlog);
        assertTrue(upLargeRes.sugarCode.contains("unitpoolop fleet set k @unit ~")
            && upLargeRes.sugarCode.contains("unitpoolop fleet bind k ~ ~"),
            "Code View pool.set/bind must emit block-mode unitpoolop cards:\n" + upLargeRes.sugarCode);

        // Code View autocomplete for unitpool and flaglayout members
        String acPoolSrc = "const sq = unitpool(6);\nsq.";
        TsDiagnosticsEngine.FastResult acPoolFast = TsDiagnosticsEngine.analyzeFast(acPoolSrc, 1L, aCtx, null);
        List<TsCompletionItem> poolComps = TsCompletionEngine.complete(acPoolSrc, acPoolSrc.length(), acPoolFast, aCtx, true);
        boolean hasBind = false, hasSet = false, hasSyncTo = false;
        for(TsCompletionItem it : poolComps){
            if("bind()".equals(it.label)) hasBind = true;
            if("set()".equals(it.label)) hasSet = true;
            if("syncTo()".equals(it.label)) hasSyncTo = true;
        }
        assertTrue(hasBind && hasSet && hasSyncTo, "Autocomplete on unitpool must suggest bind/set/syncTo: " + poolComps.size());

        String acFlSrc = "const wf = flaglayout(\"a:8, b:8\");\nwf.";
        TsDiagnosticsEngine.FastResult acFlFast = TsDiagnosticsEngine.analyzeFast(acFlSrc, 1L, aCtx, null);
        List<TsCompletionItem> flComps = TsCompletionEngine.complete(acFlSrc, acFlSrc.length(), acFlFast, aCtx, true);
        boolean hasPack = false, hasExtract = false;
        for(TsCompletionItem it : flComps){
            if("pack()".equals(it.label)) hasPack = true;
            if("extract()".equals(it.label)) hasExtract = true;
        }
        assertTrue(hasPack && hasExtract, "Autocomplete on flaglayout must suggest pack/extract: " + flComps.size());

        // Cross-language lossless round-trip (TS, C++, Python) with ZERO __raw()
        for(CodeLanguage lang : CodeLanguage.values()){
            SugarToTs.EmitResult rtCode = TsBridge.sugarToCode(upSmallRes.sugarCode, false, lang);
            assertTrue(!rtCode.tsCode.contains("__raw(") && rtCode.tsCode.contains("unitpool(4)")
                && rtCode.tsCode.contains("flaglayout(\"owner:16, slot:6, state:4, task:7, tx:10, ty:10\")"),
                "unitpool/flaglayout round-trip failed in " + lang + ":\n" + rtCode.tsCode);
        }

        // Validation: 54-bit binary and 16-digit decimal layouts rejected in TsTypeChecker
        TsDiagnosticsEngine.FastResult bad54 = TsDiagnosticsEngine.analyzeFast(
            "const bad = flaglayout(\"a:30, b:24\");\n", 1L, aCtx, null);
        assertTrue(bad54.hasErrors(), "54-bit binary flaglayout must be rejected");
        TsDiagnosticsEngine.FastResult bad16 = TsDiagnosticsEngine.analyzeFast(
            "const bad = flaglayout(\"dec a:8, b:8\");\n", 1L, aCtx, null);
        assertTrue(bad16.hasErrors(), "16-digit decimal flaglayout must be rejected");

        // Formal-verification counterexample regressions:
        // 1C: Default large unitpool emits bare jump table (no floor/oob); explicit bounds mode emits NaN-safe guard
        assertTrue(!upLargeRes.compiledMlog.contains("op floor __ls_up_fleet_idx")
            && !upLargeRes.compiledMlog.contains("_oob")
            && upLargeRes.compiledMlog.contains("ubind __ls_up_fleet_0"),
            "Default large unitpool must emit bare jump table without floor/oob:\n" + upLargeRes.compiledMlog);
        String upBoundedTs = "const fleet = unitpool(6, \"unit\", \"bounds\");\nlet k = 2;\nfleet.set(k, @unit);\nfleet.bind(k);\n";
        TsDiagnosticsEngine.DeepResult upBoundedRes = TsBridge.compile(upBoundedTs, aCtx, cCtx);
        assertTrue(upBoundedRes.canSave()
            && upBoundedRes.compiledMlog.contains("jump __ls_up_fleet_bind_ok greaterThanEq __ls_up_fleet_idx 0")
            && upBoundedRes.compiledMlog.contains("ubind __ls_up_fleet_0"),
            "Bounded large unitpool must use NaN-safe inverted lower-bound guard:\n" + upBoundedRes.compiledMlog);
        // 1A/1B: floor + max 0 guard emitted before binary/decimal flaglayout writes
        assertTrue(upSmallRes.compiledMlog.contains("op floor __ls_fl_v 123 0")
            && upSmallRes.compiledMlog.contains("op max __ls_fl_v __ls_fl_v 0"),
            "flaglayout writeField must floor & clamp val to prevent negative/fractional corruption:\n" + upSmallRes.compiledMlog);
        // 5A: Interleaved mismatched brackets `([)]` must NOT falsely match
        String misBr = "([)]";
        TsTokenBuffer misBuf = new TsTokenBuffer();
        TsLexer.lexInto(misBr, misBuf, new ArrayList<>(), CodeLanguage.TS);
        assertTrue(logicsugar.assist.ts.ui.CodeTextArea.findMatchingBrackets(misBr, misBuf, 1) == null,
            "Interleaved mismatched brackets `([)]` must return null");

        // Code View Find & Replace engine regression tests (TsFindReplace)
        String sample = "let Foo = @unit;\nprint(foo + FOO);\n";
        int[] hits = logicsugar.assist.ts.ui.TsFindReplace.findAllMatches(sample, "foo");
        assertTrue(hits.length == 3 && hits[0] == 4 && hits[1] == 23 && hits[2] == 29,
            "findAllMatches must find 3 case-insensitive hits, got " + java.util.Arrays.toString(hits));
        logicsugar.assist.ts.ui.TsFindReplace.Result singleRep =
            logicsugar.assist.ts.ui.TsFindReplace.replaceAt(sample, "foo", "bar$1\\x", hits[1]);
        assertTrue(singleRep.replacedCount == 1
            && singleRep.text.equals("let Foo = @unit;\nprint(bar$1\\x + FOO);\n")
            && singleRep.cursorPos == hits[1] + "bar$1\\x".length(),
            "replaceAt must replace literally without regex expansion: " + singleRep.text);
        logicsugar.assist.ts.ui.TsFindReplace.Result staleRep =
            logicsugar.assist.ts.ui.TsFindReplace.replaceAt(sample, "foo", "bar", 0);
        assertTrue(staleRep.replacedCount == 0 && staleRep.text.equals(sample),
            "replaceAt must reject non-matching offset");
        logicsugar.assist.ts.ui.TsFindReplace.Result selfContaining =
            logicsugar.assist.ts.ui.TsFindReplace.replaceAll("aaa", "a", "aa");
        assertTrue(selfContaining.replacedCount == 3 && selfContaining.text.equals("aaaaaa"),
            "replaceAll must handle replacement containing query without looping: " + selfContaining.text);
        logicsugar.assist.ts.ui.TsFindReplace.Result deleteAll =
            logicsugar.assist.ts.ui.TsFindReplace.replaceAll(sample, "FOO", "");
        assertTrue(deleteAll.replacedCount == 3 && deleteAll.text.equals("let  = @unit;\nprint( + );\n"),
            "replaceAll with empty replacement must delete all matches: " + deleteAll.text);

        // 1. Chinese variable name completion (TsCaretContext + TsCompletionEngine)
        String zhSrc = "let 血量上限 = 100;\nlet 当前 = 血";
        TsDiagnosticsEngine.FastResult zhFast = TsDiagnosticsEngine.analyzeFast(zhSrc, 1L, aCtx, null);
        TsCaretContext zhCaret = TsCaretContext.analyze(zhSrc, zhSrc.length(), zhFast.tokens);
        assertTrue("血".equals(zhCaret.prefix),
            "Chinese identifier prefix must be extracted, got: '" + zhCaret.prefix + "'");
        assertTrue(TsCompletionEngine.shouldAutoTrigger(zhSrc, zhSrc.length(), '血', zhFast.tokens),
            "Typing a Chinese variable character must auto-trigger completion");
        List<TsCompletionItem> zhItems = TsCompletionEngine.complete(zhSrc, zhSrc.length(), zhFast, aCtx, false);
        boolean foundZhVar = false;
        for(TsCompletionItem it : zhItems){
            if("血量上限".equals(it.label)){ foundZhVar = true; break; }
        }
        assertTrue(foundZhVar, "Chinese variable 血量上限 must appear in completion candidates");

        // 2. Trailing inline comment warning (standalone comments must stay clean)
        TsDiagnosticsEngine.FastResult standComment = TsDiagnosticsEngine.analyzeFast(
            "// standalone comment\nlet a = 1;\n", 1L, aCtx, null);
        assertTrue(standComment.warningCount == 0,
            "Standalone comment must not emit trailing-comment warning, got " + standComment.warningCount);
        TsDiagnosticsEngine.FastResult trailTs = TsDiagnosticsEngine.analyzeFast(
            "let a = 1; // will be dropped\n", 1L, aCtx, null);
        boolean hasTrailWarn = false;
        for(TsDiagnostic d : trailTs.diagnostics){
            if("ts.comment.trailing".equals(d.code) && d.severity == TsDiagnostic.Severity.WARNING){
                hasTrailWarn = true;
            }
        }
        assertTrue(hasTrailWarn, "Trailing // comment after code must emit ts.comment.trailing warning");
        TsDiagnosticsEngine.AnalysisContext pyTrailCtx = new TsDiagnosticsEngine.AnalysisContext(
            false, false, java.util.Collections.emptySet(), java.util.Collections.emptySet(),
            java.util.Collections.emptyMap(), CodeLanguage.PYTHON);
        TsDiagnosticsEngine.FastResult trailPy = TsDiagnosticsEngine.analyzeFast(
            "a = 1 # inline py comment\n", 1L, pyTrailCtx, null);
        boolean hasPyTrailWarn = false;
        for(TsDiagnostic d : trailPy.diagnostics){
            if("ts.comment.trailing".equals(d.code) && d.severity == TsDiagnostic.Severity.WARNING){
                hasPyTrailWarn = true;
            }
        }
        assertTrue(hasPyTrailWarn, "Trailing # comment in Python mode must emit ts.comment.trailing warning");

        // 3. Mobile symbol bar smart = -> == -> === / != / <= / >= / += merging
        logicsugar.assist.ts.ui.TsMobileSymbolBar.SmartEdit eq1 =
            logicsugar.assist.ts.ui.TsMobileSymbolBar.smartInsertEquals("a", 1, 1);
        assertTrue("a = ".equals(eq1.text) && eq1.caret == 4, "first = expected 'a = ', got '" + eq1.text + "'");
        logicsugar.assist.ts.ui.TsMobileSymbolBar.SmartEdit eq2 =
            logicsugar.assist.ts.ui.TsMobileSymbolBar.smartInsertEquals(eq1.text, eq1.caret, eq1.caret);
        assertTrue("a == ".equals(eq2.text) && eq2.caret == 5, "second = expected 'a == ', got '" + eq2.text + "'");
        logicsugar.assist.ts.ui.TsMobileSymbolBar.SmartEdit eq3 =
            logicsugar.assist.ts.ui.TsMobileSymbolBar.smartInsertEquals(eq2.text, eq2.caret, eq2.caret);
        assertTrue("a === ".equals(eq3.text) && eq3.caret == 6, "third = expected 'a === ', got '" + eq3.text + "'");
        logicsugar.assist.ts.ui.TsMobileSymbolBar.SmartEdit neq =
            logicsugar.assist.ts.ui.TsMobileSymbolBar.smartInsertEquals("a!", 2, 2);
        assertTrue("a != ".equals(neq.text), "a! + = expected 'a != ', got '" + neq.text + "'");
        logicsugar.assist.ts.ui.TsMobileSymbolBar.SmartEdit lte =
            logicsugar.assist.ts.ui.TsMobileSymbolBar.smartInsertEquals("a<", 2, 2);
        assertTrue("a <= ".equals(lte.text), "a< + = expected 'a <= ', got '" + lte.text + "'");
        logicsugar.assist.ts.ui.TsMobileSymbolBar.SmartEdit gte =
            logicsugar.assist.ts.ui.TsMobileSymbolBar.smartInsertEquals("a>", 2, 2);
        assertTrue("a >= ".equals(gte.text), "a> + = expected 'a >= ', got '" + gte.text + "'");

        // 4. @ and bare LAccess sensor Chinese glosses must not fall back to generic labels
        assertTrue("当前血量".equals(TsZhGloss.lookup(new TsCompletionItem("health", "health", "", "", "", TsCompletionItem.Kind.SENSOR, 0, 0, 0))),
            "Bare sensor 'health' must resolve to '当前血量'");
        assertTrue("当前弹药类型".equals(TsZhGloss.lookup(new TsCompletionItem("currentAmmoType", "currentAmmoType", "", "", "", TsCompletionItem.Kind.SENSOR, 0, 0, 0))),
            "Bare sensor 'currentAmmoType' must resolve to '当前弹药类型'");
        assertTrue("圆周率π".equals(TsZhGloss.lookup(new TsCompletionItem("@pi", "@pi", "", "", "", TsCompletionItem.Kind.AT_VAR, 0, 0, 0))),
            "@pi must resolve to '圆周率π'");
        assertTrue("显示屏宽度".equals(TsZhGloss.lookup(new TsCompletionItem("@displayWidth", "@displayWidth", "", "", "", TsCompletionItem.Kind.SENSOR, 0, 0, 0))),
            "@displayWidth must resolve to '显示屏宽度'");
        assertTrue("铍".equals(TsZhGloss.lookup(new TsCompletionItem("@beryllium", "@beryllium", "", "", "", TsCompletionItem.Kind.CONSTANT, 0, 0, 0))),
            "@beryllium must resolve to '铍'");

        // 5. Math.abs(a-b) is a multi-line chain: it takes the chain marker (never the single-line
        // card marker) and the op lines stay unique (no duplicate _tmp0 = a - b).
        {
            TsToSugar.Result mathSubRes = TsBridge.tsToSugar("a = Math.abs(a-b)\n", aCtx);
            assertTrue(mathSubRes.sugarCode.contains("op sub _0 a b"), "Expected op sub _0 a b, got:\n" + mathSubRes.sugarCode);
            assertTrue(mathSubRes.sugarCode.contains("op abs a _0 0"), "Expected op abs a _0 0, got:\n" + mathSubRes.sugarCode);
            assertTrue(!mathSubRes.sugarCode.contains("# @ls-expr-card "),
                "Multi-line Math.abs(a-b) must not emit the single-line card marker, got:\n" + mathSubRes.sugarCode);
            assertTrue(mathSubRes.sugarCode.contains(logicsugar.assist.expr.ExprStatement.chainMarkerPrefix + "a \"abs(a - b)\""),
                "Multi-line Math.abs(a-b) must emit the chain marker, got:\n" + mathSubRes.sugarCode);
            int subCount = 0;
            for(String ln : mathSubRes.sugarCode.split("\n")){
                if(ln.trim().equals("op sub _0 a b")) subCount++;
            }
            assertTrue(subCount == 1, "op sub _0 a b must appear exactly once, got " + subCount);
        }

        // 6. Declared hyphenated variable in Math.* emits direct mlog op without temp variable
        {
            TsToSugar.Result hypRes = TsBridge.tsToSugar("let a-b = -5;\na = Math.abs(a-b);\n", aCtx);
            assertTrue(hypRes.sugarCode.contains("op abs a a-b 0"),
                "Expected direct 'op abs a a-b 0' for declared hyphenated variable, got:\n" + hypRes.sugarCode);
            assertTrue(!hypRes.sugarCode.contains("_t0"),
                "Direct Math.abs(a-b) should not allocate temp var, got:\n" + hypRes.sugarCode);
        }

        // 7. Code view autocomplete recognizes hyphenated variable names
        {
            String src1 = "let my-var = 1;\nmy-";
            TsDiagnosticsEngine.FastResult fast1 = TsDiagnosticsEngine.analyzeFast(src1, 1L, aCtx, null);
            assertTrue(TsCompletionEngine.shouldAutoTrigger(src1, src1.length(), '-', fast1.tokens),
                "Typing '-' after ident must auto-trigger completion for hyphenated variables");
            List<TsCompletionItem> items1 = TsCompletionEngine.complete(src1, src1.length(), fast1, aCtx, false);
            TsCompletionItem found1 = null;
            for(TsCompletionItem it : items1){
                if("my-var".equals(it.label)){ found1 = it; break; }
            }
            assertTrue(found1 != null, "Expected 'my-var' completion after 'my-'");
            assertTrue(found1.replaceStart == src1.lastIndexOf("my-"),
                "Expected replaceStart at 'my-', got " + found1.replaceStart);

            String src2 = "let my-var = 1;\nmy-v";
            TsDiagnosticsEngine.FastResult fast2 = TsDiagnosticsEngine.analyzeFast(src2, 2L, aCtx, null);
            List<TsCompletionItem> items2 = TsCompletionEngine.complete(src2, src2.length(), fast2, aCtx, false);
            TsCompletionItem found2 = null;
            for(TsCompletionItem it : items2){
                if("my-var".equals(it.label)){ found2 = it; break; }
            }
            assertTrue(found2 != null, "Expected 'my-var' completion for 'my-v'");
            assertTrue(found2.replaceStart == src2.lastIndexOf("my-v"),
                "Expected replaceStart at 'my-v', got " + found2.replaceStart);

            // Subtraction with non-hyphenated vars still completes RHS variable cleanly
            String src3 = "let x = 1; let val = 2;\nx-v";
            TsDiagnosticsEngine.FastResult fast3 = TsDiagnosticsEngine.analyzeFast(src3, 3L, aCtx, null);
            List<TsCompletionItem> items3 = TsCompletionEngine.complete(src3, src3.length(), fast3, aCtx, false);
            TsCompletionItem found3 = null;
            for(TsCompletionItem it : items3){
                if("val".equals(it.label)){ found3 = it; break; }
            }
            assertTrue(found3 != null, "Expected 'val' completion for 'x-v'");
            assertTrue(found3.replaceStart == src3.length() - 1,
                "Expected replaceStart at 'v' for 'x-v', got " + found3.replaceStart);
        }

        // 8. Clipboard export/import preserves jump label names (# @ls-label and vanilla label:)
        {
            String exportedWithLabels = "jump 2 equal a 0\nprint \"hi\"\nend\n# @ls-label 2 done_lbl";
            java.util.Map<Integer, String> imported1 = SugarToTs.extractLabelNamesFromImport(exportedWithLabels);
            assertTrue("done_lbl".equals(imported1.get(2)),
                "Expected # @ls-label to restore 'done_lbl' at index 2, got: " + imported1);
            SugarToTs.EmitResult emitted1 = SugarToTs.emit("jump 2 equal a 0\nprint \"hi\"\nend", false, CodeLanguage.TS, imported1);
            assertTrue(emitted1.tsCode.contains("done_lbl"),
                "Expected emitted TS code to preserve 'done_lbl', got:\n" + emitted1.tsCode);

            String vanillaWithLabel = "start_loop:\nprint \"tick\"\njump start_loop always";
            java.util.Map<Integer, String> imported2 = SugarToTs.extractLabelNamesFromImport(vanillaWithLabel);
            assertTrue("start_loop".equals(imported2.get(0)),
                "Expected vanilla label: to restore 'start_loop' at index 0, got: " + imported2);

            // Trailing label at idx == stmtCount must also be preserved through extract + emit
            String eofLabelExport = "jump 2 equal a 0\nprint \"hi\"\n# @ls-label 2 eof_done";
            java.util.Map<Integer, String> imported3 = SugarToTs.extractLabelNamesFromImport(eofLabelExport);
            assertTrue("eof_done".equals(imported3.get(2)),
                "Expected EOF # @ls-label to restore 'eof_done' at index 2, got: " + imported3);
            SugarToTs.EmitResult emitted3 = SugarToTs.emit("jump 2 equal a 0\nprint \"hi\"", false, CodeLanguage.TS, imported3);
            assertTrue(emitted3.tsCode.contains("eof_done"),
                "Expected emitted TS code to preserve EOF label 'eof_done', got:\n" + emitted3.tsCode);
        }
    }

    private static void testPartialHyphenMemberNoStackOverflow(){
        TsDiagnosticsEngine.AnalysisContext tsCtx = TsDiagnosticsEngine.AnalysisContext.simple(false, CodeLanguage.TS);
        TsDiagnosticsEngine.CompileContext cCtx = TsDiagnosticsEngine.CompileContext.defaults(false, false);

        // Full valid sensor expressions on plain and hyphenated receivers must keep working.
        String[] validSources = {
            "block = @this\nmaxhe = block.maxHealth\n",
            "rec-block = @this\nmaxhe = rec-block.maxHealth\n"
        };
        String[] expectedSensors = {
            "sensor maxhe block @maxHealth",
            "sensor maxhe rec-block @maxHealth"
        };
        for(int i = 0; i < validSources.length; i++){
            TsToSugar.Result r = TsBridge.tsToSugar(validSources[i], tsCtx);
            assertTrue(r.diagnostics.isEmpty(), "valid sensor source should lower cleanly: "
                + validSources[i] + " -> " + r.diagnostics);
            assertTrue(r.sugarCode != null && r.sugarCode.contains(expectedSensors[i]),
                "expected direct sensor lowering for " + validSources[i] + ", got:\n" + r.sugarCode);
            TsDiagnosticsEngine.DeepResult compiled = TsBridge.compile(validSources[i], tsCtx, cCtx);
            assertTrue(compiled.canSave(), "valid sensor source should compile: "
                + validSources[i] + " -> " + compiled.allDiagnostics);
        }

        // Typing `maxHealth` one character at a time after a hyphenated receiver previously
        // recursed forever in hoistForExprCompiler <-> emitAssignToVar for the partial member
        // `rec-block.max` (StackOverflowError). Every prefix must terminate with diagnostics only.
        String prop = "maxHealth";
        String[] contexts = {
            "rec-block = @this\nmaxhe = rec-block.%s\n",
            "rec-block = @this\nmaxhe = rec-block.%s + 1\n",
            "rec-block = @this\nif(rec-block.%s > 0){\n  maxhe = 1;\n}\n",
            "rec-block = @this\nwhile(rec-block.%s > 0){\n  maxhe = 1;\n}\n",
            "rec-block = @this\nfor(let i = 0; i < 3; i++){\n  maxhe = rec-block.%s;\n}\n",
            "rec-block = @this\nfunction getVal(): number { return rec-block.%s; }\nmaxhe = getVal();\n",
            "rec-block = @this\nmaxhe = rec-block.%s + @__EPS__\n"
        };
        for(String template : contexts){
            for(int len = 1; len <= prop.length(); len++){
                String src = String.format(template, prop.substring(0, len));
                try{
                    TsDiagnosticsEngine.FastResult fast = TsDiagnosticsEngine.analyzeFast(src, 0L, tsCtx, null);
                    assertTrue(fast.errorCount == 0, "partial typing should reach lowering (not stop in fast phase): "
                        + src + " -> " + fast.diagnostics);
                    TsDiagnosticsEngine.DeepResult deep = TsDiagnosticsEngine.analyzeDeep(fast, cCtx);
                    if(len == prop.length()){
                        assertTrue(deep.canSave(), "completed sensor in context should compile: " + src
                            + "\n" + deep.allDiagnostics);
                    }else{
                        assertTrue(!deep.canSave(), "partial member should fail with diagnostics, not save: " + src
                            + "\n" + deep.sugarCode);
                        assertTrue(deep.errorCount > 0, "partial member should report an error: " + src
                            + "\n" + deep.allDiagnostics);
                    }
                }catch(StackOverflowError e){
                    throw new AssertionError("stack overflow while typing partial hyphenated member: " + src, e);
                }
            }
        }

        // Invalid nested/content member chains must fail gracefully with an error and no dangling
        // temp variable instead of re-entering hoisting.
        String[] invalidSources = {
            "rec-block = @this\nlet v = rec-block.copper.max;\n",
            "rec-block = @this\nlet v = rec-block.max[0];\n"
        };
        for(String src : invalidSources){
            try{
                TsDiagnosticsEngine.FastResult fast = TsDiagnosticsEngine.analyzeFast(src, 0L, tsCtx, null);
                assertTrue(fast.errorCount == 0, "invalid nested member should reach lowering: " + src
                    + " -> " + fast.diagnostics);
                TsDiagnosticsEngine.DeepResult deep = TsDiagnosticsEngine.analyzeDeep(fast, cCtx);
                assertTrue(deep != null && deep.errorCount > 0 && !deep.canSave(),
                    "invalid nested member should report an error: " + src + "\n" + deep.allDiagnostics);
                TsToSugar.Result lower = TsBridge.tsToSugar(src, tsCtx);
                assertTrue(lower.diagnostics != null && !lower.diagnostics.isEmpty(),
                    "invalid nested member should record a lowering diagnostic: " + src);
            }catch(StackOverflowError e){
                throw new AssertionError("stack overflow on invalid member source: " + src, e);
            }
        }
        TsToSugar.Result badIndex = TsBridge.tsToSugar(
            "rec-block = @this\nlet v = rec-block.max[0];\n", tsCtx);
        assertTrue(!badIndex.diagnostics.isEmpty(), "invalid index member should report an error");
        assertTrue(badIndex.sugarCode == null || !badIndex.sugarCode.contains("_t0"),
            "invalid index member must not reference a dangling temp:\n" + badIndex.sugarCode);
        TsToSugar.Result badNested = TsBridge.tsToSugar(
            "rec-block = @this\nlet v = rec-block.copper.max;\n", tsCtx);
        assertTrue(!badNested.diagnostics.isEmpty(), "invalid nested member should report an error");
        if(badNested.sugarCode != null && badNested.sugarCode.contains("_t0")){
            assertTrue(badNested.sugarCode.contains("sensor _t0 rec-block @copper"),
                "any temp emitted while lowering must be defined:\n" + badNested.sugarCode);
        }
        TsToSugar.Result failedHoist = TsBridge.tsToSugar(
            "rec-block = @this\nlet v = rec-block.copper[@__TILESIZE__];\n", tsCtx);
        int arrayBaseErrors = 0;
        for(TsDiagnostic d : failedHoist.diagnostics){
            if(d.message != null && d.message.contains("array_base_var")) arrayBaseErrors++;
        }
        assertTrue(failedHoist.diagnostics.size() == 1 && arrayBaseErrors == 1,
            "failed hoist must not duplicate compile diagnostics:\n" + failedHoist.diagnostics);

        // Hyphenated array index with a compile-time constant is valid and folds to read addr 8.
        TsDiagnosticsEngine.DeepResult constIndex = TsBridge.compile(
            "let rec-block = cell1;\nlet v = rec-block[@__TILESIZE__];\n", tsCtx, cCtx);
        assertTrue(constIndex.canSave(), "hyphenated index with @__ constant should compile: "
            + constIndex.allDiagnostics);
        assertTrue(constIndex.sugarCode != null && constIndex.sugarCode.contains("read v rec-block 8"),
            "hyphenated index with @__ constant should fold to read v rec-block 8:\n" + constIndex.sugarCode);

        // Valid content-sensor + compile-constant expression must still lower the content sensor
        // through a hoisted temp and keep compiling.
        TsToSugar.Result contentConst = TsBridge.tsToSugar(
            "rec-block = @this\nlet v = @__EPS__ + rec-block.copper;\n", tsCtx);
        assertTrue(contentConst.diagnostics.isEmpty(),
            "content sensor with @__ constant should compile: " + contentConst.diagnostics);
        assertTrue(contentConst.sugarCode != null
                && contentConst.sugarCode.contains("sensor _t0 rec-block @copper")
                && contentConst.sugarCode.contains("v"),
            "content sensor hoist missing from lowering:\n" + contentConst.sugarCode);
    }

}

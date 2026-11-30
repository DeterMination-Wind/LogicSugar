package logicsugar.assist.ts;

import mindustry.logic.SugarCompiler;
import mindustry.logic.SugarStatements;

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

        testLexerAtHyphenAndErrors();
        testParserRecovery();
        testTsToSugarAndVanillaMlogCompile();
        testBidirectionalRoundTrip();
        testCarrierAndDebugPassthrough();
        testSemanticAndTypeDiagnostics();
        testContextAwareAutocomplete();
        testFormatterAndScheduler();
        testReviewRegressions();
        testCppAndPythonStyles();
        testReleaseAuditRegressions();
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
        assertTrue(pyForLe.tsCode.contains("while i <= 10:") && pyForLe.tsCode.contains("i += 2"),
            "Python fallback while loop must preserve step update: " + pyForLe.tsCode);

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

}

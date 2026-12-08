package logicsugar.assist.expr;

import arc.struct.Seq;
import logicsugar.LogicSugarMod;
import mindustry.Vars;
import mindustry.logic.GlobalVars;
import mindustry.logic.LAssembler;
import mindustry.logic.LExecutor;
import mindustry.logic.LStatement;
import mindustry.logic.SugarCompiler;
import mindustry.logic.SugarFunctions;
import mindustry.logic.SugarStatements;
import mindustry.logic.SugarStatements.ConstStatement;
import mindustry.logic.SugarStatements.PrintFmtStatement;

import java.util.Collections;
import java.util.List;

/**
 * Comprehensive headless self-test for:
 * <ul>
 *   <li>Ternary operator ({@code cond ? a : b}) compilation, nesting, execution, and card marker persistence</li>
 *   <li>Compound assignments ({@code +=, -=, *=, /=, %=, //=}) in {@link ExprTextImport}</li>
 *   <li>Compile-time constant folding &amp; safe algebraic simplification in {@link ExprCompiler}</li>
 *   <li>{@link ConstRegistry} &amp; {@link ConstStatement} write/parse round-trip, validation, and substitution</li>
 *   <li>{@link PrintFmtStatement} write/parse round-trip and {@link PrintFmtStatement#expandToMlog}</li>
 * </ul>
 */
public class ExprEnhancementSelfTest{
    public static void main(String[] args){
        LogicSugarMod.registerStatements();
        Vars.logicVars = new GlobalVars();

        testTernaryCompilation();
        testTernaryExecution();
        testTernaryCardPersistence();
        testCompoundAssignmentImport();
        testConstantFoldingAndSimplification();
        testConstStatementAndRegistry();
        testPrintFmtStatementAndExpansion();
        testPrintFmtLibraryAndEscaping();

        System.out.println("LogicSugar expression enhancement self-test passed.");
    }

    // ===== 1. Ternary operator =====

    private static void testTernaryCompilation(){
        // Direct comparison conditions emit SelectLine directly
        check(textOf(ExprCompiler.compile("x", "a > 0 ? 1 : 2"))
            .equals("select x greaterThan a 0 1 2"), "greaterThan ternary");
        check(textOf(ExprCompiler.compile("x", "a == b ? 10 : 20"))
            .equals("select x equal a b 10 20"), "equal ternary");
        check(textOf(ExprCompiler.compile("x", "a != b ? c : d"))
            .equals("select x notEqual a b c d"), "notEqual ternary");
        check(textOf(ExprCompiler.compile("x", "a <= 5 ? 1 : 0"))
            .equals("select x lessThanEq a 5 1 0"), "lessThanEq ternary");
        check(textOf(ExprCompiler.compile("x", "a >= 5 ? 1 : 0"))
            .equals("select x greaterThanEq a 5 1 0"), "greaterThanEq ternary");
        check(textOf(ExprCompiler.compile("x", "a < 5 ? 1 : 0"))
            .equals("select x lessThan a 5 1 0"), "lessThan ternary");
        check(textOf(ExprCompiler.compile("x", "a === b ? 1 : 0"))
            .equals("select x strictEqual a b 1 0"), "strictEqual ternary");

        // Non-comparison value condition emits select ... notEqual cond 0 a b
        check(textOf(ExprCompiler.compile("x", "flag ? a : b"))
            .equals("select x notEqual flag 0 a b"), "value condition ternary");

        // Nested right-associative ternary: a > 10 ? 3 : a > 5 ? 2 : 1
        String nested = textOf(ExprCompiler.compile("x", "a > 10 ? 3 : a > 5 ? 2 : 1"));
        check(nested.equals("select _0 greaterThan a 5 2 1\nselect x greaterThan a 10 3 _0"),
            "right-associative nested ternary mismatch:\n" + nested);

        // Missing colon must fail
        checkThrows(() -> ExprCompiler.compile("x", "a > 0 ? 1"), "missing colon in ternary");
    }

    private static void testTernaryExecution(){
        // Execute nested ternary on real Mindustry LExecutor
        String code = "set a 12\n"
            + textOf(ExprCompiler.compile("r1", "a > 10 ? 3 : a > 5 ? 2 : 1")) + "\n"
            + "set a 7\n"
            + textOf(ExprCompiler.compile("r2", "a > 10 ? 3 : a > 5 ? 2 : 1")) + "\n"
            + "set a 2\n"
            + textOf(ExprCompiler.compile("r3", "a > 10 ? 3 : a > 5 ? 2 : 1")) + "\n"
            + "set flag 1\n"
            + textOf(ExprCompiler.compile("r4", "flag ? 42 : 99")) + "\n"
            + "set flag 0\n"
            + textOf(ExprCompiler.compile("r5", "flag ? 42 : 99")) + "\n"
            + "stop\n";
        LExecutor exec = runMlog(code, 50);
        checkNum(exec, "r1", 3);
        checkNum(exec, "r2", 2);
        checkNum(exec, "r3", 1);
        checkNum(exec, "r4", 42);
        checkNum(exec, "r5", 99);
    }

    private static void testTernaryCardPersistence(){
        List<ExprCompiler.Line> lines = ExprCompiler.compile("x", "a > 0 ? 1 : 2");
        check(lines.size() == 1 && lines.get(0) instanceof ExprCompiler.SelectLine,
            "single ternary must compile to 1 SelectLine");
        // ExprHook.statementFor must keep returning null for SelectLine so unfoldAll retains the Expr card
        check(ExprHook.hasUnmappableLine(lines),
            "SelectLine must remain unmappable so unfoldAll retains the Expr card");

        ExprStatement card = new ExprStatement();
        card.dest = "x";
        card.expr = "a > 0 ? 1 : 2";
        StringBuilder sb = new StringBuilder();
        card.write(sb);
        String written = sb.toString();
        check(written.equals("select x greaterThan a 0 1 2\n" + ExprStatement.cardMarkerPrefix + "x \"a > 0 ? 1 : 2\""),
            "single-line ternary card must write its marker:\n" + written);

        ExprTextImport.Plan plan = ExprTextImport.plan(written);
        check(!plan.isEmpty(), "ternary card marker not recognized by ExprTextImport.plan");
        Seq<LStatement> parsed = LAssembler.read(plan.text(), true);
        check(ExprTextImport.applyToStatements(parsed, plan) == 1, "ternary card marker not applied");
        check(parsed.get(0) instanceof ExprStatement restored
                && "x".equals(restored.dest) && "a > 0 ? 1 : 2".equals(restored.expr),
            "ternary card did not round-trip through marker");
    }

    // ===== 2. Compound assignments =====

    private static void testCompoundAssignmentImport(){
        checkImport("x += 1", "x", "x + 1");
        checkImport("x -= y", "x", "x - y");
        checkImport("x *= 2", "x", "x * 2");
        checkImport("x /= 4", "x", "x / 4");
        checkImport("x %= 10", "x", "x % 10");
        checkImport("x //= 2", "x", "x // 2");

        // No-space forms
        checkImport("x+=1", "x", "x + 1");
        checkImport("x//=2", "x", "x // 2");

        // Complex RHS wraps in parentheses to preserve precedence
        checkImport("x *= a + b", "x", "x * (a + b)");
        checkImport("x -= a - b", "x", "x - (a - b)");
        checkImport("x += -5", "x", "x + (-5)");

        // All valid assignable targets
        checkImport("buf[i] += 1", "buf[i]", "buf[i] + 1");
        checkImport("buf[i + 1] *= a + b", "buf[i + 1]", "buf[i + 1] * (a + b)");
        checkImport("p.hp -= dmg * 2", "p.hp", "p.hp - (dmg * 2)");
        checkImport("@counter += 2", "@counter", "@counter + 2");

        // Claimed tokens and non-writable @ targets remain untouched
        check(ExprTextImport.plan("set += 1").isEmpty(), "claimed token 'set += 1' must be skipped");
        check(ExprTextImport.plan("set+=1").isEmpty(), "claimed token 'set+=1' must be skipped");
        check(ExprTextImport.plan("array+=1").isEmpty(), "claimed token 'array+=1' must be skipped");
        check(ExprTextImport.plan("@unit += 1").isEmpty(), "non-writable '@unit += 1' must be skipped");
        check(ExprTextImport.plan("x == 5").isEmpty(), "comparison 'x == 5' must be skipped");
        check(ExprTextImport.plan("x != 5").isEmpty(), "comparison 'x != 5' must be skipped");
        check(ExprTextImport.plan("x <= 5").isEmpty(), "comparison 'x <= 5' must be skipped");
        check(ExprTextImport.plan("x >= 5").isEmpty(), "comparison 'x >= 5' must be skipped");
    }

    // ===== 3. Constant folding & safe algebraic simplification =====

    private static void testConstantFoldingAndSimplification(){
        // Multi-op constant folding
        check(textOf(ExprCompiler.compile("x", "2 + 3 * 4")).equals("set x 14"),
            "2 + 3 * 4 should fold to set x 14");
        check(textOf(ExprCompiler.compile("x", "(1 + 2) * (3 + 4)")).equals("set x 21"),
            "(1 + 2) * (3 + 4) should fold to set x 21");
        check(textOf(ExprCompiler.compile("x", "1 + 2 + 3")).equals("set x 6"),
            "1 + 2 + 3 should fold to set x 6");

        // Nested constant folding inside dynamic expression
        check(textOf(ExprCompiler.compile("x", "a + (2 + 3 * 4)")).equals("op add x a 14"),
            "a + (2 + 3 * 4) should fold right subtree to 14");
        check(textOf(ExprCompiler.compile("x", "a * (2 + 3)")).equals("op mul x a 5"),
            "a * (2 + 3) should fold right subtree to 5");

        // Safe unary constant folding
        check(textOf(ExprCompiler.compile("x", "abs(-5)")).equals("set x 5"), "abs(-5)");
        check(textOf(ExprCompiler.compile("x", "floor(3.7)")).equals("set x 3"), "floor(3.7)");
        check(textOf(ExprCompiler.compile("x", "ceil(3.2)")).equals("set x 4"), "ceil(3.2)");
        check(textOf(ExprCompiler.compile("x", "round(3.6)")).equals("set x 4"), "round(3.6)");
        check(textOf(ExprCompiler.compile("x", "!0")).equals("set x 1"), "!0");
        check(textOf(ExprCompiler.compile("x", "!5")).equals("set x 0"), "!5");
        check(textOf(ExprCompiler.compile("x", "-(2 + 3)")).equals("set x -5"), "-(2 + 3)");

        // Unsafe operations must NOT fold
        check(textOf(ExprCompiler.compile("x", "1 / 0")).contains("op div"), "1 / 0 must not fold");
        check(textOf(ExprCompiler.compile("x", "5 % 0")).contains("op mod"), "5 % 0 must not fold");
        check(textOf(ExprCompiler.compile("x", "5 // 0")).contains("op idiv"), "5 // 0 must not fold");
        check(textOf(ExprCompiler.compile("x", "rand(10)")).contains("op rand"), "rand(10) must not fold");

        // Safe algebraic identities
        check(textOf(ExprCompiler.compile("r", "x + 0")).equals("set r x"), "x + 0 -> x");
        check(textOf(ExprCompiler.compile("r", "0 + x")).equals("set r x"), "0 + x -> x");
        check(textOf(ExprCompiler.compile("r", "x - 0")).equals("set r x"), "x - 0 -> x");
        check(textOf(ExprCompiler.compile("r", "x * 1")).equals("set r x"), "x * 1 -> x");
        check(textOf(ExprCompiler.compile("r", "1 * x")).equals("set r x"), "1 * x -> x");
        check(textOf(ExprCompiler.compile("r", "x / 1")).equals("set r x"), "x / 1 -> x");
        check(textOf(ExprCompiler.compile("r", "(a + b) * 1 + 0")).equals("op add r a b"),
            "(a + b) * 1 + 0 -> a + b");

        // Compatibility: bare single-op literal on non-@counter keeps op
        check(textOf(ExprCompiler.compile("result", "5 * 2")).equals("op mul result 5 2"),
            "non-@counter single-op 5 * 2 keeps op mul for compatibility");
    }

    // ===== 4. ConstRegistry & ConstStatement =====

    private static void testConstStatementAndRegistry(){
        // Round-trip write -> parse -> write
        String[] cases = {
            "const MAX 100",
            "const PI 3.14159",
            "const NEG -42",
            "const TAG \"hello world\"",
            "const ~ ~"
        };
        for(String line : cases){
            Seq<LStatement> parsed = LAssembler.read(line, true);
            check(parsed.size == 1 && parsed.get(0) instanceof ConstStatement,
                "failed to parse ConstStatement: " + line);
            StringBuilder out = new StringBuilder();
            parsed.get(0).write(out);
            check(out.toString().equals(line),
                "ConstStatement round-trip mismatch: expected '" + line + "', got '" + out + "'");
        }

        // Strict compileRegistry validation
        Seq<LStatement> validDecls = LAssembler.read(
            "const MAX 100\nconst LIMIT 50\nconst IDX 3\nconst TAG \"alpha\"\narray buf cell1 0 8\n", true);
        ConstRegistry reg = ConstRegistry.compileRegistry(validDecls);
        check(reg.size() == 4, "expected 4 constants, got " + reg.size());
        check(reg.get("MAX").numericValue == 100.0, "MAX numeric value");
        check(reg.get("TAG").isString && "\"alpha\"".equals(reg.get("TAG").rawValue), "TAG string value");

        // Reject __ls_ prefix, duplicates, invalid names, invalid values, function collisions
        checkThrows(() -> ConstRegistry.compileRegistry(LAssembler.read("const __ls_bad 1", true)),
            "must reject __ls_ prefix");
        checkThrows(() -> ConstRegistry.compileRegistry(LAssembler.read("const DUP 1\nconst DUP 2", true)),
            "must reject duplicate const");
        checkThrows(() -> ConstRegistry.compileRegistry(LAssembler.read("const 123bad 1", true)),
            "must reject invalid identifier");
        checkThrows(() -> ConstRegistry.compileRegistry(LAssembler.read("const X notALiteral", true)),
            "must reject non-literal value");
        checkThrows(() -> ConstRegistry.compileRegistry(LAssembler.read("const ~ 1", true)),
            "must reject empty name");
        checkThrows(() -> ConstRegistry.compileRegistry(LAssembler.read("const X ~", true)),
            "must reject empty value");
        checkThrows(() -> ConstRegistry.compileRegistry(
            LAssembler.read("const foo 1", true), Collections.singleton("foo")),
            "must reject function name conflict");

        // Lenient registry skips bad ones and keeps valid ones
        ConstRegistry lenient = ConstRegistry.lenientRegistry(
            LAssembler.read("const __ls_bad 1\nconst GOOD 7\nconst GOOD 8\nconst BAD nope\n", true));
        check(lenient.size() == 1 && lenient.get("GOOD").numericValue == 7.0,
            "lenientRegistry should keep only first valid const");

        // Substitution in ExprCompiler with enter/restore
        ConstRegistry prevC = ConstRegistry.enter(reg);
        ArrayRegistry prevA = ArrayRegistry.enter(ArrayRegistry.compileRegistry(validDecls, null));
        try{
            check(textOf(ExprCompiler.compile("x", "MAX")).equals("set x 100"), "bare numeric const");
            check(textOf(ExprCompiler.compile("x", "MAX * 2 + 1")).equals("set x 201"),
                "const folded in multi-op expr");
            check(textOf(ExprCompiler.compile("s", "TAG")).equals("set s \"alpha\""), "bare string const");
            check(textOf(ExprCompiler.compile("x", "a > MAX ? 1 : 0"))
                .equals("select x greaterThan a 100 1 0"), "const in ternary");
            check(textOf(ExprCompiler.compile("x", "buf[IDX]")).equals("read x cell1 3"),
                "const in array subscript");
            // Function call with same name as const is NOT substituted
            check(textOf(ExprCompiler.compile("x", "LIMIT(a)")).equals("funccall LIMIT \"a\" x"),
                "function call should not be substituted by const");
        }finally{
            ArrayRegistry.restore(prevA);
            ConstRegistry.restore(prevC);
        }
        // After restore, MAX is back to an ordinary variable
        check(textOf(ExprCompiler.compile("x", "MAX")).equals("set x MAX"),
            "after restore, const must no longer substitute");
    }

    // ===== 5. PrintFmtStatement =====

    private static void testPrintFmtStatementAndExpansion(){
        // Write/parse round-trip
        String[] templates = {
            "hello world",
            "hp={hp}/{max}",
            "say \"hi\" {x} ~end",
            "{{escaped}} = {a + b}",
            ""
        };
        for(String tpl : templates){
            PrintFmtStatement stmt = new PrintFmtStatement();
            stmt.template = tpl;
            StringBuilder out = new StringBuilder();
            stmt.write(out);
            Seq<LStatement> parsed = LAssembler.read(out.toString(), true);
            check(parsed.size == 1 && parsed.get(0) instanceof PrintFmtStatement,
                "failed to parse PrintFmtStatement: " + out);
            check(((PrintFmtStatement)parsed.get(0)).template.equals(tpl),
                "PrintFmtStatement round-trip mismatch for '" + tpl + "': got '"
                    + ((PrintFmtStatement)parsed.get(0)).template + "'");
        }

        // Plain literal
        check(PrintFmtStatement.expandToMlog("hello").equals(List.of("print \"hello\"")),
            "plain printfmt expansion");

        // Simple variable interpolation
        check(PrintFmtStatement.expandToMlog("hp={hp}").equals(List.of("print \"hp=\"", "print hp")),
            "simple var interpolation");

        // Expression interpolation
        check(PrintFmtStatement.expandToMlog("sum={a + b}").equals(
            List.of("print \"sum=\"", "op add __ls_pfmt_v a b", "print __ls_pfmt_v")),
            "expr interpolation");

        // Escaped braces {{ and }}
        check(PrintFmtStatement.expandToMlog("{{x}} = {x}").equals(
            List.of("print \"{x} = \"", "print x")),
            "escaped braces interpolation");

        // Const + ternary inside printfmt
        ConstRegistry reg = ConstRegistry.compileRegistry(LAssembler.read("const TAG \"ok\"", true));
        ConstRegistry prev = ConstRegistry.enter(reg);
        try{
            List<String> lines = PrintFmtStatement.expandToMlog("[{TAG}] {a > 0 ? a : 0}");
            check(lines.equals(List.of(
                "print \"[\"",
                "print \"ok\"",
                "print \"] \"",
                "select __ls_pfmt_v greaterThan a 0 a 0",
                "print __ls_pfmt_v"
            )), "const + ternary printfmt mismatch: " + lines);
        }finally{
            ConstRegistry.restore(prev);
        }

        // Error cases
        checkThrows(() -> PrintFmtStatement.expandToMlog("unclosed {x"), "unclosed '{'");
        checkThrows(() -> PrintFmtStatement.expandToMlog("unmatched }"), "unmatched '}'");
        checkThrows(() -> PrintFmtStatement.expandToMlog("empty {}"), "empty '{}'");
    }

    // ===== Helpers =====

    private static void checkImport(String line, String expectedDest, String expectedExpr){
        ExprTextImport.Plan plan = ExprTextImport.plan(line);
        check(!plan.isEmpty(), "expected compound assignment to be imported: " + line);
        Seq<LStatement> stmts = LAssembler.read(plan.text(), true);
        check(ExprTextImport.applyToStatements(stmts, plan) == 1, "sentinel not replaced for: " + line);
        check(stmts.get(0) instanceof ExprStatement card
                && expectedDest.equals(card.dest) && expectedExpr.equals(card.expr),
            "compound assignment mismatch for '" + line + "': expected (" + expectedDest + ", " + expectedExpr
                + "), got (" + (stmts.get(0) instanceof ExprStatement c ? c.dest + ", " + c.expr : stmts.get(0)) + ")");
    }


    private static void testPrintFmtLibraryAndEscaping(){
        // Library function using printfmt with parameter & local variable must mangle both.
        String lib = "funcdef logVal x void 3\nset y 1\nprintfmt \"val={x + y}\"\nblockend\n";
        SugarFunctions.LibraryIndex libIdx = SugarFunctions.buildLibrary(LAssembler.read(lib, true));
        String caller = "funccall logVal \"41\" ~\nstop\n";
        String compiled = SugarCompiler.compile(caller, SugarCompiler.FuncMode.normal, libIdx, lib);
        LExecutor exec = runMlog(compiled, 120);
        check("val=42".equals(exec.textBuffer.toString()),
            "library printfmt expected 'val=42', got '" + exec.textBuffer + "'\n" + compiled);

        // Vanilla mlog strings have no escapes: LParser.string() ends the token at the next quote
        // whatever precedes it, and LAssembler.var only turns the two characters `\n` into a
        // newline. A template backslash must therefore reach the print line as itself; doubling it
        // (the v6.3.0 behaviour) printed two backslashes and broke `C:\{dir}`.
        String bs = "set dir 7\nprintfmt \"C:\\{dir}\"\nstop\n";
        String compiledBs = SugarCompiler.compile(bs, SugarCompiler.FuncMode.normal);
        check(compiledBs.contains("print \"C:\\\"\n"),
            "printfmt backslash must be written once, got:\n" + compiledBs);
        LExecutor execBs = runMlog(compiledBs, 60);
        check("C:\\7".equals(execBs.textBuffer.toString()),
            "printfmt backslash expected 'C:\\7', got '" + execBs.textBuffer + "'\n" + compiledBs);
        // ... and a literal backslash right before the closing quote is still one string token.
        check(LAssembler.read("print \"C:\\\"\n", true).size == 1,
            "a trailing backslash in a print literal must not escape the closing quote");

        // `\n` is the one sequence the vanilla assembler translates, so a template newline still
        // becomes a real newline instead of the two characters `\n`.
        check(PrintFmtStatement.expandToMlog("a\nb").equals(List.of("print \"a\\nb\"")),
            "printfmt newline escaping drifted");

        // A literal quote cannot be represented in a vanilla string at all: emitting `\"` used to
        // cut the token short and leave the whole saved program unparseable, so the compiler has to
        // reject the card with a positioned diagnostic instead.
        checkThrows(() -> PrintFmtStatement.expandToMlog("say \"hi\" {dir}"),
            "printfmt literal quote must not expand into an unparseable print line");
        try{
            // `~q` is how the sugar source carries a quote inside the template (see escapeQuoted).
            SugarCompiler.compile("set dir 7\nprintfmt \"say ~qhi~q {dir}\"\nstop\n", SugarCompiler.FuncMode.normal);
            throw new RuntimeException("ExprEnhancementSelfTest failed: printfmt quote literal must not compile");
        }catch(IllegalArgumentException expected){
            check(String.valueOf(expected.getMessage()).contains("cannot contain"),
                "printfmt quote literal must be reported as a template error, got: " + expected.getMessage());
        }
        // ... and the editor marks that card red before compile, like the other field-level checks.
        Seq<LStatement> quoted = LAssembler.read("set dir 7\nprintfmt \"say ~qhi~q {dir}\"\nstop\n", true);
        boolean[] invalid = SugarCompiler.invalidStatements(quoted);
        check(invalid[1], "printfmt with a literal quote must be marked invalid in the editor");
        Seq<LStatement> plain = LAssembler.read("set dir 7\nprintfmt \"C:\\{dir}\"\nstop\n", true);
        check(!SugarCompiler.invalidStatements(plain)[1],
            "printfmt with a backslash literal must stay valid in the editor");
    }

    private static LExecutor runMlog(String code, int maxSteps){
        LExecutor exec = new LExecutor();
        exec.load(LAssembler.assemble(code, true));
        for(int i = 0; i < maxSteps; i++){
            exec.runOnce();
        }
        return exec;
    }

    private static void checkNum(LExecutor exec, String varName, double expected){
        double actual = exec.optionalVar(varName).numval;
        check(Math.abs(actual - expected) < 1e-6,
            "var '" + varName + "' expected " + expected + ", got " + actual);
    }

    private static String textOf(List<ExprCompiler.Line> ops){
        StringBuilder out = new StringBuilder();
        for(int i = 0; i < ops.size(); i++){
            if(i > 0) out.append('\n');
            out.append(ops.get(i).toText());
        }
        return out.toString();
    }

    private static void check(boolean condition, String message){
        if(!condition) throw new RuntimeException("ExprEnhancementSelfTest failed: " + message);
    }

    private static void checkThrows(Runnable body, String message){
        try{
            body.run();
        }catch(Throwable ignored){
            return;
        }
        throw new RuntimeException("ExprEnhancementSelfTest failed (no throw): " + message);
    }
}

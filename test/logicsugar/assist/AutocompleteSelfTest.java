package logicsugar.assist;

import logicsugar.assist.autocomplete.CaretContext;
import logicsugar.assist.autocomplete.CompletionEngine;
import logicsugar.assist.autocomplete.CompletionItem;
import logicsugar.assist.autocomplete.ProgramSymbolIndex;
import logicsugar.assist.data.DataModules;
import logicsugar.assist.data.RecordModule;
import logicsugar.assist.expr.ExprIntrinsics;
import logicsugar.assist.expr.UnitIntrinsics;
import mindustry.logic.LStatement;
import mindustry.logic.LStatements.OperationStatement;
import mindustry.logic.LStatements.SetStatement;
import mindustry.logic.SugarStatements;
import mindustry.logic.SugarStatements.BlockEndStatement;
import mindustry.logic.SugarStatements.ForBeginStatement;
import mindustry.logic.SugarStatements.FuncDefStatement;

import java.util.Arrays;
import java.util.List;

/**
 * Headless self-test for {@link CaretContext}, {@link ProgramSymbolIndex}, and {@link CompletionEngine}.
 */
public final class AutocompleteSelfTest{
    public static void main(String[] args){
        ExprIntrinsics.register(new UnitIntrinsics());
        DataModules.register(new RecordModule());

        testCaretContext();
        testUnitMemberAndPostfix();
        testRecordAndScopedVars();
        testNonExprFieldVars();
        testHyphenatedBlockFieldVars();
        System.out.println("AutocompleteSelfTest passed.");
    }

    private static void testCaretContext(){
        CaretContext member = CaretContext.analyze("unit.he", 7, true);
        check(member.mode == CaretContext.Mode.MEMBER, "expected MEMBER mode");
        check("unit".equals(member.receiver), "receiver mismatch: " + member.receiver);
        check("he".equals(member.prefix), "prefix mismatch: " + member.prefix);
        check(!member.explicitAt, "explicitAt should be false");

        CaretContext atMember = CaretContext.analyze("unit.@he", 8, true);
        check(atMember.mode == CaretContext.Mode.MEMBER && atMember.explicitAt && "he".equals(atMember.prefix),
            "expected explicit-@ MEMBER mode");

        CaretContext inString = CaretContext.analyze("print \"unit.he", 14, true);
        check(inString.mode == CaretContext.Mode.NONE, "should not trigger inside string");

        CaretContext numeric = CaretContext.analyze("123", 3, false);
        check(numeric.mode == CaretContext.Mode.NONE, "should not trigger on pure number");
    }

    private static void testUnitMemberAndPostfix(){
        ProgramSymbolIndex idx = new ProgramSymbolIndex();
        CaretContext dot = CaretContext.analyze("unit.", 5, true);
        List<CompletionItem> items = CompletionEngine.complete(dot, idx, 0, false, true);
        check(hasLabel(items, "family()"), "missing unit postfix family()");
        check(hasLabel(items, "tier()"), "missing unit postfix tier()");
        check(hasLabel(items, "planet()"), "missing unit postfix planet()");

        CompletionItem fam = findLabel(items, "family()");
        CompletionItem.ApplyResult applied = fam.apply("x + unit.", 9);
        // Apply on matching text "unit."
        CompletionItem.ApplyResult direct = fam.apply("unit.", 5);
        check("unit_family(unit)".equals(direct.text), "postfix apply mismatch: " + direct.text);

        CaretContext health = CaretContext.analyze("unit.@hea", 9, true);
        List<CompletionItem> hItems = CompletionEngine.complete(health, idx, 0, false, true);
        check(hasLabel(hItems, "@health"), "missing @health sensor completion");
    }

    private static void testRecordAndScopedVars(){
        RecordModule.RecordStatement rec = new RecordModule.RecordStatement();
        rec.name = "pos";
        rec.fields.set(0, "x");
        rec.fields.set(1, "y");

        FuncDefStatement fn = new FuncDefStatement();
        fn.name = "move";
        fn.params = "targetX, targetY";

        ForBeginStatement loop = new ForBeginStatement();
        loop.variable = "idx";

        SetStatement set = new SetStatement();
        set.to = "speed";

        BlockEndStatement end = new BlockEndStatement();

        List<LStatement> program = Arrays.asList(rec, fn, loop, set, end);
        ProgramSymbolIndex idx = new ProgramSymbolIndex();
        idx.rebuild(program, null);

        CaretContext recCtx = CaretContext.analyze("pos.", 4, true);
        List<CompletionItem> recItems = CompletionEngine.complete(recCtx, idx, 3, false, true);
        check(hasLabel(recItems, "x") && hasLabel(recItems, "y"), "missing record fields");
        check(!hasLabel(recItems, "health"), "record receiver should not pollute with sensors");

        CaretContext paramCtx = CaretContext.analyze("tar", 3, true);
        List<CompletionItem> inside = CompletionEngine.complete(paramCtx, idx, 3, false, true);
        check(!inside.isEmpty() && "targetX".equals(inside.get(0).label) && inside.get(0).kind == CompletionItem.Kind.PARAM,
            "scoped function param should rank first");
    }

    private static void testNonExprFieldVars(){
        SetStatement s1 = new SetStatement();
        s1.to = "counterVar";
        OperationStatement op = new OperationStatement();
        op.dest = "counterMax";

        ProgramSymbolIndex idx = new ProgramSymbolIndex();
        idx.rebuild(Arrays.asList(s1, op), null);

        CaretContext ctx = CaretContext.analyze("cou", 3, false);
        List<CompletionItem> items = CompletionEngine.complete(ctx, idx, 1, false, false);
        check(hasLabel(items, "counterVar") && hasLabel(items, "counterMax"),
            "ordinary TextField should suggest registered variables");
        check(!hasLabel(items, "sqrt()"), "ordinary TextField should not suggest Expr math funcs");
    }

    private static void testHyphenatedBlockFieldVars(){
        SetStatement s1 = new SetStatement();
        s1.to = "my-var";
        OperationStatement op = new OperationStatement();
        op.dest = "unit-hp-max";
        SetStatement bad = new SetStatement();
        bad.to = "-123";

        ProgramSymbolIndex idx = new ProgramSymbolIndex();
        idx.rebuild(Arrays.asList(s1, op, bad), null);
        check(idx.variables.contains("my-var"), "ProgramSymbolIndex should index hyphenated var my-var");
        check(idx.variables.contains("unit-hp-max"), "ProgramSymbolIndex should index multi-hyphen var unit-hp-max");
        check(!idx.variables.contains("-123"), "ProgramSymbolIndex must reject negative number -123");

        CaretContext afterHyphen = CaretContext.analyze("my-", 3, false);
        check(afterHyphen.mode == CaretContext.Mode.SYMBOL && "my-".equals(afterHyphen.prefix) && afterHyphen.replaceStart == 0,
            "non-Expr CaretContext should keep trailing hyphen: " + afterHyphen.prefix);
        List<CompletionItem> items1 = CompletionEngine.complete(afterHyphen, idx, 1, false, false);
        CompletionItem mv1 = findLabel(items1, "my-var");
        check(mv1 != null && "my-var".equals(mv1.apply("my-", 3).text),
            "accepting my-var after 'my-' should not duplicate prefix");

        CaretContext mid = CaretContext.analyze("unit-hp-m", 9, false);
        check(mid.mode == CaretContext.Mode.SYMBOL && "unit-hp-m".equals(mid.prefix) && mid.replaceStart == 0,
            "non-Expr CaretContext should keep multi-hyphen prefix");
        List<CompletionItem> items2 = CompletionEngine.complete(mid, idx, 1, false, false);
        CompletionItem uhm = findLabel(items2, "unit-hp-max");
        check(uhm != null && "unit-hp-max".equals(uhm.apply("unit-hp-m", 9).text),
            "accepting unit-hp-max should produce exact name");

        CaretContext neg = CaretContext.analyze("-123", 4, false);
        check(neg.mode == CaretContext.Mode.NONE, "negative number should not trigger autocomplete");

        CaretContext exprSub = CaretContext.analyze("a-b", 3, true);
        check(exprSub.mode == CaretContext.Mode.SYMBOL && "b".equals(exprSub.prefix) && exprSub.replaceStart == 2,
            "Expr mode must keep a-b as subtraction");
    }

    private static boolean hasLabel(List<CompletionItem> items, String label){
        return findLabel(items, label) != null;
    }

    private static CompletionItem findLabel(List<CompletionItem> items, String label){
        for(CompletionItem item : items){
            if(label.equals(item.label)) return item;
        }
        return null;
    }

    private static void check(boolean cond, String msg){
        if(!cond) throw new AssertionError(msg);
    }
}

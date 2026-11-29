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

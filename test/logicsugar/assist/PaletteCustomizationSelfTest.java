package logicsugar.assist;

import logicsugar.LogicSugarMod;
import mindustry.logic.LStatement;
import mindustry.logic.LStatements.SetStatement;
import mindustry.gen.LogicIO;
import mindustry.logic.SugarStatements;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Headless self-test for {@link PaletteCustomization}:
 * reordering, removing/hiding, restoring, cross-category adding, forward compatibility
 * with newly introduced default statements, and serialization round-trip.
 */
public final class PaletteCustomizationSelfTest{
    public static void main(String[] args){
        testStatementKeyUniqueness();
        testReorderAddRemoveAndReset();
        testForwardCompatibilityWithNewDefaults();
        testSerializationRoundTrip();
        System.out.println("PaletteCustomizationSelfTest passed.");
    }

    private static void testStatementKeyUniqueness(){
        LogicSugarMod.registerStatements();
        Set<String> seen = new LinkedHashSet<>();
        int count = 0;
        for(arc.func.Prov<LStatement> prov : LogicIO.allStatements){
            LStatement ex = prov.get();
            if(ex == null || ex.hidden()) continue;
            String key = PaletteCustomization.statementKey(ex);
            check(!key.isEmpty(), "statementKey must not be empty for " + ex.getClass().getName());
            check(seen.add(key), "duplicate statementKey detected: " + key);
            count++;
        }
        check(count >= 50, "expected at least 50 visible palette statements, got " + count);
    }

    private static void testReorderAddRemoveAndReset(){
        PaletteCustomization.resetAll();
        String cat = "advancedControl";
        List<String> defaults = Arrays.asList("for", "if", "elif", "else", "break");
        Set<String> valid = new LinkedHashSet<>(Arrays.asList("for", "if", "elif", "else", "break", "set", "op"));

        // Default order untouched
        check(defaults.equals(PaletteCustomization.resolveKeys(cat, defaults, valid)),
            "default order mismatch");

        // Move "else" up twice: [for, if, elif, else, break] -> [for, else, if, elif, break]
        check(PaletteCustomization.moveUp(cat, defaults, valid, 3), "moveUp 3 should succeed");
        check(PaletteCustomization.moveUp(cat, defaults, valid, 2), "moveUp 2 should succeed");
        check(Arrays.asList("for", "else", "if", "elif", "break")
            .equals(PaletteCustomization.resolveKeys(cat, defaults, valid)), "reordered list mismatch");

        // Boundary moves return false
        check(!PaletteCustomization.moveUp(cat, defaults, valid, 0), "moveUp at 0 must fail");
        check(!PaletteCustomization.moveDown(cat, defaults, valid, 4), "moveDown at end must fail");

        // Move down
        check(PaletteCustomization.moveDown(cat, defaults, valid, 0), "moveDown 0 should succeed");
        check(Arrays.asList("else", "for", "if", "elif", "break")
            .equals(PaletteCustomization.resolveKeys(cat, defaults, valid)), "moveDown mismatch");

        // Direct drag-and-drop moveTo: move "break" (4) -> 1, then back 1 -> 4
        check(PaletteCustomization.moveTo(cat, defaults, valid, 4, 1), "moveTo 4->1 should succeed");
        check(Arrays.asList("else", "break", "for", "if", "elif")
            .equals(PaletteCustomization.resolveKeys(cat, defaults, valid)), "moveTo 4->1 mismatch");
        check(!PaletteCustomization.moveTo(cat, defaults, valid, 2, 2), "moveTo same index must return false");
        check(PaletteCustomization.moveTo(cat, defaults, valid, 1, 4), "moveTo 1->4 should succeed");
        check(Arrays.asList("else", "for", "if", "elif", "break")
            .equals(PaletteCustomization.resolveKeys(cat, defaults, valid)), "moveTo 1->4 restore mismatch");

        // Remove a default statement ("elif")
        check(PaletteCustomization.remove(cat, defaults, valid, "elif"), "remove elif should succeed");
        check(Arrays.asList("else", "for", "if", "break")
            .equals(PaletteCustomization.resolveKeys(cat, defaults, valid)), "after remove mismatch");
        check(Arrays.asList("elif").equals(PaletteCustomization.hiddenDefaultKeys(cat, defaults)),
            "hiddenDefaultKeys should contain elif");

        // Add a statement from another category ("set")
        check(PaletteCustomization.add(cat, defaults, valid, "set"), "cross-category add should succeed");
        check(Arrays.asList("else", "for", "if", "break", "set")
            .equals(PaletteCustomization.resolveKeys(cat, defaults, valid)), "after cross-category add mismatch");

        // Removing the cross-category statement must NOT put it in hiddenDefaultKeys
        check(PaletteCustomization.remove(cat, defaults, valid, "set"), "remove cross-category item should succeed");
        check(Arrays.asList("elif").equals(PaletteCustomization.hiddenDefaultKeys(cat, defaults)),
            "cross-category removal should not pollute hiddenDefaultKeys");

        // Restore hidden default statement ("elif")
        check(PaletteCustomization.add(cat, defaults, valid, "elif"), "restore elif should succeed");
        check(PaletteCustomization.hiddenDefaultKeys(cat, defaults).isEmpty(), "hiddenDefaultKeys should now be empty");
        check(Arrays.asList("else", "for", "if", "break", "elif")
            .equals(PaletteCustomization.resolveKeys(cat, defaults, valid)), "restored item should append cleanly");

        // Reset category
        PaletteCustomization.resetCategory(cat);
        check(!PaletteCustomization.isCategoryCustomized(cat), "category should no longer be customized");
        check(defaults.equals(PaletteCustomization.resolveKeys(cat, defaults, valid)), "resetCategory must restore default order");
    }

    private static void testForwardCompatibilityWithNewDefaults(){
        PaletteCustomization.resetAll();
        String cat = "advancedControl";
        List<String> oldDefaults = Arrays.asList("for", "if", "else");
        Set<String> oldValid = new LinkedHashSet<>(oldDefaults);
        PaletteCustomization.moveUp(cat, oldDefaults, oldValid, 2); // [for, else, if]

        // Simulate mod update adding "while" to defaults
        List<String> newDefaults = Arrays.asList("for", "if", "else", "while");
        Set<String> newValid = new LinkedHashSet<>(newDefaults);
        check(Arrays.asList("for", "else", "if", "while")
            .equals(PaletteCustomization.resolveKeys(cat, newDefaults, newValid)),
            "newly added default statements must appear automatically after user-ordered ones");
    }

    private static void testSerializationRoundTrip(){
        Map<String, PaletteCustomization.CategoryConfig> src = new LinkedHashMap<>();
        PaletteCustomization.CategoryConfig c1 = new PaletteCustomization.CategoryConfig();
        c1.order.addAll(Arrays.asList("a#1", "b,2", "c|3"));
        c1.hidden.add("d%4");
        src.put("advanced|cat", c1);

        String serialized = PaletteCustomization.serialize(src);
        Map<String, PaletteCustomization.CategoryConfig> dst = new LinkedHashMap<>();
        PaletteCustomization.deserializeInto(serialized, dst);

        check(dst.containsKey("advanced|cat"), "escaped category key must round-trip");
        PaletteCustomization.CategoryConfig r1 = dst.get("advanced|cat");
        check(c1.order.equals(r1.order), "escaped order list must round-trip: " + r1.order);
        check(c1.hidden.equals(r1.hidden), "escaped hidden set must round-trip: " + r1.hidden);
    }

    private static void check(boolean cond, String msg){
        if(!cond) throw new AssertionError(msg);
    }
}

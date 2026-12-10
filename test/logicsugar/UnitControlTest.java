package logicsugar;

import arc.struct.Seq;
import mindustry.Vars;
import mindustry.logic.GlobalVars;
import mindustry.logic.LAssembler;
import mindustry.logic.LStatement;
import mindustry.logic.LStatements.InvalidStatement;
import mindustry.logic.SugarCompiler;

/** Flag-claim unit cards: @time yield, 3-mode @controlled, @counter jump table, carrier restore. */
public class UnitControlTest{
    public static void main(String[] args){
        Vars.logicVars = new GlobalVars();
        LogicSugarMod.registerStatements();
        oneUnitClaimsThenConfirms();
        nextSkipsOwnedFlag();
        releaseClearsOwnFlagOnly();
        loopLowersBodyAndContinue();
        threeModesCompileAndRoundTrip();
        productIsVanilla();
        carrierRoundTrip();
        flagLayoutConsecutiveGetDedup();
        System.out.println("LogicSugar unit control self-test passed.");
    }

    private static void oneUnitClaimsThenConfirms(){
        String code = executable("unitbind @poly unit\nprint unit\n");
        check(code.contains("op floor __ls_ub_x @thisx 0\nop mul __ls_ub_uid __ls_ub_x 1000\n"),
            "uid must floor @thisx * 1000: " + code);
        check(code.contains("op floor __ls_ub_y @thisy 0\nop add __ls_ub_uid __ls_ub_uid __ls_ub_y\nop add __ls_ub_uid __ls_ub_uid 1\n"),
            "uid must floor @thisy + 1: " + code);
        check(code.contains("ubind @poly\n"), "missing ubind");
        check(code.contains("sensor __ls_ub_c_0 @unit @controlled\njump __ls_ub_loop_0 greaterThan __ls_ub_c_0 1\n"),
            "normal mode must allow swarm (controlled <= 1) and skip player/formation (> 1)");
        int claim = code.indexOf("ucontrol flag __ls_ub_uid 0 0 0 0\n");
        check(claim >= 0, "missing flag claim");
        String after = code.substring(claim);
        check(after.contains("set __ls_ub_t_0 @time\n__ls_ub_y1_0_0:\njump __ls_ub_y1_0_0 equal @time __ls_ub_t_0\n"),
            "claim must yield in-place via @time instead of end: " + after.substring(0, Math.min(after.length(), 220)));
        check(!after.contains("\nend\n"), "claim must never reset @counter via end");
        check(after.contains("sensor __ls_ub_f_0 @unit @flag\njump __ls_ub_loop_0 notEqual __ls_ub_f_0 __ls_ub_uid\n"),
            "confirm must reject a flag that is no longer ours");
        check(code.contains("jump __ls_ub_take_0 strictEqual __ls_ub_f_0 __ls_ub_uid\n"),
            "must rebind a unit already wearing our flag via strictEqual");
        check(code.contains("set unit @unit\n"), "must assign the variable");
        check(code.contains("set unit null\n"), "must clear the variable when no unit is claimed");
    }

    private static void nextSkipsOwnedFlag(){
        String code = executable("unitnext @flare scout\n");
        check(code.contains("ubind @flare\n"), "next must scan the requested type");
        check(code.contains("jump __ls_ub_scan_0 equal __ls_ub_h_0 null\n"),
            "next must confirm the remembered unit on the next entry");
        check(count(code, "strictEqual __ls_ub_f_0 __ls_ub_uid\n") == 2,
            "next must confirm remembered unit and skip owned units during scan");
        check(code.contains("sensor __ls_ub_f_0 @unit @flag\njump __ls_ub_loop_0 notEqual __ls_ub_f_0 0\n"),
            "next must skip non-zero flags during the scan");
        check(code.contains("set scout @unit\nset __ls_ub_h_0 null\n"),
            "next must assign its variable and clear the one-shot confirmation");
        check(code.contains("set scout null\nset __ls_ub_h_0 null\n"),
            "next must clear both the variable and the confirmation on failure");
    }

    private static void releaseClearsOwnFlagOnly(){
        String code = executable("unitfree unit\n");
        check(code.contains("ubind unit\n"), "release must bind the named unit");
        check(code.contains("jump __ls_ub_free_0 notEqual __ls_ub_f_0 __ls_ub_uid\n"), "release must ignore a foreign flag");
        check(code.contains("ucontrol flag 0 0 0 0 0\n"), "release must clear the flag");
        check(code.contains("ucontrol unbind 0 0 0 0 0\n"), "release must drop logic control");
        check(code.contains("set unit null\n"), "release must clear the variable");
    }

    private static void loopLowersBodyAndContinue(){
        // Small constant count -> @counter jump table
        String code = executable("unitfor 3 @poly unit 999\nprint unit\ncontinue\nblockend\nprint done\n");
        check(code.contains("print unit\n"), "loop body must be lowered");
        check(code.contains("op mul __ls_ub_o_0 __ls_ub_i_0 2\nop add @counter @counter __ls_ub_o_0\n"),
            "small constant unitfor must use @counter dispatch table: " + code);
        check(code.contains("ubind __ls_ub_u_0_2\n"), "jump table must bind all 3 slots");
        check(code.contains("jump __ls_ub_step_0 always x false\n"), "continue must jump to the loop step");
        check(code.contains("op add __ls_ub_i_0 __ls_ub_i_0 1\njump __ls_ub_disp_0 lessThan __ls_ub_i_0 3\n"),
            "jump table must advance slot index and loop back");

        // Dynamic count -> 2-phase scan
        String dyn = executable("unitfor n @mega unit 999\nprint unit\ncontinue\nblockend\nprint done\n");
        check(dyn.contains("op add __ls_ub_n_0 __ls_ub_n_0 1\n"), "dynamic unitfor uses 2-phase scan");
        check(dyn.contains("jump __ls_ub_step_0 always x false\n"), "continue works in 2-phase scan");

        String broken = executable("unitfor n @mega unit 999\nbreak\nblockend\nprint done\n");
        check(broken.contains("jump __ls_stmt_3 always x false\n"), "break must leave the unit loop: " + broken);
    }

    private static void threeModesCompileAndRoundTrip(){
        String strictCode = executable("unitbind @poly unit strict\n");
        check(strictCode.contains("jump __ls_ub_loop_0 notEqual __ls_ub_c_0 0\n"),
            "strict mode must require @controlled == 0: " + strictCode);

        String forceCode = executable("unitbind @poly unit force\n");
        check(!forceCode.contains("jump __ls_ub_loop_0 notEqual __ls_ub_f_0 0\n"),
            "force mode must steal regardless of foreign flag: " + forceCode);
        check(forceCode.contains("jump __ls_ub_loop_0 greaterThan __ls_ub_c_0 1\n"),
            "force mode must still skip player/formation: " + forceCode);

        String src = "unitbind @poly u1 strict\nunitnext @flare u2 force\nunitfor 2 @mega u3 999 strict\nprint u3\nblockend\n";
        String compiled = SugarCompiler.compile(src, SugarCompiler.FuncMode.normal);
        String restored = SugarCompiler.restore(compiled);
        check(restored.contains("unitbind @poly u1 strict"), restored);
        check(restored.contains("unitnext @flare u2 force"), restored);
        check(restored.contains("unitfor 2 @mega u3") && restored.contains("strict"), restored);
        check(SugarCompiler.verifyRestore(compiled, restored), "verifyRestore failed for 3-mode round trip");
    }

    private static void productIsVanilla(){
        String code = executable("unitbind @poly unit\nunitnext @poly other\nunitfor 2 @poly unit 999\nprint unit\nblockend\nunitfree unit\n");
        for(String line : code.split("\n")){
            if(line.isEmpty() || line.endsWith(":") || line.startsWith("#")) continue;
            String op = line.split(" ")[0];
            check(op.equals("op") || op.equals("set") || op.equals("ubind") || op.equals("sensor")
                || op.equals("ucontrol") || op.equals("jump") || op.equals("end") || op.equals("print"),
                "non-vanilla instruction: " + line);
        }
        Seq<LStatement> read = LAssembler.read(code, true);
        for(LStatement statement : read){
            check(!(statement instanceof InvalidStatement), "vanilla assembler rejected: " + statement);
        }
    }

    private static void carrierRoundTrip(){
        String source = "unitbind @poly unit\nunitfor 2 @poly unit 999\nprint unit\nblockend\nunitnext @mega extra\nunitfree unit\n";
        String compiled = SugarCompiler.compile(source, SugarCompiler.FuncMode.normal);
        check(SugarCompiler.isSugarProgram(compiled), "missing carrier");
        String restored = SugarCompiler.restore(compiled);
        check(restored.contains("unitbind @poly unit"), restored);
        check(restored.contains("unitfor 2 @poly unit"), restored);
        check(restored.contains("unitnext @mega extra"), restored);
        check(restored.contains("unitfree unit"), restored);
        check(SugarCompiler.verifyRestore(compiled, restored), "verifyRestore rejected the unit-control carrier");
    }


    private static void flagLayoutConsecutiveGetDedup(){
        // Back-to-back get on the same unit should share a single `sensor __ls_fl_f @unit @flag`.
        String consecutive = "flaglayout wf \"owner:16, slot:6, state:4\"\n"
            + "datacall get a \"wf, @unit, ~qslot~q\"\n"
            + "datacall get b \"wf, @unit, ~qowner~q\"\n";
        String exec = executable(consecutive);
        check(count(exec, "sensor __ls_fl_f @unit @flag") == 1,
            "consecutive flaglayout.get on @unit should emit only 1 sensor @flag:\n" + exec);

        // Intervening set mutates @flag -> must NOT elide the subsequent sensor.
        String withSet = "flaglayout wf \"owner:16, slot:6, state:4\"\n"
            + "datacall get a \"wf, @unit, ~qslot~q\"\n"
            + "datacall set ~ \"wf, @unit, ~qstate~q, 2\"\n"
            + "datacall get b \"wf, @unit, ~qowner~q\"\n";
        String execSet = executable(withSet);
        check(count(execSet, "sensor __ls_fl_f @unit @flag") == 3,
            "flaglayout.get -> set -> get must keep fresh sensor @flag:\n" + execSet);

        // Intervening ubind changes @unit -> must NOT elide the subsequent sensor.
        String withUbind = "flaglayout wf \"owner:16, slot:6, state:4\"\n"
            + "datacall get a \"wf, @unit, ~qslot~q\"\n"
            + "ubind @mega\n"
            + "datacall get b \"wf, @unit, ~qowner~q\"\n";
        String execUbind = executable(withUbind);
        check(count(execUbind, "sensor __ls_fl_f @unit @flag") == 2,
            "ubind between flaglayout.get calls must invalidate cached @flag:\n" + execUbind);

        // Overwriting the unit variable itself must invalidate cached @flag.
        String overwriteUnit = "flaglayout wf \"owner:16, slot:6, state:4\"\n"
            + "datacall get u \"wf, u, ~qslot~q\"\n"
            + "datacall get b \"wf, u, ~qowner~q\"\n";
        String execOv = executable(overwriteUnit);
        check(count(execOv, "sensor __ls_fl_f u @flag") == 2,
            "writing to unit variable u must invalidate cached @flag:\n" + execOv);
    }

    private static String executable(String sugar){
        String compiled = SugarCompiler.compile(sugar, SugarCompiler.FuncMode.normal);
        int at = compiled.indexOf("set __ls_sugar ");
        check(at >= 0, "no carrier in " + compiled);
        return compiled.substring(0, at);
    }

    private static int count(String text, String needle){
        int total = 0;
        for(int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + needle.length())) total++;
        return total;
    }

    private static void check(boolean condition, String message){
        if(!condition) throw new AssertionError(message);
    }
}

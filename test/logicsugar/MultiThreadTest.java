package logicsugar;

import arc.struct.Seq;
import mindustry.Vars;
import mindustry.logic.GlobalVars;
import mindustry.logic.LAssembler;
import mindustry.logic.LStatement;
import mindustry.logic.SugarCompiler;
import mindustry.logic.SugarFunctions;
import mindustry.logic.SugarMultiThread;
import mindustry.logic.SugarMultiThread.CompileBundle;

/**
 * Self-tests for multi-processor concurrency (Stages 1-3) and automatic
 * data-structure parallel acceleration (Ciura parallel in-place Shell sort and bulk ops).
 */
public class MultiThreadTest{
    public static void main(String[] args){
        if(Vars.logicVars == null) Vars.logicVars = new GlobalVars();
        LogicSugarMod.registerStatements();

        wireFormatRoundTrip();
        stage1ResidentWorkerAndShared();
        stage2ParallelForAndSafetyGate();
        stage3OffloadAsyncAwait();
        autoParallelCiuraShellSortAndThreshold();
        autoParallelBulkOps();
        carrierRestoreRoundTrip();
        funcDefCallingParallelSortAssemblesCleanly();
        reviewRegressionFixes();

        System.out.println("MultiThreadTest: all assertions passed.");
    }

    private static void wireFormatRoundTrip(){
        String src = String.join("\n",
            "workers pool \"processor1 + processor2\" ~",
            "shared score ~ ~",
            "shared flag cell1 3",
            "workerbegin processor3 4",
            "blockend",
            "workerbeginc processor4 6",
            "blockend",
            "pforbegin i 0 64 pool 8",
            "blockend",
            "pforbeginc j 0 32 pool 10",
            "blockend",
            "offloaddef heavy \"a, b\" value processor1 12",
            "blockend",
            "offloaddefc light \"x\" void processor2 14",
            "blockend",
            "asynccall heavy \"1, 2\"",
            "await heavy ans"
        );
        Seq<LStatement> parsed = LAssembler.read(src, false);
        assertEq(17, parsed.size, "parsed statement count");
        StringBuilder out = new StringBuilder();
        for(int i = 0; i < parsed.size; i++){
            if(i > 0) out.append('\n');
            parsed.get(i).write(out);
        }
        assertEq(src, out.toString(), "wire format round-trip");
    }

    private static void stage1ResidentWorkerAndShared(){
        String src = String.join("\n",
            "shared counter ~ ~",
            "shared memFlag cell1 3",
            "set counter 0",
            "set memFlag 1",
            "workerbegin processor1 7",
            "op add counter counter 1",
            "set x counter",
            "blockend",
            "set y counter"
        );
        CompileBundle bundle = compile(src);
        assertTrue(bundle.hasWorkers(), "worker code should be emitted");
        assertTrue(bundle.workerCodes.containsKey("processor1"), "processor1 should exist");
        assertTrue(bundle.masterCode.contains("write @this processor1 \"__ls_master\""),
            "master should inject __ls_master for direct shared vars");
        assertTrue(bundle.masterCode.contains("write 1 cell1 3"),
            "master should rewrite memory-backed shared writes");
        String w = bundle.workerCodes.get("processor1");
        assertTrue(w.startsWith(SugarMultiThread.WORKER_HEADER_PREFIX), "worker header present");
        assertTrue(w.contains("read counter __ls_master \"counter\""), "worker reads shared var from master");
        assertTrue(w.contains("write __ls_sh_tmp __ls_master \"counter\""), "worker writes shared var to master");
    }

    private static void stage2ParallelForAndSafetyGate(){
        String src = String.join("\n",
            "workers pool \"processor1 + processor2\" ~",
            "array buf bank1 0 128",
            "set _scale 5",
            "pforbegin i 0 128 pool 5",
            "op mul v i _scale",
            "write v bank1 i",
            "blockend"
        );
        CompileBundle bundle = compile(src);
        assertTrue(bundle.workerCodes.containsKey("processor1"), "pfor worker1 emitted");
        assertTrue(bundle.workerCodes.containsKey("processor2"), "pfor worker2 emitted");
        assertTrue(bundle.masterCode.contains("write _scale processor1 \"_scale\""), "underscore outer var captured");
        assertTrue(bundle.masterCode.contains("write 1 processor1 \"@counter\""), "master wakes processor1 at PC 1");
        assertTrue(bundle.workerCodes.get("processor1").contains("stop\n"), "worker kernel starts with stop");

        String badUnit = String.join("\n",
            "workers pool \"processor1\" ~",
            "pforbegin i 0 64 pool 3",
            "unitbind @flare u",
            "blockend"
        );
        assertThrows(() -> compile(badUnit), "pfor with unitbind should throw");

        String badDraw = String.join("\n",
            "workers pool \"processor1\" ~",
            "pforbegin i 0 64 pool 3",
            "draw clear 0 0 0 0 0 0",
            "blockend"
        );
        assertThrows(() -> compile(badDraw), "pfor with unmatched draw should throw");
    }

    private static void stage3OffloadAsyncAwait(){
        String src = String.join("\n",
            "offloaddef calc \"a, b\" value processor1 2",
            "return \"a + b\"",
            "blockend",
            "asynccall calc \"10 + 1, 20\"",
            "set other 99",
            "await calc out"
        );
        CompileBundle bundle = compile(src);
        assertTrue(bundle.workerCodes.containsKey("processor1"), "offload worker emitted");
        assertTrue(bundle.masterCode.contains("write 20 processor1 \"b\""), "arg b passed");
        assertTrue(bundle.masterCode.contains("write 1 processor1 \"@counter\""), "async wakeup emitted");
        assertTrue(bundle.masterCode.contains("read out processor1 \"__ls_ret\""), "await reads return value");
        String w = bundle.workerCodes.get("processor1");
        assertTrue(w.contains("set __ls_ret __ls_func_calc_result"), "worker copies result into __ls_ret");
    }

    private static void autoParallelCiuraShellSortAndThreshold(){
        String large = String.join("\n",
            "workers pool \"processor1 + processor2 + processor3\" ~",
            "array buf bank1 0 64",
            "datacall array_sort ~ \"buf\""
        );
        CompileBundle bundle = compile(large);
        assertTrue(bundle.masterCode.contains("__ls_builtin_par_arrsort"), "large array_sort uses parallel builtin");
        assertTrue(!bundle.masterCode.contains("__ls_func___ls_builtin_arrsort_entry:"),
            "unused single-core sort builtin should be pruned");
        assertTrue(bundle.masterCode.contains("set __ls_ps_gap 57"), "Ciura gap sequence present");
        assertTrue(bundle.workerCodes.size() == 3, "all 3 workers receive Shell sort firmware");
        assertTrue(bundle.workerCodes.get("processor1").contains("__ls_sh_rloop:"), "worker has Shell pass kernel");

        String small = String.join("\n",
            "workers pool \"processor1 + processor2\" ~",
            "array buf cell1 0 8",
            "datacall array_sort ~ \"buf\""
        );
        CompileBundle smallBundle = compile(small);
        assertTrue(!smallBundle.masterCode.contains("__ls_builtin_par_arrsort"), "small array stays single-core");
        assertTrue(!smallBundle.hasWorkers(), "no workers emitted for small array below threshold");
    }

    private static void autoParallelBulkOps(){
        String src = String.join("\n",
            "workers pool \"processor1 + processor2\" ~",
            "array buf bank1 0 128",
            "datacall array_sum total \"buf\"",
            "datacall array_find idx \"buf, 42\"",
            "datacall array_reverse ~ \"buf\""
        );
        CompileBundle bundle = compile(src);
        assertTrue(bundle.masterCode.contains("__ls_builtin_par_arrsum"), "parallel sum used");
        assertTrue(bundle.masterCode.contains("__ls_builtin_par_arrfind"), "parallel find used");
        assertTrue(bundle.masterCode.contains("__ls_builtin_par_arrrev"), "parallel reverse used");
        String w = bundle.workerCodes.get("processor1");
        assertTrue(w.contains("__ls_sum_loop:"), "worker has sum kernel");
        assertTrue(w.contains("__ls_fnd_loop:"), "worker has find kernel");
        assertTrue(w.contains("__ls_rev_loop:"), "worker has reverse kernel");
    }

    private static void carrierRestoreRoundTrip(){
        String src = String.join("\n",
            "workers pool \"processor1 + processor2\" ~",
            "array buf bank1 0 64",
            "datacall array_sort ~ \"buf\""
        );
        String compiled = SugarCompiler.compile(src);
        String restored = SugarCompiler.restore(compiled);
        assertTrue(restored != null && restored.contains("workers pool"), "carrier restores workers declaration");
        assertTrue(SugarCompiler.verifyRestore(compiled, restored), "verifyRestore passes for parallel program");
    }

    private static void funcDefCallingParallelSortAssemblesCleanly(){
        String src = String.join("\n",
            "workers pool \"processor1 + processor2\" ~",
            "array buf bank1 0 64",
            "funcdef sortHelper ~ ~ 4",
            "datacall array_sort ~ \"buf\"",
            "blockend",
            "funccall sortHelper \"\" ~"
        );
        CompileBundle bundle = compile(src);
        assertTrue(bundle.masterCode.contains("__ls_func___ls_builtin_par_arrsort_entry:"),
            "parallel sort builtin called from funcdef must not be pruned");
        LAssembler.assemble(bundle.masterCode, false);
        for(String w : bundle.workerCodes.values()){
            LAssembler.assemble(w, false);
        }
    }


    private static void reviewRegressionFixes(){
        // 1. radar write slot (index 7) writes back shared target
        String radarSrc = String.join("\n",
            "shared target cell1 0",
            "workerbegin processor1 2",
            "radar enemy any any distance turret1 1 target",
            "blockend"
        );
        CompileBundle radarBundle = compile(radarSrc);
        String radarWorker = radarBundle.workerCodes.get("processor1");
        assertTrue(radarWorker.contains("radar enemy any any distance turret1 1 __ls_sh_tmp"),
            "radar output slot 7 must be rewritten to temp: " + radarWorker);
        assertTrue(radarWorker.contains("write __ls_sh_tmp cell1 0"),
            "radar output must be written back to shared cell: " + radarWorker);

        // 2. library function called only inside offloaddef must be embedded in __ls_lib and pass verifyRestore
        String lib = "funcdef doubleIt x value 2\nreturn \"x * 2\"\nblockend\n";
        SugarFunctions.LibraryIndex libIdx = SugarFunctions.buildLibrary(LAssembler.read(lib, true));
        String offLibSrc = String.join("\n",
            "offloaddef calc \"v\" value processor1 3",
            "funccall doubleIt \"v\" r",
            "return \"r\"",
            "blockend",
            "asynccall calc \"21\"",
            "await calc out"
        );
        String compiledOffLib = SugarCompiler.compile(offLibSrc, SugarCompiler.FuncMode.normal, libIdx, lib);
        assertTrue(compiledOffLib.contains("__ls_lib"), "library used only in offloaddef must embed __ls_lib");
        String restoredOffLib = SugarCompiler.restore(compiledOffLib);
        assertTrue(SugarCompiler.verifyRestore(compiledOffLib, restoredOffLib),
            "verifyRestore must pass when library is used only in offloaddef");

        // 3. workers pool ∩ offloaddef and duplicate offloaddef on same worker must be rejected
        String clashPoolOff = String.join("\n",
            "workers pool \"processor1\" ~",
            "offloaddef f \"x\" value processor1 2",
            "return \"x\"",
            "blockend"
        );
        assertThrows(() -> compile(clashPoolOff), "workers pool and offloaddef sharing processor1 must throw");

        String clashTwoOff = String.join("\n",
            "offloaddef f1 \"x\" value processor1 2",
            "return \"x\"",
            "blockend",
            "offloaddef f2 \"x\" value processor1 5",
            "return \"x\"",
            "blockend"
        );
        assertThrows(() -> compile(clashTwoOff), "two offloaddefs sharing processor1 must throw");

        // 4. memory-backed shared rewritten in offloaddef & pforbegin; direct shared registered on master
        String offShared = String.join("\n",
            "shared flag cell1 3",
            "offloaddef readFlag ~ value processor1 3",
            "op add r flag 1",
            "return \"r\"",
            "blockend",
            "asynccall readFlag \"\"",
            "await readFlag res"
        );
        CompileBundle offSharedBundle = compile(offShared);
        assertTrue(offSharedBundle.workerCodes.get("processor1").contains("read flag cell1 3"),
            "offloaddef must rewrite memory-backed shared read");

        String directShared = String.join("\n",
            "shared tok ~ ~",
            "workerbegin processor1 2",
            "set tok 1",
            "blockend"
        );
        CompileBundle directBundle = compile(directShared);
        assertTrue(directBundle.masterCode.contains("set tok tok"),
            "direct shared var must be registered on master: " + directBundle.masterCode);

        // 5. non-empty commMem rejected
        String commMemSrc = String.join("\n",
            "workers pool \"processor1\" cell1",
            "pforbegin i 0 16 pool 3",
            "write i bank1 i",
            "blockend"
        );
        assertThrows(() -> compile(commMemSrc), "unsupported commMem must throw");

        // 6. jump always placeholder x must not trigger spurious shared read or capture
        String jumpShared = String.join("\n",
            "shared x cell1 0",
            "ifbegin a equal 1 3",
            "set y 1",
            "else",
            "set y 2",
            "blockend"
        );
        String jumpCompiled = SugarCompiler.compile(jumpShared);
        assertTrue(!jumpCompiled.contains("read x cell1 0"),
            "jump always placeholder x must not trigger shared read: " + jumpCompiled);

        // 7. break inside pforbegin nested in whilebegin must be marked invalid
        String nestedBreak = String.join("\n",
            "workers pool \"processor1\" ~",
            "whilebegin a equal 1 6",
            "pforbegin i 0 16 pool 5",
            "break",
            "blockend",
            "blockend"
        );
        boolean[] inv = SugarCompiler.invalidStatements(LAssembler.read(nestedBreak, true));
        assertTrue(inv[3], "break inside pforbegin nested in whilebegin must be marked invalid");

        // 8. offloaddef return consistency
        String missingRet = String.join("\n",
            "offloaddef bad \"x\" value processor1 2",
            "set y x",
            "blockend"
        );
        assertThrows(() -> compile(missingRet), "value offloaddef without return must throw");

        String voidRetVal = String.join("\n",
            "offloaddef badv \"x\" void processor1 2",
            "return \"x\"",
            "blockend"
        );
        assertThrows(() -> compile(voidRetVal), "void offloaddef returning value must throw");
    }

    private static CompileBundle compile(String sugar){
        return SugarCompiler.compileBundle(sugar, SugarCompiler.FuncMode.normal,
            new SugarFunctions.LibraryIndex(), "", SugarCompiler.SwitchStrategy.auto,
            SugarCompiler.AssertEmit.strip, false, false);
    }

    private static void assertTrue(boolean cond, String msg){
        if(!cond) throw new AssertionError("Assertion failed: " + msg);
    }

    private static void assertEq(Object expected, Object actual, String msg){
        if(expected == null ? actual != null : !expected.equals(actual)){
            throw new AssertionError("Assertion failed (" + msg + "): expected=" + expected + ", actual=" + actual);
        }
    }

    private static void assertThrows(Runnable r, String msg){
        try{
            r.run();
        }catch(IllegalArgumentException expected){
            return;
        }
        throw new AssertionError("Expected IllegalArgumentException: " + msg);
    }
}

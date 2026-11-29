package logicsugar;

import arc.struct.Seq;
import arc.util.serialization.Base64Coder;
import logicsugar.assist.data.DataModules;
import logicsugar.assist.data.DataModules.MemoryConflict;
import logicsugar.assist.data.DataModules.MemoryRegion;
import logicsugar.assist.expr.ContainerIntrinsics;
import logicsugar.assist.expr.ExprIntrinsics;
import mindustry.Vars;
import mindustry.logic.GlobalVars;
import mindustry.logic.LAssembler;
import mindustry.logic.LExecutor;
import mindustry.logic.LReadable;
import mindustry.logic.LStatement;
import mindustry.logic.LVar;
import mindustry.logic.LWritable;
import mindustry.logic.SugarCompiler;
import mindustry.logic.SugarFunctions;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Deflater;

/**
 * Self-test covering:
 * 1. Carrier raw-Deflate compression ("z:" prefix), legacy uncompressed Base64 compatibility, and zip-bomb cap.
 * 2. v160 #12459 explicit-NaN empty-container sentinels via {@code op div 0 0} on real {@link LExecutor}.
 * 3. Legacy builtin versioning fallback in {@link SugarCompiler#verifyRestore}.
 * 4. Container index-write provider hooks ({@link ExprIntrinsics#resolveIndexWrite}).
 * 5. Cross-module memory layout & conflict diagnostics ({@link DataModules#analyzeMemoryLayout}).
 */
public final class CarrierAndDataEnhancementTest{
    private CarrierAndDataEnhancementTest(){}

    public static void main(String[] args){
        LogicSugarMod.registerStatements();
        Vars.logicVars = new GlobalVars();

        testDeflateCarrierCompression();
        testLegacyUncompressedCarrierCompatibility();
        testZipBombLimitRejected();
        testV160EmptyContainerSentinelsOnLExecutor();
        testLegacyBuiltinVersioningInVerifyRestore();
        testIndexWriteProviderHooks();
        testCrossModuleMemoryLayoutAnalysis();

        System.out.println("LogicSugar Carrier & Data Enhancement self-test passed.");
    }

    // ===== 1. Carrier Deflate Compression =====

    private static void testDeflateCarrierCompression(){
        // Tiny program stays uncompressed (no "z:" prefix)
        String tiny = "whilebegin true 2\nset x 1\nblockend\n";
        String tinyEncoded = SugarCompiler.encode(tiny);
        check(!tinyEncoded.startsWith("z:"), "tiny program should keep raw Base64, got: " + tinyEncoded);
        check(tiny.equals(SugarCompiler.decode(tinyEncoded)), "tiny decode mismatch");

        // Large repetitive program compresses heavily with "z:" prefix and avoids sharding
        StringBuilder large = new StringBuilder();
        for(int i = 0; i < 40; i++){
            int end = i * 3 + 2;
            large.append("ifbegin x equal ").append(i).append(' ').append(end).append('\n');
            large.append("set result ").append(i * 10).append('\n');
            large.append("blockend\n");
        }
        String source = large.toString();
        String rawB64 = new String(Base64Coder.encode(source.getBytes(StandardCharsets.UTF_8)));
        String encoded = SugarCompiler.encode(source);
        check(encoded.startsWith("z:"), "large repetitive program should use 'z:' raw deflate prefix");
        check(encoded.length() * 2 < rawB64.length(),
            "expected >50% compression, got encoded=" + encoded.length() + " vs raw=" + rawB64.length());
        check(source.equals(SugarCompiler.decode(encoded)), "compressed decode mismatch");

        // End-to-end compile -> restore -> verifyRestore
        String compiled = SugarCompiler.compile(source);
        check(compiled.contains("set __ls_sugar \"z:"), "compiled carrier should be compressed with 'z:'");
        check(!compiled.contains("set __ls_sugar_1 \""), "compressed carrier should fit in a single line");
        String restored = SugarCompiler.restore(compiled);
        check(source.equals(restored), "compressed carrier restore mismatch");
        check(SugarCompiler.verifyRestore(compiled, restored), "compressed carrier failed verifyRestore");
    }

    private static void testLegacyUncompressedCarrierCompatibility(){
        StringBuilder large = new StringBuilder();
        for(int i = 0; i < 20; i++){
            int end = i * 3 + 2;
            large.append("ifbegin x equal ").append(i).append(' ').append(end).append('\n');
            large.append("set y ").append(i).append('\n');
            large.append("blockend\n");
        }
        String source = large.toString();
        String compiled = SugarCompiler.compile(source);

        // Replace compressed carrier with legacy uncompressed Base64 (including entrySkipLine)
        String rawLegacyPayload = new String(Base64Coder.encode(
            SugarCompiler.withEntrySkip(source).getBytes(StandardCharsets.UTF_8)));
        StringBuilder legacyCode = new StringBuilder();
        for(String line : compiled.replace("\r\n", "\n").split("\n", -1)){
            if(line.startsWith("set __ls_sugar \"")){
                legacyCode.append("set __ls_sugar \"").append(rawLegacyPayload).append("\"\n");
            }else if(!line.isEmpty()){
                legacyCode.append(line).append('\n');
            }
        }
        String legacy = legacyCode.toString();
        String restored = SugarCompiler.restore(legacy);
        check(source.equals(restored), "legacy uncompressed carrier failed to restore");
        check(SugarCompiler.verifyRestore(legacy, restored), "legacy uncompressed carrier failed verifyRestore");
    }

    private static void testZipBombLimitRejected(){
        // 2.5 MB of zeros deflates to ~2.5 KB but must be rejected on inflate (> 2 MB cap)
        byte[] zeros = new byte[2 * 1024 * 1024 + 512 * 1024];
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION, true);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try{
            deflater.setInput(zeros);
            deflater.finish();
            byte[] buf = new byte[4096];
            while(!deflater.finished()){
                int n = deflater.deflate(buf);
                if(n > 0) out.write(buf, 0, n);
            }
        }finally{
            deflater.end();
        }
        String bomb = "z:" + new String(Base64Coder.encode(out.toByteArray()));
        boolean rejected = false;
        try{
            SugarCompiler.decode(bomb);
        }catch(IllegalArgumentException expected){
            rejected = true;
        }
        check(rejected, "zip-bomb payload exceeding 2 MB inflated limit must be rejected");
    }

    // ===== 2. v160 #12459 Empty-Container Sentinels on LExecutor =====

    private static void testV160EmptyContainerSentinelsOnLExecutor(){
        String sugar = ""
            + "stack s cell1 0 4\n"
            + "queue q cell1 10 4\n"
            + "deque d cell1 20 4\n"
            + "datacall stack_top sTopEmpty \"s\"\n"
            + "datacall stack_pop sPopEmpty \"s\"\n"
            + "datacall queue_front qFrontEmpty \"q\"\n"
            + "datacall queue_pop qPopEmpty \"q\"\n"
            + "datacall deque_front dFrontEmpty \"d\"\n"
            + "datacall deque_back dBackEmpty \"d\"\n"
            + "datacall deque_pop_front dPopFEmpty \"d\"\n"
            + "datacall deque_pop_back dPopBEmpty \"d\"\n"
            + "datacall stack_push tmp \"s, 42\"\n"
            + "datacall stack_top sTopVal \"s\"\n"
            + "datacall stack_pop sPopVal \"s\"\n"
            + "datacall queue_push tmp \"q, 77\"\n"
            + "datacall queue_pop qPopVal \"q\"\n"
            + "datacall deque_push_front tmp \"d, 99\"\n"
            + "datacall deque_pop_back dPopBVal \"d\"\n";

        String compiledV160;
        boolean prev = ContainerIntrinsics.enterExplicitNaNSentinel(true);
        try{
            compiledV160 = SugarCompiler.compile(sugar);
        }finally{
            ContainerIntrinsics.leaveExplicitNaNSentinel(prev);
        }

        // Must emit explicit `op div ... 0 0` inside __ls_builtin_ctread
        check(compiledV160.contains("__ls_func___ls_builtin_ctread_entry:"),
            "v160 mode should hoist __ls_builtin_ctread:\n" + compiledV160);
        check(compiledV160.contains("op div __ls_ct_r 0 0"),
            "v160 mode should emit explicit op div 0 0:\n" + compiledV160);

        // Execute on real LExecutor with a strict memory that throws if address < 0 is ever read!
        StrictNoNegativeReadMemory cell1 = new StrictNoNegativeReadMemory(64);
        LExecutor exec = execute(compiledV160, Collections.singletonMap("cell1", cell1));

        checkNaN(exec, "sTopEmpty", "empty stack_top");
        checkNaN(exec, "sPopEmpty", "empty stack_pop");
        checkNaN(exec, "qFrontEmpty", "empty queue_front");
        checkNaN(exec, "qPopEmpty", "empty queue_pop");
        checkNaN(exec, "dFrontEmpty", "empty deque_front");
        checkNaN(exec, "dBackEmpty", "empty deque_back");
        checkNaN(exec, "dPopFEmpty", "empty deque_pop_front");
        checkNaN(exec, "dPopBEmpty", "empty deque_pop_back");
        checkNum(exec, "sTopVal", 42, "non-empty stack_top");
        checkNum(exec, "sPopVal", 42, "non-empty stack_pop");
        checkNum(exec, "qPopVal", 77, "non-empty queue_pop");
        checkNum(exec, "dPopBVal", 99, "non-empty deque_pop_back");
        check(!cell1.negativeReadAttempted, "v160 empty-container sentinel must never attempt out-of-bounds read -1");

        // Cross-era verifyRestore: compiled with explicitNaN=true must verify even when explicitNaN=false
        check(!ContainerIntrinsics.explicitNaNSentinel(), "explicitNaN should be restored to false");
        String restored = SugarCompiler.restore(compiledV160);
        check(sugar.equals(restored), "v160 container program restore mismatch");
        check(SugarCompiler.verifyRestore(compiledV160, restored),
            "v160 container program must pass verifyRestore under default mode");
    }

    // ===== 3. Legacy Builtin Versioning in verifyRestore =====

    private static void testLegacyBuiltinVersioningInVerifyRestore(){
        Map<String, List<String>> variants = SugarFunctions.legacyBuiltinSugarVariants();
        check(variants.containsKey("__ls_builtin_arrsort") && !variants.get("__ls_builtin_arrsort").isEmpty(),
            "legacyBuiltinSugarVariants must include retired __ls_builtin_arrsort");
        check(variants.containsKey("__ls_builtin_ctread") && !variants.get("__ls_builtin_ctread").isEmpty(),
            "legacyBuiltinSugarVariants must include retired __ls_builtin_ctread");

        // Register a synthetic retired builtin variant for __ls_builtin_stkpush and verify fallback
        String sugar = "stack s cell1 0 4\ndatacall stack_push r \"s, 123\"\n";
        String currentCompiled = SugarCompiler.compile(sugar);
        String legacyStkPush = ""
            + "funcdef __ls_builtin_stkpush mem,base,size,top,v 9\n"
            + "jump 7 greaterThanEq top size\n"
            + "op add __ls_ct_a base top\n"
            + "write v mem __ls_ct_a\n"
            + "op add __ls_ct_r top 1\n"
            + "op add __ls_ct_r __ls_ct_r 0\n"
            + "jump 8 always x false\n"
            + "op add __ls_ct_r size 0\n"
            + "return \"__ls_ct_r\"\n"
            + "blockend\n";
        SugarFunctions.registerLegacyBuiltinVariant("__ls_builtin_stkpush", legacyStkPush);

        // Compile a program whose hoisted __ls_builtin_stkpush uses the legacy body (by embedding it as user lib)
        //Wait: build a stored program by compiling with a custom library containing the legacy builtin body
        SugarFunctions.LibraryIndex legacyLib = SugarFunctions.buildLibrary(
            SugarFunctions.readLibrary(legacyStkPush, true), true);
        // Normal compile still emits current body (not the legacy variant with extra `op add __ls_ct_r __ls_ct_r 0`)
        check(!currentCompiled.contains("op add __ls_ct_r __ls_ct_r 0"),
            "normal compile must always emit latest builtin body");

        // Build a stored schematic that has the legacy builtin instructions + valid sugar carrier
        // We can compile with a temporary local funcdef? No, compile with withBuiltins override via SugarFunctions
        // Instead, construct the exact stored stream by replacing the single hoisted stkpush body line
        String legacyStored = currentCompiled.replace(
            "op add __ls_ct_r __ls_func___ls_builtin_stkpush_top 1\n",
            "op add __ls_ct_r __ls_func___ls_builtin_stkpush_top 1\n"
                + "set __ls_ct_r __ls_ct_r\n"
        );
        // Note: canonicalizeCopies turns `op add d s 0` into `set d s`, matching our legacyStkPush body!
        check(!SugarCompiler.matchesStoredStream(currentCompiled, legacyStored),
            "sanity check: legacy stream must differ from current stream");
        check(SugarCompiler.verifyRestore(legacyStored, SugarCompiler.restore(legacyStored)),
            "verifyRestore must accept stored stream matching a registered legacy builtin variant");

        // Tampered code that matches neither current nor legacy must still fail verifyRestore
        String tampered = currentCompiled.replace("123", "999");
        check(!SugarCompiler.verifyRestore(tampered, SugarCompiler.restore(tampered)),
            "tampered program must still fail verifyRestore");
    }

    // ===== 4. Container Index-Write Sugar Provider Hooks =====

    private static void testIndexWriteProviderHooks(){
        Map<String, String> kinds = new HashMap<>();
        kinds.put("myList", "list");
        kinds.put("myHeap", "heap");
        kinds.put("myMap", "map");
        kinds.put("myBits", "bitset");
        kinds.put("myChain", "chain");
        kinds.put("myStack", "stack");
        kinds.put("mySet", "uset");

        Map<String, String> prev = ExprIntrinsics.enterDeclaredKinds(kinds);
        try{
            check("vector_set".equals(ExprIntrinsics.resolveIndexWrite("myList")), "list -> vector_set");
            check("map_set".equals(ExprIntrinsics.resolveIndexWrite("myMap")), "map -> map_set");
            check("bitset_set".equals(ExprIntrinsics.resolveIndexWrite("myBits")), "bitset -> bitset_set");
            check("chain_set".equals(ExprIntrinsics.resolveIndexWrite("myChain")), "chain -> chain_set");
            check(ExprIntrinsics.resolveIndexWrite("myHeap") == null, "heap should not support indexWrite");
            check(ExprIntrinsics.resolveIndexWrite("myStack") == null, "stack should not support indexWrite");
            check(ExprIntrinsics.resolveIndexWrite("mySet") == null, "uset should not support indexWrite");
            check(ExprIntrinsics.resolveIndexWrite("unknown") == null, "unknown should return null");
            check(ExprIntrinsics.resolveIndexWrite(null) == null, "null should return null");
        }finally{
            ExprIntrinsics.restoreDeclaredKinds(prev);
        }

        // Also verify fallback via active module registries (without declaredKinds)
        Seq<LStatement> stmts = LAssembler.read(
            "list l cell1 0 4\nmap m cell1 4 4\nbitset b cell1 12 2\nchain c cell1 14 4\n", true);
        List<LStatement> stmtList = Arrays.asList(stmts.toArray(LStatement.class));
        DataModules.collectAll(stmtList, Collections.emptySet());
        try{
            check("vector_set".equals(ExprIntrinsics.resolveIndexWrite("l")), "active list -> vector_set");
            check("map_set".equals(ExprIntrinsics.resolveIndexWrite("m")), "active map -> map_set");
            check("bitset_set".equals(ExprIntrinsics.resolveIndexWrite("b")), "active bitset -> bitset_set");
            check("chain_set".equals(ExprIntrinsics.resolveIndexWrite("c")), "active chain -> chain_set");
        }finally{
            DataModules.restore();
        }
    }

    // ===== 5. Cross-Module Memory Layout & Conflict Diagnostics =====

    private static void testCrossModuleMemoryLayoutAnalysis(){
        // Disjoint layout across all data modules
        String cleanSource = ""
            + "array a cell1 0 4\n"          // [0, 4)
            + "matrix mat cell1 4 2 3\n"     // [4, 10)
            + "stack s cell1 10 4\n"         // [10, 14)
            + "queue q cell1 14 4\n"         // [14, 18)
            + "deque d cell1 18 4\n"         // [18, 22)
            + "bitset b cell1 22 2\n"        // [22, 24)
            + "map m cell1 24 4\n"           // [24, 32)  (2 * capacity)
            + "uset u cell1 32 4\n"          // [32, 36)
            + "list l cell1 36 4\n"          // [36, 40)
            + "heap h cell1 40 4\n"          // [40, 44)
            + "chain c cell1 44 4\n"         // [44, 52)  (2 * size)
            + "array other cell2 0 16\n";    // cell2 [0, 16)
        Seq<LStatement> clean = LAssembler.read(cleanSource, true);
        List<MemoryRegion> regions = DataModules.collectMemoryRegions(clean);
        check(regions.size() == 12, "expected 12 memory regions, got " + regions.size());
        check(DataModules.analyzeMemoryLayout(clean).isEmpty(), "disjoint layout must report 0 conflicts");
        check(DataModules.nextFreeOffset(clean, "cell1") == 52, "cell1 nextFreeOffset should be 52");
        check(DataModules.nextFreeOffset(clean, "cell2") == 16, "cell2 nextFreeOffset should be 16");
        check(DataModules.nextFreeOffset(clean, "cell3") == 0, "unused cell3 nextFreeOffset should be 0");

        // Cross-module overlap + duplicate names
        String conflictSource = ""
            + "map m cell1 0 4\n"            // [0, 8)
            + "stack s cell1 6 4\n"          // [6, 10) -> overlaps map m
            + "chain c cell1 10 3\n"         // [10, 16)
            + "list l cell1 14 4\n"          // [14, 18) -> overlaps chain c
            + "queue m cell2 0 4\n"          // duplicate name 'm' (different memory, so name conflict only)
            + "record s x y ~ ~ ~ ~ ~ ~\n";  // duplicate name 's' (record has no memory range)
        Seq<LStatement> conflicted = LAssembler.read(conflictSource, true);
        List<MemoryConflict> conflicts = DataModules.analyzeMemoryLayout(conflicted);

        int overlaps = 0;
        int dupNames = 0;
        for(MemoryConflict c : conflicts){
            if(c.kind == MemoryConflict.Kind.OVERLAP) overlaps++;
            if(c.kind == MemoryConflict.Kind.DUPLICATE_NAME) dupNames++;
        }
        check(overlaps == 2, "expected 2 cross-module overlaps (map/stack and chain/list), got " + overlaps);
        check(dupNames == 2, "expected 2 cross-module duplicate names ('m' and 's'), got " + dupNames);
    }

    // ===== LExecutor Harness =====

    private static LExecutor execute(String compiled, Map<String, Object> bindings){
        LExecutor executor = new LExecutor();
        LAssembler asm = LAssembler.assemble(compiled, true);
        executor.load(asm);
        for(Map.Entry<String, Object> entry : bindings.entrySet()){
            LVar var = executor.optionalVar(entry.getKey());
            if(var != null) var.setobj(entry.getValue());
        }
        int steps = 0;
        int limit = 2000;
        while(steps < limit){
            int before = (int)executor.counter.num();
            executor.runOnce();
            steps++;
            int after = (int)executor.counter.num();
            if(after == 0 && before > 0) break;
        }
        check(steps < limit, "program did not finish within " + limit + " steps");
        return executor;
    }

    /** Memory implementation that records any negative out-of-bounds read attempt and returns 0 instead of NaN. */
    private static final class StrictNoNegativeReadMemory implements LReadable, LWritable{
        final double[] data;
        boolean negativeReadAttempted;

        StrictNoNegativeReadMemory(int size){
            this.data = new double[size];
        }

        @Override public boolean readable(LExecutor exec){ return true; }
        @Override public boolean writable(LExecutor exec){ return true; }

        @Override
        public void read(LVar position, LVar output){
            int address = position.numi();
            if(address < 0){
                negativeReadAttempted = true;
                // Deliberately return 0 (not NaN) to prove empty-container NaN comes from `op div 0 0`!
                output.setnum(0);
                return;
            }
            if(address >= data.length){
                output.setnum(0);
                return;
            }
            output.setnum(data[address]);
        }

        @Override
        public void write(LVar position, LVar value){
            int address = position.numi();
            if(address >= 0 && address < data.length){
                data[address] = value.num();
            }
        }
    }

    private static void checkNaN(LExecutor exec, String name, String what){
        LVar var = exec.optionalVar(name);
        check(var != null, "missing var " + name);
        check(var.isobj && var.objval == null, what + ": '" + name + "' is not NaN/null marker");
        check(Double.isNaN(var.numOrNan()), what + ": '" + name + "'.numOrNan() is not NaN");
    }

    private static void checkNum(LExecutor exec, String name, double expected, String what){
        LVar var = exec.optionalVar(name);
        check(var != null, "missing var " + name);
        check(!var.isobj && Math.abs(var.num() - expected) < 1e-9,
            what + ": expected " + expected + ", got " + (var.isobj ? "obj(" + var.objval + ")" : var.num()));
    }

    private static void check(boolean condition, String message){
        if(!condition) throw new AssertionError(message);
    }
}

package mindustry.logic;

import arc.Core;
import arc.struct.Seq;
import arc.util.Time;
import mindustry.Vars;
import mindustry.entities.Units;
import mindustry.gen.Building;
import mindustry.logic.SugarStatements.AsyncCallStatement;
import mindustry.logic.SugarStatements.AwaitStatement;
import mindustry.logic.SugarStatements.BeginStatement;
import mindustry.logic.SugarStatements.BlockEndStatement;
import mindustry.logic.SugarStatements.FuncDefStatement;
import mindustry.logic.SugarStatements.OffloadDefStatement;
import mindustry.logic.SugarStatements.ParallelForBeginStatement;
import mindustry.logic.SugarStatements.SharedStatement;
import mindustry.logic.SugarStatements.UnitBindStatement;
import mindustry.logic.SugarStatements.UnitForBeginStatement;
import mindustry.logic.SugarStatements.UnitFreeStatement;
import mindustry.logic.SugarStatements.UnitNextStatement;
import mindustry.logic.SugarStatements.WorkerBeginStatement;
import mindustry.logic.SugarStatements.WorkersStatement;
import mindustry.world.blocks.logic.LogicBlock;
import mindustry.world.blocks.logic.LogicBlock.LogicBuild;
import logicsugar.assist.InstructionBudget;
import logicsugar.assist.LiteralParse;
import logicsugar.assist.data.DataCallStatement;
import logicsugar.assist.expr.ExprCompiler;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Multi-processor concurrency compiler and runtime coordinator for LogicSugar.
 *
 * <p>Supports both explicit concurrency (Stages 1-3: {@code workers}/{@code shared}/
 * {@code workerbegin}, {@code pforbegin} Fork-Join loops, {@code offloaddef}/
 * {@code asynccall}/{@code await} coprocessor functions) and automatic parallel
 * acceleration of built-in data-structure bulk operations (Ciura-sequence in-place
 * parallel Shell sort and Map-Reduce array operations).</p>
 *
 * <p><b>Vanilla multiplayer compatibility:</b> both the master program and every generated
 * worker kernel are 100% standard vanilla mlog (≤ 1000 instructions, ≤ 500 jump locations,
 * ≤ 16000 compressed bytes). Once deployed via {@link #deployWorkers}, the multi-processor
 * cluster runs on vanilla servers and clients and survives schematic copy/paste without
 * requiring LogicSugar at runtime.</p>
 *
 * <p><b>Wakeup protocol (Mindustry v160+):</b> every kernel-mode worker places {@code stop}
 * at instruction {@code 0} and {@code __ls_dispatch:} at instruction {@code 1}. Because
 * {@code LogicBuild} implements {@code LReadable}/{@code LWritable} and {@code @counter} is
 * a mutable {@code LVar} in {@code executor.vars}, the master wakes a worker in 1 instruction
 * via {@code write 1 <worker> "@counter"} with zero memory-cell overhead and zero idle spin.</p>
 */
public final class SugarMultiThread{
    private SugarMultiThread(){}

    public static final String WORKER_HEADER_PREFIX = "# @ls-worker ";
    public static final String settingAutoDataParallel = "logicsugar.autoDataParallel";
    public static final int SORT_PARALLEL_THRESHOLD = 16;
    public static final int BULK_PARALLEL_THRESHOLD = 32;

    public static final int OP_SHELL_PASS = 1;
    public static final int OP_SUM = 2;
    public static final int OP_MIN = 3;
    public static final int OP_MAX = 4;
    public static final int OP_COUNT = 5;
    public static final int OP_FILL = 6;
    public static final int OP_COPY = 7;
    public static final int OP_REPLACE = 8;
    public static final int OP_REVERSE = 9;
    public static final int OP_FIND = 10;
    public static final int OP_DYNAMIC_BASE = 100;

    private static final int MAX_COMPRESSED_BYTES = 16_000;

    private static final Set<String> UNSAFE_PARALLEL_DATA_OPS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "stack_push", "stack_pop", "stack_clear",
        "queue_push", "queue_pop", "queue_clear",
        "deque_push_front", "deque_push_back", "deque_pop_front", "deque_pop_back", "deque_clear",
        "vector_push_back", "vector_insert", "vector_erase",
        "heap_push", "heap_pop",
        "map_set", "map_erase", "map_clear",
        "set_add", "set_remove", "set_clear",
        "chain_init", "chain_clear", "chain_alloc", "chain_free", "chain_link", "chain_set_head"
    )));

    private static CompileContext activeContext;

    public static CompileContext activeContext(){
        return activeContext;
    }

    public static CompileContext enterContext(CompileContext context){
        CompileContext previous = activeContext;
        activeContext = context;
        return previous;
    }

    public static void restoreContext(CompileContext previous){
        activeContext = previous;
    }

    public static boolean autoDataParallelEnabled(){
        try{
            return Core.settings == null || Core.settings.getBool(settingAutoDataParallel, true);
        }catch(Throwable ignored){
            return true;
        }
    }

    public static boolean isManagedWorkerCode(String code){
        if(code == null || code.isEmpty()) return false;
        int nl = code.indexOf('\n');
        String first = nl < 0 ? code : code.substring(0, nl);
        return first.trim().startsWith(WORKER_HEADER_PREFIX);
    }

    public static String managedWorkerInfo(String code){
        if(!isManagedWorkerCode(code)) return null;
        int nl = code.indexOf('\n');
        String first = (nl < 0 ? code : code.substring(0, nl)).trim();
        return first.substring(WORKER_HEADER_PREFIX.length()).trim();
    }

    public static final class CompileBundle{
        public final String masterCode;
        public final Map<String, String> workerCodes;
        public final List<String> warnings;

        public CompileBundle(String masterCode, Map<String, String> workerCodes, List<String> warnings){
            this.masterCode = masterCode;
            this.workerCodes = Collections.unmodifiableMap(new LinkedHashMap<>(workerCodes));
            this.warnings = Collections.unmodifiableList(new ArrayList<>(warnings));
        }

        public boolean hasWorkers(){
            return !workerCodes.isEmpty();
        }
    }

    public static final class WorkerPool{
        public final String name;
        public final List<String> workers;
        public final String commMem;

        public WorkerPool(String name, List<String> workers, String commMem){
            this.name = name;
            this.workers = Collections.unmodifiableList(new ArrayList<>(workers));
            this.commMem = commMem == null ? "" : commMem;
        }

        public boolean usesMemoryFallback(){
            return !commMem.isEmpty();
        }

        public int totalCores(){
            return workers.size() + 1;
        }
    }

    public static final class SharedVar{
        public final String name;
        public final String storage;
        public final int slot;

        public SharedVar(String name, String storage, int slot){
            this.name = name;
            this.storage = storage == null ? "" : storage;
            this.slot = slot;
        }

        public boolean isMemoryBacked(){
            return !storage.isEmpty();
        }
    }

    public static final class OffloadFunc{
        public final String name;
        public final List<String> params;
        public final boolean returnsValue;
        public final String worker;
        public final int opId;
        public final Seq<LStatement> body;

        public OffloadFunc(String name, List<String> params, boolean returnsValue, String worker, int opId, Seq<LStatement> body){
            this.name = name;
            this.params = Collections.unmodifiableList(new ArrayList<>(params));
            this.returnsValue = returnsValue;
            this.worker = worker;
            this.opId = opId;
            this.body = body;
        }
    }

    public static final class ParallelForSpec{
        public final int opId;
        public final String variable;
        public final String startExpr;
        public final String endExpr;
        public final WorkerPool pool;
        public final Seq<LStatement> body;

        public ParallelForSpec(int opId, String variable, String startExpr, String endExpr,
                               WorkerPool pool, Seq<LStatement> body){
            this.opId = opId;
            this.variable = variable;
            this.startExpr = startExpr;
            this.endExpr = endExpr;
            this.pool = pool;
            this.body = body;
        }
    }

    public static final class CompileContext{
        public final Map<String, WorkerPool> pools = new LinkedHashMap<>();
        public final Map<String, SharedVar> sharedVars = new LinkedHashMap<>();
        public final Map<String, Seq<LStatement>> residentWorkers = new LinkedHashMap<>();
        public final Map<String, String> workerOwnerPool = new HashMap<>();
        public final Map<String, OffloadFunc> offloadFuncs = new LinkedHashMap<>();
        public final Map<ParallelForBeginStatement, ParallelForSpec> parallelFors = new IdentityHashMap<>();
        public final Map<String, List<KernelEntry>> dynamicKernels = new LinkedHashMap<>();
        public final Set<Integer> requestedDataOps = new LinkedHashSet<>();
        public final boolean autoDataParallel;
        private int nextOpId = OP_DYNAMIC_BASE;

        public CompileContext(boolean autoDataParallel){
            this.autoDataParallel = autoDataParallel;
        }

        public int allocateOpId(){
            return nextOpId++;
        }

        public WorkerPool defaultDataPool(){
            if(!autoDataParallel || pools.isEmpty()) return null;
            if(pools.containsKey("default")) return pools.get("default");
            if(pools.containsKey("auto")) return pools.get("auto");
            return pools.values().iterator().next();
        }

        public void requestDataOp(int opId){
            requestedDataOps.add(opId);
        }

        public void addDynamicKernel(String worker, KernelEntry entry){
            List<KernelEntry> list = dynamicKernels.get(worker); if(list == null){ list = new ArrayList<>(); dynamicKernels.put(worker, list); } list.add(entry);
        }

        public boolean hasAnyWorkerOutput(){
            return !residentWorkers.isEmpty() || !dynamicKernels.isEmpty()
                || !offloadFuncs.isEmpty()
                || (!requestedDataOps.isEmpty() && defaultDataPool() != null);
        }

        public boolean hasMemoryBackedSharedVars(){
            for(SharedVar sv : sharedVars.values()){
                if(sv.isMemoryBacked()) return true;
            }
            return false;
        }
    }

    public static final class KernelEntry{
        public final int opId;
        public final String label;
        public final String loweredBody;

        public KernelEntry(int opId, String label, String loweredBody){
            this.opId = opId;
            this.label = label;
            this.loweredBody = loweredBody;
        }
    }

    public static Seq<LStatement> stripExtractedBlocks(Seq<LStatement> statements){
        int[] indexMap = new int[statements.size + 1];
        Arrays.fill(indexMap, -1);
        Seq<LStatement> master = new Seq<>(statements.size);
        for(int i = 0; i < statements.size; i++){
            LStatement st = statements.get(i);
            if(st instanceof WorkerBeginStatement wb){
                if(wb.destIndex > i && wb.destIndex < statements.size) i = wb.destIndex;
                continue;
            }
            if(st instanceof OffloadDefStatement od){
                if(od.destIndex > i && od.destIndex < statements.size) i = od.destIndex;
                continue;
            }
            indexMap[i] = master.size;
            master.add(st);
        }
        indexMap[statements.size] = master.size;
        int nextValid = master.size;
        for(int i = statements.size - 1; i >= 0; i--){
            if(indexMap[i] >= 0){
                nextValid = indexMap[i];
            }else{
                indexMap[i] = nextValid;
            }
        }
        for(int i = 0; i < master.size; i++){
            if(master.get(i) instanceof LStatements.JumpStatement jump){
                if(jump.destIndex >= 0 && jump.destIndex <= statements.size){
                    jump.destIndex = indexMap[jump.destIndex];
                }
            }
        }
        SugarCompiler.recomputeBlockDests(master);
        return master;
    }

    public static boolean containsConcurrency(Seq<LStatement> statements){
        for(int i = 0; i < statements.size; i++){
            LStatement st = statements.get(i);
            if(st instanceof WorkersStatement || st instanceof SharedStatement
                || st instanceof WorkerBeginStatement || st instanceof ParallelForBeginStatement
                || st instanceof OffloadDefStatement || st instanceof AsyncCallStatement
                || st instanceof AwaitStatement){
                return true;
            }
        }
        return false;
    }

    public static CompileContext analyze(Seq<LStatement> statements, boolean autoDataParallel){
        CompileContext ctx = new CompileContext(autoDataParallel);

        for(int i = 0; i < statements.size; i++){
            LStatement st = statements.get(i);
            if(st instanceof WorkersStatement ws){
                validateIdentifier("workers", i, ws.name, "pool name");
                if(ctx.pools.containsKey(ws.name)){
                    throw new IllegalArgumentException("Duplicate workers pool '" + ws.name + "' at statement " + i + ".");
                }
                List<String> members = parseWorkerList(ws.expr, i);
                Set<String> seenInPool = new HashSet<>();
                for(String member : members){
                    if(!seenInPool.add(member)){
                        throw new IllegalArgumentException("Duplicate worker '" + member + "' in pool '" + ws.name + "' at statement " + i + ".");
                    }
                    if(ctx.workerOwnerPool.containsKey(member)){
                        throw new IllegalArgumentException("Worker '" + member + "' is already assigned to pool '"
                            + ctx.workerOwnerPool.get(member) + "' (statement " + i + ").");
                    }
                    ctx.workerOwnerPool.put(member, ws.name);
                }
                String comm = ws.commMem == null ? "" : ws.commMem.trim();
                if(!comm.isEmpty()){
                    throw new IllegalArgumentException("workers pool '" + ws.name + "' commMem ('" + comm
                        + "') is not supported yet; leave mem empty to use v160+ direct processor messaging (statement " + i + ").");
                }
                ctx.pools.put(ws.name, new WorkerPool(ws.name, members, comm));
            }else if(st instanceof SharedStatement ss){
                validateIdentifier("shared", i, ss.variable, "variable name");
                if(ctx.sharedVars.containsKey(ss.variable)){
                    throw new IllegalArgumentException("Duplicate shared variable '" + ss.variable + "' at statement " + i + ".");
                }
                String storage = ss.storage == null ? "" : ss.storage.trim();
                int slot = 0;
                if(!storage.isEmpty()){
                    validateIdentifier("shared", i, storage, "memory block");
                    String slotText = ss.slot == null ? "" : ss.slot.trim();
                    if(slotText.isEmpty()){
                        throw new IllegalArgumentException("shared '" + ss.variable + "' with memory '" + storage
                            + "' requires an integer slot at statement " + i + ".");
                    }
                    try{
                        slot = Integer.parseInt(slotText);
                    }catch(NumberFormatException e){
                        throw new IllegalArgumentException("shared '" + ss.variable + "' has invalid slot '" + slotText + "' at statement " + i + ".");
                    }
                    if(slot < 0){
                        throw new IllegalArgumentException("shared '" + ss.variable + "' slot must be >= 0 at statement " + i + ".");
                    }
                }
                ctx.sharedVars.put(ss.variable, new SharedVar(ss.variable, storage, slot));
            }
        }

        int depth = 0;
        int insideRestrictedEnd = -1;
        for(int i = 0; i < statements.size; i++){
            LStatement st = statements.get(i);
            if(st instanceof WorkerBeginStatement wb){
                if(depth != 0){
                    throw new IllegalArgumentException("worker block at statement " + i + " must be at top level.");
                }
                validateIdentifier("worker", i, wb.target, "target processor");
                if(ctx.residentWorkers.containsKey(wb.target)){
                    throw new IllegalArgumentException("Duplicate worker block for processor '" + wb.target + "' at statement " + i + ".");
                }
                if(ctx.workerOwnerPool.containsKey(wb.target)){
                    throw new IllegalArgumentException("Processor '" + wb.target + "' cannot be both in workers pool '"
                        + ctx.workerOwnerPool.get(wb.target) + "' and a resident worker block (statement " + i + ").");
                }
                Seq<LStatement> body = sliceBody(statements, i, wb.destIndex);
                rejectNestedConcurrency(body, "worker", i);
                ctx.residentWorkers.put(wb.target, body);
                insideRestrictedEnd = wb.destIndex;
                depth++;
            }else if(st instanceof OffloadDefStatement od){
                if(depth != 0){
                    throw new IllegalArgumentException("offload function '" + od.name + "' at statement " + i + " must be at top level.");
                }
                validateIdentifier("offloaddef", i, od.name, "function name");
                validateIdentifier("offloaddef", i, od.worker, "worker processor");
                if(ctx.offloadFuncs.containsKey(od.name)){
                    throw new IllegalArgumentException("Duplicate offload function '" + od.name + "' at statement " + i + ".");
                }
                List<String> params = parseParamList(od.params, i, od.name);
                Seq<LStatement> body = sliceBody(statements, i, od.destIndex);
                rejectNestedConcurrency(body, "offloaddef", i);
                validateOffloadReturns(body, od.name, od.returnsValue, i);
                int opId = ctx.allocateOpId();
                ctx.offloadFuncs.put(od.name, new OffloadFunc(od.name, params, od.returnsValue, od.worker, opId, body));
                insideRestrictedEnd = od.destIndex;
                depth++;
            }else if(st instanceof FuncDefStatement fd){
                insideRestrictedEnd = Math.max(insideRestrictedEnd, fd.destIndex);
                depth++;
            }else if(st instanceof ParallelForBeginStatement pf){
                if(insideRestrictedEnd >= i){
                    throw new IllegalArgumentException("pfor at statement " + i + " cannot be nested inside a worker, offload, or funcdef block.");
                }
                validateIdentifier("pfor", i, pf.variable, "loop variable");
                if(!isSingleToken(pf.start) || !isSingleToken(pf.end)){
                    throw new IllegalArgumentException("pfor at statement " + i + " requires single-token start and end bounds (number or variable).");
                }
                WorkerPool pool = resolvePool(ctx, pf.pool, i);
                Seq<LStatement> body = sliceBody(statements, i, pf.destIndex);
                validateParallelForSafety(body, i);
                int opId = ctx.allocateOpId();
                ctx.parallelFors.put(pf, new ParallelForSpec(opId, pf.variable, pf.start.trim(), pf.end.trim(), pool, body));
                depth++;
            }else if(st instanceof BeginStatement){
                depth++;
            }else if(st instanceof BlockEndStatement){
                depth = Math.max(0, depth - 1);
                if(i == insideRestrictedEnd){
                    insideRestrictedEnd = -1;
                }
            }
        }

        Map<String, String> offloadOwner = new HashMap<>();
        for(OffloadFunc fn : ctx.offloadFuncs.values()){
            if(ctx.residentWorkers.containsKey(fn.worker)){
                throw new IllegalArgumentException("Processor '" + fn.worker
                    + "' cannot be both a resident worker block and host offload function '" + fn.name + "'.");
            }
            if(ctx.workerOwnerPool.containsKey(fn.worker)){
                throw new IllegalArgumentException("Processor '" + fn.worker
                    + "' cannot be both in workers pool '" + ctx.workerOwnerPool.get(fn.worker)
                    + "' and host offload function '" + fn.name + "'.");
            }
            String prevOff = offloadOwner.put(fn.worker, fn.name);
            if(prevOff != null){
                throw new IllegalArgumentException("Processor '" + fn.worker
                    + "' cannot host multiple offload functions ('" + prevOff + "' and '" + fn.name + "').");
            }
        }

        for(int i = 0; i < statements.size; i++){
            LStatement st = statements.get(i);
            if(st instanceof AsyncCallStatement ac){
                OffloadFunc fn = ctx.offloadFuncs.get(ac.name);
                if(fn == null){
                    throw new IllegalArgumentException("asynccall references unknown offload function '" + ac.name + "' at statement " + i + ".");
                }
                List<String> args = SugarFunctions.splitArgs(ac.arguments == null ? "" : ac.arguments);
                if(args.size() != fn.params.size()){
                    throw new IllegalArgumentException("asynccall '" + ac.name + "' expects " + fn.params.size()
                        + " argument(s), got " + args.size() + " (statement " + i + ").");
                }
            }else if(st instanceof AwaitStatement aw){
                OffloadFunc fn = ctx.offloadFuncs.get(aw.name);
                if(fn == null){
                    throw new IllegalArgumentException("await references unknown offload function '" + aw.name + "' at statement " + i + ".");
                }
                String res = aw.result == null ? "" : aw.result.trim();
                if(!fn.returnsValue && !res.isEmpty()){
                    throw new IllegalArgumentException("await '" + aw.name + "' specifies result '" + res
                        + "', but the offload function has no return value (statement " + i + ").");
                }
                if(!res.isEmpty()){
                    validateIdentifier("await", i, res, "result variable");
                }
            }
        }

        return ctx;
    }

    public static void markInvalid(Seq<LStatement> statements, boolean[] invalid){
        if(!containsConcurrency(statements)) return;
        Map<String, WorkerPool> pools = new HashMap<>();
        Map<String, String> workerOwners = new HashMap<>();
        Set<String> sharedNames = new HashSet<>();
        Set<String> residentWorkers = new HashSet<>();
        Map<String, OffloadFunc> offloads = new HashMap<>();

        for(int i = 0; i < statements.size; i++){
            LStatement st = statements.get(i);
            if(st instanceof WorkersStatement ws){
                if(!isValidUserIdent(ws.name) || pools.containsKey(ws.name)){
                    invalid[i] = true;
                    continue;
                }
                try{
                    List<String> members = parseWorkerList(ws.expr, i);
                    boolean bad = false;
                    Set<String> local = new HashSet<>();
                    for(String m : members){
                        if(!local.add(m) || workerOwners.containsKey(m)) bad = true;
                    }
                    String comm = ws.commMem == null ? "" : ws.commMem.trim();
                    if(!comm.isEmpty()) bad = true;
                    if(bad){
                        invalid[i] = true;
                    }else{
                        for(String m : members) workerOwners.put(m, ws.name);
                        pools.put(ws.name, new WorkerPool(ws.name, members, comm));
                    }
                }catch(IllegalArgumentException e){
                    invalid[i] = true;
                }
            }else if(st instanceof SharedStatement ss){
                if(!isValidUserIdent(ss.variable) || !sharedNames.add(ss.variable)){
                    invalid[i] = true;
                    continue;
                }
                String storage = ss.storage == null ? "" : ss.storage.trim();
                if(!storage.isEmpty()){
                    if(!isValidUserIdent(storage)){
                        invalid[i] = true;
                    }else{
                        try{
                            int slot = Integer.parseInt(ss.slot == null ? "" : ss.slot.trim());
                            if(slot < 0) invalid[i] = true;
                        }catch(NumberFormatException e){
                            invalid[i] = true;
                        }
                    }
                }
            }
        }

        for(int i = 0; i < statements.size; i++){
            if(statements.get(i) instanceof WorkerBeginStatement wb && isValidUserIdent(wb.target)){
                residentWorkers.add(wb.target);
            }
        }
        Set<String> seenResident = new HashSet<>();

        int depth = 0;
        int insideRestrictedEnd = -1;
        for(int i = 0; i < statements.size; i++){
            LStatement st = statements.get(i);
            if(st instanceof WorkerBeginStatement wb){
                if(depth != 0 || !isValidUserIdent(wb.target) || !seenResident.add(wb.target)
                    || workerOwners.containsKey(wb.target)){
                    invalid[i] = true;
                }
                insideRestrictedEnd = Math.max(insideRestrictedEnd, wb.destIndex);
                depth++;
            }else if(st instanceof OffloadDefStatement od){
                boolean workerBusy = residentWorkers.contains(od.worker) || workerOwners.containsKey(od.worker);
                for(OffloadFunc existing : offloads.values()){
                    if(existing.worker.equals(od.worker)){ workerBusy = true; break; }
                }
                if(depth != 0 || !isValidUserIdent(od.name) || !isValidUserIdent(od.worker)
                    || offloads.containsKey(od.name) || workerBusy){
                    invalid[i] = true;
                }else{
                    try{
                        List<String> params = parseParamList(od.params, i, od.name);
                        if(od.destIndex > i && od.destIndex < statements.size){
                            validateOffloadReturns(sliceBody(statements, i, od.destIndex), od.name, od.returnsValue, i);
                        }
                        offloads.put(od.name, new OffloadFunc(od.name, params, od.returnsValue, od.worker, 0, new Seq<>()));
                    }catch(IllegalArgumentException e){
                        invalid[i] = true;
                    }
                }
                insideRestrictedEnd = Math.max(insideRestrictedEnd, od.destIndex);
                depth++;
            }else if(st instanceof FuncDefStatement fd){
                insideRestrictedEnd = Math.max(insideRestrictedEnd, fd.destIndex);
                depth++;
            }else if(st instanceof ParallelForBeginStatement pf){
                String poolName = pf.pool == null ? "" : pf.pool.trim();
                boolean poolOk = poolName.isEmpty() ? !pools.isEmpty() : pools.containsKey(poolName);
                if(insideRestrictedEnd >= i || !isValidUserIdent(pf.variable)
                    || !isSingleToken(pf.start) || !isSingleToken(pf.end) || !poolOk){
                    invalid[i] = true;
                }else if(pf.destIndex > i && pf.destIndex < statements.size){
                    try{
                        validateParallelForSafety(sliceBody(statements, i, pf.destIndex), i);
                    }catch(IllegalArgumentException e){
                        invalid[i] = true;
                    }
                }
                depth++;
            }else if(st instanceof BeginStatement){
                depth++;
            }else if(st instanceof BlockEndStatement){
                depth = Math.max(0, depth - 1);
                if(i == insideRestrictedEnd) insideRestrictedEnd = -1;
            }
        }

        for(int i = 0; i < statements.size; i++){
            LStatement st = statements.get(i);
            if(st instanceof AsyncCallStatement ac){
                OffloadFunc fn = offloads.get(ac.name);
                if(fn == null || SugarFunctions.splitArgsLenient(ac.arguments == null ? "" : ac.arguments).size() != fn.params.size()){
                    invalid[i] = true;
                }
            }else if(st instanceof AwaitStatement aw){
                OffloadFunc fn = offloads.get(aw.name);
                String res = aw.result == null ? "" : aw.result.trim();
                if(fn == null || (!fn.returnsValue && !res.isEmpty()) || (!res.isEmpty() && !isValidUserIdent(res))){
                    invalid[i] = true;
                }
            }
        }
    }

    public static int emitParallelFor(ParallelForBeginStatement pf, int beginIndex, String prefix,
                                      CompileContext ctx, SugarFunctions.FunctionSet functions,
                                      SugarCompiler.FuncMode mode, StringBuilder out,
                                      SugarFunctions.CallIds ids, SugarCompiler.SwitchStrategy strategy,
                                      SugarCompiler.AssertEmit assertEmit){
        ParallelForSpec spec = ctx.parallelFors.get(pf);
        if(spec == null){
            throw new IllegalArgumentException("Internal error: missing pfor spec at statement " + beginIndex);
        }
        WorkerPool pool = spec.pool;
        int totalCores = pool.totalCores();
        String p = prefix + "pfor_" + spec.opId + "_";

        StringBuilder bodyBuf = new StringBuilder();
        CompileContext prev = enterContext(new CompileContext(false));
        try{
            SugarFunctions.lower(spec.body, p + "body_", functions, SugarCompiler.FuncMode.inline, bodyBuf, ids, null, strategy, assertEmit);
        }finally{
            restoreContext(prev);
        }
        rejectDirectSharedAccess(bodyBuf.toString(), ctx, "pfor at statement " + beginIndex);
        String bodyMlog = rewriteMasterMemoryShared(bodyBuf.toString(), ctx);

        List<String> captures = collectCapturedFromMlog(bodyMlog, spec.variable);

        StringBuilder workerKernel = new StringBuilder();
        workerKernel.append("set ").append(spec.variable).append(" __ls_pf_s\n");
        workerKernel.append(p).append("wloop:\n");
        workerKernel.append("jump ").append(p).append("wdone greaterThanEq ").append(spec.variable).append(" __ls_pf_e\n");
        workerKernel.append(bodyMlog);
        workerKernel.append("op add ").append(spec.variable).append(' ').append(spec.variable).append(" 1\n");
        workerKernel.append("jump ").append(p).append("wloop always x false\n");
        workerKernel.append(p).append("wdone:\n");
        String workerBody = workerKernel.toString();
        for(String worker : pool.workers){
            ctx.addDynamicKernel(worker, new KernelEntry(spec.opId, "__ls_k_pfor_" + spec.opId, workerBody));
        }

        out.append("set __ls_pf_s0 ").append(spec.startExpr).append('\n');
        out.append("set __ls_pf_e0 ").append(spec.endExpr).append('\n');
        out.append("op sub __ls_pf_len __ls_pf_e0 __ls_pf_s0\n");
        out.append("jump ").append(p).append("exit lessThanEq __ls_pf_len 0\n");
        out.append("op add __ls_pf_tmp __ls_pf_len ").append(totalCores - 1).append('\n');
        out.append("op idiv __ls_pf_step __ls_pf_tmp ").append(totalCores).append('\n');

        for(int w = 0; w < pool.workers.size(); w++){
            String worker = pool.workers.get(w);
            int tid = w + 1;
            out.append("op mul __ls_pf_off __ls_pf_step ").append(tid).append('\n');
            out.append("op add __ls_pf_ws __ls_pf_s0 __ls_pf_off\n");
            out.append("op add __ls_pf_we __ls_pf_ws __ls_pf_step\n");
            out.append("op min __ls_pf_we __ls_pf_we __ls_pf_e0\n");
            out.append("jump ").append(p).append("skip_").append(w).append(" greaterThanEq __ls_pf_ws __ls_pf_e0\n");
            for(String cap : captures){
                out.append("write ").append(cap).append(' ').append(worker).append(" \"").append(cap).append("\"\n");
            }
            out.append("write __ls_pf_ws ").append(worker).append(" \"__ls_pf_s\"\n");
            out.append("write __ls_pf_we ").append(worker).append(" \"__ls_pf_e\"\n");
            out.append("write ").append(spec.opId).append(' ').append(worker).append(" \"__ls_op\"\n");
            out.append("write 0 ").append(worker).append(" \"__ls_done\"\n");
            out.append("write 1 ").append(worker).append(" \"@counter\"\n");
            out.append(p).append("skip_").append(w).append(":\n");
        }

        out.append("set ").append(spec.variable).append(" __ls_pf_s0\n");
        out.append("op add __ls_pf_me __ls_pf_s0 __ls_pf_step\n");
        out.append("op min __ls_pf_me __ls_pf_me __ls_pf_e0\n");
        out.append(p).append("mloop:\n");
        out.append("jump ").append(p).append("join greaterThanEq ").append(spec.variable).append(" __ls_pf_me\n");
        out.append(bodyMlog);
        out.append("op add ").append(spec.variable).append(' ').append(spec.variable).append(" 1\n");
        out.append("jump ").append(p).append("mloop always x false\n");

        out.append(p).append("join:\n");
        for(int w = 0; w < pool.workers.size(); w++){
            String worker = pool.workers.get(w);
            int tid = w + 1;
            out.append("op mul __ls_pf_off __ls_pf_step ").append(tid).append('\n');
            out.append("op add __ls_pf_ws __ls_pf_s0 __ls_pf_off\n");
            out.append("jump ").append(p).append("joined_").append(w).append(" greaterThanEq __ls_pf_ws __ls_pf_e0\n");
            out.append(p).append("wait_").append(w).append(":\n");
            out.append("read __ls_pf_d ").append(worker).append(" \"__ls_done\"\n");
            out.append("jump ").append(p).append("wait_").append(w).append(" notEqual __ls_pf_d 1\n");
            out.append(p).append("joined_").append(w).append(":\n");
        }
        out.append(p).append("exit:\n");
        return pf.destIndex;
    }

    public static void emitAsyncCall(AsyncCallStatement ac, int index, CompileContext ctx, StringBuilder out){
        OffloadFunc fn = ctx.offloadFuncs.get(ac.name);
        if(fn == null){
            throw new IllegalArgumentException("asynccall references unknown offload function '" + ac.name + "' at statement " + index + ".");
        }
        List<String> args = SugarFunctions.splitArgs(ac.arguments == null ? "" : ac.arguments);
        for(int a = 0; a < fn.params.size(); a++){
            String rawArg = args.get(a).trim();
            String valueToken;
            if(isSingleToken(rawArg)){
                valueToken = rawArg;
            }else{
                String tmp = "__ls_ac_arg_" + a;
                List<ExprCompiler.Line> compiled = ExprCompiler.compile(tmp, rawArg);
                for(ExprCompiler.Line line : compiled){
                    out.append(line.toText()).append('\n');
                }
                valueToken = tmp;
            }
            out.append("write ").append(valueToken).append(' ').append(fn.worker)
                .append(" \"").append(fn.params.get(a)).append("\"\n");
        }
        out.append("write ").append(fn.opId).append(' ').append(fn.worker).append(" \"__ls_op\"\n");
        out.append("write 0 ").append(fn.worker).append(" \"__ls_done\"\n");
        out.append("write 1 ").append(fn.worker).append(" \"@counter\"\n");
    }

    public static void emitAwait(AwaitStatement aw, int index, String prefix, CompileContext ctx, StringBuilder out){
        OffloadFunc fn = ctx.offloadFuncs.get(aw.name);
        if(fn == null){
            throw new IllegalArgumentException("await references unknown offload function '" + aw.name + "' at statement " + index + ".");
        }
        String waitLabel = prefix + "await_" + index;
        out.append(waitLabel).append(":\n");
        out.append("read __ls_aw_d ").append(fn.worker).append(" \"__ls_done\"\n");
        out.append("jump ").append(waitLabel).append(" notEqual __ls_aw_d 1\n");
        if(fn.returnsValue && aw.result != null && !aw.result.trim().isEmpty()){
            out.append("read ").append(aw.result.trim()).append(' ').append(fn.worker).append(" \"__ls_ret\"\n");
        }
    }

    public static void emitMasterSharedPreamble(CompileContext ctx, StringBuilder out){
        if(ctx.residentWorkers.isEmpty() || ctx.sharedVars.isEmpty()) return;
        boolean hasDirectShared = false;
        for(SharedVar sv : ctx.sharedVars.values()){
            if(!sv.isMemoryBacked()){
                hasDirectShared = true;
                break;
            }
        }
        if(!hasDirectShared) return;
        for(SharedVar sv : ctx.sharedVars.values()){
            if(!sv.isMemoryBacked()){
                out.append("set ").append(sv.name).append(' ').append(sv.name).append('\n');
            }
        }
        for(String worker : ctx.residentWorkers.keySet()){
            out.append("write @this ").append(worker).append(" \"__ls_master\"\n");
        }
    }

    private static void rejectDirectSharedAccess(String lowered, CompileContext ctx, String contextLabel){
        if(ctx == null || ctx.sharedVars.isEmpty() || lowered == null || lowered.isEmpty()) return;
        Set<String> directNames = new HashSet<>();
        for(SharedVar sv : ctx.sharedVars.values()){
            if(!sv.isMemoryBacked()) directNames.add(sv.name);
        }
        if(directNames.isEmpty()) return;
        String[] lines = lowered.split("\n");
        for(String rawLine : lines){
            String line = rawLine.trim();
            if(line.isEmpty() || line.startsWith("#") || line.endsWith(":")) continue;
            List<String> toks = tokenizeMlogLine(line);
            if(toks.size() < 2) continue;
            String op = toks.get(0);
            int startIdx = (op.equals("op") || op.equals("jump") || op.equals("draw") || op.equals("ucontrol") || op.equals("control") || op.equals("radar") || op.equals("uradar") || op.equals("ulocate")) ? 2 : 1;
            for(int i = startIdx; i < toks.size(); i++){
                String tok = toks.get(i);
                if(directNames.contains(tok)){
                    throw new IllegalArgumentException("Direct shared variable '" + tok + "' (without a memory block) cannot be used inside " + contextLabel + "; bind it to a memory block (e.g. cell1) or use a resident worker block.");
                }
            }
        }
    }

    public static String rewriteMasterMemoryShared(String lowered, CompileContext ctx){
        if(ctx == null || !ctx.hasMemoryBackedSharedVars()) return lowered;
        Map<String, SharedVar> memOnly = new LinkedHashMap<>();
        for(Map.Entry<String, SharedVar> e : ctx.sharedVars.entrySet()){
            if(e.getValue().isMemoryBacked()) memOnly.put(e.getKey(), e.getValue());
        }
        return rewriteSharedAccess(lowered, memOnly);
    }

    public static Map<String, String> buildWorkerPrograms(CompileContext ctx,
                                                          SugarFunctions.FunctionSet functions,
                                                          SugarCompiler.FuncMode mode,
                                                          SugarCompiler.SwitchStrategy strategy,
                                                          SugarCompiler.AssertEmit assertEmit,
                                                          boolean privileged){
        Map<String, String> result = new LinkedHashMap<>();
        int limit = InstructionBudget.vanillaLimit();

        CompileContext prev = enterContext(new CompileContext(false));
        try{
            for(Map.Entry<String, Seq<LStatement>> entry : ctx.residentWorkers.entrySet()){
                String workerName = entry.getKey();
                Seq<LStatement> body = entry.getValue();
                StringBuilder out = new StringBuilder();
                out.append(WORKER_HEADER_PREFIX).append("role=thread target=").append(workerName).append('\n');
                if(!ctx.sharedVars.isEmpty()){
                    boolean needsMaster = false;
                    for(SharedVar sv : ctx.sharedVars.values()){
                        if(!sv.isMemoryBacked()){ needsMaster = true; break; }
                    }
                    if(needsMaster){
                        out.append("__ls_wait_master:\n");
                        out.append("jump __ls_wait_master equal __ls_master null\n");
                    }
                }
                StringBuilder raw = new StringBuilder();
                SugarFunctions.CallIds ids = new SugarFunctions.CallIds();
                SugarFunctions.lower(body, "w_" + workerName + "_", functions, SugarCompiler.FuncMode.inline, raw, ids, null, strategy, assertEmit);
                String lowered = rewriteSharedAccess(raw.toString(), ctx.sharedVars);
                out.append(SugarCompiler.threadAlwaysJumpTargets(lowered));
                String code = out.toString();
                validateWorkerBudget(workerName, code, limit);
                result.put(workerName, code);
            }

            for(OffloadFunc fn : ctx.offloadFuncs.values()){
                StringBuilder raw = new StringBuilder();
                SugarFunctions.CallIds ids = new SugarFunctions.CallIds();
                SugarFunctions.lower(fn.body, "off_" + fn.name + "_", functions, SugarCompiler.FuncMode.inline, raw, ids, fn.name, strategy, assertEmit);
                rejectDirectSharedAccess(raw.toString(), ctx, "offloaddef '" + fn.name + "'");
                String sharedRewritten = rewriteMasterMemoryShared(raw.toString(), ctx);
                String lowered = rewriteOffloadReturns(sharedRewritten, fn.name, fn.returnsValue);
                ctx.addDynamicKernel(fn.worker, new KernelEntry(fn.opId, "__ls_k_off_" + fn.name, lowered));
            }
        }finally{
            restoreContext(prev);
        }

        Set<String> kernelWorkers = new LinkedHashSet<>(ctx.dynamicKernels.keySet());
        WorkerPool dataPool = ctx.defaultDataPool();
        if(dataPool != null && !ctx.requestedDataOps.isEmpty()){
            kernelWorkers.addAll(dataPool.workers);
        }

        for(String workerName : kernelWorkers){
            List<KernelEntry> entries = new ArrayList<>();
            if(dataPool != null && dataPool.workers.contains(workerName) && !ctx.requestedDataOps.isEmpty()){
                for(int opId : ctx.requestedDataOps){
                    String kernelBody = logicsugar.assist.expr.ParallelDataIntrinsics.workerKernelForOp(opId);
                    if(kernelBody != null){
                        entries.add(new KernelEntry(opId, "__ls_k_data_" + opId, kernelBody));
                    }
                }
            }
            List<KernelEntry> dyn = ctx.dynamicKernels.get(workerName);
            if(dyn != null) entries.addAll(dyn);
            if(entries.isEmpty()) continue;

            String code = assembleWorkerKernel(workerName, entries);
            validateWorkerBudget(workerName, code, limit);
            result.put(workerName, code);
        }

        return result;
    }

    private static String assembleWorkerKernel(String workerName, List<KernelEntry> entries){
        StringBuilder sb = new StringBuilder();
        sb.append(WORKER_HEADER_PREFIX).append("role=kernel target=").append(workerName).append('\n');
        sb.append("__ls_idle:\n");
        sb.append("stop\n");
        sb.append("__ls_dispatch:\n");
        for(KernelEntry e : entries){
            sb.append("jump ").append(e.label).append(" equal __ls_op ").append(e.opId).append('\n');
        }
        sb.append("set __ls_done 1\n");
        sb.append("jump __ls_idle always x false\n");
        for(KernelEntry e : entries){
            sb.append(e.label).append(":\n");
            sb.append(e.loweredBody);
            if(!e.loweredBody.endsWith("\n")) sb.append('\n');
            sb.append("set __ls_op 0\n");
            sb.append("set __ls_done 1\n");
            sb.append("jump __ls_idle always x false\n");
        }
        return SugarCompiler.threadAlwaysJumpTargets(sb.toString());
    }

    public static List<String> deployWorkers(LogicBuild master, CompileBundle bundle, Runnable onMasterReady){
        List<String> warnings = new ArrayList<>();
        if(master == null || bundle == null || !bundle.hasWorkers()){
            if(onMasterReady != null) onMasterReady.run();
            return warnings;
        }

        boolean netActive = Vars.net != null && Vars.net.active();
        List<LogicBuild> targets = new ArrayList<>();
        List<byte[]> payloads = new ArrayList<>();

        for(Map.Entry<String, String> entry : bundle.workerCodes.entrySet()){
            String linkName = entry.getKey();
            String workerCode = entry.getValue();
            Building linked = master.optionalLink(linkName);
            if(!(linked instanceof LogicBuild worker) || !worker.isValid()){
                warnings.add("Worker '" + linkName + "' is not linked to this processor (code compiled but not deployed).");
                continue;
            }
            if(worker == master){
                warnings.add("Worker '" + linkName + "' resolves to the master processor itself; skipped.");
                continue;
            }
            if(worker.team != master.team){
                warnings.add("Worker '" + linkName + "' belongs to a different team; skipped.");
                continue;
            }
            if(worker.block.privileged && !master.block.privileged){
                warnings.add("Worker '" + linkName + "' is a privileged world processor; skipped.");
                continue;
            }
            if(netActive && Vars.player != null && !Units.canInteract(Vars.player, worker)){
                warnings.add("Worker '" + linkName + "' is outside your multiplayer interaction range; move closer and re-save.");
                continue;
            }

            byte[] compressed = LogicBlock.compress(workerCode, worker.relativeConnections());
            if(compressed.length > MAX_COMPRESSED_BYTES){
                warnings.add("Worker '" + linkName + "' compressed code exceeds " + MAX_COMPRESSED_BYTES + " bytes (" + compressed.length + ").");
                continue;
            }
            targets.add(worker);
            payloads.add(compressed);
        }

        if(netActive){
            for(int i = 0; i < targets.size(); i++){
                final LogicBuild target = targets.get(i);
                final byte[] payload = payloads.get(i);
                Time.run(i * 3f, () -> {
                    if(target.isValid() && (Vars.player == null || Units.canInteract(Vars.player, target))){
                        target.configure(payload);
                    }
                });
            }
            if(onMasterReady != null){
                Time.run(targets.size() * 3f + 2f, () -> {
                    if(master.isValid()) onMasterReady.run();
                });
            }
        }else{
            for(int i = 0; i < targets.size(); i++){
                targets.get(i).configure(payloads.get(i));
            }
            if(onMasterReady != null) onMasterReady.run();
        }
        return warnings;
    }

    private static void validateWorkerBudget(String workerName, String code, int limit){
        int count = countMlogInstructions(code);
        if(count > limit){
            throw new IllegalArgumentException("Compiled worker '" + workerName + "' has " + count
                + " instructions; maximum is " + limit + ".");
        }
        int jumps = countMlogLabels(code);
        if(jumps > 500){
            throw new IllegalArgumentException("Compiled worker '" + workerName + "' has " + jumps
                + " jump locations; vanilla parsers allow at most 500.");
        }
        try{
            byte[] bytes = LogicBlock.compress(code, new Seq<>());
            if(bytes.length > MAX_COMPRESSED_BYTES){
                throw new IllegalArgumentException("Compiled worker '" + workerName + "' compressed size is "
                    + bytes.length + " bytes; maximum is " + MAX_COMPRESSED_BYTES + ".");
            }
        }catch(IllegalArgumentException e){
            throw e;
        }catch(Throwable ignored){
        }
    }

    private static int countMlogInstructions(String code){
        int count = 0;
        for(String line : code.split("\n")){
            String t = line.trim();
            if(t.isEmpty() || t.startsWith("#") || t.endsWith(":")) continue;
            count++;
        }
        return count;
    }

    private static int countMlogLabels(String code){
        int count = 0;
        for(String line : code.split("\n")){
            String t = line.trim();
            if(t.endsWith(":")) count++;
        }
        return count;
    }

    private static WorkerPool resolvePool(CompileContext ctx, String poolName, int index){
        String name = poolName == null ? "" : poolName.trim();
        if(name.isEmpty()){
            WorkerPool def = ctx.defaultDataPool();
            if(def != null) return def;
            if(!ctx.pools.isEmpty()) return ctx.pools.values().iterator().next();
            throw new IllegalArgumentException("pfor at statement " + index + " requires a declared workers pool.");
        }
        WorkerPool pool = ctx.pools.get(name);
        if(pool == null){
            throw new IllegalArgumentException("pfor at statement " + index + " references undeclared workers pool '" + name + "'.");
        }
        return pool;
    }

    private static Seq<LStatement> sliceBody(Seq<LStatement> statements, int beginIndex, int endIndex){
        if(endIndex <= beginIndex || endIndex >= statements.size){
            throw new IllegalArgumentException("Unmatched concurrency block at statement " + beginIndex + ".");
        }
        int base = beginIndex + 1;
        Seq<LStatement> body = new Seq<>(endIndex - base);
        for(int j = base; j < endIndex; j++){
            LStatement st = statements.get(j);
            if(st instanceof LStatements.JumpStatement jump && jump.destIndex >= base && jump.destIndex <= endIndex){
                LStatement copy = st.copy();
                if(copy instanceof LStatements.JumpStatement jc){
                    jc.destIndex = jump.destIndex - base;
                }
                body.add(copy);
            }else if(st instanceof LStatements.JumpStatement jump){
                throw new IllegalArgumentException("Raw jump inside worker/pfor/offload block cannot target outside the block (destIndex=" + jump.destIndex + ").");
            }else{
                body.add(st);
            }
        }
        SugarCompiler.recomputeBlockDests(body);
        return body;
    }

    private static void rejectNestedConcurrency(Seq<LStatement> body, String kind, int outerIndex){
        for(int i = 0; i < body.size; i++){
            LStatement st = body.get(i);
            if(st instanceof WorkerBeginStatement || st instanceof OffloadDefStatement
                || st instanceof ParallelForBeginStatement || st instanceof WorkersStatement
                || st instanceof FuncDefStatement){
                throw new IllegalArgumentException("Cannot nest concurrency or funcdef block inside " + kind + " (outer statement " + outerIndex + ").");
            }
        }
    }

    private static void validateParallelForSafety(Seq<LStatement> body, int pforIndex){
        boolean hasDraw = false, hasDrawFlush = false;
        boolean hasPrint = false, hasPrintFlush = false;
        for(int i = 0; i < body.size; i++){
            LStatement st = body.get(i);
            if(st instanceof WorkerBeginStatement || st instanceof OffloadDefStatement
                || st instanceof ParallelForBeginStatement || st instanceof FuncDefStatement){
                throw new IllegalArgumentException("pfor at statement " + pforIndex + " cannot contain nested concurrency or funcdef blocks.");
            }
            if(st instanceof UnitBindStatement || st instanceof UnitNextStatement
                || st instanceof UnitForBeginStatement || st instanceof UnitFreeStatement){
                throw new IllegalArgumentException("pfor at statement " + pforIndex + " cannot use unit control statements (per-processor @unit state).");
            }
            if(st instanceof DataCallStatement dc){
                String op = dc.canonicalOperation().toLowerCase(Locale.ROOT);
                if(UNSAFE_PARALLEL_DATA_OPS.contains(op)){
                    throw new IllegalArgumentException("pfor at statement " + pforIndex + " cannot mutate non-thread-safe container via '" + op + "'.");
                }
            }
            StringBuilder sb = new StringBuilder();
            st.write(sb);
            String line = sb.toString().trim();
            if(line.startsWith("ubind ") || line.startsWith("ucontrol ") || line.startsWith("ulocate ")){
                throw new IllegalArgumentException("pfor at statement " + pforIndex + " cannot use unit instructions (per-processor @unit state).");
            }
            if(line.startsWith("draw ")) hasDraw = true;
            if(line.startsWith("drawflush ")) hasDrawFlush = true;
            if(st instanceof SugarStatements.PrintFmtStatement || line.startsWith("print ")) hasPrint = true;
            if(line.startsWith("printflush ")) hasPrintFlush = true;
        }
        if(hasDraw && !hasDrawFlush){
            throw new IllegalArgumentException("pfor at statement " + pforIndex + " has draw without matching drawflush inside the loop body.");
        }
        if(hasPrint && !hasPrintFlush){
            throw new IllegalArgumentException("pfor at statement " + pforIndex + " has print without matching printflush inside the loop body.");
        }
    }

    private static List<String> collectCapturedFromMlog(String loweredMlog, String loopVar){
        Set<String> captures = new LinkedHashSet<>();
        Set<String> labels = new HashSet<>();
        for(String line : loweredMlog.split("\n")){
            String t = line.trim();
            if(t.endsWith(":")) labels.add(t.substring(0, t.length() - 1));
        }
        for(String line : loweredMlog.split("\n")){
            String t = line.trim();
            if(t.isEmpty() || t.startsWith("#") || t.endsWith(":")) continue;
            List<String> toks = tokenizeMlogLine(t);
            if(toks.isEmpty()) continue;
            String op = toks.get(0);
            if(op.equals("jump") && toks.size() >= 3 && "always".equals(toks.get(2))) continue;
            int startIdx = op.equals("jump") ? 3
                : (op.equals("op") || op.equals("draw") || op.equals("control") || op.equals("select") ? 2 : 1);
            int[] writeSlots = writeDestIndices(op);
            for(int k = startIdx; k < toks.size(); k++){
                if(isWriteSlot(writeSlots, k)) continue;
                String tok = toks.get(k);
                if(tok.isEmpty() || tok.startsWith("\"") || labels.contains(tok)) continue;
                maybeAddCapture(tok, loopVar, captures);
            }
            if(op.equals("write") && toks.size() >= 3){
                maybeAddCapture(toks.get(2), loopVar, captures);
            }else if((op.equals("drawflush") || op.equals("printflush")) && toks.size() >= 2){
                maybeAddCapture(toks.get(1), loopVar, captures);
            }
        }
        return new ArrayList<>(captures);
    }

    private static void maybeAddCapture(String token, String loopVar, Set<String> captures){
        if(token.isEmpty() || token.equals(loopVar)) return;
        if(token.startsWith("@") || token.startsWith("__ls_") || isExprTemp(token)) return;
        if(token.equals("true") || token.equals("false") || token.equals("null")) return;
        char first = token.charAt(0);
        if((first >= '0' && first <= '9') || first == '-' || first == '.') return;
        if(MLOG_KEYWORDS.contains(token)) return;
        captures.add(token);
    }

    private static final Set<String> MLOG_KEYWORDS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "read", "write", "draw", "print", "drawflush", "printflush", "getlink", "control",
        "radar", "sensor", "set", "op", "lookup", "packcolor", "wait", "stop", "end", "jump",
        "ubind", "ucontrol", "uradar", "ulocate", "select",
        "add", "sub", "mul", "div", "idiv", "mod", "emod", "pow", "equal", "notEqual",
        "land", "lessThan", "lessThanEq", "greaterThan", "greaterThanEq", "strictEqual",
        "shl", "shr", "ushr", "or", "and", "xor", "not", "max", "min", "angle", "angleDiff",
        "len", "noise", "abs", "sign", "log", "log10", "floor", "ceil", "round", "sqrt",
        "rand", "sin", "cos", "tan", "asin", "acos", "atan", "always",
        "clear", "color", "col", "stroke", "line", "rect", "lineRect", "poly", "linePoly",
        "triangle", "image", "enabled", "shoot", "shootp", "config",
        "any", "enemy", "ally", "player", "attacker", "flying", "boss", "ground",
        "distance", "health", "shield", "armor", "maxHealth", "item", "block", "unit", "liquid"
    )));

    private static String rewriteOffloadReturns(String lowered, String funcName, boolean returnsValue){
        String inlineRetLabel = "__ls_off_" + funcName + "_ret";
        String inlineExitLabel = "__ls_off_" + funcName + "_exit";
        String normalExitLabel = "__ls_func_" + funcName + "_exit";
        String normalRetVar = "__ls_func_" + funcName + "_ret";
        String resultVar = "__ls_func_" + funcName + "_result";
        String doneLabel = "__ls_off_done_" + funcName;

        StringBuilder out = new StringBuilder();
        for(String line : lowered.split("\n")){
            String trimmed = line.trim();
            if(trimmed.equals("set @counter " + normalRetVar)){
                out.append("jump ").append(doneLabel).append(" always x false\n");
            }else if(trimmed.startsWith("jump " + inlineRetLabel + " ")){
                out.append("jump ").append(doneLabel).append(trimmed.substring(("jump " + inlineRetLabel).length())).append('\n');
            }else if(trimmed.startsWith("jump " + inlineExitLabel + " ")){
                out.append("jump ").append(doneLabel).append(trimmed.substring(("jump " + inlineExitLabel).length())).append('\n');
            }else if(trimmed.startsWith("jump " + normalExitLabel + " ")){
                out.append("jump ").append(doneLabel).append(trimmed.substring(("jump " + normalExitLabel).length())).append('\n');
            }else{
                out.append(line).append('\n');
            }
        }
        out.append(doneLabel).append(":\n");
        if(returnsValue){
            out.append("set __ls_ret ").append(resultVar).append('\n');
        }
        return out.toString();
    }

    private static String rewriteSharedAccess(String lowered, Map<String, SharedVar> sharedVars){
        if(sharedVars.isEmpty()) return lowered;
        StringBuilder out = new StringBuilder();
        for(String line : lowered.split("\n")){
            String trimmed = line.trim();
            if(trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.endsWith(":")){
                out.append(line).append('\n');
                continue;
            }
            List<String> parts = tokenizeMlogLine(trimmed);
            if(parts.isEmpty()){
                out.append(line).append('\n');
                continue;
            }
            String op = parts.get(0);
            if(op.equals("jump") && parts.size() >= 3 && "always".equals(parts.get(2))){
                out.append(line).append('\n');
                continue;
            }
            int[] writeSlots = writeDestIndices(op);
            List<int[]> writtenSlots = new ArrayList<>();
            List<SharedVar> writtenVars = new ArrayList<>();
            for(int slot : writeSlots){
                if(slot > 0 && slot < parts.size()){
                    SharedVar sv = sharedVars.get(parts.get(slot));
                    if(sv != null){
                        writtenSlots.add(new int[]{slot});
                        writtenVars.add(sv);
                    }
                }
            }

            int readStart = op.equals("jump") ? 3 : ((op.equals("op") || op.equals("draw") || op.equals("control") || op.equals("ucontrol") || op.equals("lookup") || op.equals("select")) ? 2 : 1);
            Set<String> loaded = new HashSet<>();
            for(int k = readStart; k < parts.size(); k++){
                if(isWriteSlot(writeSlots, k)) continue;
                String tok = parts.get(k);
                if(tok.startsWith("\"")) continue;
                if(sharedVars.containsKey(tok) && loaded.add(tok)){
                    emitSharedRead(sharedVars.get(tok), out);
                }
            }

            if(!writtenVars.isEmpty()){
                if(op.equals("set") && parts.size() >= 3 && writtenVars.size() == 1){
                    emitSharedWrite(writtenVars.get(0), parts.get(2), out);
                }else{
                    Map<Integer, String> slotTmp = new LinkedHashMap<>();
                    for(int w = 0; w < writtenSlots.size(); w++){
                        int slot = writtenSlots.get(w)[0];
                        slotTmp.put(slot, writtenSlots.size() == 1 ? "__ls_sh_tmp" : ("__ls_sh_tmp_" + w));
                    }
                    StringBuilder rewritten = new StringBuilder();
                    for(int k = 0; k < parts.size(); k++){
                        if(k > 0) rewritten.append(' ');
                        String tmp = slotTmp.get(k);
                        rewritten.append(tmp != null ? tmp : parts.get(k));
                    }
                    out.append(rewritten).append('\n');
                    for(int w = 0; w < writtenSlots.size(); w++){
                        emitSharedWrite(writtenVars.get(w), slotTmp.get(writtenSlots.get(w)[0]), out);
                    }
                }
            }else{
                out.append(line).append('\n');
            }
        }
        return out.toString();
    }

    private static final int[] NO_WRITE_SLOTS = new int[0];
    private static final int[] WRITE_SLOT_1 = new int[]{1};
    private static final int[] WRITE_SLOT_2 = new int[]{2};
    private static final int[] WRITE_SLOT_7 = new int[]{7};
    private static final int[] WRITE_SLOTS_ULOCATE = new int[]{5, 6, 7, 8};

    private static int[] writeDestIndices(String op){
        switch(op){
            case "set":
            case "read":
            case "sensor":
            case "getlink":
            case "packcolor":
            case "select":
                return WRITE_SLOT_1;
            case "op":
            case "lookup":
                return WRITE_SLOT_2;
            case "radar":
            case "uradar":
                return WRITE_SLOT_7;
            case "ulocate":
                return WRITE_SLOTS_ULOCATE;
            default:
                return NO_WRITE_SLOTS;
        }
    }

    private static boolean isWriteSlot(int[] slots, int idx){
        for(int s : slots){
            if(s == idx) return true;
        }
        return false;
    }

    private static void validateOffloadReturns(Seq<LStatement> body, String funcName, boolean returnsValue, int stmtIdx){
        boolean hasValueReturn = false;
        for(LStatement st : body){
            if(st instanceof SugarStatements.ReturnStatement ret){
                boolean hasExpr = ret.expr != null && !ret.expr.trim().isEmpty();
                if(returnsValue){
                    if(hasExpr) hasValueReturn = true;
                    else throw new IllegalArgumentException("offloaddef '" + funcName + "' at statement " + stmtIdx
                        + " declares value return but contains a bare return without an expression.");
                }else if(hasExpr){
                    throw new IllegalArgumentException("offloaddef '" + funcName + "' at statement " + stmtIdx
                        + " is void and cannot return a value.");
                }
            }
        }
        if(returnsValue && !hasValueReturn){
            throw new IllegalArgumentException("offloaddef '" + funcName + "' at statement " + stmtIdx
                + " declares value return but has no return statement.");
        }
    }

    private static List<String> tokenizeMlogLine(String line){
        List<String> tokens = new ArrayList<>();
        int n = line.length();
        int i = 0;
        while(i < n){
            while(i < n && Character.isWhitespace(line.charAt(i))) i++;
            if(i >= n) break;
            if(line.charAt(i) == '"'){
                int start = i++;
                while(i < n){
                    char c = line.charAt(i);
                    if(c == '\\' && i + 1 < n){
                        i += 2;
                        continue;
                    }
                    if(c == '"'){
                        i++;
                        break;
                    }
                    i++;
                }
                tokens.add(line.substring(start, i));
            }else{
                int start = i;
                while(i < n && !Character.isWhitespace(line.charAt(i))) i++;
                tokens.add(line.substring(start, i));
            }
        }
        return tokens;
    }

    private static void emitSharedRead(SharedVar sv, StringBuilder out){
        if(sv.isMemoryBacked()){
            out.append("read ").append(sv.name).append(' ').append(sv.storage).append(' ').append(sv.slot).append('\n');
        }else{
            out.append("read ").append(sv.name).append(" __ls_master \"").append(sv.name).append("\"\n");
        }
    }

    private static void emitSharedWrite(SharedVar sv, String valueToken, StringBuilder out){
        if(sv.isMemoryBacked()){
            out.append("write ").append(valueToken).append(' ').append(sv.storage).append(' ').append(sv.slot).append('\n');
        }else{
            out.append("write ").append(valueToken).append(" __ls_master \"").append(sv.name).append("\"\n");
        }
    }

    public static List<String> parseWorkerList(String expr, int statementIndex){
        String text = expr == null ? "" : expr.trim();
        if(text.isEmpty()){
            throw new IllegalArgumentException("workers at statement " + statementIndex
                + " requires processor names joined by +, like processor1 + processor2.");
        }
        String[] parts = text.split("\\+", -1);
        List<String> members = new ArrayList<>(parts.length);
        for(String part : parts){
            String raw = part.trim();
            if(!isValidUserIdent(raw)){
                throw new IllegalArgumentException("Invalid worker processor name '" + raw + "' at statement " + statementIndex + ".");
            }
            members.add(raw);
        }
        return members;
    }

    private static List<String> parseParamList(String paramsText, int index, String funcName){
        String trimmed = paramsText == null ? "" : paramsText.trim();
        if(trimmed.isEmpty()) return Collections.emptyList();
        String[] parts = trimmed.split(",", -1);
        List<String> params = new ArrayList<>(parts.length);
        Set<String> seen = new HashSet<>();
        for(String raw : parts){
            String p = raw.trim();
            if(!isValidUserIdent(p)){
                throw new IllegalArgumentException("Invalid parameter '" + p + "' in offload function '" + funcName + "' at statement " + index + ".");
            }
            if(!seen.add(p)){
                throw new IllegalArgumentException("Duplicate parameter '" + p + "' in offload function '" + funcName + "' at statement " + index + ".");
            }
            params.add(p);
        }
        return params;
    }

    private static void validateIdentifier(String card, int index, String value, String role){
        if(!isValidUserIdent(value)){
            throw new IllegalArgumentException(card + " at statement " + index + " has invalid " + role + " '" + value + "'.");
        }
    }

    private static boolean isValidUserIdent(String value){
        if(value == null || value.isEmpty()) return false;
        if(value.startsWith(SugarFunctions.reservedPrefix)) return false;
        return LiteralParse.isIdentifier(value);
    }

    private static boolean isExprTemp(String token){
        if(token.length() < 2 || token.charAt(0) != '_') return false;
        for(int i = 1; i < token.length(); i++){
            char c = token.charAt(i);
            if(c < '0' || c > '9') return false;
        }
        return true;
    }

    private static boolean isSingleToken(String value){
        if(value == null) return false;
        String t = value.trim();
        if(t.isEmpty()) return false;
        for(int i = 0; i < t.length(); i++){
            if(Character.isWhitespace(t.charAt(i))) return false;
        }
        return true;
    }
}

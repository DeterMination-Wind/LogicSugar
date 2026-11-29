package logicsugar.assist.expr;

import mindustry.logic.SugarMultiThread;
import mindustry.logic.SugarMultiThread.CompileContext;
import mindustry.logic.SugarMultiThread.WorkerPool;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Automatic multi-processor acceleration for built-in data-structure bulk operations.
 *
 * <p>Activated transparently whenever a program declares a {@code workers} pool and
 * {@link SugarMultiThread#autoDataParallelEnabled()} is true, for arrays/matrices whose
 * compile-time {@code size} meets the parallelism threshold:</p>
 * <ul>
 *   <li>{@code array_sort} / {@code array_sort_desc} ({@code size >= 16}):
 *       in-place parallel Shell sort using the Ciura gap sequence
 *       ({@code 1, 4, 10, 23, 57, 132, 301, 701, 1750}). Within each {@code gap} pass,
 *       residue classes {@code r % P == tid} are 100% memory-disjoint across all
 *       {@code P = workers + 1} cores, requiring zero auxiliary memory.</li>
 *   <li>{@code array_sum} / {@code array_avg} / {@code array_min} / {@code array_max} /
 *       {@code array_count} / {@code array_fill} / {@code array_copy} / {@code array_replace} /
 *       {@code array_reverse} / {@code array_find} ({@code size >= 32}):
 *       static chunk Map-Reduce across {@code P = workers + 1} cores.</li>
 * </ul>
 *
 * <p><b>Backward compatibility:</b> existing single-core {@code __ls_builtin_arr*} bodies
 * in {@link ArrayBulkIntrinsics} are never modified; parallel versions use distinct
 * {@code __ls_builtin_par_*} names so old saves keep byte-identical {@code verifyRestore}.</p>
 */
public final class ParallelDataIntrinsics{
    private ParallelDataIntrinsics(){}

    public static final String PAR_SORT = "__ls_builtin_par_arrsort";
    public static final String PAR_SUM = "__ls_builtin_par_arrsum";
    public static final String PAR_AVG = "__ls_builtin_par_arravg";
    public static final String PAR_MIN = "__ls_builtin_par_arrmin";
    public static final String PAR_MAX = "__ls_builtin_par_arrmax";
    public static final String PAR_COUNT = "__ls_builtin_par_arrcount";
    public static final String PAR_FILL = "__ls_builtin_par_arrfill";
    public static final String PAR_COPY = "__ls_builtin_par_arrcopy";
    public static final String PAR_REPLACE = "__ls_builtin_par_arrrepl";
    public static final String PAR_REVERSE = "__ls_builtin_par_arrrev";
    public static final String PAR_FIND = "__ls_builtin_par_arrfind";

    public static String parallelBuiltinName(String canonicalOp, int size){
        CompileContext ctx = SugarMultiThread.activeContext();
        if(ctx == null || ctx.defaultDataPool() == null) return null;
        return switch(canonicalOp){
            case "array_sort", "array_sort_desc" -> size >= SugarMultiThread.SORT_PARALLEL_THRESHOLD ? PAR_SORT : null;
            case "array_sum" -> size >= SugarMultiThread.BULK_PARALLEL_THRESHOLD ? PAR_SUM : null;
            case "array_avg" -> size >= SugarMultiThread.BULK_PARALLEL_THRESHOLD ? PAR_AVG : null;
            case "array_min" -> size >= SugarMultiThread.BULK_PARALLEL_THRESHOLD ? PAR_MIN : null;
            case "array_max" -> size >= SugarMultiThread.BULK_PARALLEL_THRESHOLD ? PAR_MAX : null;
            case "array_count" -> size >= SugarMultiThread.BULK_PARALLEL_THRESHOLD ? PAR_COUNT : null;
            case "array_fill" -> size >= SugarMultiThread.BULK_PARALLEL_THRESHOLD ? PAR_FILL : null;
            case "array_copy" -> size >= SugarMultiThread.BULK_PARALLEL_THRESHOLD ? PAR_COPY : null;
            case "array_replace" -> size >= SugarMultiThread.BULK_PARALLEL_THRESHOLD ? PAR_REPLACE : null;
            case "array_reverse" -> size >= SugarMultiThread.BULK_PARALLEL_THRESHOLD ? PAR_REVERSE : null;
            case "array_find" -> size >= SugarMultiThread.BULK_PARALLEL_THRESHOLD ? PAR_FIND : null;
            default -> null;
        };
    }

    public static int opIdOf(String canonicalOp){
        return switch(canonicalOp){
            case "array_sort", "array_sort_desc" -> SugarMultiThread.OP_SHELL_PASS;
            case "array_sum", "array_avg" -> SugarMultiThread.OP_SUM;
            case "array_min" -> SugarMultiThread.OP_MIN;
            case "array_max" -> SugarMultiThread.OP_MAX;
            case "array_count" -> SugarMultiThread.OP_COUNT;
            case "array_fill" -> SugarMultiThread.OP_FILL;
            case "array_copy" -> SugarMultiThread.OP_COPY;
            case "array_replace" -> SugarMultiThread.OP_REPLACE;
            case "array_reverse" -> SugarMultiThread.OP_REVERSE;
            case "array_find" -> SugarMultiThread.OP_FIND;
            default -> 0;
        };
    }

    public static List<String> extraCallees(String canonicalOp){
        CompileContext ctx = SugarMultiThread.activeContext();
        if(ctx == null || ctx.defaultDataPool() == null) return Collections.emptyList();
        String name = switch(canonicalOp){
            case "array_sort", "array_sort_desc" -> PAR_SORT;
            case "array_sum" -> PAR_SUM;
            case "array_avg" -> PAR_AVG;
            case "array_min" -> PAR_MIN;
            case "array_max" -> PAR_MAX;
            case "array_count" -> PAR_COUNT;
            case "array_fill" -> PAR_FILL;
            case "array_copy" -> PAR_COPY;
            case "array_replace" -> PAR_REPLACE;
            case "array_reverse" -> PAR_REVERSE;
            case "array_find" -> PAR_FIND;
            default -> null;
        };
        return name == null ? Collections.emptyList() : Collections.singletonList(name);
    }

    public static void markOpRequested(String canonicalOp){
        CompileContext ctx = SugarMultiThread.activeContext();
        if(ctx == null) return;
        int opId = opIdOf(canonicalOp);
        if(opId > 0) ctx.requestDataOp(opId);
    }

    public static List<String> builtinSugar(CompileContext ctx){
        if(ctx == null || ctx.defaultDataPool() == null) return Collections.emptyList();
        WorkerPool pool = ctx.defaultDataPool();
        List<String> list = new ArrayList<>(11);
        list.add(buildMasterParSort(pool));
        list.add(buildMasterParReduce(PAR_SUM, SugarMultiThread.OP_SUM, pool, "add", false));
        list.add(buildMasterParReduce(PAR_AVG, SugarMultiThread.OP_SUM, pool, "add", true));
        list.add(buildMasterParExtreme(PAR_MIN, SugarMultiThread.OP_MIN, pool, "min"));
        list.add(buildMasterParExtreme(PAR_MAX, SugarMultiThread.OP_MAX, pool, "max"));
        list.add(buildMasterParCount(pool));
        list.add(buildMasterParFill(pool));
        list.add(buildMasterParCopy(pool));
        list.add(buildMasterParReplace(pool));
        list.add(buildMasterParReverse(pool));
        list.add(buildMasterParFind(pool));
        return list;
    }

    public static String workerKernelForOp(int opId){
        return switch(opId){
            case SugarMultiThread.OP_SHELL_PASS -> workerShellPass();
            case SugarMultiThread.OP_SUM -> workerSum();
            case SugarMultiThread.OP_MIN -> workerExtreme("min");
            case SugarMultiThread.OP_MAX -> workerExtreme("max");
            case SugarMultiThread.OP_COUNT -> workerCount();
            case SugarMultiThread.OP_FILL -> workerFill();
            case SugarMultiThread.OP_COPY -> workerCopy();
            case SugarMultiThread.OP_REPLACE -> workerReplace();
            case SugarMultiThread.OP_REVERSE -> workerReverse();
            case SugarMultiThread.OP_FIND -> workerFind();
            default -> null;
        };
    }

    private static String buildMasterParSort(WorkerPool pool){
        int p = pool.totalCores();
        List<String> b = new ArrayList<>();
        b.add("set __ls_ps_gap 1750");
        b.add("jump @G_CHECK lessThan __ls_ps_gap size");
        b.add("set __ls_ps_gap 701");
        b.add("jump @G_CHECK lessThan __ls_ps_gap size");
        b.add("set __ls_ps_gap 301");
        b.add("jump @G_CHECK lessThan __ls_ps_gap size");
        b.add("set __ls_ps_gap 132");
        b.add("jump @G_CHECK lessThan __ls_ps_gap size");
        b.add("set __ls_ps_gap 57");
        b.add("jump @G_CHECK lessThan __ls_ps_gap size");
        b.add("set __ls_ps_gap 23");
        b.add("jump @G_CHECK lessThan __ls_ps_gap size");
        b.add("set __ls_ps_gap 10");
        b.add("jump @G_CHECK lessThan __ls_ps_gap size");
        b.add("set __ls_ps_gap 4");
        b.add("jump @G_CHECK lessThan __ls_ps_gap size");
        b.add("set __ls_ps_gap 1");

        int gCheck = b.size();
        b.add("jump @SORT_DONE lessThanEq __ls_ps_gap 0");
        b.add("op min __ls_ps_act " + p + " __ls_ps_gap");

        for(int w = 0; w < pool.workers.size(); w++){
            String wk = pool.workers.get(w);
            int tid = w + 1;
            String skip = "@SKIP_W" + w;
            b.add("jump " + skip + " greaterThanEq " + tid + " __ls_ps_act");
            b.add("write mem " + wk + " \"__ls_pmem\"");
            b.add("write base " + wk + " \"__ls_pbase\"");
            b.add("write size " + wk + " \"__ls_psize\"");
            b.add("write dir " + wk + " \"__ls_pdir\"");
            b.add("write __ls_ps_gap " + wk + " \"__ls_pgap\"");
            b.add("write " + tid + " " + wk + " \"__ls_ptid\"");
            b.add("write __ls_ps_act " + wk + " \"__ls_pstr\"");
            b.add("write " + SugarMultiThread.OP_SHELL_PASS + " " + wk + " \"__ls_op\"");
            b.add("write 0 " + wk + " \"__ls_done\"");
            b.add("write 1 " + wk + " \"@counter\"");
            b.add("#LBL:" + skip);
        }

        b.add("set __ls_ps_r 0");
        b.add("#LBL:@M_RLOOP");
        b.add("jump @M_RDONE greaterThanEq __ls_ps_r __ls_ps_gap");
        b.add("op add __ls_ps_i __ls_ps_r __ls_ps_gap");
        b.add("#LBL:@M_ILOOP");
        b.add("jump @M_IDONE greaterThanEq __ls_ps_i size");
        b.add("op add __ls_ps_ai base __ls_ps_i");
        b.add("read __ls_ps_key mem __ls_ps_ai");
        b.add("set __ls_ps_j __ls_ps_i");
        b.add("#LBL:@M_JLOOP");
        b.add("jump @M_PLACE lessThan __ls_ps_j __ls_ps_gap");
        b.add("op sub __ls_ps_jg __ls_ps_j __ls_ps_gap");
        b.add("op add __ls_ps_aj base __ls_ps_jg");
        b.add("read __ls_ps_cur mem __ls_ps_aj");
        b.add("op sub __ls_ps_d __ls_ps_cur __ls_ps_key");
        b.add("op mul __ls_ps_d __ls_ps_d dir");
        b.add("jump @M_PLACE lessThanEq __ls_ps_d 0");
        b.add("op add __ls_ps_aj2 base __ls_ps_j");
        b.add("write __ls_ps_cur mem __ls_ps_aj2");
        b.add("set __ls_ps_j __ls_ps_jg");
        b.add("jump @M_JLOOP always x false");
        b.add("#LBL:@M_PLACE");
        b.add("op add __ls_ps_aj3 base __ls_ps_j");
        b.add("write __ls_ps_key mem __ls_ps_aj3");
        b.add("op add __ls_ps_i __ls_ps_i __ls_ps_gap");
        b.add("jump @M_ILOOP always x false");
        b.add("#LBL:@M_IDONE");
        b.add("op add __ls_ps_r __ls_ps_r __ls_ps_act");
        b.add("jump @M_RLOOP always x false");
        b.add("#LBL:@M_RDONE");

        for(int w = 0; w < pool.workers.size(); w++){
            String wk = pool.workers.get(w);
            int tid = w + 1;
            String waitLbl = "@WAIT_W" + w;
            String doneLbl = "@DONE_W" + w;
            b.add("jump " + doneLbl + " greaterThanEq " + tid + " __ls_ps_act");
            b.add("#LBL:" + waitLbl);
            b.add("read __ls_ps_wd " + wk + " \"__ls_done\"");
            b.add("jump " + waitLbl + " notEqual __ls_ps_wd 1");
            b.add("#LBL:" + doneLbl);
        }

        int[] gaps = {1750, 701, 301, 132, 57, 23, 10, 4, 1, 0};
        for(int g = 0; g < gaps.length - 1; g++){
            String nextLbl = "@GNEXT_" + g;
            b.add("jump " + nextLbl + " notEqual __ls_ps_gap " + gaps[g]);
            b.add("set __ls_ps_gap " + gaps[g + 1]);
            b.add("jump @G_CHECK always x false");
            b.add("#LBL:" + nextLbl);
        }
        b.add("set __ls_ps_gap 0");
        b.add("jump @G_CHECK always x false");

        b.add("#LBL:@SORT_DONE");
        b.add("return \"size\"");

        return buildFuncDef(PAR_SORT, "mem,base,size,dir", b, gCheck);
    }

    private static String buildMasterParReduce(String name, int opId, WorkerPool pool, String combineOp, boolean divideBySize){
        int p = pool.totalCores();
        List<String> b = new ArrayList<>();
        b.add("op add __ls_pr_t size " + (p - 1));
        b.add("op idiv __ls_pr_step __ls_pr_t " + p);
        emitChunkDispatch(b, pool, opId, false, null, null);

        b.add("op min __ls_pr_me __ls_pr_step size");
        b.add("set __ls_pr_acc 0");
        b.add("set __ls_pr_i 0");
        b.add("#LBL:@MLOOP");
        b.add("jump @MJOIN greaterThanEq __ls_pr_i __ls_pr_me");
        b.add("op add __ls_pr_a base __ls_pr_i");
        b.add("read __ls_pr_v mem __ls_pr_a");
        b.add("op " + combineOp + " __ls_pr_acc __ls_pr_acc __ls_pr_v");
        b.add("op add __ls_pr_i __ls_pr_i 1");
        b.add("jump @MLOOP always x false");

        b.add("#LBL:@MJOIN");
        for(int w = 0; w < pool.workers.size(); w++){
            String wk = pool.workers.get(w);
            int tid = w + 1;
            b.add("op mul __ls_pr_ws __ls_pr_step " + tid);
            b.add("jump @JDONE_" + w + " greaterThanEq __ls_pr_ws size");
            b.add("#LBL:@JWAIT_" + w);
            b.add("read __ls_pr_wd " + wk + " \"__ls_done\"");
            b.add("jump @JWAIT_" + w + " notEqual __ls_pr_wd 1");
            b.add("read __ls_pr_wr " + wk + " \"__ls_pres\"");
            b.add("op " + combineOp + " __ls_pr_acc __ls_pr_acc __ls_pr_wr");
            b.add("#LBL:@JDONE_" + w);
        }
        if(divideBySize){
            b.add("op div __ls_pr_acc __ls_pr_acc size");
        }
        b.add("return \"__ls_pr_acc\"");
        return buildFuncDef(name, "mem,base,size", b, -1);
    }

    private static String buildMasterParExtreme(String name, int opId, WorkerPool pool, String op){
        int p = pool.totalCores();
        List<String> b = new ArrayList<>();
        b.add("op add __ls_pr_t size " + (p - 1));
        b.add("op idiv __ls_pr_step __ls_pr_t " + p);
        emitChunkDispatch(b, pool, opId, false, null, null);

        b.add("op min __ls_pr_me __ls_pr_step size");
        b.add("read __ls_pr_acc mem base");
        b.add("set __ls_pr_i 1");
        b.add("#LBL:@MLOOP");
        b.add("jump @MJOIN greaterThanEq __ls_pr_i __ls_pr_me");
        b.add("op add __ls_pr_a base __ls_pr_i");
        b.add("read __ls_pr_v mem __ls_pr_a");
        b.add("op " + op + " __ls_pr_acc __ls_pr_acc __ls_pr_v");
        b.add("op add __ls_pr_i __ls_pr_i 1");
        b.add("jump @MLOOP always x false");

        b.add("#LBL:@MJOIN");
        for(int w = 0; w < pool.workers.size(); w++){
            String wk = pool.workers.get(w);
            int tid = w + 1;
            b.add("op mul __ls_pr_ws __ls_pr_step " + tid);
            b.add("jump @JDONE_" + w + " greaterThanEq __ls_pr_ws size");
            b.add("#LBL:@JWAIT_" + w);
            b.add("read __ls_pr_wd " + wk + " \"__ls_done\"");
            b.add("jump @JWAIT_" + w + " notEqual __ls_pr_wd 1");
            b.add("read __ls_pr_wr " + wk + " \"__ls_pres\"");
            b.add("op " + op + " __ls_pr_acc __ls_pr_acc __ls_pr_wr");
            b.add("#LBL:@JDONE_" + w);
        }
        b.add("return \"__ls_pr_acc\"");
        return buildFuncDef(name, "mem,base,size", b, -1);
    }

    private static String buildMasterParCount(WorkerPool pool){
        int p = pool.totalCores();
        List<String> b = new ArrayList<>();
        b.add("op add __ls_pr_t size " + (p - 1));
        b.add("op idiv __ls_pr_step __ls_pr_t " + p);
        emitChunkDispatch(b, pool, SugarMultiThread.OP_COUNT, false, "v", null);

        b.add("op min __ls_pr_me __ls_pr_step size");
        b.add("set __ls_pr_acc 0");
        b.add("set __ls_pr_i 0");
        b.add("#LBL:@MLOOP");
        b.add("jump @MJOIN greaterThanEq __ls_pr_i __ls_pr_me");
        b.add("op add __ls_pr_a base __ls_pr_i");
        b.add("read __ls_pr_v mem __ls_pr_a");
        b.add("op equal __ls_pr_eq __ls_pr_v v");
        b.add("op add __ls_pr_acc __ls_pr_acc __ls_pr_eq");
        b.add("op add __ls_pr_i __ls_pr_i 1");
        b.add("jump @MLOOP always x false");

        b.add("#LBL:@MJOIN");
        for(int w = 0; w < pool.workers.size(); w++){
            String wk = pool.workers.get(w);
            int tid = w + 1;
            b.add("op mul __ls_pr_ws __ls_pr_step " + tid);
            b.add("jump @JDONE_" + w + " greaterThanEq __ls_pr_ws size");
            b.add("#LBL:@JWAIT_" + w);
            b.add("read __ls_pr_wd " + wk + " \"__ls_done\"");
            b.add("jump @JWAIT_" + w + " notEqual __ls_pr_wd 1");
            b.add("read __ls_pr_wr " + wk + " \"__ls_pres\"");
            b.add("op add __ls_pr_acc __ls_pr_acc __ls_pr_wr");
            b.add("#LBL:@JDONE_" + w);
        }
        b.add("return \"__ls_pr_acc\"");
        return buildFuncDef(PAR_COUNT, "mem,base,size,v", b, -1);
    }

    private static String buildMasterParFill(WorkerPool pool){
        int p = pool.totalCores();
        List<String> b = new ArrayList<>();
        b.add("op add __ls_pr_t size " + (p - 1));
        b.add("op idiv __ls_pr_step __ls_pr_t " + p);
        emitChunkDispatch(b, pool, SugarMultiThread.OP_FILL, false, "v", null);

        b.add("op min __ls_pr_me __ls_pr_step size");
        b.add("set __ls_pr_i 0");
        b.add("#LBL:@MLOOP");
        b.add("jump @MJOIN greaterThanEq __ls_pr_i __ls_pr_me");
        b.add("op add __ls_pr_a base __ls_pr_i");
        b.add("write v mem __ls_pr_a");
        b.add("op add __ls_pr_i __ls_pr_i 1");
        b.add("jump @MLOOP always x false");

        b.add("#LBL:@MJOIN");
        emitSimpleJoin(b, pool, "size");
        b.add("return \"size\"");
        return buildFuncDef(PAR_FILL, "mem,base,size,v", b, -1);
    }

    private static String buildMasterParCopy(WorkerPool pool){
        int p = pool.totalCores();
        List<String> b = new ArrayList<>();
        b.add("op add __ls_pr_t size " + (p - 1));
        b.add("op idiv __ls_pr_step __ls_pr_t " + p);
        for(int w = 0; w < pool.workers.size(); w++){
            String wk = pool.workers.get(w);
            int tid = w + 1;
            b.add("op mul __ls_pr_ws __ls_pr_step " + tid);
            b.add("jump @DSKIP_" + w + " greaterThanEq __ls_pr_ws size");
            b.add("op add __ls_pr_we __ls_pr_ws __ls_pr_step");
            b.add("op min __ls_pr_we __ls_pr_we size");
            b.add("write dmem " + wk + " \"__ls_pmem\"");
            b.add("write dbase " + wk + " \"__ls_pbase\"");
            b.add("write smem " + wk + " \"__ls_psmem\"");
            b.add("write sbase " + wk + " \"__ls_psbase\"");
            b.add("write __ls_pr_ws " + wk + " \"__ls_ps\"");
            b.add("write __ls_pr_we " + wk + " \"__ls_pe\"");
            b.add("write " + SugarMultiThread.OP_COPY + " " + wk + " \"__ls_op\"");
            b.add("write 0 " + wk + " \"__ls_done\"");
            b.add("write 1 " + wk + " \"@counter\"");
            b.add("#LBL:@DSKIP_" + w);
        }

        b.add("op min __ls_pr_me __ls_pr_step size");
        b.add("set __ls_pr_i 0");
        b.add("#LBL:@MLOOP");
        b.add("jump @MJOIN greaterThanEq __ls_pr_i __ls_pr_me");
        b.add("op add __ls_pr_sa sbase __ls_pr_i");
        b.add("read __ls_pr_x smem __ls_pr_sa");
        b.add("op add __ls_pr_da dbase __ls_pr_i");
        b.add("write __ls_pr_x dmem __ls_pr_da");
        b.add("op add __ls_pr_i __ls_pr_i 1");
        b.add("jump @MLOOP always x false");

        b.add("#LBL:@MJOIN");
        emitSimpleJoin(b, pool, "size");
        b.add("return \"size\"");
        return buildFuncDef(PAR_COPY, "dmem,dbase,smem,sbase,size", b, -1);
    }

    private static String buildMasterParReplace(WorkerPool pool){
        int p = pool.totalCores();
        List<String> b = new ArrayList<>();
        b.add("op add __ls_pr_t size " + (p - 1));
        b.add("op idiv __ls_pr_step __ls_pr_t " + p);
        emitChunkDispatch(b, pool, SugarMultiThread.OP_REPLACE, false, "old", "neu");

        b.add("op min __ls_pr_me __ls_pr_step size");
        b.add("set __ls_pr_acc 0");
        b.add("set __ls_pr_i 0");
        b.add("#LBL:@MLOOP");
        b.add("jump @MJOIN greaterThanEq __ls_pr_i __ls_pr_me");
        b.add("op add __ls_pr_a base __ls_pr_i");
        b.add("read __ls_pr_v mem __ls_pr_a");
        b.add("jump @MSKIP notEqual __ls_pr_v old");
        b.add("write neu mem __ls_pr_a");
        b.add("op add __ls_pr_acc __ls_pr_acc 1");
        b.add("#LBL:@MSKIP");
        b.add("op add __ls_pr_i __ls_pr_i 1");
        b.add("jump @MLOOP always x false");

        b.add("#LBL:@MJOIN");
        for(int w = 0; w < pool.workers.size(); w++){
            String wk = pool.workers.get(w);
            int tid = w + 1;
            b.add("op mul __ls_pr_ws __ls_pr_step " + tid);
            b.add("jump @JDONE_" + w + " greaterThanEq __ls_pr_ws size");
            b.add("#LBL:@JWAIT_" + w);
            b.add("read __ls_pr_wd " + wk + " \"__ls_done\"");
            b.add("jump @JWAIT_" + w + " notEqual __ls_pr_wd 1");
            b.add("read __ls_pr_wr " + wk + " \"__ls_pres\"");
            b.add("op add __ls_pr_acc __ls_pr_acc __ls_pr_wr");
            b.add("#LBL:@JDONE_" + w);
        }
        b.add("return \"__ls_pr_acc\"");
        return buildFuncDef(PAR_REPLACE, "mem,base,size,old,neu", b, -1);
    }

    private static String buildMasterParReverse(WorkerPool pool){
        int p = pool.totalCores();
        List<String> b = new ArrayList<>();
        b.add("op idiv __ls_pr_half size 2");
        b.add("op add __ls_pr_t __ls_pr_half " + (p - 1));
        b.add("op idiv __ls_pr_step __ls_pr_t " + p);
        for(int w = 0; w < pool.workers.size(); w++){
            String wk = pool.workers.get(w);
            int tid = w + 1;
            b.add("op mul __ls_pr_ws __ls_pr_step " + tid);
            b.add("jump @DSKIP_" + w + " greaterThanEq __ls_pr_ws __ls_pr_half");
            b.add("op add __ls_pr_we __ls_pr_ws __ls_pr_step");
            b.add("op min __ls_pr_we __ls_pr_we __ls_pr_half");
            b.add("write mem " + wk + " \"__ls_pmem\"");
            b.add("write base " + wk + " \"__ls_pbase\"");
            b.add("write size " + wk + " \"__ls_psize\"");
            b.add("write __ls_pr_ws " + wk + " \"__ls_ps\"");
            b.add("write __ls_pr_we " + wk + " \"__ls_pe\"");
            b.add("write " + SugarMultiThread.OP_REVERSE + " " + wk + " \"__ls_op\"");
            b.add("write 0 " + wk + " \"__ls_done\"");
            b.add("write 1 " + wk + " \"@counter\"");
            b.add("#LBL:@DSKIP_" + w);
        }

        b.add("op min __ls_pr_me __ls_pr_step __ls_pr_half");
        b.add("set __ls_pr_i 0");
        b.add("#LBL:@MLOOP");
        b.add("jump @MJOIN greaterThanEq __ls_pr_i __ls_pr_me");
        b.add("op add __ls_pr_a base __ls_pr_i");
        b.add("op sub __ls_pr_j size 1");
        b.add("op sub __ls_pr_j __ls_pr_j __ls_pr_i");
        b.add("op add __ls_pr_b base __ls_pr_j");
        b.add("read __ls_pr_x mem __ls_pr_a");
        b.add("read __ls_pr_y mem __ls_pr_b");
        b.add("write __ls_pr_x mem __ls_pr_b");
        b.add("write __ls_pr_y mem __ls_pr_a");
        b.add("op add __ls_pr_i __ls_pr_i 1");
        b.add("jump @MLOOP always x false");

        b.add("#LBL:@MJOIN");
        emitSimpleJoin(b, pool, "__ls_pr_half");
        b.add("return \"size\"");
        return buildFuncDef(PAR_REVERSE, "mem,base,size", b, -1);
    }

    private static String buildMasterParFind(WorkerPool pool){
        int p = pool.totalCores();
        List<String> b = new ArrayList<>();
        b.add("op add __ls_pr_t size " + (p - 1));
        b.add("op idiv __ls_pr_step __ls_pr_t " + p);
        emitChunkDispatch(b, pool, SugarMultiThread.OP_FIND, false, "v", null);

        b.add("op min __ls_pr_me __ls_pr_step size");
        b.add("set __ls_pr_res -1");
        b.add("set __ls_pr_i 0");
        b.add("#LBL:@MLOOP");
        b.add("jump @MJOIN greaterThanEq __ls_pr_i __ls_pr_me");
        b.add("op add __ls_pr_a base __ls_pr_i");
        b.add("read __ls_pr_v mem __ls_pr_a");
        b.add("jump @MNEXT notEqual __ls_pr_v v");
        b.add("set __ls_pr_res __ls_pr_i");
        b.add("jump @MJOIN always x false");
        b.add("#LBL:@MNEXT");
        b.add("op add __ls_pr_i __ls_pr_i 1");
        b.add("jump @MLOOP always x false");

        b.add("#LBL:@MJOIN");
        for(int w = 0; w < pool.workers.size(); w++){
            String wk = pool.workers.get(w);
            int tid = w + 1;
            b.add("op mul __ls_pr_ws __ls_pr_step " + tid);
            b.add("jump @JDONE_" + w + " greaterThanEq __ls_pr_ws size");
            b.add("#LBL:@JWAIT_" + w);
            b.add("read __ls_pr_wd " + wk + " \"__ls_done\"");
            b.add("jump @JWAIT_" + w + " notEqual __ls_pr_wd 1");
            b.add("jump @JDONE_" + w + " notEqual __ls_pr_res -1");
            b.add("read __ls_pr_wr " + wk + " \"__ls_pres\"");
            b.add("jump @JDONE_" + w + " equal __ls_pr_wr -1");
            b.add("set __ls_pr_res __ls_pr_wr");
            b.add("#LBL:@JDONE_" + w);
        }
        b.add("return \"__ls_pr_res\"");
        return buildFuncDef(PAR_FIND, "mem,base,size,v", b, -1);
    }

    private static void emitChunkDispatch(List<String> b, WorkerPool pool, int opId,
                                          boolean unused, String arg1, String arg2){
        for(int w = 0; w < pool.workers.size(); w++){
            String wk = pool.workers.get(w);
            int tid = w + 1;
            b.add("op mul __ls_pr_ws __ls_pr_step " + tid);
            b.add("jump @DSKIP_" + w + " greaterThanEq __ls_pr_ws size");
            b.add("op add __ls_pr_we __ls_pr_ws __ls_pr_step");
            b.add("op min __ls_pr_we __ls_pr_we size");
            b.add("write mem " + wk + " \"__ls_pmem\"");
            b.add("write base " + wk + " \"__ls_pbase\"");
            b.add("write __ls_pr_ws " + wk + " \"__ls_ps\"");
            b.add("write __ls_pr_we " + wk + " \"__ls_pe\"");
            if(arg1 != null) b.add("write " + arg1 + " " + wk + " \"__ls_pv1\"");
            if(arg2 != null) b.add("write " + arg2 + " " + wk + " \"__ls_pv2\"");
            b.add("write " + opId + " " + wk + " \"__ls_op\"");
            b.add("write 0 " + wk + " \"__ls_done\"");
            b.add("write 1 " + wk + " \"@counter\"");
            b.add("#LBL:@DSKIP_" + w);
        }
    }

    private static void emitSimpleJoin(List<String> b, WorkerPool pool, String limitVar){
        for(int w = 0; w < pool.workers.size(); w++){
            String wk = pool.workers.get(w);
            int tid = w + 1;
            b.add("op mul __ls_pr_ws __ls_pr_step " + tid);
            b.add("jump @JDONE_" + w + " greaterThanEq __ls_pr_ws " + limitVar);
            b.add("#LBL:@JWAIT_" + w);
            b.add("read __ls_pr_wd " + wk + " \"__ls_done\"");
            b.add("jump @JWAIT_" + w + " notEqual __ls_pr_wd 1");
            b.add("#LBL:@JDONE_" + w);
        }
    }

    private static String buildFuncDef(String name, String params, List<String> raw, int gCheckIndex){
        List<String> stmts = new ArrayList<>(raw.size());
        java.util.Map<String, Integer> labels = new java.util.LinkedHashMap<>();
        if(gCheckIndex >= 0){
            labels.put("@G_CHECK", gCheckIndex);
        }
        for(String line : raw){
            if(line.startsWith("#LBL:")){
                labels.put(line.substring(5), stmts.size());
            }else{
                stmts.add(line);
            }
        }
        List<String> all = new ArrayList<>(stmts.size() + 2);
        all.add("funcdef " + name + " " + params + " " + (stmts.size() + 1));
        List<java.util.Map.Entry<String, Integer>> sortedLabels = new ArrayList<>(labels.entrySet());
        java.util.Collections.sort(sortedLabels, (a, b) -> Integer.compare(b.getKey().length(), a.getKey().length()));
        for(String s : stmts){
            String resolved = s;
            if(resolved.indexOf('@') >= 0){
                for(java.util.Map.Entry<String, Integer> e : sortedLabels){
                    resolved = resolved.replace(e.getKey(), String.valueOf(1 + e.getValue()));
                }
            }
            all.add(resolved);
        }
        all.add("blockend");
        StringBuilder sb = new StringBuilder(); for(int i = 0; i < all.size(); i++){ if(i > 0) sb.append("\n"); sb.append(all.get(i)); } return sb.append("\n").toString();
    }

    private static String workerShellPass(){
        return """
            set __ls_pr __ls_ptid
            __ls_sh_rloop:
            jump __ls_sh_rdone greaterThanEq __ls_pr __ls_pgap
            op add __ls_pi __ls_pr __ls_pgap
            __ls_sh_iloop:
            jump __ls_sh_idone greaterThanEq __ls_pi __ls_psize
            op add __ls_pai __ls_pbase __ls_pi
            read __ls_pkey __ls_pmem __ls_pai
            set __ls_pj __ls_pi
            __ls_sh_jloop:
            jump __ls_sh_place lessThan __ls_pj __ls_pgap
            op sub __ls_pjg __ls_pj __ls_pgap
            op add __ls_paj __ls_pbase __ls_pjg
            read __ls_pcur __ls_pmem __ls_paj
            op sub __ls_pd __ls_pcur __ls_pkey
            op mul __ls_pd __ls_pd __ls_pdir
            jump __ls_sh_place lessThanEq __ls_pd 0
            op add __ls_paj2 __ls_pbase __ls_pj
            write __ls_pcur __ls_pmem __ls_paj2
            set __ls_pj __ls_pjg
            jump __ls_sh_jloop always x false
            __ls_sh_place:
            op add __ls_paj3 __ls_pbase __ls_pj
            write __ls_pkey __ls_pmem __ls_paj3
            op add __ls_pi __ls_pi __ls_pgap
            jump __ls_sh_iloop always x false
            __ls_sh_idone:
            op add __ls_pr __ls_pr __ls_pstr
            jump __ls_sh_rloop always x false
            __ls_sh_rdone:
            """;
    }

    private static String workerSum(){
        return """
            set __ls_pres 0
            set __ls_pi __ls_ps
            __ls_sum_loop:
            jump __ls_sum_done greaterThanEq __ls_pi __ls_pe
            op add __ls_pa __ls_pbase __ls_pi
            read __ls_pv __ls_pmem __ls_pa
            op add __ls_pres __ls_pres __ls_pv
            op add __ls_pi __ls_pi 1
            jump __ls_sum_loop always x false
            __ls_sum_done:
            """;
    }

    private static String workerExtreme(String op){
        String p = "__ls_" + op;
        return "op add __ls_pa __ls_pbase __ls_ps\n"
            + "read __ls_pres __ls_pmem __ls_pa\n"
            + "op add __ls_pi __ls_ps 1\n"
            + p + "_loop:\n"
            + "jump " + p + "_done greaterThanEq __ls_pi __ls_pe\n"
            + "op add __ls_pa __ls_pbase __ls_pi\n"
            + "read __ls_pv __ls_pmem __ls_pa\n"
            + "op " + op + " __ls_pres __ls_pres __ls_pv\n"
            + "op add __ls_pi __ls_pi 1\n"
            + "jump " + p + "_loop always x false\n"
            + p + "_done:\n";
    }

    private static String workerCount(){
        return """
            set __ls_pres 0
            set __ls_pi __ls_ps
            __ls_cnt_loop:
            jump __ls_cnt_done greaterThanEq __ls_pi __ls_pe
            op add __ls_pa __ls_pbase __ls_pi
            read __ls_pv __ls_pmem __ls_pa
            op equal __ls_peq __ls_pv __ls_pv1
            op add __ls_pres __ls_pres __ls_peq
            op add __ls_pi __ls_pi 1
            jump __ls_cnt_loop always x false
            __ls_cnt_done:
            """;
    }

    private static String workerFill(){
        return """
            set __ls_pi __ls_ps
            __ls_fill_loop:
            jump __ls_fill_done greaterThanEq __ls_pi __ls_pe
            op add __ls_pa __ls_pbase __ls_pi
            write __ls_pv1 __ls_pmem __ls_pa
            op add __ls_pi __ls_pi 1
            jump __ls_fill_loop always x false
            __ls_fill_done:
            """;
    }

    private static String workerCopy(){
        return """
            set __ls_pi __ls_ps
            __ls_cpy_loop:
            jump __ls_cpy_done greaterThanEq __ls_pi __ls_pe
            op add __ls_psa __ls_psbase __ls_pi
            read __ls_px __ls_psmem __ls_psa
            op add __ls_pda __ls_pbase __ls_pi
            write __ls_px __ls_pmem __ls_pda
            op add __ls_pi __ls_pi 1
            jump __ls_cpy_loop always x false
            __ls_cpy_done:
            """;
    }

    private static String workerReplace(){
        return """
            set __ls_pres 0
            set __ls_pi __ls_ps
            __ls_rep_loop:
            jump __ls_rep_done greaterThanEq __ls_pi __ls_pe
            op add __ls_pa __ls_pbase __ls_pi
            read __ls_pv __ls_pmem __ls_pa
            jump __ls_rep_skip notEqual __ls_pv __ls_pv1
            write __ls_pv2 __ls_pmem __ls_pa
            op add __ls_pres __ls_pres 1
            __ls_rep_skip:
            op add __ls_pi __ls_pi 1
            jump __ls_rep_loop always x false
            __ls_rep_done:
            """;
    }

    private static String workerReverse(){
        return """
            set __ls_pi __ls_ps
            __ls_rev_loop:
            jump __ls_rev_done greaterThanEq __ls_pi __ls_pe
            op add __ls_pa __ls_pbase __ls_pi
            op sub __ls_pj __ls_psize 1
            op sub __ls_pj __ls_pj __ls_pi
            op add __ls_pb __ls_pbase __ls_pj
            read __ls_px __ls_pmem __ls_pa
            read __ls_py __ls_pmem __ls_pb
            write __ls_px __ls_pmem __ls_pb
            write __ls_py __ls_pmem __ls_pa
            op add __ls_pi __ls_pi 1
            jump __ls_rev_loop always x false
            __ls_rev_done:
            """;
    }

    private static String workerFind(){
        return """
            set __ls_pres -1
            set __ls_pi __ls_ps
            __ls_fnd_loop:
            jump __ls_fnd_done greaterThanEq __ls_pi __ls_pe
            op add __ls_pa __ls_pbase __ls_pi
            read __ls_pv __ls_pmem __ls_pa
            jump __ls_fnd_next notEqual __ls_pv __ls_pv1
            set __ls_pres __ls_pi
            jump __ls_fnd_done always x false
            __ls_fnd_next:
            op add __ls_pi __ls_pi 1
            jump __ls_fnd_loop always x false
            __ls_fnd_done:
            """;
    }
}

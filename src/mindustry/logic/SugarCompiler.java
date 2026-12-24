package mindustry.logic;

import arc.Core;
import arc.struct.Seq;
import arc.util.serialization.Base64Coder;
import logicsugar.assist.InstructionBudget;
import mindustry.Vars;
import mindustry.logic.LExecutor;
import mindustry.logic.SugarStatements.BeginStatement;
import mindustry.logic.SugarStatements.BlockEndStatement;
import mindustry.logic.SugarStatements.BreakStatement;
import mindustry.logic.SugarStatements.ContinueStatement;
import mindustry.logic.SugarStatements.CaseStatement;
import mindustry.logic.SugarStatements.ElseIfStatement;
import mindustry.logic.SugarStatements.ElseStatement;
import mindustry.logic.SugarStatements.ForBeginStatement;
import mindustry.logic.SugarStatements.FuncCallStatement;
import mindustry.logic.SugarStatements.FuncDefStatement;
import mindustry.logic.SugarStatements.IfBeginStatement;
import mindustry.logic.SugarStatements.ReturnStatement;
import mindustry.logic.SugarStatements.SwitchBeginStatement;
import mindustry.logic.SugarStatements.UnitForBeginStatement;
import mindustry.logic.SugarStatements.WhileBeginStatement;
import logicsugar.assist.data.DataModules;
import logicsugar.assist.expr.ArrayRegistry;
import logicsugar.assist.expr.UnitPoolRegistry;
import logicsugar.assist.expr.ConstRegistry;
import logicsugar.assist.expr.ContainerIntrinsics;
import logicsugar.assist.expr.ExprCompiler;
import logicsugar.assist.expr.ExprIntrinsics;
import logicsugar.assist.expr.SpanAccess;
import logicsugar.assist.expr.SugarConstants;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public final class SugarCompiler{
    /**
     * Persistence-format / API tag written into every compiled program.
     *
     * <p>v2 (LogicSugar v5 API) changes three things that are visible in the instruction stream:
     * value copies use {@code set} instead of the pre-v5 numeric {@code op add d s 0} (objects,
     * strings and the NaN marker survive), mutating data operations report failure with
     * {@code -1}, and result-less operations are cards without a destination variable.
     * {@link #executableStream} canonicalizes the copy spelling so v1 saves still verify, and
     * {@link #storedFormat} exposes the tag so the remaining v1 API differences stay detectable.</p>
     */
    public static final int FORMAT_VERSION = 2;

    /**
     * Lowering API used by the current compile. {@link #v2} is the v5 API; {@link #v1}
     * reproduces the pre-v5 failure/void lowering so {@link #verifyRestore} can still verify
     * saves written before the API change (their stored instruction stream keeps the old
     * failure values). v1 is only ever entered for that comparison.
     */
    public enum Api{
        v2, v1
    }

    private static Api api = Api.v2;
    private static Map<String, String> builtinOverrides = Collections.emptyMap();

    private static Map<String, String> enterBuiltinOverrides(Map<String, String> overrides){
        Map<String, String> previous = builtinOverrides;
        builtinOverrides = overrides == null ? Collections.emptyMap() : overrides;
        return previous;
    }

    private static void leaveBuiltinOverrides(Map<String, String> previous){
        builtinOverrides = previous == null ? Collections.emptyMap() : previous;
    }

    /** True while re-lowering a pre-v5 save to reproduce its stored instruction stream. */
    public static boolean legacyApi(){
        return api == Api.v1;
    }

    /** Enters an API mode, returning the previous one for {@link #leaveApi} (pair in finally). */
    public static Api enterApi(Api value){
        Api previous = api;
        api = value;
        return previous;
    }

    /** Restores the API mode returned by {@link #enterApi}. */
    public static void leaveApi(Api previous){
        api = previous;
    }

    /** Failure result of a data operation: {@code -1} in the v5 API, {@code 0} before it. */
    public static String failValue(){
        return legacyApi() ? "0" : "-1";
    }

    private static final String markerBegin = "# @logic-sugar-v" + FORMAT_VERSION + " begin";
    private static final String markerLine = "# @logic-sugar-line ";
    private static final String markerEnd = "# @logic-sugar-v" + FORMAT_VERSION + " end";

    /** Every marker pair this version can read, newest first. */
    private static final String[][] MARKERS = {
        {markerBegin, markerEnd},
        {"# @logic-sugar-v1 begin", "# @logic-sugar-v1 end"},
    };

    /**
     * The compiler's entry skip: the last statement of every compiled sugar program, stored in
     * the sugar source itself so that every LogicSugar version reproduces it.
     *
     * <p>It exists to keep the persistence carriers from executing. Carriers are ordinary
     * statements appended after the lowered program, so without a skip they run once per
     * program cycle and leave {@code __ls_sugar} (and {@code __ls_lib}) holding a multi-kilobyte
     * Base64 string. MindustryX's processor variable panel sizes its value column from that
     * string and repacks the surrounding dialog around it, so a processor widened by one look
     * at its variables stays widened. Sending execution back to instruction 0 first is exactly
     * what the executor does when a program runs off its last instruction --
     * {@link LExecutor#runOnce()} resets an out-of-range counter to 0 and runs instruction 0 in
     * the same call -- so the skip is observationally free: the same instructions run per tick,
     * the program still wraps at the same point, and the carriers (metadata, not logic) never
     * execute. Only the {@code __ls_*} variables they would have written stay at their initial
     * value, which is the point.
     *
     * <p><b>It costs one instruction of capacity.</b> The skip is a real instruction being
     * committed, so it counts towards the pinned vanilla product limit checked at the end of
     * {@link #compile} along with the carriers: a program already at
     * {@link InstructionBudget#VANILLA_LIMIT} instructions stops fitting once the skip is added,
     * and the save is refused with an {@link IllegalArgumentException} instead of being stored.
     * The effective ceiling with the skip enabled is therefore
     * {@code InstructionBudget.vanillaLimit() - 1} -- the price of keeping the carriers from
     * executing, not a counting bug.</p>
     *
     * <p>Which is why the line belongs to the <em>stored source</em> instead of being an extra
     * instruction the compiler appends to its output. {@link #verifyRestore} recompiles the
     * restored source and demands an exact instruction-stream match, so every version -- those
     * predating this line included -- reproduces the skip by compiling the text it restored. An
     * extra instruction outside that text would make every new save fail the verification of
     * every older version, which drops the carrier and loses the sugar source with it.
     */
    public static final String entrySkipLine = "set @counter 0";

    /** Whether {@code text}'s last non-blank line is already {@link #entrySkipLine}. */
    public static boolean hasEntrySkip(String text){
        String[] lines = text.replace("\r\n", "\n").split("\n", -1);
        for(int i = lines.length - 1; i >= 0; i--){
            String line = lines[i].trim();
            if(!line.isEmpty()) return line.equals(entrySkipLine);
        }
        return false;
    }

    /**
     * {@code sugar} with {@link #entrySkipLine} ensured as its last statement, so any version
     * compiling the result reproduces the skip.
     *
     * <p>Idempotent: a source that already ends with the line -- a program whose author wrote
     * {@code set @counter 0} to restart it, which is the same statement at the same place -- is
     * returned unchanged rather than gaining a second copy on every save. The trailing-newline
     * shape of the input is preserved so {@link #withoutEntrySkip} can take the line back out
     * and hand the editor exactly the text the user wrote.
     */
    public static String withEntrySkip(String sugar){
        if(hasEntrySkip(sugar)) return sugar;
        String normalized = sugar.replace("\r\n", "\n");
        boolean endsWithNewline = normalized.isEmpty() || normalized.endsWith("\n");
        if(!normalized.isEmpty() && !endsWithNewline) normalized += "\n";
        return normalized + entrySkipLine + (endsWithNewline ? "\n" : "");
    }

    /** {@code text} with a trailing {@link #entrySkipLine} removed, the exact inverse of
     *  {@link #withEntrySkip} for the text it produced. Applied on restore so the editor shows
     *  the source as its author wrote it; the compiler puts the line back on the next save. */
    public static String withoutEntrySkip(String text){
        String normalized = text.replace("\r\n", "\n");
        String[] lines = normalized.split("\n", -1);
        int last = -1;
        for(int i = lines.length - 1; i >= 0; i--){
            if(!lines[i].trim().isEmpty()){
                last = i;
                break;
            }
        }
        if(last < 0 || !lines[last].trim().equals(entrySkipLine)) return text;
        StringBuilder out = new StringBuilder(normalized.length());
        for(int i = 0; i < last; i++) out.append(lines[i]).append('\n');
        // split(-1) leaves a trailing empty element when the text ended with a newline
        if(last == lines.length - 1 && out.length() > 0 && out.charAt(out.length() - 1) == '\n'){
            out.setLength(out.length() - 1);
        }
        return out.toString();
    }

    /** Whether {@code statements} ends with the very {@link #entrySkipLine} that
     *  {@link #withEntrySkip} appends.
     *
     *  <p>Needed because the line can be lost on the way in: {@code LAssembler.read} runs the vanilla
     *  {@code LParser}, which stops after {@link LExecutor#maxInstructions} lines and drops the rest
     *  silently (LogicSugar counts against the pinned vanilla product limit, see
     *  {@link InstructionBudget#vanillaLimit()}), while a sugar source may legally be longer than
     *  that in lines (500 empty {@code if} blocks are 1000 source lines and 500 instructions).
     *  See {@link #compile} for what happens then.
     *
     *  <p>Compared through the written text rather than by class, so it does not depend on how
     *  {@code set} is represented; a program whose author wrote the same statement by hand is
     *  indistinguishable from one carrying the appended line, which is correct - they are the same
     *  instruction in the same place. */
    static boolean endsWithEntrySkip(Seq<LStatement> statements){
        if(statements == null || statements.size == 0) return false;
        Seq<LStatement> skip = LAssembler.read(entrySkipLine, true);
        if(skip.size != 1) return false;
        StringBuilder last = new StringBuilder();
        statements.peek().write(last);
        StringBuilder expected = new StringBuilder();
        skip.peek().write(expected);
        return last.toString().equals(expected.toString());
    }

    /** Persistence carrier prefixes: real "set" statements that survive the vanilla
     *  parse/save round trip (comment markers are dropped by it). The sugar carrier holds
     *  the sugar source; the library carrier holds the used subset of the function library.
     *
     *  <p>Carriers come in two shapes. The single shape {@code set __ls_sugar "<encoded>"}
     *  is byte-for-byte the shape every LogicSugar version has emitted, and is used whenever the
     *  encoded payload fits {@link #carrierMaxChars}, so small saves keep their size. A larger
     *  payload is split into the sharded shape {@code set __ls_sugar_1 "<chunk>"},
     *  {@code set __ls_sugar_2 "<chunk>"}, ... (the same scheme for {@code set __ls_lib_N
     *  "..."}): consecutive shard numbers starting at 1, one "set" line per shard, every
     *  chunk within the limit. Readers (restore, libraryFromCode, isSugarProgram) and the
     *  decompiler strips accept exactly these shapes; a gap in the numbering or any other
     *  suffix means the line is user data, not a shard.</p> */
    private static final String carrierSugarPrefix = "set __ls_sugar \"";
    private static final String carrierLibPrefix = "set __ls_lib \"";
    /** Head of a sharded carrier line; the shard number and the quoted payload follow
     *  ({@code set __ls_sugar_1 "..."}). Only purely numeric suffixes form a carrier, so a
     *  variable called {@code __ls_sugar_1x} is never one. */
    private static final String carrierSugarShardPrefix = "set __ls_sugar_";
    private static final String carrierLibShardPrefix = "set __ls_lib_";
    /** LParser rejects string tokens longer than 65535 UTF bytes; staying well below that
     *  keeps a stored program from ever making a vanilla client fail to open the editor.
     *  An encoded payload larger than this is split into shards of at most this many chars
     *  instead of being dropped, which keeps every shard line under the LParser cap too. */
    private static final int carrierMaxChars = 60000;
    /** Prefix for raw-Deflate-compressed Base64 carrier payloads. */
    private static final String COMPRESSED_CARRIER_PREFIX = "z:";
    /** Zip-bomb guard: maximum inflated UTF-8 byte length accepted by {@link #decode}. */
    private static final int MAX_INFLATED_CARRIER_BYTES = 2 * 1024 * 1024;

    /** Function expansion mode. normal = shared @counter subroutine; inline = per-call copy. */
    public enum FuncMode{
        normal, inline;

        public static FuncMode parse(String value){
            if("inline".equalsIgnoreCase(value)) return inline;
            return normal;
        }
    }

    /** switch dispatch shape. auto picks per switch between the comparison chain and an
     *  @counter jump table by instruction cost; chainOnly always lowers the comparison chain
     *  (byte-identical to pre-2.3.1 output). Jump tables assume integer case values: any
     *  non-integer or out-of-range value set falls back to the chain regardless. */
    public enum SwitchStrategy{
        auto, chainOnly;

        public static SwitchStrategy parse(String value){
            if("chainOnly".equalsIgnoreCase(value)) return chainOnly;
            return auto;
        }
    }

    /** What happens to debug lines (MDT's {@code assert}/{@code log}/… family, see
     *  {@link SugarDebugLines}) at lowering time. strip (the default) compiles them away: the
     *  sugar — debug lines included — lives in the persistence carrier and the saved mlog stays
     *  vanilla-parseable. emit (debug build) writes them back as text, which vanilla clients
     *  degrade to InvalidStatement placeholders. */
    public enum AssertEmit{
        strip, emit;

        public static AssertEmit parse(String value){
            if("emit".equalsIgnoreCase(value)) return emit;
            return strip;
        }
    }

    private SugarCompiler(){}

    /** Extracts the sugar source from stored code. The persistence carrier is authoritative;
     *  without one (v2.0.0 legacy programs) the comment marker block is used. Scanning from
     *  the end, a sharded carrier is assembled first (continuous {@code __ls_sugar_N}
     *  numbering from 1 — any gap means "not a shard set"), then the single
     *  {@code set __ls_sugar "..."} shape, then the marker block.
     *
     *  <p>The compiler's own trailing {@link #entrySkipLine} is dropped from the result: it is
     *  the compiler's statement rather than the author's, so the editor keeps showing exactly
     *  the source that was written and {@code restore(compile(s)) == s} keeps holding. The next
     *  compile puts the line back. */
    public static String restore(String code){
        return withoutEntrySkip(restoreInternal(code));
    }

    /** {@link #restore(String)} for function-library text, which may exceed the processor
     *  instruction cap: the stale-dest rewrite pass parses the text with the raised library
     *  limit instead of the vanilla cap. No entry skip is stripped here: a library is not a
     *  program, compiles without a skip of its own, and any trailing {@code set @counter 0} in
     *  it is the author's own statement. */
    public static String restore(String code, boolean libraryText){
        return libraryText ? SugarFunctions.withLibraryLimitValue(() -> restoreInternal(code))
            : restore(code);
    }

    private static String restoreInternal(String code){
        if(code == null || code.isEmpty()) return "";
        String normalized = code.replace("\r\n", "\n");
        String[] lines = normalized.split("\n", -1);
        // Scan from the end: genuine carriers are always the last sugar-carrying lines, so a
        // user statement that happens to look like a carrier loses the race only in its favor.
        String sharded = joinShardedCarrier(lines, carrierSugarShardPrefix);
        if(sharded != null) return rewriteStaleBlockDests(sharded);
        for(int i = lines.length - 1; i >= 0; i--){
            String line = lines[i];
            if(line.startsWith(carrierSugarPrefix) && line.endsWith("\"")){
                try{
                    return rewriteStaleBlockDests(decode(line.substring(carrierSugarPrefix.length(), line.length() - 1)));
                }catch(Exception ignored){
                    // damaged carrier: fall back to the marker block below
                }
            }
        }

        int begin = -1, end = -1;
        for(int i = 0; i < lines.length; i++){
            if(markerVersionOf(lines[i], true) >= 0) begin = i;
            if(begin >= 0 && markerVersionOf(lines[i], false) >= 0) end = i;
        }
        if(begin < 0 || end <= begin) return rewriteStaleBlockDests(code);

        StringBuilder result = new StringBuilder();
        for(int i = begin + 1; i < end; i++){
            if(!lines[i].startsWith(markerLine)) return rewriteStaleBlockDests(code);
            result.append(lines[i].substring(markerLine.length())).append('\n');
        }
        return rewriteStaleBlockDests(result.toString());
    }

    /** Returns the library source embedded in stored code (the used subset the program was
     *  compiled with), or null when the code carries no embedded library. Sharded
     *  {@code __ls_lib_N} carriers are assembled first (continuous numbering from 1), then
     *  the single {@code set __ls_lib "..."} shape; both scan from the end. */
    public static String libraryFromCode(String code){
        if(code == null || code.isEmpty()) return null;
        String normalized = code.replace("\r\n", "\n");
        String[] lines = normalized.split("\n", -1);
        String sharded = joinShardedCarrier(lines, carrierLibShardPrefix);
        if(sharded != null) return sharded;
        for(int i = lines.length - 1; i >= 0; i--){
            String line = lines[i];
            if(line.startsWith(carrierLibPrefix) && line.endsWith("\"")){
                try{
                    return decode(line.substring(carrierLibPrefix.length(), line.length() - 1));
                }catch(Exception ignored){
                    return null;
                }
            }
        }
        return null;
    }

    /**
     * Counts executable lines the same way the instruction-limit check does: labels are
     * skipped, and the comment marker block is stripped so it does not inflate the total.
     * Used by the editor budget banner; vanilla programs (no markers) are counted as-is.
     */
    public static int emittedInstructionCount(String code){
        if(code == null || code.isEmpty()) return 0;
        return countInstructions(new StringBuilder(stripMarkers(code)));
    }

    /** Removes the comment marker block (the redundant sugar source) from compiled code.
     *  The persistence carriers are kept, so restore() still works afterwards. */
    public static String stripMarkers(String code){
        if(code == null || code.isEmpty()) return "";
        String normalized = code.replace("\r\n", "\n");
        boolean stripped = false;
        for(String[] pair : MARKERS){
            int begin = normalized.indexOf(pair[0]);
            if(begin < 0) continue;
            int end = normalized.indexOf(pair[1], begin);
            if(end < 0) continue;
            int after = end + pair[1].length();
            if(after < normalized.length() && normalized.charAt(after) == '\n') after++;
            normalized = normalized.substring(0, begin) + normalized.substring(after);
            stripped = true;
        }
        return stripped ? normalized : code;
    }

    /** True when the line opens a LogicSugar source marker block (any readable version). */
    public static boolean isMarkerBeginLine(String line){
        return markerVersionOf(line, true) >= 0;
    }

    /** True when the line closes a LogicSugar source marker block (any readable version). */
    public static boolean isMarkerEndLine(String line){
        return markerVersionOf(line, false) >= 0;
    }

    /** Marker position of one line in {@link #MARKERS}: pair index, or -1 when it is not a marker. */
    private static int markerVersionOf(String line, boolean begin){
        for(int i = 0; i < MARKERS.length; i++){
            if(line.equals(MARKERS[i][begin ? 0 : 1])) return i;
        }
        return -1;
    }

    /** Format tag of stored code: {@link #FORMAT_VERSION} for current saves, {@code 1} for
     *  {@code @logic-sugar-v1} saves, {@code 0} when no marker survives (carrier-only saves). */
    public static int storedFormat(String code){
        if(code == null || code.isEmpty()) return 0;
        for(String line : code.replace("\r\n", "\n").split("\n", -1)){
            int pair = markerVersionOf(line, true);
            if(pair >= 0) return pair == 0 ? FORMAT_VERSION : 1;
        }
        return 0;
    }

    /**
     * Checks that the restored sugar really compiles to the stored code. Legacy v2.0.0
     * programs carry no carrier and are trusted as-is. Otherwise the sugar is recompiled
     * against the embedded library in both function modes and normalized (vanilla
     * read/write round trip, which also folds label jumps back into numeric indices); any
     * matching mode passes. A mismatch means the stored code was edited outside Logic Sugar.
     */
    public static boolean verifyRestore(String code, String restored){
        if(!hasSugarCarrier(code)) return true;
        String libText = libraryFromCode(code);
        SugarFunctions.LibraryIndex embedded = null;
        String embeddedSource = null;
        if(libText != null && !libText.trim().isEmpty()){
            SugarFunctions.SanitizedLibrary sanitized = SugarFunctions.sanitizedLibrary(libText);
            if(!sanitized.index.functions.isEmpty()){
                embedded = sanitized.index;
                embeddedSource = sanitized.text;
            }
        }
        // The stored stream is the ground truth. Saves written before the v5 API carry the
        // pre-v5 lowering (older failure values, non-void constant-result cards), so try the
        // current API first and then re-lower with the legacy one. Only an exact stream match
        // accepts the carrier -- a v1 save that does not reproduce its own stream still falls
        // back to vanilla.
        for(Api attempt : Api.values()){
            Api previous = enterApi(attempt);
            try{
                if(verifyLowering(restored, code, embedded, embeddedSource)) return true;
            }finally{
                leaveApi(previous);
            }
        }
        // Fallback 0a: retry without if+single-continue/break folding so processors saved under
        // the 1730 guarded-bottom-loop compiler still verify their carrier cleanly.
        boolean previousNoIfFold = SugarFunctions.enterLegacyNoIfJumpFold(true);
        try{
            for(Api attempt : Api.values()){
                Api previous = enterApi(attempt);
                try{
                    if(verifyLowering(restored, code, embedded, embeddedSource)) return true;
                }finally{
                    leaveApi(previous);
                }
            }
        }finally{
            SugarFunctions.leaveLegacyNoIfJumpFold(previousNoIfFold);
        }
        // Fallback 0b: retry with legacy 2-jump while/for loop headers so schematics saved before
        // the 1-jump negated loop header optimization still verify cleanly.
        boolean previousLegacyLoop = SugarFunctions.enterLegacyTwoJumpLoopHeader(true);
        try{
            for(Api attempt : Api.values()){
                Api previous = enterApi(attempt);
                try{
                    if(verifyLowering(restored, code, embedded, embeddedSource)) return true;
                }finally{
                    leaveApi(previous);
                }
            }
        }finally{
            SugarFunctions.leaveLegacyTwoJumpLoopHeader(previousLegacyLoop);
        }
        // Fallback 1: toggle v160 explicit-NaN container sentinel mode so schematics saved under
        // either the legacy read -1 lowering or the v160 __ls_builtin_ctread lowering still verify.
        boolean previousSentinel = ContainerIntrinsics.enterExplicitNaNSentinel(!ContainerIntrinsics.explicitNaNSentinel());
        try{
            for(Api attempt : Api.values()){
                Api previous = enterApi(attempt);
                try{
                    if(verifyLowering(restored, code, embedded, embeddedSource)) return true;
                }finally{
                    leaveApi(previous);
                }
            }
        }finally{
            ContainerIntrinsics.leaveExplicitNaNSentinel(previousSentinel);
        }
        // Fallback 2: retry with retired builtin bodies from SugarFunctions.legacyBuiltinSugarVariants()
        // when the stored stream or restored source references a versioned builtin.
        Map<String, java.util.List<String>> legacyVariants = SugarFunctions.legacyBuiltinSugarVariants();
        if(!legacyVariants.isEmpty()){
            for(Map.Entry<String, java.util.List<String>> entry : legacyVariants.entrySet()){
                String builtinName = entry.getKey();
                if(!mentionsBuiltin(code, restored, builtinName)) continue;
                for(String legacyBody : entry.getValue()){
                    Map<String, String> prevOverrides = enterBuiltinOverrides(Collections.singletonMap(builtinName, legacyBody));
                    try{
                        for(boolean sentinel : new boolean[]{ContainerIntrinsics.explicitNaNSentinel(), !ContainerIntrinsics.explicitNaNSentinel()}){
                            boolean prevS = ContainerIntrinsics.enterExplicitNaNSentinel(sentinel);
                            try{
                                for(Api attempt : Api.values()){
                                    Api previous = enterApi(attempt);
                                    try{
                                        if(verifyLowering(restored, code, embedded, embeddedSource)) return true;
                                    }finally{
                                        leaveApi(previous);
                                    }
                                }
                            }finally{
                                ContainerIntrinsics.leaveExplicitNaNSentinel(prevS);
                            }
                        }
                    }finally{
                        leaveBuiltinOverrides(prevOverrides);
                    }
                }
            }
        }
        return false;
    }

    private static boolean mentionsBuiltin(String code, String restored, String builtinName){
        if(code != null && (code.contains("__ls_func_" + builtinName + "_") || code.contains(builtinName))) return true;
        if(restored != null && restored.contains(builtinName)) return true;
        if("__ls_builtin_arrsort".equals(builtinName) && restored != null
            && (restored.contains("sortasc") || restored.contains("sortdesc") || restored.contains("array_sort"))) return true;
        return false;
    }

    /** One verification pass for the API mode currently entered via {@link #enterApi}. */
    private static boolean verifyLowering(String restored, String code,
                                          SugarFunctions.LibraryIndex embedded, String embeddedSource){
        for(FuncMode mode : FuncMode.values()){
            // Programs saved as debug builds carry debug lines in the stored stream;
            // recompiling with the local (possibly strip) setting would drop them and fail
            // the comparison, so both emit shapes are tried for debug-line-bearing programs.
            // The stored stream is checked as well as the sugar: array/matrix subscript
            // bounds asserts are generated at lowering time and never appear in the sugar.
            AssertEmit[] emitShapes = SugarDebugLines.containsDebugLine(restored)
                || SugarDebugLines.containsDebugLine(code)
                ? AssertEmit.values() : new AssertEmit[]{AssertEmit.strip};
            for(AssertEmit emit : emitShapes){
                // The stored stream was produced by some version of Logic Sugar, and versions
                // before entrySkipLine lowered without it. Both eras are tried, exactly like
                // the API eras above: a save written before the skip reproduces its stream only
                // with the append off, and rejecting it would drop its carrier and lose the
                // sugar source. Saves carrying the skip match the first attempt.
                for(boolean entrySkip : new boolean[]{true, false}){
                    boolean[] parallelChoices = {SugarMultiThread.autoDataParallelEnabled(), !SugarMultiThread.autoDataParallelEnabled()};
                    for(boolean autoPar : parallelChoices){
                        try{
                            String recompiled = compileInternal(restored, mode, embedded, embeddedSource, currentStrategy(), emit, true, false, entrySkip, autoPar).masterCode;
                            // Threaded current output against either the stored stream (saved by this
                            // version) or the same stream normalized through the idempotent threading
                            // pass (pre-2.3.1 saves were lowered without it).
                            if(matchesStoredStream(recompiled, code)) return true;
                        }catch(RuntimeException ignored){
                            // one mode may legitimately fail (e.g. inline blowup or budget); try next
                        }
                    }
                }
            }
        }
        return false;
    }

    /**
     * Stale-close protection: do not submit when the canvas was left untouched while the
     * stored code changed underneath it (another client saved). Edited canvases always
     * submit (last writer wins, same as vanilla).
     */
    public static boolean shouldSubmit(String canvasText, String editable, String openedCode, String currentCode){
        return shouldSubmit(canvasText, editable, openedCode, currentCode, false);
    }

    /**
     * Stale-close and unreadable-code protection: never submit an untouched empty fallback canvas
     * when the processor opened with unparseable code (preserving faulty code until the user
     * explicitly replaces it), and never clobber a remote save from an untouched canvas.
     */
    public static boolean shouldSubmit(String canvasText, String editable, String openedCode, String currentCode, boolean openedUnreadable){
        if(openedUnreadable && canvasText.equals(editable)) return false;
        return !(canvasText.equals(editable) && !currentCode.equals(openedCode));
    }

    /** Compiles with the user-selected function mode (normal when settings are unavailable). */
    public static String compile(String sugar){
        return compile(sugar, currentMode());
    }

    public static String compile(String sugar, FuncMode mode){
        return compile(sugar, mode, SugarFunctions.library());
    }

    public static String compile(String sugar, FuncMode mode, SugarFunctions.LibraryIndex library){
        return compile(sugar, mode, library, null);
    }

    /** Compiles against an explicit library and its text, using the user-selected switch strategy. */
    public static String compile(String sugar, FuncMode mode, SugarFunctions.LibraryIndex library, String libraryText){
        return compile(sugar, mode, library, libraryText, currentStrategy());
    }

    /** Compiles against an explicit library and its text with an explicit switch strategy.
     *  The library text is used to embed the used subset into the output
     *  ({@code set __ls_lib "..."}), so other machines can recompile the program without
     *  the local library file. Assertion statements follow the user's assert-emit setting. */
    public static String compile(String sugar, FuncMode mode, SugarFunctions.LibraryIndex library, String libraryText,
                                 SwitchStrategy switchStrategy){
        return compile(sugar, mode, library, libraryText, switchStrategy, currentAssertEmit());
    }

    /** Compiles with an explicit switch strategy and assertion emission shape. */
    public static String compile(String sugar, FuncMode mode, SugarFunctions.LibraryIndex library, String libraryText,
                                 SwitchStrategy switchStrategy, AssertEmit assertEmit){
        return compile(sugar, mode, library, libraryText, switchStrategy, assertEmit, true);
    }

    /** Compiles in the same privileged/non-privileged context as the edited processor. */
    public static String compile(String sugar, FuncMode mode, SugarFunctions.LibraryIndex library, String libraryText,
                                 SwitchStrategy switchStrategy, AssertEmit assertEmit, boolean privileged){
        return compile(sugar, mode, library, libraryText, switchStrategy, assertEmit, privileged, false);
    }

    /** {@code librarySource} marks {@code sugar} as the function-library text itself rather
     *  than a processor program: it is parsed with the raised library statement limit, while
     *  the emitted program still obeys the vanilla processor instruction cap (the library's
     *  used subset is only inlined into a processor that fits 1000 instructions). */
    public static String compile(String sugar, FuncMode mode, SugarFunctions.LibraryIndex library, String libraryText,
                                 SwitchStrategy switchStrategy, AssertEmit assertEmit, boolean privileged,
                                 boolean librarySource){
        return compile(sugar, mode, library, libraryText, switchStrategy, assertEmit, privileged, librarySource, true);
    }

    /**
     * Compiles with the trailing {@link #entrySkipLine} append disabled, i.e. exactly the
     * lowering of every version before that line existed.
     *
     * <p>Only the decompiler's verification gate needs this publicly. A program that was never
     * saved by Logic Sugar — hand-written mlog, or output of another tool — does not end with
     * the skip, so a recovered candidate only reproduces its instruction stream when the append
     * is off; verifying against the appending lowering alone would reject every such program and
     * leave the whole vanilla view flat. {@link #verifyLowering} applies the same two-era
     * comparison to stored saves.</p>
     */
    public static String compileWithoutEntrySkip(String sugar, FuncMode mode, SugarFunctions.LibraryIndex library,
                                                 String libraryText, SwitchStrategy switchStrategy, AssertEmit assertEmit,
                                                 boolean privileged){
        return compile(sugar, mode, library, libraryText, switchStrategy, assertEmit, privileged, false, false);
    }

    /** {@code entrySkip} off reproduces the lowering of every version before
     *  {@link #entrySkipLine} existed. Only {@link #verifyLowering} uses it, to accept a save
     *  written before the skip instead of reporting it as edited outside Logic Sugar. */
    /** Compiles a Sugar program into a master program plus any generated worker processor programs. */
    public static SugarMultiThread.CompileBundle compileBundle(String sugar, FuncMode mode,
                                                               SugarFunctions.LibraryIndex library, String libraryText,
                                                               SwitchStrategy switchStrategy, AssertEmit assertEmit,
                                                               boolean privileged, boolean librarySource){
        return compileInternal(sugar, mode, library, libraryText, switchStrategy, assertEmit, privileged, librarySource, true, SugarMultiThread.autoDataParallelEnabled());
    }

    private static String compile(String sugar, FuncMode mode, SugarFunctions.LibraryIndex library, String libraryText,
                                 SwitchStrategy switchStrategy, AssertEmit assertEmit, boolean privileged,
                                 boolean librarySource, boolean entrySkip){
        return compileInternal(sugar, mode, library, libraryText, switchStrategy, assertEmit, privileged, librarySource, entrySkip, SugarMultiThread.autoDataParallelEnabled()).masterCode;
    }

    private static SugarMultiThread.CompileBundle compileInternal(String sugar, FuncMode mode, SugarFunctions.LibraryIndex library, String libraryText,
                                 SwitchStrategy switchStrategy, AssertEmit assertEmit, boolean privileged,
                                 boolean librarySource, boolean entrySkip, boolean autoDataParallel){
        // The entry skip is lowered as part of the source, stored in the carrier and the marker
        // block with it, and therefore reproduced by every version that recompiles the restored
        // text (see entrySkipLine). Library text is never executed, so it gets none.
        String source = librarySource || !entrySkip ? sugar : withEntrySkip(sugar);
        Seq<LStatement> statements = librarySource
            ? SugarFunctions.readLibrary(source, privileged)
            : LAssembler.read(source, privileged);

        // LParser stops after LExecutor.maxInstructions statements and drops the rest without a word
        // (comments and blank lines are free, so a sugar source can be past that many lines at a legal
        // instruction count - 500 empty `if` blocks are 1000 statements and only 500 instructions).
        // What it drops is lost silently in two different ways, so both are refused together, ahead of
        // the containsSugar early return below - that early return used to hide the second one:
        //
        //  - the dropped tail was the entry skip this method just appended, and the head carries sugar:
        //    the carriers run once per cycle again, the exact bug the skip exists to prevent. Without
        //    sugar in the head there is no carrier, so nothing needs keeping idle and there is nothing
        //    to refuse.
        //  - the dropped tail was the sugar itself: `statements` then holds only the head, which looks
        //    like a plain vanilla program, and returning the source unchanged would store sugar text as
        //    though it had been compiled - no carrier, no skip, and text the vanilla parser cannot
        //    read. The window that dropped the tail is exactly what hides it, so this case is decided
        //    by re-parsing the whole source with the raised limit the library path already uses.
        //
        // A vanilla program past the window is refused by neither: that truncation is the vanilla
        // parser's own, it has no carrier to keep idle, and every version before Logic Sugar truncated
        // it the same way. Refusing the save is the recoverable outcome; storing a carrier-executing
        // program, or sugar text no parser can read, is not.
        boolean lostEntrySkip = !librarySource && entrySkip && containsSugar(statements)
            && !endsWithEntrySkip(statements);
        // Only worth a second parse when the window actually closed over a head that carries no sugar.
        // KEEP(save budget): the window is the vanilla processor cap, not a third-party raise of
        // LExecutor.maxInstructions (MDT's slider). Parsing further would only let an over-budget
        // program through the window and be refused later by the count check below.
        int sourceLimit = InstructionBudget.vanillaLimit();
        boolean lostSugar = !librarySource && statements.size >= sourceLimit
            && !containsSugar(statements)
            && containsSugar(SugarFunctions.readLibrary(source, privileged));
        if(lostEntrySkip || lostSugar){
            throw new IllegalArgumentException("The program's source is past the " + sourceLimit
                + "-statement parse limit, so its last statements are dropped before they can be compiled"
                + " or stored (with the entry skip enabled, the skip this save appends is one of them);"
                + " shorten the program.");
        }

        if(!containsSugar(statements)){
            // Plain vanilla programs never reach the lowering path below. A raw @__ constant in
            // `set x @__T5__` must not be stored as an ordinary null variable; constants belong in
            // expression/condition fields, which are only present when the program has sugar.
            SugarConstants.rejectUnresolved(sugar, "a plain vanilla statement");
            return new SugarMultiThread.CompileBundle(sugar, java.util.Collections.emptyMap(), java.util.Collections.emptyList());
        }

        // destIndex on begin cards is a jump comment. Older saves and hand-edited
        // carriers can leave it pointing past the program while if/for/while/switch
        // nesting is still well-formed. Re-pair from innermost blockend matching
        // before validatePairs, so restore does not depend on the comment being fresh.
        recomputeBlockDests(statements);
        validatePairs(statements);

        boolean hasConcurrency = !librarySource && SugarMultiThread.containsConcurrency(statements);
        SugarMultiThread.CompileContext mtCtx = hasConcurrency
            ? SugarMultiThread.analyze(statements, autoDataParallel)
            : new SugarMultiThread.CompileContext(false);
        Seq<LStatement> masterStatements = hasConcurrency
            ? SugarMultiThread.stripExtractedBlocks(statements)
            : statements;
        SugarMultiThread.CompileContext previousMtCtx = SugarMultiThread.enterContext(mtCtx);
        Set<String> previousUserFunctions = null;
        boolean userFunctionsEntered = false;
        boolean previousPrivilegedSensors = false;
        boolean privilegedEntered = false;
        Map<String, String> previousDeclaredKinds = null;
        boolean declaredKindsEntered = false;
        ArrayRegistry previousArrays = null;
        boolean arraysEntered = false;
        UnitPoolRegistry previousUnitPools = null;
        boolean unitPoolsEntered = false;
        ConstRegistry previousConsts = null;
        boolean constsEntered = false;
        boolean modulesCollected = false;
        try{
            Set<String> userFunctionNames = new HashSet<>();
            for(LStatement statement : statements){
                if(statement instanceof FuncDefStatement def) userFunctionNames.add(def.name);
            }
            if(library != null) userFunctionNames.addAll(library.functions.keySet());
            previousUserFunctions = ExprIntrinsics.enterUserFunctions(userFunctionNames);
            userFunctionsEntered = true;
            previousPrivilegedSensors = ExprCompiler.enterPrivilegedSensors(privileged);
            privilegedEntered = true;
            java.util.List<String> builtinSugar = new java.util.ArrayList<>(DataModules.builtinSugar());
            builtinSugar.add(logicsugar.assist.expr.SpanAccess.readBuiltin());
            builtinSugar.add(logicsugar.assist.expr.SpanAccess.writeBuiltin());
            builtinSugar.add(ContainerIntrinsics.safeReadBuiltinSugar());
            if(mtCtx.defaultDataPool() != null){
                builtinSugar.addAll(logicsugar.assist.expr.ParallelDataIntrinsics.builtinSugar(mtCtx));
            }
            SugarFunctions.LibraryIndex compileLibrary = SugarFunctions.withBuiltins(library, builtinSugar, builtinOverrides);
            java.util.List<LStatement> statementList = new java.util.ArrayList<>(statements.size);
            for(LStatement statement : statements) statementList.add(statement);
            previousDeclaredKinds = ExprIntrinsics.enterDeclaredKinds(DataModules.declaredKinds(statementList));
            declaredKindsEntered = true;
            SugarFunctions.FunctionSet functions = SugarFunctions.analyze(masterStatements, compileLibrary);

            // Array declaration cards → program-level registry: the compile-time basis for
            // resolving `buf[i]` in condition/return/argument expressions (and for the editor's
            // fold/unfold when no explicit context is active). Strict validation (duplicates,
            // overlapping ranges, illegal literals) runs before lowering and aborts the compile.
            // The function-name set is local funcdefs plus library functions; array names must
            // not shadow them. The registry is installed as a static compile-time context
            // (same pattern as currentAssertEmit) and popped in finally, so lower()/throwing
            // paths and the recompile inside verifyRestore() always see a consistent table.
            Set<String> functionNames = new HashSet<>(functions.functions.keySet());
            if(functions.library != null) functionNames.addAll(functions.library.functions.keySet());
            ArrayRegistry arrays = ArrayRegistry.compileRegistry(statements, functionNames);
            previousArrays = ArrayRegistry.enter(arrays);
            arraysEntered = true;
            ConstRegistry consts = ConstRegistry.compileRegistry(statements, functionNames);
            previousConsts = ConstRegistry.enter(consts);
            constsEntered = true;
            UnitPoolRegistry unitPools = UnitPoolRegistry.compileRegistry(statements, functionNames);
            previousUnitPools = UnitPoolRegistry.enter(unitPools);
            unitPoolsEntered = true;

            // F2: 数据模块编译期上下文（analyze 之后、lower 之前）；restore() 在 finally 统一清理。
            // 标记在 collectAll 之前置位：collectAll 会先安装上下文再逐模块 collect，任一模块
            // collect 抛错都必须由 finally 的 restore() 配对清理，否则注册表泄漏到下一次编译/编辑器渲染。
            modulesCollected = true;
            DataModules.collectAll(statementList, functionNames);

            StringBuilder out = new StringBuilder();
            if(hasConcurrency){
                SugarMultiThread.emitMasterSharedPreamble(mtCtx, out);
            }
            SugarFunctions.CallIds ids = new SugarFunctions.CallIds();
            if(mode == FuncMode.normal){
                SugarFunctions.lower(functions.main, "", functions, mode, out, ids, null, switchStrategy, assertEmit);
                java.util.List<SugarFunctions.Function> hoisted = functions.hoistOrder();
                if(!hoisted.isEmpty()){
                    if(hasConcurrency){
                        java.util.Map<String, String> loweredBodies = new java.util.LinkedHashMap<>();
                        java.util.Set<String> kept = new java.util.LinkedHashSet<>();
                        StringBuilder reachableText = new StringBuilder(out.toString());
                        for(SugarFunctions.Function fn : hoisted){
                            if(!fn.name.startsWith("__ls_builtin_")){
                                StringBuilder fb = new StringBuilder();
                                fb.append(fn.entryName()).append(":\n");
                                SugarFunctions.lower(fn.body, "func_" + fn.name + "_", functions, mode, fb, ids, fn.name, switchStrategy, assertEmit);
                                fb.append(fn.exitName()).append(":\n");
                                fb.append("set @counter ").append(fn.retName()).append('\n');
                                String bodyText = fb.toString();
                                loweredBodies.put(fn.name, bodyText);
                                kept.add(fn.name);
                                reachableText.append(bodyText);
                            }
                        }
                        boolean added = true;
                        while(added){
                            added = false;
                            String scan = reachableText.toString();
                            for(SugarFunctions.Function fn : hoisted){
                                if(kept.contains(fn.name)) continue;
                                if(scan.contains(fn.entryName())){
                                    StringBuilder fb = new StringBuilder();
                                    fb.append(fn.entryName()).append(":\n");
                                    SugarFunctions.lower(fn.body, "func_" + fn.name + "_", functions, mode, fb, ids, fn.name, switchStrategy, assertEmit);
                                    fb.append(fn.exitName()).append(":\n");
                                    fb.append("set @counter ").append(fn.retName()).append('\n');
                                    String bodyText = fb.toString();
                                    loweredBodies.put(fn.name, bodyText);
                                    kept.add(fn.name);
                                    reachableText.append(bodyText);
                                    added = true;
                                }
                            }
                        }
                        if(!kept.isEmpty()){
                            out.append("jump __ls_end always x false\n");
                            for(SugarFunctions.Function fn : hoisted){
                                String bodyText = loweredBodies.get(fn.name);
                                if(bodyText != null) out.append(bodyText);
                            }
                            out.append("__ls_end:\n");
                        }
                    }else{
                        out.append("jump __ls_end always x false\n");
                        for(SugarFunctions.Function function : hoisted){
                            out.append(function.entryName()).append(":\n");
                            SugarFunctions.lower(function.body, "func_" + function.name + "_", functions, mode, out, ids, function.name, switchStrategy, assertEmit);
                            out.append(function.exitName()).append(":\n");
                            out.append("set @counter ").append(function.retName()).append('\n');
                        }
                        out.append("__ls_end:\n");
                    }
                }
            }else{
                SugarFunctions.lower(functions.main, "", functions, mode, out, ids, null, switchStrategy, assertEmit);
            }
            if(unitPools.hasUsedSubroutines()){
                out.append("jump __ls_up_end always x false\n");
                unitPools.appendSubroutines(out);
                out.append("__ls_up_end:\n");
            }

            // Jump-thread the lowered label text (before marker/carriers): a jump whose target
            // label is immediately followed by another unconditional jump now points at the
            // final destination directly. Semantics-preserving; merges stacked structure-exit
            // defaults and jump-table hole rows that would otherwise hop twice at runtime.
            String rawLowered = hasConcurrency ? SugarMultiThread.rewriteMasterMemoryShared(out.toString(), mtCtx) : out.toString();
            String lowered = dedupConsecutiveFlagSensors(threadAlwaysJumpTargets(rawLowered));
            // Anything still in the reserved constant namespace at this point came from a raw
            // token position (plain set/op card, simple condition fields, case values, raw jump).
            // Reject it instead of writing a variable whose name vanilla will never resolve.
            SugarConstants.rejectUnresolved(lowered, "the compiled program");
            verifyLoweredLabels(lowered);

            // Persistence carriers: real "set" statements appended after the marker block. They
            // survive the vanilla parse/save round trip that drops the comment markers, and are
            // placed after them so lowered-code consumers (and the test helper) see the lowered
            // program untouched. The entry skip the program ends with keeps execution away from
            // them, so they never run; they still count toward the limit. A payload whose
            // encoded form fits carrierMaxChars keeps the exact single-carrier line every
            // previous version emitted; only a larger one is sharded (see appendCarrier), so
            // small saves keep their shape. The stored text is the source that was actually
            // compiled -- entry skip included -- so a reader that recompiles it reproduces this
            // exact instruction stream, in every version.
            String sugarPayload = source.replace("\r\n", "\n");
            String libPayload = null;
            Set<String> usedLibrary = new HashSet<>();
            for(SugarFunctions.Function function : functions.hoistOrder()){
                if(function.library) usedLibrary.add(function.name);
            }
            if(hasConcurrency && library != null && !library.functions.isEmpty()){
                for(Seq<LStatement> workerBody : mtCtx.residentWorkers.values()){
                    SugarFunctions.FunctionSet sub = SugarFunctions.analyze(workerBody, compileLibrary);
                    for(SugarFunctions.Function fn : sub.hoistOrder()){
                        if(fn.library) usedLibrary.add(fn.name);
                    }
                }
                for(SugarMultiThread.OffloadFunc off : mtCtx.offloadFuncs.values()){
                    Seq<LStatement> wrapped = new Seq<>(off.body.size + 3);
                    FuncDefStatement synth = new FuncDefStatement();
                    synth.name = "lsOffProbe_" + off.name;
                    synth.params = String.join(", ", off.params);
                    synth.destIndex = off.body.size + 1;
                    wrapped.add(synth);
                    wrapped.addAll(off.body);
                    wrapped.add(new BlockEndStatement());
                    FuncCallStatement call = new FuncCallStatement();
                    call.name = synth.name;
                    StringBuilder argList = new StringBuilder();
                    for(int ai = 0; ai < off.params.size(); ai++){
                        if(ai > 0) argList.append(", ");
                        argList.append('0');
                    }
                    call.args = argList.toString();
                    call.result = off.returnsValue ? "lsOffProbeR" : "";
                    wrapped.add(call);
                    SugarFunctions.FunctionSet sub = SugarFunctions.analyze(wrapped, compileLibrary);
                    for(SugarFunctions.Function fn : sub.hoistOrder()){
                        if(fn.library) usedLibrary.add(fn.name);
                    }
                }
            }
            if(libraryText != null && !libraryText.trim().isEmpty() && !usedLibrary.isEmpty()){
                String extracted = SugarFunctions.extractLibrarySource(libraryText, usedLibrary);
                if(!extracted.isEmpty()) libPayload = extracted;
            }
            StringBuilder carriers = new StringBuilder();
            boolean anySharded = appendCarriers(carriers, libPayload, sugarPayload);

            // LAssembler.read silently truncates at LExecutor.maxInstructions lines, so the count
            // must be computed from the emitted text itself (one instruction per non-label line).
            // Shard lines are ordinary statements and count one each; nothing here assumes the
            // old single-line carrier shape.
            // KEEP(save budget): enforcement is pinned to the vanilla 1000-instruction product
            // limit even when another mod raises LExecutor.maxInstructions.
            int instructionLimit = InstructionBudget.vanillaLimit();
            int loweredCount = countInstructions(new StringBuilder(lowered));
            int instructionCount = loweredCount + countInstructions(carriers);
            if(instructionCount > instructionLimit){
                // Never drop a source carrier to make an oversized program fit: the compiler's
                // contract is that a successful save keeps its sugar recoverable. Refusing the
                // save keeps the editor's draft (SugarLogicDialog submit catch) and never
                // overwrites the processor with a program whose source can no longer be restored.
                StringBuilder hint = new StringBuilder();
                if(mode == FuncMode.inline) hint.append(" Switch to normal mode to share function bodies.");
                if(anySharded) hint.append(" The source carrier is sharded and its shard lines exceed the instruction limit;"
                    + " the save was refused instead of dropping the source.");
                throw new IllegalArgumentException("Compiled program has " + instructionCount + " instructions; maximum is " + instructionLimit + "." + hint);
            }
            // LParser errors on the 501st label ("Too many jump locations. Max jumps: 500")
            // before it ever looks at the 1000-instruction cap. A structured loop used to emit
            // enough labels to fail that parse while still fitting in 1000 instructions.
            int jumpLocations = countJumpLocations(lowered);
            if(jumpLocations > MAX_JUMP_LOCATIONS){
                throw new IllegalArgumentException("Compiled program has " + jumpLocations
                    + " jump locations; vanilla parsers allow at most " + MAX_JUMP_LOCATIONS + ".");
            }

            Map<String, String> workerCodes = hasConcurrency && mtCtx.hasAnyWorkerOutput()
                ? SugarMultiThread.buildWorkerPrograms(mtCtx, functions, mode, switchStrategy, assertEmit, privileged)
                : java.util.Collections.emptyMap();

            StringBuilder result = new StringBuilder(lowered);
            appendMarker(result, source);
            result.append(carriers);
            return new SugarMultiThread.CompileBundle(result.toString(), workerCodes, java.util.Collections.emptyList());
        }finally{
            if(modulesCollected) DataModules.restore();
            if(unitPoolsEntered) UnitPoolRegistry.restore(previousUnitPools);
            if(constsEntered) ConstRegistry.restore(previousConsts);
            if(arraysEntered) ArrayRegistry.restore(previousArrays);
            if(declaredKindsEntered) ExprIntrinsics.restoreDeclaredKinds(previousDeclaredKinds);
            if(privilegedEntered) ExprCompiler.restorePrivilegedSensors(previousPrivilegedSensors);
            if(userFunctionsEntered) ExprIntrinsics.restoreUserFunctions(previousUserFunctions);
            SugarMultiThread.restoreContext(previousMtCtx);
        }
    }

    /** The merged library for editing a stored program: embedded functions first, then
     *  local functions the embedded ones do not shadow. Both sources are salvaged through
     *  {@link SugarFunctions#sanitizedLibrary} before merging, so a damaged local file yields
     *  an index with the recoverable functions instead of silently null. The text mirrors the
     *  index, so the compiler can re-extract the used subset from it when saving
     *  (self-correcting). */
    public static EffectiveLibrary effectiveLibrary(String code, SugarFunctions.LibraryIndex local, String localText){
        // the caller-provided local index is advisory; the sanitized local text is authoritative
        String embeddedText = libraryFromCode(code);
        String embedded = embeddedText == null ? "" : embeddedText.trim();
        Set<String> embeddedNames = new HashSet<>();
        String embeddedSource = "";
        SugarFunctions.SanitizedLibrary sanitizedEmbedded = null;
        if(!embedded.isEmpty()){
            sanitizedEmbedded = SugarFunctions.sanitizedLibrary(embedded);
            embeddedSource = sanitizedEmbedded.text;
            for(String name : sanitizedEmbedded.index.functions.keySet()) embeddedNames.add(name);
        }
        StringBuilder text = new StringBuilder(embeddedSource);
        SugarFunctions.SanitizedLibrary sanitizedLocal = null;
        if(localText != null && !localText.trim().isEmpty()){
            sanitizedLocal = SugarFunctions.sanitizedLibrary(localText);
            Set<String> extras = new HashSet<>(sanitizedLocal.index.functions.keySet());
            extras.removeAll(embeddedNames);
            if(!extras.isEmpty()){
                // Extract from the sanitized text: raw slices could copy damaged duplicates.
                // The slice is appended AFTER the embedded subset and destIndex values are
                // absolute statement indices of the merged text, so it must be rebased by the
                // statement count already in the builder (the '\n' separator is a blank line
                // and consumes no index). Without the rebase every appended funcdef points back
                // into the prefix, is rejected as damaged, and the function is silently dropped
                // from the effective library.
                String extracted = SugarFunctions.extractLibrarySource(sanitizedLocal.text, extras,
                    SugarFunctions.readLibrary(text.toString(), true).size);
                if(!extracted.isEmpty()){
                    if(text.length() > 0) text.append('\n');
                    text.append(extracted);
                }
            }
        }
        String effectiveText = text.toString();
        // nothing to merge (no embedded carrier and no local file) behaves like an unavailable
        // library; otherwise the sanitized merge is always valid, but keeps the sources' damage
        // state so unresolved calls can point the user at the repair path
        SugarFunctions.LibraryIndex effective = null;
        if(!effectiveText.trim().isEmpty()){
            effective = SugarFunctions.sanitizedLibrary(effectiveText).index;
            boolean damaged = (sanitizedEmbedded != null && sanitizedEmbedded.damaged)
                || (sanitizedLocal != null && sanitizedLocal.damaged);
            if(damaged){
                effective.damaged = true;
                if(effective.warnings.isEmpty()){
                    effective.warnings = new java.util.ArrayList<>();
                    if(sanitizedEmbedded != null && !sanitizedEmbedded.warnings.isEmpty()){
                        effective.warnings.addAll(sanitizedEmbedded.warnings);
                    }
                    if(sanitizedLocal != null && !sanitizedLocal.warnings.isEmpty()){
                        effective.warnings.addAll(sanitizedLocal.warnings);
                    }
                }
            }
        }
        return new EffectiveLibrary(effective, effectiveText);
    }

    /** Parsed library index plus the text it was built from. */
    public static final class EffectiveLibrary{
        public final SugarFunctions.LibraryIndex index;
        public final String text;

        public EffectiveLibrary(SugarFunctions.LibraryIndex index, String text){
            this.index = index;
            this.text = text;
        }
    }

    /** Appends the persistence carriers for the library and sugar payloads; returns whether
     *  any payload exceeded the single-carrier limit (and was sharded). */
    private static boolean appendCarriers(StringBuilder out, String libPayload, String sugarPayload){
        boolean oversize = false;
        if(libPayload != null) oversize = appendCarrier(out, carrierLibPrefix, carrierLibShardPrefix, libPayload);
        if(appendCarrier(out, carrierSugarPrefix, carrierSugarShardPrefix, sugarPayload)) oversize = true;
        return oversize;
    }

    /** Appends one carrier as real "set" statements. A payload whose encoded form fits
     *  {@link #carrierMaxChars} keeps the exact single-line shape every LogicSugar version
     *  has emitted ({@code set <prefix>"<encoded>"}). A larger payload is split into
     *  consecutive {@code set <shardPrefix>N "<chunk>"} shards numbered from 1, each chunk
     *  within the limit, so every shard line stays under the LParser string cap; readers
     *  reassemble them by the continuous numbering. Never dropped: when shard lines would push
     *  the program past the instruction budget, compilation is refused so the source cannot be
     *  silently lost. Returns whether the payload exceeded the single-carrier limit. */
    private static boolean appendCarrier(StringBuilder out, String prefix, String shardPrefix, String text){
        String encoded = encode(text);
        if(encoded.length() <= carrierMaxChars){
            out.append(prefix).append(encoded).append("\"\n");
            return false;
        }
        int shards = (encoded.length() + carrierMaxChars - 1) / carrierMaxChars;
        for(int i = 0; i < shards; i++){
            out.append(shardPrefix).append(i + 1).append(" \"")
                .append(encoded, i * carrierMaxChars, Math.min((i + 1) * carrierMaxChars, encoded.length()))
                .append("\"\n");
        }
        return true;
    }

    /**
     * Second-line guard on the lowered symbolic stream: every symbolic {@code jump} target
     * must resolve to a label in the same stream, and generated function entry/exit (or
     * inline ret/exit) labels must exist in pairs. Runs after lowering/optimization passes
     * and before markers/carriers are appended: {@code verifyRestore}'s read/write
     * normalization folds labels into numeric indices, so only the symbolic text exposes
     * this. Dynamic {@code set @counter <var>} return slots are variables rather than
     * labels and are covered by runtime nested-call tests instead.
     */
    private static void verifyLoweredLabels(String lowered){
        java.util.Set<String> labels = new java.util.HashSet<>();
        java.util.List<String> jumps = new java.util.ArrayList<>();
        for(String rawLine : lowered.split("\n", -1)){
            String line = rawLine.trim();
            if(line.isEmpty() || line.startsWith("#")) continue;
            if(line.endsWith(":") && line.indexOf(' ') < 0 && line.length() > 1){
                labels.add(line.substring(0, line.length() - 1));
            }else if(line.startsWith("jump ")){
                String[] parts = line.split("\\s+");
                if(parts.length >= 2 && !parts[1].isEmpty()) jumps.add(parts[1]);
            }
        }
        for(String target : jumps){
            if(isNumericLabelTarget(target) || target.charAt(0) == '@') continue;
            if(!labels.contains(target)){
                throw new IllegalArgumentException("internal error: lowered program jumps to undefined label '"
                    + target + "'");
            }
        }
        for(String label : labels){
            if(label.startsWith("__ls_func_") && label.endsWith("_entry")){
                String base = label.substring(0, label.length() - "_entry".length());
                if(!labels.contains(base + "_exit")){
                    throw new IllegalArgumentException("internal error: lowered function label '" + label
                        + "' has no matching exit label");
                }
            }else if(label.startsWith("__ls_func_") && label.endsWith("_exit")){
                String base = label.substring(0, label.length() - "_exit".length());
                if(!labels.contains(base + "_entry")){
                    throw new IllegalArgumentException("internal error: lowered function label '" + label
                        + "' has no matching entry label");
                }
            }else if(label.startsWith("__ls_i_") && label.endsWith("_ret")){
                String base = label.substring(0, label.length() - "_ret".length());
                if(!labels.contains(base + "_exit")){
                    throw new IllegalArgumentException("internal error: lowered inline label '" + label
                        + "' has no matching exit label");
                }
            }else if(label.startsWith("__ls_i_") && label.endsWith("_exit")){
                String base = label.substring(0, label.length() - "_exit".length());
                if(!labels.contains(base + "_ret")){
                    throw new IllegalArgumentException("internal error: lowered inline label '" + label
                        + "' has no matching ret label");
                }
            }
        }
    }

    private static boolean isNumericLabelTarget(String target){
        if(target.isEmpty()) return false;
        int start = target.charAt(0) == '-' || target.charAt(0) == '+' ? 1 : 0;
        if(start >= target.length()) return false;
        boolean dot = false;
        for(int i = start; i < target.length(); i++){
            char c = target.charAt(i);
            if(c == '.' && !dot){
                dot = true;
            }else if(c < '0' || c > '9'){
                return false;
            }
        }
        return true;
    }

    /** Joins a sharded carrier ({@code set <shardPrefix>N "<payload>"} lines). The last
     *  shard-shaped line anchors the set; walking back over the contiguous run must produce
     *  consecutive numbers down to 1 — a gap, a repeat or a damaged shard means this was
     *  not a compiler-made shard set, and null is returned so the caller falls back to the
     *  single-carrier shape. The encoded payloads are concatenated in number order and
     *  decoded once: chunk boundaries always land on 4-char base64 groups, but a UTF-8
     *  sequence could still straddle them, so the bytes must be joined before decoding. */
    private static String joinShardedCarrier(String[] lines, String shardPrefix){
        int anchor = -1, top = -1;
        for(int i = lines.length - 1; i >= 0; i--){
            String line = lines[i];
            if(!line.endsWith("\"")) continue;
            top = carrierShardNumber(line, shardPrefix);
            if(top > 0){
                anchor = i;
                break;
            }
        }
        if(anchor < 0) return null;
        java.util.List<String> parts = new java.util.ArrayList<>();
        int number = top;
        for(int i = anchor; i >= 0 && number >= 1; i--){
            String line = lines[i];
            if(!line.endsWith("\"") || carrierShardNumber(line, shardPrefix) != number) return null;
            parts.add(line.substring(shardPayloadStart(line, shardPrefix), line.length() - 1));
            number--;
        }
        if(number != 0) return null; // numbering did not run down to 1: gap, not a shard set
        StringBuilder encoded = new StringBuilder();
        for(int i = parts.size() - 1; i >= 0; i--) encoded.append(parts.get(i));
        try{
            return decode(encoded.toString());
        }catch(Exception ignored){
            return null; // damaged shards: fall back to the single-carrier shape
        }
    }

    /** The shard number of a {@code set <shardPrefix>N "<payload>"} line, or -1 when the
     *  line does not have the exact shape: the base prefix, a purely numeric suffix, then a
     *  space and the opening quote of a non-empty payload. */
    private static int carrierShardNumber(String line, String shardPrefix){
        if(!line.startsWith(shardPrefix)) return -1;
        int i = shardPrefix.length();
        int number = 0, digits = 0;
        while(i < line.length() && line.charAt(i) >= '0' && line.charAt(i) <= '9'){
            number = number * 10 + (line.charAt(i) - '0');
            digits++;
            i++;
        }
        // the digit-run cap doubles as an overflow guard; shards start at 1
        if(digits == 0 || digits > 6 || number <= 0) return -1;
        if(i + 2 >= line.length() || line.charAt(i) != ' ' || line.charAt(i + 1) != '"') return -1;
        return number;
    }

    /** Payload start index (just after the opening quote) of a line already validated by
     *  {@link #carrierShardNumber}. */
    private static int shardPayloadStart(String line, String shardPrefix){
        int i = shardPrefix.length();
        while(i < line.length() && line.charAt(i) >= '0' && line.charAt(i) <= '9') i++;
        return i + 2; // skip the space and the opening quote
    }

    /** Whether stored code carries a sugar persistence carrier in either shape (single or
     *  sharded). Line-level recognition like the old single-shape scan: the first
     *  carrier-shaped line from the end decides, mirroring what restore() attempts first. */
    private static boolean hasSugarCarrier(String code){
        if(code == null || code.isEmpty()) return false;
        String[] lines = code.replace("\r\n", "\n").split("\n", -1);
        for(int i = lines.length - 1; i >= 0; i--){
            String line = lines[i];
            if(!line.endsWith("\"")) continue;
            if(line.startsWith(carrierSugarPrefix) || carrierShardNumber(line, carrierSugarShardPrefix) > 0) return true;
        }
        return false;
    }

    /** Whether stored code was compiled by Logic Sugar (carries the persistence carrier,
     *  single or sharded). */
    public static boolean isSugarProgram(String code){
        return code != null && hasSugarCarrier(code);
    }

    /**
     * Encodes carrier text as UTF-8 Base64 via arc's coder (minSdk 21 forbids java.util.Base64),
     * optionally using raw Deflate with a {@code "z:"} prefix when compression shrinks the payload
     * substantially (avoiding sharding on large programs while keeping tiny or incompressible
     * payloads byte-for-byte in legacy raw Base64).
     */
    public static String encode(String text){
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        String rawEncoded = new String(Base64Coder.encode(utf8));
        byte[] compressed = deflateRaw(utf8);
        if(compressed != null){
            String compressedEncoded = COMPRESSED_CARRIER_PREFIX + new String(Base64Coder.encode(compressed));
            if(compressedEncoded.length() < rawEncoded.length()
                && (long)compressedEncoded.length() * 100L < (long)rawEncoded.length() * 72L){
                return compressedEncoded;
            }
        }
        return rawEncoded;
    }

    /** Decodes either a raw-Deflate {@code "z:"}-prefixed carrier or a legacy raw UTF-8 Base64 carrier. */
    public static String decode(String text){
        if(text != null && text.startsWith(COMPRESSED_CARRIER_PREFIX)){
            byte[] compressed = Base64Coder.decode(text.substring(COMPRESSED_CARRIER_PREFIX.length()));
            return new String(inflateRaw(compressed, MAX_INFLATED_CARRIER_BYTES), StandardCharsets.UTF_8);
        }
        return new String(Base64Coder.decode(text), StandardCharsets.UTF_8);
    }

    private static byte[] deflateRaw(byte[] input){
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        try{
            deflater.setInput(input);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, input.length / 2));
            byte[] buf = new byte[4096];
            while(!deflater.finished()){
                int n = deflater.deflate(buf);
                if(n > 0) out.write(buf, 0, n);
                else if(deflater.needsInput()) break;
            }
            return out.toByteArray();
        }finally{
            deflater.end();
        }
    }

    private static byte[] inflateRaw(byte[] input, int maxBytes){
        Inflater inflater = new Inflater(true);
        try{
            inflater.setInput(input);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, Math.max(64, input.length * 2)));
            byte[] buf = new byte[4096];
            int total = 0;
            while(!inflater.finished()){
                int n = inflater.inflate(buf);
                if(n == 0){
                    if(inflater.needsInput() || inflater.needsDictionary()){
                        throw new IllegalArgumentException("Truncated or invalid compressed carrier payload");
                    }
                    break;
                }
                total += n;
                if(total > maxBytes){
                    throw new IllegalArgumentException("Compressed carrier exceeds maximum inflated size (" + maxBytes + " bytes)");
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }catch(DataFormatException e){
            throw new IllegalArgumentException("Invalid compressed carrier payload: " + e.getMessage(), e);
        }finally{
            inflater.end();
        }
    }

    public static boolean[] invalidStatements(Seq<LStatement> statements){
        boolean[] invalid = new boolean[statements.size];
        boolean[] claimed = new boolean[statements.size];

        for(int i = 0; i < statements.size; i++){
            if(!(statements.get(i) instanceof BeginStatement begin)) continue;
            int destination = begin.destIndex;
            if(destination <= i || destination >= statements.size || !(statements.get(destination) instanceof BlockEndStatement)){
                invalid[i] = true;
            }else if(claimed[destination]){
                invalid[i] = true;
            }else{
                claimed[destination] = true;
            }
        }

        for(int i = 0; i < statements.size; i++){
            if(statements.get(i) instanceof BlockEndStatement && !claimed[i]) invalid[i] = true;
        }

        Deque<Integer> ends = new ArrayDeque<>();
        for(int i = 0; i < statements.size; i++){
            while(!ends.isEmpty() && ends.peek() < i) ends.pop();
            if(statements.get(i) instanceof BeginStatement begin && begin.destIndex > i && begin.destIndex < statements.size){
                if(!ends.isEmpty() && begin.destIndex > ends.peek()) invalid[i] = true;
                ends.push(begin.destIndex);
            }
        }

        int[] switchOwner = switchOwners(statements);
        int[] breakOwner = breakOwners(statements);
        int[] continueOwner = continueOwners(statements);
        int[] ifOwner = ifOwners(statements);
        int[] funcOwner = funcOwners(statements);
        boolean[] defaultBad = SugarFunctions.defaultViolations(statements, switchOwner);
        for(int i = 0; i < statements.size; i++){
            if(statements.get(i) instanceof CaseStatement && switchOwner[i] < 0){
                invalid[i] = true;
            }
            // a default outside a switch, or a second default of the same switch: the compile
            // path refuses both, so the card has to be red before the save is attempted
            if(defaultBad[i]){
                invalid[i] = true;
            }
            if(statements.get(i) instanceof BreakStatement && breakOwner[i] < 0){
                invalid[i] = true;
            }
            if(statements.get(i) instanceof ContinueStatement && continueOwner[i] < 0){
                invalid[i] = true;
            }
            if(statements.get(i) instanceof ElseIfStatement && ifOwner[i] < 0){
                invalid[i] = true;
            }
            if(statements.get(i) instanceof ElseStatement && ifOwner[i] < 0){
                invalid[i] = true;
            }
            // return is only legal inside a function body; mirror the compile-time
            // "return ... is outside a function" error in the editor (red marking)
            if(statements.get(i) instanceof FuncDefStatement def
                && SugarFunctions.funcDefDeclarationProblem(def, false) != null){
                // The declaration itself (name, parameters, ~/value returns). Body-dependent
                // errors (a `value` function without a value return, a `~` function with one)
                // need the whole function and are reported by the compile path only, exactly
                // like the editor's other declaration cards.
                invalid[i] = true;
            }
            if(statements.get(i) instanceof ReturnStatement ret){
                if(funcOwner[i] < 0){
                    invalid[i] = true;
                }else if(!ret.expr.isEmpty() && !validConditionExpression(ret.expr, statements)){
                    // return 表达式本身非法（如 a1.1 = 变量后接数字成员）时编译期会抛错，
                    // 编辑期必须同步标红，否则保存/编译失败但编辑器毫无提示。
                    invalid[i] = true;
                }
            }
            if(statements.get(i) instanceof IfBeginStatement ifBegin && ifBegin.expressionMode){
                invalid[i] |= !validConditionExpression(ifBegin.conditionExpr, statements);
            }
            if(statements.get(i) instanceof ElseIfStatement elseIf && elseIf.expressionMode){
                invalid[i] |= !validConditionExpression(elseIf.conditionExpr, statements);
            }
            if(statements.get(i) instanceof WhileBeginStatement whileBegin && whileBegin.expressionMode){
                invalid[i] |= !validConditionExpression(whileBegin.conditionExpr, statements);
            }
            if(statements.get(i) instanceof ForBeginStatement forBegin && forBegin.expressionMode){
                invalid[i] |= !validConditionExpression(forBegin.conditionExpr, statements);
            }
        }

        SugarMultiThread.markInvalid(statements, invalid);

        // an if chain may have at most one else, and no elif may follow it (shared rule,
        // also enforced by the compile path and the library builder)
        boolean[] ifBad = SugarFunctions.ifChainViolations(statements, ifOwner);
        for(int i = 0; i < statements.size; i++){
            if(ifBad[i]) invalid[i] = true;
        }

        // function calls whose name resolves nowhere are marked invalid (library is loaded lazily)
        Set<String> local = new HashSet<>();
        for(LStatement statement : statements){
            if(statement instanceof FuncDefStatement def) local.add(def.name);
        }
        SugarFunctions.LibraryIndex library = SugarFunctions.library();
        // F2: 注入的内置函数名（数据模块 + span 寻址），编辑器里对内置 funccall 不标红。
        // span 的两个函数不参与发射，但会并进本次编译的函数库，编辑器判“未定义”必须同口径。
        Set<String> builtinNames = new HashSet<>(DataModules.builtinFunctionNames());
        builtinNames.addAll(SpanAccess.builtinFunctionNames());
        builtinNames.add(ContainerIntrinsics.BUILTIN_SAFE_READ);
        for(int i = 0; i < statements.size; i++){
            if(statements.get(i) instanceof FuncCallStatement call){
                if(!local.contains(call.name)
                    && (library == null || !library.functions.containsKey(call.name))
                    && !builtinNames.contains(call.name)){
                    invalid[i] = true;
                }
                // 实参表达式非法（如 a1.1）时编译期会抛错，编辑期同步标红；
                // 用括号感知的 splitArgs 拆分，避免 max(1, 2) 这类嵌套实参被朴素逗号切分误伤
                if(!call.args.isEmpty()){
                    for(String arg : SugarFunctions.splitArgs(call.args)){
                        if(!validConditionExpression(arg, statements)){
                            invalid[i] = true;
                            break;
                        }
                    }
                }
            }
        }

        // array 声明卡的字段级问题（重名/同内存块区间重叠/非法 base/size/与函数重名）在
        // 编辑期同步标红；严格校验仍由编译路径（compileRegistry）拦截保存
        Set<String> arrayReservedNames = new HashSet<>(local);
        if(library != null) arrayReservedNames.addAll(library.functions.keySet());
        ArrayRegistry.markInvalidStatements(statements, invalid, arrayReservedNames);
        ConstRegistry.markInvalidStatements(statements, invalid, arrayReservedNames);
        ConstRegistry prevInvalidConsts = ConstRegistry.enter(ConstRegistry.lenientRegistry(statements));
        try{
            for(int i = 0; i < statements.size; i++){
                if(statements.get(i) instanceof SugarStatements.PrintFmtStatement fmt){
                    try{
                        for(String[] part : SugarStatements.PrintFmtStatement.parseTemplateParts(fmt.template)){
                            if("expr".equals(part[0]) && !validConditionExpression(part[1], statements)){
                                invalid[i] = true;
                                break;
                            }
                        }
                    }catch(Exception ignored){ invalid[i] = true; }
                }
            }
        }finally{
            ConstRegistry.restore(prevInvalidConsts);
        }
        // F2: 数据模块自有声明卡的字段级标红（record/stack/... 的注册表校验）
        java.util.List<LStatement> statementList = new java.util.ArrayList<>(statements.size);
        for(LStatement statement : statements) statementList.add(statement);
        DataModules.markInvalid(statementList, invalid, arrayReservedNames);
        // 运算卡的实参标红（引用不存在的结构、参数个数不符、表达式非法、缺少目标变量）：
        // 走与编译期同一条 compileForcedIntrinsic，编辑期不另立一份参数校验规则
        DataModules.markInvalidCalls(statementList, invalid, arrayReservedNames);
        return invalid;
    }

    private static boolean validConditionExpression(String expression, Seq<LStatement> statements){
        try{
            ExprCompiler.compile("__ls_cond_check", expression, conditionChecker(statements));
            return true;
        }catch(Exception ignored){
            return false;
        }
    }

    /** 条件表达式里的函数名校验：本地 funcdef + 库函数 + 数据模块 intrinsic（数学函数由 ExprCompiler 内置）。 */
    private static ExprCompiler.FunctionChecker conditionChecker(Seq<LStatement> statements){
        Set<String> names = new HashSet<>();
        for(LStatement statement : statements){
            if(statement instanceof FuncDefStatement def) names.add(def.name);
        }
        SugarFunctions.LibraryIndex library = SugarFunctions.library();
        if(library != null) names.addAll(library.functions.keySet());
        // F2: 数据模块的表达式函数名（sum/avg/count/... 与 record 成员）在条件表达式里合法
        names.addAll(ExprIntrinsics.intrinsicNames());
        names.addAll(DataModules.builtinFunctionNames());
        return names::contains;
    }

    public static FuncMode currentMode(){
        try{
            if(Core.settings != null){
                return FuncMode.parse(Core.settings.getString("logicsugar.funcMode", "normal"));
            }
        }catch(Exception ignored){
            // settings unavailable (e.g. self-test environment): fall back to normal
        }
        return FuncMode.normal;
    }

    /** The user-selected switch lowering strategy (auto when settings are unavailable). */
    public static SwitchStrategy currentStrategy(){
        try{
            if(Core.settings != null){
                return SwitchStrategy.parse(Core.settings.getString("logicsugar.switchStrategy", "auto"));
            }
        }catch(Exception ignored){
            // settings unavailable (e.g. self-test environment): fall back to auto
        }
        return SwitchStrategy.auto;
    }

    /** The user-selected debug-line emission shape (strip when settings are unavailable).
     *  Hard project requirement: multiplayer saves must stay vanilla-parseable, and emitted
     *  debug instructions degrade to InvalidStatement on vanilla clients — so debug builds
     *  only exist in single-player/editor sessions (net inactive). The explicit
     *  {@code compile(..., AssertEmit)} overload bypasses this gate on purpose: it is used
     *  by the verification matrix and self-tests, never by the save path.
     *
     *  <p>KEEP(P4) — the {@code Vars.net.active() → strip} branch is the multiplayer safety
     *  net and must survive any MDT decoupling. Deleting it would let a single-player debug
     *  build leak debug instructions into a networked save, which vanilla clients cannot
     *  parse and which shifts every jump target there.</p> */
    public static AssertEmit currentAssertEmit(){
        if(Vars.net != null && Vars.net.active()) return AssertEmit.strip;
        try{
            if(Core.settings != null){
                return AssertEmit.parse(Core.settings.getString("logicsugar.assertEmit", "strip"));
            }
        }catch(Exception ignored){
            // settings unavailable (e.g. self-test environment): fall back to strip
        }
        return AssertEmit.strip;
    }

    /** Package-private rather than private so the headless self-test can pin the early-return
     *  decision directly ({@code DebugPassthroughTest}); production only calls it in this file. */
    static boolean containsSugar(Seq<LStatement> statements){
        // every LogicSugar-owned card (SugarStatements structures, data declarations, expression
        // cards) descends from SugarStatement; vanilla statements never do. Debug passthrough
        // lines count too: they are not cards, but they do change the saved stream (strip drops
        // them, emit keeps them), so the program must go through lowering instead of the
        // plain-vanilla early return — otherwise a strip save would keep them. Recognised by the
        // written text (SugarDebugLines.isDebugStatement), because with MDT installed the parsed
        // statement is MDT's class rather than this mod's SugarDebugLines.Line.
        for(LStatement statement : statements){
            if(statement instanceof SugarStatements.SugarStatement
                || SugarDebugLines.isDebugStatement(statement)) return true;
        }
        return false;
    }

    /**
     * Rewrites stale {@code destIndex} comments in restored Sugar source when begin/end
     * nesting is unambiguous. Byte-identical when dests are already correct, so healthy
     * carriers keep their exact source. Parse failures and unbalanced blocks leave the
     * decoded text untouched (verifyRestore / decompiler inference still apply).
     *
     * <p>Every line that is not a statement (comments — expression-card markers among them —
     * and blank lines) stays exactly where it was: re-serializing the statements alone dropped
     * them, which silently downgraded a single-line expression card into a plain set/op block
     * on the next open, because the marker comment is the only evidence that the line was a
     * card.</p>
     */
    static String rewriteStaleBlockDests(String sugar){
        if(sugar == null || sugar.isEmpty()) return sugar;
        try{
            Seq<LStatement> statements = LAssembler.read(sugar, true);
            int[] before = snapshotDests(statements);
            if(!recomputeBlockDests(statements)) return sugar;
            if(Arrays.equals(before, snapshotDests(statements))) return sugar;
            return writeStatementsKeepingComments(sugar, statements);
        }catch(Throwable ignored){
            return sugar;
        }
    }

    /**
     * {@link #writeStatements} for a text whose non-statement lines must survive: statements are
     * re-serialized in place, everything else (comments, labels, blank lines) is copied
     * verbatim. {@link LAssembler#read} drops comments and labels, so writing the statement list
     * back is only equivalent when the caller does not care about them.
     */
    private static String writeStatementsKeepingComments(String sugar, Seq<LStatement> statements){
        String normalized = sugar.replace("\r\n", "\n");
        boolean trailingNewline = normalized.endsWith("\n");
        String[] lines = normalized.split("\n", -1);
        int count = lines.length;
        if(trailingNewline && count > 0 && lines[count - 1].isEmpty()) count--;

        StringBuilder out = new StringBuilder();
        int next = 0;
        for(int i = 0; i < count; i++){
            if(next < statements.size && isStatementLine(lines[i])){
                statements.get(next++).write(out);
            }else{
                out.append(lines[i]);
            }
            if(i + 1 < count) out.append('\n');
        }
        if(trailingNewline) out.append('\n');
        return out.toString();
    }

    /** Whether a source line holds a statement: not blank, not a comment, not a bare label.
     *  This is the same rule {@link LParser} uses to decide what becomes a statement. */
    private static boolean isStatementLine(String line){
        String trimmed = line.trim();
        if(trimmed.isEmpty() || trimmed.startsWith("#")) return false;
        return !(trimmed.endsWith(":") && trimmed.indexOf(' ') < 0 && trimmed.indexOf('\t') < 0);
    }

    /**
     * Pairs each {@link BeginStatement} with its matching {@link BlockEndStatement} by
     * innermost-first nesting and writes the resulting dest indices. This is the unique
     * non-crossing pairing, so a well-formed dest comment is left unchanged. Returns false
     * when begins and ends cannot be paired (leftover begin or extra {@code blockend}).
     */
    static boolean recomputeBlockDests(Seq<LStatement> statements){
        if(statements == null || statements.isEmpty()) return true;
        int n = statements.size;
        int[] paired = new int[n];
        Arrays.fill(paired, -1);
        Deque<Integer> stack = new ArrayDeque<>();
        for(int i = 0; i < n; i++){
            LStatement statement = statements.get(i);
            if(statement instanceof BeginStatement){
                stack.push(i);
            }else if(statement instanceof BlockEndStatement){
                if(stack.isEmpty()) return false;
                paired[stack.pop()] = i;
            }
        }
        if(!stack.isEmpty()) return false;
        for(int i = 0; i < n; i++){
            if(paired[i] < 0) continue;
            ((BeginStatement)statements.get(i)).destIndex = paired[i];
        }
        return true;
    }

    private static int[] snapshotDests(Seq<LStatement> statements){
        int[] dests = new int[statements.size];
        for(int i = 0; i < statements.size; i++){
            LStatement statement = statements.get(i);
            dests[i] = statement instanceof BeginStatement begin ? begin.destIndex : Integer.MIN_VALUE;
        }
        return dests;
    }

    /**
     * The Sugar source line a comment marker entry carries
     * ({@code # @logic-sugar-line <line>}), or null when the line is not one. The marker block is
     * the second carrier shape, so this is also how the decompiler reaches the expression-card
     * markers a saved program keeps there.
     */
    public static String markerSourceOf(String line){
        return line != null && line.startsWith(markerLine) ? line.substring(markerLine.length()) : null;
    }

    private static String writeStatements(Seq<LStatement> statements){
        StringBuilder out = new StringBuilder();
        for(LStatement statement : statements){
            statement.write(out);
            out.append('\n');
        }
        return out.toString();
    }

    private static void validatePairs(Seq<LStatement> statements){
        boolean[] claimed = new boolean[statements.size];
        for(int i = 0; i < statements.size; i++){
            LStatement statement = statements.get(i);
            if(!(statement instanceof BeginStatement begin)) continue;
            int destination = begin.destIndex;
            if(destination <= i || destination >= statements.size || !(statements.get(destination) instanceof BlockEndStatement)){
                throw error(statement.typeName(), i, "must point to a block end below it");
            }
            if(claimed[destination]) throw error(statement.typeName(), i, "shares an end block with another begin block");
            claimed[destination] = true;
        }

        for(int i = 0; i < statements.size; i++){
            LStatement statement = statements.get(i);
            if(statement instanceof BlockEndStatement && !claimed[i]){
                throw error(statement.typeName(), i, "has no matching begin block");
            }
        }

        Deque<Integer> ends = new ArrayDeque<>();
        for(int i = 0; i < statements.size; i++){
            while(!ends.isEmpty() && ends.peek() < i) ends.pop();
            if(statements.get(i) instanceof BeginStatement begin){
                if(!ends.isEmpty() && begin.destIndex > ends.peek()){
                    throw error(begin.typeName(), i, "crosses another structured block");
                }
                ends.push(begin.destIndex);
            }
        }
    }

    private static int[] switchOwners(Seq<LStatement> statements){
        int[] result = new int[statements.size];
        java.util.Arrays.fill(result, -1);
        Deque<Integer> stack = new ArrayDeque<>();
        for(int i = 0; i < statements.size; i++){
            while(!stack.isEmpty() && ((SwitchBeginStatement)statements.get(stack.peek())).destIndex < i) stack.pop();
            if(!stack.isEmpty()) result[i] = stack.peek();
            if(statements.get(i) instanceof SwitchBeginStatement) stack.push(i);
        }
        return result;
    }

    /** Returns the innermost enclosing if block index for each statement. */
    private static int[] ifOwners(Seq<LStatement> statements){
        int[] result = new int[statements.size];
        java.util.Arrays.fill(result, -1);
        Deque<Integer> stack = new ArrayDeque<>();
        for(int i = 0; i < statements.size; i++){
            while(!stack.isEmpty() && ((IfBeginStatement)statements.get(stack.peek())).destIndex < i) stack.pop();
            if(!stack.isEmpty()) result[i] = stack.peek();
            if(statements.get(i) instanceof IfBeginStatement) stack.push(i);
        }
        return result;
    }

    private static boolean isLoopScopeBarrier(LStatement st){
        return st instanceof SugarStatements.ParallelForBeginStatement
            || st instanceof SugarStatements.WorkerBeginStatement
            || st instanceof SugarStatements.OffloadDefStatement
            || st instanceof FuncDefStatement;
    }

    /** Returns the innermost enclosing structure that accepts a break statement. */
    private static int[] breakOwners(Seq<LStatement> statements){
        int[] result = new int[statements.size];
        java.util.Arrays.fill(result, -1);
        Deque<Integer> stack = new ArrayDeque<>();
        for(int i = 0; i < statements.size; i++){
            while(!stack.isEmpty() && ((BeginStatement)statements.get(stack.peek())).destIndex < i) stack.pop();
            if(!stack.isEmpty() && !isLoopScopeBarrier(statements.get(stack.peek()))) result[i] = stack.peek();
            LStatement st = statements.get(i);
            if(st instanceof WhileBeginStatement || st instanceof SwitchBeginStatement
                || st instanceof ForBeginStatement || st instanceof UnitForBeginStatement
                || isLoopScopeBarrier(st)) stack.push(i);
        }
        return result;
    }
    
    /** Returns the innermost enclosing loop that accepts a continue statement. */
    private static int[] continueOwners(Seq<LStatement> statements){
        int[] result = new int[statements.size];
        java.util.Arrays.fill(result, -1);
        Deque<Integer> stack = new ArrayDeque<>();
        for(int i = 0; i < statements.size; i++){
            while(!stack.isEmpty() && ((BeginStatement)statements.get(stack.peek())).destIndex < i) stack.pop();
            if(!stack.isEmpty() && !isLoopScopeBarrier(statements.get(stack.peek()))) result[i] = stack.peek();
            LStatement st = statements.get(i);
            if(st instanceof WhileBeginStatement || st instanceof ForBeginStatement
                || st instanceof UnitForBeginStatement || isLoopScopeBarrier(st)) stack.push(i);
        }
        return result;
    }

    /** Returns the innermost enclosing function definition for each statement (-1 if none).
     *  Mirrors the compile-time function scope: a statement is "inside a function" iff it
     *  lies strictly between a FuncDefStatement and the block end it points to. */
    private static int[] funcOwners(Seq<LStatement> statements){
        int[] result = new int[statements.size];
        java.util.Arrays.fill(result, -1);
        Deque<Integer> stack = new ArrayDeque<>();
        for(int i = 0; i < statements.size; i++){
            while(!stack.isEmpty() && ((BeginStatement)statements.get(stack.peek())).destIndex < i) stack.pop();
            if(!stack.isEmpty()) result[i] = stack.peek();
            if(statements.get(i) instanceof FuncDefStatement
                || statements.get(i) instanceof SugarStatements.OffloadDefStatement) stack.push(i);
        }
        return result;
    }

    /** Vanilla {@code LParser} refuses the 501st jump label. Not an instruction-budget override. */
    public static final int MAX_JUMP_LOCATIONS = 500;

    private static int countJumpLocations(String text){
        int count = 0;
        int index = 0;
        while(index < text.length()){
            int end = text.indexOf('\n', index);
            if(end < 0) end = text.length();
            String line = text.substring(index, end).trim();
            if(line.length() >= 2 && line.endsWith(":") && line.indexOf(' ') < 0) count++;
            index = end + 1;
        }
        return count;
    }

    private static int countInstructions(StringBuilder out){
        int count = 0;
        int index = 0;
        while(index < out.length()){
            int end = out.indexOf("\n", index);
            if(end < 0) end = out.length();
            String line = out.substring(index, end);
            // 注释不是指令：LParser 直接跳过（LogicSugar 的自描述标记、用户注释都是），
            // 计入会让预算横幅与上限判断虚高。
            if(!line.isEmpty() && !line.endsWith(":") && !line.trim().startsWith("#")) count++;
            index = end + 1;
        }
        return count;
    }

    private static IllegalArgumentException error(String block, int index, String detail){
        return new IllegalArgumentException(block + " at statement " + index + " " + detail + ".");
    }

    private static void appendMarker(StringBuilder out, String sugar){
        out.append(markerBegin).append('\n');
        String normalized = sugar.replace("\r\n", "\n");
        String[] lines = normalized.split("\n", -1);
        int count = lines.length;
        if(count > 0 && lines[count - 1].isEmpty()) count--;
        for(int i = 0; i < count; i++) out.append(markerLine).append(lines[i]).append('\n');
        out.append(markerEnd).append('\n');
    }

    /**
     * Jump-threading over lowered label text (Bang TagCodes::follow_always_jump_chain):
     * whenever a label's first real instruction is an unconditional {@code jump T always x false},
     * every jump aimed at that label is retargeted straight at T, iterated to a fixed point.
     * Conditional jumps are left alone. Cyclic or self-reaching chains keep their original
     * targets so deliberate infinite loops survive; each lookup is bounded by its own label
     * chain. The pass is idempotent and preserves the line structure (instruction count and
     * order stay identical), which keeps carriers/markers and the instruction limit intact.
     *
     * <p>The input may be a full stored program: blank lines, {@code #} comments and the
     * persistence carriers are simply not jumps, so they terminate adjacency scans and no
     * metadata is ever rewritten.</p>
     */
    /**
     * Peephole pass: eliminates redundant consecutive {@code sensor __ls_fl_f <unit> @flag}
     * instructions emitted by back-to-back {@code flaglayout.get} calls targeting the same unit.
     *
     * <p>The cached unit is invalidated on any label (potential jump target), any control-flow or
     * unit/flag-mutating instruction, or any write to {@code __ls_fl_f}, {@code @counter}, or the
     * cached unit variable itself. Only pure {@code op}, {@code set}, and non-conflicting
     * {@code sensor} instructions preserve the cached {@code __ls_fl_f} value.</p>
     */
    public static String dedupConsecutiveFlagSensors(String code){
        if(code == null || code.isEmpty() || !code.contains("sensor __ls_fl_f ")) return code == null ? "" : code;
        String[] lines = code.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        StringBuilder out = new StringBuilder(code.length());
        String cachedUnit = null;
        boolean first = true;
        for(String line : lines){
            String trimmed = line.trim();
            if(trimmed.isEmpty() || trimmed.startsWith("#")){
                if(!first) out.append('\n');
                out.append(line);
                first = false;
                continue;
            }
            if(trimmed.endsWith(":") && !trimmed.contains(" ")){
                cachedUnit = null;
                if(!first) out.append('\n');
                out.append(line);
                first = false;
                continue;
            }
            String[] toks = trimmed.split("\\s+");
            if(toks.length == 4 && "sensor".equals(toks[0])
                && "__ls_fl_f".equals(toks[1]) && "@flag".equals(toks[3])){
                String unit = toks[2];
                if(cachedUnit != null && cachedUnit.equals(unit)){
                    // Redundant consecutive flag read for the exact same unit: elide.
                    continue;
                }
                cachedUnit = unit;
                if(!first) out.append('\n');
                out.append(line);
                first = false;
                continue;
            }
            if(cachedUnit != null){
                String op = toks[0];
                boolean safe = false;
                if("op".equals(op) && toks.length >= 3){
                    String dest = toks[2];
                    safe = !"__ls_fl_f".equals(dest) && !"@counter".equals(dest) && !cachedUnit.equals(dest);
                }else if(("set".equals(op) || "sensor".equals(op)) && toks.length >= 2){
                    String dest = toks[1];
                    safe = !"__ls_fl_f".equals(dest) && !"@counter".equals(dest) && !cachedUnit.equals(dest);
                }
                if(!safe){
                    cachedUnit = null;
                }
            }
            if(!first) out.append('\n');
            out.append(line);
            first = false;
        }
        return out.toString();
    }

    public static String threadAlwaysJumpTargets(String code){
        if(code == null || code.isEmpty()) return code == null ? "" : code;
        String[] lines = code.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);

        Map<String, Integer> labels = new HashMap<>();
        for(int i = 0; i < lines.length; i++){
            String bare = lines[i].trim();
            if(!bare.endsWith(":") || bare.length() < 2 || bare.contains(" ")) continue;
            String name = bare.substring(0, bare.length() - 1);
            if(isPlainIdentifier(name)) labels.putIfAbsent(name, i);
        }
        if(labels.isEmpty()) return code;

        Set<String> pending = new HashSet<>(labels.keySet());
        Map<String, String> resolved = new HashMap<>();
        while(!pending.isEmpty()){
            String label = pending.iterator().next();
            pending.remove(label);
            resolveLabelChain(label, labels, lines, resolved, new HashSet<>());
        }

        StringBuilder result = new StringBuilder(code.length());
        for(int i = 0; i < lines.length; i++){
            String target = alwaysJumpTargetToken(lines[i]);
            String mapped = target == null ? null : resolved.get(target);
            if(mapped != null && !mapped.equals(target)){
                result.append("jump ").append(mapped).append(" always x false");
            }else{
                result.append(lines[i]);
            }
            if(i < lines.length - 1) result.append('\n');
        }
        return result.toString();
    }

    /** Resolves one label to the final destination of the always-jump chain under it. */
    private static String resolveLabelChain(String label, Map<String, Integer> labels, String[] lines,
                                            Map<String, String> resolved, Set<String> path){
        String done = resolved.get(label);
        if(done != null) return done;
        Integer at = labels.get(label);
        if(at == null){
            resolved.put(label, label);
            return label;
        }
        // A cyclic chain has no terminal destination. Propagate null to every member so the
        // rewrite pass leaves the entire cycle untouched instead of turning one edge into a
        // self-loop (which would be equivalent only for the label-only case, not as a general
        // control-flow transformation).
        if(!path.add(label)) return null;
        String deep = label;
        int next = firstRealInstruction(lines, at + 1);
        if(next >= 0){
            String target = alwaysJumpTargetToken(lines[next]);
            if(target != null && !target.equals(label)){
                deep = resolveLabelChain(target, labels, lines, resolved, path);
                if(deep == null){
                    path.remove(label);
                    return null;
                }
            }
        }
        resolved.put(label, deep);
        path.remove(label);
        return deep;
    }

    /** Index of the next non-blank, non-comment, non-label line at/after {@code from}, or -1. */
    private static int firstRealInstruction(String[] lines, int from){
        for(int i = Math.max(from, 0); i < lines.length; i++){
            String bare = lines[i].trim();
            if(bare.isEmpty() || bare.startsWith("#") || (bare.endsWith(":") && !bare.contains(" ") && bare.length() >= 2)) continue;
            return i;
        }
        return -1;
    }

    /** The destination token of an unconditional {@code jump T always x false} line, else null. */
    private static String alwaysJumpTargetToken(String line){
        String[] tokens = line.trim().split("\\s+");
        if(tokens.length != 5 || !"jump".equals(tokens[0]) || !"always".equals(tokens[2])
            || !"x".equals(tokens[3]) || !"false".equals(tokens[4])) return null;
        return tokens[1];
    }

    private static boolean isPlainIdentifier(String name){
        if(name.isEmpty()) return false;
        char first = name.charAt(0);
        if(!(Character.isLetter(first) || first == '_')) return false;
        for(int i = 1; i < name.length(); i++){
            char c = name.charAt(i);
            if(!(Character.isLetterOrDigit(c) || c == '_')) return false;
        }
        return true;
    }

    /**
     * {@link #threadAlwaysJumpTargets} for a program that was never lowered by this compiler.
     *
     * <p>The label-based pass reads chains off the text's labels, so hand-written mlog and
     * other tools' output — which address their jumps by instruction index and carry no
     * labels — come out of it unchanged. The rule is otherwise the same fixed point: an
     * unconditional {@code jump T always x false} whose destination is itself an unconditional
     * jump is retargeted at the end of that chain, only unconditional jumps are chain nodes
     * and rewritten lines, and a cyclic chain keeps its original targets. Resolution happens on
     * statement indices, so no synthetic labels are needed and the {@code LParser} limit of 500
     * jump locations cannot be tripped by a large program.</p>
     *
     * <p>Used by the decompiler's verification gate, so that a candidate whose product only
     * differs from such a program by collapsed jump chains still verifies. Line structure,
     * instruction count and every non-jump line are preserved.</p>
     */
    public static String threadNumericJumpTargets(String code){
        if(code == null || code.isEmpty()) return code == null ? "" : code;
        String normalized = code.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);
        int count = lines.length;
        if(count > 0 && lines[count - 1].isEmpty()) count--;

        int[] lineOf = new int[count];   // statement index -> line index (blank/comment/label skipped)
        int[] dest = new int[count];     // statement index -> its unconditional jump target, else -1
        int statements = 0;
        Arrays.fill(dest, -1);
        for(int i = 0; i < count; i++){
            String bare = lines[i].trim();
            if(bare.isEmpty() || bare.startsWith("#")
                || (bare.endsWith(":") && !bare.contains(" ") && bare.length() >= 2)) continue;
            lineOf[statements] = i;
            String token = alwaysJumpTargetToken(bare);
            if(token != null){
                try{
                    dest[statements] = Integer.parseInt(token);
                }catch(NumberFormatException ignored){
                    // A label destination: nothing to thread on the numeric side.
                }
            }
            statements++;
        }
        for(int i = 0; i < statements; i++){
            if(dest[i] < 0 || dest[i] >= statements) dest[i] = -1;
        }

        // -2 = not resolved yet; a resolved value is the chain's end statement.
        int[] resolved = new int[statements];
        Arrays.fill(resolved, -2);
        boolean changed = false;
        for(int i = 0; i < statements; i++){
            if(dest[i] < 0) continue;
            int end = chainEnd(dest[i], dest, resolved, new HashSet<>());
            if(end >= 0 && end != dest[i]){
                lines[lineOf[i]] = "jump " + end + " always x false";
                changed = true;
            }
        }
        if(!changed) return normalized;

        StringBuilder out = new StringBuilder(code.length());
        for(int i = 0; i < lines.length; i++){
            out.append(lines[i]);
            if(i < lines.length - 1) out.append('\n');
        }
        return out.toString();
    }

    /** The statement an unconditional-jump chain ends on, starting from {@code statement}
     *  (which must itself be an unconditional jump). -1 when the chain is cyclic: every member
     *  of a cycle then keeps its original target, exactly like the label-based pass. */
    private static int chainEnd(int statement, int[] dest, int[] resolved, Set<Integer> path){
        if(dest[statement] < 0) return statement;
        if(resolved[statement] != -2) return resolved[statement];
        if(!path.add(statement)) return -1;
        int next = dest[statement];
        int end = next >= 0 && next < dest.length ? chainEnd(next, dest, resolved, path) : -1;
        path.remove(statement);
        if(end < 0) return -1;
        resolved[statement] = end;
        return end;
    }

    /** Whether {@code compiled} matches the stored program under either lowering era:
     *  current output is jump-threaded, pre-2.3.1 saves are not; the thread pass is
     *  idempotent, so normalizing the stored text through it covers both.
     *
     *  <p>Persistence carriers and the comment marker block are stripped first: they are
     *  metadata. destIndex comments inside the sugar source can be repaired from begin/end
     *  nesting without changing the lowered instruction stream, so comparing the carrier
     *  Base64 would reject programs whose structure is still faithful.</p> */
    public static boolean matchesStoredStream(String recompiled, String stored){
        String left;
        try{
            left = executableStream(recompiled);
            String right = executableStream(stored);
            if(left.equals(right)) return true;
        }catch(RuntimeException ignored){
            return false;
        }
        try{
            String threaded = threadAlwaysJumpTargets(stored);
            if(left.equals(executableStream(threaded))) return true;
            return left.equals(executableStream(dedupConsecutiveFlagSensors(threaded)));
        }catch(RuntimeException ignored){
            return false;
        }
    }

    /** Normalized vanilla instruction stream with LogicSugar persistence metadata removed. */
    private static String executableStream(String code){
        return canonicalizeCopies(LAssembler.write(LAssembler.read(stripPersistence(code), true)));
    }

    /**
     * Canonicalizes the two spellings of a value copy: {@code set d s} (v2; copies the value as
     * it is, so objects, strings and the NaN marker survive) and the pre-v5 numeric form
     * {@code op add d s 0}. For numbers both forms are identical, therefore instruction-stream
     * comparisons (carrier verification, decompiler candidates) must not distinguish them --
     * otherwise every save written before the v5 API would fail the restore gate.
     */
    private static String canonicalizeCopies(String stream){
        StringBuilder out = new StringBuilder(stream.length());
        for(String line : stream.replace("\r\n", "\n").split("\n", -1)){
            String trimmed = line.trim();
            if(trimmed.startsWith("op add ") && trimmed.endsWith(" 0")){
                String[] tokens = trimmed.split("\\s+");
                if(tokens.length == 5 && tokens[0].equals("op") && tokens[1].equals("add")
                    && tokens[4].equals("0")){
                    out.append("set ").append(tokens[2]).append(' ').append(tokens[3]).append('\n');
                    continue;
                }
            }
            out.append(line).append('\n');
        }
        return out.toString();
    }

    /** Drops the comment marker block and {@code __ls_sugar}/{@code __ls_lib} carrier lines
     *  (single or sharded) so instruction-stream comparisons look at executable mlog only. */
    private static String stripPersistence(String code){
        String withoutMarkers = stripMarkers(code);
        StringBuilder result = new StringBuilder();
        for(String line : withoutMarkers.replace("\r\n", "\n").split("\n", -1)){
            if(isPersistenceCarrierLine(line)) continue;
            result.append(line).append('\n');
        }
        return result.toString();
    }

    private static boolean isPersistenceCarrierLine(String line){
        if(line.startsWith(carrierSugarPrefix) || line.startsWith(carrierLibPrefix)) return true;
        return carrierShardNumber(line, carrierSugarShardPrefix) > 0
            || carrierShardNumber(line, carrierLibShardPrefix) > 0;
    }
}

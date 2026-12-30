package mindustry.logic;

import logicsugar.assist.InstructionBudget;
import logicsugar.assist.expr.ExprCompiler;
import logicsugar.assist.expr.ExprStatement;
import logicsugar.assist.expr.ExprTextImport;
import logicsugar.assist.expr.ShortCircuitCompiler;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Reverse view for LogicSugar.
 *
 * <p>The input is parsed as vanilla mlog first.  Every parsed instruction is then either
 * represented by a Sugar structure or emitted unchanged as a vanilla statement.  A candidate
 * is accepted only after compiling it again and comparing the normalized instruction stream;
 * this is the important safety boundary for arbitrary hand-written processor programs.</p>
 */
public final class SugarDecompiler{
    private SugarDecompiler(){}

    private static final Object PARSE_LOCK = new Object();

    public static final class Result{
        public final String sugar;
        public final boolean verified;
        public final String matchedMode;
        public final int structured;
        public final int passthrough;
        public final List<String> notes;

        Result(String sugar, boolean verified, String matchedMode, int structured,
               int passthrough, List<String> notes){
            this.sugar = sugar;
            this.verified = verified;
            this.matchedMode = matchedMode;
            this.structured = structured;
            this.passthrough = passthrough;
            this.notes = Collections.unmodifiableList(new ArrayList<>(notes));
        }
    }

    /** Decompiles with privileged parsing, suitable for a world-processor code string. */
    public static Result decompile(String code){
        return decompile(code, true);
    }

    /** Decompiles using the same privilege level as the target logic editor. */
    public static Result decompile(String code, boolean privileged){
        synchronized(PARSE_LOCK){
            return decompileLocked(code, privileged);
        }
    }

    /** Where the source the editor opens with came from. Backed by {@link Opening#source}. */
    public enum OpeningMode{
        /** Stored sugar this mod saved (carrier, or the v2.0.0 marker block) — and library text,
         *  which is sugar source rather than a program. Loaded as-is. */
        stored,
        /** Verified inference from vanilla mlog: the editor shows a structure the program never
         *  stored, so the original view stays reachable and the user is told. */
        inferred,
        /** Neither: the code is loaded unchanged (the "edited outside Logic Sugar" path). */
        raw
    }

    /** The source the logic editor should open with. */
    public static final class Opening{
        public final String source;
        public final OpeningMode mode;

        Opening(String source, OpeningMode mode){
            this.source = source;
            this.mode = mode;
        }
    }

    /**
     * Decides what the logic editor opens with, for a stored program or a library file.
     *
     * <p>Stored sugar wins when it verifies. The subtle case is a program this mod never saved:
     * it has no carrier, so {@link SugarCompiler#verifyRestore} answers "true" vacuously
     * (there is nothing to verify), and treating that as "trusted stored sugar" is what used to
     * load hand-written and third-party programs as their own source text — the decompiler was
     * never asked, so the editor stayed on flat vanilla cards no matter how well inference
     * understood the program (reported 2026-09-25: a 655-instruction jump-table program opened
     * with 251 raw jump cards even though inference recovers it as a switch). Inference is the
     * only way into a Sugar view for those, so it runs whenever no carrier is present.</p>
     *
     * <p>Extracted from {@code SugarLogicDialog.show} so the decision is testable without a UI:
     * the reported bug lived exactly here, in code no headless test could reach.</p>
     *
     * @param librarySession the input is a function-library file (sugar source, not a program)
     */
    /** True when the stored processor/library code is null, empty, or whitespace-only. */
    public static boolean isBlankCode(String code){
        return code == null || code.trim().isEmpty();
    }

    public static Opening openingSource(String code, boolean privileged, boolean librarySession){
        // Blank/new processors and cleared programs carry no sugar carrier and have no
        // external divergence; open them quietly as an empty canvas without running inference
        // or showing the external-edit notice.
        if(isBlankCode(code)){
            return new Opening("", OpeningMode.stored);
        }
        // Preserve explicit manual labeled jumps authored in Code View (# @ls-label) instead of
        // destructively rewriting them into inferred if/for/while blocks on reopen.
        if(!SugarCompiler.isSugarProgram(code) && code.contains("# @ls-label ")){
            return new Opening(code, OpeningMode.stored);
        }

        String restored = SugarCompiler.restore(code, librarySession);
        boolean verified;
        try{
            verified = SugarCompiler.verifyRestore(code, restored);
        }catch(Throwable exception){
            // Stored code that cannot even be parsed (e.g. written by a newer mod version):
            // trust the carrier's sugar and let the next save regenerate clean code.
            verified = true;
        }
        boolean storedSugar = SugarCompiler.isSugarProgram(code);
        if(verified && (storedSugar || librarySession)){
            return new Opening(restored, OpeningMode.stored);
        }

        // Nothing stored to trust: only a verified inference may replace the code, and only for
        // a processor program (library text has no control flow to infer).
        Result recovered = (librarySession || !logicsugar.LogicSugarSettings.reconstructMlog())
            ? null : decompile(code, privileged);
        if(recovered != null && recovered.verified && recovered.matchedMode != null
            && !"flat".equals(recovered.matchedMode) && recovered.structured > 0){
            return new Opening(recovered.sugar, OpeningMode.inferred);
        }
        return new Opening(code, OpeningMode.raw);
    }

    /**
     * The source an editor session must load: {@code preferred} (a kept draft, or whatever
     * {@link #openingSource} chose) when it parses, otherwise the stored {@code code} — which the
     * compiler produces and therefore always parses. {@code source} is null when neither parses;
     * {@code failure} then carries the preferred source's parse error.
     *
     * <p>This exists because refusing to open the editor is unrecoverable in-game: a draft that
     * fails to parse makes every later open fail the same way, leaving the user no way to fix the
     * program (reported 2026-10: an invalid funcdef return declaration, whose card text the parser
     * rejected while the card itself accepted it). Opening the stored program instead loses the
     * unreadable in-editor state but keeps the processor editable; {@link OpenDecision#fallback}
     * tells the caller to say so and to drop the draft it can no longer load.
     *
     * <p>Stays a plain static method for the same reason as {@link #openingSource}: the decision
     * must be testable without a UI.</p>
     */
    public static OpenDecision openableSource(String preferred, String code, boolean privileged, boolean librarySession){
        if(preferred == null) preferred = "";
        if(code == null) code = "";
        Throwable preferredFailure;
        try{
            parseSource(preferred, privileged, librarySession);
            return new OpenDecision(preferred, false, false, null);
        }catch(Throwable exception){
            preferredFailure = exception;
        }
        if(preferred != code && parsesSource(code, privileged, librarySession)){
            return new OpenDecision(code, true, false, message(preferredFailure));
        }
        if(!librarySession){
            // Processor code itself cannot be parsed (e.g. preserved faulty code from MDT or a
            // broken schematic): open an empty editor so the user can still inspect, copy out, or
            // replace it, and rely on SugarCompiler.shouldSubmit to avoid wiping it on an untouched close.
            return new OpenDecision("", true, true, message(preferredFailure));
        }
        return new OpenDecision(null, false, false, message(preferredFailure));
    }

    /** The parse the logic canvas performs for a session (library text uses the library limit). */
    private static void parseSource(String source, boolean privileged, boolean librarySession){
        // null is not "empty": an empty program is a legal source, but a null one cannot be
        // loaded, so it takes the same path as a parse failure (fall back to the stored code).
        if(source == null) throw new IllegalArgumentException("no logic source to load");
        if(librarySession){
            SugarFunctions.readLibrary(source, privileged);
        }else{
            LAssembler.read(source, privileged);
        }
    }

    private static boolean parsesSource(String source, boolean privileged, boolean librarySession){
        if(source == null) return false;
        try{
            parseSource(source, privileged, librarySession);
            return true;
        }catch(Throwable ignored){
            return false;
        }
    }

    /** {@link #openableSource}'s result. */
    public static final class OpenDecision{
        /** What to load, or null when a library session has no parseable candidate. */
        public final String source;
        /** True when the preferred source could not be used and a fallback was chosen. */
        public final boolean fallback;
        /** True when neither candidate parsed and a processor session fell back to an empty editor. */
        public final boolean unreadable;
        /** The preferred source's parse error; null when it parsed. */
        public final String failure;

        OpenDecision(String source, boolean fallback, boolean unreadable, String failure){
            this.source = source;
            this.fallback = fallback;
            this.unreadable = unreadable;
            this.failure = failure;
        }
    }

    private static Result decompileLocked(String code, boolean privileged){
        String input = normalizeLineEndings(code == null ? "" : code);
        List<String> notes = new ArrayList<>();
        installSugarParsers();

        // A valid LogicSugar carrier is lossless metadata. Prefer it over inference; this also
        // keeps the exact source (including function definitions and expression conditions).
        if(SugarCompiler.isSugarProgram(input)){
            try{
                String restored = SugarCompiler.restore(input);
                if(SugarCompiler.verifyRestore(input, restored)){
                    return new Result(restored, true, "carrier", 0, countStatements(restored), notes);
                }
            }catch(Throwable exception){
                notes.add("Sugar carrier could not be verified: " + message(exception));
            }

            // The stored sugar source is stale relative to the instructions: the program was
            // edited outside Logic Sugar, so the carrier variable is now the least trustworthy
            // content. Keeping it as a statement also breaks recompilation equality — a
            // recovered candidate regenerates its own carrier, which the verification strips,
            // while the target stream still contains the old one. Retry on the bare
            // instruction stream; the same recompilation gate applies.
            if(!logicsugar.LogicSugarSettings.reconstructMlog()){
                notes.add("stored sugar carrier was stale; skipped reconstruction (logicsugar.reconstructMlog=false)");
                return new Result(input, false, "raw", 0, 0, notes);
            }
            String bare = stripCarrierVariables(input);
            if(!bare.trim().isEmpty()){
                List<String> retryNotes = new ArrayList<>();
                retryNotes.add("stored sugar carrier was stale; recovered from the instruction stream");
                retryNotes.addAll(notes);
                Result retry = infer(bare, privileged, retryNotes);
                if(retry.verified && retry.matchedMode != null && !"flat".equals(retry.matchedMode)
                    && retry.structured > 0){
                    return retry;
                }
            }
        }

        return infer(input, privileged, notes);
    }

    /** Validation, structure recovery and recompilation-verified emission for one input. */
    private static Result infer(String input, boolean privileged, List<String> notes){
        String canonical;
        try{
            validateInput(input, privileged);
            canonical = normalize(input, privileged);
        }catch(Throwable exception){
            notes.add("input is not valid vanilla mlog: " + message(exception));
            return new Result(input, false, null, 0, countStatements(input), notes);
        }

        Program program = new Program(canonical);

        // Dynamic @counter triage: a reachable @counter write outside the compiler's
        // known-safe shapes is computed control flow (a computed jump). Structure recovery
        // cannot represent it, so skip straight to the flat result such programs would
        // degrade to anyway - this only skips doomed recovery work, it never changes the
        // output of a program that would have recovered successfully.
        int dynamicCounterWrite = firstDynamicCounterWrite(program);
        if(dynamicCounterWrite >= 0){
            notes.add("dynamic @counter write at instruction " + dynamicCounterWrite
                + "; kept as vanilla mlog");
            return new Result(canonical, true, "flat", 0, program.statements.size(), notes);
        }

        Candidate candidate = new Candidate(program, notes);
        List<Integer> decisions = new ArrayList<>();
        try{
            candidate.recoverFunctions();
            candidate.parseMain(null, decisions);
        }catch(Throwable exception){
            notes.add("structure recovery stopped: " + message(exception));
            candidate.resetFlat();
        }

        String structured = candidate.emit();
        Verification verification = verify(structured, input, privileged);
        if(!verification.matched){
            // Unit-control cards are recovered from the compiler's own lowering, one layer above
            // the generic if/loop reading of the same instructions. A layer that fails the gate
            // must not cost the program what it could recover before it existed: retry with the
            // layer switched off, and only then fall through to the alternative-candidate
            // backtracking below.
            if(candidate.unitFrames > 0){
                List<Integer> fallbackDecisions = new ArrayList<>();
                Candidate fallback = new Candidate(program, new ArrayList<>());
                fallback.unitCards = false;
                try{
                    fallback.recoverFunctions();
                    fallback.parseMain(null, fallbackDecisions);
                    String text = fallback.emit();
                    Verification fallbackVerification = verify(text, input, privileged);
                    if(fallbackVerification.matched){
                        notes.add("unit-control card recovery did not verify; "
                            + "kept the generic reading of the same instructions");
                        return withExprCardMarkers(new Result(text, true, fallbackVerification.mode,
                            fallback.structured, fallback.passthrough, notes), input);
                    }
                    // The decisions of the generic reading are the ones the retries below were
                    // designed around; the unit pass stops recording them where a card matched.
                    decisions = fallbackDecisions;
                }catch(Throwable ignored){
                    // Keep the unit pass's own decision log for the retries.
                }
            }
            Result backtracked = backtrack(program, input, privileged, decisions, notes);
            if(backtracked != null) return withExprCardMarkers(backtracked, input);
            notes.add("unstructured instructions were kept as vanilla mlog");
            return new Result(canonical, true, "flat", 0, program.statements.size(), notes);
        }
        return withExprCardMarkers(new Result(structured, true, verification.mode, candidate.structured,
            candidate.passthrough, notes), input);
    }

    /**
     * {@code result} with the expression-card markers of {@code input} put back into its text.
     *
     * <p>A single-line expression card ({@code x = 0}, {@code x = a + b}, {@code x = cos(a)})
     * compiles to exactly one statement, byte-identical to a plain {@code set}/{@code op} block:
     * the comment marker {@link ExprStatement#write} adds is the only evidence that the line was
     * a card. A saved program keeps that marker only inside the persistence carrier and the
     * comment marker block, and structure recovery re-serializes statements, so without this the
     * card silently degraded into a block on reopen even though the evidence was still in the
     * text.</p>
     *
     * <p>{@link ExprTextImport#attachCardMarkers} uses a marker only where the recovered text
     * already contains the exact statement it unfolds to, and the lines it inserts are comments —
     * the recompilation gate ignores them, which is why attaching them after verification is
     * sound. The flat results are deliberately left untouched: they promise to hand back the
     * input, and the editor loads the original text for them anyway.</p>
     */
    private static Result withExprCardMarkers(Result result, String input){
        String marked = ExprTextImport.attachCardMarkers(result.sugar, input);
        if(marked.equals(result.sugar)) return result;
        return new Result(marked, result.verified, result.matchedMode, result.structured,
            result.passthrough, result.notes);
    }

    /** Maximum promoted-alternative attempts after a failed greedy verification. */
    private static final int MAX_VETO_RETRIES = 8;
    /** Deepest alternative rank tried per decision point. */
    private static final int MAX_VETO_RANK = 3;

    /**
     * Bounded backtracking after the greedy candidate failed the gate: the loss ranking can
     * promote a shallow reading whose body then fails to recompile, even though a deeper
     * candidate at the same position verifies.  Each attempt promotes one alternative at a
     * single recorded decision point (greedy everywhere else) and must pass the same
     * recompilation gate, so a promoted result can never be less faithful than the flat
     * fallback it replaces.
     */
    private static Result backtrack(Program program, String input, boolean privileged,
                                    List<Integer> decisions, List<String> notes){
        int budget = MAX_VETO_RETRIES;
        for(int rank = 1; rank <= MAX_VETO_RANK && budget > 0; rank++){
            for(int decision : decisions){
                if(budget-- <= 0) return null;
                Candidate retry = new Candidate(program, new ArrayList<>());
                try{
                    retry.recoverFunctions();
                    retry.parseMain(new RecoveryVeto(decision, rank), null);
                    String structured = retry.emit();
                    Verification verification = verify(structured, input, privileged);
                    if(verification.matched){
                        notes.add("greedy recovery failed verification; promoted an alternative "
                            + "structure candidate at instruction " + decision);
                        notes.addAll(retry.notes);
                        return new Result(structured, true, verification.mode, retry.structured,
                            retry.passthrough, notes);
                    }
                }catch(Throwable ignored){
                    // The next decision point or rank may still verify.
                }
            }
        }
        return null;
    }

    // ===== Dynamic @counter triage =========================================================

    /**
     * Finds the first reachable instruction that writes {@code @counter} without one of the
     * compiler's known-safe shapes, or -1 when every reachable write is known-safe.
     *
     * <p>Known-safe shapes (matched deliberately loose, so a shape the compiler might emit
     * still walks the regular recovery flow instead of triaging to flat):</p>
     * <ul>
     *   <li>{@code op add @counter @counter <idx>} - the switch jump-table dispatch;</li>
     *   <li>a packed stride dispatch ({@code op mul} plus {@code op add @counter}, or the
     *       three-op relative form) that {@link #recognizeStride} accepts as a switch;</li>
     *   <li>{@code set @counter <name>} with {@code name} starting {@code __ls_} - the
     *       function-return trampolines ({@code set @counter __ls_func_<name>_ret});</li>
     *   <li>{@code set @counter <zero>} - the entry skip every compiled program ends its main
     *       body with ({@code SugarCompiler.entrySkipLine}), which wraps the program exactly
     *       like the executor wraps a program that ran off its end. This one is positional:
     *       the same statement in the middle of a program is an ordinary counter write, so it
     *       is only safe where it sits at the end of main (see {@link #isEntrySkip}).</li>
     * </ul>
     *
     * <p>Everything else (user variables, literals, {@code read} into {@code @counter}, any
     * other destination-bearing kind) is a computed jump: the structured views cannot express
     * it, so such programs would only burn recovery attempts before failing verification and
     * falling back to the same flat result this triage returns directly. Unreachable writes
     * are ignored: they execute never, and recovery of the surrounding dead region behaves
     * exactly as before.</p>
     */
    private static int firstDynamicCounterWrite(Program program){
        List<String[]> tokens = new ArrayList<>(program.statements.size());
        for(Statement statement : program.statements) tokens.add(statement.tokens);
        MlogCFG cfg = MlogCFG.build(tokens);
        for(int i = 0; i < program.statements.size(); i++){
            int block = cfg.blockAt(i);
            if(block < 0 || !cfg.block(block).reachable) continue;
            Statement statement = program.statements.get(i);
            if(!MlogCFG.writesCounter(statement.tokens)) continue;
            if(isKnownCounterShape(program.statements, i)) continue;
            return i;
        }
        return -1;
    }

    /** Whether the {@code @counter}-writing statement at {@code index} is one of the
     *  compiler's own shapes. Takes the whole program because the entry-skip shape includes
     *  its position. */
    private static boolean isKnownCounterShape(List<Statement> statements, int index){
        Statement statement = statements.get(index);
        // Switch jump-table dispatch: op add @counter @counter <idx>.
        if(statement.kind().equals("op") && statement.tokens.length >= 5
            && statement.token(1).equals("add") && statement.token(2).equals("@counter")
            && statement.token(3).equals("@counter")) return true;
        // Packed stride table: the @counter write is the 2nd op (absolute) or the 3rd (relative).
        if(isStrideCounterWrite(statements, index)) return true;
        // Entry skip: set @counter <zero>, the last statement of every compiled main body.
        if(isEntrySkip(statements, index)) return true;
        // Compiler-internal return trampoline: set @counter __ls_*.
        return statement.kind().equals("set") && statement.tokens.length >= 3
            && statement.token(1).equals("@counter") && statement.token(2).startsWith("__ls_");
    }

    /** Whether {@code index} is the {@code @counter} write of a packed stride table. */
    private static boolean isStrideCounterWrite(List<Statement> statements, int index){
        if(index >= 1 && recognizeStride(statements, index - 1, statements.size()) != null) return true;
        return index >= 2 && recognizeStride(statements, index - 2, statements.size()) != null;
    }

    /**
     * A packed {@code @counter} switch: {@code op mul tmp idx stride} then either
     * {@code op add @counter tmp K} (absolute: slot {@code v} is instruction {@code v*stride+K})
     * or {@code op add tmp @counter tmp} plus {@code op add|sub @counter tmp off} (relative:
     * slot {@code v} is the instruction right after the dispatch when {@code v} is the first case).
     * Slots are contiguous bodies of {@code stride} instructions. An {@code end} trailer may
     * finish with one short slot at the region limit; a shared unconditional jump trailer
     * stops at the first slot that jumps elsewhere. Fewer than two full slots is not a table.
     */
    private record StrideHit(int tableStart, int exit, int stride, long firstCase, String index, String temp, boolean relative){}

    private static StrideHit recognizeStride(List<Statement> statements, int at, int limit){
        if(at < 0 || at + 2 >= limit || at + 2 >= statements.size()) return null;
        Statement mul = statements.get(at);
        if(!mul.kind().equals("op") || mul.tokens.length < 5 || !"mul".equals(mul.token(1))) return null;
        String temp = mul.token(2);
        String index = mul.token(3);
        if(!isStrideName(temp) || !isStrideName(index)) return null;
        Double strideValue = Candidate.integerLiteral(mul.token(4));
        if(strideValue == null || strideValue < 1 || strideValue > SugarFunctions.MAX_TABLE_SPAN) return null;
        int stride = (int)(double)strideValue;

        Statement second = statements.get(at + 1);
        boolean relative;
        int tableStart;
        long firstCase;
        if(second.kind().equals("op") && second.tokens.length >= 5
            && "add".equals(second.token(1)) && "@counter".equals(second.token(2)) && temp.equals(second.token(3))){
            Double constant = Candidate.integerLiteral(second.token(4));
            if(constant == null) return null;
            relative = false;
            tableStart = at + 2;
            long delta = tableStart - (long)(double)constant;
            if(delta % stride != 0) return null;
            firstCase = delta / stride;
        }else if(at + 3 < limit && at + 3 < statements.size()
            && second.kind().equals("op") && second.tokens.length >= 5
            && "add".equals(second.token(1)) && temp.equals(second.token(2))
            && "@counter".equals(second.token(3)) && temp.equals(second.token(4))){
            Statement third = statements.get(at + 2);
            if(!third.kind().equals("op") || third.tokens.length < 5 || !"@counter".equals(third.token(2))
                || !temp.equals(third.token(3))) return null;
            Double offset = Candidate.integerLiteral(third.token(4));
            if(offset == null || offset < 0) return null;
            long signed;
            if("add".equals(third.token(1))) signed = (long)(double)offset;
            else if("sub".equals(third.token(1))) signed = -(long)(double)offset;
            else return null;
            long numer = 1 - signed;
            if(numer % stride != 0) return null;
            relative = true;
            tableStart = at + 3;
            firstCase = numer / stride;
        }else{
            return null;
        }
        if(tableStart >= limit) return null;

        int firstEnd = tableStart + stride - 1;
        if(firstEnd >= limit) return null;
        Statement trailer = statements.get(firstEnd);
        boolean endTrailer = "end".equals(trailer.kind());
        boolean jumpTrailer = trailer.isAlways() && trailer.target >= 0;
        if(!endTrailer && !jumpTrailer) return null;
        int jumpTarget = jumpTrailer ? trailer.target : -1;
        int slots = 0;
        while(tableStart + (slots + 1L) * stride <= limit){
            int lastAt = tableStart + (slots + 1) * stride - 1;
            Statement last = statements.get(lastAt);
            if(endTrailer){
                if(!"end".equals(last.kind())) break;
            }else if(!last.isAlways() || last.target != jumpTarget){
                break;
            }
            slots++;
            if(slots >= SugarFunctions.MAX_TABLE_SPAN) break;
        }
        if(slots < 2) return null;
        int exit = tableStart + slots * stride;
        if(endTrailer){
            int rem = limit - exit;
            if(rem > 0 && rem < stride && exit + rem <= statements.size()){
                boolean prefix = true;
                for(int i = 0; i < rem; i++){
                    if(!statements.get(exit + i).kind().equals(statements.get(tableStart + i).kind())){
                        prefix = false;
                        break;
                    }
                }
                boolean trailingSkip = rem == 1 && isEntrySkipShape(statements.get(exit));
                if(prefix && !trailingSkip && slots + 1 <= SugarFunctions.MAX_TABLE_SPAN) exit += rem;
            }
        }
        return new StrideHit(tableStart, exit, stride, firstCase, index, temp, relative);
    }

    private static boolean isStrideName(String token){
        if(token == null || token.length() < 1 || token.charAt(0) == '@' || token.charAt(0) == '"') return false;
        for(int i = 0; i < token.length(); i++){
            char c = token.charAt(i);
            if(c == ' ' || c == '\n' || c == '"') return false;
        }
        return true;
    }

    /**
     * Whether the statement at {@code index} is the compiler's entry skip
     * ({@link SugarCompiler#entrySkipLine}): {@code set @counter <zero>} as the last statement of
     * a compiled main body.
     *
     * <p>The position is part of the shape. Without it, an author's {@code set @counter 0} sitting
     * anywhere -- a counter reset inside a loop, say -- would count as known-safe and this triage
     * would miss a computed jump it exists to catch, leaving the structured views to burn their
     * recovery attempts on a program they cannot represent.</p>
     *
     * <p>What may follow main is only the compiler's own tail, and that is what the position is
     * read from: at most one hoist prelude jump (there is exactly one when function bodies were
     * hoisted past the end of main, and it skips over the region holding them), then nothing but
     * the persistence carriers -- the {@code set __ls_sugar "<base64>"} statements appended after
     * the lowered program, which are metadata and never execute. Ordinary statements are not
     * allowed there, which is what separates this from an author's counter write sitting among
     * them. A program whose carrier was stripped elsewhere still reads correctly, because then
     * the skip is simply the last statement.</p>
     */
    private static boolean isEntrySkip(List<Statement> statements, int index){
        if(!isEntrySkipShape(statements.get(index))) return false;

        int at = index + 1;
        // Hoist prelude jump: an unconditional jump forward, and the only thing that can sit
        // between main's last statement and the carriers. Its target is the first carrier, so
        // the region it spans -- the hoisted function bodies -- is skipped over rather than
        // inspected: those bodies are reached from their call sites, not from main.
        if(at < statements.size() && isHoistPreludeJump(statements.get(at))){
            at = Math.min(Math.max(statements.get(at).target, at + 1), statements.size());
        }
        for(; at < statements.size(); at++){
            if(!isCarrier(statements.get(at))) return false;
        }
        return true;
    }

    /** Whether one statement has the entry skip's shape, ignoring where it sits. */
    private static boolean isEntrySkipShape(Statement statement){
        return statement.kind().equals("set") && statement.tokens.length == 3
            && statement.token(1).equals("@counter") && isZeroLiteral(statement.token(2));
    }

    /** Whether one statement is the normal-mode jump the compiler inserts before the hoisted
     *  function bodies ({@code jump __ls_end always}) so main never falls through into them. */
    private static boolean isHoistPreludeJump(Statement statement){
        return statement.isAlways() && statement.target >= 0;
    }

    /** Whether one statement is a persistence carrier: {@code set __ls_sugar "<base64>"},
     *  {@code set __ls_lib "<base64>"}, or one shard of a split payload
     *  ({@code set __ls_sugar_<n> "<chunk>"}). */
    private static boolean isCarrier(Statement statement){
        return statement.kind().equals("set") && statement.tokens.length == 3
            && isCarrierName(statement.token(1)) && isStringLiteral(statement.token(2));
    }

    /** The two carrier variables, plus the shard names they are numbered under. */
    private static boolean isCarrierName(String name){
        return name.startsWith("__ls_sugar") || name.startsWith("__ls_lib");
    }

    private static boolean isStringLiteral(String token){
        return token.length() >= 2 && token.charAt(0) == '"' && token.charAt(token.length() - 1) == '"';
    }

    /** Whether a token is a literal zero. The same literal reads as {@code 0},
     *  {@code ___0} or {@code ___0.0} depending on how many assembler read/write round trips
     *  the instruction text has been through, so all spellings count. */
    private static boolean isZeroLiteral(String token){
        String literal = token.startsWith("___") ? token.substring(3) : token;
        try{
            return Double.parseDouble(literal) == 0d;
        }catch(NumberFormatException ignored){
            return false;
        }
    }

    /**
     * Removes one complete LogicSugar source-marker block.  Carrier-looking variables are
     * intentionally preserved: in arbitrary vanilla mlog they are ordinary valid variables.
     */
    public static String stripMetadata(String code){
        if(code == null) return "";
        String normalized = normalizeLineEndings(code);
        String[] lines = normalized.split("\n", -1);
        int begin = -1, end = -1;
        for(int i = 0; i < lines.length; i++){
            if(SugarCompiler.isMarkerBeginLine(lines[i])){ begin = i; break; }
        }
        if(begin < 0) return normalized;
        for(int i = begin + 1; i < lines.length; i++){
            if(SugarCompiler.isMarkerEndLine(lines[i])){ end = i; break; }
        }
        if(end < 0) return normalized;
        StringBuilder result = new StringBuilder();
        for(int i = 0; i < lines.length; i++){
            if(i >= begin && i <= end) continue;
            result.append(lines[i]).append('\n');
        }
        return result.toString();
    }

    /** Removes metadata from compiler-generated candidate output only. */
    private static String stripGeneratedMetadata(String code){
        StringBuilder result = new StringBuilder();
        boolean marker = false;
        for(String line : normalizeLineEndings(code).split("\n", -1)){
            if(SugarCompiler.isMarkerBeginLine(line)){ marker = true; continue; }
            if(SugarCompiler.isMarkerEndLine(line)){ marker = false; continue; }
            if(marker) continue;
            if(isCarrierLine(line)) continue;
            result.append(line).append('\n');
        }
        return result.toString();
    }

    /** Drops persistence-carrier 'set' lines (stale sugar source + embedded library, single
     *  or sharded) from a program that was recognized as LogicSugar-compiled but whose
     *  carrier failed verification. Only reached after isSugarProgram, so ordinary
     *  hand-written programs keep their carrier-looking variables untouched. */
    private static String stripCarrierVariables(String code){
        StringBuilder result = new StringBuilder();
        for(String line : normalizeLineEndings(code).split("\n", -1)){
            if(isCarrierLine(line)) continue;
            result.append(line).append('\n');
        }
        return result.toString();
    }

    /** Whether the line is a persistence carrier in either shape: the single
     *  {@code set __ls_sugar "..."} / {@code set __ls_lib "..."} form or a numbered shard
     *  ({@code set __ls_sugar_1 "..."}). This must stay in lockstep with the shapes the
     *  compiler emits, or the recompilation gate breaks for large (sharded) programs. */
    private static boolean isCarrierLine(String line){
        if(line.startsWith("set __ls_sugar \"") || line.startsWith("set __ls_lib \"")) return true;
        return isShardedCarrierLine(line, "set __ls_sugar_") || isShardedCarrierLine(line, "set __ls_lib_");
    }

    /** Whether the line has the exact sharded-carrier head: the base prefix, at least one
     *  digit, then a space and the opening quote of the payload — so a user variable like
     *  {@code __ls_sugar_1x} is never treated as metadata. */
    private static boolean isShardedCarrierLine(String line, String base){
        if(!line.startsWith(base)) return false;
        int i = base.length();
        while(i < line.length() && line.charAt(i) >= '0' && line.charAt(i) <= '9') i++;
        return i > base.length() && i + 1 < line.length() && line.charAt(i) == ' ' && line.charAt(i + 1) == '"';
    }

    private static String normalizeLineEndings(String code){
        return code.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static String normalize(String code, boolean privileged){
        return LAssembler.write(LAssembler.read(code, privileged));
    }

    private static String message(Throwable exception){
        return exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
    }

    private static Verification verify(String candidate, String original, boolean privileged){
        try{
            String target = normalize(original, privileged);
            // Jump threading (2.3.1+) retargets unconditional jumps inside lowered output,
            // so candidates compiled today may only match older artifacts after applying the
            // same idempotent pass to them. A program this compiler never lowered addresses its
            // jumps by instruction index and carries no labels, so the label-based pass is a
            // no-op on it; threadNumericJumpTargets applies the same rule on those indices.
            // 两次归一化互补且都语义保持：数字穿线覆盖手写/第三方程序，标签穿线覆盖存量产物
            //（它们的 jump 目标还是 __ls_* 标签，数字那一趟是空操作）。串起来一起用。
            String threadedTarget = normalize(SugarCompiler.threadAlwaysJumpTargets(
                SugarCompiler.threadNumericJumpTargets(original)), privileged);
            // KEEP(P4) — recovered sugar keeps the generated bounds checks (see Candidate.emit),
            // but a strip recompilation of that sugar drops every debug line. So when the stored
            // stream carries one, both sides are also compared with the generated-bounds lines
            // filtered out; that keeps the strip shape verifiable without widening the gate for
            // programs that never had such a line. The filter is safe because the line is a
            // debug-only check of an emit build, and a recovered expression that regenerates a
            // check on top of the kept one collapses under the same filter (the gate compares
            // the executable instruction stream, not the literal text).
            boolean generatedBounds = SugarDebugLines.containsGeneratedBoundsLine(target);
            String targetNoBounds = generatedBounds
                ? SugarDebugLines.stripGeneratedBoundsLines(target) : target;
            String threadedTargetNoBounds = generatedBounds
                ? SugarDebugLines.stripGeneratedBoundsLines(threadedTarget) : threadedTarget;
            // The lowering also depends on the switch strategy and the assert-emit shape,
            // which are user settings: a program saved under different settings must still
            // verify, so the gate compiles every candidate across the full matrix instead of
            // only the locally configured one. The assert-emit dimension only matters for
            // candidates containing debug lines (2 modes x 2 strategies otherwise).
            boolean hasAsserts = SugarDebugLines.containsDebugLine(candidate)
                || SugarDebugLines.containsDebugLine(original);
            SugarCompiler.AssertEmit[] emitShapes = hasAsserts
                ? SugarCompiler.AssertEmit.values() : new SugarCompiler.AssertEmit[]{SugarCompiler.AssertEmit.strip};
            // Two lowering eras of the trailing entry skip, exactly like
            // SugarCompiler.verifyLowering: a program Logic Sugar never saved (hand-written mlog,
            // or another tool's output) does not end with `set @counter 0`, so only the
            // append-off lowering reproduces its instruction stream. Without this dimension the
            // gate rejected every such program as soon as the candidate contained one structure,
            // and the whole vanilla view stayed flat.
            boolean hasFuncs = candidate.contains("funcdef") || candidate.contains("funccall");
            SugarCompiler.FuncMode[] modes = hasFuncs
                ? SugarCompiler.FuncMode.values()
                : new SugarCompiler.FuncMode[]{SugarCompiler.FuncMode.normal};
            boolean hasSwitch = candidate.contains("switchbegin");
            SugarCompiler.SwitchStrategy[] strategies = hasSwitch
                ? SugarCompiler.SwitchStrategy.values()
                : new SugarCompiler.SwitchStrategy[]{SugarCompiler.SwitchStrategy.auto};
            for(boolean entrySkip : new boolean[]{true, false}){
                for(SugarCompiler.FuncMode mode : modes){
                    for(SugarCompiler.SwitchStrategy strategy : strategies){
                        for(SugarCompiler.AssertEmit emit : emitShapes){
                            try{
                                String compiled = entrySkip
                                    ? SugarCompiler.compile(candidate, mode, SugarFunctions.library(), null, strategy, emit, privileged)
                                    : SugarCompiler.compileWithoutEntrySkip(candidate, mode, SugarFunctions.library(), null, strategy, emit, privileged);
                                String stripped = normalize(stripGeneratedMetadata(compiled), privileged);
                                if(stripped.equals(target) || stripped.equals(threadedTarget)){
                                    return new Verification(true, mode.name() + "/" + strategy.name() + "/" + emit.name());
                                }
                                if(generatedBounds){
                                    // Same comparison with the generated bounds lines filtered out
                                    // of both sides (see the KEEP(P4) note above).
                                    String strippedNoBounds = SugarDebugLines.stripGeneratedBoundsLines(stripped);
                                    if(strippedNoBounds.equals(targetNoBounds)
                                        || strippedNoBounds.equals(threadedTargetNoBounds)){
                                        return new Verification(true, mode.name() + "/" + strategy.name() + "/" + emit.name());
                                    }
                                }
                            }catch(Throwable ignored){
                                // Try the next matrix combination.
                            }
                        }
                    }
                }
            }
        }catch(Throwable ignored){
            // The input was already checked, but verification must never break the UI.
        }
        return new Verification(false, null);
    }

    private record Verification(boolean matched, String mode){}

    /** Backtracking directive: at the decision point {@code cursor}, promote the
     *  {@code rank}-th ranked candidate instead of the best-loss one. */
    private record RecoveryVeto(int cursor, int rank){}

    /** Defensive re-registration for headless/self-test environments; the game mod path
     *  installs them at init via {@link logicsugar.LogicSugarMod#registerStatements()}
     *  (idempotent). Data declaration cards (record/stack/queue/…) can appear in restored
     *  carrier source, so the full production registration — modules + parsers — runs here
     *  too. Reconstruction of those cards is otherwise impossible: they never appear in
     *  vanilla mlog. */
    private static void installSugarParsers(){
        logicsugar.LogicSugarMod.registerStatements();
        // Recovered sugar can now keep LogicSugar's own generated bounds lines as text, so the
        // recompilation gate has to parse them. Decompiling is a user action (open a processor),
        // i.e. after every mod's init has registered, and installParsers() is first-wins — MDT
        // still owns the opcodes when present. Headless self-tests get the parsers here too.
        SugarDebugLines.installParsers();
    }

    private static void validateInput(String code, boolean privileged){
        List<String> heads = logicalHeads(code);
        // KEEP(save budget): the processor product is capped by the vanilla 1000-instruction
        // limit, never by a third-party (e.g. MDT slider) raise of LExecutor.maxInstructions.
        int limit = InstructionBudget.vanillaLimit();
        if(heads.size() > limit){
            throw new IllegalArgumentException("logic program exceeds the " + limit + " instruction limit");
        }
        int index = 0;
        for(LStatement statement : LAssembler.read(code, privileged)){
            if(statement instanceof LStatements.InvalidStatement){
                String head = index < heads.size() ? heads.get(index) : "";
                if(!"noop".equals(head)) throw new IllegalArgumentException("unrecognized mlog statement: " + head);
            }
            index++;
        }
        if(index != heads.size()) throw new IllegalArgumentException("mlog parser did not consume the complete program");
    }

    /** Statement heads in input order, used by {@link #validateInput} to name the offending
     *  statement and to prove {@code LAssembler.read} consumed the whole program.
     *
     *  <p>These heads cannot be taken from the parse result itself: vanilla InvalidStatement
     *  carries no fields (no token/position info), and LogicIO.write serializes every
     *  invalid statement back as "noop", which would make genuinely broken code
     *  indistinguishable from a deliberate noop. This tokenizer therefore mirrors LParser's
     *  rules — statements end at newline/';', '#' starts a comment outside strings, strings
     *  run raw to the closing quote, and a lone 'label:' line registers a jump location
     *  instead of a statement (LParser.statement + parse). The only known divergences are
     *  inputs that make LParser throw outright (unterminated string, missing space before a
     *  quote); those reject the entire program upstream, so misalignment here is unreachable,
     *  and any future drift fails toward rejecting more input — the safe direction.</p> */
    private static List<String> logicalHeads(String code){
        List<String> result = new ArrayList<>();
        for(String line : normalizeLineEndings(code).split("\n", -1)){
            List<String> tokens = new ArrayList<>();
            int p = 0;
            while(p < line.length()){
                char c = line.charAt(p);
                if(c == ' ' || c == '\t'){ p++; continue; }
                if(c == '#') break;
                if(c == ';'){
                    addHead(tokens, result);
                    tokens.clear();
                    p++;
                    continue;
                }
                if(c == '"'){
                    int start = p++;
                    while(p < line.length() && line.charAt(p) != '"') p++;
                    if(p < line.length()) p++;
                    tokens.add(line.substring(start, p));
                    continue;
                }
                int start = p++;
                while(p < line.length()){
                    char d = line.charAt(p);
                    if(d == ' ' || d == '\t' || d == '#' || d == ';' || d == '"') break;
                    p++;
                }
                tokens.add(line.substring(start, p));
            }
            addHead(tokens, result);
        }
        return result;
    }

    private static void addHead(List<String> tokens, List<String> result){
        if(!tokens.isEmpty() && !(tokens.size() == 1 && tokens.get(0).endsWith(":"))){
            result.add(tokens.get(0));
        }
    }

    private static int countStatements(String code){
        int result = 0;
        for(String line : normalizeLineEndings(code).split("\n", -1)){
            String trimmed = line.trim();
            if(!trimmed.isEmpty() && !trimmed.startsWith("#")) result++;
        }
        return result;
    }

    // ===== Parsed mlog =====================================================================

    private static final class Statement{
        final String[] tokens;
        int target = -1;

        Statement(String[] tokens){ this.tokens = tokens; }
        String kind(){ return tokens.length == 0 ? "" : tokens[0]; }
        String token(int index){ return index < tokens.length ? tokens[index] : ""; }
        boolean isJump(){ return kind().equals("jump") && tokens.length >= 2; }
        boolean isAlways(){ return isJump() && tokens.length >= 5 && token(2).equals("always"); }
        boolean isConditional(){ return isJump() && !isAlways() && tokens.length >= 5 && target >= 0; }
    }

    private static final class Program{
        final List<Statement> statements = new ArrayList<>();

        Program(String canonical){
            for(String line : canonical.split("\n")){
                String[] tokens = tokenize(line);
                if(tokens.length > 0) statements.add(new Statement(tokens));
            }
            for(Statement statement : statements){
                if(!statement.isJump()) continue;
                if(isInteger(statement.token(1))){
                    try{ statement.target = Integer.parseInt(statement.token(1)); }
                    catch(NumberFormatException ignored){}
                }
            }
        }

        private static String[] tokenize(String line){
            List<String> result = new ArrayList<>();
            int p = 0;
            while(p < line.length()){
                char c = line.charAt(p);
                if(c == ' ' || c == '\t'){ p++; continue; }
                if(c == '#') break;
                if(c == '"'){
                    int start = p++;
                    while(p < line.length() && line.charAt(p) != '"') p++;
                    if(p < line.length()) p++;
                    result.add(line.substring(start, p));
                    continue;
                }
                int start = p++;
                while(p < line.length()){
                    c = line.charAt(p);
                    if(c == ' ' || c == '\t' || c == '#') break;
                    p++;
                }
                result.add(line.substring(start, p));
            }
            return result.toArray(new String[0]);
        }

        private static boolean isInteger(String value){
            if(value == null || value.isEmpty()) return false;
            int p = value.charAt(0) == '-' || value.charAt(0) == '+' ? 1 : 0;
            if(p == value.length()) return false;
            while(p < value.length()) if(!Character.isDigit(value.charAt(p++))) return false;
            return true;
        }
    }

    // ===== Output items ====================================================================

    private abstract static class Item{
        final int from, to;
        Item(int from, int to){ this.from = from; this.to = to; }
        abstract void write(StringBuilder out, Emitter emitter);
        int priority(){ return 10; }
    }

    private static final class RawItem extends Item{
        final String[] tokens;
        RawItem(int origin, String[] tokens){ super(origin, origin); this.tokens = tokens; }
        /** One of LogicSugar's own generated bounds checks (KEEP(P4), see
         *  {@link SugarDebugLines#isGeneratedBoundsMessage}). */
        boolean isGeneratedBoundsLine(){ return SugarDebugLines.isGeneratedBoundsLine(tokens); }
        @Override void write(StringBuilder out, Emitter emitter){
            for(int i = 0; i < tokens.length; i++){
                if(i > 0) out.append(' ');
                out.append(tokens[i]);
            }
            out.append('\n');
        }
        @Override int priority(){ return 100; }
    }

    private static final class JumpItem extends Item{
        final int destination;
        final String operation, value, compare;
        JumpItem(int origin, int destination, String operation, String value, String compare){
            super(origin, origin);
            this.destination = destination;
            this.operation = operation;
            this.value = value;
            this.compare = compare;
        }
        @Override void write(StringBuilder out, Emitter emitter){
            out.append("jump ").append(emitter.targetSlot(destination)).append(' ')
                .append(operation).append(' ').append(value).append(' ').append(compare).append('\n');
        }
        @Override int priority(){ return 100; }
    }

    private static final class EndItem extends Item{
        EndItem(int origin){ super(origin, origin); }
        @Override void write(StringBuilder out, Emitter emitter){ out.append("end\n"); }
        @Override int priority(){ return 100; }
    }

    private static final class BreakItem extends Item{
        BreakItem(int origin){ super(origin, origin); }
        @Override void write(StringBuilder out, Emitter emitter){ out.append("break\n"); }
        @Override int priority(){ return 100; }
    }

    private static final class ContinueItem extends Item{
        ContinueItem(int origin){ super(origin, origin); }
        @Override void write(StringBuilder out, Emitter emitter){ out.append("continue\n"); }
        @Override int priority(){ return 100; }
    }

    private static final class BlockEndItem extends Item{
        BlockEndItem(int boundary){ super(boundary, boundary); }
        @Override void write(StringBuilder out, Emitter emitter){ out.append("blockend\n"); }
        @Override int priority(){ return 0; }
    }

    private static final class Condition{
        final boolean expression;
        /** True only when the source condition was lowered as CFG short-circuit control flow. */
        final boolean shortCircuit;
        final String text, value, operation, compare;

        Condition(String value, String operation, String compare){
            this.expression = false;
            this.shortCircuit = false;
            this.text = "";
            this.value = value;
            this.operation = operation;
            this.compare = compare;
        }

        Condition(String text){ this(text, false); }

        Condition(String text, boolean shortCircuit){
            this.expression = true;
            this.shortCircuit = shortCircuit;
            this.text = text;
            this.value = "";
            this.operation = "notEqual";
            this.compare = "0";
        }

        /** Bang-style loss used only to rank already verified recovery candidates. */
        double recoveryLoss(){
            if(!expression) return RecoveryPredicate.BASE_COST + 4.0;
            return RecoveryPredicate.parseShortCircuit(text)
                .map(predicate -> predicate.loss() + (shortCircuit ? 0.5 : 0.0))
                .orElse(RecoveryPredicate.BASE_COST + 8.0);
        }
    }

    private static final class IfItem extends Item{
        final Condition condition;
        BlockEndItem end;
        IfItem(int from, int to, Condition condition){ super(from, to); this.condition = condition; }
        @Override void write(StringBuilder out, Emitter emitter){
            if(condition.expression){
                out.append("ifbegin ").append(condition.shortCircuit ? "exprsc \"" : "expr \"")
                    .append(escape(condition.text)).append("\" ");
            }else{
                out.append("ifbegin ").append(condition.value).append(' ')
                    .append(condition.operation).append(' ').append(condition.compare).append(' ');
            }
            out.append(emitter.itemSlot(end)).append('\n');
        }
        @Override int priority(){ return 20; }
    }

    private static final class ElseIfItem extends Item{
        final Condition condition;
        ElseIfItem(int from, int to, Condition condition){ super(from, to); this.condition = condition; }
        @Override void write(StringBuilder out, Emitter emitter){
            if(condition.expression){
                out.append("elif ").append(condition.shortCircuit ? "exprsc \"" : "expr \"")
                    .append(escape(condition.text)).append("\"\n");
            }else{
                out.append("elif ").append(condition.value).append(' ')
                    .append(condition.operation).append(' ').append(condition.compare).append('\n');
            }
        }
        @Override int priority(){ return 20; }
    }

    private static final class ElseItem extends Item{
        ElseItem(int origin){ super(origin, origin); }
        @Override void write(StringBuilder out, Emitter emitter){ out.append("else\n"); }
        @Override int priority(){ return 20; }
    }

    private static final class WhileItem extends Item{
        final Condition condition;
        BlockEndItem end;
        WhileItem(int from, int to, Condition condition){ super(from, to); this.condition = condition; }
        @Override void write(StringBuilder out, Emitter emitter){
            if(condition.expression){
                out.append("whilebegin ").append(condition.shortCircuit ? "exprsc \"" : "expr \"")
                    .append(escape(condition.text)).append("\" ");
            }else{
                out.append("whilebegin ").append(condition.value).append(' ')
                    .append(condition.operation).append(' ').append(condition.compare).append(' ');
            }
            out.append(emitter.itemSlot(end)).append('\n');
        }
        @Override int priority(){ return 20; }
    }

    private static final class ForItem extends Item{
        final String variable, initial, step;
        final Condition condition;
        BlockEndItem end;
        ForItem(int from, int to, String variable, String initial, String step, Condition condition){
            super(from, to);
            this.variable = variable;
            this.initial = initial;
            this.step = step;
            this.condition = condition;
        }
        @Override void write(StringBuilder out, Emitter emitter){
            out.append("forbegin ").append(variable).append(' ')
                .append(initial.isEmpty() ? "~" : initial).append(' ')
                .append(step.isEmpty() ? "~" : step).append(' ');
            if(condition.expression){
                out.append(condition.shortCircuit ? "exprsc \"" : "expr \"")
                    .append(escape(condition.text)).append("\" ");
            }else{
                out.append(condition.operation).append(' ').append(condition.compare).append(' ');
            }
            out.append(emitter.itemSlot(end)).append('\n');
        }
        @Override int priority(){ return 20; }
    }

    /**
     * A recovered plain unit card ({@code unitbind}/{@code unitnext}/{@code unitfree}). Its whole
     * lowering is one source statement, so the item covers the entire region: a jump into the
     * middle of the lowering then resolves to this statement and the recompilation gate rejects
     * the candidate instead of silently retargeting the jump.
     */
    private static final class UnitCardItem extends Item{
        final String text;
        UnitCardItem(int from, int to, String text){ super(from, to); this.text = text; }
        @Override void write(StringBuilder out, Emitter emitter){ out.append(text).append('\n'); }
        @Override int priority(){ return 20; }
    }

    /**
     * The recovered {@code unitfor} head. The block's scan prologue, its delivery (the unit
     * assignment) and its step/back edge all regenerate from this one card, so the item covers
     * the prologue and the frame parses only the body between them.
     */
    private static final class UnitForItem extends Item{
        final String count, type, variable, mode;
        BlockEndItem end;
        UnitForItem(int from, int to, String count, String type, String variable, String mode){
            super(from, to);
            this.count = count;
            this.type = type;
            this.variable = variable;
            this.mode = mode == null ? "normal" : mode;
        }
        @Override void write(StringBuilder out, Emitter emitter){
            out.append("unitfor ").append(count).append(' ').append(type).append(' ')
                .append(variable).append(' ').append(emitter.itemSlot(end));
            if(!"normal".equals(mode)) out.append(' ').append(mode);
            out.append('\n');
        }
        @Override int priority(){ return 20; }
    }

    private static final class SwitchItem extends Item{
        final String value;
        final boolean rawTable;
        final int strideLen;
        final String strideTemp;
        final boolean strideRelative;
        BlockEndItem end;
        SwitchItem(int origin, String value, boolean rawTable){
            this(origin, value, rawTable, 0, "", false);
        }
        SwitchItem(int origin, String value, boolean rawTable, int strideLen, String strideTemp, boolean strideRelative){
            super(origin, origin);
            this.value = value;
            this.rawTable = rawTable;
            this.strideLen = strideLen;
            this.strideTemp = strideTemp == null ? "" : strideTemp;
            this.strideRelative = strideRelative;
        }
        @Override void write(StringBuilder out, Emitter emitter){
            out.append("switchbegin ").append(value).append(' ')
                .append(emitter.itemSlot(end));
            // The mode token has to survive into the carrier: it is what reproduces a
            // guard-less table, or a packed stride table, instead of the bounds-checked one.
            if(strideLen > 0){
                out.append(" stride ").append(strideLen).append(' ').append(strideTemp)
                    .append(strideRelative ? " rel" : " abs");
            }else if(rawTable) out.append(" raw");
            out.append('\n');
        }
        @Override int priority(){ return 20; }
    }

    private static final class DefaultItem extends Item{
        DefaultItem(int origin){ super(origin, origin); }
        @Override void write(StringBuilder out, Emitter emitter){ out.append("default\n"); }
        @Override int priority(){ return 100; }
    }

    private static final class CaseItem extends Item{
        final String value;
        CaseItem(int origin, String value){ super(origin, origin); this.value = value; }
        @Override void write(StringBuilder out, Emitter emitter){ out.append("case ").append(value).append('\n'); }
        @Override int priority(){ return 100; }
    }

    private static final class FuncDefItem extends Item{
        final String name, params;
        BlockEndItem end;
        FuncDefItem(int origin, String name, String params){ super(origin, origin); this.name = name; this.params = params; }
        @Override void write(StringBuilder out, Emitter emitter){
            out.append("funcdef ").append(name).append(' ')
                .append(params.isEmpty() ? "~" : params).append(' ')
                .append(emitter.itemSlot(end)).append('\n');
        }
        @Override int priority(){ return 20; }
    }

    private static final class FuncCallItem extends Item{
        final String name, args, result;
        FuncCallItem(int from, int to, String name, String args, String result){
            super(from, to); this.name = name; this.args = args; this.result = result;
        }
        @Override void write(StringBuilder out, Emitter emitter){
            out.append("funccall ").append(name).append(" \"")
                .append(escape(args)).append("\" ")
                .append(result.isEmpty() ? "~" : result).append('\n');
        }
        @Override int priority(){ return 20; }
    }

    private static final class ReturnItem extends Item{
        final String expression;
        ReturnItem(int from, int to, String expression){ super(from, to); this.expression = expression; }
        @Override void write(StringBuilder out, Emitter emitter){
            out.append("return \"").append(escape(expression)).append("\"\n");
        }
        @Override int priority(){ return 100; }
    }

    private static String escape(String text){
        // Must stay in lockstep with the parser side (SugarStatements.escapeQuoted); sharing
        // the implementation keeps recompilation verification immune to one-sided rule changes.
        return SugarStatements.escapeQuoted(text);
    }

    // ===== Candidate and inverse patterns ================================================

    private record Context(int breakTarget, int continueTarget, Context parent){
        int nearestBreak(){
            for(Context c = this; c != null; c = c.parent) if(c.breakTarget >= 0) return c.breakTarget;
            return -1;
        }
        int nearestContinue(){
            for(Context c = this; c != null; c = c.parent) if(c.continueTarget >= 0) return c.continueTarget;
            return -1;
        }
    }

    private record ConditionParse(int start, int jump, int body, int falseTarget, Condition condition){
        int conditionEnd(){ return jump; }
        int trueEntry(){ return body; }
        int falseEntry(){ return falseTarget; }
    }

    private static final class IfFrame{
        final List<ConditionParse> branches = new ArrayList<>();
        final List<Integer> bodyEnds = new ArrayList<>();
        boolean hasElse;
        int elseMarker, elseStart, elseEnd, exit;
    }

    private static final class Frame{
        enum Kind{ IF, WHILE, FOR, SWITCH, UNIT, UNIT_FOR }
        Kind kind;
        int start, bodyStart, bodyEnd, exit, resume, continueTarget;
        /** Breaks may be threaded past the structural exit label; the blockend still belongs
         *  at exit, while this optional target is accepted when recognizing BreakItem jumps. */
        int breakTarget = -1;
        String variable, initial, step, switchValue;
        String shortCircuitExpression;
        int shortCircuitBody = -1, shortCircuitFalse = -1;
        Condition condition;
        IfFrame ifFrame;
        List<Integer> caseTargets;
        List<String> caseValues;
        /**
         * Raw (guard-less) jump table: the card's own lowering is the dispatch plus its slot
         * rows, so the body region starts after them and one body can own several slot values.
         * These fields are only set by {@link Candidate#tryBareSwitchTable}.
         */
        boolean rawTable;
        /** Packed stride table ({@link Candidate#tryStrideSwitch}). */
        boolean strideTable;
        int strideLen;
        String strideTemp = "";
        boolean strideRelative;
        int rowsEnd = -1;
        /** Slot values per {@link #caseTargets} entry, ascending. */
        List<List<Long>> caseSlotValues;
        /** Extra case values emitted on the default label to pin the table's span (see
         *  {@link Candidate#tryBareSwitchTable}); the compiled row is the same either way. */
        List<Long> defaultCaseValues = new ArrayList<>();
        /** Statement the {@code default} card sits on, or -1 when the switch declares none. */
        int defaultStart = -1;
        /**
         * Unit-control card ({@link Candidate#tryUnitCard}). The region is the compiler's own
         * {@code ubind}/flag lowering and is reproduced by the card, so there is no condition or
         * body to describe: {@link #unitCard} is the whole source line of a plain card
         * ({@code unitbind}/{@code unitnext}/{@code unitfree}), while a {@code unitfor} head is
         * written from the three operand fields.
         */
        String unitCard = "", unitCount = "", unitType = "", unitVariable = "", unitMode = "normal";

        double recoveryLoss(){
            // Unit cards are matched against the compiler's own private names, i.e. the shape is
            // proven before it is offered; no speculative decomposition may outrank one.
            if(kind == Kind.UNIT || kind == Kind.UNIT_FOR) return -6.0;
            // A confirmed short-circuit layout is preferable to a coincidentally valid native
            // decomposition: the latter can erase the fact that the right operand was conditional.
            if(shortCircuitExpression != null) return -4.0 + RecoveryPredicate.parseShortCircuit(shortCircuitExpression)
                .map(RecoveryPredicate.Predicate::loss).orElse(8.0);
            if(ifFrame != null && !ifFrame.branches.isEmpty()) return ifFrame.branches.get(0).condition.recoveryLoss();
            if(condition != null) return condition.recoveryLoss();
            return RecoveryPredicate.BASE_COST + 2.0;
        }
    }

    private static final class FunctionInfo{
        final String name;
        final int entry, finalTail;
        String params = "";
        FunctionInfo(String name, int entry, int finalTail){ this.name = name; this.entry = entry; this.finalTail = finalTail; }
        int zoneEnd(){ return finalTail + 1; }
        String ret(){ return "__ls_func_" + name + "_ret"; }
        String result(){ return "__ls_func_" + name + "_result"; }
    }

    private static final class CallSite{
        final int from, to, anchor;
        final FunctionInfo function;
        final String args, result;
        CallSite(int from, int to, int anchor, FunctionInfo function, String args, String result){
            this.from = from; this.to = to; this.anchor = anchor; this.function = function;
            this.args = args; this.result = result;
        }
    }

    private static final class Candidate{
        final Program program;
        final List<String> notes;
        final List<Item> items = new ArrayList<>();
        final List<FunctionInfo> functions = new ArrayList<>();
        final Map<Integer, CallSite> calls = new HashMap<>();
        final Set<Integer> claimed = new HashSet<>();
        final Set<Integer> hidden = new HashSet<>();
        /** Active backtracking directive; null on the greedy pass. */
        private RecoveryVeto veto;
        /** Cursors where tryFrames faced more than one candidate (recorded on the greedy pass). */
        private List<Integer> decisions;
        int structured, passthrough;
        /**
         * Unit-control card recovery is a switchable layer: {@link SugarDecompiler#infer} retries
         * without it when a unit candidate fails the gate, so a shape this compiler never lowered
         * can never cost a program the structure the generic reading recovers.
         */
        boolean unitCards = true;
        /** How many unit cards were actually emitted (the retry is pointless without one). */
        private int unitFrames;
        /**
         * Index base of the statement list being lowered, and whether it is a hoisted function
         * body. The unit card lowering numbers its private temporaries by that list's own index
         * ({@code __ls_ub_n_<prefix><index>}), and {@link #unitIndexMatches} has to reproduce it.
         */
        private int scopeBase;
        private boolean scopeFunction;
        /** {@code __ls_ub_*_<prefix><index>} prefix: empty in main, {@code func_<name>_} in a body. */
        private String unitPrefix = "";

        Candidate(Program program, List<String> notes){ this.program = program; this.notes = notes; }

        void recoverFunctions(){
            Map<String, List<Integer>> tails = new HashMap<>();
            for(int i = 0; i < program.statements.size(); i++){
                Statement s = program.statements.get(i);
                if(s.kind().equals("set") && s.tokens.length >= 3 && s.token(1).equals("@counter")){
                    String name = functionNameFromReturn(s.token(2));
                    if(name == null || isInjectedBuiltin(name)) continue;
                    tails.computeIfAbsent(name, k -> new ArrayList<>()).add(i);
                }
            }
            if(tails.isEmpty()) return;

            Map<String, Integer> entries = new HashMap<>();
            List<Integer> preludePositions = new ArrayList<>();
            Map<Integer, Integer> preludeLengths = new HashMap<>();
            for(int i = 0; i + 1 < program.statements.size(); i++){
                Statement first = program.statements.get(i);
                // New 2-instruction prelude: `op add __ls_func_<name>_ret @counter 1; jump entry always`
                if(first.kind().equals("op") && first.tokens.length >= 5
                    && first.token(1).equals("add") && first.token(2).startsWith("__ls_func_")
                    && first.token(3).equals("@counter") && first.token(4).equals("1")){
                    String name = functionNameFromReturn(first.token(2));
                    Statement jump = program.statements.get(i + 1);
                    if(name != null && !isInjectedBuiltin(name) && jump.isAlways() && jump.target >= 0 && tails.containsKey(name)){
                        entries.putIfAbsent(name, jump.target);
                        if(entries.get(name) == jump.target){
                            preludePositions.add(i);
                            preludeLengths.put(i, 2);
                        }
                    }
                    continue;
                }
                // Legacy 3-instruction prelude: `set ret @counter; op add ret ret 2; jump entry always`
                if(i + 2 < program.statements.size() && first.kind().equals("set") && first.tokens.length >= 3
                    && first.token(1).startsWith("__ls_func_") && first.token(2).equals("@counter")){
                    String name = functionNameFromReturn(first.token(1));
                    if(name == null || isInjectedBuiltin(name) || !matches(i + 1, "op", "add", first.token(1), first.token(1), "2")) continue;
                    Statement jump = program.statements.get(i + 2);
                    if(!jump.isAlways() || jump.target < 0 || !tails.containsKey(name)) continue;
                    entries.putIfAbsent(name, jump.target);
                    if(entries.get(name) == jump.target){
                        preludePositions.add(i);
                        preludeLengths.put(i, 3);
                    }
                }
            }
            if(entries.isEmpty()) return;

            List<FunctionInfo> found = new ArrayList<>();
            for(Map.Entry<String, Integer> entry : entries.entrySet()){
                List<Integer> list = tails.get(entry.getKey());
                int finalTail = list.get(list.size() - 1);
                if(entry.getValue() < finalTail) found.add(new FunctionInfo(entry.getKey(), entry.getValue(), finalTail));
            }
            found.sort((a, b) -> Integer.compare(a.entry, b.entry));
            for(int i = 0; i + 1 < found.size(); i++){
                if(found.get(i).zoneEnd() > found.get(i + 1).entry){
                    notes.add("overlapping function bodies; function recovery skipped");
                    return;
                }
            }

            // CFG closure over every zone (see functionZoneViolation): the compiler lowers a
            // function body as a region crossed only by call-prelude jumps, so any other
            // static jump across a zone boundary means the "function" is hand-written mlog
            // mimicking the prelude/tail shapes. Following the overlapping-bodies precedent,
            // one mimic shape abandons the whole recovery instead of structuring around it.
            Map<Integer, Integer> preludeJumps = new HashMap<>();
            for(int position : preludePositions){
                int len = preludeLengths.getOrDefault(position, 3);
                Statement headStmt = program.statements.get(position);
                String retTok = len == 2 ? headStmt.token(2) : headStmt.token(1);
                String preludeName = functionNameFromReturn(retTok);
                Integer preludeEntry = preludeName == null ? null : entries.get(preludeName);
                if(preludeEntry != null) preludeJumps.put(position + len - 1, preludeEntry);
            }
            String zoneViolation = functionZoneViolation(found, preludeJumps);
            if(zoneViolation != null){
                notes.add(zoneViolation);
                return;
            }

            functions.addAll(found);
            for(FunctionInfo function : functions){
                for(int i = function.entry; i < function.zoneEnd(); i++) claimed.add(i);
            }

            // The normal-mode compiler inserts one jump over all hoisted bodies.
            int firstEntry = functions.stream().mapToInt(f -> f.entry).min().orElse(program.statements.size());
            int lastEnd = functions.stream().mapToInt(FunctionInfo::zoneEnd).max().orElse(program.statements.size());
            // The compiler adds exactly one main-tail jump immediately before the first
            // hoisted function entry. Do not hide every earlier jump to the same terminal:
            // jump-threaded switch break/default edges can legitimately target __ls_end too.
            int mainTailJump = firstEntry - 1;
            if(mainTailJump >= 0 && mainTailJump < program.statements.size()){
                Statement s = program.statements.get(mainTailJump);
                if(s.isAlways() && s.target >= lastEnd) hidden.add(mainTailJump);
            }

            // The normal-mode compiler also ends main's statements with the entry skip
            // (SugarCompiler.entrySkipLine), which sits immediately above that tail jump and is
            // what keeps execution away from the persistence carriers. It is the compiler's own
            // statement, not the author's: recompiling the recovered source appends it again
            // (SugarCompiler restores the source without it), so emitting it here would give the
            // round trip a second copy and fail the recompilation gate. Hide it like the tail
            // jump. Without recovered functions there is no tail jump and the skip is the last
            // statement of the emitted text, where recompilation recognizes it as its own.
            int skipCursor = firstEntry - 1;
            if(skipCursor >= 0 && hidden.contains(skipCursor)) skipCursor--;
            if(skipCursor >= 0 && isEntrySkip(program.statements, skipCursor)) hidden.add(skipCursor);

            for(int position : preludePositions){
                CallSite site = makeCallSite(position);
                if(site != null){
                    calls.put(site.from, site);
                    for(int i = site.from; i <= site.to; i++) claimed.add(i);
                }
            }
        }

        /**
         * Static-jump closure over every recovered function zone {@code [entry, zoneEnd)}.
         * The lowering invariants being checked: a function zone is entered only by a call
         * prelude's leading {@code jump <entry> always} (which may sit in main or, for a
         * nested call, inside another body's zone) and left only by the final
         * {@code set @counter <ret>} trampoline falling through. Any other static jump across
         * a zone boundary means the detected "function" is hand-written mlog that merely
         * mimics the prelude/tail shapes — recovering around it would claim statements whose
         * control flow the structured view cannot represent.
         *
         * <p>{@code preludeJumps} maps a prelude jump index to the entry of its own function;
         * those jumps are the only legal boundary crossings (their target equals the entry by
         * construction of {@code preludePositions}). Threaded switch break/default edges are
         * never misjudged: they live in main and target {@code __ls_end}, which lies outside
         * every zone.</p>
         *
         * @return a note describing the first violation, or null when every zone is closed;
         *         on violation the caller abandons function recovery entirely (the flat
         *         fallback keeps the program byte-identical behind recompilation verification)
         */
        private String functionZoneViolation(List<FunctionInfo> found, Map<Integer, Integer> preludeJumps){
            for(FunctionInfo function : found){
                int zoneEnd = function.zoneEnd();
                for(int i = 0; i < program.statements.size(); i++){
                    Statement statement = program.statements.get(i);
                    if(!statement.isJump() || statement.target < 0) continue;
                    boolean insideZone = i >= function.entry && i < zoneEnd;
                    boolean targetsZone = statement.target >= function.entry && statement.target < zoneEnd;
                    if(insideZone == targetsZone) continue;
                    if(preludeJumps.getOrDefault(i, -1) == statement.target) continue;
                    if(!insideZone){
                        return "jump at instruction " + i + " enters function " + function.name
                            + "'s body; function recovery skipped";
                    }
                    return "jump at instruction " + i + " leaves function " + function.name
                        + "'s body; function recovery skipped";
                }
            }
            return null;
        }

        /** Binds call arguments by scanning backwards from the @counter prelude for consecutive
         *  'set' statements whose targets appear inside the function body. This relies on name
         *  coincidence: an unrelated earlier 'set' of a same-named variable can be miscounted as
         *  an argument. Harmless here — wrong bindings fail recompilation verification and the
         *  region falls back to raw vanilla statements. */
        private CallSite makeCallSite(int position){
            Statement setRet = program.statements.get(position);
            boolean compactPrelude = setRet.kind().equals("op") && setRet.tokens.length >= 5 && setRet.token(1).equals("add");
            String retTok = compactPrelude ? setRet.token(2) : setRet.token(1);
            FunctionInfo function = functionByName(functionNameFromReturn(retTok));
            if(function == null) return null;

            Set<String> bodyNames = bodyNames(function);
            List<Integer> bindingPositions = new ArrayList<>();
            int p = position - 1;
            while(p >= 0 && !claimed.contains(p)){
                Statement s = program.statements.get(p);
                if(!s.kind().equals("set") || s.tokens.length < 3 || s.token(1).startsWith("__ls_")) break;
                if(!bodyNames.contains(s.token(1))) break;
                bindingPositions.add(0, p);
                p--;
            }

            StringBuilder args = new StringBuilder();
            List<String> params = new ArrayList<>();
            for(int i = 0; i < bindingPositions.size(); i++){
                if(i > 0) args.append(", ");
                Statement binding = program.statements.get(bindingPositions.get(i));
                String source = binding.token(2);
                if(ExprCompiler.isTemp(source)) return null;
                args.append(source);
                params.add(binding.token(1));
            }
            if(function.params.isEmpty() && !params.isEmpty()) function.params = String.join(",", params);

            int end = compactPrelude ? (position + 1) : (position + 2);
            String result = "";
            if(position + 3 < program.statements.size()){
                Statement copy = program.statements.get(position + 3);
                if(copy.kind().equals("set") && copy.tokens.length >= 3 && copy.token(2).equals(function.result())){
                    result = copy.token(1);
                    end = position + 3;
                }
            }
            int from = bindingPositions.isEmpty() ? position : bindingPositions.get(0);
            return new CallSite(from, end, position, function, args.toString(), result);
        }

        private Set<String> bodyNames(FunctionInfo function){
            Set<String> result = new HashSet<>();
            for(int i = function.entry; i < function.finalTail; i++){
                Statement s = program.statements.get(i);
                for(int k = 1; k < s.tokens.length; k++){
                    String token = s.token(k);
                    if(isIdentifier(token) && !token.startsWith("__ls_")) result.add(token);
                }
            }
            return result;
        }

        private static boolean isIdentifier(String token){
            if(token == null || token.isEmpty() || token.startsWith("@") || token.startsWith("\"")) return false;
            char first = token.charAt(0);
            return Character.isLetter(first) || first == '_';
        }

        /** Integral literal in a table operand (guards, op sub offset), or null. */
        private static Double integerLiteral(String token){
            if(token == null || token.isEmpty()) return null;
            try{
                double value = Double.parseDouble(token);
                return value == Math.rint(value) && Double.isFinite(value) ? value : null;
            }catch(NumberFormatException ignored){
                return null;
            }
        }

        private static String functionNameFromReturn(String token){
            if(token == null || !token.startsWith("__ls_func_") || !token.endsWith("_ret")) return null;
            String name = token.substring("__ls_func_".length(), token.length() - "_ret".length());
            return name.isEmpty() ? null : name;
        }

        /** Injected data-subsystem operations ({@code __ls_builtin_*}) share the function
         *  trampoline shape but are not user {@code funcdef}s. Recovering them as functions
         *  would invent cards the declaration-based API cannot round-trip; skip them so the
         *  region stays vanilla behind the verify gate unless a carrier restores the decls. */
        private static boolean isInjectedBuiltin(String name){
            return name.startsWith("__ls_builtin_");
        }

        private FunctionInfo functionByName(String name){
            if(name == null) return null;
            for(FunctionInfo function : functions) if(function.name.equals(name)) return function;
            return null;
        }

        private boolean matches(int index, String... expected){
            if(index < 0 || index >= program.statements.size()) return false;
            Statement statement = program.statements.get(index);
            if(statement.tokens.length < expected.length) return false;
            for(int i = 0; i < expected.length; i++){
                if(!expected[i].equals("*") && !expected[i].equals(statement.token(i))) return false;
            }
            return true;
        }

        void parseMain(RecoveryVeto veto, List<Integer> decisionLog){
            this.veto = veto;
            this.decisions = decisionLog;
            unitPrefix = "";
            scopeBase = 0;
            scopeFunction = false;
            parseRange(0, program.statements.size(), null);
            for(FunctionInfo function : functions) emitFunction(function);
        }

        void emitFunction(FunctionInfo function){
            // Hoisted bodies are lowered with their own name prefix and their own index base.
            unitPrefix = "func_" + function.name + "_";
            scopeBase = items.size();
            scopeFunction = true;
            FuncDefItem definition = new FuncDefItem(function.entry, function.name, function.params);
            items.add(definition);
            int cursor = function.entry;
            while(cursor < function.finalTail){
                int next = emitReturnIfPresent(cursor, function);
                if(next > cursor){ cursor = next; continue; }
                if(claimed.contains(cursor)){
                    CallSite call = callAt(cursor);
                    if(call != null){
                        items.add(new FuncCallItem(call.from, call.to, call.function.name, call.args, call.result));
                        structured++;
                        cursor = call.to + 1;
                        continue;
                    }
                }
                Frame frame = tryFrames(cursor, function.finalTail);
                if(frame != null){ emitFrame(frame, null); cursor = frame.resume; }
                else { addFlat(cursor, null); cursor++; }
            }
            BlockEndItem end = new BlockEndItem(function.finalTail);
            items.add(end);
            definition.end = end;
            structured++;
        }

        int emitReturnIfPresent(int cursor, FunctionInfo function){
            Statement current = program.statements.get(cursor);
            if(current.kind().equals("set") && current.tokens.length >= 3
                && current.token(1).equals("@counter") && current.token(2).equals(function.ret())){
                items.add(new ReturnItem(cursor, cursor, ""));
                structured++;
                return cursor + 1;
            }
            if(!isChainStatement(current)) return cursor;
            List<ExprCompiler.Line> lines = new ArrayList<>();
            int p = cursor;
            while(p < function.finalTail && isChainStatement(program.statements.get(p))){
                lines.add(toExprLine(program.statements.get(p)));
                p++;
            }
            if(p >= function.finalTail) return cursor;
            Statement ret = program.statements.get(p);
            if(!ret.kind().equals("set") || ret.tokens.length < 3 || !ret.token(1).equals("@counter")
                || !ret.token(2).equals(function.ret())) return cursor;
            if(lines.isEmpty()) return cursor;
            ExprCompiler.Line last = lines.get(lines.size() - 1);
            if(!(last instanceof ExprCompiler.OpLine op) || !op.dest.equals(function.result())) return cursor;
            String expression = rebuild(lines);
            if(expression == null) return cursor;
            items.add(new ReturnItem(cursor, p, expression));
            structured++;
            return p + 1;
        }

        private boolean isChainStatement(Statement s){
            return s.kind().equals("op") || s.kind().equals("sensor");
        }

        private ExprCompiler.Line toExprLine(Statement s){
            if(s.kind().equals("sensor")) return new ExprCompiler.SensorLine(s.token(1), s.token(2), s.token(3));
            return new ExprCompiler.OpLine(s.token(1), s.token(2), s.token(3), s.token(4));
        }

        private String rebuild(List<ExprCompiler.Line> lines){
            try{ return ExprCompiler.rebuild(lines); }
            catch(Throwable ignored){ return null; }
        }

        private CallSite callAt(int cursor){
            for(CallSite call : calls.values()) if(cursor >= call.from && cursor <= call.to) return call;
            return null;
        }

        void resetFlat(){
            items.clear();
            structured = 0;
            passthrough = 0;
            for(int i = 0; i < program.statements.size(); i++){
                if(hidden.contains(i) || claimedFunction(i)) continue;
                addFlat(i, null);
            }
        }

        private boolean claimedFunction(int index){
            for(FunctionInfo function : functions){
                if(index >= function.entry && index < function.zoneEnd()) return true;
            }
            return false;
        }

        private void parseRange(int from, int to, Context context){
            int cursor = from;
            while(cursor < to){
                if(hidden.contains(cursor)){ cursor++; continue; }
                FunctionInfo owner = functionAt(cursor);
                if(owner != null){ cursor = owner.zoneEnd(); continue; }
                CallSite call = calls.get(cursor);
                if(call != null){
                    items.add(new FuncCallItem(call.from, call.to, call.function.name, call.args, call.result));
                    structured++;
                    cursor = call.to + 1;
                    continue;
                }

                Frame frame = tryFrames(cursor, to);
                if(frame != null){
                    emitFrame(frame, context);
                    cursor = frame.resume;
                }else{
                    addFlat(cursor, context);
                    cursor++;
                }
            }
        }

        // ===== Unit-control cards ===========================================================

        /**
         * Recognizes the unit-control cards ({@code unitbind}, {@code unitnext}, {@code unitfor},
         * {@code unitfree}) from the compiler's own lowering of them.
         *
         * <p>Unlike the other candidates this is not an inference from jump shapes: the region is
         * built from the private {@code __ls_ub_*} temporaries and a fixed instruction sequence
         * ({@code emitUnitBind} / {@code emitUnitNext} / {@code emitUnitFor} / {@code emitUnitFree}),
         * so a program that merely calls {@code ubind} or reads {@code @flag} never matches, and
         * a match is checked instruction by instruction — every jump target included. That is
         * what lets a stripped carrier open as the card again instead of as the generic if/loop
         * reading of the same scan loop ({@code unitfor} in particular has no vanilla shape a
         * reader could recognize by intent).</p>
         *
         * <p>The lowering numbers its temporaries with the statement's index in the list it is
         * lowering ({@code __ls_ub_n_3}); the compiler regenerates those names from the recovered
         * card's position, so a card that would land at another index cannot reproduce the
         * instruction stream. That condition is checked here: refusing the match leaves the
         * program with the reading it had before this recovery existed, while accepting it and
         * failing the gate would cost the program every structure the generic pass recovered.</p>
         */
        private Frame tryUnitCard(int at, int limit){
            if(!unitCards || at + 6 > limit) return null;
            if(!unitLine(at, "op", "floor", "__ls_ub_x", "@thisx", "0")) return null;
            if(!unitLine(at + 1, "op", "mul", "__ls_ub_uid", "__ls_ub_x", "1000")) return null;
            if(!unitLine(at + 2, "op", "floor", "__ls_ub_y", "@thisy", "0")) return null;
            if(!unitLine(at + 3, "op", "add", "__ls_ub_uid", "__ls_ub_uid", "__ls_ub_y")) return null;
            if(!unitLine(at + 4, "op", "add", "__ls_ub_uid", "__ls_ub_uid", "1")) return null;

            Statement head = program.statements.get(at + 5);
            if(head.kind().equals("ubind")) return unitFreeFrame(at, limit);
            if(unitTempIndex(at + 5, 1, "i") != null) return unitForTableFrame(at, limit);
            if(unitTempIndex(at + 5, 1, "n") != null) return unitForFrame(at, limit);
            if(head.kind().equals("jump")){
                Frame next = unitNextFrame(at, limit);
                return next != null ? next : unitBindFrame(at, limit);
            }
            return null;
        }

        private String matchCandidateMode(int at, int limit, String flag, String ctrl, int reject, int[] outNext){
            if(at + 2 <= limit
                && unitLine(at, "sensor", ctrl, "@unit", "@controlled")
                && unitJump(at + 1, reject, "greaterThan", ctrl, "1")){
                outNext[0] = at + 2;
                return "force";
            }
            if(at + 5 <= limit
                && unitJump(at, reject, "notEqual", flag, "0")
                && unitLine(at + 1, "sensor", ctrl, "@unit", "@controlled")
                && unitLine(at + 3, "sensor", flag, "@unit", "@flag")
                && unitJump(at + 4, reject, "notEqual", flag, "0")){
                if(unitJump(at + 2, reject, "greaterThan", ctrl, "1")){
                    outNext[0] = at + 5;
                    return "normal";
                }
                if(unitJump(at + 2, reject, "notEqual", ctrl, "0")){
                    outNext[0] = at + 5;
                    return "strict";
                }
            }
            return null;
        }

        private static String modeSuffix(String mode){
            return (mode == null || "normal".equals(mode)) ? "" : (" " + mode);
        }

        private Frame unitFreeFrame(int at, int limit){
            int b = at + 5;
            int end = b + 9;
            if(end > limit) return null;
            String index = unitTempIndex(b + 2, 1, "d");
            if(!unitIndexMatches(index)) return null;
            String dead = unitTemp("d", index), flag = unitTemp("f", index);
            String variable = program.statements.get(b).token(1);
            if(!unitOperand(variable)) return null;
            boolean ok = unitLine(b, "ubind", variable)
                && unitJump(b + 1, end, "equal", "@unit", "null")
                && unitLine(b + 2, "sensor", dead, "@unit", "@dead")
                && unitJump(b + 3, end, "notEqual", dead, "0")
                && unitLine(b + 4, "sensor", flag, "@unit", "@flag")
                && unitJump(b + 5, end, "notEqual", flag, "__ls_ub_uid")
                && unitLine(b + 6, "ucontrol", "flag", "0", "0", "0", "0", "0")
                && unitLine(b + 7, "ucontrol", "unbind", "0", "0", "0", "0", "0")
                && unitLine(b + 8, "set", variable, "null");
            return ok ? unitCardFrame(at, end, "unitfree " + variable) : null;
        }

        private Frame unitBindFrame(int at, int limit){
            int b = at + 5;
            String index = unitTempIndex(b, 3, "h");
            if(!unitIndexMatches(index)) return null;
            String hold = unitTemp("h", index), flag = unitTemp("f", index), dead = unitTemp("d", index),
                ctrl = unitTemp("c", index), anchor = unitTemp("a", index), steps = unitTemp("s", index);
            int scan = b + 8, lost = b + 7, loop = b + 10, keep = b + 17;
            if(keep + 6 > limit) return null;
            int[] next = new int[1];
            String mode = matchCandidateMode(keep + 4, limit, flag, ctrl, loop, next);
            if(mode == null) return null;
            int claimAt = next[0];
            int take = claimAt + 10, fail = take + 3, end = fail + 2;
            if(end > limit) return null;
            String type = program.statements.get(b + 12).token(1);
            String variable = program.statements.get(take).token(1);
            if(!unitOperand(variable)) return null;
            boolean ok = unitJump(b, scan, "equal", hold, "null")
                && unitLine(b + 1, "ubind", hold)
                && unitJump(b + 2, lost, "equal", "@unit", "null")
                && unitLine(b + 3, "sensor", dead, "@unit", "@dead")
                && unitJump(b + 4, lost, "notEqual", dead, "0")
                && unitLine(b + 5, "sensor", flag, "@unit", "@flag")
                && unitJump(b + 6, take, "strictEqual", flag, "__ls_ub_uid")
                && unitLine(b + 7, "set", hold, "null")
                && unitLine(b + 8, "set", steps, "0")
                && unitLine(b + 9, "set", anchor, "null")
                && unitLine(b + 10, "op", "add", steps, steps, "1")
                && unitJump(b + 11, fail, "greaterThan", steps, "8192")
                && unitLine(b + 12, "ubind", type)
                && unitJump(b + 13, fail, "equal", "@unit", "null")
                && unitJump(b + 14, fail, "equal", "@unit", anchor)
                && unitJump(b + 15, keep, "notEqual", anchor, "null")
                && unitLine(b + 16, "set", anchor, "@unit")
                && unitLine(b + 17, "sensor", dead, "@unit", "@dead")
                && unitJump(b + 18, loop, "notEqual", dead, "0")
                && unitLine(b + 19, "sensor", flag, "@unit", "@flag")
                && unitJump(b + 20, take, "strictEqual", flag, "__ls_ub_uid")
                && unitClaim(claimAt, index, loop)
                && unitLine(take, "set", variable, "@unit")
                && unitLine(take + 1, "set", hold, "@unit")
                && unitJump(take + 2, end, "always", "x", "false")
                && unitLine(fail, "set", variable, "null")
                && unitLine(fail + 1, "set", hold, "null");
            return ok ? unitCardFrame(at, end, "unitbind " + type + " " + variable + modeSuffix(mode)) : null;
        }

        private Frame unitNextFrame(int at, int limit){
            int b = at + 5;
            String index = unitTempIndex(b, 3, "h");
            if(!unitIndexMatches(index)) return null;
            String hold = unitTemp("h", index), flag = unitTemp("f", index), dead = unitTemp("d", index),
                ctrl = unitTemp("c", index), anchor = unitTemp("a", index), steps = unitTemp("s", index);
            int scan = b + 8, lost = b + 7, loop = b + 10, keep = b + 17;
            if(keep + 6 > limit) return null;
            int[] next = new int[1];
            String mode = matchCandidateMode(keep + 4, limit, flag, ctrl, loop, next);
            if(mode == null) return null;
            int claimAt = next[0];
            int take = claimAt + 10, fail = take + 3, end = fail + 2;
            if(end > limit) return null;
            String type = program.statements.get(b + 12).token(1);
            String variable = program.statements.get(take).token(1);
            if(!unitOperand(variable)) return null;
            boolean ok = unitJump(b, scan, "equal", hold, "null")
                && unitLine(b + 1, "ubind", hold)
                && unitJump(b + 2, lost, "equal", "@unit", "null")
                && unitLine(b + 3, "sensor", dead, "@unit", "@dead")
                && unitJump(b + 4, lost, "notEqual", dead, "0")
                && unitLine(b + 5, "sensor", flag, "@unit", "@flag")
                && unitJump(b + 6, take, "strictEqual", flag, "__ls_ub_uid")
                && unitLine(b + 7, "set", hold, "null")
                && unitLine(b + 8, "set", steps, "0")
                && unitLine(b + 9, "set", anchor, "null")
                && unitLine(b + 10, "op", "add", steps, steps, "1")
                && unitJump(b + 11, fail, "greaterThan", steps, "8192")
                && unitLine(b + 12, "ubind", type)
                && unitJump(b + 13, fail, "equal", "@unit", "null")
                && unitJump(b + 14, fail, "equal", "@unit", anchor)
                && unitJump(b + 15, keep, "notEqual", anchor, "null")
                && unitLine(b + 16, "set", anchor, "@unit")
                && unitLine(b + 17, "sensor", dead, "@unit", "@dead")
                && unitJump(b + 18, loop, "notEqual", dead, "0")
                && unitLine(b + 19, "sensor", flag, "@unit", "@flag")
                && unitJump(b + 20, loop, "strictEqual", flag, "__ls_ub_uid")
                && unitClaim(claimAt, index, loop)
                && unitLine(take, "set", variable, "@unit")
                && unitLine(take + 1, "set", hold, "null")
                && unitJump(take + 2, end, "always", "x", "false")
                && unitLine(fail, "set", variable, "null")
                && unitLine(fail + 1, "set", hold, "null");
            return ok ? unitCardFrame(at, end, "unitnext " + type + " " + variable + modeSuffix(mode)) : null;
        }

        private Frame unitForFrame(int at, int limit){
            int b = at + 5;
            String index = unitTempIndex(b, 1, "n");
            if(!unitIndexMatches(index)) return null;
            String seen = unitTemp("n", index), phase = unitTemp("p", index), owned = unitTemp("o", index),
                anchor = unitTemp("a", index), steps = unitTemp("s", index), room = unitTemp("r", index),
                flag = unitTemp("f", index), dead = unitTemp("d", index), ctrl = unitTemp("c", index);
            int scan = b + 5, mark = b + 12, keep = b + 13;
            if(keep + 6 > limit) return null;
            int[] next = new int[1];
            String mode = matchCandidateMode(keep + 5, limit, flag, ctrl, scan, next);
            if(mode == null) return null;
            int limCheck = next[0];
            int claimAt = limCheck + 2;
            int ours = claimAt + 12, countLabel = ours + 3, wrap = countLabel + 2, give = wrap + 7;
            if(give + 1 > limit) return null;
            Statement guard = program.statements.get(b + 6);
            int after = guard.target;
            int step = after - 2;
            if(after <= give + 2 || after > limit || step < give + 1) return null;
            Statement back = program.statements.get(step + 1);
            if(!back.isAlways() || back.target != scan) return null;

            String type = program.statements.get(b + 7).token(1);
            String count = program.statements.get(limCheck).token(4);
            String variable = program.statements.get(give).token(1);
            if(!unitOperand(variable)) return null;
            boolean ok = unitLine(b, "set", seen, "0")
                && unitLine(b + 1, "set", phase, "0")
                && unitLine(b + 2, "set", owned, "0")
                && unitLine(b + 3, "set", anchor, "null")
                && unitLine(b + 4, "set", steps, "0")
                && unitLine(b + 5, "op", "add", steps, steps, "1")
                && unitJump(b + 6, after, "greaterThan", steps, "8192")
                && unitLine(b + 7, "ubind", type)
                && unitJump(b + 8, wrap, "equal", "@unit", "null")
                && unitJump(b + 9, mark, "equal", anchor, "null")
                && unitJump(b + 10, wrap, "equal", "@unit", anchor)
                && unitJump(b + 11, keep, "always", "x", "false")
                && unitLine(b + 12, "set", anchor, "@unit")
                && unitLine(b + 13, "sensor", dead, "@unit", "@dead")
                && unitJump(b + 14, scan, "notEqual", dead, "0")
                && unitLine(b + 15, "sensor", flag, "@unit", "@flag")
                && unitJump(b + 16, ours, "strictEqual", flag, "__ls_ub_uid")
                && unitJump(b + 17, scan, "equal", phase, "0")
                && unitJump(limCheck, scan, "greaterThanEq", seen, count)
                && unitJump(limCheck + 1, scan, "lessThanEq", room, "0")
                && unitClaim(claimAt, index, scan)
                && unitLine(claimAt + 10, "op", "sub", room, room, "1")
                && unitJump(claimAt + 11, give, "always", "x", "false")
                && unitJump(ours, countLabel, "equal", phase, "0")
                && unitJump(ours + 1, scan, "greaterThanEq", seen, count)
                && unitJump(ours + 2, give, "always", "x", "false")
                && unitLine(countLabel, "op", "add", owned, owned, "1")
                && unitJump(countLabel + 1, scan, "always", "x", "false")
                && unitJump(wrap, after, "notEqual", phase, "0")
                && unitLine(wrap + 1, "set", phase, "1")
                && unitLine(wrap + 2, "set", seen, "0")
                && unitLine(wrap + 3, "set", steps, "0")
                && unitLine(wrap + 4, "op", "sub", room, count, owned)
                && unitJump(wrap + 5, scan, "equal", "@unit", "null")
                && unitJump(wrap + 6, keep, "always", "x", "false")
                && unitLine(give, "set", variable, "@unit")
                && unitLine(step, "op", "add", seen, seen, "1");
            if(!ok) return null;

            Frame frame = new Frame();
            frame.kind = Frame.Kind.UNIT_FOR;
            frame.start = at;
            frame.bodyStart = give + 1;
            frame.bodyEnd = step;
            frame.exit = after;
            frame.resume = after;
            frame.continueTarget = step;
            frame.unitCount = count;
            frame.unitType = type;
            frame.unitVariable = variable;
            frame.unitMode = mode;
            return frame;
        }

        private Frame unitForTableFrame(int at, int limit){
            int b = at + 5;
            String index = unitTempIndex(b, 1, "i");
            if(!unitIndexMatches(index)) return null;
            String idx = unitTemp("i", index), off = unitTemp("o", index), cd = unitTemp("k", index),
                anchor = unitTemp("a", index), steps = unitTemp("s", index),
                flag = unitTemp("f", index), dead = unitTemp("d", index), ctrl = unitTemp("c", index);
            int disp = b + 1;
            if(disp + 4 > limit) return null;
            if(!unitLine(b, "set", idx, "0")
                || !unitLine(disp, "op", "mul", off, idx, "2")
                || !unitLine(disp + 1, "op", "add", "@counter", "@counter", off)){
                return null;
            }
            int firstJump = disp + 3;
            if(firstJump >= limit) return null;
            int check = program.statements.get(firstJump).target;
            int table1Start = disp + 2;
            if(check <= table1Start || (check - table1Start) % 2 != 0) return null;
            int count = (check - table1Start) / 2;
            if(count < 1 || count > 16 || check + 18 > limit) return null;
            for(int k = 0; k < count; k++){
                String slot = "__ls_ub_u_" + unitPrefix + index + "_" + k;
                if(!unitLine(table1Start + k * 2, "ubind", slot)
                    || !unitJump(table1Start + k * 2 + 1, check, "always", "x", "false")){
                    return null;
                }
            }
            int refill = check + 5;
            int step = program.statements.get(refill).target;
            if(step <= refill + 20 || step + 2 > limit) return null;
            int after = step + 2;
            if(!unitLine(step, "op", "add", idx, idx, "1")
                || !unitJump(step + 1, disp, "lessThan", idx, Integer.toString(count))){
                return null;
            }
            int scan = refill + 3, keep = scan + 7;
            int scanFail = program.statements.get(scan + 1).target;
            if(scanFail <= keep + 5 || scanFail + 3 > step) return null;
            int[] next = new int[1];
            String mode = matchCandidateMode(keep + 4, limit, flag, ctrl, scan, next);
            if(mode == null) return null;
            int claimAt = next[0];
            int writeHead = claimAt + 11;
            int table2Start = writeHead + 2;
            int deliver = scanFail + 2;
            if(table2Start + count * 2 != scanFail || deliver + 1 > step) return null;
            String type = program.statements.get(scan + 2).token(1);
            String variable = program.statements.get(deliver).token(1);
            if(!unitOperand(variable)) return null;

            boolean ok = unitJump(check, refill, "equal", "@unit", "null")
                && unitLine(check + 1, "sensor", dead, "@unit", "@dead")
                && unitJump(check + 2, refill, "notEqual", dead, "0")
                && unitLine(check + 3, "sensor", flag, "@unit", "@flag")
                && unitJump(check + 4, deliver, "strictEqual", flag, "__ls_ub_uid")
                && unitJump(refill, step, "greaterThan", cd, "@time")
                && unitLine(refill + 1, "set", steps, "0")
                && unitLine(refill + 2, "set", anchor, "null")
                && unitLine(scan, "op", "add", steps, steps, "1")
                && unitJump(scan + 1, scanFail, "greaterThan", steps, "8192")
                && unitLine(scan + 2, "ubind", type)
                && unitJump(scan + 3, scanFail, "equal", "@unit", "null")
                && unitJump(scan + 4, scanFail, "equal", "@unit", anchor)
                && unitJump(scan + 5, keep, "notEqual", anchor, "null")
                && unitLine(scan + 6, "set", anchor, "@unit")
                && unitLine(keep, "sensor", dead, "@unit", "@dead")
                && unitJump(keep + 1, scan, "notEqual", dead, "0")
                && unitLine(keep + 2, "sensor", flag, "@unit", "@flag")
                && unitJump(keep + 3, scan, "strictEqual", flag, "__ls_ub_uid")
                && unitClaim(claimAt, index, scan)
                && unitLine(claimAt + 10, "set", cd, "0")
                && unitLine(writeHead, "op", "mul", off, idx, "2")
                && unitLine(writeHead + 1, "op", "add", "@counter", "@counter", off)
                && unitLine(scanFail, "op", "add", cd, "@time", "500")
                && unitJump(scanFail + 1, step, "always", "x", "false")
                && unitLine(deliver, "set", variable, "@unit");
            if(!ok) return null;
            for(int k = 0; k < count; k++){
                String slot = "__ls_ub_u_" + unitPrefix + index + "_" + k;
                if(!unitLine(table2Start + k * 2, "set", slot, "@unit")
                    || !unitJump(table2Start + k * 2 + 1, deliver, "always", "x", "false")){
                    return null;
                }
            }

            Frame frame = new Frame();
            frame.kind = Frame.Kind.UNIT_FOR;
            frame.start = at;
            frame.bodyStart = deliver + 1;
            frame.bodyEnd = step;
            frame.exit = after;
            frame.resume = after;
            frame.continueTarget = step;
            frame.unitCount = Integer.toString(count);
            frame.unitType = type;
            frame.unitVariable = variable;
            frame.unitMode = mode;
            return frame;
        }

        private boolean unitClaim(int at, String index, int reject){
            String hold = unitTemp("h", index), flag = unitTemp("f", index), tVar = unitTemp("t", index);
            return unitLine(at, "set", hold, "@unit")
                && unitLine(at + 1, "ucontrol", "flag", "__ls_ub_uid", "0", "0", "0", "0")
                && unitLine(at + 2, "set", tVar, "@time")
                && unitJump(at + 3, at + 3, "equal", "@time", tVar)
                && unitLine(at + 4, "set", tVar, "@time")
                && unitJump(at + 5, at + 5, "equal", "@time", tVar)
                && unitLine(at + 6, "ubind", hold)
                && unitJump(at + 7, reject, "equal", "@unit", "null")
                && unitLine(at + 8, "sensor", flag, "@unit", "@flag")
                && unitJump(at + 9, reject, "notEqual", flag, "__ls_ub_uid");
        }

        /** The index encoded in a compiler-private unit temporary
         *  ({@code __ls_ub_<kind>_<prefix><index>}), or null when the token is not one. */
        private String unitTempIndex(int at, int token, String kind){
            if(at < 0 || at >= program.statements.size()) return null;
            String name = unitTemp(kind, "");
            String value = program.statements.get(at).token(token);
            if(!value.startsWith(name)) return null;
            String index = value.substring(name.length());
            if(index.isEmpty()) return null;
            for(int i = 0; i < index.length(); i++){
                if(!Character.isDigit(index.charAt(i))) return null;
            }
            return index;
        }

        /** The full private name of one of a unit card's temporaries. */
        private String unitTemp(String kind, String index){
            return "__ls_ub_" + kind + "_" + unitPrefix + index;
        }

        /**
         * Whether the card being recovered keeps the statement index its lowering numbered the
         * temporaries with. The compiler numbers them by the card's position in the list being
         * lowered (a main statement, or a hoisted function's body statement) and regenerates the
         * names from the recovered source, so the card has to land at that same position.
         */
        private boolean unitIndexMatches(String index){
            if(index == null) return false;
            int expected = items.size() - scopeBase - (scopeFunction ? 1 : 0);
            return index.equals(Integer.toString(expected));
        }

        /** Whether a card operand can be what the author wrote: compiler-private names cannot. */
        private static boolean unitOperand(String token){
            return !token.isEmpty() && !token.startsWith("__ls_");
        }

        /** Whether the statement at {@code at} is exactly these tokens ({@code null} matches any). */
        private boolean unitLine(int at, String... tokens){
            if(at < 0 || at >= program.statements.size()) return false;
            Statement statement = program.statements.get(at);
            if(statement.tokens.length != tokens.length) return false;
            for(int i = 0; i < tokens.length; i++){
                if(tokens[i] != null && !tokens[i].equals(statement.token(i))) return false;
            }
            return true;
        }

        /** Whether the statement at {@code at} is a jump to {@code target} with these operands. */
        private boolean unitJump(int at, int target, String operation, String value, String compare){
            if(at < 0 || at >= program.statements.size()) return false;
            Statement statement = program.statements.get(at);
            return statement.isJump() && statement.tokens.length == 5 && statement.target == target
                && statement.token(2).equals(operation) && statement.token(3).equals(value)
                && statement.token(4).equals(compare);
        }

        /** A recovered plain unit card: its entire lowering is this one source statement. */
        private Frame unitCardFrame(int start, int end, String card){
            Frame frame = new Frame();
            frame.kind = Frame.Kind.UNIT;
            frame.start = start;
            frame.exit = end;
            frame.resume = end;
            frame.unitCard = card;
            return frame;
        }

        /** Single structure-trial pipeline shared by the main range and function bodies, so
         *  identical instruction shapes recover identically everywhere. The @counter jump
         *  table is tried before the comparison-chain switch (its {@code op add @counter}
         *  dispatch distinguishes the shapes unambiguously); {@code while} is tried before
         *  {@code for} because a loop without a leading 'set' initialization compiles to the
         *  exact same instruction stream as its whilebegin form; trying for first would
         *  rewrite every while into a degenerate forbegin. An explicit initializer cannot be
         *  claimed by while at all (readCondition rejects 'set' heads), so real for-loops
         *  still recover as for either way. Short-circuit guards contribute if/while/for
         *  candidates for every boolean tree their pairs can express. Any wrong guess is
         *  caught by recompilation verification. */
        private Frame tryFrames(int at, int limit){
            List<Frame> candidates = new ArrayList<>();
            // Unit-control cards are the compiler's own lowering of a card, recognized by its
            // private names; a match is a proof and outranks every inferred shape.
            Frame frame = tryUnitCard(at, limit);
            if(frame != null) candidates.add(frame);
            // A guard-less table carries its rows straight after the dispatch; the guarded
            // lowering puts two bounds guards there instead, so the two never match the same
            // position and the order between them only decides which is tried first.
            frame = tryStrideSwitch(at, limit);
            if(frame != null) candidates.add(frame);
            frame = tryBareSwitchTable(at, limit);
            if(frame != null) candidates.add(frame);
            candidates.addAll(trySwitchTable(at, limit));
            candidates.addAll(trySwitch(at, limit));
            candidates.addAll(tryShortCircuitFrames(at, limit));
            frame = tryWhile(at, limit);
            if(frame != null) candidates.add(frame);
            frame = tryFor(at, limit);
            if(frame != null) candidates.add(frame);
            frame = tryIf(at, limit);
            if(frame != null) candidates.add(frame);
            if(candidates.isEmpty()) return null;
            candidates.sort((left, right) -> {
                int score = Double.compare(left.recoveryLoss(), right.recoveryLoss());
                if(score != 0) return score;
                // Equal-loss candidates resolve by structural specificity: a loop or switch
                // frame explains a back edge / dispatch that an if frame would leave behind
                // as raw jumps inside its body.
                int kind = Integer.compare(kindRank(left.kind), kindRank(right.kind));
                return kind != 0 ? kind : Integer.compare(left.start, right.start);
            });
            int index = 0;
            if(veto != null && veto.cursor() == at) index = Math.min(veto.rank(), candidates.size() - 1);
            if(decisions != null && candidates.size() > 1) decisions.add(at);
            return candidates.get(index);
        }

        /** Specificity tiebreak for equally-lossy candidates. */
        private static int kindRank(Frame.Kind kind){
            return switch(kind){
                case FOR, UNIT, UNIT_FOR -> 0;
                case WHILE -> 1;
                case SWITCH -> 2;
                case IF -> 3;
            };
        }

        /**
         * Recovers the @counter jump-table lowering of a switch: [optional op sub] + an
         * equal-tolerance snap + two bounds guards + {@code op add @counter @counter idx} +
         * span unconditional slot rows. Guards and hole slots share the default target; case
         * slots point at body starts and group back into ascending case labels. Slot targets
         * retargeted by jump threading (a hole that hops straight to wherever the default chain
         * ended) are classified by chasing unconditional chains, so both lowering eras recover.
         * A table saved before the snap (guards immediately after the optional sub) still
         * matches; recompilation uses the current snap, and the verify gate decides.
         * Anything unmatched falls through to the comparison-chain or flat vanilla paths.
         */
        private int matchEqualSnap(int cursor, int limit){
            if(cursor + 7 >= limit) return -1;
            Statement floor = program.statements.get(cursor);
            if(!floor.kind().equals("op") || !"floor".equals(floor.token(1))) return -1;
            String fl = floor.token(2);
            if(!fl.startsWith("__ls_sw_fl_") || !"0".equals(floor.token(4))) return -1;
            String src = floor.token(3);
            if(src.isEmpty()) return -1;
            Statement subDf = program.statements.get(cursor + 1);
            if(!subDf.kind().equals("op") || !"sub".equals(subDf.token(1))) return -1;
            String df = subDf.token(2);
            if(!df.startsWith("__ls_sw_df_") || !src.equals(subDf.token(3)) || !fl.equals(subDf.token(4))) return -1;
            Statement nearFloor = program.statements.get(cursor + 2);
            if(!nearFloor.isConditional() || !"lessThan".equals(nearFloor.token(2))
                || !df.equals(nearFloor.token(3)) || !isEqualTolerance(nearFloor.token(4))
                || nearFloor.target != cursor + 7) return -1;
            Statement subDc = program.statements.get(cursor + 3);
            if(!subDc.kind().equals("op") || !"sub".equals(subDc.token(1))) return -1;
            String dc = subDc.token(2);
            if(!dc.startsWith("__ls_sw_dc_") || !"1".equals(subDc.token(3)) || !df.equals(subDc.token(4))) return -1;
            Statement nearCeil = program.statements.get(cursor + 4);
            if(!nearCeil.isConditional() || !"lessThan".equals(nearCeil.token(2))
                || !dc.equals(nearCeil.token(3)) || !isEqualTolerance(nearCeil.token(4))
                || nearCeil.target != cursor + 6) return -1;
            if(!program.statements.get(cursor + 5).isAlways()) return -1;
            Statement bump = program.statements.get(cursor + 6);
            if(!bump.kind().equals("op") || !"add".equals(bump.token(1))
                || !fl.equals(bump.token(2)) || !fl.equals(bump.token(3)) || !"1".equals(bump.token(4))) return -1;
            return cursor + 7;
        }

        private static boolean isEqualTolerance(String token){
            try{
                return Double.parseDouble(token) == 0.000001d;
            }catch(NumberFormatException e){
                return false;
            }
        }

        /**
         * Recovers a packed stride {@code @counter} switch. Each full slot is one case of
         * {@code stride} instructions; a short final slot is the last case. Jumps to the
         * instruction after the table become {@code break}.
         */
        private Frame tryStrideSwitch(int at, int limit){
            StrideHit hit = recognizeStride(program.statements, at, limit);
            if(hit == null) return null;
            int full = 0;
            int cursor = hit.tableStart;
            while(cursor + hit.stride <= hit.exit){
                full++;
                cursor += hit.stride;
            }
            int caseCount = full + (cursor < hit.exit ? 1 : 0);
            if(caseCount < 2 || caseCount > SugarFunctions.MAX_TABLE_SPAN) return null;

            Frame frame = new Frame();
            frame.kind = Frame.Kind.SWITCH;
            frame.strideTable = true;
            frame.strideLen = hit.stride;
            frame.strideTemp = hit.temp;
            frame.strideRelative = hit.relative;
            frame.switchValue = hit.index;
            frame.start = at;
            frame.exit = hit.exit;
            frame.resume = hit.exit;
            frame.breakTarget = hit.exit;
            frame.caseTargets = new ArrayList<>();
            frame.caseValues = new ArrayList<>();
            int slot = hit.tableStart;
            for(int i = 0; i < caseCount; i++){
                frame.caseTargets.add(slot);
                frame.caseValues.add(Long.toString(hit.firstCase + i));
                if(i + 1 >= caseCount) break;
                slot += hit.stride;
                if(slot >= hit.exit) return null;
            }
            return frame;
        }

        /**
         * Recovers the @counter jump-table lowering of a switch. See {@link #matchEqualSnap}.
         */
        private List<Frame> trySwitchTable(int at, int limit){
            if(at >= limit) return List.of();
            double min = 0;
            int cursor = at;
            String switchValue;
            Statement first = program.statements.get(at);
            boolean hasSub = first.kind().equals("op") && first.tokens.length >= 5
                && "sub".equals(first.token(1)) && first.token(2).startsWith("__ls_sw_");
            if(hasSub){
                Double parsed = integerLiteral(first.token(4));
                if(parsed == null || parsed != Math.rint(parsed) || Math.abs(parsed) > 9007199254740992d
                    || first.token(3).isEmpty()) return List.of();
                min = parsed;
                switchValue = first.token(3);
                cursor++;
            }else{
                switchValue = null;
            }

            int floorAt = cursor;
            int boundsAt = matchEqualSnap(cursor, limit);
            boolean snapped = boundsAt >= 0;
            if(snapped){
                Statement floor = program.statements.get(floorAt);
                if(hasSub){
                    if(!floor.token(3).equals(first.token(2))) return List.of();
                }else if(floor.token(3).isEmpty()){
                    return List.of();
                }else{
                    switchValue = floor.token(3);
                }
                cursor = boundsAt;
            }

            // lower bound: jump D lessThan <idx> 0
            if(cursor + 2 >= limit) return List.of();
            Statement guardLow = program.statements.get(cursor);
            if(guardLow.target < 0
                || !(guardLow.isConditional() && "lessThan".equals(guardLow.token(2)) && "0".equals(guardLow.token(4)))) return List.of();
            String idx = guardLow.token(3);
            if(idx.isEmpty()) return List.of();
            if(snapped){
                if(!idx.equals(program.statements.get(floorAt).token(2))) return List.of();
            }else if(hasSub){
                if(!idx.equals(first.token(2))) return List.of();
            }else{
                // The snap's own bounds use __ls_sw_fl_; that is not a second table.
                if(idx.startsWith("__ls_sw_fl_")) return List.of();
                switchValue = idx;
            }

            // upper bound: jump D greaterThan <idx> <span-1>
            Statement guardHigh = program.statements.get(cursor + 1);
            if(!(guardHigh.isConditional() && "greaterThan".equals(guardHigh.token(2))
                && guardHigh.token(3).equals(idx) && guardHigh.target == guardLow.target)) return List.of();
            Double spanMinusOne = integerLiteral(guardHigh.token(4));
            if(spanMinusOne == null || spanMinusOne < 0 || spanMinusOne > SugarFunctions.MAX_TABLE_SPAN - 1) return List.of();
            int span = (int)(double)spanMinusOne + 1;

            // dispatch: op add @counter @counter <idx>
            Statement dispatch = program.statements.get(cursor + 2);
            if(!(dispatch.kind().equals("op") && dispatch.tokens.length >= 5
                && "add".equals(dispatch.token(1)) && "@counter".equals(dispatch.token(2))
                && "@counter".equals(dispatch.token(3)) && dispatch.token(4).equals(idx))) return List.of();

            int rowsStart = cursor + 3;
            int lastRow = rowsStart + span - 1;
            if(lastRow >= limit) return List.of();
            int[] rowTargets = new int[span];
            for(int k = 0; k < span; k++){
                Statement row = program.statements.get(rowsStart + k);
                if(!row.isAlways() || row.target < 0) return List.of();
                rowTargets[k] = row.target;
            }

            int exit = switchEndBeyond(guardLow.target, lastRow + 1, limit);
            int defaultStart = exit == guardLow.target ? -1 : guardLow.target;
            if(exit <= lastRow || exit > limit) return List.of();
            int terminalExit = followAlwaysChain(exit);
            int guardTerminal = followAlwaysChain(guardLow.target);

            // Group slot values by their body target. The guards' own destination and its
            // terminal always-jump target are both default holes, which covers output from
            // before and after the compiler's jump-threading pass.
            TreeMap<Integer, TreeSet<Long>> interior = new TreeMap<>();
            for(int k = 0; k < span; k++){
                long value = (long)min + k;
                int target = rowTargets[k];
                if(target == guardLow.target || target == guardTerminal) continue;
                if(target < lastRow + 1 || target >= exit) return List.of();
                interior.computeIfAbsent(target, key -> new TreeSet<>()).add(value);
            }
            if(interior.isEmpty()) return List.of();

            Frame frame = new Frame();
            frame.kind = Frame.Kind.SWITCH;
            frame.start = at; frame.exit = exit; frame.resume = exit;
            frame.breakTarget = terminalExit != exit ? terminalExit : exit;
            frame.switchValue = switchValue;
            frame.defaultStart = defaultStart;
            frame.caseTargets = new ArrayList<>();
            frame.caseValues = new ArrayList<>();
            for(Map.Entry<Integer, TreeSet<Long>> entry : interior.entrySet()){
                for(long value : entry.getValue()){
                    frame.caseTargets.add(entry.getKey());
                    frame.caseValues.add(Long.toString(value));
                }
            }

            // Repeated case values which targeted the same first label are invisible after
            // label folding. Reinsert only zero-length labels (same target, before its body)
            // until a recompilation still selects the table; they add no executable lines.
            int tableCost = snapped
                ? SugarFunctions.guardedJumpTableCost(hasSub, span)
                : (min != 0 ? 1 : 0) + 3 + span;
            int requiredCases = tableCost - 1;
            int additions = Math.max(0, requiredCases - frame.caseValues.size());
            if(additions > 0){
                int target = frame.caseTargets.get(0);
                String value = frame.caseValues.get(0);
                for(int i = 0; i < additions; i++){
                    frame.caseTargets.add(0, target);
                    frame.caseValues.add(0, value);
                }
            }
            List<Frame> frames = new ArrayList<>();
            frames.add(frame);
            if(defaultStart >= 0) frames.add(withoutDefault(frame));
            return frames;
        }

        /** Follows an unconditional-jump chain from a folded label position to its end. */
        private int followAlwaysChain(int at){
            Set<Integer> seen = new HashSet<>();
            int current = at;
            while(current >= 0 && current < program.statements.size() && seen.add(current)){
                Statement s = program.statements.get(current);
                if(!s.isAlways() || s.target < 0) break;
                current = s.target;
            }
            return current;
        }

        /**
         * The end of a switch whose guards (or whose chain lowering's trailing jump) land on
         * {@code guardTarget}.
         *
         * <p>Without a {@code default} case that destination <em>is</em> the end. With one, the
         * compiler points the guards and every hole row at the default case's body, which sits
         * inside the switch; the switch's real end is then the destination the case bodies'
         * {@code break} jumps use — the only unconditional-jump target beyond that body.</p>
         */
        private int switchEndBeyond(int guardTarget, int from, int limit){
            for(int i = Math.max(from, 0); i < limit; i++){
                Statement s = program.statements.get(i);
                if(s.isAlways() && s.target > guardTarget && s.target <= limit) return s.target;
            }
            return guardTarget;
        }

        /**
         * The same switch read <em>without</em> a {@code default} case: the guards' destination is
         * then the switch's own end, and the destination the breaks use is an escape target past
         * it. Offered next to the default-bearing reading because a body that jumps beyond the
         * switch is indistinguishable from a default case at this level — the recompilation gate
         * decides, which is the same split the rest of the recovery makes.
         */
        private Frame withoutDefault(Frame frame){
            Frame plain = new Frame();
            plain.kind = frame.kind;
            plain.start = frame.start;
            plain.exit = frame.defaultStart;
            plain.resume = frame.defaultStart;
            plain.breakTarget = frame.exit;
            plain.switchValue = frame.switchValue;
            plain.caseTargets = frame.caseTargets;
            plain.caseValues = frame.caseValues;
            return plain;
        }

        /**
         * Recovers a hand-written (or third-party-tool) {@code @counter} jump table as a
         * <em>raw</em> switch: {@code op add @counter @counter <value>} immediately followed by
         * one unconditional row per slot, no bounds guards. That is the shape a bare table
         * compiles to, and it is the only one that reproduces such a program exactly — this
         * compiler's guarded table adds two instructions and clamps out-of-range values, so
         * recovering the guarded lowering instead would silently rewrite the program.
         *
         * <p>Slot {@code k} addresses row {@code k} directly (the dispatch adds the value to
         * {@code @counter}), so the slot's case value is its row index and the span starts at 0.
         * A row's destination is read through unconditional-jump chains — the author's own
         * threading — so a row that hops onto another row and a row naming the final instruction
         * read alike. Rows that leave the body region are holes: they must all share one
         * destination, which becomes the switch's {@code default} case, placed on an existing
         * instruction inside the region whose own chain ends on that same destination (its jump
         * is what the regenerated hole rows will resolve to). Anything that does not fit — a row
         * pointing into the table, several distinct hole destinations, no default body, no body
         * at all — returns null and leaves the flat vanilla view.</p>
         */
        private Frame tryBareSwitchTable(int at, int limit){
            if(at >= limit) return null;
            Statement dispatch = program.statements.get(at);
            if(!(dispatch.kind().equals("op") && dispatch.tokens.length >= 5
                && "add".equals(dispatch.token(1)) && "@counter".equals(dispatch.token(2))
                && "@counter".equals(dispatch.token(3)))) return null;
            String idxVar = dispatch.token(4);
            // Compiler normalization temps belong to the guarded lowering (op sub + guards).
            if(idxVar.isEmpty() || idxVar.startsWith("__ls_")) return null;

            int rowsStart = at + 1;
            int rows = 0;
            while(rowsStart + rows < limit){
                Statement row = program.statements.get(rowsStart + rows);
                if(!row.isAlways() || row.target < 0) break;
                rows++;
            }
            // One row is not a table, and the compiler cannot re-emit a span past its cap.
            if(rows < 2 || rows > SugarFunctions.MAX_TABLE_SPAN) return null;
            int rowsEnd = rowsStart + rows;

            int holes = -1;
            TreeMap<Integer, List<Long>> bodies = new TreeMap<>();
            for(int slot = 0; slot < rows; slot++){
                int target = program.statements.get(rowsStart + slot).target;
                int end = followAlwaysChain(target);
                if(end >= rowsEnd && end < limit){
                    bodies.computeIfAbsent(end, key -> new ArrayList<>()).add((long)slot);
                    continue;
                }
                if(end < 0) return null;
                if(holes >= 0 && holes != end) return null; // one default can name one destination
                holes = end;
            }
            if(bodies.isEmpty()) return null;

            int defaultStart = -1;
            if(holes >= 0){
                // The default's body has to be an instruction that already exists, otherwise the
                // regenerated hole rows would land on a jump this program never had.
                for(int i = rowsEnd; i < limit; i++){
                    if(followAlwaysChain(i) == holes){
                        defaultStart = i;
                        break;
                    }
                }
                if(defaultStart < 0) return null;
            }

            List<Integer> starts = new ArrayList<>(bodies.keySet());
            int exit = rawBodyEnd(starts.get(starts.size() - 1), limit);
            if(exit <= starts.get(starts.size() - 1)) return null;

            // The table's span is rebuilt from the case values (min..max), so a hole on either
            // end would shorten it: a slot past the highest case never gets a row, and a leading
            // hole would move the whole table behind an `op sub` normalization. Both ends are
            // pinned with an extra case label on the default body, which compiles to exactly the
            // row the hole had (the label and the default share one position).
            long minCase = Long.MAX_VALUE, maxCase = Long.MIN_VALUE;
            for(List<Long> values : bodies.values()){
                if(values.isEmpty()) continue;
                minCase = Math.min(minCase, values.get(0));
                maxCase = Math.max(maxCase, values.get(values.size() - 1));
            }
            List<Long> anchors = new ArrayList<>();
            if(minCase != 0 || maxCase != rows - 1){
                if(defaultStart < 0) return null; // no body for the default: nothing to pin it to
                if(minCase != 0) anchors.add(0L);
                if(maxCase != rows - 1) anchors.add((long)(rows - 1));
            }

            Frame frame = new Frame();
            frame.kind = Frame.Kind.SWITCH;
            frame.start = at; frame.exit = exit; frame.resume = exit;
            frame.breakTarget = exit;
            frame.switchValue = idxVar;
            frame.rawTable = true;
            frame.rowsEnd = rowsEnd;
            frame.defaultStart = defaultStart;
            frame.caseTargets = new ArrayList<>(starts);
            frame.caseValues = new ArrayList<>();
            frame.caseSlotValues = new ArrayList<>();
            for(int start : starts){
                List<Long> values = bodies.get(start);
                frame.caseSlotValues.add(values);
                for(long value : values) frame.caseValues.add(Long.toString(value));
            }
            frame.defaultCaseValues = anchors;
            return frame;
        }

        /** End of the basic block starting at {@code start}: just past its first unconditional
         *  jump, or the region limit when the block never jumps away. Bounds the last case body
         *  of a raw table (and with it the switch's exit). */
        private int rawBodyEnd(int start, int limit){
            for(int i = start; i < limit; i++){
                Statement s = program.statements.get(i);
                if(s.isAlways() && s.target >= 0) return i + 1;
            }
            return limit;
        }

        private FunctionInfo functionAt(int index){
            for(FunctionInfo function : functions){
                if(index == function.entry) return function;
            }
            return null;
        }

        private void addFlat(int index, Context context){
            if(index < 0 || index >= program.statements.size()) return;
            Statement s = program.statements.get(index);
            if(s.isJump() && s.tokens.length >= 5 && s.target >= 0){
                if(s.isAlways() && context != null){
                    if(s.target == context.nearestBreak()){
                        items.add(new BreakItem(index)); structured++; return;
                    }
                    if(s.target == context.nearestContinue()){
                        items.add(new ContinueItem(index)); structured++; return;
                    }
                }
                if(!s.isAlways() && s.isConditional() && context != null){
                    if(s.target == context.nearestBreak()){
                        IfItem header = new IfItem(index, index, new Condition(s.token(3), s.token(2), s.token(4)));
                        BlockEndItem end = new BlockEndItem(index + 1);
                        header.end = end;
                        items.add(header);
                        items.add(new BreakItem(index));
                        items.add(end);
                        structured += 2;
                        return;
                    }
                    if(s.target == context.nearestContinue()){
                        IfItem header = new IfItem(index, index, new Condition(s.token(3), s.token(2), s.token(4)));
                        BlockEndItem end = new BlockEndItem(index + 1);
                        header.end = end;
                        items.add(header);
                        items.add(new ContinueItem(index));
                        items.add(end);
                        structured += 2;
                        return;
                    }
                }
                items.add(new JumpItem(index, s.target, s.isAlways() ? "always" : s.token(2), s.token(3), s.token(4)));
                passthrough++;
            }else if(s.kind().equals("end")){
                items.add(new EndItem(index)); passthrough++;
            }else{
                items.add(new RawItem(index, s.tokens)); passthrough++;
            }
        }

        private void emitFrame(Frame frame, Context parent){
            switch(frame.kind){
                case FOR -> {
                    ForItem header = new ForItem(frame.start, frame.start, frame.variable, frame.initial, frame.step, frame.condition);
                    items.add(header);
                    parseRange(frame.bodyStart, frame.bodyEnd, new Context(frame.exit, frame.continueTarget, parent));
                    BlockEndItem end = new BlockEndItem(frame.exit);
                    items.add(end);
                    header.end = end;
                    structured++;
                }
                case WHILE -> {
                    WhileItem header = new WhileItem(frame.start, frame.start, frame.condition);
                    items.add(header);
                    parseRange(frame.bodyStart, frame.bodyEnd, new Context(frame.exit, frame.continueTarget, parent));
                    BlockEndItem end = new BlockEndItem(frame.exit);
                    items.add(end);
                    header.end = end;
                    structured++;
                }
                case SWITCH -> {
                    if(frame.rawTable){
                        emitRawSwitch(frame, parent);
                        structured++;
                        break;
                    }
                    SwitchItem header = new SwitchItem(frame.start, frame.switchValue, false,
                        frame.strideLen, frame.strideTemp, frame.strideRelative);
                    items.add(header);
                    Context context = new Context(frame.breakTarget >= 0 ? frame.breakTarget : frame.exit, -1, parent);
                    for(int i = 0; i < frame.caseTargets.size(); i++){
                        int start = frame.caseTargets.get(i);
                        int end = i + 1 < frame.caseTargets.size() ? frame.caseTargets.get(i + 1) : frame.exit;
                        items.add(new CaseItem(start, frame.caseValues.get(i)));
                        // A declared default case has its own label inside the body region.
                        if(frame.defaultStart > start && frame.defaultStart < end){
                            parseRange(start, frame.defaultStart, context);
                            emitDefault(frame);
                            parseRange(frame.defaultStart, end, context);
                        }else{
                            parseRange(start, end, context);
                        }
                        structured++;
                    }
                    BlockEndItem end = new BlockEndItem(frame.exit);
                    items.add(end);
                    header.end = end;
                    structured++;
                }
                case IF -> {
                    IfFrame chain = frame.ifFrame;
                    ConditionParse first = chain.branches.get(0);
                    IfItem header = new IfItem(first.start, first.jump, first.condition);
                    items.add(header);
                    int firstBody = first.condition.shortCircuit ? first.body : first.jump + 1;
                    parseRange(firstBody, chain.bodyEnds.get(0), parent);
                    for(int i = 1; i < chain.branches.size(); i++){
                        ConditionParse branch = chain.branches.get(i);
                        items.add(new ElseIfItem(branch.start, branch.jump, branch.condition));
                        structured++;
                        int bodyStart = branch.condition.shortCircuit ? branch.body : branch.jump + 1;
                        parseRange(bodyStart, chain.bodyEnds.get(i), parent);
                    }
                    if(chain.hasElse){
                        items.add(new ElseItem(chain.elseMarker));
                        structured++;
                        parseRange(chain.elseStart, chain.elseEnd, parent);
                    }
                    BlockEndItem end = new BlockEndItem(chain.exit);
                    items.add(end);
                    header.end = end;
                    structured++;
                }
                case UNIT -> {
                    items.add(new UnitCardItem(frame.start, frame.exit - 1, frame.unitCard));
                    structured++;
                    unitFrames++;
                }
                case UNIT_FOR -> {
                    // The card reproduces its whole scan prologue up to the delivered unit, so the
                    // item covers it and the frame parses only the author's body. Break and
                    // continue inside the body keep the card's own exit and step targets.
                    UnitForItem header = new UnitForItem(frame.start, frame.bodyStart - 1,
                        frame.unitCount, frame.unitType, frame.unitVariable, frame.unitMode);
                    items.add(header);
                    parseRange(frame.bodyStart, frame.bodyEnd, new Context(frame.exit, frame.continueTarget, parent));
                    BlockEndItem end = new BlockEndItem(frame.exit);
                    items.add(end);
                    header.end = end;
                    structured++;
                    unitFrames++;
                }
            }
        }

        /** Maximum number of [conditional, fallback] atom pairs accepted in one lowered guard.
         *  Bounds the tree search; realistic conditions stay far below it. */
        private static final int MAX_GUARD_PAIRS = 8;

        /**
         * Emits a recovered raw jump table: the switch card's own lowering is the dispatch and
         * every slot row, so only the region behind the rows is written out — plain statements
         * first, then each case's slot labels and body, all in instruction order. The
         * {@code default} card, when the table has holes, is placed on the existing instruction
         * its slots jump to, so the rows the compiler regenerates land there.
         */
        private void emitRawSwitch(Frame frame, Context parent){
            SwitchItem header = new SwitchItem(frame.start, frame.switchValue, true);
            items.add(header);
            Context context = new Context(frame.breakTarget >= 0 ? frame.breakTarget : frame.exit, -1, parent);
            int cursor = frame.rowsEnd;
            boolean defaultEmitted = false;
            for(int i = 0; i < frame.caseTargets.size(); i++){
                int start = frame.caseTargets.get(i);
                if(!defaultEmitted && frame.defaultStart >= 0 && frame.defaultStart < start
                    && frame.defaultStart >= cursor){
                    parseRange(cursor, frame.defaultStart, context);
                    cursor = frame.defaultStart;
                    emitDefault(frame);
                    defaultEmitted = true;
                }
                if(start > cursor) parseRange(cursor, start, context);
                for(long value : frame.caseSlotValues.get(i)){
                    items.add(new CaseItem(start, Long.toString(value)));
                }
                structured++;
                cursor = start;
            }
            if(!defaultEmitted && frame.defaultStart >= cursor){
                parseRange(cursor, frame.defaultStart, context);
                cursor = frame.defaultStart;
                emitDefault(frame);
                defaultEmitted = true;
            }
            if(frame.exit > cursor) parseRange(cursor, frame.exit, context);
            BlockEndItem end = new BlockEndItem(frame.exit);
            items.add(end);
            header.end = end;
        }

        /** The default case's label, written where its body starts — the regenerated hole rows
         *  point here, so the position is what makes them resolve to the original instruction.
         *  The span-anchor case labels share the position: for a slot they compile to exactly
         *  the row that slot had. */
        private void emitDefault(Frame frame){
            for(long value : frame.defaultCaseValues){
                items.add(new CaseItem(frame.defaultStart, Long.toString(value)));
            }
            items.add(new DefaultItem(frame.defaultStart));
            structured++;
        }

        /**
         * Recovers every structure shape a lowered short-circuit guard can support.  The
         * ShortCircuitCompiler lowering is a concatenation of [conditional jump, fallback jump]
         * atom pairs whose internal continuation labels are pair starts, so a guard of k pairs
         * occupies exactly [guardAt, guardAt + 2k) with the true branch entering at its end.
         * The boolean tree is rebuilt from the pair destinations alone, then offered as if,
         * while and for candidates; recompilation verification stays the final authority.
         */
        private List<Frame> tryShortCircuitFrames(int at, int limit){
            List<Frame> frames = new ArrayList<>();
            int guardAt = at;
            String variable = null, initial = null;
            if(isInitialSet(at) && at + 1 < limit){
                // A for-loop initializer.  Only a loop frame may consume it (and starts here);
                // if the region turns out to be an if, the flat-set path re-enters at the guard.
                guardAt = at + 1;
                variable = program.statements.get(at).token(1);
                initial = program.statements.get(at).token(2);
            }
            int scanned = countGuardPairs(guardAt, limit);
            if(scanned <= 0) return frames;
            GuardSearch search = new GuardSearch(new HashMap<>(), new HashSet<>());
            for(int pairs = 1; pairs <= scanned; pairs++){
                int body = guardAt + 2 * pairs;
                if(body >= limit) break;
                // Root-destination candidates: every guard target beyond the body entry.  All
                // internal continuation labels are pair starts strictly inside the region, so
                // the enclosing false target is the only outer destination besides the body.
                Set<Integer> falseCandidates = new TreeSet<>();
                for(int p = 0; p < pairs; p++){
                    Statement cond = program.statements.get(guardAt + 2 * p);
                    Statement fallback = program.statements.get(guardAt + 2 * p + 1);
                    if(cond.target > body && cond.target <= limit) falseCandidates.add(cond.target);
                    if(fallback.target > body && fallback.target <= limit) falseCandidates.add(fallback.target);
                }
                for(int falseTarget : falseCandidates){
                    RecoveryPredicate.Predicate tree = parseGuardTree(guardAt, 0, pairs, body, falseTarget, search);
                    if(tree == null) continue;
                    if(variable == null){
                        frames.add(shortCircuitIfFrame(guardAt, pairs, falseTarget, tree, limit));
                        Frame loop = shortCircuitWhileFrame(guardAt, pairs, falseTarget, tree, limit);
                        if(loop != null) frames.add(loop);
                    }else{
                        Frame loop = shortCircuitForFrame(at, guardAt, pairs, falseTarget, tree, limit, variable, initial);
                        if(loop != null) frames.add(loop);
                    }
                }
            }
            return frames;
        }

        /** Counts the leading [conditional, fallback] pairs of a lowered guard region. */
        private int countGuardPairs(int guardAt, int limit){
            int pairs = 0;
            while(pairs < MAX_GUARD_PAIRS){
                int cond = guardAt + 2 * pairs;
                int fallback = cond + 1;
                if(fallback >= limit || fallback >= program.statements.size()) break;
                if(!program.statements.get(cond).isConditional()
                    || !program.statements.get(fallback).isAlways()) break;
                pairs++;
            }
            return pairs;
        }

        /** Memoization key: pair range plus the two control-flow destinations. */
        private record GuardKey(int first, int last, int trueTarget, int falseTarget){}

        /** Memoized search state.  {@code active} holds in-progress keys: a top-level Not can
         *  make the same pair range re-enter itself with swapped destinations, and that cycle
         *  must return "no tree" instead of recursing forever. */
        private record GuardSearch(Map<GuardKey, RecoveryPredicate.Predicate> memo,
                                   Set<GuardKey> active){}

        /**
         * Rebuilds the boolean tree lowered into pairs [first, last) with the given root
         * destinations, or null when no tree matches.  Mirrors the ShortCircuitCompiler
         * emission order: an And emits its left side with the true edge on an internal
         * continuation, an Or emits its left side with the false edge on one, and in both
         * cases the continuation is the pair start immediately after the left side.  A Not
         * node swaps destinations without emitting anything.
         */
        private RecoveryPredicate.Predicate parseGuardTree(int guardAt, int first, int last, int trueTarget,
                                                           int falseTarget, GuardSearch search){
            GuardKey key = new GuardKey(first, last, trueTarget, falseTarget);
            if(search.memo().containsKey(key)) return search.memo().get(key);
            if(!search.active().add(key)) return null;
            RecoveryPredicate.Predicate result = computeGuardTree(guardAt, first, last, trueTarget, falseTarget, search);
            search.active().remove(key);
            search.memo().put(key, result);
            return result;
        }

        private RecoveryPredicate.Predicate computeGuardTree(int guardAt, int first, int last, int trueTarget,
                                                             int falseTarget, GuardSearch search){
            Statement cond = program.statements.get(guardAt + 2 * first);
            Statement fallback = program.statements.get(guardAt + 2 * first + 1);
            RecoveryPredicate.Predicate atom = guardAtom(cond);
            if(last - first == 1){
                if(atom == null) return null;
                if(cond.target == trueTarget && fallback.target == falseTarget) return atom;
                if(trueTarget != falseTarget && cond.target == falseTarget && fallback.target == trueTarget){
                    return new RecoveryPredicate.Not(atom);
                }
                return null;
            }
            if(atom == null) return null;
            for(int split = first + 1; split < last; split++){
                int label = guardAt + 2 * split;
                RecoveryPredicate.Predicate left = parseGuardTree(guardAt, first, split, label, falseTarget, search);
                if(left != null){
                    RecoveryPredicate.Predicate right = parseGuardTree(guardAt, split, last, trueTarget, falseTarget, search);
                    if(right != null) return new RecoveryPredicate.And(left, right, RecoveryPredicate.EvaluationMode.SHORT_CIRCUIT);
                }
                left = parseGuardTree(guardAt, first, split, trueTarget, label, search);
                if(left != null){
                    RecoveryPredicate.Predicate right = parseGuardTree(guardAt, split, last, trueTarget, falseTarget, search);
                    if(right != null) return new RecoveryPredicate.Or(left, right, RecoveryPredicate.EvaluationMode.SHORT_CIRCUIT);
                }
            }
            if(trueTarget != falseTarget){
                RecoveryPredicate.Predicate inner = parseGuardTree(guardAt, first, last, falseTarget, trueTarget, search);
                if(inner != null) return new RecoveryPredicate.Not(inner);
            }
            return null;
        }

        /** The comparison atom lowered by one guard pair, or null when the operation is not a
         *  vanilla jump comparison. */
        private static RecoveryPredicate.Predicate guardAtom(Statement cond){
            if(!cond.isConditional()) return null;
            ShortCircuitCompiler.Comparison comparison = ShortCircuitCompiler.Comparison.tryParse(cond.token(2)).orElse(null);
            if(comparison == null) return null;
            return new RecoveryPredicate.Atom(comparison.operation(), cond.token(3), cond.token(4),
                RecoveryPredicate.EvaluationMode.SHORT_CIRCUIT);
        }

        /** Builds the if candidate for one parsed guard tree.  An always jump immediately
         *  before the false target is the elif/else boundary: the structured else lowering
         *  regenerates it, so the body ends there.  Otherwise the body falls through into the
         *  false target, which is then also the structural exit. */
        private Frame shortCircuitIfFrame(int guardAt, int pairs, int falseTarget,
                                          RecoveryPredicate.Predicate tree, int limit){
            int body = guardAt + 2 * pairs;
            String text = tree.print();
            Frame frame = new Frame();
            frame.kind = Frame.Kind.IF;
            frame.start = guardAt;
            IfFrame chain = new IfFrame();
            chain.branches.add(new ConditionParse(guardAt, body - 1, body, falseTarget, new Condition(text, true)));
            Statement boundary = program.statements.get(falseTarget - 1);
            if(boundary.isAlways() && boundary.target > falseTarget && boundary.target <= limit){
                chain.bodyEnds.add(falseTarget - 1);
                chain.exit = boundary.target;
                chain.hasElse = true;
                chain.elseMarker = falseTarget - 1;
                chain.elseStart = falseTarget;
                chain.elseEnd = chain.exit;
            }else{
                chain.bodyEnds.add(falseTarget);
                chain.exit = falseTarget;
            }
            frame.resume = chain.exit;
            frame.exit = chain.exit;
            frame.shortCircuitExpression = text;
            frame.shortCircuitBody = body;
            frame.shortCircuitFalse = falseTarget;
            frame.ifFrame = chain;
            return frame;
        }

        /** Builds the while candidate: the body ends at the back edge, which must re-enter the
         *  guard head; the structured blockend regenerates that jump.  Interior jumps into the
         *  guard head are legitimate {@code continue} statements (that is exactly how the
         *  continue lowering targets a whilebegin), so the loop context recovers them and the
         *  recompilation gate decides. */
        private Frame shortCircuitWhileFrame(int guardAt, int pairs, int falseTarget,
                                             RecoveryPredicate.Predicate tree, int limit){
            int body = guardAt + 2 * pairs;
            if(falseTarget > limit) return null;
            int back = falseTarget - 1;
            if(back < body) return null;
            Statement backJump = program.statements.get(back);
            if(!backJump.isAlways() || backJump.target != guardAt) return null;
            String text = tree.print();
            Frame frame = new Frame();
            frame.kind = Frame.Kind.WHILE;
            frame.start = guardAt;
            frame.bodyStart = body;
            frame.bodyEnd = back;
            frame.exit = falseTarget;
            frame.resume = falseTarget;
            frame.continueTarget = guardAt;
            frame.condition = new Condition(text, true);
            frame.shortCircuitExpression = text;
            frame.shortCircuitBody = body;
            frame.shortCircuitFalse = falseTarget;
            return frame;
        }

        /** Builds the for candidate over an initializer plus guard: the loop variable comes
         *  from the initializer (an expression condition cannot name it), and an increment in
         *  front of the back edge becomes the step. */
        private Frame shortCircuitForFrame(int at, int guardAt, int pairs, int falseTarget,
                                           RecoveryPredicate.Predicate tree, int limit,
                                           String variable, String initial){
            int body = guardAt + 2 * pairs;
            if(falseTarget > limit) return null;
            int back = falseTarget - 1;
            if(back < body) return null;
            Statement backJump = program.statements.get(back);
            if(!backJump.isAlways() || backJump.target != guardAt) return null;
            String step = "";
            int bodyEnd = back;
            if(back - 1 >= body){
                Statement increment = program.statements.get(back - 1);
                if(isIncrement(increment, variable)){
                    step = increment.token(4);
                    bodyEnd = back - 1;
                }
            }
            String text = tree.print();
            if(initial.isEmpty() && step.isEmpty()) return null;
            Frame frame = new Frame();
            frame.kind = Frame.Kind.FOR;
            frame.start = at;
            frame.bodyStart = body;
            frame.bodyEnd = bodyEnd;
            frame.exit = falseTarget;
            frame.resume = falseTarget;
            frame.continueTarget = step.isEmpty() ? back : bodyEnd;
            frame.variable = variable;
            frame.initial = initial;
            frame.step = step;
            frame.condition = new Condition(text, true);
            frame.shortCircuitExpression = text;
            frame.shortCircuitBody = body;
            frame.shortCircuitFalse = falseTarget;
            return frame;
        }

        private List<Frame> trySwitch(int at, int limit){
            if(at >= limit) return List.of();
            Statement first = program.statements.get(at);
            if(!first.isConditional() || !first.token(2).equals("equal")) return List.of();
            String value = first.token(3);
            List<Integer> targets = new ArrayList<>();
            List<String> values = new ArrayList<>();
            int cursor = at;
            while(cursor < limit){
                Statement dispatch = program.statements.get(cursor);
                if(!dispatch.isConditional() || !dispatch.token(2).equals("equal")
                    || !dispatch.token(3).equals(value)) break;
                targets.add(dispatch.target);
                values.add(dispatch.token(4));
                cursor++;
            }
            if(targets.isEmpty() || cursor >= limit) return List.of();
            Statement defaultJump = program.statements.get(cursor);
            if(!defaultJump.isAlways()) return List.of();
            // With a `default` case the trailing jump lands on that body (inside the switch) and
            // the real end is where its breaks go; without one the two are the same position.
            int exit = switchEndBeyond(defaultJump.target, cursor + 1, limit);
            if(exit <= cursor || exit > limit || targets.get(0) != cursor + 1) return List.of();
            // Case targets may repeat: adjacent zero-length labels (case 5 / case 6 sharing a
            // body) lower to consecutive chain entries with the same target, and recover as
            // empty-bodied case labels. Trailing empty cases collapse onto the exit position
            // itself, so only a strictly-later target is unstructured.
            for(int i = 0; i + 1 < targets.size(); i++) if(targets.get(i) > targets.get(i + 1)) return List.of();
            for(int target : targets) if(target <= cursor || target > exit) return List.of();
            Frame frame = new Frame();
            frame.kind = Frame.Kind.SWITCH;
            frame.start = at; frame.exit = exit; frame.resume = exit;
            frame.switchValue = value; frame.caseTargets = targets; frame.caseValues = values;
            frame.defaultStart = exit == defaultJump.target ? -1 : defaultJump.target;
            List<Frame> frames = new ArrayList<>();
            frames.add(frame);
            if(frame.defaultStart >= 0) frames.add(withoutDefault(frame));
            return frames;
        }

        private Frame tryFor(int at, int limit){
            if(at >= limit) return null;
            int init = -1;
            if(isInitialSet(at)){
                Frame bottom = tryBottomTestedFor(at, limit);
                if(bottom != null) return bottom;
            }
            ConditionParse condition = readCondition(at, limit);
            if(condition == null && isInitialSet(at)){
                init = at;
                condition = readCondition(at + 1, limit);
            }
            if(condition == null) return null;
            if(condition.condition.expression && init < 0) return null; // variable cannot be recovered safely
            int exit;
            int body;
            Condition resolvedCond = condition.condition;
            int exitJumpIndex = condition.jump + 1;
            if(exitJumpIndex < limit && program.statements.get(exitJumpIndex).isAlways()
                && condition.body == exitJumpIndex + 1){
                exit = program.statements.get(exitJumpIndex).target;
                body = condition.body;
            }else{
                ConditionParse negated = withIfPolarity(condition);
                resolvedCond = negated.condition;
                exit = condition.falseTarget;
                body = condition.jump + 1;
            }
            if(exit <= body || exit > limit) return null;
            int back = exit - 1;
            if(back < body) return null;
            Statement backJump = program.statements.get(back);
            boolean guardedBottom = !backJump.isAlways() && backJump.isConditional()
                && backJump.target == body && !resolvedCond.expression
                && resolvedCond.operation.equals(backJump.token(2))
                && resolvedCond.value.equals(backJump.token(3))
                && resolvedCond.compare.equals(backJump.token(4));
            if(!guardedBottom && (!backJump.isAlways() || backJump.target != condition.start)) return null;

            String variable;
            String initial;
            if(init >= 0){ variable = program.statements.get(init).token(1); initial = program.statements.get(init).token(2); }
            else{
                if(resolvedCond.expression) return null;
                variable = resolvedCond.value;
                initial = "";
            }
            String step = "";
            int bodyEnd = back;
            if(back - 1 >= body){
                Statement increment = program.statements.get(back - 1);
                if(isIncrement(increment, variable)){
                    step = increment.token(4);
                    bodyEnd = back - 1;
                }
            }
            if(initial.isEmpty() && step.isEmpty()) return null;
            Frame frame = new Frame();
            frame.kind = Frame.Kind.FOR;
            frame.start = init >= 0 ? init : condition.start;
            frame.bodyStart = body; frame.bodyEnd = bodyEnd;
            frame.exit = exit; frame.resume = exit; frame.continueTarget = step.isEmpty() ? back : bodyEnd;
            frame.variable = variable; frame.initial = initial; frame.step = step; frame.condition = resolvedCond;
            return frame;
        }

        private Frame tryBottomTestedFor(int at, int limit){
            int bodyStart = at + 1;
            if(bodyStart >= limit) return null;
            Statement initStmt = program.statements.get(at);
            String variable = initStmt.token(1);
            String initial = initStmt.token(2);
            for(int back = limit - 1; back > bodyStart; back--){
                Statement st = program.statements.get(back);
                if(!st.isConditional() || st.target != bodyStart) continue;
                if(!variable.equals(st.token(3))) continue;
                ConditionOp opKind = op(st.token(2));
                if(opKind == null || opKind == ConditionOp.always) continue;
                String step = "";
                int bodyEnd = back;
                if(back - 1 >= bodyStart){
                    Statement inc = program.statements.get(back - 1);
                    if(isIncrement(inc, variable)){
                        step = inc.token(4);
                        bodyEnd = back - 1;
                    }
                }
                int exit = back + 1;
                Frame frame = new Frame();
                frame.kind = Frame.Kind.FOR;
                frame.start = at;
                frame.bodyStart = bodyStart;
                frame.bodyEnd = bodyEnd;
                frame.exit = exit;
                frame.resume = exit;
                frame.continueTarget = step.isEmpty() ? back : bodyEnd;
                frame.variable = variable;
                frame.initial = initial;
                frame.step = step;
                frame.condition = new Condition(variable, opKind.name(), st.token(4));
                return frame;
            }
            return null;
        }

        private Frame tryWhile(int at, int limit){
            ConditionParse condition = readCondition(at, limit);
            if(condition == null) return null;
            int exit;
            int body;
            Condition resolvedCond = condition.condition;
            int exitJumpIndex = condition.jump + 1;
            if(exitJumpIndex < limit && program.statements.get(exitJumpIndex).isAlways()
                && condition.body == exitJumpIndex + 1){
                exit = program.statements.get(exitJumpIndex).target;
                body = condition.body;
            }else{
                ConditionParse negated = withIfPolarity(condition);
                resolvedCond = negated.condition;
                exit = condition.falseTarget;
                body = condition.jump + 1;
            }
            if(exit <= body || exit > limit) return null;
            int back = exit - 1;
            Statement backJump = program.statements.get(back);
            boolean guardedBottom = !backJump.isAlways() && backJump.isConditional()
                && backJump.target == body && !resolvedCond.expression
                && resolvedCond.operation.equals(backJump.token(2))
                && resolvedCond.value.equals(backJump.token(3))
                && resolvedCond.compare.equals(backJump.token(4));
            if(!guardedBottom && (!backJump.isAlways() || backJump.target != condition.start)) return null;
            Frame frame = new Frame();
            frame.kind = Frame.Kind.WHILE;
            frame.start = condition.start; frame.bodyStart = body; frame.bodyEnd = back;
            frame.exit = exit; frame.resume = exit; frame.continueTarget = guardedBottom ? back : condition.start;
            frame.condition = resolvedCond;
            return frame;
        }

        private Frame tryIf(int at, int limit){
            ConditionParse first = readCondition(at, limit);
            if(first == null || first.condition.expression && first.start == first.jump) return null;
            // A native comparison is handled here; expression conditions are handled too, but
            // only when they start with an op/sensor chain (not a bare private-temp jump).
            IfFrame chain = new IfFrame();
            first = withIfPolarity(first);
            chain.branches.add(first);
            int head = first.start;
            int falseTarget = first.falseTarget;
            while(true){
                if(falseTarget <= head || falseTarget > limit) return null;
                int guard = falseTarget - 1;
                boolean guardPresent = guard > head && guard < limit && program.statements.get(guard).isAlways()
                    && program.statements.get(guard).target > falseTarget;
                if(guardPresent){
                    int exit = program.statements.get(guard).target;
                    if(chain.exit != 0 && chain.exit != exit) return null;
                    chain.exit = exit;
                    chain.bodyEnds.add(guard);
                    ConditionParse next = readCondition(falseTarget, limit);
                    if(next != null){
                        next = withIfPolarity(next);
                        chain.branches.add(next);
                        head = next.start;
                        falseTarget = next.falseTarget;
                        continue;
                    }
                    chain.hasElse = true;
                    chain.elseMarker = guard;
                    chain.elseStart = falseTarget;
                    chain.elseEnd = exit;
                    break;
                }
                chain.bodyEnds.add(falseTarget);
                chain.exit = falseTarget;
                break;
            }
            if(chain.branches.size() != chain.bodyEnds.size() || chain.exit <= at || chain.exit > limit) return null;
            Frame frame = new Frame();
            frame.kind = Frame.Kind.IF; frame.start = at; frame.resume = chain.exit; frame.exit = chain.exit; frame.ifFrame = chain;
            return frame;
        }

        private ConditionParse withIfPolarity(ConditionParse source){
            if(source.condition.expression) return source;
            ConditionOp lowered = op(program.statements.get(source.jump).token(2));
            ConditionOp positive = unNegate(lowered);
            return positive == null ? source
                : new ConditionParse(source.start, source.jump, source.body, source.falseTarget,
                    new Condition(source.condition.value, positive.name(), source.condition.compare));
        }

        private static ConditionOp unNegate(ConditionOp operation){
            return switch(operation){
                case notEqual -> ConditionOp.equal;
                case equal -> ConditionOp.notEqual;
                case lessThan -> ConditionOp.greaterThanEq;
                case lessThanEq -> ConditionOp.greaterThan;
                case greaterThan -> ConditionOp.lessThanEq;
                case greaterThanEq -> ConditionOp.lessThan;
                default -> null;
            };
        }

        private ConditionParse readCondition(int start, int limit){
            if(start < 0 || start >= limit) return null;
            Statement direct = program.statements.get(start);
            if(direct.isConditional()){
                // raw strictEqual has no exact inverse; keep the jump as a vanilla statement
                ConditionOp lowered = op(direct.token(2));
                if(lowered == null || lowered == ConditionOp.always || lowered == ConditionOp.strictEqual) return null;
                if(direct.token(3).startsWith("__ls_cond_")) return null;
                return new ConditionParse(start, start, direct.target, direct.target,
                    new Condition(direct.token(3), lowered.name(), direct.token(4)));
            }
            if(!isChainStatement(direct)) return null;
            return readEagerCondition(start, limit);
        }

        /**
         * Reads a straight-line value condition from ordinary mlog.  The old implementation
         * required the compiler-private {@code __ls_cond_*} namespace; vanilla programs are
         * allowed to choose their own temporary names, so we prove the same def-use shape before
         * folding it.  A destination written by the chain must not be observed after the gate,
         * and no jump may enter the middle of the producer chain.  This keeps the rewrite from
         * hiding a user-visible assignment while still accepting hand-written temporary names.
         */
        private ConditionParse readEagerCondition(int start, int limit){
            List<Statement> producers = new ArrayList<>();
            int cursor = start;
            while(cursor < limit && isChainStatement(program.statements.get(cursor))){
                Statement producer = program.statements.get(cursor);
                if(!validChainStatement(producer)) return null;
                producers.add(producer);
                cursor++;
            }
            if(producers.isEmpty() || cursor >= limit) return null;
            Statement gate = program.statements.get(cursor);
            if(!gate.isConditional()) return null;
            ConditionOp gateOp = op(gate.token(2));
            if(gateOp == null || gateOp == ConditionOp.always || gateOp == ConditionOp.strictEqual) return null;

            Set<String> destinations = new HashSet<>();
            Map<String, Integer> firstDefinition = new HashMap<>();
            for(int i = 0; i < producers.size(); i++){
                String destination = chainDestination(producers.get(i));
                if(destination == null || destination.equals("@counter")) return null;
                destinations.add(destination);
                firstDefinition.putIfAbsent(destination, start + i);
            }

            String lastDest = chainDestination(producers.get(producers.size() - 1));
            String gateA = gate.token(3);
            String gateB = gate.token(4);
            boolean isLegacyTwoJump = cursor + 1 < limit
                && program.statements.get(cursor + 1).isAlways()
                && gate.target == cursor + 2;
            boolean truthyGate = gateB.equals("0") && gateA.equals(lastDest)
                && (isLegacyTwoJump ? gateOp == ConditionOp.notEqual : gateOp == ConditionOp.equal);
            boolean allPrivate = true;
            for(String destName : destinations){
                if(!destName.startsWith("__ls_cond_")){
                    allPrivate = false;
                    break;
                }
            }
            boolean fusedComparisonGate = !truthyGate && allPrivate
                && (gateA.equals(lastDest) || gateB.equals(lastDest));
            if(!truthyGate && !fusedComparisonGate) return null;

            // An operand may refer to a chain destination only after that name has been defined.
            // Otherwise it is an external value which would be accidentally alpha-renamed.
            for(int i = 0; i < producers.size(); i++){
                Statement producer = producers.get(i);
                for(String operand : chainOperands(producer)){
                    Integer definition = firstDefinition.get(operand);
                    if(definition != null && definition > start + i) return null;
                }
            }

            // Preserve all observable uses before the chain, but reject any use after the gate;
            // the latter would observe a value that the structured condition hides.
            for(int i = cursor + 1; i < program.statements.size(); i++){
                if(statementMentionsAny(program.statements.get(i), destinations)) return null;
            }
            // A jump to the first producer is a legitimate loop back edge.  A jump to any later
            // producer would make the expression region non-linear and is not safe to fold.
            for(Statement statement : program.statements){
                if(statement.target > start && statement.target <= cursor) return null;
            }

            String expression;
            if(truthyGate){
                expression = rebuildEager(producers);
            }else{
                ConditionOp positiveOp = isLegacyTwoJump ? gateOp : unNegate(gateOp);
                if(positiveOp == null) return null;
                String syntheticDest = "__ls_fused_cond";
                while(destinations.contains(syntheticDest) || syntheticDest.equals(gateA) || syntheticDest.equals(gateB)){
                    syntheticDest = syntheticDest + "_";
                }
                List<Statement> withGate = new ArrayList<>(producers.size() + 1);
                withGate.addAll(producers);
                withGate.add(new Statement(new String[]{"op", positiveOp.name(), syntheticDest, gateA, gateB}));
                expression = rebuildEager(withGate);
            }
            if(expression == null) return null;
            return new ConditionParse(start, cursor, isLegacyTwoJump ? gate.target : cursor + 1, gate.target,
                new Condition(expression));
        }

        private String rebuildEager(List<Statement> producers){
            Map<String, String> names = new HashMap<>();
            Set<String> occupied = new HashSet<>();
            for(Statement producer : producers){
                occupied.addAll(chainOperands(producer));
                occupied.add(chainDestination(producer));
            }
            int next = 0;
            for(Statement producer : producers){
                String destination = chainDestination(producer);
                if(!names.containsKey(destination)){
                    while(occupied.contains("_" + next)) next++;
                    names.put(destination, "_" + next++);
                }
            }

            List<ExprCompiler.Line> lines = new ArrayList<>();
            for(Statement producer : producers){
                String dest = names.get(chainDestination(producer));
                if(producer.kind().equals("sensor")){
                    lines.add(new ExprCompiler.SensorLine(dest,
                        names.getOrDefault(producer.token(2), producer.token(2)), producer.token(3)));
                }else{
                    lines.add(new ExprCompiler.OpLine(producer.token(1), dest,
                        names.getOrDefault(producer.token(3), producer.token(3)),
                        names.getOrDefault(producer.token(4), producer.token(4))));
                }
            }
            return lines.isEmpty() ? null : rebuild(lines);
        }

        private static boolean validChainStatement(Statement statement){
            return statement.kind().equals("sensor") && statement.tokens.length >= 4
                || statement.kind().equals("op") && statement.tokens.length >= 5;
        }

        private static String chainDestination(Statement statement){
            if(statement.kind().equals("sensor")) return statement.token(1);
            if(statement.kind().equals("op")) return statement.token(2);
            return null;
        }

        private static List<String> chainOperands(Statement statement){
            if(statement.kind().equals("sensor")) return Collections.singletonList(statement.token(2));
            if(statement.kind().equals("op")) return Collections.unmodifiableList(Arrays.asList(statement.token(3), statement.token(4)));
            return Collections.emptyList();
        }

        private static boolean statementMentionsAny(Statement statement, Set<String> names){
            for(String token : statement.tokens) if(names.contains(token)) return true;
            return false;
        }

        private String rebuildPrivate(List<ExprCompiler.Line> original){
            List<Statement> producers = new ArrayList<>();
            for(ExprCompiler.Line line : original){
                if(line instanceof ExprCompiler.SensorLine sensor){
                    producers.add(new Statement(new String[]{"sensor", sensor.dest, sensor.a, sensor.b}));
                }else if(line instanceof ExprCompiler.OpLine op){
                    producers.add(new Statement(new String[]{"op", op.op, op.dest, op.a, op.b}));
                }
            }
            return rebuildEager(producers);
        }

        private static boolean isPrivateDestination(Statement s){
            return s.kind().equals("sensor")
                ? s.tokens.length >= 2 && s.token(1).startsWith("__ls_cond_")
                : s.tokens.length >= 3 && s.token(2).startsWith("__ls_cond_");
        }

        private static ConditionOp op(String token){
            try{ return ConditionOp.valueOf(token); }
            catch(IllegalArgumentException exception){ return null; }
        }

        private boolean isInitialSet(int index){
            if(index < 0 || index >= program.statements.size()) return false;
            Statement s = program.statements.get(index);
            return s.kind().equals("set") && s.tokens.length >= 3 && !s.token(1).equals("@counter")
                && !ExprCompiler.isTemp(s.token(1));
        }

        private static boolean isIncrement(Statement s, String variable){
            return s.kind().equals("op") && s.tokens.length >= 5 && s.token(1).equals("add")
                && s.token(2).equals(variable) && s.token(3).equals(variable);
        }

        /**
         * KEEP(P4) — the recovered sugar keeps the bounds checks LogicSugar's own debug emitter
         * generates ({@code ExprCompiler.emitBoundsAssert}). They match the exact generated
         * message signature, so a user-authored {@code assertBounds} with any other message was
         * never touched. Keeping them as passthrough text is what makes an emit product survive
         * decompile → edit → recompile: the line is plain text (no card type, no MDT
         * dependency), an expression card saves as its flattened mlog chain, and dropping the
         * line here would silently lose the check the moment the recovered program is re-saved.
         *
         * <p>The gate stays tolerant of the strip shape: recompiling the recovered source with
         * {@code AssertEmit=strip} removes the lines again (a debug build is single-player only),
         * so {@code verify} compares both sides with {@link SugarDebugLines#stripGeneratedBoundsLines}
         * whenever the input carried one. That also absorbs a line that a recovered expression
         * (condition/argument/return) regenerates on top of the kept one — the executable
         * instruction stream is compared after removing all of them.</p>
         */
        String emit(){
            return new Emitter(items, program.statements.size()).emit();
        }
    }

    // ===== Emitter ========================================================================

    private static final class Coverage{
        final int from, to, priority, slot;
        Coverage(int from, int to, int priority, int slot){ this.from = from; this.to = to; this.priority = priority; this.slot = slot; }
    }

    private static final class Emitter{
        final List<Item> items;
        final int statementCount;
        final Map<Item, Integer> slots = new HashMap<>();
        final List<Coverage> coverage = new ArrayList<>();

        Emitter(List<Item> items, int statementCount){ this.items = items; this.statementCount = statementCount; }

        String emit(){
            for(int i = 0; i < items.size(); i++){
                Item item = items.get(i);
                slots.put(item, i);
                coverage.add(new Coverage(item.from, item.to, item.priority(), i));
            }
            StringBuilder result = new StringBuilder();
            for(Item item : items) item.write(result, this);
            return result.toString();
        }

        int itemSlot(Item item){
            Integer slot = slots.get(item);
            return slot == null ? items.size() : slot;
        }

        int targetSlot(int original){
            if(original < 0) return 0;
            if(original >= statementCount) return items.size();
            Coverage best = null;
            for(Coverage candidate : coverage){
                if(candidate.priority <= 0) continue;
                if(original >= candidate.from && original <= candidate.to
                    && (best == null || candidate.priority > best.priority)) best = candidate;
            }
            if(best != null) return best.slot;
            for(int i = 0; i < items.size(); i++){
                Item item = items.get(i);
                if(item instanceof BlockEndItem) continue;
                if(item.from >= original) return i;
            }
            return items.size();
        }
    }
}

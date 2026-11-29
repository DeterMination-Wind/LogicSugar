package logicsugar.assist;

import java.util.List;

/**
 * Headless self-tests for IDE assist features:
 * <ul>
 *   <li>{@link ProgramDiagnostics}: MlogLint integration, uninitialized map/uset/chain warnings,
 *       cross-module memory overlaps, and duplicate declaration names.</li>
 *   <li>{@link SymbolRefactor}: safe token- and expression-aware symbol rename, string literal
 *       preservation, comment preservation, {@code # @ls-expr-card} updates, and invalid name
 *       rejection.</li>
 *   <li>{@link ProgramOutline}: {@code funcdef}, data structure declarations, and section comment
 *       extraction.</li>
 * </ul>
 */
public final class IdeAssistSelfTest{
    private IdeAssistSelfTest(){}

    public static void main(String[] args){
        diagnosticsCleanProgram();
        diagnosticsMlogLintFindings();
        diagnosticsUninitializedMapUsetChain();
        diagnosticsInitializedMapUsetChainNoWarning();
        diagnosticsCrossModuleMemoryOverlap();
        diagnosticsDuplicateDeclarationNames();

        refactorBasicAndExprRename();
        refactorPreservesStringLiteralsAndComments();
        refactorUpdatesExprCardMarker();
        refactorRejectsInvalidNames();
        refactorPreservesMemberAccess();
        refactorPreservesVanillaSubOpcodes();

        outlineExtractsFuncDataAndSections();
        outlineEmptyProgram();

        System.out.println("IdeAssistSelfTest: all checks passed.");
    }

    // ---------- ProgramDiagnostics ----------

    private static void diagnosticsCleanProgram(){
        String src = String.join("\n",
            "array buf cell1 0 8",
            "stack stk cell1 8 8",
            "map m cell1 16 8",
            "datacall map_clear ~ \"m\"",
            "datacall map_set ~ \"m, 1, 42\"",
            "set x 10",
            "op add y x 5",
            "end"
        );
        List<ProgramDiagnostics.Diagnostic> diags = ProgramDiagnostics.analyze(src);
        check(diags.isEmpty(), "clean Sugar program should have zero diagnostics, got: " + diags);
    }

    private static void diagnosticsMlogLintFindings(){
        String src = String.join("\n",
            "# comment line does not shift index",
            "op bogus r a b",
            "set 5 x",
            "jump 99 always x false"
        );
        List<ProgramDiagnostics.Diagnostic> diags = ProgramDiagnostics.analyze(src);
        check(diags.size() == 3, "expected 3 MlogLint diagnostics, got: " + diags);
        check(diags.get(0).statementIndex() == 0 && "unknown-op".equals(diags.get(0).code())
            && diags.get(0).severity() == ProgramDiagnostics.Severity.ERROR, "bad diag 0: " + diags.get(0));
        check(diags.get(1).statementIndex() == 1 && "assign-to-literal".equals(diags.get(1).code())
            && diags.get(1).severity() == ProgramDiagnostics.Severity.WARNING, "bad diag 1: " + diags.get(1));
        check(diags.get(2).statementIndex() == 2 && "jump-out-of-range".equals(diags.get(2).code())
            && diags.get(2).severity() == ProgramDiagnostics.Severity.WARNING, "bad diag 2: " + diags.get(2));
    }

    private static void diagnosticsUninitializedMapUsetChain(){
        String src = String.join("\n",
            "map m cell1 0 8",
            "uset s cell1 16 8",
            "chain c cell1 24 8",
            "datacall map_set ~ \"m, 1, 2\"",
            "datacall set_add ~ \"s, 5\"",
            "datacall chain_alloc node \"c\""
        );
        List<ProgramDiagnostics.Diagnostic> diags = ProgramDiagnostics.analyze(src);
        check(hasCode(diags, "uninitialized-map", 0, ProgramDiagnostics.Severity.WARNING),
            "expected uninitialized-map warning at #0, got: " + diags);
        check(hasCode(diags, "uninitialized-uset", 1, ProgramDiagnostics.Severity.WARNING),
            "expected uninitialized-uset warning at #1, got: " + diags);
        check(hasCode(diags, "uninitialized-chain", 2, ProgramDiagnostics.Severity.WARNING),
            "expected uninitialized-chain warning at #2, got: " + diags);
    }

    private static void diagnosticsInitializedMapUsetChainNoWarning(){
        String src = String.join("\n",
            "map m cell1 0 8",
            "uset s cell1 16 8",
            "chain c cell1 24 8",
            "datacall map_clear ~ \"m\"",
            "datacall set_clear ~ \"s\"",
            "datacall chain_init ~ \"c\"",
            "ifbegin expr \"map_get(m, 1) > 0 && set_contains(s, 5)\" 9",
            "set x 1",
            "blockend 6",
            "datacall chain_alloc node \"c\""
        );
        List<ProgramDiagnostics.Diagnostic> diags = ProgramDiagnostics.analyze(src);
        check(diags.isEmpty(), "initialized map/uset/chain should produce no warnings, got: " + diags);
    }

    private static void diagnosticsCrossModuleMemoryOverlap(){
        String src = String.join("\n",
            "map m cell1 0 8",         // occupies cell1[0..15] (2 * 8)
            "stack stk cell1 12 4",    // occupies cell1[12..15] -> overlaps map m!
            "matrix mat cell2 0 4 4",  // occupies cell2[0..15]
            "list lst cell2 15 4"      // occupies cell2[15..18] -> overlaps matrix mat!
        );
        List<ProgramDiagnostics.Diagnostic> diags = ProgramDiagnostics.analyze(src);
        check(hasCode(diags, "memory-overlap", 1, ProgramDiagnostics.Severity.WARNING),
            "expected memory-overlap warning for stack overlapping map, got: " + diags);
        check(hasCode(diags, "memory-overlap", 3, ProgramDiagnostics.Severity.WARNING),
            "expected memory-overlap warning for list overlapping matrix, got: " + diags);
    }

    private static void diagnosticsDuplicateDeclarationNames(){
        String src = String.join("\n",
            "array shared cell1 0 4",
            "queue shared cell1 4 4"
        );
        List<ProgramDiagnostics.Diagnostic> diags = ProgramDiagnostics.analyze(src);
        check(hasCode(diags, "duplicate-decl", 1, ProgramDiagnostics.Severity.ERROR),
            "expected duplicate-decl error at #1, got: " + diags);
    }

    // ---------- SymbolRefactor ----------

    private static void refactorBasicAndExprRename(){
        String src = String.join("\n",
            "set count 0",
            "op add count count 1",
            "ifbegin expr \"count < 10 && count != 5\" 5",
            "datacall stack_push ~ \"stk, count + 1\"",
            "funccall report \"count * 2\" count",
            "blockend 2"
        );
        SymbolRefactor.RenameResult res = SymbolRefactor.renameSymbol(src, "count", "total");
        check(res.error() == null, "unexpected error: " + res.error());
        check(res.replacements() == 8, "expected 8 replacements, got " + res.replacements() + "\n" + res.updatedSource());
        String expected = String.join("\n",
            "set total 0",
            "op add total total 1",
            "ifbegin expr \"total < 10 && total != 5\" 5",
            "datacall stack_push ~ \"stk, total + 1\"",
            "funccall report \"total * 2\" total",
            "blockend 2"
        );
        check(expected.equals(res.updatedSource()), "mismatch:\n" + res.updatedSource());
    }

    private static void refactorPreservesStringLiteralsAndComments(){
        String src = String.join("\n",
            "# count should stay in comments",
            "set count 1 # trailing count comment",
            "print \"count\"",
            "set label \"count = \"",
            "print count"
        );
        SymbolRefactor.RenameResult res = SymbolRefactor.renameSymbol(src, "count", "n");
        check(res.error() == null, "unexpected error: " + res.error());
        check(res.replacements() == 2, "expected 2 replacements, got " + res.replacements());
        String expected = String.join("\n",
            "# count should stay in comments",
            "set n 1 # trailing count comment",
            "print \"count\"",
            "set label \"count = \"",
            "print n"
        );
        check(expected.equals(res.updatedSource()), "string/comment preservation failed:\n" + res.updatedSource());
    }

    private static void refactorUpdatesExprCardMarker(){
        String src = String.join("\n",
            "op add val val 1",
            "# @ls-expr-card val \"val + 1\""
        );
        SymbolRefactor.RenameResult res = SymbolRefactor.renameSymbol(src, "val", "score");
        check(res.error() == null, "unexpected error: " + res.error());
        check(res.replacements() == 4, "expected 4 replacements (2 in op + 2 in card marker), got " + res.replacements());
        String expected = String.join("\n",
            "op add score score 1",
            "# @ls-expr-card score \"score + 1\""
        );
        check(expected.equals(res.updatedSource()), "expr card marker mismatch:\n" + res.updatedSource());
    }

    private static void refactorRejectsInvalidNames(){
        String src = "set x 1";
        check(SymbolRefactor.renameSymbol(src, "", "y").error() != null, "empty oldName must fail");
        check(SymbolRefactor.renameSymbol(src, "x", "").error() != null, "empty newName must fail");
        check(SymbolRefactor.renameSymbol(src, "x", "x").error() != null, "same name must fail");
        check(SymbolRefactor.renameSymbol(src, "@counter", "y").error() != null, "@ builtin must fail");
        check(SymbolRefactor.renameSymbol(src, "x", "@unit").error() != null, "@ target must fail");
        check(SymbolRefactor.renameSymbol(src, "x", "__ls_tmp").error() != null, "__ls_ prefix must fail");
        check(SymbolRefactor.renameSymbol(src, "x", "123").error() != null, "numeric literal must fail");
        check(SymbolRefactor.renameSymbol(src, "x", "a b").error() != null, "whitespace must fail");
        check(SymbolRefactor.renameSymbol(src, "x", "a+b").error() != null, "operator must fail");
    }

    private static void refactorPreservesMemberAccess(){
        String src = "ifbegin expr \"x > 0 && unit.x > x\" 2\nblockend 0";
        SymbolRefactor.RenameResult res = SymbolRefactor.renameSymbol(src, "x", "posX");
        check(res.error() == null, "unexpected error: " + res.error());
        check(res.replacements() == 2, "member .x must not be renamed, got " + res.replacements() + ": " + res.updatedSource());
        check(res.updatedSource().contains("posX > 0 && unit.x > posX"),
            "unexpected result: " + res.updatedSource());
    }

    // ---------- ProgramOutline ----------

    private static void outlineExtractsFuncDataAndSections(){
        String src = String.join("\n",
            "# === Data Declarations ===",
            "array buf cell1 0 16",
            "matrix grid cell2 0 4 4",
            "span mem \"cell1 + cell2\"",
            "record pt x y ~ ~ ~ ~ ~ ~",
            "# --- Helpers ---",
            "funcdef clamp \"v, lo, hi\" value 9",
            "set r v",
            "return \"r\"",
            "blockend 4"
        );
        List<ProgramOutline.OutlineEntry> entries = ProgramOutline.extract(src);
        check(entries.size() == 7, "expected 7 outline entries, got " + entries.size() + ": " + entries);

        check(entries.get(0).kind() == ProgramOutline.Kind.SECTION
            && "Data Declarations".equals(entries.get(0).label())
            && entries.get(0).statementIndex() == 0, "entry 0: " + entries.get(0));
        check(entries.get(1).kind() == ProgramOutline.Kind.DATA
            && "buf".equals(entries.get(1).label())
            && entries.get(1).statementIndex() == 0, "entry 1: " + entries.get(1));
        check(entries.get(2).kind() == ProgramOutline.Kind.DATA
            && "grid".equals(entries.get(2).label())
            && entries.get(2).statementIndex() == 1, "entry 2: " + entries.get(2));
        check(entries.get(3).kind() == ProgramOutline.Kind.DATA
            && "mem".equals(entries.get(3).label())
            && entries.get(3).statementIndex() == 2, "entry 3: " + entries.get(3));
        check(entries.get(4).kind() == ProgramOutline.Kind.DATA
            && "pt".equals(entries.get(4).label())
            && entries.get(4).statementIndex() == 3, "entry 4: " + entries.get(4));
        check(entries.get(5).kind() == ProgramOutline.Kind.SECTION
            && "Helpers".equals(entries.get(5).label())
            && entries.get(5).statementIndex() == 4, "entry 5: " + entries.get(5));
        check(entries.get(6).kind() == ProgramOutline.Kind.FUNC
            && "clamp".equals(entries.get(6).label())
            && "(v, lo, hi)".equals(entries.get(6).detail())
            && entries.get(6).statementIndex() == 4, "entry 6: " + entries.get(6));
    }


    private static void refactorPreservesVanillaSubOpcodes(){
        String src = String.join("\n",
            "set color 1",
            "draw color 255 0 0 255 0 0",
            "set move 2",
            "ucontrol move move 20 0 0 0",
            "set item 3",
            "lookup item out item",
            "set distance 4",
            "radar enemy any any distance turret1 1 distance",
            "select x equal distance 4 1 0"
        );
        SymbolRefactor.RenameResult r1 = SymbolRefactor.renameSymbol(src, "color", "tint");
        check(r1.error() == null && r1.replacements() == 1, "color rename count: " + r1);
        check(r1.updatedSource().contains("set tint 1"), "color var renamed");
        check(r1.updatedSource().contains("draw color 255 0 0 255 0 0"), "draw sub-opcode preserved: " + r1.updatedSource());

        SymbolRefactor.RenameResult r2 = SymbolRefactor.renameSymbol(src, "move", "step");
        check(r2.error() == null && r2.replacements() == 2, "move rename count: " + r2);
        check(r2.updatedSource().contains("ucontrol move step 20 0 0 0"), "ucontrol sub-opcode preserved: " + r2.updatedSource());

        SymbolRefactor.RenameResult r3 = SymbolRefactor.renameSymbol(src, "item", "idx");
        check(r3.error() == null && r3.replacements() == 2, "item rename count: " + r3);
        check(r3.updatedSource().contains("lookup item out idx"), "lookup sub-opcode preserved: " + r3.updatedSource());

        SymbolRefactor.RenameResult r4 = SymbolRefactor.renameSymbol(src, "distance", "dist");
        check(r4.error() == null && r4.replacements() == 3, "distance rename count: " + r4);
        check(r4.updatedSource().contains("radar enemy any any distance turret1 1 dist"), "radar sort preserved: " + r4.updatedSource());
        check(r4.updatedSource().contains("select x equal dist 4 1 0"), "select condition preserved: " + r4.updatedSource());
    }

    private static void outlineEmptyProgram(){
        check(ProgramOutline.extract("").isEmpty(), "empty source must yield empty outline");
        check(ProgramOutline.extract(null).isEmpty(), "null source must yield empty outline");
    }

    private static boolean hasCode(List<ProgramDiagnostics.Diagnostic> diags, String code,
                                   int stmtIdx, ProgramDiagnostics.Severity severity){
        for(ProgramDiagnostics.Diagnostic d : diags){
            if(code.equals(d.code()) && d.statementIndex() == stmtIdx && d.severity() == severity){
                return true;
            }
        }
        return false;
    }

    private static void check(boolean condition, String message){
        if(!condition) throw new AssertionError(message);
    }
}

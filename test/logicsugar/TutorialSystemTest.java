package logicsugar;

import arc.Core;
import arc.func.Prov;
import arc.struct.ObjectMap;
import logicsugar.assist.data.ChainModule;
import logicsugar.assist.data.DataCallStatement;
import logicsugar.assist.data.DataModules;
import logicsugar.assist.data.MapModule;
import logicsugar.assist.data.SetModule;
import logicsugar.assist.expr.ExprHook;
import logicsugar.assist.expr.ExprStatement;
import logicsugar.assist.tutorial.MiniBlockPreview;
import logicsugar.assist.tutorial.PreconditionGuard;
import logicsugar.assist.tutorial.TutorialCatalog;
import logicsugar.assist.tutorial.TutorialHints;
import mindustry.gen.LogicIO;
import mindustry.logic.LStatement;
import mindustry.logic.LStatements;
import mindustry.logic.SugarStatements;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * Self-test for LogicSugar Phase 1 + Phase 2 tutorial system:
 * <ul>
 *   <li>Bundle integrity: all 44 {@code logicsugar.lst.*} keys exist in zh_CN/zh_TW/en, zero vanilla
 *       {@code lst.*} overrides, and all 21 quick-reference guide topics have complete bundle keys.</li>
 *   <li>Catalog coverage: {@code ExprStatement}, {@code SpanStatement}, unit cards, control cards,
 *       and data cards all resolve to a {@link TutorialCatalog.GuideEntry}.</li>
 *   <li>First-add hints: once-only per topic, respects reset, and never fires on vanilla cards.</li>
 *   <li>Precondition guard: detects uninitialized {@code map}/{@code uset}/{@code chain} usage and
 *       clears once {@code map_clear}/{@code set_clear}/{@code chain_init} is present.</li>
 *   <li>Source nails: verifies wiring in {@code SugarLogicDialog}, {@code SugarCanvas},
 *       {@code LogicSugarSettings}, and {@code LogicSugarMod.bekBuildSettings}.</li>
 * </ul>
 */
public final class TutorialSystemTest{
    private TutorialSystemTest(){}

    public static void main(String[] args) throws Exception{
        bundleIntegrity();
        catalogCoverage();
        firstAddHintLifecycle();
        preconditionGuardChecks();
        sourceWiringNails();
        flagLayoutPreviewHasCleanQuotes();
        System.out.println("LogicSugar tutorial system self-test passed.");
    }

    private static void bundleIntegrity() throws IOException{
        String[] files = {"bundle.properties", "bundle_zh_CN.properties", "bundle_zh_TW.properties"};
        Path dir = SourceNails.root().toPath().resolve("assets/bundles");
        Properties[] loaded = new Properties[files.length];

        for(int i = 0; i < files.length; i++){
            Properties props = new Properties();
            try(Reader r = Files.newBufferedReader(dir.resolve(files[i]), StandardCharsets.UTF_8)){
                props.load(r);
            }
            loaded[i] = props;

            // Never override vanilla lst.* entries
            for(String key : props.stringPropertyNames()){
                check(!key.startsWith("lst."), files[i] + " must not override vanilla key: " + key);
            }

            // All 6 previously missing keys must exist
            for(String req : new String[]{
                "logicsugar.lst.expr",
                "logicsugar.lst.span",
                "logicsugar.lst.unitbind",
                "logicsugar.lst.unitnext",
                "logicsugar.lst.unitfor",
                "logicsugar.lst.unitfree"
            }){
                check(props.containsKey(req), files[i] + " missing required palette hint key: " + req);
            }

            // Concise length guardrail for logicsugar.lst.*
            boolean english = files[i].equals("bundle.properties");
            int limit = english ? 105 : 36;
            int lstCount = 0;
            for(String key : props.stringPropertyNames()){
                if(!key.startsWith("logicsugar.lst.")) continue;
                lstCount++;
                String val = props.getProperty(key, "").trim();
                check(!val.isEmpty(), files[i] + " empty value for " + key);
                check(val.length() <= limit, files[i] + " hint too long (" + val.length() + " > " + limit + "): " + key + " = " + val);
            }
            check(lstCount >= 44, files[i] + " expected >= 44 logicsugar.lst.* keys, got " + lstCount);

            // All catalog entries must have complete bundle keys
            for(TutorialCatalog.GuideEntry entry : TutorialCatalog.allEntries()){
                check(props.containsKey(entry.titleKey), files[i] + " missing " + entry.titleKey);
                check(props.containsKey(entry.summaryKey), files[i] + " missing " + entry.summaryKey);
                check(props.containsKey(entry.fieldsKey), files[i] + " missing " + entry.fieldsKey);
                check(props.containsKey(entry.pitfallsKey), files[i] + " missing " + entry.pitfallsKey);
            }
        }
    }

    private static void catalogCoverage(){
        LogicSugarMod.registerStatements();
        ExprHook.init();

        // ExprStatement must resolve
        ExprStatement expr = new ExprStatement();
        TutorialCatalog.GuideEntry exprGuide = TutorialCatalog.resolve(expr);
        check(exprGuide != null && "expr".equals(exprGuide.topicId), "ExprStatement must resolve to expr guide");
        check("expr".equals(TutorialCatalog.firstAddTopic(expr)), "ExprStatement must trigger first-add expr topic");

        // Every visible mod card in LogicIO.allStatements must resolve to a GuideEntry
        int modCount = 0;
        for(Prov<LStatement> prov : LogicIO.allStatements){
            LStatement st = prov.get();
            if(st instanceof LStatements.InvalidStatement || st.hidden()) continue;
            if(st instanceof SugarStatements.SugarStatement || st instanceof ExprStatement){
                modCount++;
                TutorialCatalog.GuideEntry g = TutorialCatalog.resolve(st);
                check(g != null, "Mod statement missing TutorialCatalog guide: " + st.getClass().getSimpleName() + " / " + st.typeName());
                String url = TutorialCatalog.onlineUrl(g);
                check(url != null && url.startsWith("https://github.com/DeterMination-Wind/LogicSugar/"),
                    "Invalid onlineUrl for " + g.topicId + ": " + url);
            }else{
                check(TutorialCatalog.resolve(st) == null,
                    "Vanilla statement should not resolve to LogicSugar guide: " + st.getClass().getSimpleName());
            }
        }
        check(modCount >= 42, "Expected >= 42 mod cards including ExprStatement, got " + modCount);
    }

    private static void firstAddHintLifecycle(){
        TutorialHints.resetAll();
        ExprStatement expr = new ExprStatement();
        check(TutorialHints.shouldShowFirstAdd(expr), "First Expr add should trigger hint");
        check(TutorialHints.onStatementAdded(expr), "First onStatementAdded must return true");
        check(!TutorialHints.shouldShowFirstAdd(expr), "Second Expr add must not re-trigger hint");
        check(!TutorialHints.onStatementAdded(expr), "Second onStatementAdded must return false");
        TutorialHints.resetAll();
        check(TutorialHints.shouldShowFirstAdd(expr), "After resetAll(), Expr hint should trigger again");

        // UnitPool and FlagLayout first-add hints + Code View guide resolution
        SugarStatements.UnitPoolStatement up = new SugarStatements.UnitPoolStatement();
        SugarStatements.FlagLayoutStatement fl = new SugarStatements.FlagLayoutStatement();
        check("unitpool".equals(TutorialCatalog.firstAddTopic(up)), "UnitPoolStatement must trigger unitpool first-add topic");
        check("flaglayout".equals(TutorialCatalog.firstAddTopic(fl)), "FlagLayoutStatement must trigger flaglayout first-add topic");
        check(TutorialHints.onStatementAdded(up), "First UnitPool add must trigger hint");
        check(!TutorialHints.onStatementAdded(up), "Second UnitPool add must not re-trigger hint");
        check(TutorialHints.onStatementAdded(fl), "First FlagLayout add must trigger hint");
        check(!TutorialHints.onStatementAdded(fl), "Second FlagLayout add must not re-trigger hint");

        for(logicsugar.assist.ts.CodeLanguage lang : logicsugar.assist.ts.CodeLanguage.values()){
            logicsugar.assist.ts.TsCodeGuideCatalog.GuideDoc gUp = logicsugar.assist.ts.TsCodeGuideCatalog.resolve("unitpool", lang);
            logicsugar.assist.ts.TsCodeGuideCatalog.GuideDoc gFl = logicsugar.assist.ts.TsCodeGuideCatalog.resolve("flaglayout", lang);
            logicsugar.assist.ts.TsCodeGuideCatalog.GuideDoc gBind = logicsugar.assist.ts.TsCodeGuideCatalog.resolve("squad.bind", lang);
            logicsugar.assist.ts.TsCodeGuideCatalog.GuideDoc gPack = logicsugar.assist.ts.TsCodeGuideCatalog.resolve("wf.pack", lang);
            check("unitpool".equals(gUp.tutorialTopic), "Code View guide for unitpool (" + lang + ") must map to unitpool");
            check("flaglayout".equals(gFl.tutorialTopic), "Code View guide for flaglayout (" + lang + ") must map to flaglayout");
            check("unitpool".equals(gBind.tutorialTopic), "Code View guide for squad.bind (" + lang + ") must map to unitpool");
            check("flaglayout".equals(gPack.tutorialTopic), "Code View guide for wf.pack (" + lang + ") must map to flaglayout");
        }

        // Vanilla statement never triggers first-add hint
        check(!TutorialHints.shouldShowFirstAdd(new LStatements.SetStatement()),
            "Vanilla SetStatement must not trigger first-add hint");
    }

    private static void preconditionGuardChecks(){
        // Case 1: Map declared and read via Expr without map_clear -> warning
        MapModule.MapStatement mapDecl = new MapModule.MapStatement();
        mapDecl.map = "scores";
        ExprStatement mapRead = exprOf("v", "map_get(scores, 1)");
        List<PreconditionGuard.Notice> notices = PreconditionGuard.check(Arrays.asList(mapDecl, mapRead));
        check(notices.size() == 1 && "map".equals(notices.get(0).topicId) && "scores".equals(notices.get(0).targetName),
            "Expected uninitialized map warning for scores, got: " + notices);

        // Case 2: Adding map_clear(scores) clears the warning
        ExprStatement mapClear = exprOf("~", "map_clear(scores)");
        List<PreconditionGuard.Notice> cleared = PreconditionGuard.check(Arrays.asList(mapDecl, mapClear, mapRead));
        check(cleared.isEmpty(), "Expected no warning after map_clear(scores), got: " + cleared);

        // Case 3: USet declared and used without set_clear -> warning
        SetModule.USetStatement setDecl = new SetModule.USetStatement();
        setDecl.uset = "seen";
        ExprStatement setAdd = exprOf("r", "set_add(seen, 42)");
        List<PreconditionGuard.Notice> setNotices = PreconditionGuard.check(Arrays.asList(setDecl, setAdd));
        check(setNotices.size() == 1 && "uset".equals(setNotices.get(0).topicId),
            "Expected uninitialized uset warning for seen, got: " + setNotices);

        // Case 4: Chain declared and allocated without chain_init -> warning, cleared by chain_init
        ChainModule.ChainDeclStatement chainDecl = new ChainModule.ChainDeclStatement();
        chainDecl.name = "nodes";
        ExprStatement chainAlloc = exprOf("idx", "chain_alloc(nodes)");
        List<PreconditionGuard.Notice> chainNotices = PreconditionGuard.check(Arrays.asList(chainDecl, chainAlloc));
        check(chainNotices.size() == 1 && "chain".equals(chainNotices.get(0).topicId),
            "Expected uninitialized chain warning for nodes, got: " + chainNotices);
        ExprStatement chainInit = exprOf("r", "chain_init(nodes)");
        check(PreconditionGuard.check(Arrays.asList(chainDecl, chainInit, chainAlloc)).isEmpty(),
            "Expected no warning after chain_init(nodes)");

        // Case 5: Minus without spaces must not swallow identifier (e.g. a-map_get(scores, 1))
        ExprStatement minusNoSpace = exprOf("x", "a-map_get(scores, 1)");
        check(PreconditionGuard.check(Arrays.asList(mapDecl, minusNoSpace)).size() == 1,
            "Expected map warning for minus-without-space expression");

        // Case 6: Prefix-substring variable (scores2) must not trigger false positive for scores
        ExprStatement otherVar = exprOf("x", "map_get(scores2, 1)");
        check(PreconditionGuard.check(Arrays.asList(mapDecl, otherVar)).isEmpty(),
            "Must not warn on unrelated prefix-matching variable scores2");

        // Case 7: Method sugar & subscript sugar
        ExprStatement methodRead = exprOf("x", "scores.get(1)");
        check(PreconditionGuard.check(Arrays.asList(mapDecl, methodRead)).size() == 1,
            "Expected map warning for method sugar scores.get(1)");
        ExprStatement methodClear = exprOf("~", "scores.clear()");
        check(PreconditionGuard.check(Arrays.asList(mapDecl, methodClear, methodRead)).isEmpty(),
            "Expected no warning after scores.clear()");

        // Case 8: Every example snippet in TutorialCatalog must parse cleanly into real Mlog/Sugar LStatements
        for(TutorialCatalog.GuideEntry g : TutorialCatalog.allEntries()){
            List<MiniBlockPreview.BlockRow> rows = MiniBlockPreview.parse(g.exampleCode);
            check(!rows.isEmpty(), "MiniBlockPreview.parse returned empty for topic: " + g.topicId);
            for(MiniBlockPreview.BlockRow row : rows){
                check(!(row.statement instanceof LStatements.InvalidStatement),
                    "InvalidStatement in tutorial example '" + g.topicId + "' at line " + row.index + ": " + g.exampleCode);
                check(row.depth >= 0, "Negative nesting depth in topic: " + g.topicId);
                check(row.title != null && !row.title.isEmpty(), "Empty mini-block title in topic: " + g.topicId);
            }
        }
    }

    private static void sourceWiringNails() throws IOException{
        String dialog = SourceNails.readSource("src/mindustry/logic/SugarLogicDialog.java");
        String palette = SourceNails.methodBody(dialog, "void showAddDialog(int position)");
        check(palette.contains("QuickRefDrawer.buildEmbeddedPanel"), "showAddDialog must embed QuickRefDrawer");
        check(palette.contains("KeyCode.mouseRight"), "showAddDialog must support desktop right-click quick-ref");
        check(palette.contains("QuickRefDrawer::showIndexDialog"), "showAddDialog must expose quick-ref index");

        String hintMethod = SourceNails.methodBody(dialog, "static String paletteHintKey(LStatement example)");
        check(hintMethod.contains("ExprStatement"), "paletteHintKey must treat ExprStatement as mod-owned");

        String canvas = SourceNails.readSource("src/mindustry/logic/SugarCanvas.java");
        check(canvas.contains("TutorialHints.onStatementAdded"), "SugarCanvas must trigger first-add hints");
        check(canvas.contains("installQuickRefButton"), "SugarCanvas cards must install '?' quick-ref button for coexist compatibility");

        String settings = SourceNails.readSource("src/logicsugar/LogicSugarSettings.java");
        check(SourceNails.methodBody(settings, "private static void build(").contains("addTutorialPrefs(table)"),
            "Standalone settings must register tutorial prefs");
        String mod = SourceNails.readSource("src/logicsugar/LogicSugarMod.java");
        check(SourceNails.methodBody(mod, "public void bekBuildSettings(").contains("addTutorialPrefs(table)"),
            "Neon aggregate settings must also register tutorial prefs");
    }



    private static void flagLayoutPreviewHasCleanQuotes(){
        TutorialCatalog.GuideEntry entry = TutorialCatalog.resolveByTopic("flaglayout");
        check(entry != null, "flaglayout guide entry missing");
        java.util.List<MiniBlockPreview.BlockRow> rows = MiniBlockPreview.parse(entry.exampleCode);
        check(rows.size() == 4, "flaglayout example should parse to 4 blocks, got " + rows.size());
        boolean sawCleanState = false;
        for(MiniBlockPreview.BlockRow row : rows){
            for(MiniBlockPreview.FieldChip chip : row.chips){
                check(!chip.value.contains("\\\""), "stray backslash quote in flaglayout preview: " + chip.value);
                if(chip.value.contains("\"state\"")) sawCleanState = true;
            }
        }
        check(sawCleanState, "flaglayout preview must render clean \"state\" without backslashes");
    }

    private static ExprStatement exprOf(String dest, String expr){
        ExprStatement st = new ExprStatement();
        st.dest = dest;
        st.expr = expr;
        return st;
    }

    private static void check(boolean cond, String msg){
        if(!cond) throw new AssertionError(msg);
    }
}

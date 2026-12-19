package logicsugar.assist.ts;

import arc.Core;
import arc.mock.MockFiles;
import arc.mock.MockSettings;
import arc.struct.Seq;
import arc.util.I18NBundle;
import logicsugar.LogicSugarMod;
import logicsugar.assist.SymbolRefactor;
import logicsugar.assist.autocomplete.BlockFieldValidator;
import logicsugar.assist.autocomplete.CaretContext;
import logicsugar.assist.autocomplete.CompletionEngine;
import logicsugar.assist.expr.ExprCompiler;
import logicsugar.assist.expr.ExprFoldHarness;
import mindustry.Vars;
import mindustry.core.ContentLoader;
import mindustry.ctype.ContentType;
import mindustry.graphics.CacheLayer;
import mindustry.logic.GlobalVars;
import mindustry.logic.LAssembler;
import mindustry.logic.LExecutor;
import mindustry.mod.DataPatcher;
import mindustry.mod.data.ContentAsset;

/** Exercise the actual v160 map content registry without starting a client or touching a save. */
public final class DataPatchContentTest{
    private static String status;

    public static void main(String[] args){
        Vars.headless = true;
        Core.bundle = I18NBundle.createEmptyBundle();
        Core.settings = new MockSettings();
        Core.files = new MockFiles();
        Vars.content = new ContentLoader();
        Vars.logicVars = new GlobalVars();
        CacheLayer.init();
        Vars.content.createBaseContent();
        Vars.logicVars.init();
        LogicSugarMod.registerStatements();

        check(TsCatalog.lookupContent("@copper") != null, "base catalog");
        DataPatcher patcher = new DataPatcher();
        try{
            patcher.apply(new Seq<>(), assets("ore"), false);
            status = Vars.logicVars.get("@status-dp-test-frost") == null
                ? "@dp-test-frost" : "@status-dp-test-frost";
            checkContent();
            checkCompletions();
            checkCompilation();
            // Switch directly to another map with the same number of entries per type.
            patcher.apply(new Seq<>(), assets("盐-2"), false);
            check(!TsCatalog.isKnownAtSymbol("@dp-test-ore"), "stale item after map change");
            check(TsCatalog.isSensorProperty("dp-test-盐-2"), "new item missing");
            checkSensor("vault1.dp-test-盐-2", "vault1 @dp-test-盐-2");
            checkSensor("vault1.@dp-test-盐-2", "vault1 @dp-test-盐-2");
            roundTrip("sensor n vault1 @dp-test-盐-2\nset kind @dp-test-盐-2");
        }finally{
            patcher.unapply(false);
        }
        check(TsCatalog.lookupContent("@dp-test-盐-2") == null, "stale catalog after reset");
        check(!TsCatalog.isSensorProperty(status), "stale status after reset");
        check(TsCompletionEngine.completeAtSymbols("@dp-test-", 0, 100).stream()
            .noneMatch(i -> i.label.startsWith("@dp-test-")), "stale completion");
        check(TsCatalog.lookupContent("@copper") != null, "base content lost");
        System.out.println("LogicSugar data patch content test passed.");
    }

    private static Seq<ContentAsset> assets(String item){
        return Seq.with(
            new ContentAsset("test-" + item + ".hjson", ContentType.item, "{name: \"测试矿石\"}"),
            new ContentAsset("test-brine.hjson", ContentType.liquid, "{}"),
            new ContentAsset("test-wall.hjson", ContentType.block, "{type: Wall}"),
            new ContentAsset("test-drone.hjson", ContentType.unit, "{type: flying}"),
            new ContentAsset("test-frost.hjson", ContentType.status, "{}"),
            new ContentAsset("test-dust.hjson", ContentType.weather, "{type: ParticleWeather}")
        );
    }

    private static void checkContent(){
        String[] symbols = {"@dp-test-ore", "@dp-test-brine", "@dp-test-wall", "@dp-test-drone",
            status, "@dp-test-dust"};
        String[] tags = {"item", "liquid", "wall", "unit", "status", "weather"};
        for(int i = 0; i < symbols.length; i++){
            String symbol = symbols[i];
            var entry = TsCatalog.lookupContent(symbol);
            check(entry != null && tags[i].equals(entry.typeTag), "incorrect catalog entry " + symbol);
            check(TsCatalog.isContentSensorOnly(symbol) == !tags[i].equals("weather"), "sensor " + symbol);
            check(BlockFieldValidator.validate(symbol, false, false, null, 0).severity
                == BlockFieldValidator.Severity.OK, "field rejected " + symbol);
            String program = compile("let value = " + symbol + ";", false, CodeLanguage.TS);
            var exec = new LExecutor();
            exec.load(LAssembler.assemble(program, false));
            for(int j = 0; j < exec.instructions.length; j++) exec.runOnce();
            var global = Vars.logicVars.get(symbol);
            check(global != null && global.objval != null && exec.optionalVar("value").objval == global.objval,
                "wrong game object for " + symbol + "\n" + program);
        }
        String invalid = status.startsWith("@status-") ? "@dp-test-frost" : "@status-dp-test-frost";
        check(!TsCatalog.isKnownAtSymbol(invalid), "status exposed under an invalid alias");
        check(BlockFieldValidator.validate(invalid, false, false, null, 0).severity
            == BlockFieldValidator.Severity.WARN, "bad status alias accepted");
    }

    private static void checkCompletions(){
        check(TsCompletionEngine.completeAtSymbols("@测试矿", 0, 20).stream()
            .anyMatch(i -> i.label.equals("@dp-test-ore")), "localized content completion");
        for(String target : new String[]{"vault1.dp-test-ore", "vault1.@dp-test-ore",
            "@unit." + status.substring(1), "@unit." + status}){
            String prefix = target.substring(0, target.indexOf("test-"));
            check(TsCompletionEngine.complete(prefix, prefix.length(), null, null, true).stream()
                .anyMatch(i -> i.apply(prefix, prefix.length()).text.equals(target)), "code completion " + prefix);
            var ctx = CaretContext.analyze(prefix, prefix.length(), true);
            check(CompletionEngine.complete(ctx, null, 0, false, true).stream()
                .anyMatch(i -> i.apply(prefix, prefix.length()).text.equals(target)), "field completion " + prefix);
        }
    }

    private static void checkSensor(String expression, String operands){
        var lines = ExprCompiler.compile("result", expression);
        check(lines.size() == 1 && lines.get(0).toText().equals("sensor result " + operands),
            "incorrect sensor " + expression + " -> " + lines);
    }

    private static void checkCompilation(){
        // Names copied from a different map must survive even when a shorter name exists here.
        roundTrip("set offMap @dp-test-ore-2\nsensor other vault1 @dp-test-ore-2");
        check(ExprCompiler.compile("x", "@dp-test-ore-2").get(0).toText().equals("set x @dp-test-ore-2"),
            "off-map item turned into subtraction");
        checkSensor("@dp-test-drone.health", "@dp-test-drone @health");
        checkSensor("@dp-test-wall.dp-test-ore", "@dp-test-wall @dp-test-ore");
        checkSensor("@unit." + status, "@unit " + status);
        String program = compile("let hp = @dp-test-drone.health;\nlet isDrone = @unit.type == @dp-test-drone;",
            false, CodeLanguage.TS);
        var exec = new LExecutor();
        exec.load(LAssembler.assemble(program, false));
        for(int j = 0; j < exec.instructions.length; j++) exec.runOnce();
        check(exec.optionalVar("hp").numval == Vars.content.unit("dp-test-drone").health, "unit health " + program);
        check(program.contains(" @dp-test-drone") && !program.contains("op sub"), "unit type comparison " + program);
        String chain = "sensor _0 vault1 @dp-test-ore\nop sub n _0 1";
        check(ExprFoldHarness.bodyOf(chain).equals("n = vault1.dp-test-ore - 1"), "sensor fold");
        check(ExprCompiler.compile("n", "vault1.dp-test-ore-1").get(1).toText().equals("op sub n _0 1"),
            "compact subtraction");
        check(SymbolRefactor.renameSymbol("x = vault1.dp-test-ore + ore", "ore", "n")
            .updatedSource().trim().equals("x = vault1.dp-test-ore + n"), "renamed content");
        roundTrip("sensor amount vault1 @dp-test-ore\nsensor volume tank1 @dp-test-brine\n"
            + "sensor payload @unit @dp-test-wall\nsensor drones @unit @dp-test-drone\n"
            + "sensor seconds @unit " + status + "\nsensor hp @dp-test-drone @health");
        String world = compile("status(false, " + status + ", @unit, 10);\n"
            + "let active = weathersense(@dp-test-dust);\nweatherset(@dp-test-dust, true);", true, CodeLanguage.TS);
        roundTrip("status false " + status + " @unit 10\nweathersense active @dp-test-dust\n"
            + "weatherset @dp-test-dust true", true);
        check(world.contains("status false " + status + " @unit 10")
            && world.contains("weathersense active @dp-test-dust")
            && world.contains("weatherset @dp-test-dust true"), world);
    }

    private static void roundTrip(String mlog){
        roundTrip(mlog, false);
    }

    private static void roundTrip(String mlog, boolean privileged){
        for(CodeLanguage language : CodeLanguage.values()){
            String code = TsBridge.sugarToCode(mlog, privileged, language).tsCode;
            check(!code.contains("__raw("), "DP code degraded to raw instructions " + code);
            String result = compile(code, privileged, language);
            for(String line : mlog.split("\n")){
                check(result.contains(line), language + " lost " + line + "\n" + code + "\n" + result);
            }
        }
    }

    private static String compile(String code, boolean privileged, CodeLanguage language){
        var result = TsBridge.compile(code, TsDiagnosticsEngine.AnalysisContext.simple(privileged, language),
            TsDiagnosticsEngine.CompileContext.defaults(privileged, false));
        check(result.canSave(), code + "\n" + result.allDiagnostics + "\n" + result.sugarCode);
        return result.compiledMlog;
    }

    private static void check(boolean ok, String message){
        if(!ok) throw new AssertionError(message);
    }
}

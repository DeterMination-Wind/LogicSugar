package logicsugar.assist.ts;

import logicsugar.assist.LiteralParse;
import logicsugar.assist.expr.SugarConstants;
import arc.Core;
import mindustry.Vars;
import mindustry.core.ContentLoader;
import mindustry.ctype.ContentType;
import mindustry.ctype.UnlockableContent;
import mindustry.logic.ConditionOp;
import mindustry.logic.CutsceneAction;
import mindustry.logic.FetchType;
import mindustry.logic.LAccess;
import mindustry.logic.LMarkerControl;
import mindustry.logic.LStatements;
import mindustry.logic.LUnitControl;
import mindustry.logic.LLocate;
import mindustry.logic.LogicOp;
import mindustry.logic.LogicRule;
import mindustry.logic.MessageType;
import mindustry.logic.RadarSort;
import mindustry.logic.RadarTarget;
import mindustry.logic.TileLayer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Unified read-only metadata catalog shared across compiler, diagnostics, completion engine,
 * and syntax highlighter. Keeps exact Mindustry & LogicSugar source names (no camelCase drift).
 */
public final class TsCatalog{
    public enum CommandCategory{
        IO,
        BLOCK,
        OPERATION,
        CONTROL,
        UNIT,
        WORLD,
        SUGAR,
        DATA
    }

    public static final class SubcommandSpec{
        public final String name;
        public final String[] inParams;
        public final String[] outParams;
        public final String detail;
        public final boolean privileged;

        public SubcommandSpec(String name, String[] inParams, String[] outParams, String detail, boolean privileged){
            this.name = name;
            this.inParams = inParams;
            this.outParams = outParams;
            this.detail = detail;
            this.privileged = privileged;
        }

        public String signature(){
            StringBuilder sb = new StringBuilder("(");
            for(int i = 0; i < inParams.length; i++){
                if(i > 0) sb.append(", ");
                sb.append(inParams[i]);
            }
            sb.append(")");
            if(outParams.length == 1){
                sb.append(": ").append(outParams[0]);
            }else if(outParams.length > 1){
                sb.append(": [");
                for(int i = 0; i < outParams.length; i++){
                    if(i > 0) sb.append(", ");
                    sb.append(outParams[i]);
                }
                sb.append("]");
            }
            return sb.toString();
        }
    }

    public static final class FunctionSpec{
        public final String name;
        public final String[] inParams;
        public final String[] outParams;
        public final String detail;
        public final CommandCategory category;
        public final boolean privileged;

        public FunctionSpec(String name, String[] inParams, String[] outParams, String detail,
                            CommandCategory category, boolean privileged){
            this.name = name;
            this.inParams = inParams;
            this.outParams = outParams;
            this.detail = detail;
            this.category = category;
            this.privileged = privileged;
        }

        public String signature(){
            StringBuilder sb = new StringBuilder("(");
            for(int i = 0; i < inParams.length; i++){
                if(i > 0) sb.append(", ");
                sb.append(inParams[i]);
            }
            sb.append(")");
            return sb.toString();
        }
    }

    private static final String[] EMPTY = new String[0];

    public static final Set<String> KEYWORDS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "let", "const", "var", "function", "return",
        "if", "else", "while", "for", "of",
        "switch", "case", "default", "break", "continue", "goto",
        "type", "as"
    )));

    public static final Set<String> TYPE_KEYWORDS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "number", "string", "boolean", "void", "any",
        "building", "unit", "content", "team", "color",
        "Building", "Unit", "UnitType", "Block", "Item", "Liquid", "Content", "Team", "Color", "Tile"
    )));

    public static final List<String> CANONICAL_TYPES = Collections.unmodifiableList(Arrays.asList(
        "Unit", "Building", "UnitType", "Block", "Item", "Liquid", "Team", "Color", "Content", "Tile",
        "number", "string", "boolean", "void", "any", "unit", "building", "content", "team", "color"
    ));

    /** Top-level namespaces that accept dot-dispatched Mindustry subcommands. */
    public static final Map<String, Map<String, SubcommandSpec>> NAMESPACES = new LinkedHashMap<>();

    /** Top-level flat Mindustry / LogicSugar functions. */
    public static final Map<String, FunctionSpec> FUNCTIONS = new LinkedHashMap<>();

    /** Math.* functions mapped to Mindustry LogicOp / ExprIntrinsics. */
    public static final Map<String, SubcommandSpec> MATH_FUNCTIONS = new LinkedHashMap<>();

    /** Built-in @ global variables (readonly unless @counter). */
    public static final Set<String> BUILTIN_AT_VARS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "@this", "@thisx", "@thisy", "@ipt", "@counter", "@links",
        "@unit", "@time", "@tick", "@second", "@minute",
        "@waveNumber", "@waveTime", "@mapw", "@maph",
        "@wait", "@server", "@client", "@clientLocale", "@clientUnit", "@clientName", "@clientTeam", "@clientMobile",
        "@ctrlProcessor", "@ctrlPlayer", "@ctrlCommand",
        "@itemCount", "@liquidCount", "@unitCount", "@blockCount",
        "@solid", "@air", "@derelict", "@sharded", "@crux", "@malis", "@green", "@blue", "@neoplastic",
        "@copper", "@lead", "@metaglass", "@graphite", "@sand", "@coal", "@titanium", "@thorium",
        "@scrap", "@silicon", "@plastanium", "@phase-fabric", "@surge-alloy", "@spore-pod",
        "@blast-compound", "@pyratite", "@beryllium", "@tungsten", "@oxide", "@carbide",
        "@water", "@slag", "@oil", "@cryofluid", "@neoplasm", "@arkycite", "@gallium", "@ozone", "@hydrogen", "@nitrogen", "@cyanogen",
        "@dagger", "@mace", "@fortress", "@scepter", "@reign", "@nova", "@pulsar", "@quasar", "@vela", "@corvus",
        "@crawler", "@atrax", "@spiroct", "@arkyid", "@toxopid",
        "@flare", "@horizon", "@zenith", "@antumbra", "@eclipse",
        "@mono", "@poly", "@mega", "@quad", "@oct",
        "@risso", "@minke", "@bryde", "@sei", "@omura",
        "@retusa", "@oxynoe", "@cyerce", "@aegires", "@navanax",
        "@alpha", "@beta", "@gamma",
        "@stell", "@locus", "@precept", "@vanquish", "@conquer",
        "@merui", "@cleroi", "@anthicus", "@tecta", "@collaris",
        "@elude", "@avert", "@obviate", "@quell", "@disrupt",
        "@evoke", "@incite", "@emanate"
    )));

    /** Data structure declaration keywords/factories in LogicSugar. */
    public static final Set<String> DATA_TYPES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "array", "span", "record", "unitpool", "flaglayout", "stack", "queue", "deque", "list", "heap", "map", "uset", "bitset", "chain"
    )));

    /** Reserved LogicSugar prefixes that user variables must not start with. */
    public static final String RESERVED_PREFIX = "__ls_";

    /** All LAccess sensor property names (populated lazily from Mindustry LAccess.all). */
    private static List<String> sensorProps;
    private static Set<String> sensorPropSet;
    private static List<String> compileConstants;
    private static volatile ContentCache cachedContent;

    public static final class ContentEntry{
        public final String atName;
        public final String typeTag;
        public final String localizedName;
        public final String categoryZh;

        public ContentEntry(String atName, String typeTag, String localizedName, String categoryZh){
            this.atName = atName;
            this.typeTag = typeTag;
            this.localizedName = localizedName == null ? "" : localizedName;
            this.categoryZh = categoryZh == null ? "" : categoryZh;
        }

        // Unit/building payloads accept unit and block content. Units can also sense status duration.
        public boolean isPatchSensor(){
            return isDataPatchName(atName) && !"weather".equals(typeTag);
        }
    }

    static{
        initFunctions();
        initNamespaces();
        initMath();
    }

    private TsCatalog(){}

    private static void fn(String name, String[] in, String[] out, String detail,
                           CommandCategory cat, boolean priv){
        FUNCTIONS.put(name, new FunctionSpec(name, in, out, detail, cat, priv));
    }

    private static void initFunctions(){
        // Standard Mindustry I/O & Blocks (exact source opcode names)
        fn("read", new String[]{"cell", "position"}, new String[]{"output"}, "Read number from memory cell/bank", CommandCategory.IO, false);
        fn("write", new String[]{"input", "cell", "position"}, EMPTY, "Write number to memory cell/bank", CommandCategory.IO, false);
        fn("print", new String[]{"value"}, EMPTY, "Append value to print buffer", CommandCategory.IO, false);
        fn("printchar", new String[]{"value"}, EMPTY, "Append unicode character to print buffer", CommandCategory.IO, false);
        fn("format", new String[]{"value"}, EMPTY, "Replace next {0}..{9} placeholder in print buffer", CommandCategory.IO, false);
        fn("printflush", new String[]{"to"}, EMPTY, "Flush print buffer to message block", CommandCategory.IO, false);
        fn("drawflush", new String[]{"to"}, EMPTY, "Flush draw buffer to logic display", CommandCategory.IO, false);
        fn("getlink", new String[]{"id"}, new String[]{"output"}, "Get linked building by index (0..@links-1)", CommandCategory.BLOCK, false);
        fn("sensor", new String[]{"from", "property"}, new String[]{"output"}, "Sense @property of building or unit", CommandCategory.BLOCK, false);
        fn("radar", new String[]{"from", "target1", "target2", "target3", "sort", "sortOrder"}, new String[]{"output"}, "Locate unit from turret/building radar", CommandCategory.BLOCK, false);
        fn("packcolor", new String[]{"r", "g", "b", "a"}, new String[]{"output"}, "Pack RGBA (0..1) into packed color", CommandCategory.OPERATION, false);
        fn("unpackcolor", new String[]{"value"}, new String[]{"r", "g", "b", "a"}, "Unpack packed color into [r, g, b, a]", CommandCategory.OPERATION, false);
        fn("wait", new String[]{"seconds"}, EMPTY, "Pause execution for seconds", CommandCategory.CONTROL, false);
        fn("stop", EMPTY, EMPTY, "Halt processor execution", CommandCategory.CONTROL, false);
        fn("end", EMPTY, EMPTY, "Jump back to instruction 0", CommandCategory.CONTROL, false);
        fn("jump", new String[]{"label", "condition?"}, EMPTY, "Jump to label (unconditional or when condition is true)", CommandCategory.CONTROL, false);
        fn("noop", EMPTY, EMPTY, "No operation", CommandCategory.CONTROL, false);
        fn("ubind", new String[]{"type"}, EMPTY, "Bind next unit of type to @unit", CommandCategory.UNIT, false);
        fn("uradar", new String[]{"target1", "target2", "target3", "sort", "sortOrder"}, new String[]{"output"}, "Locate unit from @unit radar", CommandCategory.UNIT, false);

        // LogicSugar extensions (exact source names)
        fn("unitbind", new String[]{"type", "mode?"}, new String[]{"unit"}, "Persistently claim one free unit of type", CommandCategory.SUGAR, false);
        fn("unitnext", new String[]{"type", "mode?"}, new String[]{"unit"}, "Claim next free unit of type", CommandCategory.SUGAR, false);
        fn("unitfor", new String[]{"count", "type", "mode?"}, new String[]{"unit"}, "Iterate & claim up to count free units", CommandCategory.SUGAR, false);
        fn("unitfree", new String[]{"unit"}, EMPTY, "Release claimed unit flag", CommandCategory.SUGAR, false);
        fn("printfmt", new String[]{"template"}, EMPTY, "LogicSugar interpolated print template", CommandCategory.SUGAR, false);

        // Privileged world commands (exact source names)
        fn("spawn", new String[]{"type", "x", "y", "rotation", "team"}, new String[]{"unit"}, "Spawn unit (world processor)", CommandCategory.WORLD, true);
        fn("status", new String[]{"clear", "status", "unit", "duration"}, EMPTY, "Apply or clear status effect (world)", CommandCategory.WORLD, true);
        fn("weathersense", new String[]{"weather"}, new String[]{"output"}, "Check if weather is active (world)", CommandCategory.WORLD, true);
        fn("weatherset", new String[]{"weather", "state"}, EMPTY, "Enable/disable weather (world)", CommandCategory.WORLD, true);
        fn("spawnwave", new String[]{"x", "y", "natural"}, EMPTY, "Spawn enemy wave (world)", CommandCategory.WORLD, true);
        fn("effect", new String[]{"type", "x", "y", "scale", "color", "data"}, EMPTY, "Spawn visual effect (world)", CommandCategory.WORLD, true);
        fn("explosion", new String[]{"team", "x", "y", "radius", "damage", "air", "ground", "pierce", "effect"}, EMPTY, "Create explosion (world)", CommandCategory.WORLD, true);
        fn("setrate", new String[]{"ipt"}, EMPTY, "Set processor instructions per tick (world)", CommandCategory.WORLD, true);
        fn("sync", new String[]{"variable"}, EMPTY, "Sync variable across network (world)", CommandCategory.WORLD, true);
        fn("getflag", new String[]{"flag"}, new String[]{"output"}, "Read global string flag (world)", CommandCategory.WORLD, true);
        fn("setflag", new String[]{"flag", "value"}, EMPTY, "Write global string flag (world)", CommandCategory.WORLD, true);
        fn("setprop", new String[]{"property", "target", "value"}, EMPTY, "Set property on unit/building (world)", CommandCategory.WORLD, true);
        fn("playsound", new String[]{"positional", "sound", "volume", "pitch", "panOrX", "y", "limit"}, EMPTY, "Play sound effect (world)", CommandCategory.WORLD, true);
        fn("makemarker", new String[]{"type", "id", "x", "y", "replace"}, EMPTY, "Create world marker (world)", CommandCategory.WORLD, true);
        fn("localeprint", new String[]{"property"}, EMPTY, "Print localized bundle property (world)", CommandCategory.WORLD, true);

        // Lossless passthrough helpers
        fn("__debug", new String[]{"line"}, EMPTY, "MDT debug line passthrough", CommandCategory.SUGAR, false);
        fn("__raw", new String[]{"mlogLine"}, EMPTY, "Raw mlog statement passthrough", CommandCategory.SUGAR, false);
        fn("array", new String[]{"mem", "base", "size"}, new String[]{"any"}, "Declare 1D array in memory block", CommandCategory.SUGAR, false);
        fn("matrix", new String[]{"mem", "base", "rows", "cols"}, new String[]{"any"}, "Declare 2D matrix in memory block", CommandCategory.SUGAR, false);
        fn("stack", new String[]{"mem", "base", "capacity"}, new String[]{"any"}, "Declare stack in memory block", CommandCategory.SUGAR, false);
        fn("queue", new String[]{"mem", "base", "capacity"}, new String[]{"any"}, "Declare queue in memory block", CommandCategory.SUGAR, false);
        fn("deque", new String[]{"mem", "base", "capacity"}, new String[]{"any"}, "Declare deque in memory block", CommandCategory.SUGAR, false);
        fn("bitset", new String[]{"mem", "base", "words"}, new String[]{"any"}, "Declare bitset in memory block", CommandCategory.SUGAR, false);
        fn("map", new String[]{"mem", "base", "buckets"}, new String[]{"any"}, "Declare hash map in memory block", CommandCategory.SUGAR, false);
        fn("uset", new String[]{"mem", "base", "buckets"}, new String[]{"any"}, "Declare unordered set in memory block", CommandCategory.SUGAR, false);
        fn("list", new String[]{"mem", "base", "capacity"}, new String[]{"any"}, "Declare vector list in memory block", CommandCategory.SUGAR, false);
        fn("heap", new String[]{"mem", "base", "capacity"}, new String[]{"any"}, "Declare min-heap in memory block", CommandCategory.SUGAR, false);
        fn("chain", new String[]{"mem", "base", "capacity"}, new String[]{"any"}, "Declare linked chain in memory block", CommandCategory.SUGAR, false);
        fn("span", new String[]{"expr"}, new String[]{"any"}, "Combine multiple memory blocks into one span", CommandCategory.SUGAR, false);
        fn("record", new String[]{"fields"}, new String[]{"any"}, "Declare compile-time record struct", CommandCategory.SUGAR, false);
        fn("unitpool", new String[]{"size"}, new String[]{"unitpool"}, "Declare unit/value register pool (optional: \"unit\"|\"value\", \"raw\"|\"bounds\", \"sub\"|\"inline\")", CommandCategory.SUGAR, false);
        fn("flaglayout", new String[]{"spec"}, new String[]{"flaglayout"}, "Declare 53-bit binary or 15-digit decimal @flag bitfield layout", CommandCategory.SUGAR, false);
        fn("arrayinit", new String[]{"arr", "values"}, EMPTY, "Initialize array with literal values", CommandCategory.SUGAR, false);
        fn("workers", new String[]{"procs"}, new String[]{"any"}, "Declare worker processor pool", CommandCategory.SUGAR, false);
        fn("shared", EMPTY, new String[]{"any"}, "Declare shared variable across processors", CommandCategory.SUGAR, false);
        fn("asynccall", new String[]{"fn"}, EMPTY, "Start async offload function call", CommandCategory.SUGAR, false);
        fn("__await", new String[]{"fn"}, new String[]{"any"}, "Wait for async offload function result", CommandCategory.SUGAR, false);
    }

    private static void sub(Map<String, SubcommandSpec> map, String name, String[] in, String[] out, String detail, boolean priv){
        map.put(name, new SubcommandSpec(name, in, out, detail, priv));
    }

    private static void initNamespaces(){
        // draw.<GraphicsType> (exact Mindustry GraphicsType enum names)
        Map<String, SubcommandSpec> draw = new LinkedHashMap<>();
        sub(draw, "clear", new String[]{"r", "g", "b"}, EMPTY, "Clear display with RGB", false);
        sub(draw, "color", new String[]{"r", "g", "b", "a"}, EMPTY, "Set draw color RGBA (0..255)", false);
        sub(draw, "col", new String[]{"color"}, EMPTY, "Set packed draw color", false);
        sub(draw, "stroke", new String[]{"width"}, EMPTY, "Set line stroke width", false);
        sub(draw, "line", new String[]{"x", "y", "x2", "y2"}, EMPTY, "Draw line", false);
        sub(draw, "rect", new String[]{"x", "y", "width", "height"}, EMPTY, "Draw filled rectangle", false);
        sub(draw, "lineRect", new String[]{"x", "y", "width", "height"}, EMPTY, "Draw rectangle outline", false);
        sub(draw, "poly", new String[]{"x", "y", "sides", "radius", "rotation"}, EMPTY, "Draw filled polygon", false);
        sub(draw, "linePoly", new String[]{"x", "y", "sides", "radius", "rotation"}, EMPTY, "Draw polygon outline", false);
        sub(draw, "triangle", new String[]{"x", "y", "x2", "y2", "x3", "y3"}, EMPTY, "Draw filled triangle", false);
        sub(draw, "image", new String[]{"x", "y", "image", "size", "rotation"}, EMPTY, "Draw content sprite", false);
        sub(draw, "print", new String[]{"x", "y", "align"}, EMPTY, "Draw print buffer text at (x, y)", false);
        sub(draw, "translate", new String[]{"x", "y"}, EMPTY, "Translate draw matrix", false);
        sub(draw, "scale", new String[]{"x", "y"}, EMPTY, "Scale draw matrix", false);
        sub(draw, "rotate", new String[]{"angle"}, EMPTY, "Rotate draw matrix", false);
        sub(draw, "reset", EMPTY, EMPTY, "Reset draw transform", false);
        NAMESPACES.put("draw", Collections.unmodifiableMap(draw));

        // control.<LAccess> (exact Mindustry ControlStatement controllable LAccess names)
        Map<String, SubcommandSpec> control = new LinkedHashMap<>();
        sub(control, "enabled", new String[]{"building", "value"}, EMPTY, "Enable or disable building", false);
        sub(control, "shoot", new String[]{"building", "x", "y", "shoot"}, EMPTY, "Aim and shoot at coordinates", false);
        sub(control, "shootp", new String[]{"building", "unit", "shoot"}, EMPTY, "Aim and shoot with lead at unit", false);
        sub(control, "config", new String[]{"building", "value"}, EMPTY, "Configure building (item/liquid/etc)", false);
        sub(control, "color", new String[]{"building", "color"}, EMPTY, "Set illuminator/block color", false);
        NAMESPACES.put("control", Collections.unmodifiableMap(control));

        // ucontrol.<LUnitControl> (exact Mindustry LUnitControl enum names)
        Map<String, SubcommandSpec> ucontrol = new LinkedHashMap<>();
        sub(ucontrol, "idle", EMPTY, EMPTY, "Stop moving but keep current action", false);
        sub(ucontrol, "stop", EMPTY, EMPTY, "Stop moving, mining, building, shooting", false);
        sub(ucontrol, "move", new String[]{"x", "y"}, EMPTY, "Move to exact coordinates", false);
        sub(ucontrol, "approach", new String[]{"x", "y", "radius"}, EMPTY, "Approach within radius of coordinates", false);
        sub(ucontrol, "pathfind", new String[]{"x", "y"}, EMPTY, "Pathfind to coordinates", false);
        sub(ucontrol, "autoPathfind", EMPTY, EMPTY, "Pathfind to nearest enemy target", false);
        sub(ucontrol, "boost", new String[]{"enable"}, EMPTY, "Toggle unit boost", false);
        sub(ucontrol, "target", new String[]{"x", "y", "shoot"}, EMPTY, "Target coordinates", false);
        sub(ucontrol, "targetp", new String[]{"unit", "shoot"}, EMPTY, "Target unit with velocity prediction", false);
        sub(ucontrol, "itemDrop", new String[]{"to", "amount"}, EMPTY, "Drop items into building", false);
        sub(ucontrol, "itemTake", new String[]{"from", "item", "amount"}, EMPTY, "Take items from building", false);
        sub(ucontrol, "payDrop", EMPTY, EMPTY, "Drop current payload", false);
        sub(ucontrol, "payTake", new String[]{"takeUnits"}, EMPTY, "Pick up block or unit payload", false);
        sub(ucontrol, "payEnter", EMPTY, EMPTY, "Enter payload block below unit", false);
        sub(ucontrol, "mine", new String[]{"x", "y"}, EMPTY, "Mine ore at tile (x, y)", false);
        sub(ucontrol, "flag", new String[]{"value"}, EMPTY, "Set numeric flag on @unit", false);
        sub(ucontrol, "build", new String[]{"x", "y", "block", "rotation", "config"}, EMPTY, "Build block at (x, y)", false);
        sub(ucontrol, "getBlock", new String[]{"x", "y"}, new String[]{"type", "building", "floor"}, "Inspect block & floor at (x, y)", false);
        sub(ucontrol, "within", new String[]{"x", "y", "radius"}, new String[]{"result"}, "Check if @unit is within radius", false);
        sub(ucontrol, "unbind", EMPTY, EMPTY, "Release @unit AI control", false);
        NAMESPACES.put("ucontrol", Collections.unmodifiableMap(ucontrol));

        // ulocate.<LLocate> (exact Mindustry LLocate enum names)
        Map<String, SubcommandSpec> ulocate = new LinkedHashMap<>();
        sub(ulocate, "ore", new String[]{"ore"}, new String[]{"outx", "outy", "found"}, "Locate ore tile", false);
        sub(ulocate, "building", new String[]{"group", "enemy"}, new String[]{"outx", "outy", "found", "building"}, "Locate building by BlockFlag group", false);
        sub(ulocate, "spawn", EMPTY, new String[]{"outx", "outy", "found", "building"}, "Locate enemy spawn", false);
        sub(ulocate, "damaged", EMPTY, new String[]{"outx", "outy", "found", "building"}, "Locate damaged allied building", false);
        NAMESPACES.put("ulocate", Collections.unmodifiableMap(ulocate));

        // lookup.<ContentType>
        Map<String, SubcommandSpec> lookup = new LinkedHashMap<>();
        sub(lookup, "block", new String[]{"id"}, new String[]{"output"}, "Lookup block content by numeric ID", false);
        sub(lookup, "unit", new String[]{"id"}, new String[]{"output"}, "Lookup unit content by numeric ID", false);
        sub(lookup, "item", new String[]{"id"}, new String[]{"output"}, "Lookup item content by numeric ID", false);
        sub(lookup, "liquid", new String[]{"id"}, new String[]{"output"}, "Lookup liquid content by numeric ID", false);
        NAMESPACES.put("lookup", Collections.unmodifiableMap(lookup));

        // Privileged namespaces: getblock, setblock, setrule, message, cutscene, fetch, setmarker
        Map<String, SubcommandSpec> getblock = new LinkedHashMap<>();
        for(TileLayer layer : TileLayer.all){
            sub(getblock, layer.name(), new String[]{"x", "y"}, new String[]{"output"}, "Get tile " + layer.name() + " (world)", true);
        }
        NAMESPACES.put("getblock", Collections.unmodifiableMap(getblock));

        Map<String, SubcommandSpec> setblock = new LinkedHashMap<>();
        for(TileLayer layer : TileLayer.all){
            sub(setblock, layer.name(), new String[]{"block", "x", "y", "team", "rotation"}, EMPTY, "Set tile " + layer.name() + " (world)", true);
        }
        NAMESPACES.put("setblock", Collections.unmodifiableMap(setblock));

        Map<String, SubcommandSpec> setrule = new LinkedHashMap<>();
        for(LogicRule rule : LogicRule.all){
            sub(setrule, rule.name(), new String[]{"value", "p1", "p2", "p3", "p4"}, EMPTY, "Set world rule " + rule.name(), true);
        }
        NAMESPACES.put("setrule", Collections.unmodifiableMap(setrule));

        Map<String, SubcommandSpec> message = new LinkedHashMap<>();
        for(MessageType mt : MessageType.all){
            sub(message, mt.name(), new String[]{"duration", "outSuccess"}, EMPTY, "Display " + mt.name() + " message (world)", true);
        }
        NAMESPACES.put("message", Collections.unmodifiableMap(message));

        Map<String, SubcommandSpec> cutscene = new LinkedHashMap<>();
        for(CutsceneAction act : CutsceneAction.all){
            sub(cutscene, act.name(), new String[]{"p1", "p2", "p3", "p4"}, EMPTY, "Cutscene " + act.name() + " (world)", true);
        }
        NAMESPACES.put("cutscene", Collections.unmodifiableMap(cutscene));

        Map<String, SubcommandSpec> fetch = new LinkedHashMap<>();
        for(FetchType ft : FetchType.all){
            sub(fetch, ft.name(), new String[]{"team", "index", "extra"}, new String[]{"output"}, "Fetch " + ft.name() + " (world)", true);
        }
        NAMESPACES.put("fetch", Collections.unmodifiableMap(fetch));

        Map<String, SubcommandSpec> setmarker = new LinkedHashMap<>();
        for(LMarkerControl mc : LMarkerControl.all){
            sub(setmarker, mc.name(), new String[]{"id", "p1", "p2", "p3"}, EMPTY, "Control world marker " + mc.name(), true);
        }
        NAMESPACES.put("setmarker", Collections.unmodifiableMap(setmarker));
    }

    private static void initMath(){
        sub(MATH_FUNCTIONS, "max", new String[]{"a", "b"}, new String[]{"number"}, "Maximum of a and b", false);
        sub(MATH_FUNCTIONS, "min", new String[]{"a", "b"}, new String[]{"number"}, "Minimum of a and b", false);
        sub(MATH_FUNCTIONS, "abs", new String[]{"x"}, new String[]{"number"}, "Absolute value", false);
        sub(MATH_FUNCTIONS, "floor", new String[]{"x"}, new String[]{"number"}, "Round down to integer", false);
        sub(MATH_FUNCTIONS, "ceil", new String[]{"x"}, new String[]{"number"}, "Round up to integer", false);
        sub(MATH_FUNCTIONS, "round", new String[]{"x"}, new String[]{"number"}, "Round to nearest integer", false);
        sub(MATH_FUNCTIONS, "sqrt", new String[]{"x"}, new String[]{"number"}, "Square root", false);
        sub(MATH_FUNCTIONS, "pow", new String[]{"a", "b"}, new String[]{"number"}, "Power a ** b", false);
        sub(MATH_FUNCTIONS, "sin", new String[]{"deg"}, new String[]{"number"}, "Sine (Mindustry degrees)", false);
        sub(MATH_FUNCTIONS, "cos", new String[]{"deg"}, new String[]{"number"}, "Cosine (Mindustry degrees)", false);
        sub(MATH_FUNCTIONS, "tan", new String[]{"deg"}, new String[]{"number"}, "Tangent (Mindustry degrees)", false);
        sub(MATH_FUNCTIONS, "asin", new String[]{"x"}, new String[]{"number"}, "Arcsine (degrees)", false);
        sub(MATH_FUNCTIONS, "acos", new String[]{"x"}, new String[]{"number"}, "Arccosine (degrees)", false);
        sub(MATH_FUNCTIONS, "atan", new String[]{"x"}, new String[]{"number"}, "Arctangent (degrees)", false);
        sub(MATH_FUNCTIONS, "log", new String[]{"x"}, new String[]{"number"}, "Natural logarithm", false);
        sub(MATH_FUNCTIONS, "log10", new String[]{"x"}, new String[]{"number"}, "Base-10 logarithm", false);
        sub(MATH_FUNCTIONS, "random", new String[]{"max"}, new String[]{"number"}, "Random number in [0, max)", false);
        sub(MATH_FUNCTIONS, "sign", new String[]{"x"}, new String[]{"number"}, "Sign (-1, 0, 1)", false);
        sub(MATH_FUNCTIONS, "len", new String[]{"x", "y"}, new String[]{"number"}, "Vector length sqrt(x^2 + y^2)", false);
        sub(MATH_FUNCTIONS, "angle", new String[]{"x", "y"}, new String[]{"number"}, "Vector angle in degrees", false);
        sub(MATH_FUNCTIONS, "angleDiff", new String[]{"a", "b"}, new String[]{"number"}, "Shortest angle difference", false);
        sub(MATH_FUNCTIONS, "noise", new String[]{"x", "y"}, new String[]{"number"}, "2D simplex noise", false);
        sub(MATH_FUNCTIONS, "emod", new String[]{"a", "b"}, new String[]{"number"}, "Euclidean modulo (a %% b, always non-negative)", false);
        sub(MATH_FUNCTIONS, "idiv", new String[]{"a", "b"}, new String[]{"number"}, "Integer floor division (a // b)", false);
        sub(MATH_FUNCTIONS, "logn", new String[]{"x", "base"}, new String[]{"number"}, "Logarithm of x to base", false);
    }

    public static List<String> sensorProperties(){
        if(sensorProps == null){
            List<String> list = new ArrayList<>();
            Set<String> set = new HashSet<>();
            for(LAccess a : LAccess.all){
                String name = a.name();
                if(set.add(name)) list.add(name);
            }
            sensorProps = Collections.unmodifiableList(list);
            sensorPropSet = Collections.unmodifiableSet(set);
        }
        return sensorProps;
    }

    private static final Set<String> VANILLA_CONTENT_SENSORS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "copper", "lead", "metaglass", "graphite", "sand", "coal", "titanium", "thorium",
        "scrap", "silicon", "plastanium", "phase-fabric", "surge-alloy", "spore-pod",
        "blast-compound", "pyratite", "beryllium", "tungsten", "oxide", "carbide",
        "fissile-matter", "dormant-cyst",
        "water", "slag", "oil", "cryofluid", "neoplasm", "arkycite", "gallium",
        "nitrogen", "cyanogen", "ozone", "hydrogen"
    )));

    /** A content operand for sensor, distinct from a built-in LAccess enum. */
    public static boolean isContentSensorOnly(String name){
        if(sensorPropSet == null) sensorProperties();
        if(name == null) return false;
        String clean = name.startsWith("@") ? name.substring(1) : name;
        if(sensorPropSet.contains(clean)) return false;
        return isSensorProperty(clean);
    }

    public static boolean isSensorProperty(String name){
        if(sensorPropSet == null) sensorProperties();
        if(name == null) return false;
        String clean = name.startsWith("@") ? name.substring(1) : name;
        if(sensorPropSet.contains(clean)) return true;
        if(isDataPatchName(clean)){
            ContentEntry entry = lookupContent(clean);
            return entry != null && entry.isPatchSensor();
        }
        if(VANILLA_CONTENT_SENSORS.contains(clean)) return true;
        try{
            if(Vars.content != null){
                if(Vars.content.getByName(ContentType.item, clean) != null) return true;
                if(Vars.content.getByName(ContentType.liquid, clean) != null) return true;
            }
        }catch(Throwable ignored){
        }
        return false;
    }

    public static List<String> compileConstants(){
        if(compileConstants == null){
            List<String> list = new ArrayList<>(SugarConstants.names());
            Collections.sort(list);
            compileConstants = Collections.unmodifiableList(list);
        }
        return compileConstants;
    }

    /** Returns true if the given @-prefixed token is a known built-in variable, sensor, or constant. */
    public static boolean isKnownAtSymbol(String atName){
        if(atName == null || !atName.startsWith("@")) return false;
        if(BUILTIN_AT_VARS.contains(atName)) return true;
        if(isSensorProperty(atName)) return true;
        if(SugarConstants.isReserved(atName) && SugarConstants.value(atName) != null) return true;
        if(lookupContent(atName) != null) return true;
        try{
            if(Vars.logicVars != null && Vars.logicVars.get(atName) != null) return true;
        }catch(Throwable ignored){
        }
        return false;
    }

    /** Current map content, indexed by mlog name (including the status- namespace). */
    public static List<ContentEntry> allContentEntries(){
        ContentCache cache = contentCache();
        return cache == null ? Collections.emptyList() : cache.entries;
    }

    public static List<ContentEntry> patchSensors(){
        ContentCache cache = contentCache();
        return cache == null ? Collections.emptyList() : cache.patchSensors;
    }

    public static ContentEntry lookupContent(String nameOrAt){
        if(nameOrAt == null || nameOrAt.isEmpty()) return null;
        ContentCache cache = contentCache();
        if(cache == null) return null;
        return cache.byName.get(nameOrAt.startsWith("@") ? nameOrAt.substring(1) : nameOrAt);
    }

    public static boolean isDataPatchName(String name){
        return name != null && hasPatchPrefix(name, name.startsWith("@") ? 1 : 0);
    }

    private static boolean hasPatchPrefix(String source, int pos){
        return source.startsWith("dp-", pos) || source.startsWith("status-dp-", pos);
    }

    /** Shared by Expr and code view. Bare names are only valid as live sensor members.
     * Explicit constants stay intact even when editing a program outside its original map. */
    public static int dataPatchEnd(String source, int start){
        int end = LiteralParse.dataPatchNameEnd(source, start);
        if(end == start) return start;
        // An explicit constant copied from another map must not become subtraction just
        // because this map happens to register a shorter name.
        if(source.charAt(start) == '@') return end;
        // Only bare members allow compact numeric subtraction. Prefer the longest match.
        int candidate = end;
        while(candidate > start){
            ContentEntry entry = lookupContent(source.substring(start, candidate));
            if(entry != null) return entry.isPatchSensor() ? candidate : start;
            int beforeDigits = candidate;
            while(beforeDigits > start && Character.isDigit(source.charAt(beforeDigits - 1))) beforeDigits--;
            if(beforeDigits == candidate || beforeDigits <= start || source.charAt(beforeDigits - 1) != '-') break;
            candidate = beforeDigits - 1;
        }
        return start;
    }

    private static String bundleContentName(String bundlePrefix, String name, String fallback){
        try{
            if(Core.bundle != null && name != null && !name.isEmpty()){
                String v = Core.bundle.getOrNull(bundlePrefix + "." + name + ".name");
                if(v != null && !v.isEmpty()) return v;
            }
        }catch(Throwable ignored){
        }
        return fallback == null ? "" : fallback;
    }

    private static final ContentType[] CATALOG_TYPES = {
        ContentType.item, ContentType.liquid, ContentType.unit, ContentType.block,
        ContentType.status, ContentType.weather
    };

    private static ContentCache contentCache(){
        ContentLoader loader = Vars.content;
        if(loader == null) return null;
        java.util.Locale locale = Core.bundle == null ? null : Core.bundle.getLocale();
        ContentCache cache = cachedContent;
        if(cache == null || !cache.matches(loader, locale)){
            cache = new ContentCache(loader, locale);
            cachedContent = cache;
        }
        return cache;
    }

    // DataPatcher.apply appends in place. Unapply restores a different ContentLoader, even
    // when the next map adds exactly as many entries. Publish both indexes as one snapshot.
    private static final class ContentCache{
        final java.lang.ref.WeakReference<ContentLoader> owner;
        final java.util.Locale locale;
        final int[] sizes = new int[CATALOG_TYPES.length];
        final List<ContentEntry> entries, patchSensors;
        final Map<String, ContentEntry> byName = new LinkedHashMap<>();

        boolean matches(ContentLoader loader, java.util.Locale currentLocale){
            if(owner.get() != loader || !java.util.Objects.equals(locale, currentLocale)) return false;
            for(int i = 0; i < CATALOG_TYPES.length; i++){
                if(sizes[i] != loader.getBy(CATALOG_TYPES[i]).size) return false;
            }
            return true;
        }

        ContentCache(ContentLoader loader, java.util.Locale locale){
            this.owner = new java.lang.ref.WeakReference<>(loader);
            this.locale = locale;
            for(int i = 0; i < CATALOG_TYPES.length; i++){
                ContentType type = CATALOG_TYPES[i];
                var contents = loader.<UnlockableContent>getBy(type);
                sizes[i] = contents.size;
                for(int j = 0; j < sizes[i]; j++){
                    UnlockableContent content = contents.get(j);
                    if(content == null || content.name == null || content.name.isEmpty()) continue;
                    String key = type == ContentType.status ? "status-" + content.name : content.name;
                    // v160.4 registers patch statuses as @dp-... while v160.7+ uses
                    // @status-dp-... . Resolve by object identity so a same-named item cannot win.
                    if(Vars.logicVars != null){
                        var registered = Vars.logicVars.get("@" + key);
                        if(type == ContentType.status && content.name.startsWith("dp-") && registered == null){
                            var legacy = Vars.logicVars.get("@" + content.name);
                            if(legacy != null && legacy.objval == content){
                                key = content.name;
                                registered = legacy;
                            }
                        }
                        if(registered != null && registered.objval != content) continue;
                        if(registered == null && content.isPatchContent()) continue;
                    }
                    String atName = "@" + key;
                    String tag = type.name();
                    String category = switch(type){
                        case item -> "物品";
                        case liquid -> "液体";
                        case unit -> "单位";
                        case status -> "状态效果";
                        case weather -> "天气";
                        default -> "方块";
                    };
                    if(content instanceof mindustry.world.blocks.environment.OreBlock){
                        tag = "ore";
                        category = "矿石";
                    }else if(content instanceof mindustry.world.blocks.environment.Floor){
                        tag = "floor";
                        category = "地板";
                    }else if(content instanceof mindustry.world.blocks.environment.StaticWall
                        || content instanceof mindustry.world.blocks.defense.Wall){
                        tag = "wall";
                        category = "墙体";
                    }
                    String loc = bundleContentName(type.name(), content.name, content.localizedName);
                    byName.putIfAbsent(key, new ContentEntry(atName, tag, loc, category));
                }
            }
            entries = Collections.unmodifiableList(new ArrayList<>(byName.values()));
            List<ContentEntry> sensors = new ArrayList<>();
            for(ContentEntry entry : entries){
                if(entry.isPatchSensor()) sensors.add(entry);
            }
            patchSensors = Collections.unmodifiableList(sensors);
        }
    }

    /** Returns true if the @-prefixed variable is read-only (every built-in except @counter). */
    public static boolean isReadonlyAtVar(String atName){
        return atName != null && atName.startsWith("@") && !"@counter".equals(atName);
    }

    public static boolean isReservedIdentifier(String name){
        if(name == null || name.isEmpty()) return false;
        if(name.startsWith(RESERVED_PREFIX)) return true;
        if(name.length() >= 2 && name.charAt(0) == '_'){
            for(int i = 1; i < name.length(); i++){
                char c = name.charAt(i);
                if(c < '0' || c > '9') return false;
            }
            return true;
        }
        return false;
    }

    public static boolean isNamespace(String name){
        return NAMESPACES.containsKey(name) || "Math".equals(name) || "std".equals(name);
    }

    public static boolean isBuiltinFunction(String name){
        return FUNCTIONS.containsKey(name) || DATA_TYPES.contains(name);
    }

    public static Map<String, SubcommandSpec> subcommandsOf(String namespace){
        if("Math".equals(namespace) || "std".equals(namespace)) return MATH_FUNCTIONS;
        return NAMESPACES.get(namespace);
    }

    public static boolean isValidRadarTarget(String s){
        if(s == null) return false;
        for(RadarTarget t : RadarTarget.all){
            if(t.name().equals(s)) return true;
        }
        return false;
    }

    public static boolean isValidRadarSort(String s){
        if(s == null) return false;
        for(RadarSort rs : RadarSort.all){
            if(rs.name().equals(s)) return true;
        }
        return false;
    }

    public static List<String> radarTargetNames(){
        List<String> out = new ArrayList<>();
        for(RadarTarget t : RadarTarget.all) out.add(t.name());
        return out;
    }

    public static List<String> radarSortNames(){
        List<String> out = new ArrayList<>();
        for(RadarSort s : RadarSort.all) out.add(s.name());
        return out;
    }

    public static boolean isPrivilegedNamespace(String ns){
        Map<String, SubcommandSpec> map = NAMESPACES.get(ns);
        if(map == null || map.isEmpty()) return false;
        for(SubcommandSpec spec : map.values()){
            if(spec.privileged) return true;
        }
        return false;
    }
}

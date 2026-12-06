package logicsugar.assist.ts;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Canonical read-only metadata and desugaring catalog bridging Mindustry Java-source
 * types, fields, chained properties, and methods onto vanilla Mindustry logic
 * ({@code sensor}, {@code control}, {@code ucontrol}) with zero runtime overhead.
 *
 * <p>Allows users to write either classic Mindustry Logic syntax
 * ({@code u.flying}, {@code u.velocityX}, {@code control.enabled(b, 0)}) or
 * Mindustry Java-source syntax ({@code let u: Unit = @unit; u.isFlying(); u.vel.x; b.enabled = false;})
 * side by side in the same file.</p>
 */
public final class MindustryJavaApi{
    public enum MemberKind{
        /** Direct property or chained sub-object (e.g. {@code u.health}, {@code u.vel}). */
        FIELD,
        /** Zero-arg or parameterized method (e.g. {@code u.isFlying()}, {@code b.configure(val)}). */
        METHOD
    }

    public static final class MemberSpec{
        public final String name;
        public final MemberKind kind;
        public final String returnType;
        public final String signature;
        public final String detail;
        /** Underlying LAccess property (without '@') for sensor reads, or null for sub-object/control. */
        public final String sensorAccess;
        /** Underlying control/ucontrol subcommand name, or null. */
        public final String controlCommand;
        /** True if this is a ucontrol command (operates on bound @unit). */
        public final boolean isUnitControl;
        /** Expected parameter count for methods (-1 for fields). */
        public final int arity;
        /** True if sensor result is inverted boolean (e.g. {@code isValid() -> @dead == 0}). */
        public final boolean invertSensor;

        public MemberSpec(String name, MemberKind kind, String returnType, String signature, String detail,
                          String sensorAccess, String controlCommand, boolean isUnitControl, int arity, boolean invertSensor){
            this.name = name;
            this.kind = kind;
            this.returnType = returnType;
            this.signature = signature;
            this.detail = detail;
            this.sensorAccess = sensorAccess;
            this.controlCommand = controlCommand;
            this.isUnitControl = isUnitControl;
            this.arity = arity;
            this.invertSensor = invertSensor;
        }
    }

    /** Mindustry Java-source type names offered alongside TS primitive types. */
    public static final List<String> JAVA_SOURCE_TYPES = Collections.unmodifiableList(Arrays.asList(
        "Unit", "Building", "UnitType", "Block", "Item", "Liquid", "Team", "Color", "Content", "Tile"
    ));

    /** LAccess sensors restricted to privileged World Processors. */
    public static final Set<String> PRIVILEGED_SENSORS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "cameraX", "cameraY", "cameraWidth", "cameraHeight", "pingX", "pingY", "pingText",
        "selectedBlock", "selectedRotation", "operations", "bufferSize", "maxUnits", "id"
    )));

    /** LAccess sensor names valid on {@code Unit} instances. */
    public static final Set<String> UNIT_SENSORS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "totalItems", "firstItem", "itemCapacity", "rotation", "health", "shield", "maxHealth",
        "flying", "x", "y", "velocityX", "velocityY", "dead", "team", "shooting", "boosting",
        "range", "shootX", "shootY", "cameraX", "cameraY", "cameraWidth", "cameraHeight",
        "mining", "mineX", "mineY", "buildX", "buildY", "building", "breaking", "armor", "flag",
        "speed", "controlled", "controller", "payloadCount", "payloadType", "totalPayload",
        "payloadCapacity", "size", "color", "type", "name", "selectedBlock", "selectedRotation",
        "pingX", "pingY", "pingText", "id"
    )));

    /** LAccess sensor names valid on {@code Building} instances. */
    public static final Set<String> BUILDING_SENSORS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "totalItems", "firstItem", "totalLiquids", "totalPower", "itemCapacity", "liquidCapacity",
        "powerCapacity", "powerNetStored", "powerNetCapacity", "powerNetIn", "powerNetOut",
        "ammo", "ammoCapacity", "currentAmmoType", "memoryCapacity", "health", "maxHealth",
        "heat", "shield", "armor", "efficiency", "progress", "timescale", "rotation",
        "x", "y", "shootX", "shootY", "shooting", "range", "size", "solid", "dead", "team",
        "type", "flag", "enabled", "config", "color", "controlled", "controller",
        "payloadCount", "payloadType", "totalPayload", "payloadCapacity",
        "displayWidth", "displayHeight", "bufferSize", "operations", "maxUnits", "id"
    )));

    /** Java-source members keyed by normalized owner type ("unit", "building", "Vec2", "ItemStack", etc.). */
    public static final Map<String, Map<String, MemberSpec>> MEMBERS_BY_TYPE = new LinkedHashMap<>();

    /** Chained 2-level member access: "parent.child" -> LAccess sensor name (without '@'). */
    public static final Map<String, String> CHAINED_SENSOR_MAP = new LinkedHashMap<>();

    /** Single-level Java-source property aliases: "prop" -> LAccess sensor name (without '@'). */
    public static final Map<String, String> SINGLE_FIELD_SENSOR_MAP = new LinkedHashMap<>();

    /** Zero-arg Java-source getter methods: "method" -> MemberSpec. */
    public static final Map<String, MemberSpec> GETTER_METHOD_MAP = new LinkedHashMap<>();

    /** Building control methods: "method" -> MemberSpec. */
    public static final Map<String, MemberSpec> BUILDING_CONTROL_METHODS = new LinkedHashMap<>();

    /** Unit ucontrol methods: "method" -> MemberSpec. */
    public static final Map<String, MemberSpec> UNIT_CONTROL_METHODS = new LinkedHashMap<>();

    static{
        // ----- Unit Java-source members (mindustry.gen.Unit / UnitComp.java) -----
        Map<String, MemberSpec> unit = new LinkedHashMap<>();
        putField(unit, "vel", "Vec2", "vel: Vec2", "Velocity vector (vel.x -> @velocityX, vel.y -> @velocityY, tiles/s)", null);
        putField(unit, "stack", "ItemStack", "stack: ItemStack", "Carried item stack (stack.amount -> @totalItems, stack.item -> @firstItem)", null);
        putField(unit, "type", "UnitType", "type: UnitType", "UnitType (@type; type.itemCapacity / type.speed / type.payloadCapacity)", "type");
        putField(unit, "team", "Team", "team: Team", "Unit team (@team; team.id -> @team)", "team");
        putField(unit, "mineTile", "Tile", "mineTile: Tile", "Current mining tile (mineTile.x -> @mineX, mineTile.y -> @mineY)", null);
        putField(unit, "payloads", "PayloadSeq", "payloads: PayloadSeq", "Carried payloads (payloads.size -> @payloadCount)", null);
        putField(unit, "hitSize", "number", "hitSize: number", "Unit collision size in tiles (LAccess @size)", "size");
        putField(unit, "aimX", "number", "aimX: number", "Aim target X in tiles (LAccess @shootX)", "shootX");
        putField(unit, "aimY", "number", "aimY: number", "Aim target Y in tiles (LAccess @shootY)", "shootY");
        putField(unit, "health", "number", "health: number", "Current health (LAccess @health)", "health");
        putField(unit, "maxHealth", "number", "maxHealth: number", "Maximum health (LAccess @maxHealth)", "maxHealth");
        putField(unit, "shield", "number", "shield: number", "Shield amount (LAccess @shield)", "shield");
        putField(unit, "armor", "number", "armor: number", "Armor value (LAccess @armor)", "armor");
        putField(unit, "x", "number", "x: number", "World X in tiles (LAccess @x)", "x");
        putField(unit, "y", "number", "y: number", "World Y in tiles (LAccess @y)", "y");
        putField(unit, "rotation", "number", "rotation: number", "Facing angle in degrees (LAccess @rotation)", "rotation");
        putField(unit, "flag", "number", "flag: number", "Logic numeric flag (LAccess @flag)", "flag");
        putField(unit, "dead", "boolean", "dead: boolean", "Whether unit is dead (LAccess @dead)", "dead");
        putField(unit, "controller", "any", "controller: any", "Controlling processor or player (LAccess @controller)", "controller");

        // Zero-arg Unit getter methods
        putGetter(unit, "isFlying", "boolean", "isFlying(): boolean", "True if unit is airborne (LAccess @flying)", "flying", false);
        putGetter(unit, "isShooting", "boolean", "isShooting(): boolean", "True if unit is firing (LAccess @shooting)", "shooting", false);
        putGetter(unit, "isBuilding", "boolean", "isBuilding(): boolean", "True if unit is constructing (LAccess @building)", "building", false);
        putGetter(unit, "mining", "boolean", "mining(): boolean", "True if unit is mining ore (LAccess @mining)", "mining", false);
        putGetter(unit, "isDead", "boolean", "isDead(): boolean", "True if unit is dead (LAccess @dead)", "dead", false);
        putGetter(unit, "isValid", "boolean", "isValid(): boolean", "True if unit is alive and valid (@dead == 0)", "dead", true);
        putGetter(unit, "range", "number", "range(): number", "Weapon range in tiles (LAccess @range)", "range", false);
        putGetter(unit, "item", "Item", "item(): Item", "Currently carried item type (LAccess @firstItem)", "firstItem", false);
        putGetter(unit, "aimX", "number", "aimX(): number", "Aim target X in tiles (LAccess @shootX)", "shootX", false);
        putGetter(unit, "aimY", "number", "aimY(): number", "Aim target Y in tiles (LAccess @shootY)", "shootY", false);

        // Unit ucontrol methods
        putUnitCtrl(unit, "move", "void", "move(x, y)", "Move bound unit to (x, y) [ucontrol move]", "move", 2);
        putUnitCtrl(unit, "approach", "void", "approach(x, y, radius)", "Approach (x, y) within radius [ucontrol approach]", "approach", 3);
        putUnitCtrl(unit, "pathfind", "void", "pathfind(x, y)", "Pathfind to (x, y) [ucontrol pathfind]", "pathfind", 2);
        putUnitCtrl(unit, "target", "void", "target(x, y, shoot)", "Aim and optionally fire at (x, y) [ucontrol target]", "target", 3);
        putUnitCtrl(unit, "targetp", "void", "targetp(unit, shoot)", "Lead-aim and fire at target unit [ucontrol targetp]", "targetp", 2);
        putUnitCtrl(unit, "mine", "void", "mine(x, y)", "Mine ore at tile (x, y) [ucontrol mine]", "mine", 2);
        putUnitCtrl(unit, "boost", "void", "boost(enable)", "Toggle unit boost/flight [ucontrol boost]", "boost", 1);
        putUnitCtrl(unit, "stop", "void", "stop()", "Stop moving, mining, and building [ucontrol stop]", "stop", 0);
        putUnitCtrl(unit, "idle", "void", "idle()", "Stop moving while keeping mine/build [ucontrol idle]", "idle", 0);
        putUnitCtrl(unit, "itemDrop", "void", "itemDrop(to, amount)", "Drop items into building [ucontrol itemDrop]", "itemDrop", 2);
        putUnitCtrl(unit, "itemTake", "void", "itemTake(from, item, amount)", "Take items from building [ucontrol itemTake]", "itemTake", 3);
        putUnitCtrl(unit, "payDrop", "void", "payDrop()", "Drop carried payload [ucontrol payDrop]", "payDrop", 0);
        putUnitCtrl(unit, "payTake", "void", "payTake(takeUnits)", "Pick up payload [ucontrol payTake]", "payTake", 1);
        putUnitCtrl(unit, "payEnter", "void", "payEnter()", "Enter payload block below unit [ucontrol payEnter]", "payEnter", 0);
        putUnitCtrl(unit, "unbind", "void", "unbind()", "Release unit to default AI [ucontrol unbind]", "unbind", 0);
        putUnitCtrl(unit, "setFlag", "void", "setFlag(value)", "Set bound unit numeric flag [ucontrol flag]", "flag", 1);
        UNIT_CONTROL_METHODS.put("flag", unit.get("setFlag()"));
        putUnitCtrl(unit, "within", "boolean", "within(x, y, radius): boolean", "Check if within radius of (x, y) [ucontrol within]", "within", 3);
        MEMBERS_BY_TYPE.put("unit", Collections.unmodifiableMap(unit));

        // ----- Building Java-source members (mindustry.gen.Building) -----
        Map<String, MemberSpec> building = new LinkedHashMap<>();
        putField(building, "items", "ItemModule", "items: ItemModule", "Building item storage (items.total(), items.first(), items.get(@copper))", null);
        putField(building, "liquids", "LiquidModule", "liquids: LiquidModule", "Building liquid storage (liquids.total(), liquids.get(@water))", null);
        putField(building, "power", "PowerModule", "power: PowerModule", "Building power module (power.status -> @efficiency)", null);
        putField(building, "block", "Block", "block: Block", "Building block type (LAccess @type)", "type");
        putField(building, "team", "Team", "team: Team", "Building team (@team; team.id -> @team)", "team");
        putField(building, "tileX", "number", "tileX: number", "Building tile X (LAccess @x)", "x");
        putField(building, "tileY", "number", "tileY: number", "Building tile Y (LAccess @y)", "y");
        putField(building, "enabled", "boolean", "enabled: boolean", "Read/write building enabled state (@enabled / control enabled)", "enabled");
        putField(building, "health", "number", "health: number", "Current health (LAccess @health)", "health");
        putField(building, "maxHealth", "number", "maxHealth: number", "Maximum health (LAccess @maxHealth)", "maxHealth");
        putField(building, "x", "number", "x: number", "Building X in tiles (LAccess @x)", "x");
        putField(building, "y", "number", "y: number", "Building Y in tiles (LAccess @y)", "y");
        putField(building, "rotation", "number", "rotation: number", "Building rotation 0..3 (LAccess @rotation)", "rotation");
        putField(building, "dead", "boolean", "dead: boolean", "Whether building is destroyed (LAccess @dead)", "dead");

        putGetter(building, "isValid", "boolean", "isValid(): boolean", "True if building is intact (@dead == 0)", "dead", true);
        putGetter(building, "efficiency", "number", "efficiency(): number", "Operating efficiency 0..1 (LAccess @efficiency)", "efficiency", false);

        putBldCtrl(building, "configure", "void", "configure(value)", "Set building configuration [control config]", "config", 1);
        putBldCtrl(building, "shoot", "void", "shoot(x, y, shoot)", "Aim and fire turret at (x, y) [control shoot]", "shoot", 3);
        putBldCtrl(building, "shootp", "void", "shootp(unit, shoot)", "Lead-aim and fire turret at unit [control shootp]", "shootp", 2);
        putBldCtrl(building, "setColor", "void", "setColor(color)", "Set illuminator color [control color]", "color", 1);
        putBldCtrl(building, "sense", "any", "sense(prop): any", "Sense LAccess or content property [sensor]", "sensor", 1);
        MEMBERS_BY_TYPE.put("building", Collections.unmodifiableMap(building));

        // ----- Sub-object members (for 2-level chained autocomplete: u.vel.x, u.stack.amount, b.items.get) -----
        Map<String, MemberSpec> vec2 = new LinkedHashMap<>();
        putField(vec2, "x", "number", "x: number", "X velocity in tiles/s (LAccess @velocityX)", "velocityX");
        putField(vec2, "y", "number", "y: number", "Y velocity in tiles/s (LAccess @velocityY)", "velocityY");
        MEMBERS_BY_TYPE.put("Vec2", Collections.unmodifiableMap(vec2));

        Map<String, MemberSpec> itemStack = new LinkedHashMap<>();
        putField(itemStack, "amount", "number", "amount: number", "Carried item count (LAccess @totalItems)", "totalItems");
        putField(itemStack, "item", "Item", "item: Item", "Carried item type (LAccess @firstItem)", "firstItem");
        MEMBERS_BY_TYPE.put("ItemStack", Collections.unmodifiableMap(itemStack));

        Map<String, MemberSpec> unitType = new LinkedHashMap<>();
        putField(unitType, "itemCapacity", "number", "itemCapacity: number", "Max carried items (LAccess @itemCapacity)", "itemCapacity");
        putField(unitType, "payloadCapacity", "number", "payloadCapacity: number", "Max payload capacity (LAccess @payloadCapacity)", "payloadCapacity");
        putField(unitType, "speed", "number", "speed: number", "Unit speed in tiles/s (LAccess @speed)", "speed");
        MEMBERS_BY_TYPE.put("UnitType", Collections.unmodifiableMap(unitType));

        Map<String, MemberSpec> tile = new LinkedHashMap<>();
        putField(tile, "x", "number", "x: number", "Tile X coordinate (LAccess @mineX)", "mineX");
        putField(tile, "y", "number", "y: number", "Tile Y coordinate (LAccess @mineY)", "mineY");
        MEMBERS_BY_TYPE.put("Tile", Collections.unmodifiableMap(tile));

        Map<String, MemberSpec> payloads = new LinkedHashMap<>();
        putField(payloads, "size", "number", "size: number", "Carried payload count (LAccess @payloadCount)", "payloadCount");
        MEMBERS_BY_TYPE.put("PayloadSeq", Collections.unmodifiableMap(payloads));

        Map<String, MemberSpec> team = new LinkedHashMap<>();
        putField(team, "id", "number", "id: number", "Team numeric ID (LAccess @team)", "team");
        MEMBERS_BY_TYPE.put("Team", Collections.unmodifiableMap(team));

        Map<String, MemberSpec> itemMod = new LinkedHashMap<>();
        putField(itemMod, "total", "number", "total: number", "Total stored items (LAccess @totalItems)", "totalItems");
        putLocalMethod(itemMod, "total", "number", "total(): number", "Total stored items (LAccess @totalItems)", "totalItems", null, 0);
        putLocalMethod(itemMod, "first", "Item", "first(): Item", "First stored item (LAccess @firstItem)", "firstItem", null, 0);
        putLocalMethod(itemMod, "get", "number", "get(item): number", "Count of specific item in building [sensor b @item]", null, "sensor", 1);
        MEMBERS_BY_TYPE.put("ItemModule", Collections.unmodifiableMap(itemMod));

        Map<String, MemberSpec> liqMod = new LinkedHashMap<>();
        putField(liqMod, "total", "number", "total: number", "Total stored liquids (LAccess @totalLiquids)", "totalLiquids");
        putLocalMethod(liqMod, "total", "number", "total(): number", "Total stored liquids (LAccess @totalLiquids)", "totalLiquids", null, 0);
        putLocalMethod(liqMod, "get", "number", "get(liquid): number", "Amount of specific liquid in building [sensor b @liquid]", null, "sensor", 1);
        MEMBERS_BY_TYPE.put("LiquidModule", Collections.unmodifiableMap(liqMod));

        Map<String, MemberSpec> powerMod = new LinkedHashMap<>();
        putField(powerMod, "status", "number", "status: number", "Power efficiency 0..1 (LAccess @efficiency)", "efficiency");
        MEMBERS_BY_TYPE.put("PowerModule", Collections.unmodifiableMap(powerMod));

        // ----- Flat lookup tables for TsToSugar desugaring -----
        SINGLE_FIELD_SENSOR_MAP.put("hitSize", "size");
        SINGLE_FIELD_SENSOR_MAP.put("aimX", "shootX");
        SINGLE_FIELD_SENSOR_MAP.put("aimY", "shootY");
        SINGLE_FIELD_SENSOR_MAP.put("block", "type");
        SINGLE_FIELD_SENSOR_MAP.put("tileX", "x");
        SINGLE_FIELD_SENSOR_MAP.put("tileY", "y");

        CHAINED_SENSOR_MAP.put("vel.x", "velocityX");
        CHAINED_SENSOR_MAP.put("vel.y", "velocityY");
        CHAINED_SENSOR_MAP.put("stack.amount", "totalItems");
        CHAINED_SENSOR_MAP.put("stack.item", "firstItem");
        CHAINED_SENSOR_MAP.put("type.itemCapacity", "itemCapacity");
        CHAINED_SENSOR_MAP.put("type.payloadCapacity", "payloadCapacity");
        CHAINED_SENSOR_MAP.put("type.speed", "speed");
        CHAINED_SENSOR_MAP.put("mineTile.x", "mineX");
        CHAINED_SENSOR_MAP.put("mineTile.y", "mineY");
        CHAINED_SENSOR_MAP.put("payloads.size", "payloadCount");
        CHAINED_SENSOR_MAP.put("team.id", "team");
        CHAINED_SENSOR_MAP.put("items.total", "totalItems");
        CHAINED_SENSOR_MAP.put("items.first", "firstItem");
        CHAINED_SENSOR_MAP.put("liquids.total", "totalLiquids");
        CHAINED_SENSOR_MAP.put("power.status", "efficiency");
    }

    private MindustryJavaApi(){}

    private static void putField(Map<String, MemberSpec> map, String name, String ret, String sig, String detail, String sensor){
        map.put(name, new MemberSpec(name, MemberKind.FIELD, ret, sig, detail, sensor, null, false, -1, false));
    }

    private static void putLocalMethod(Map<String, MemberSpec> map, String name, String ret, String sig, String detail, String sensor, String cmd, int arity){
        map.put(name + "()", new MemberSpec(name, MemberKind.METHOD, ret, sig, detail, sensor, cmd, false, arity, false));
    }

    private static void putGetter(Map<String, MemberSpec> map, String name, String ret, String sig, String detail, String sensor, boolean invert){
        MemberSpec spec = new MemberSpec(name, MemberKind.METHOD, ret, sig, detail, sensor, null, false, 0, invert);
        map.put(name + "()", spec);
        if(!GETTER_METHOD_MAP.containsKey(name)) GETTER_METHOD_MAP.put(name, spec);
    }

    private static void putBldCtrl(Map<String, MemberSpec> map, String name, String ret, String sig, String detail, String cmd, int arity){
        MemberSpec spec = new MemberSpec(name, MemberKind.METHOD, ret, sig, detail, null, cmd, false, arity, false);
        map.put(name + "()", spec);
        if(!BUILDING_CONTROL_METHODS.containsKey(name)) BUILDING_CONTROL_METHODS.put(name, spec);
    }

    private static void putUnitCtrl(Map<String, MemberSpec> map, String name, String ret, String sig, String detail, String cmd, int arity){
        MemberSpec spec = new MemberSpec(name, MemberKind.METHOD, ret, sig, detail, null, cmd, true, arity, false);
        map.put(name + "()", spec);
        if(!UNIT_CONTROL_METHODS.containsKey(name)) UNIT_CONTROL_METHODS.put(name, spec);
    }

    /** Resolves a single-level Java-source property alias to its LAccess name, or null. */
    public static String resolveSingleSensorAlias(String prop){
        return prop == null ? null : SINGLE_FIELD_SENSOR_MAP.get(prop);
    }

    /** Resolves a 2-level chained property ({@code parent.child}) to its LAccess name, or null. */
    public static String resolveChainedSensor(String parentMember, String childMember){
        if(parentMember == null || childMember == null) return null;
        return CHAINED_SENSOR_MAP.get(parentMember + "." + childMember);
    }

    /** Resolves a receiver chain (e.g. {@code "u.vel"} where {@code u: Unit}) to its member map. */
    public static Map<String, MemberSpec> membersForType(String normalizedType){
        if(normalizedType == null) return null;
        if("team".equals(normalizedType)) return MEMBERS_BY_TYPE.get("Team");
        return MEMBERS_BY_TYPE.get(normalizedType);
    }

    /** Resolves a sub-object property type (e.g. {@code ("unit", "vel") -> "Vec2"}). */
    public static String resolveMemberType(String ownerType, String memberName){
        if(memberName == null) return null;
        if(ownerType != null){
            Map<String, MemberSpec> m = MEMBERS_BY_TYPE.get(ownerType);
            if(m != null && m.containsKey(memberName)){
                return m.get(memberName).returnType;
            }
        }
        // Fallback for untyped receivers (e.g. `u.vel.` without explicit `: Unit` annotation)
        switch(memberName){
            case "vel": return "Vec2";
            case "stack": return "ItemStack";
            case "type": return "UnitType";
            case "mineTile": return "Tile";
            case "payloads": return "PayloadSeq";
            case "team": return "Team";
            case "items": return "ItemModule";
            case "liquids": return "LiquidModule";
            case "power": return "PowerModule";
            default: return null;
        }
    }

    /** Returns the filtered LAccess sensor list for a known type, respecting World Processor privileges. */
    public static List<String> sensorsForType(String normalizedType, boolean privileged){
        List<String> base;
        if("unit".equals(normalizedType)){
            base = new ArrayList<>(UNIT_SENSORS);
        }else if("building".equals(normalizedType)){
            base = new ArrayList<>(BUILDING_SENSORS);
        }else{
            base = TsCatalog.sensorProperties();
        }
        if(privileged) return base;
        List<String> filtered = new ArrayList<>(base.size());
        for(String prop : base){
            if(!PRIVILEGED_SENSORS.contains(prop)) filtered.add(prop);
        }
        return filtered;
    }

    public static List<String> sensorsForType(String normalizedType){
        return sensorsForType(normalizedType, true);
    }
}

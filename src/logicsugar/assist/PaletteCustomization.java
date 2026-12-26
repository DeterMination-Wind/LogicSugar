package logicsugar.assist;

import arc.Core;
import logicsugar.assist.data.DataCallStatement;
import mindustry.logic.LStatement;
import mindustry.logic.SugarStatements;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Persistent per-category customization for the Add-Statement palette:
 * supports reordering, removing/hiding statements, adding statements back (or adding
 * statements from other categories into a category), and resetting to defaults.
 *
 * <p>Stored in {@link Core#settings} under {@link #SETTING_KEY} in a compact plain-text format
 * so it has zero external serialization dependencies and works identically on desktop &amp; Android.</p>
 */
public final class PaletteCustomization{
    public static final String SETTING_KEY = "logicsugar.paletteCustom.v2";
    /** Pre-issue-#42 key: Advanced Flow Control still owned the four Sugar unit-control cards. */
    static final String LEGACY_SETTING_KEY_V1 = "logicsugar.paletteCustom.v1";
    private static final String ADV_CONTROL_CATEGORY = "advcontrol";

    public static final class CategoryConfig{
        public final List<String> order = new ArrayList<>();
        public final Set<String> hidden = new LinkedHashSet<>();

        public boolean isEmpty(){
            return order.isEmpty() && hidden.isEmpty();
        }
    }

    private static final Map<String, CategoryConfig> configs = new LinkedHashMap<>();
    private static boolean loaded;

    private PaletteCustomization(){}

    /** Stable, locale-independent identifier for a palette statement entry. */
    public static String statementKey(LStatement example){
        if(example == null) return "";
        if(example instanceof DataCallStatement data && data.groupKey() != null){
            return DataCallStatement.class.getName() + "#" + data.groupKey();
        }
        return example.getClass().getName() + "#" + example.typeName();
    }

    /** Ensures persisted state is loaded from {@link Core#settings} once. */
    public static void ensureLoaded(){
        if(loaded) return;
        loaded = true;
        if(Core.settings == null) return;
        if(Core.settings.has(SETTING_KEY)){
            // An empty v2 string is a real v2 state (e.g. resetAll()); never fall back to v1.
            deserializeInto(Core.settings.getString(SETTING_KEY, ""), configs);
            Core.settings.remove(LEGACY_SETTING_KEY_V1);
            return;
        }
        String legacy = Core.settings.getString(LEGACY_SETTING_KEY_V1, "");
        if(!legacy.isEmpty()){
            deserializeInto(legacy, configs);
            migrateLegacyAdvControl(configs);
            Core.settings.put(SETTING_KEY, serialize(configs));
            Core.settings.remove(LEGACY_SETTING_KEY_V1);
        }
    }

    /**
     * Issue #42 moved {@code UnitBind} / {@code UnitNext} / {@code UnitForBegin} /
     * {@code UnitFree} from Advanced Flow Control to Unit Control. A v1 snapshot may still list
     * those keys in {@code advcontrol}'s order/hidden sets; strip them once so upgraded users
     * neither see the cards duplicated between the old and new category nor lose them to a stale
     * hide under the wrong category. Deliberate cross-category entries in other categories stay
     * untouched, and later explicit edits are stored under v2 so they survive reloads.
     */
    private static void migrateLegacyAdvControl(Map<String, CategoryConfig> target){
        CategoryConfig cfg = target.get(ADV_CONTROL_CATEGORY);
        if(cfg == null) return;
        String[] movedKeys = {
            statementKey(new SugarStatements.UnitBindStatement()),
            statementKey(new SugarStatements.UnitNextStatement()),
            statementKey(new SugarStatements.UnitForBeginStatement()),
            statementKey(new SugarStatements.UnitFreeStatement())
        };
        for(String key : movedKeys){
            cfg.order.remove(key);
            cfg.hidden.remove(key);
        }
        if(cfg.isEmpty()){
            target.remove(ADV_CONTROL_CATEGORY);
        }
    }

    /** Saves current customization state to {@link Core#settings}. */
    public static void save(){
        loaded = true;
        if(Core.settings != null){
            Core.settings.put(SETTING_KEY, serialize(configs));
        }
    }

    /** Clears in-memory state and reloads from {@link Core#settings} (mainly for tests). */
    public static void reload(){
        configs.clear();
        loaded = false;
        ensureLoaded();
    }

    public static boolean isCategoryCustomized(String categoryName){
        ensureLoaded();
        CategoryConfig cfg = configs.get(categoryName);
        return cfg != null && !cfg.isEmpty();
    }

    public static boolean hasAnyCustomization(){
        ensureLoaded();
        for(CategoryConfig cfg : configs.values()){
            if(!cfg.isEmpty()) return true;
        }
        return false;
    }

    /**
     * Resolves the ordered list of entries to display for {@code categoryName}.
     *
     * <ol>
     *   <li>Entries explicitly listed in {@code cfg.order} (that exist in {@code allByKey} and are not hidden).</li>
     *   <li>Remaining {@code defaultEntries} not already included and not in {@code cfg.hidden}
     *       (ensuring newly added mod/game statements appear automatically).</li>
     * </ol>
     */
    public static <T> List<T> resolve(String categoryName, List<String> defaultKeys, Map<String, T> allByKey){
        ensureLoaded();
        List<String> keys = resolveKeys(categoryName, defaultKeys, allByKey.keySet());
        List<T> out = new ArrayList<>(keys.size());
        for(String k : keys){
            T item = allByKey.get(k);
            if(item != null) out.add(item);
        }
        return out;
    }

    /** Resolves the ordered list of statement keys for {@code categoryName}. */
    public static List<String> resolveKeys(String categoryName, List<String> defaultKeys, Set<String> validKeys){
        ensureLoaded();
        CategoryConfig cfg = configs.get(categoryName);
        if(cfg == null || cfg.isEmpty()){
            List<String> out = new ArrayList<>(defaultKeys.size());
            for(String k : defaultKeys){
                if(validKeys.contains(k)) out.add(k);
            }
            return out;
        }
        List<String> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for(String k : cfg.order){
            if(validKeys.contains(k) && !cfg.hidden.contains(k) && seen.add(k)){
                out.add(k);
            }
        }
        for(String k : defaultKeys){
            if(validKeys.contains(k) && !cfg.hidden.contains(k) && seen.add(k)){
                out.add(k);
            }
        }
        return out;
    }

    /** Returns default keys of {@code categoryName} that are currently hidden by the user. */
    public static List<String> hiddenDefaultKeys(String categoryName, List<String> defaultKeys){
        ensureLoaded();
        CategoryConfig cfg = configs.get(categoryName);
        if(cfg == null || cfg.hidden.isEmpty()) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        for(String k : defaultKeys){
            if(cfg.hidden.contains(k)) out.add(k);
        }
        return out;
    }

    /** Moves the statement at {@code index} up by one slot in {@code categoryName}. */
    public static boolean moveUp(String categoryName, List<String> defaultKeys, Set<String> validKeys, int index){
        ensureLoaded();
        List<String> cur = resolveKeys(categoryName, defaultKeys, validKeys);
        if(index <= 0 || index >= cur.size()) return false;
        Collections.swap(cur, index, index - 1);
        CategoryConfig cfg = getOrCreate(categoryName);
        cfg.order.clear();
        cfg.order.addAll(cur);
        save();
        return true;
    }

    /** Moves the statement at {@code index} down by one slot in {@code categoryName}. */
    public static boolean moveDown(String categoryName, List<String> defaultKeys, Set<String> validKeys, int index){
        ensureLoaded();
        List<String> cur = resolveKeys(categoryName, defaultKeys, validKeys);
        if(index < 0 || index >= cur.size() - 1) return false;
        Collections.swap(cur, index, index + 1);
        CategoryConfig cfg = getOrCreate(categoryName);
        cfg.order.clear();
        cfg.order.addAll(cur);
        save();
        return true;
    }

    /** Moves the statement at {@code fromIndex} directly to {@code toIndex} (drag-and-drop reorder). */
    public static boolean moveTo(String categoryName, List<String> defaultKeys, Set<String> validKeys,
                                 int fromIndex, int toIndex){
        ensureLoaded();
        List<String> cur = resolveKeys(categoryName, defaultKeys, validKeys);
        if(fromIndex < 0 || fromIndex >= cur.size()) return false;
        int clampedTo = Math.max(0, Math.min(cur.size() - 1, toIndex));
        if(fromIndex == clampedTo) return false;
        String moved = cur.remove(fromIndex);
        cur.add(clampedTo, moved);
        CategoryConfig cfg = getOrCreate(categoryName);
        cfg.order.clear();
        cfg.order.addAll(cur);
        save();
        return true;
    }

    /** Removes (hides) {@code key} from {@code categoryName}. */
    public static boolean remove(String categoryName, List<String> defaultKeys, Set<String> validKeys, String key){
        ensureLoaded();
        if(key == null || key.isEmpty()) return false;
        List<String> cur = resolveKeys(categoryName, defaultKeys, validKeys);
        if(!cur.remove(key)) return false;
        CategoryConfig cfg = getOrCreate(categoryName);
        cfg.order.clear();
        cfg.order.addAll(cur);
        if(defaultKeys.contains(key)){
            cfg.hidden.add(key);
        }
        save();
        return true;
    }

    /** Adds {@code key} to {@code categoryName} (restoring if hidden, or appending if from another category). */
    public static boolean add(String categoryName, List<String> defaultKeys, Set<String> validKeys, String key){
        ensureLoaded();
        if(key == null || key.isEmpty() || !validKeys.contains(key)) return false;
        List<String> cur = resolveKeys(categoryName, defaultKeys, validKeys);
        if(cur.contains(key)) return false;
        cur.add(key);
        CategoryConfig cfg = getOrCreate(categoryName);
        cfg.hidden.remove(key);
        cfg.order.clear();
        cfg.order.addAll(cur);
        save();
        return true;
    }

    /** Resets a single category back to its default order and visibility. */
    public static void resetCategory(String categoryName){
        ensureLoaded();
        configs.remove(categoryName);
        save();
    }

    /** Resets all categories back to defaults. */
    public static void resetAll(){
        ensureLoaded();
        configs.clear();
        save();
    }

    private static CategoryConfig getOrCreate(String categoryName){
        CategoryConfig cfg = configs.get(categoryName);
        if(cfg == null){
            cfg = new CategoryConfig();
            configs.put(categoryName, cfg);
        }
        return cfg;
    }

    /** Serializes config map into a compact line-oriented format: {@code cat|orderCsv|hiddenCsv}. */
    static String serialize(Map<String, CategoryConfig> map){
        StringBuilder sb = new StringBuilder();
        for(Map.Entry<String, CategoryConfig> e : map.entrySet()){
            CategoryConfig cfg = e.getValue();
            if(cfg == null || cfg.isEmpty()) continue;
            if(sb.length() > 0) sb.append('\n');
            sb.append(escape(e.getKey())).append('|');
            appendJoined(sb, cfg.order);
            sb.append('|');
            appendJoined(sb, cfg.hidden);
        }
        return sb.toString();
    }

    static void deserializeInto(String raw, Map<String, CategoryConfig> target){
        target.clear();
        if(raw == null || raw.isEmpty()) return;
        String[] lines = raw.split("\n");
        for(String line : lines){
            if(line.isEmpty()) continue;
            String[] parts = line.split("\\|", -1);
            if(parts.length < 3) continue;
            String cat = unescape(parts[0]);
            if(cat.isEmpty()) continue;
            CategoryConfig cfg = new CategoryConfig();
            parseJoined(parts[1], cfg.order);
            parseJoined(parts[2], cfg.hidden);
            if(!cfg.isEmpty()){
                target.put(cat, cfg);
            }
        }
    }

    private static void appendJoined(StringBuilder sb, Iterable<String> items){
        boolean first = true;
        for(String s : items){
            if(s == null || s.isEmpty()) continue;
            if(!first) sb.append(',');
            first = false;
            sb.append(escape(s));
        }
    }

    private static void parseJoined(String csv, java.util.Collection<String> out){
        if(csv == null || csv.isEmpty()) return;
        String[] tokens = csv.split(",");
        for(String tok : tokens){
            String val = unescape(tok);
            if(!val.isEmpty()) out.add(val);
        }
    }

    private static String escape(String s){
        return s.replace("%", "%25").replace("|", "%7C").replace(",", "%2C").replace("\n", "%0A");
    }

    private static String unescape(String s){
        return s.replace("%0A", "\n").replace("%2C", ",").replace("%7C", "|").replace("%25", "%");
    }
}

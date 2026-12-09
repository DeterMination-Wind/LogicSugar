package logicsugar.assist.tutorial;

import arc.Core;
import logicsugar.assist.data.DataCallStatement;
import logicsugar.assist.expr.ExprStatement;
import mindustry.logic.LStatement;
import mindustry.logic.SugarStatements;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 教程与速查目录数据层：将 LogicSugar 语句映射到速查主题、首次添加轻提示主题以及在线文档链接。
 *
 * <p>本类位于 {@code logicsugar.assist.tutorial}，仅依赖 public API（不访问 {@code mindustry.logic}
 * 的包私有或 protected 成员），确保跨类加载器环境安全。</p>
 */
public final class TutorialCatalog{
    private static final String DOCS_BASE_URL =
        "https://github.com/DeterMination-Wind/LogicSugar/blob/main/docs/tutorials/";

    private static final Set<String> FIRST_ADD_TOPICS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "expr", "map", "uset", "chain", "span", "unit", "unitpool", "flaglayout"
    )));

    private static final Set<String> ENGLISH_DOCS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "README.md",
        "array.md",
        "array-bulk.md",
        "bitset.md",
        "chain.md",
        "deque.md",
        "heap.md",
        "list.md",
        "map.md",
        "matrix.md",
        "queue.md",
        "record.md",
        "span.md",
        "stack.md",
        "unit-classification.md",
        "unit-control.md",
        "unit-control-compilation.md",
        "uset.md"
    )));

    private static final Map<String, GuideEntry> ENTRIES_BY_TOPIC;
    private static final List<GuideEntry> ALL_ENTRIES;
    private static final Map<String, String> DATA_GROUP_TO_TOPIC;
    private static final Map<String, String> TYPE_NAME_TO_TOPIC;

    static{
        Map<String, GuideEntry> entries = new LinkedHashMap<>();

        register(entries, "codeview", "code-view.md",
            "set sum 0\n"
            + "forbegin i 0 1 lessThan 5 3\n"
            + "op add sum sum i\n"
            + "blockend\n"
            + "printfmt \"sum={sum}\"\n"
            + "printflush message1");
        register(entries, "expr", "README.md",
            "hp = @unit.@health\n"
                + "ratio = hp / @unit.@maxHealth\n"
                + "low = ratio < 0.3 && @unit.@dead == 0");

        register(entries, "if", "README.md",
            "ifbegin expr \"hp < 50\" -1\n"
                + "    mode = 1\n"
                + "elif expr \"hp < 100\"\n"
                + "    mode = 2\n"
                + "else\n"
                + "    mode = 0\n"
                + "blockend");

        register(entries, "for", "README.md",
            "sum = 0\n"
                + "forbegin i 0 1 expr \"i < 10\" -1\n"
                + "    sum = sum + i\n"
                + "blockend");

        register(entries, "while", "README.md",
            "i = 0\n"
                + "whilebegin expr \"i < 5\" -1\n"
                + "    i = i + 1\n"
                + "blockend");

        register(entries, "switch", "README.md",
            "switchbegin state -1\n"
                + "    case 0\n"
                + "        msg = \"idle\"\n"
                + "    case 1\n"
                + "        msg = \"work\"\n"
                + "    default\n"
                + "        msg = \"other\"\n"
                + "blockend");

        register(entries, "flow", "README.md",
            "forbegin i 0 1 expr \"i < 10\" -1\n"
                + "    ifbegin expr \"i == 3\" -1\n"
                + "        continue\n"
                + "    blockend\n"
                + "    ifbegin expr \"i == 7\" -1\n"
                + "        break\n"
                + "    blockend\n"
                + "blockend");

        register(entries, "func", "README.md",
            "funcdef add a,b value -1\n"
                + "    return \"a + b\"\n"
                + "blockend\n"
                + "funccall add \"3, 4\" result");

        register(entries, "span", "span.md",
            "span bigmem \"cell1 + cell2\"\n"
                + "array buf bigmem 0 128\n"
                + "buf[100] = 42\n"
                + "v = buf[100]");

        register(entries, "multithread", "multithread.md",
            "workers pool \"processor1 + processor2\" ~\n"
                + "pforbegin i 0 8 pool 3\n"
                + "    set a i\n"
                + "blockend");
        register(entries, "unit", "unit-control.md",
            "unitfor 4 @flare u -1\n"
                + "    ucontrol move @thisx @thisy 0 0 0\n"
                + "blockend");

        register(entries, "unitpool", "unit-control.md",
            "unitpool squad 4 unit\n"
                + "unitpoolop squad set 0 @unit ~\n"
                + "unitpoolop squad bind 0 ~ ~\n"
                + "unitpoolop squad get 0 ~ u");

        register(entries, "flaglayout", "unit-control.md",
            "flaglayout wf \"owner:16, slot:6, state:4\"\n"
                + "datacall pack f \"wf, 1001, 2, 1\"\n"
                + "datacall set ~ \"wf, @unit, \\\"state\\\", 2\"\n"
                + "datacall get st \"wf, @unit, \\\"state\\\"\"");

        register(entries, "array", "array.md",
            "array buf cell1 0 16\n"
                + "buf[0] = 10\n"
                + "total = array_sum(buf)\n"
                + "n = len(buf)");

        register(entries, "matrix", "matrix.md",
            "matrix grid cell1 0 4 4\n"
                + "grid[1][2] = 99\n"
                + "v = grid[1][2]");

        register(entries, "record", "record.md",
            "record target x y hp\n"
                + "target.x = 12\n"
                + "target.y = 34\n"
                + "d = target.x + target.y");

        register(entries, "stack", "stack.md",
            "stack st cell1 0 16\n"
                + "len = stack_push(st, 42)\n"
                + "top = stack_pop(st)");

        register(entries, "queue", "queue.md",
            "queue q cell1 0 16\n"
                + "len = queue_push(q, 10)\n"
                + "first = queue_pop(q)");

        register(entries, "deque", "deque.md",
            "deque dq cell1 0 16\n"
                + "len = deque_push_front(dq, 1)\n"
                + "len = deque_push_back(dq, 2)\n"
                + "v = deque_pop_front(dq)");

        register(entries, "bitset", "bitset.md",
            "bitset flags cell1 0 2\n"
                + "ok = bitset_set(flags, 5)\n"
                + "has = bitset_test(flags, 5)\n"
                + "cnt = bitset_count(flags)");

        register(entries, "map", "map.md",
            "map scores cell1 0 16\n"
                + "ifbegin expr \"inited == 0\" -1\n"
                + "    datacall map_clear ~ \"scores\"\n"
                + "    inited = 1\n"
                + "blockend\n"
                + "ok = map_set(scores, 101, 50)\n"
                + "v = map_get(scores, 101)");

        register(entries, "uset", "uset.md",
            "uset seen cell1 0 16\n"
                + "ifbegin expr \"inited == 0\" -1\n"
                + "    datacall set_clear ~ \"seen\"\n"
                + "    inited = 1\n"
                + "blockend\n"
                + "ok = set_add(seen, 101)\n"
                + "has = set_contains(seen, 101)");

        register(entries, "list", "list.md",
            "list items cell1 0 16\n"
                + "len = vector_push_back(items, 7)\n"
                + "v = vector_at(items, 0)\n"
                + "idx = vector_find(items, 7)");

        register(entries, "heap", "heap.md",
            "heap pq cell1 0 16\n"
                + "ok = heap_push(pq, 30)\n"
                + "ok = heap_push(pq, 10)\n"
                + "minVal = heap_pop(pq)");

        register(entries, "chain", "chain.md",
            "chain nodes cell1 0 16\n"
                + "ifbegin expr \"inited == 0\" -1\n"
                + "    cap = chain_init(nodes)\n"
                + "    inited = 1\n"
                + "blockend\n"
                + "id = chain_alloc(nodes)\n"
                + "ok = chain_set(nodes, id, 99)");

        ENTRIES_BY_TOPIC = Collections.unmodifiableMap(entries);
        ALL_ENTRIES = Collections.unmodifiableList(new ArrayList<>(entries.values()));

        Map<String, String> groups = new HashMap<>();
        groups.put("arrayalgo", "array");
        groups.put("stackops", "stack");
        groups.put("queueops", "queue");
        groups.put("dequeops", "deque");
        groups.put("bitsetops", "bitset");
        groups.put("mapops", "map");
        groups.put("setops", "uset");
        groups.put("listops", "list");
        groups.put("heapops", "heap");
        groups.put("chainops", "chain");
        DATA_GROUP_TO_TOPIC = Collections.unmodifiableMap(groups);

        Map<String, String> types = new HashMap<>();
        types.put("expr", "expr");
        types.put("ifbegin", "if");
        types.put("elseif", "if");
        types.put("else", "if");
        types.put("forbegin", "for");
        types.put("whilebegin", "while");
        types.put("switchbegin", "switch");
        types.put("case", "switch");
        types.put("default", "switch");
        types.put("break", "flow");
        types.put("continue", "flow");
        types.put("blockend", "flow");
        types.put("funcdef", "func");
        types.put("funccall", "func");
        types.put("return", "func");
        types.put("span", "span");
        
        for(String k : new String[]{"workers", "shared", "workerbegin", "parallelforbegin", "offloaddef", "asynccall", "await"}) types.put(k, "multithread");
        types.put("const", "expr");
        types.put("comment", "codeview");
        types.put("printfmt", "expr");
types.put("unitbind", "unit");
        types.put("unitnext", "unit");
        types.put("unitfor", "unit");
        types.put("unitfree", "unit");
        types.put("unitpool", "unitpool");
        types.put("unitpoolop", "unitpool");
        types.put("flaglayout", "flaglayout");
        types.put("array", "array");
        types.put("arrayinit", "array");
        types.put("matrix", "matrix");
        types.put("record", "record");
        types.put("stack", "stack");
        types.put("queue", "queue");
        types.put("deque", "deque");
        types.put("bitset", "bitset");
        types.put("map", "map");
        types.put("uset", "uset");
        types.put("list", "list");
        types.put("heap", "heap");
        types.put("chain", "chain");
        TYPE_NAME_TO_TOPIC = Collections.unmodifiableMap(types);
    }

    private TutorialCatalog(){
    }

    private static void register(Map<String, GuideEntry> map, String topicId, String onlineDocFile, String exampleCode){
        String prefix = "logicsugar.tutorial.topic." + topicId + ".";
        map.put(topicId, new GuideEntry(
            topicId,
            prefix + "title",
            prefix + "summary",
            prefix + "fields",
            exampleCode,
            prefix + "pitfalls",
            onlineDocFile
        ));
    }

    /** 单个速查主题的元数据与 bundle 键。 */
    public static final class GuideEntry{
        public final String topicId;
        public final String titleKey;
        public final String summaryKey;
        public final String fieldsKey;
        public final String exampleCode;
        public final String pitfallsKey;
        public final String onlineDocFile;

        public GuideEntry(
            String topicId,
            String titleKey,
            String summaryKey,
            String fieldsKey,
            String exampleCode,
            String pitfallsKey,
            String onlineDocFile
        ){
            this.topicId = topicId;
            this.titleKey = titleKey;
            this.summaryKey = summaryKey;
            this.fieldsKey = fieldsKey;
            this.exampleCode = exampleCode;
            this.pitfallsKey = pitfallsKey;
            this.onlineDocFile = onlineDocFile;
        }

        public String topicId(){ return topicId; }
        public String titleKey(){ return titleKey; }
        public String summaryKey(){ return summaryKey; }
        public String fieldsKey(){ return fieldsKey; }
        public String exampleCode(){ return exampleCode; }
        public String pitfallsKey(){ return pitfallsKey; }
        public String onlineDocFile(){ return onlineDocFile; }
    }

    /**
     * 将语句解析为对应的速查条目；原版语句或 {@code null} 返回 {@code null}。
     */
    public static GuideEntry resolve(LStatement statement){
        if(statement == null) return null;
        if(statement instanceof ExprStatement){
            return ENTRIES_BY_TOPIC.get("expr");
        }
        if(statement instanceof DataCallStatement){
            String group = ((DataCallStatement)statement).groupKey();
            if(group == null) return null;
            String topic = DATA_GROUP_TO_TOPIC.get(group.toLowerCase(Locale.ROOT));
            return topic == null ? null : ENTRIES_BY_TOPIC.get(topic);
        }
        if(statement instanceof SugarStatements.SugarStatement){
            String typeName = statement.typeName();
            if(typeName == null) return null;
            String topic = TYPE_NAME_TO_TOPIC.get(typeName.toLowerCase(Locale.ROOT));
            return topic == null ? null : ENTRIES_BY_TOPIC.get(topic);
        }
        return null;
    }

    /** 按主题 ID 查找速查条目；不存在时返回 {@code null}。 */
    public static GuideEntry resolveByTopic(String topicId){
        if(topicId == null) return null;
        return ENTRIES_BY_TOPIC.get(topicId.toLowerCase(Locale.ROOT));
    }

    /** 返回全部速查条目（只读视图，按目录顺序排列）。 */
    public static List<GuideEntry> allEntries(){
        return ALL_ENTRIES;
    }

    /**
     * 返回主题对应的在线教程 URL。
     * 中文环境指向 {@code docs/tutorials/<file>}；非中文环境若 {@code docs/tutorials/en/<file>}
     * 存在则指向 {@code docs/tutorials/en/<file>}，否则回落到 {@code docs/tutorials/README.md}。
     */
    public static String onlineUrl(GuideEntry entry){
        String file = (entry == null || entry.onlineDocFile == null || entry.onlineDocFile.isEmpty())
            ? "README.md"
            : entry.onlineDocFile;
        if(isChineseLocale()){
            return DOCS_BASE_URL + file;
        }
        if(ENGLISH_DOCS.contains(file)){
            return DOCS_BASE_URL + "en/" + file;
        }
        return DOCS_BASE_URL + "README.md";
    }

    /**
     * 若语句属于一期首次添加轻提示覆盖的 6 个高门槛主题（expr/map/uset/chain/span/unit），
     * 返回对应 topicId；其余返回 {@code null}。
     */
    public static String firstAddTopic(LStatement statement){
        GuideEntry entry = resolve(statement);
        if(entry == null) return null;
        return FIRST_ADD_TOPICS.contains(entry.topicId) ? entry.topicId : null;
    }

    /** 返回首次添加轻提示的 bundle 键：{@code "logicsugar.tutorial.firstAdd." + topicId}。 */
    public static String firstAddHintKey(String topicId){
        if(topicId == null || topicId.isEmpty()) return null;
        return "logicsugar.tutorial.firstAdd." + topicId;
    }

    private static boolean isChineseLocale(){
        try{
            Locale locale = Core.bundle != null && Core.bundle.getLocale() != null
                ? Core.bundle.getLocale()
                : Locale.getDefault();
            return locale != null && "zh".equalsIgnoreCase(locale.getLanguage());
        }catch(Throwable ignored){
            return false;
        }
    }
}

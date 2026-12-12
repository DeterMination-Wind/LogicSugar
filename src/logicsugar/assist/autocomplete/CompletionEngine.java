package logicsugar.assist.autocomplete;

import logicsugar.assist.autocomplete.CompletionItem.Kind;
import logicsugar.assist.expr.ExprCompiler;
import logicsugar.assist.expr.ExprIntrinsics;
import logicsugar.assist.expr.SugarConstants;
import logicsugar.assist.expr.UnitIntrinsics;
import logicsugar.assist.ts.TsCatalog;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Headless ranking and completion engine for both Expr fields and ordinary statement TextFields.
 *
 * <p>Supports:
 * <ul>
 *   <li>Member completion after {@code receiver.} in Expr mode:
 *     <ul>
 *       <li>Declared {@code record} fields</li>
 *       <li>Declared data-structure getters ({@code stack}, {@code queue}, {@code deque},
 *           {@code list}, {@code heap}, {@code map}, {@code uset}, {@code bitset}, {@code chain})</li>
 *       <li>Unit/building {@code LAccess.senseable} (and privileged) sensor attributes
 *           (e.g. {@code unit.health} or {@code unit.@health})</li>
 *       <li>VSCode-style postfix completions for {@code unit_family(u)} / {@code unit_tier(u)} /
 *           {@code unit_planet(u)} when typing {@code unit.}</li>
 *     </ul>
 *   </li>
 *   <li>Symbol completion in all TextFields: scoped function parameters, declared variables,
 *       declared data structures, linked buildings, built-in {@code @} variables, plus (in Expr mode)
 *       math functions, intrinsics, local/library functions, and {@code @__} compile-time constants.</li>
 * </ul>
 */
public final class CompletionEngine{
    private static final int MAX_RESULTS = 24;

    private static final List<String> BUILTIN_VARS = Collections.unmodifiableList(Arrays.asList(
        "@unit", "@this", "@thisx", "@thisy", "@counter", "@links", "@ipt",
        "@time", "@tick", "@second", "@minute", "@waveNumber", "@waveTime",
        "@mapw", "@maph", "@ctrlProcessor", "@ctrlPlayer", "@ctrlCommand",
        "@solid", "@air", "null", "true", "false"
    ));

    private static final Comparator<CompletionItem> ORDER = (a, b) -> {
        int cmp = Integer.compare(b.score, a.score);
        if(cmp != 0) return cmp;
        return a.label.compareToIgnoreCase(b.label);
    };

    private CompletionEngine(){}

    public static List<CompletionItem> complete(CaretContext ctx, ProgramSymbolIndex index,
                                                int statementIndex, boolean privileged, boolean exprMode){
        if(ctx == null || ctx.mode == CaretContext.Mode.NONE) return Collections.emptyList();
        List<CompletionItem> results = new ArrayList<>();
        String lowerPrefix = ctx.prefix.toLowerCase(Locale.ROOT);

        if(ctx.mode == CaretContext.Mode.MEMBER){
            collectMemberCompletions(ctx, lowerPrefix, index, privileged, results);
        }else{
            collectSymbolCompletions(ctx, lowerPrefix, index, statementIndex, exprMode, results);
        }

        if(results.isEmpty()) return Collections.emptyList();
        java.util.Collections.sort(results, ORDER);
        if(results.size() > MAX_RESULTS){
            return new ArrayList<>(results.subList(0, MAX_RESULTS));
        }
        return results;
    }

    // ===== Member completion (receiver.<prefix>) =====

    private static void collectMemberCompletions(CaretContext ctx, String lowerPrefix,
                                                 ProgramSymbolIndex index, boolean privileged,
                                                 List<CompletionItem> out){
        String kind = index == null ? null : index.declaredKinds.get(ctx.receiver);
        if(kind != null){
            if("record".equals(kind)){
                List<String> fields = index.recordFields.get(ctx.receiver);
                if(fields != null){
                    for(String field : fields){
                        addMatch(out, field, field, "record field", Kind.MEMBER,
                            ctx.replaceStart, 0, lowerPrefix, 900);
                    }
                }
                return;
            }
            addDataMethodCompletions(kind, ctx, lowerPrefix, out);
            return;
        }

        // Not a declared data structure: offer unit classification postfix helpers + LAccess sensor attributes
        if(!ctx.explicitAt){
            addPostfix(out, "family()", UnitIntrinsics.FAMILY + "(" + ctx.receiver + ")",
                "-> " + UnitIntrinsics.FAMILY + "(" + ctx.receiver + ")",
                ctx.receiverStart, lowerPrefix, 760);
            addPostfix(out, "tier()", UnitIntrinsics.TIER + "(" + ctx.receiver + ")",
                "-> " + UnitIntrinsics.TIER + "(" + ctx.receiver + ")",
                ctx.receiverStart, lowerPrefix, 755);
            addPostfix(out, "planet()", UnitIntrinsics.PLANET + "(" + ctx.receiver + ")",
                "-> " + UnitIntrinsics.PLANET + "(" + ctx.receiver + ")",
                ctx.receiverStart, lowerPrefix, 750);
        }

        Collection<String> sensors = ExprCompiler.sensorMemberNames(privileged);
        for(String member : sensors){
            String insert = ctx.explicitAt ? "@" + member : member;
            String label = ctx.explicitAt ? "@" + member : member;
            addMatch(out, label, insert, "sensor @" + member, Kind.SENSOR,
                ctx.replaceStart, 0, lowerPrefix, 700);
        }
    }

    private static void addDataMethodCompletions(String kind, CaretContext ctx, String lowerPrefix,
                                                 List<CompletionItem> out){
        switch(kind){
            case "stack":
                addMethod(out, "top()", "top()", 0, "stack getter", ctx.replaceStart, lowerPrefix, 860);
                addMethod(out, "peek()", "peek()", 0, "stack alias -> top()", ctx.replaceStart, lowerPrefix, 830);
                addMethod(out, "size()", "size()", 0, "stack size", ctx.replaceStart, lowerPrefix, 850);
                addMethod(out, "count()", "count()", 0, "stack alias -> size()", ctx.replaceStart, lowerPrefix, 820);
                break;
            case "queue":
                addMethod(out, "front()", "front()", 0, "queue getter", ctx.replaceStart, lowerPrefix, 860);
                addMethod(out, "peek()", "peek()", 0, "queue alias -> front()", ctx.replaceStart, lowerPrefix, 830);
                addMethod(out, "size()", "size()", 0, "queue size", ctx.replaceStart, lowerPrefix, 850);
                addMethod(out, "count()", "count()", 0, "queue alias -> size()", ctx.replaceStart, lowerPrefix, 820);
                break;
            case "deque":
                addMethod(out, "front()", "front()", 0, "deque front", ctx.replaceStart, lowerPrefix, 860);
                addMethod(out, "back()", "back()", 0, "deque back", ctx.replaceStart, lowerPrefix, 855);
                addMethod(out, "peekFront()", "peekFront()", 0, "deque alias -> front()", ctx.replaceStart, lowerPrefix, 825);
                addMethod(out, "peekBack()", "peekBack()", 0, "deque alias -> back()", ctx.replaceStart, lowerPrefix, 820);
                addMethod(out, "size()", "size()", 0, "deque size", ctx.replaceStart, lowerPrefix, 850);
                addMethod(out, "count()", "count()", 0, "deque alias -> size()", ctx.replaceStart, lowerPrefix, 815);
                break;
            case "list":
                addMethod(out, "get(i)", "get()", -1, "list element", ctx.replaceStart, lowerPrefix, 860);
                addMethod(out, "at(i)", "at()", -1, "list alias -> get(i)", ctx.replaceStart, lowerPrefix, 830);
                addMethod(out, "find(v)", "find()", -1, "list search", ctx.replaceStart, lowerPrefix, 850);
                addMethod(out, "indexOf(v)", "indexOf()", -1, "list alias -> find(v)", ctx.replaceStart, lowerPrefix, 825);
                addMethod(out, "size()", "size()", 0, "list size", ctx.replaceStart, lowerPrefix, 845);
                addMethod(out, "length()", "length()", 0, "list alias -> size()", ctx.replaceStart, lowerPrefix, 820);
                addMethod(out, "count()", "count()", 0, "list alias -> size()", ctx.replaceStart, lowerPrefix, 815);
                break;
            case "heap":
                addMethod(out, "size()", "size()", 0, "heap size", ctx.replaceStart, lowerPrefix, 860);
                addMethod(out, "length()", "length()", 0, "heap alias -> size()", ctx.replaceStart, lowerPrefix, 825);
                addMethod(out, "count()", "count()", 0, "heap alias -> size()", ctx.replaceStart, lowerPrefix, 820);
                break;
            case "map":
                addMethod(out, "get(k)", "get()", -1, "map value", ctx.replaceStart, lowerPrefix, 860);
                addMethod(out, "lookup(k)", "lookup()", -1, "map alias -> get(k)", ctx.replaceStart, lowerPrefix, 830);
                addMethod(out, "has(k)", "has()", -1, "map contains (0/1)", ctx.replaceStart, lowerPrefix, 855);
                addMethod(out, "contains(k)", "contains()", -1, "map alias -> has(k)", ctx.replaceStart, lowerPrefix, 825);
                addMethod(out, "containsKey(k)", "containsKey()", -1, "map alias -> has(k)", ctx.replaceStart, lowerPrefix, 820);
                addMethod(out, "size()", "size()", 0, "map size", ctx.replaceStart, lowerPrefix, 845);
                break;
            case "uset":
                addMethod(out, "has(v)", "has()", -1, "set contains (0/1)", ctx.replaceStart, lowerPrefix, 860);
                addMethod(out, "contains(v)", "contains()", -1, "set alias -> has(v)", ctx.replaceStart, lowerPrefix, 830);
                addMethod(out, "size()", "size()", 0, "set size", ctx.replaceStart, lowerPrefix, 850);
                break;
            case "bitset":
                addMethod(out, "test(i)", "test()", -1, "bitset bit (0/1)", ctx.replaceStart, lowerPrefix, 860);
                addMethod(out, "get(i)", "get()", -1, "bitset alias -> test(i)", ctx.replaceStart, lowerPrefix, 830);
                addMethod(out, "count()", "count()", 0, "popcount", ctx.replaceStart, lowerPrefix, 850);
                break;
            case "chain":
                addMethod(out, "get(node)", "get()", -1, "chain node value", ctx.replaceStart, lowerPrefix, 860);
                addMethod(out, "next(node)", "next()", -1, "next node index", ctx.replaceStart, lowerPrefix, 855);
                addMethod(out, "head()", "head()", 0, "chain head node", ctx.replaceStart, lowerPrefix, 850);
                addMethod(out, "len()", "len()", 0, "chain length", ctx.replaceStart, lowerPrefix, 845);
                addMethod(out, "size()", "size()", 0, "chain alias -> len()", ctx.replaceStart, lowerPrefix, 820);
                break;
            default:
                break;
        }
    }

    // ===== Symbol completion (all fields + Expr top-level) =====

    private static void collectSymbolCompletions(CaretContext ctx, String lowerPrefix,
                                                 ProgramSymbolIndex index, int statementIndex,
                                                 boolean exprMode, List<CompletionItem> out){
        Set<String> seen = new LinkedHashSet<>();

        // 1. Function parameters in the active scope (highest priority)
        if(index != null){
            for(String param : index.paramsAt(statementIndex)){
                if(seen.add(param)){
                    addMatch(out, param, param, "param", Kind.PARAM,
                        ctx.replaceStart, 0, lowerPrefix, 950);
                }
            }

            // 2. Declared data structures
            for(String name : index.declaredKinds.keySet()){
                if(seen.add(name)){
                    String kind = index.declaredKinds.get(name);
                    addMatch(out, name, name, kind, Kind.DATA,
                        ctx.replaceStart, 0, lowerPrefix, 880);
                }
            }

            // 3. Program variables
            for(String var : index.variables){
                if(seen.add(var)){
                    addMatch(out, var, var, "var", Kind.VAR,
                        ctx.replaceStart, 0, lowerPrefix, 840);
                }
            }

            // 4. Processor-linked buildings
            for(String link : index.linkedBuildings){
                if(seen.add(link)){
                    addMatch(out, link, link, "link", Kind.BUILTIN,
                        ctx.replaceStart, 0, lowerPrefix, 780);
                }
            }
        }

        // 5. Built-in mlog variables (@unit, @this, ...)
        for(String builtin : BUILTIN_VARS){
            if(seen.add(builtin)){
                addMatch(out, builtin, builtin, "mlog builtin", Kind.BUILTIN,
                    ctx.replaceStart, 0, lowerPrefix, 620);
            }
        }

        // 5b. Full @ catalog (built-ins, LAccess sensors, and live game content + localized names)
        if(ctx.explicitAt || !lowerPrefix.isEmpty()){
            String bareQuery = lowerPrefix.startsWith("@") ? lowerPrefix.substring(1) : lowerPrefix;
            for(String v : TsCatalog.BUILTIN_AT_VARS){
                if(seen.add(v)){
                    addMatch(out, v, v, "mlog builtin", Kind.BUILTIN,
                        ctx.replaceStart, 0, lowerPrefix, 615);
                }
            }
            for(String prop : TsCatalog.sensorProperties()){
                String at = "@" + prop;
                if(seen.add(at)){
                    addMatch(out, at, at, "sensor", Kind.SENSOR,
                        ctx.replaceStart, 0, lowerPrefix, 600);
                }
            }
            for(TsCatalog.ContentEntry entry : TsCatalog.allContentEntries()){
                if(!seen.add(entry.atName)) continue;
                int score = matchScore(entry.atName, lowerPrefix);
                if(score < 0 && !bareQuery.isEmpty() && !entry.localizedName.isEmpty()){
                    score = matchScore(entry.localizedName, bareQuery);
                }
                if(score < 0) continue;
                if(!lowerPrefix.isEmpty() && entry.atName.equalsIgnoreCase(lowerPrefix)) continue;
                int base = ("item".equals(entry.typeTag) || "liquid".equals(entry.typeTag) || "unit".equals(entry.typeTag)) ? 610 : 580;
                String detail = entry.localizedName.isEmpty() ? entry.typeTag : entry.localizedName;
                out.add(new CompletionItem(entry.atName, entry.atName, detail, Kind.CONSTANT,
                    ctx.replaceStart, 0, base + score));
            }
        }

        // 6. Expr-only symbols: user/library functions, math ops, intrinsics, @__ constants
        if(exprMode){
            if(index != null){
                for(String fn : index.userFunctions){
                    if(seen.add("fn:" + fn)){
                        addMatch(out, fn + "()", fn + "()", "local func", Kind.FUNC,
                            ctx.replaceStart, -1, lowerPrefix, 810);
                    }
                }
                for(String fn : index.libraryFunctions){
                    if(seen.add("fn:" + fn)){
                        addMatch(out, fn + "()", fn + "()", "library func", Kind.FUNC,
                            ctx.replaceStart, -1, lowerPrefix, 790);
                    }
                }
            }

            for(String mathFn : ExprCompiler.knownMathFunctions()){
                if(seen.add("fn:" + mathFn)){
                    addMatch(out, mathFn + "()", mathFn + "()", "math", Kind.FUNC,
                        ctx.replaceStart, -1, lowerPrefix, 680);
                }
            }

            for(String intr : ExprIntrinsics.registeredCallNames()){
                if(seen.add("fn:" + intr)){
                    addMatch(out, intr + "()", intr + "()", "intrinsic", Kind.FUNC,
                        ctx.replaceStart, -1, lowerPrefix, 670);
                }
            }

            for(String constant : SugarConstants.names()){
                if(seen.add(constant)){
                    addMatch(out, constant, constant, "constant", Kind.CONSTANT,
                        ctx.replaceStart, 0, lowerPrefix, 660);
                }
            }
        }
    }

    private static void addMethod(List<CompletionItem> out, String label, String insertText,
                                  int cursorOffset, String detail, int replaceStart,
                                  String lowerPrefix, int baseScore){
        addMatch(out, label, insertText, detail, Kind.METHOD, replaceStart, cursorOffset, lowerPrefix, baseScore);
    }

    private static void addPostfix(List<CompletionItem> out, String label, String insertText,
                                   String detail, int receiverStart, String lowerPrefix, int baseScore){
        int match = matchScore(label, lowerPrefix);
        if(match < 0) return;
        out.add(new CompletionItem(label, insertText, detail, Kind.POSTFIX, receiverStart, 0, baseScore + match));
    }

    private static void addMatch(List<CompletionItem> out, String label, String insertText,
                                 String detail, Kind kind, int replaceStart, int cursorOffset,
                                 String lowerPrefix, int baseScore){
        int match = matchScore(label, lowerPrefix);
        if(match < 0) return;
        // Do not suggest an exact single-symbol match that changes nothing
        if(!lowerPrefix.isEmpty() && insertText.equals(lowerPrefix)) return;
        out.add(new CompletionItem(label, insertText, detail, kind, replaceStart, cursorOffset, baseScore + match));
    }

    /**
     * 5-tier fuzzy match score (matching Code View's TsCompletionEngine):
     * exact prefix > camelCase/word-boundary > substring > ordered subsequence ("存在匹配").
     * Returns -1 when it does not match.
     */
    static int matchScore(String candidate, String lowerPrefix){
        if(candidate == null || candidate.isEmpty()) return -1;
        if(lowerPrefix == null || lowerPrefix.isEmpty()) return 100;
        String lower = candidate.toLowerCase(Locale.ROOT);
        if(lower.startsWith(lowerPrefix)){
            return 450 - Math.min(200, lower.length() - lowerPrefix.length());
        }
        int idx = lower.indexOf(lowerPrefix);
        if(idx >= 0){
            boolean boundary = idx > 0 && (candidate.charAt(idx - 1) == '_' || candidate.charAt(idx - 1) == '@'
                || candidate.charAt(idx - 1) == '-' || Character.isUpperCase(candidate.charAt(idx)));
            return (boundary ? 300 : 180) - Math.min(100, idx * 4);
        }
        // Ordered subsequence match ("存在匹配"), e.g. "@ti" -> "@totalItems", "hr" -> "healthRatio"
        int qi = 0;
        for(int ci = 0; ci < lower.length() && qi < lowerPrefix.length(); ci++){
            if(lower.charAt(ci) == lowerPrefix.charAt(qi)) qi++;
        }
        if(qi == lowerPrefix.length()){
            return 100 - Math.min(80, lower.length() - lowerPrefix.length());
        }
        return -1;
    }
}

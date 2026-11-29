package logicsugar.assist;

import mindustry.logic.SugarStatements;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Headless program outline extractor for LogicSugar / MLog programs.
 *
 * <p>Extracts navigable outline entries for:
 * <ul>
 *   <li>{@link Kind#FUNC} — {@code funcdef <name> <params...>}</li>
 *   <li>{@link Kind#DATA} — {@code array}/{@code matrix}/{@code span}/{@code record}/
 *       {@code stack}/{@code queue}/{@code deque}/{@code bitset}/{@code map}/
 *       {@code uset}/{@code list}/{@code heap}/{@code chain} declarations</li>
 *   <li>{@link Kind#SECTION} — comment lines starting with {@code # ===} or {@code # ---}</li>
 * </ul></p>
 */
public final class ProgramOutline{

    public enum Kind{ FUNC, DATA, SECTION }

    public record OutlineEntry(int statementIndex, Kind kind, String label, String detail){}

    private ProgramOutline(){}

    private static final Set<String> DATA_KINDS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "array", "matrix", "span", "record", "stack", "queue", "deque", "bitset",
        "map", "uset", "list", "heap", "chain"
    )));

    /** Extracts outline entries in source order. */
    public static List<OutlineEntry> extract(String source){
        List<OutlineEntry> entries = new ArrayList<>();
        if(source == null || source.isEmpty()) return entries;

        String[] rawLines = source.replace("\r\n", "\n").split("\n", -1);
        int statementIndex = 0;

        for(String raw : rawLines){
            String trimmed = raw.trim();
            if(trimmed.isEmpty()) continue;

            if(trimmed.startsWith("#")){
                if(trimmed.startsWith("# ===") || trimmed.startsWith("# ---")){
                    String title = cleanSectionTitle(trimmed);
                    if(!title.isEmpty()){
                        entries.add(new OutlineEntry(statementIndex, Kind.SECTION, title, "section"));
                    }
                }
                continue;
            }

            String[] tokens = ProgramDiagnostics.tokenizeLine(trimmed);
            if(tokens.length == 0) continue;
            if(tokens.length == 1 && tokens[0].endsWith(":")) continue;

            String kind = tokens[0];
            if(("funcdef".equals(kind) || "funcdefc".equals(kind) || "offloaddef".equals(kind) || "offloaddefc".equals(kind)) && tokens.length >= 2){
                String name = tokens[1];
                String params = tokens.length >= 3 ? formatParams(tokens[2]) : "";
                entries.add(new OutlineEntry(statementIndex, Kind.FUNC, name, "(" + params + ")"));
            }else if(DATA_KINDS.contains(kind) && tokens.length >= 2){
                String name = tokens[1];
                entries.add(new OutlineEntry(statementIndex, Kind.DATA, name, formatDataDetail(tokens)));
            }

            statementIndex++;
        }

        // Clamp any trailing section comment that appeared after the last statement.
        if(statementIndex > 0){
            for(int i = 0; i < entries.size(); i++){
                OutlineEntry e = entries.get(i);
                if(e.statementIndex() >= statementIndex){
                    entries.set(i, new OutlineEntry(statementIndex - 1, e.kind(), e.label(), e.detail()));
                }
            }
        }
        return entries;
    }

    private static String cleanSectionTitle(String trimmed){
        // Strip leading '#' and any '=' / '-' / whitespace.
        int start = 1;
        while(start < trimmed.length()){
            char c = trimmed.charAt(start);
            if(c == '=' || c == '-' || Character.isWhitespace(c)) start++;
            else break;
        }
        int end = trimmed.length();
        while(end > start){
            char c = trimmed.charAt(end - 1);
            if(c == '=' || c == '-' || Character.isWhitespace(c)) end--;
            else break;
        }
        return trimmed.substring(start, end);
    }

    private static String formatParams(String rawToken){
        if(rawToken == null || rawToken.isEmpty() || "~".equals(rawToken)) return "";
        if(rawToken.length() >= 2 && rawToken.charAt(0) == '"' && rawToken.charAt(rawToken.length() - 1) == '"'){
            String unquoted = SugarStatements.unescapeQuoted(rawToken.substring(1, rawToken.length() - 1)).trim();
            return "~".equals(unquoted) ? "" : unquoted;
        }
        return rawToken;
    }

    private static String formatDataDetail(String[] tokens){
        String kind = tokens[0];
        if("span".equals(kind)){
            String expr = tokens.length >= 3 ? formatParams(tokens[2]) : "";
            return expr.isEmpty() ? "span" : "span " + expr;
        }
        if("record".equals(kind)){
            StringBuilder fields = new StringBuilder();
            for(int i = 2; i < tokens.length; i++){
                if("~".equals(tokens[i]) || tokens[i].isEmpty()) continue;
                if(fields.length() > 0) fields.append(", ");
                fields.append(tokens[i]);
            }
            return fields.length() == 0 ? "record" : "record(" + fields + ")";
        }
        if("matrix".equals(kind) && tokens.length >= 6){
            return "matrix " + tokens[2] + "@" + tokens[3] + " (" + tokens[4] + "x" + tokens[5] + ")";
        }
        if(tokens.length >= 5){
            return kind + " " + tokens[2] + "[" + tokens[3] + ", len " + tokens[4] + "]";
        }
        return kind;
    }
}

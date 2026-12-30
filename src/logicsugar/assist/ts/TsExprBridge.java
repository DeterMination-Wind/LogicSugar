package logicsugar.assist.ts;

import java.util.List;

/**
 * Bidirectional expression bridge between TypeScript AST expressions and LogicSugar
 * {@code ExprCompiler} syntax (e.g. {@code ** <-> ^}, {@code ^ <-> xor}, {@code Math.sin <-> sin}).
 */
public final class TsExprBridge{
    private TsExprBridge(){}

    /** Formats a TS AST expression into LogicSugar ExprCompiler expression syntax. */
    public static String toSugarExpr(TsAst.Expr expr){
        if(expr == null || expr instanceof TsAst.MissingExpr) return "0";
        if(expr instanceof TsAst.NumberLit n) return n.raw.replace("_", "");
        if(expr instanceof TsAst.BoolLit b) return b.value ? "true" : "false";
        if(expr instanceof TsAst.NullLit) return "null";
        if(expr instanceof TsAst.ColorLit c) return c.raw;
        if(expr instanceof TsAst.StringLit s) return quoteMlog(s.value);
        if(expr instanceof TsAst.IdentExpr id){
            return (id.name != null && id.name.indexOf('-') >= 0) ? ("`" + id.name + "`") : id.name;
        }
        if(expr instanceof TsAst.AtIdentExpr at) return normalizeAt(at.name);
        if(expr instanceof TsAst.TypeCastExpr cast) return toSugarExpr(cast.expr);

        if(expr instanceof TsAst.UnaryExpr u){
            String inner = toSugarExpr(u.operand);
            if(u.opKind == TsTokenBuffer.BANG) return "!(" + inner + ")";
            if(u.opKind == TsTokenBuffer.TILDE) return "~(" + inner + ")";
            if(u.opKind == TsTokenBuffer.MINUS) return "-(" + inner + ")";
            if(u.opKind == TsTokenBuffer.PLUS) return inner;
            return inner;
        }

        if(expr instanceof TsAst.BinaryExpr b){
            String l = wrapIfNeeded(b.left);
            String r = wrapIfNeeded(b.right);
            // Sugar parses unary minus looser than ^ (same caveat as JS `-a ** b`): wrap a unary
            // base so `(-a) ** b` lowers to pow(neg(a), b), not neg(pow(a, b)).
            if(b.opKind == TsTokenBuffer.POW && b.left instanceof TsAst.UnaryExpr){
                l = "(" + l + ")";
            }
            if(b.opKind == TsTokenBuffer.STRICT_NEQ){
                return "!(" + l + " === " + r + ")";
            }
            if(b.opKind == TsTokenBuffer.SLASH_SLASH){
                return l + " // " + r;
            }
            if(b.opKind == TsTokenBuffer.PERCENT_PERCENT){
                return l + " %% " + r;
            }
            String op = mapBinaryOpToSugar(b.opKind, b.opText);
            return l + " " + op + " " + r;
        }

        if(expr instanceof TsAst.TernaryExpr t){
            return "(" + toSugarExpr(t.condition) + " ? " + toSugarExpr(t.thenExpr) + " : " + toSugarExpr(t.elseExpr) + ")";
        }

        if(expr instanceof TsAst.IndexExpr idx){
            return toSugarExpr(idx.object) + "[" + toSugarExpr(idx.index) + "]";
        }

        if(expr instanceof TsAst.MemberExpr mem){
            if(!mem.hasAt && mem.object instanceof TsAst.MemberExpr inner && !inner.hasAt){
                String chained = MindustryJavaApi.resolveChainedSensor(inner.member, mem.member);
                if(chained != null){
                    return toSugarExpr(inner.object) + ".@" + chained;
                }
            }
            String obj = toSugarExpr(mem.object);
            if(mem.member == null || mem.member.isEmpty()) return obj;
            String alias = mem.hasAt ? null : MindustryJavaApi.resolveSingleSensorAlias(mem.member);
            if(alias != null){
                return obj + ".@" + alias;
            }
            if(mem.hasAt || TsCatalog.isSensorProperty(mem.member)){
                return obj + ".@" + mem.member;
            }
            return obj + "." + mem.member;
        }

        if(expr instanceof TsAst.CallExpr call){
            if(call.callee instanceof TsAst.MemberExpr outer && outer.object instanceof TsAst.MemberExpr inner && call.args.isEmpty()){
                if("items".equals(inner.member) && "total".equals(outer.member)){
                    return toSugarExpr(inner.object) + ".@totalItems";
                }
                if("items".equals(inner.member) && "first".equals(outer.member)){
                    return toSugarExpr(inner.object) + ".@firstItem";
                }
                if("liquids".equals(inner.member) && "total".equals(outer.member)){
                    return toSugarExpr(inner.object) + ".@totalLiquids";
                }
            }
            if(call.callee instanceof TsAst.MemberExpr mem && call.args.isEmpty()
                && !(mem.object instanceof TsAst.IdentExpr ns && (TsCatalog.isNamespace(ns.name) || "Math".equals(ns.name)))){
                MindustryJavaApi.MemberSpec getter = MindustryJavaApi.GETTER_METHOD_MAP.get(mem.member);
                if(getter != null && getter.sensorAccess != null){
                    String base = toSugarExpr(mem.object) + ".@" + getter.sensorAccess;
                    return getter.invertSensor ? ("(" + base + " === 0)") : base;
                }
            }
            // Math.fn(a, b) -> fn(a, b) for ExprCompiler intrinsics
            if(call.callee instanceof TsAst.MemberExpr m
                && m.object instanceof TsAst.IdentExpr id
                && ("Math".equals(id.name) || "std".equals(id.name))){
                String fn = mapMathFuncToSugar(m.member);
                if("pow".equals(fn) && call.args.size() == 2){
                    return "(" + toSugarExpr(call.args.get(0)) + " ^ " + toSugarExpr(call.args.get(1)) + ")";
                }
                if("emod".equals(fn) && call.args.size() == 2){
                    return "(" + wrapIfNeeded(call.args.get(0)) + " %% " + wrapIfNeeded(call.args.get(1)) + ")";
                }
                if("idiv".equals(fn) && call.args.size() == 2){
                    return "(" + wrapIfNeeded(call.args.get(0)) + " // " + wrapIfNeeded(call.args.get(1)) + ")";
                }
                if("floor".equals(fn) && call.args.size() == 1
                    && call.args.get(0) instanceof TsAst.BinaryExpr div
                    && div.opKind == TsTokenBuffer.SLASH){
                    return "(" + wrapIfNeeded(div.left) + " // " + wrapIfNeeded(div.right) + ")";
                }
                return fn + "(" + joinArgs(call.args) + ")";
            }
            // sensor(target, @prop) -> target.@prop inside Expr only when prop is a known LAccess property
            if(call.callee instanceof TsAst.IdentExpr id && "sensor".equals(id.name) && call.args.size() == 2){
                String target = toSugarExpr(call.args.get(0));
                String prop = toSugarExpr(call.args.get(1));
                if(TsCatalog.isSensorProperty(prop)){
                    if(!prop.startsWith("@")) prop = "@" + prop;
                    return target + "." + prop;
                }
            }
            return toSugarExpr(call.callee) + "(" + joinArgs(call.args) + ")";
        }

        return "0";
    }

    /** Formats a TS AST expression as a single mlog operand token (literal, @var, or ident). */
    public static String toMlogOperand(TsAst.Expr expr){
        if(expr == null || expr instanceof TsAst.MissingExpr) return "0";
        if(expr instanceof TsAst.NumberLit n) return n.raw.replace("_", "");
        if(expr instanceof TsAst.BoolLit b) return b.value ? "true" : "false";
        if(expr instanceof TsAst.NullLit) return "null";
        if(expr instanceof TsAst.ColorLit c) return c.raw;
        if(expr instanceof TsAst.StringLit s) return quoteMlog(s.value);
        if(expr instanceof TsAst.IdentExpr id) return id.name;
        if(expr instanceof TsAst.AtIdentExpr at) return normalizeAt(at.name);
        if(expr instanceof TsAst.TypeCastExpr cast) return toMlogOperand(cast.expr);
        if(expr instanceof TsAst.UnaryExpr u && u.opKind == TsTokenBuffer.MINUS && u.operand instanceof TsAst.NumberLit n){
            return "-" + n.raw.replace("_", "");
        }
        return null; // Complex expression: caller should hoist into a temporary variable or Expr card
    }

    public static boolean isSimpleOperand(TsAst.Expr expr){
        return toMlogOperand(expr) != null;
    }

    /** Converts a LogicSugar Expr expression string into clean code expression text. */
    public static String fromSugarExpr(String sugarExpr){
        return fromSugarExpr(sugarExpr, CodeLanguage.TS);
    }

    /** Language-aware variant of {@link #fromSugarExpr(String)}. */
    public static String fromSugarExpr(String sugarExpr, CodeLanguage lang){
        if(sugarExpr == null) return "0";
        String s = sugarExpr.trim();
        if(s.isEmpty()) return "0";
        // AST path: re-emit with target language operator precedence & syntax (including Python
        // `and`/`or`/`not`/`a if cond else b`), preserving parentheses and stripping backticks.
        String code = logicsugar.assist.expr.ExprCompiler.formatCodeExpression(s, lang == CodeLanguage.PYTHON);
        if(code != null) return code;
        // Fallback for expressions the ExprCompiler parser does not accept: textual conversion.
        // Convert LogicSugar '//' (integer division) -> Math.floor(a / b) or leave readable,
        // '^' (power in ExprCompiler) -> '**', 'xor' -> '^', '.@prop' -> '.prop'
        StringBuilder out = new StringBuilder(s.length() + 8);
        int i = 0;
        int len = s.length();
        while(i < len){
            char c = s.charAt(i);
            if(c == '"'){
                out.append(c);
                i++;
                while(i < len){
                    char ch = s.charAt(i);
                    out.append(ch);
                    if(ch == '\\' && i + 1 < len){
                        out.append(s.charAt(++i));
                    }else if(ch == '"'){
                        i++;
                        break;
                    }
                    i++;
                }
                continue;
            }
            if(c == '^'){
                out.append("**");
                i++;
                continue;
            }

            if(c == '.' && i + 1 < len && s.charAt(i + 1) == '@'){
                out.append('.');
                i += 2;
                continue;
            }
            if(c == 'x' && i + 3 <= len && s.startsWith("xor", i)
                && (i == 0 || !isWordChar(s.charAt(i - 1)))
                && (i + 3 == len || !isWordChar(s.charAt(i + 3)))){
                out.append('^');
                i += 3;
                continue;
            }
            out.append(c);
            i++;
        }
        return stripBacktickIdents(rewriteEmod(rewriteFloorDiv(out.toString())));
    }

    /** Rewrites Sugar integer division {@code a // b} to {@code Math.floor(a / b)} so it is neither
     *  misread as a TS/C++ line comment nor silently downgraded to floating-point division. */
    private static String rewriteFloorDiv(String expr){
        if(expr == null || expr.indexOf("//") < 0) return expr;
        String s = expr;
        int guard = 0;
        while(guard++ < 32){
            int idx = findUnquoted(s, "//");
            if(idx < 0) break;
            int lEnd = idx;
            while(lEnd > 0 && Character.isWhitespace(s.charAt(lEnd - 1))) lEnd--;
            int lStart = scanOperandLeft(s, lEnd);
            int rStart = idx + 2;
            while(rStart < s.length() && Character.isWhitespace(s.charAt(rStart))) rStart++;
            int rEnd = scanOperandRight(s, rStart);
            if(lStart >= lEnd || rStart >= rEnd) break;
            String lhs = s.substring(lStart, lEnd);
            String rhs = s.substring(rStart, rEnd);
            s = s.substring(0, lStart) + "Math.floor(" + lhs + " / " + rhs + ")" + s.substring(rEnd);
        }
        return s;
    }

    /** Rewrites Sugar Euclidean modulo {@code a %% b} to {@code Math.emod(a, b)}. */
    private static String rewriteEmod(String expr){
        if(expr == null || expr.indexOf("%%") < 0) return expr;
        String s = expr;
        int guard = 0;
        while(guard++ < 32){
            int idx = findUnquoted(s, "%%");
            if(idx < 0) break;
            int lEnd = idx;
            while(lEnd > 0 && Character.isWhitespace(s.charAt(lEnd - 1))) lEnd--;
            int lStart = scanOperandLeft(s, lEnd);
            int rStart = idx + 2;
            while(rStart < s.length() && Character.isWhitespace(s.charAt(rStart))) rStart++;
            int rEnd = scanOperandRight(s, rStart);
            if(lStart >= lEnd || rStart >= rEnd) break;
            String lhs = s.substring(lStart, lEnd);
            String rhs = s.substring(rStart, rEnd);
            s = s.substring(0, lStart) + "Math.emod(" + lhs + ", " + rhs + ")" + s.substring(rEnd);
        }
        return s;
    }

    /** Unwraps ExprCompiler backtick-quoted hyphenated identifiers ({@code `u-a`} -> {@code u-a}) outside strings. */
    private static String stripBacktickIdents(String expr){
        if(expr == null || expr.indexOf('`') < 0) return expr;
        StringBuilder out = new StringBuilder(expr.length());
        boolean inStr = false;
        int len = expr.length();
        for(int i = 0; i < len; i++){
            char c = expr.charAt(i);
            if(c == '"' && (i == 0 || expr.charAt(i - 1) != '\\')){
                inStr = !inStr;
                out.append(c);
                continue;
            }
            if(!inStr && c == '`'){
                int close = expr.indexOf('`', i + 1);
                if(close > i + 1){
                    out.append(expr, i + 1, close);
                    i = close;
                    continue;
                }
            }
            out.append(c);
        }
        return out.toString();
    }

    private static int findUnquoted(String s, String needle){
        boolean inStr = false;
        for(int i = 0; i + needle.length() <= s.length(); i++){
            char c = s.charAt(i);
            if(c == '"' && (i == 0 || s.charAt(i - 1) != '\\')) inStr = !inStr;
            if(!inStr && s.startsWith(needle, i)) return i;
        }
        return -1;
    }

    private static int scanOperandLeft(String s, int end){
        int i = end - 1;
        if(i < 0) return end;
        if(s.charAt(i) == ')' || s.charAt(i) == ']'){
            int depth = 0;
            while(i >= 0){
                char c = s.charAt(i);
                if(c == ')' || c == ']') depth++;
                else if(c == '(' || c == '['){ depth--; if(depth == 0){ i--; break; } }
                i--;
            }
            while(i >= 0 && (isWordChar(s.charAt(i)) || s.charAt(i) == '.' || s.charAt(i) == '@')) i--;
            return i + 1;
        }
        if(s.charAt(i) == '`'){
            int open = s.lastIndexOf('`', i - 1);
            if(open >= 0) return open;
        }
        while(i >= 0 && (isWordChar(s.charAt(i)) || s.charAt(i) == '.' || s.charAt(i) == '@')) i--;
        return i + 1;
    }

    private static int scanOperandRight(String s, int start){
        int i = start;
        if(i >= s.length()) return start;
        if(s.charAt(i) == '-' || s.charAt(i) == '+') i++;
        if(i < s.length() && s.charAt(i) == '('){
            int depth = 0;
            while(i < s.length()){
                char c = s.charAt(i++);
                if(c == '(') depth++;
                else if(c == ')'){ depth--; if(depth == 0) break; }
            }
            return i;
        }
        if(i < s.length() && s.charAt(i) == '`'){
            int close = s.indexOf('`', i + 1);
            if(close > i) return close + 1;
        }
        while(i < s.length() && (isWordChar(s.charAt(i)) || s.charAt(i) == '.' || s.charAt(i) == '@')) i++;
        if(i < s.length() && (s.charAt(i) == '(' || s.charAt(i) == '[')){
            int depth = 0;
            while(i < s.length()){
                char c = s.charAt(i++);
                if(c == '(' || c == '[') depth++;
                else if(c == ')' || c == ']'){ depth--; if(depth == 0) break; }
            }
        }
        return i;
    }

    /** Escapes a string literal for mlog / Sugar double-quoted strings. */
    public static String quoteMlog(String value){
        if(value == null) return "\"\"";
        StringBuilder sb = new StringBuilder(value.length() + 2);
        sb.append('"');
        for(int i = 0; i < value.length(); i++){
            char c = value.charAt(i);
            switch(c){
                case '\\': sb.append("\\\\"); break;
                case '"': sb.append("\\\""); break;
                case '\n': sb.append("\\n"); break;
                case '\r': break;
                case '\t': sb.append("\\t"); break;
                default: sb.append(c); break;
            }
        }
        sb.append('"');
        return sb.toString();
    }

    /** Normalizes @"custom-name" -> @custom-name for mlog. */
    public static String normalizeAt(String atToken){
        if(atToken == null) return "@null";
        if(atToken.startsWith("@\"") && atToken.endsWith("\"") && atToken.length() >= 3){
            return "@" + atToken.substring(2, atToken.length() - 1);
        }
        return atToken;
    }

    private static String wrapIfNeeded(TsAst.Expr expr){
        if(expr instanceof TsAst.BinaryExpr || expr instanceof TsAst.TernaryExpr){
            return "(" + toSugarExpr(expr) + ")";
        }
        return toSugarExpr(expr);
    }

    private static String joinArgs(List<TsAst.Expr> args){
        StringBuilder sb = new StringBuilder();
        for(int i = 0; i < args.size(); i++){
            if(i > 0) sb.append(", ");
            sb.append(toSugarExpr(args.get(i)));
        }
        return sb.toString();
    }

    private static String mapBinaryOpToSugar(int opKind, String opText){
        switch(opKind){
            case TsTokenBuffer.POW: return "^";
            case TsTokenBuffer.CARET: return "xor";
            case TsTokenBuffer.STRICT_EQ: return "===";
            case TsTokenBuffer.STRICT_NEQ: return "!==";
            case TsTokenBuffer.AND_AND: return "&&";
            case TsTokenBuffer.OR_OR: return "||";
            default: return opText;
        }
    }

    private static String mapMathFuncToSugar(String name){
        if("random".equals(name)) return "rand";
        return name;
    }

    /** Maps a TS comparison operator token to Mindustry ConditionOp name (or null). */
    public static String toConditionOp(int opKind){
        switch(opKind){
            case TsTokenBuffer.EQ: return "equal";
            case TsTokenBuffer.NEQ: return "notEqual";
            case TsTokenBuffer.LT: return "lessThan";
            case TsTokenBuffer.LTE: return "lessThanEq";
            case TsTokenBuffer.GT: return "greaterThan";
            case TsTokenBuffer.GTE: return "greaterThanEq";
            case TsTokenBuffer.STRICT_EQ: return "strictEqual";
            default: return null;
        }
    }

    /** Maps a Mindustry ConditionOp name to a TS comparison operator string. */
    public static String fromConditionOp(String condOp){
        if(condOp == null) return "==";
        switch(condOp){
            case "equal": return "==";
            case "notEqual": return "!=";
            case "lessThan": return "<";
            case "lessThanEq": return "<=";
            case "greaterThan": return ">";
            case "greaterThanEq": return ">=";
            case "strictEqual": return "===";
            case "always": return "==";
            default: return "==";
        }
    }
    private static boolean isWordChar(char c){
        return Character.isLetterOrDigit(c) || c == '_' || c == '$' || c == '@';
    }

}

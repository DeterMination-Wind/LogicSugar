package logicsugar.assist.autocomplete;

import logicsugar.assist.L10n;
import logicsugar.assist.expr.ExprCompiler;
import logicsugar.assist.expr.SugarConstants;
import mindustry.Vars;
import mindustry.ctype.ContentType;
import logicsugar.assist.ts.TsCatalog;
import mindustry.logic.LAccess;
import mindustry.logic.LStatement;
import mindustry.logic.LStatements;
import mindustry.logic.SugarStatements;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Headless validator and whitespace sanitizer for block-editor {@code TextField} inputs
 * (Issue #41: custom Android input dialogs with live syntax validation and autocomplete).
 *
 * <p>Validates three input categories:
 * <ul>
 *   <li><b>Expression fields</b> ({@code exprMode == true}): parses via {@link ExprCompiler}
 *       and reports parse errors live.</li>
 *   <li><b>Free-text fields</b> ({@code allowFreeText == true}, e.g. {@code print},
 *       {@code printfmt}, {@code comment}): preserves intentional spaces and checks quote
 *       closure when quoted.</li>
 *   <li><b>Standard mlog operands / variable names</b>: detects accidental leading/trailing
 *       whitespace (auto-trimmed in {@link ValidationResult#applyValue}), unquoted internal
 *       whitespace that would split tokens in mlog, unclosed quotes, numeric literals,
 *       built-in {@code @} symbols, and known program symbols.</li>
 * </ul>
 */
public final class BlockFieldValidator{
    public enum Severity{
        OK,
        WARN,
        ERROR
    }

    public static final class ValidationResult{
        public final Severity severity;
        public final String messageKey;
        public final String fallbackMessage;
        public final String detail;
        public final boolean hasOuterWhitespace;
        public final String applyValue;

        public ValidationResult(Severity severity, String messageKey, String fallbackMessage,
                                String detail, boolean hasOuterWhitespace, String applyValue){
            this.severity = severity;
            this.messageKey = messageKey;
            this.fallbackMessage = fallbackMessage;
            this.detail = detail == null ? "" : detail;
            this.hasOuterWhitespace = hasOuterWhitespace;
            this.applyValue = applyValue == null ? "" : applyValue;
        }

        public String localizedMessage(){
            String base = L10n.text(messageKey, fallbackMessage);
            if(!detail.isEmpty()){
                return base.contains("{0}") ? base.replace("{0}", detail) : (base + ": " + detail);
            }
            return base;
        }
    }

    private static final Set<String> KNOWN_BUILTINS = new HashSet<>(Arrays.asList(
        "@unit", "@this", "@thisx", "@thisy", "@counter", "@links", "@ipt",
        "@time", "@tick", "@second", "@minute", "@waveNumber", "@waveTime",
        "@mapw", "@maph", "@ctrlProcessor", "@ctrlPlayer", "@ctrlCommand",
        "@solid", "@air", "@client", "@clientUnit", "@clientName", "@clientTeam",
        "@clientLocale", "@clientMobile", "@server", "@pi", "@e", "@degToRad",
        "@radToDeg", "@blockCount", "@unitCount", "@itemCount", "@liquidCount"
    ));

    private BlockFieldValidator(){}

    /**
     * Returns true for statements whose text inputs legitimately carry free-form text or
     * unquoted spaces (e.g. {@code print}, {@code printfmt}, {@code comment}).
     */
    public static boolean isFreeTextStatement(LStatement st){
        return st instanceof LStatements.PrintStatement
            || st instanceof SugarStatements.PrintFmtStatement
            || st instanceof SugarStatements.CommentStatement;
    }

    /** Validates {@code raw} for a block field and computes the safe {@code applyValue}. */
    public static ValidationResult validate(String raw, boolean exprMode, boolean allowFreeText,
                                            ProgramSymbolIndex index, int statementIndex){
        String text = raw == null ? "" : raw;
        String trimmed = text.trim();
        boolean outerWs = !text.equals(trimmed);

        if(exprMode){
            return validateExpression(text, trimmed, outerWs);
        }
        if(allowFreeText){
            return validateFreeText(text);
        }
        return validateOperand(text, trimmed, outerWs, index, statementIndex);
    }

    private static ValidationResult validateExpression(String raw, String trimmed, boolean outerWs){
        if(trimmed.isEmpty()){
            return new ValidationResult(Severity.WARN,
                "logicsugar.field.val.emptyExpr", "Expression is empty", "", outerWs, "");
        }
        try{
            ExprCompiler.compile("__ls_chk", trimmed);
        }catch(Throwable t){
            String msg = t.getMessage();
            if(msg == null || msg.trim().isEmpty()) msg = t.getClass().getSimpleName();
            if(msg.length() > 80) msg = msg.substring(0, 77) + "...";
            return new ValidationResult(Severity.ERROR,
                "logicsugar.field.val.exprError", "Syntax error: {0}", msg, outerWs, trimmed);
        }
        if(outerWs){
            return new ValidationResult(Severity.WARN,
                "logicsugar.field.val.trimWs", "Outer whitespace will be trimmed on Apply", "", true, trimmed);
        }
        return new ValidationResult(Severity.OK,
            "logicsugar.field.val.validExpr", "Valid expression", "", false, trimmed);
    }

    private static ValidationResult validateFreeText(String raw){
        if(raw.isEmpty()){
            return new ValidationResult(Severity.WARN,
                "logicsugar.field.val.empty", "Empty value", "", false, raw);
        }
        String trimmed = raw.trim();
        if(trimmed.startsWith("\"") && !isClosedQuotedString(trimmed)){
            return new ValidationResult(Severity.ERROR,
                "logicsugar.field.val.unclosedQuote", "Unclosed string quote", "", false, raw);
        }
        return new ValidationResult(Severity.OK,
            "logicsugar.field.val.validText", "Valid text", "", false, raw);
    }

    private static ValidationResult validateOperand(String raw, String trimmed, boolean outerWs,
                                                    ProgramSymbolIndex index, int statementIndex){
        if(trimmed.isEmpty()){
            return new ValidationResult(Severity.WARN,
                "logicsugar.field.val.empty", "Empty value", "", outerWs, "");
        }

        // Quoted string literal
        if(trimmed.startsWith("\"")){
            if(!isClosedQuotedString(trimmed)){
                return new ValidationResult(Severity.ERROR,
                    "logicsugar.field.val.unclosedQuote", "Unclosed string quote", "", outerWs, trimmed);
            }
            if(outerWs){
                return new ValidationResult(Severity.WARN,
                    "logicsugar.field.val.trimWs", "Outer whitespace will be trimmed on Apply", "", true, trimmed);
            }
            return new ValidationResult(Severity.OK,
                "logicsugar.field.val.validString", "Valid string literal", "", false, trimmed);
        }

        // Unquoted internal whitespace splits tokens in mlog
        if(containsWhitespace(trimmed)){
            return new ValidationResult(Severity.ERROR,
                "logicsugar.field.val.unquotedSpace",
                "Spaces split tokens in mlog — wrap in \"quotes\" or remove spaces", "", outerWs, trimmed);
        }

        // Unmatched quotes inside an unquoted token
        if(trimmed.indexOf('"') >= 0){
            return new ValidationResult(Severity.ERROR,
                "logicsugar.field.val.strayQuote",
                "Unexpected quote inside identifier", "", outerWs, trimmed);
        }

        // Numeric literal (decimal, hex, binary, color %rrggbb, scientific)
        if(isNumericLiteral(trimmed)){
            if(outerWs){
                return new ValidationResult(Severity.WARN,
                    "logicsugar.field.val.trimWs", "Outer whitespace will be trimmed on Apply", "", true, trimmed);
            }
            return new ValidationResult(Severity.OK,
                "logicsugar.field.val.validNumber", "Valid number", "", false, trimmed);
        }

        // Boolean / null / void placeholder
        if("true".equals(trimmed) || "false".equals(trimmed) || "null".equals(trimmed) || "~".equals(trimmed)){
            if(outerWs){
                return new ValidationResult(Severity.WARN,
                    "logicsugar.field.val.trimWs", "Outer whitespace will be trimmed on Apply", "", true, trimmed);
            }
            return new ValidationResult(Severity.OK,
                "logicsugar.field.val.validLiteral", "Valid literal", "", false, trimmed);
        }

        // Built-in / sensor / content @symbol
        if(trimmed.startsWith("@")){
            if(trimmed.length() == 1){
                return new ValidationResult(Severity.ERROR,
                    "logicsugar.field.val.incompleteAt", "Incomplete @ symbol", "", outerWs, trimmed);
            }
            if(!isKnownAtSymbol(trimmed)){
                return new ValidationResult(Severity.WARN,
                    "logicsugar.field.val.unknownAt",
                    "Unrecognized @ symbol — check spelling", "", outerWs, trimmed);
            }
            if(outerWs){
                return new ValidationResult(Severity.WARN,
                    "logicsugar.field.val.trimWs", "Outer whitespace will be trimmed on Apply", "", true, trimmed);
            }
            return new ValidationResult(Severity.OK,
                "logicsugar.field.val.validBuiltin", "Valid built-in / content", "", false, trimmed);
        }

        // Program symbol or new variable name
        if(outerWs){
            return new ValidationResult(Severity.WARN,
                "logicsugar.field.val.trimWs", "Outer whitespace will be trimmed on Apply", "", true, trimmed);
        }
        if(isKnownSymbol(trimmed, index, statementIndex)){
            return new ValidationResult(Severity.OK,
                "logicsugar.field.val.knownSymbol", "Known symbol", "", false, trimmed);
        }
        return new ValidationResult(Severity.OK,
            "logicsugar.field.val.newVar", "New variable / identifier", "", false, trimmed);
    }

    static boolean isClosedQuotedString(String s){
        if(s == null || s.length() < 2 || s.charAt(0) != '"' || s.charAt(s.length() - 1) != '"') return false;
        int backslashes = 0;
        for(int i = s.length() - 2; i >= 1 && s.charAt(i) == '\\'; i--){
            backslashes++;
        }
        return (backslashes & 1) == 0;
    }

    private static boolean containsWhitespace(String s){
        for(int i = 0; i < s.length(); i++){
            if(Character.isWhitespace(s.charAt(i))) return true;
        }
        return false;
    }

    static boolean isNumericLiteral(String s){
        if(s == null || s.isEmpty()) return false;
        if(s.startsWith("%") && (s.length() == 7 || s.length() == 9)){
            for(int i = 1; i < s.length(); i++){
                char c = s.charAt(i);
                boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
                if(!hex) return false;
            }
            return true;
        }
        String body = s;
        if(body.charAt(0) == '-' || body.charAt(0) == '+'){
            body = body.substring(1);
            if(body.isEmpty()) return false;
        }
        if(body.startsWith("0x") || body.startsWith("0X")){
            if(body.length() <= 2) return false;
            for(int i = 2; i < body.length(); i++){
                char c = body.charAt(i);
                boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
                if(!hex) return false;
            }
            return true;
        }
        if(body.startsWith("0b") || body.startsWith("0B")){
            if(body.length() <= 2) return false;
            for(int i = 2; i < body.length(); i++){
                char c = body.charAt(i);
                if(c != '0' && c != '1') return false;
            }
            return true;
        }
        try{
            Double.parseDouble(s);
            return true;
        }catch(NumberFormatException ignored){
            return false;
        }
    }

    private static boolean isKnownAtSymbol(String token){
        if(TsCatalog.isDataPatchName(token)) return TsCatalog.isKnownAtSymbol(token);
        if(KNOWN_BUILTINS.contains(token)) return true;
        String bare = token.substring(1);
        for(LAccess acc : LAccess.all){
            if(acc.name().equals(bare)) return true;
        }
        if(SugarConstants.value(token) != null) return true;
        try{
            if(Vars.content != null){
                for(ContentType type : ContentType.all){
                    if(Vars.content.getByName(type, bare) != null) return true;
                }
            }
        }catch(Throwable ignored){
        }
        try{
            if(Vars.logicVars != null && Vars.logicVars.get(token) != null) return true;
        }catch(Throwable ignored){
        }
        String lower = token.toLowerCase(Locale.ROOT);
        for(String k : KNOWN_BUILTINS){
            if(k.toLowerCase(Locale.ROOT).equals(lower)) return true;
        }
        return false;
    }

    private static boolean isKnownSymbol(String token, ProgramSymbolIndex index, int statementIndex){
        if(index == null) return false;
        if(index.variables.contains(token)
            || index.linkedBuildings.contains(token)
            || index.declaredKinds.containsKey(token)
            || index.userFunctions.contains(token)
            || index.libraryFunctions.contains(token)){
            return true;
        }
        if(statementIndex >= 0){
            for(String p : index.paramsAt(statementIndex)){
                if(token.equals(p)) return true;
            }
        }
        return false;
    }
}

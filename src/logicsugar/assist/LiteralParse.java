package logicsugar.assist;

/** Shared identifier and integer-literal parsing used by every data module. */
public final class LiteralParse{
    private LiteralParse(){}

    public static boolean isIdentifier(String name){
        if(name == null || name.isEmpty()) return false;
        char first = name.charAt(0);
        if(!(Character.isLetter(first) || first == '_')) return false;
        for(int i = 1; i < name.length(); i++){
            char c = name.charAt(i);
            if(!(Character.isLetterOrDigit(c) || c == '_')) return false;
        }
        return true;
    }

    /** Name end for a v160 data patch token, independent of the currently loaded map. */
    public static int dataPatchNameEnd(String source, int start){
        int name = source.startsWith("@", start) ? start + 1 : start;
        int first;
        if(source.startsWith("dp-", name)) first = name + "dp-".length();
        else if(source.startsWith("status-dp-", name)) first = name + "status-dp-".length();
        else return start;
        int end = first;
        while(end < source.length()){
            char c = source.charAt(end);
            if(c != '-' && c != '_' && !Character.isLetterOrDigit(c)) break;
            end++;
        }
        while(end > first && source.charAt(end - 1) == '-') end--;
        return end > first ? end : start;
    }

    public static boolean isDataPatchConstant(String value){
        return value.startsWith("@") && dataPatchNameEnd(value, 0) == value.length();
    }

    /** Parses a plain decimal integer literal (optional leading '-'); returns null on failure. */
    public static Long parseIntLiteral(String token){
        if(token == null) return null;
        String t = token.trim();
        if(t.isEmpty()) return null;
        String digits = t.startsWith("-") ? t.substring(1) : t;
        if(digits.isEmpty()) return null;
        for(int i = 0; i < digits.length(); i++){
            char c = digits.charAt(i);
            if(c < '0' || c > '9') return null;
        }
        try{
            return Long.parseLong(t);
        }catch(NumberFormatException e){
            return null;
        }
    }
}

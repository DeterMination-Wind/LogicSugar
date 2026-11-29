package logicsugar.assist.ts;

/**
 * Supported code-view language styles. All three frontends parse into the same
 * {@link TsAst} IR and lower to vanilla-compatible Mindustry mlog via {@link TsToSugar}
 * and {@code SugarCompiler}.
 */
public enum CodeLanguage{
    TS("ts", "TS"),
    CPP("cpp", "C++"),
    PYTHON("python", "Python");

    public final String id;
    public final String displayName;

    CodeLanguage(String id, String displayName){
        this.id = id;
        this.displayName = displayName;
    }

    public static CodeLanguage fromId(String id){
        if(id != null){
            for(CodeLanguage lang : values()){
                if(lang.id.equalsIgnoreCase(id)) return lang;
            }
        }
        return TS;
    }

    public CodeLanguage next(){
        CodeLanguage[] all = values();
        return all[(ordinal() + 1) % all.length];
    }
}

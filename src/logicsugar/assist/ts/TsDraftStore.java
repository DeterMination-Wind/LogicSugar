package logicsugar.assist.ts;

import arc.Core;
import arc.util.serialization.Base64Coder;

import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Persistent local draft storage for Code View ({@code Core.settings}-backed).
 *
 * <p>Stores unfinished code drafts keyed by processor location (or {@code "lib"} for the
 * function library) so drafts survive world save/reload, map exits, reconnects, and app
 * restarts. Entries are capped at {@link #MAX_ENTRIES} (LRU eviction) and encoded with
 * Base64 so arbitrary newlines/Unicode/delimiters round-trip safely on Desktop and Android.</p>
 */
public final class TsDraftStore{
    private static final String SETTINGS_KEY = "logicsugar.ts.drafts.v1";
    private static final int MAX_ENTRIES = 32;

    public static final class Entry{
        public final String tsCode;
        public final String baseOpenedCode;
        public final CodeLanguage language;

        public Entry(String tsCode, String baseOpenedCode, CodeLanguage language){
            this.tsCode = tsCode == null ? "" : tsCode;
            this.baseOpenedCode = baseOpenedCode == null ? "" : baseOpenedCode;
            this.language = language == null ? CodeLanguage.TS : language;
        }
    }

    private TsDraftStore(){}

    public static void save(String persistentKey, Entry entry){
        if(persistentKey == null || persistentKey.isEmpty() || entry == null || Core.settings == null) return;
        Map<String, Entry> all = readAll();
        all.remove(persistentKey);
        all.put(persistentKey, entry);
        while(all.size() > MAX_ENTRIES){
            Iterator<String> it = all.keySet().iterator();
            if(it.hasNext()){
                it.next();
                it.remove();
            }else{
                break;
            }
        }
        writeAll(all);
    }

    public static Entry load(String persistentKey){
        if(persistentKey == null || persistentKey.isEmpty() || Core.settings == null) return null;
        return readAll().get(persistentKey);
    }

    public static void remove(String persistentKey){
        if(persistentKey == null || persistentKey.isEmpty() || Core.settings == null) return;
        Map<String, Entry> all = readAll();
        if(all.remove(persistentKey) != null){
            writeAll(all);
        }
    }

    private static Map<String, Entry> readAll(){
        try{
            String raw = Core.settings.getString(SETTINGS_KEY, "");
            return deserialize(raw);
        }catch(Throwable ignored){
            return new LinkedHashMap<>();
        }
    }

    private static void writeAll(Map<String, Entry> all){
        try{
            Core.settings.put(SETTINGS_KEY, serialize(all));
        }catch(Throwable ignored){
        }
    }

    public static String serialize(Map<String, Entry> map){
        if(map == null || map.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for(Map.Entry<String, Entry> e : map.entrySet()){
            String k = e.getKey();
            Entry v = e.getValue();
            if(k == null || k.isEmpty() || v == null) continue;
            if(sb.length() > 0) sb.append('\n');
            sb.append(encode(k)).append('|')
              .append(v.language.id).append('|')
              .append(encode(v.baseOpenedCode)).append('|')
              .append(encode(v.tsCode));
        }
        return sb.toString();
    }

    public static Map<String, Entry> deserialize(String raw){
        Map<String, Entry> out = new LinkedHashMap<>();
        if(raw == null || raw.isEmpty()) return out;
        String[] lines = raw.split("\\r?\\n");
        for(String line : lines){
            if(line.isEmpty()) continue;
            String[] parts = line.split("\\|", -1);
            if(parts.length != 4) continue;
            try{
                String key = decode(parts[0]);
                CodeLanguage lang = CodeLanguage.fromId(parts[1]);
                String base = decode(parts[2]);
                String code = decode(parts[3]);
                if(!key.isEmpty()){
                    out.put(key, new Entry(code, base, lang));
                }
            }catch(Throwable ignored){
            }
        }
        return out;
    }

    private static String encode(String s){
        byte[] bytes = (s == null ? "" : s).getBytes(StandardCharsets.UTF_8);
        return new String(Base64Coder.encode(bytes));
    }

    private static String decode(String b64){
        if(b64 == null || b64.isEmpty()) return "";
        return new String(Base64Coder.decode(b64), StandardCharsets.UTF_8);
    }
}

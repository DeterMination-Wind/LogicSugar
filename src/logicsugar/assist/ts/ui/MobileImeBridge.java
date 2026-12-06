package logicsugar.assist.ts.ui;

import arc.Core;
import arc.util.Log;

/**
 * Cross-platform facade for inline mobile IME input (avoids Arc's modal AlertDialog on mobile).
 *
 * <p>On Android, lazily delegates to {@link AndroidImeBridge} (pure reflection over Android SDK,
 * zero compile-time dependency on {@code android.jar}). On desktop or headless test environments,
 * degrades cleanly to a no-op backend.</p>
 */
public final class MobileImeBridge{
    public interface Client{
        String imeText();
        int imeSelectionStart();
        int imeSelectionEnd();
        boolean imeMultiline();
        void imeUpdate(String text, int selStart, int selEnd, int compStart, int compEnd);
        void imeAction();
    }

    public interface Backend{
        boolean isAvailable();
        void begin(Client client);
        void sync(Client client);
        void end(Client client);
        int getKeyboardHeightPx();
        default long getLastKeyboardDismissMillis(){ return 0L; }
        default void dismissKeyboard(){}
        default boolean isActiveClient(Client client){ return false; }
    }

    /**
     * Pure decision helper for Android {@code TextView.OnEditorActionListener}.
     *
     * <p>Android dispatches both ACTION_DOWN and ACTION_UP for Enter key events, with ACTION_UP
     * carrying {@code actionId == IME_NULL (0)}. Only ACTION_DOWN (non-repeat) fires {@code imeAction},
     * while ACTION_UP is still consumed so the hidden EditText does not insert a second newline.</p>
     */
    public static final class EnterDecision{
        public static final int KEY_ENTER = 66;          // KeyEvent.KEYCODE_ENTER
        public static final int KEY_NUMPAD_ENTER = 160;  // KeyEvent.KEYCODE_NUMPAD_ENTER
        public static final int ACTION_DOWN = 0;         // KeyEvent.ACTION_DOWN
        public static final int IME_NULL = 0;            // EditorInfo.IME_NULL
        public static final int IME_ACTION_NONE = 1;     // EditorInfo.IME_ACTION_NONE

        public final boolean consume;
        public final boolean fire;

        public EnterDecision(boolean consume, boolean fire){
            this.consume = consume;
            this.fire = fire;
        }

        public static EnterDecision of(int actionId, Integer keyCode, Integer keyAction, int repeat){
            if(keyCode != null && keyCode != KEY_ENTER && keyCode != KEY_NUMPAD_ENTER){
                return new EnterDecision(false, false);
            }
            if(keyCode != null){
                return new EnterDecision(true, keyAction != null && keyAction == ACTION_DOWN && repeat == 0);
            }
            if(actionId != IME_ACTION_NONE && actionId != IME_NULL){
                return new EnterDecision(true, true);
            }
            return new EnterDecision(false, false);
        }
    }

    private static final Backend NOOP = new Backend(){
        @Override public boolean isAvailable(){ return false; }
        @Override public void begin(Client client){}
        @Override public void sync(Client client){}
        @Override public void end(Client client){}
        @Override public int getKeyboardHeightPx(){ return 0; }
    };

    private static volatile MobileImeBridge instance;
    private final Backend backend;

    private MobileImeBridge(Backend backend){
        this.backend = backend == null ? NOOP : backend;
    }

    public static MobileImeBridge get(){
        MobileImeBridge inst = instance;
        if(inst != null) return inst;
        synchronized(MobileImeBridge.class){
            if(instance == null){
                instance = new MobileImeBridge(createBackend());
            }
            return instance;
        }
    }

    /** Test seam for headless regression tests; pass {@code null} to reset to default detection. */
    public static void setBackendForTest(Backend custom){
        synchronized(MobileImeBridge.class){
            instance = custom == null ? null : new MobileImeBridge(custom);
        }
    }

    private static Backend createBackend(){
        try{
            if(Core.app == null || !Core.app.isAndroid()){
                return NOOP;
            }
            Class<?> cls = Class.forName("logicsugar.assist.ts.ui.AndroidImeBridge");
            Object obj = cls.getDeclaredConstructor().newInstance();
            if(obj instanceof Backend b && b.isAvailable()){
                return b;
            }
        }catch(Throwable t){
            Log.warn("[LogicSugar] MobileImeBridge unavailable, falling back to Arc onscreen keyboard: @", t);
        }
        return NOOP;
    }

    public boolean isAvailable(){
        return backend.isAvailable();
    }

    public void begin(Client client){
        if(client != null) backend.begin(client);
    }

    public void sync(Client client){
        if(client != null) backend.sync(client);
    }

    public void end(Client client){
        if(client != null) backend.end(client);
    }

    public int getKeyboardHeightPx(){
        return backend.getKeyboardHeightPx();
    }

    public boolean isKeyboardVisible(){
        return backend.getKeyboardHeightPx() > 0;
    }

    public boolean isActiveClient(Client client){
        return backend.isActiveClient(client);
    }

    public boolean wasKeyboardRecentlyDismissed(long windowMs){
        long last = backend.getLastKeyboardDismissMillis();
        return last > 0L && (System.currentTimeMillis() - last) <= windowMs;
    }

    public void dismissKeyboard(){
        backend.dismissKeyboard();
    }
}

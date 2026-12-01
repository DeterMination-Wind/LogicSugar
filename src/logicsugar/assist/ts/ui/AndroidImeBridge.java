package logicsugar.assist.ts.ui;

import arc.Core;
import arc.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * Android inline IME bridge modeled directly on Workbench's {@code AndroidTextInputBridge}:
 * an invisible 1x1 native {@code android.widget.EditText} attached to Mindustry's
 * {@code android.R.id.content} FrameLayout.
 *
 * <p>Uses pure reflection so LogicSugar compiles cleanly without {@code android.jar} on desktop
 * and passes D8 desugaring and {@code CrossLoaderAccessTest} without extra dependencies.</p>
 */
final class AndroidImeBridge implements MobileImeBridge.Backend{
    // Android InputType / EditorInfo / InputMethodManager constants
    private static final int TYPE_CLASS_TEXT = 0x00000001;
    private static final int TYPE_TEXT_FLAG_MULTI_LINE = 0x00020000;
    private static final int IME_ACTION_NONE = 0x00000001;
    private static final int IME_ACTION_DONE = 0x00000006;
    private static final int IME_FLAG_NO_EXTRACT_UI = 0x10000000;
    private static final int IME_FLAG_NO_FULLSCREEN = 0x02000000;
    private static final int SHOW_IMPLICIT = 0x00000001;
    private static final int ANDROID_R_ID_CONTENT = 0x01020002;
    private static final long HIDE_DELAY_MS = 120L;

    private final boolean available;
    private Object activity;
    private Object contentContainer;
    private Object imm;
    private Object uiHandler;
    private Object proxyEditText;

    // Reflected constructors/methods cached once during init
    private Constructor<?> cEditText;
    private Constructor<?> cFrameLayoutLp;
    private Constructor<?> cRect;
    private Field fRectBottom;
    private Field fInsetsBottom;
    private Method mRunOnUiThread;
    private Method mHandlerRemoveCallbacks;
    private Method mHandlerPostDelayed;
    private Method mViewRequestFocus;
    private Method mViewClearFocus;
    private Method mViewGetWindowToken;
    private Method mViewGetRootView;
    private Method mViewGetHeight;
    private Method mViewGetWindowVisibleDisplayFrame;
    private Method mViewGetRootWindowInsets;
    private Method mViewSetAlpha;
    private Method mViewSetBackground;
    private Method mViewSetFocusable;
    private Method mViewSetFocusableInTouchMode;
    private Method mViewGetViewTreeObserver;
    private Method mVtoAddOnGlobalLayoutListener;
    private Method mViewGroupAddView;
    private Method mTextViewSetSingleLine;
    private Method mTextViewSetCursorVisible;
    private Method mTextViewSetInputType;
    private Method mTextViewSetImeOptions;
    private Method mTextViewSetText;
    private Method mTextViewGetText;
    private Method mTextViewAddTextChangedListener;
    private Method mTextViewSetOnEditorActionListener;
    private Method mEditTextSetSelection;
    private Method mImmRestartInput;
    private Method mImmShowSoftInput;
    private Method mImmHideSoftInputFromWindow;
    private Method mImmIsActive;
    private Method mSelectionGetStart;
    private Method mSelectionGetEnd;
    private Method mComposingGetStart;
    private Method mComposingGetEnd;
    private Method mKeyEventGetKeyCode;
    private Method mKeyEventGetAction;
    private Method mKeyEventGetRepeatCount;
    private Method mWindowInsetsGetInsets;
    private int imeInsetsMask;

    private Object textWatcherProxy;
    private Object editorActionListenerProxy;
    private Object layoutListenerProxy;

    // UI-thread state
    private MobileImeBridge.Client target;
    private boolean suppress;
    private boolean installed;
    private boolean wasKeyboardVisible;
    private volatile int keyboardHeightPx;
    private volatile long lastKeyboardDismissMillis;

    private final Runnable hideLater = new Runnable(){
        @Override
        public void run(){
            if(target != null) return;
            try{
                if(proxyEditText != null){
                    mViewClearFocus.invoke(proxyEditText);
                    Object token = mViewGetWindowToken.invoke(proxyEditText);
                    if(token != null){
                        mImmHideSoftInputFromWindow.invoke(imm, token, 0);
                    }
                }
                restoreGlViewFocus();
            }catch(Throwable t){
                Log.warn("[LogicSugar] AndroidImeBridge hideLater failed: @", t);
            }
        }
    };

    private final Runnable ensureShownRetry = new Runnable(){
        @Override
        public void run(){
            if(target == null || proxyEditText == null) return;
            try{
                boolean active = (Boolean)mImmIsActive.invoke(imm, proxyEditText);
                if(!active){
                    mViewRequestFocus.invoke(proxyEditText);
                    mImmRestartInput.invoke(imm, proxyEditText);
                }
                mImmShowSoftInput.invoke(imm, proxyEditText, SHOW_IMPLICIT);
            }catch(Throwable ignored){
            }
        }
    };

    AndroidImeBridge(){
        boolean ok = false;
        try{
            ok = init();
        }catch(Throwable t){
            Log.warn("[LogicSugar] AndroidImeBridge init failed: @", t);
        }
        this.available = ok;
    }

    private boolean init() throws Exception{
        Object app = Core.app;
        Class<?> activityCls = Class.forName("android.app.Activity");
        if(app == null || !activityCls.isInstance(app)){
            return false;
        }
        this.activity = app;

        Class<?> contextCls = Class.forName("android.content.Context");
        Class<?> viewCls = Class.forName("android.view.View");
        Class<?> viewGroupCls = Class.forName("android.view.ViewGroup");
        Class<?> viewGroupLpCls = Class.forName("android.view.ViewGroup$LayoutParams");
        Class<?> frameLayoutLpCls = Class.forName("android.widget.FrameLayout$LayoutParams");
        Class<?> textViewCls = Class.forName("android.widget.TextView");
        Class<?> editTextCls = Class.forName("android.widget.EditText");
        Class<?> drawableCls = Class.forName("android.graphics.drawable.Drawable");
        Class<?> textWatcherCls = Class.forName("android.text.TextWatcher");
        Class<?> editorActionListenerCls = Class.forName("android.widget.TextView$OnEditorActionListener");
        Class<?> immCls = Class.forName("android.view.inputmethod.InputMethodManager");
        Class<?> looperCls = Class.forName("android.os.Looper");
        Class<?> handlerCls = Class.forName("android.os.Handler");
        Class<?> selectionCls = Class.forName("android.text.Selection");
        Class<?> baseIcCls = Class.forName("android.view.inputmethod.BaseInputConnection");
        Class<?> spannableCls = Class.forName("android.text.Spannable");
        Class<?> keyEventCls = Class.forName("android.view.KeyEvent");
        Class<?> iBinderCls = Class.forName("android.os.IBinder");
        Class<?> rectCls = Class.forName("android.graphics.Rect");
        Class<?> vtoCls = Class.forName("android.view.ViewTreeObserver");
        Class<?> globalLayoutCls = Class.forName("android.view.ViewTreeObserver$OnGlobalLayoutListener");

        Method mFindViewById = activityCls.getMethod("findViewById", int.class);
        Method mGetSystemService = contextCls.getMethod("getSystemService", String.class);
        this.mRunOnUiThread = activityCls.getMethod("runOnUiThread", Runnable.class);

        this.contentContainer = mFindViewById.invoke(activity, ANDROID_R_ID_CONTENT);
        if(this.contentContainer == null || !viewGroupCls.isInstance(this.contentContainer)){
            return false;
        }
        this.imm = mGetSystemService.invoke(activity, "input_method");
        if(this.imm == null){
            return false;
        }

        Object mainLooper = looperCls.getMethod("getMainLooper").invoke(null);
        this.uiHandler = handlerCls.getConstructor(looperCls).newInstance(mainLooper);
        this.mHandlerRemoveCallbacks = handlerCls.getMethod("removeCallbacks", Runnable.class);
        this.mHandlerPostDelayed = handlerCls.getMethod("postDelayed", Runnable.class, long.class);

        this.cEditText = editTextCls.getConstructor(contextCls);
        this.cFrameLayoutLp = frameLayoutLpCls.getConstructor(int.class, int.class);
        this.cRect = rectCls.getConstructor();
        this.fRectBottom = rectCls.getField("bottom");

        this.mViewRequestFocus = viewCls.getMethod("requestFocus");
        this.mViewClearFocus = viewCls.getMethod("clearFocus");
        this.mViewGetWindowToken = viewCls.getMethod("getWindowToken");
        this.mViewGetRootView = viewCls.getMethod("getRootView");
        this.mViewGetHeight = viewCls.getMethod("getHeight");
        this.mViewGetWindowVisibleDisplayFrame = viewCls.getMethod("getWindowVisibleDisplayFrame", rectCls);
        this.mViewSetAlpha = viewCls.getMethod("setAlpha", float.class);
        this.mViewSetBackground = viewCls.getMethod("setBackground", drawableCls);
        this.mViewSetFocusable = viewCls.getMethod("setFocusable", boolean.class);
        this.mViewSetFocusableInTouchMode = viewCls.getMethod("setFocusableInTouchMode", boolean.class);
        this.mViewGetViewTreeObserver = viewCls.getMethod("getViewTreeObserver");
        this.mVtoAddOnGlobalLayoutListener = vtoCls.getMethod("addOnGlobalLayoutListener", globalLayoutCls);
        this.mViewGroupAddView = viewGroupCls.getMethod("addView", viewCls, viewGroupLpCls);

        this.mTextViewSetSingleLine = textViewCls.getMethod("setSingleLine", boolean.class);
        this.mTextViewSetCursorVisible = textViewCls.getMethod("setCursorVisible", boolean.class);
        this.mTextViewSetInputType = textViewCls.getMethod("setInputType", int.class);
        this.mTextViewSetImeOptions = textViewCls.getMethod("setImeOptions", int.class);
        this.mTextViewSetText = textViewCls.getMethod("setText", CharSequence.class);
        this.mTextViewGetText = textViewCls.getMethod("getText");
        this.mTextViewAddTextChangedListener = textViewCls.getMethod("addTextChangedListener", textWatcherCls);
        this.mTextViewSetOnEditorActionListener = textViewCls.getMethod("setOnEditorActionListener", editorActionListenerCls);
        this.mEditTextSetSelection = editTextCls.getMethod("setSelection", int.class, int.class);

        this.mImmRestartInput = immCls.getMethod("restartInput", viewCls);
        this.mImmShowSoftInput = immCls.getMethod("showSoftInput", viewCls, int.class);
        this.mImmHideSoftInputFromWindow = immCls.getMethod("hideSoftInputFromWindow", iBinderCls, int.class);
        this.mImmIsActive = immCls.getMethod("isActive", viewCls);

        this.mSelectionGetStart = selectionCls.getMethod("getSelectionStart", CharSequence.class);
        this.mSelectionGetEnd = selectionCls.getMethod("getSelectionEnd", CharSequence.class);
        this.mComposingGetStart = baseIcCls.getMethod("getComposingSpanStart", spannableCls);
        this.mComposingGetEnd = baseIcCls.getMethod("getComposingSpanEnd", spannableCls);

        this.mKeyEventGetKeyCode = keyEventCls.getMethod("getKeyCode");
        this.mKeyEventGetAction = keyEventCls.getMethod("getAction");
        this.mKeyEventGetRepeatCount = keyEventCls.getMethod("getRepeatCount");

        // Optional API 30+ WindowInsets.Type.ime() reflection (matches Workbench RwAndroidActivity)
        try{
            this.mViewGetRootWindowInsets = viewCls.getMethod("getRootWindowInsets");
            Class<?> wiCls = Class.forName("android.view.WindowInsets");
            Class<?> wiTypeCls = Class.forName("android.view.WindowInsets$Type");
            Class<?> insetsCls = Class.forName("android.graphics.Insets");
            this.mWindowInsetsGetInsets = wiCls.getMethod("getInsets", int.class);
            this.imeInsetsMask = (Integer)wiTypeCls.getMethod("ime").invoke(null);
            this.fInsetsBottom = insetsCls.getField("bottom");
        }catch(Throwable ignored){
            this.mViewGetRootWindowInsets = null;
            this.mWindowInsetsGetInsets = null;
        }

        this.textWatcherProxy = Proxy.newProxyInstance(
            textWatcherCls.getClassLoader(),
            new Class<?>[]{textWatcherCls},
            new InvocationHandler(){
                @Override
                public Object invoke(Object proxy, Method method, Object[] args){
                    if("afterTextChanged".equals(method.getName())){
                        pushFromProxy();
                    }
                    return null;
                }
            }
        );

        this.editorActionListenerProxy = Proxy.newProxyInstance(
            editorActionListenerCls.getClassLoader(),
            new Class<?>[]{editorActionListenerCls},
            new InvocationHandler(){
                @Override
                public Object invoke(Object proxy, Method method, Object[] args){
                    if(!"onEditorAction".equals(method.getName())){
                        return false;
                    }
                    final MobileImeBridge.Client current = target;
                    if(current == null) return false;
                    try{
                        int actionId = args != null && args.length > 1 && args[1] instanceof Integer
                            ? (Integer)args[1] : 0;
                        Object keyEvent = args != null && args.length > 2 ? args[2] : null;
                        Integer keyCode = keyEvent != null ? (Integer)mKeyEventGetKeyCode.invoke(keyEvent) : null;
                        Integer keyAction = keyEvent != null ? (Integer)mKeyEventGetAction.invoke(keyEvent) : null;
                        int repeat = keyEvent != null ? (Integer)mKeyEventGetRepeatCount.invoke(keyEvent) : 0;
                        MobileImeBridge.EnterDecision d = MobileImeBridge.EnterDecision.of(actionId, keyCode, keyAction, repeat);
                        if(d.fire && Core.app != null){
                            Core.app.post(current::imeAction);
                        }
                        return d.consume;
                    }catch(Throwable t){
                        Log.warn("[LogicSugar] AndroidImeBridge onEditorAction failed: @", t);
                        return false;
                    }
                }
            }
        );

        this.layoutListenerProxy = Proxy.newProxyInstance(
            globalLayoutCls.getClassLoader(),
            new Class<?>[]{globalLayoutCls},
            new InvocationHandler(){
                @Override
                public Object invoke(Object proxy, Method method, Object[] args){
                    if("onGlobalLayout".equals(method.getName())){
                        updateKeyboardHeightOnUiThread();
                    }
                    return null;
                }
            }
        );

        runOnUi(this::ensureInstalledOnUiThread);
        return true;
    }

    private void ensureInstalledOnUiThread(){
        if(installed && proxyEditText != null) return;
        try{
            Object et = cEditText.newInstance(activity);
            mViewSetAlpha.invoke(et, 0f);
            mViewSetBackground.invoke(et, new Object[]{null});
            mTextViewSetCursorVisible.invoke(et, false);
            mViewSetFocusable.invoke(et, true);
            mViewSetFocusableInTouchMode.invoke(et, true);
            mTextViewSetImeOptions.invoke(et, IME_FLAG_NO_EXTRACT_UI | IME_FLAG_NO_FULLSCREEN);
            mTextViewAddTextChangedListener.invoke(et, textWatcherProxy);
            mTextViewSetOnEditorActionListener.invoke(et, editorActionListenerProxy);

            Object lp = cFrameLayoutLp.newInstance(1, 1);
            mViewGroupAddView.invoke(contentContainer, et, lp);

            Object vto = mViewGetViewTreeObserver.invoke(contentContainer);
            if(vto != null){
                mVtoAddOnGlobalLayoutListener.invoke(vto, layoutListenerProxy);
            }
            proxyEditText = et;
            installed = true;
        }catch(Throwable t){
            Log.warn("[LogicSugar] AndroidImeBridge UI install failed: @", t);
        }
    }

    @Override
    public boolean isAvailable(){
        return available;
    }

    @Override
    public void begin(MobileImeBridge.Client client){
        if(!available || client == null) return;
        final Snapshot snap = Snapshot.of(client);
        runOnUi(() -> {
            ensureInstalledOnUiThread();
            if(proxyEditText == null) return;
            try{
                mHandlerRemoveCallbacks.invoke(uiHandler, hideLater);
                mHandlerRemoveCallbacks.invoke(uiHandler, ensureShownRetry);
                target = client;
                applySnapshot(snap);
                mViewRequestFocus.invoke(proxyEditText);
                mImmRestartInput.invoke(imm, proxyEditText);
                mImmShowSoftInput.invoke(imm, proxyEditText, SHOW_IMPLICIT);
                mHandlerPostDelayed.invoke(uiHandler, ensureShownRetry, 60L);
            }catch(Throwable t){
                Log.warn("[LogicSugar] AndroidImeBridge begin failed: @", t);
            }
        });
    }

    @Override
    public void sync(MobileImeBridge.Client client){
        if(!available || client == null) return;
        final Snapshot snap = Snapshot.of(client);
        runOnUi(() -> {
            if(!installed || proxyEditText == null || target != client) return;
            try{
                applySnapshot(snap);
                mImmRestartInput.invoke(imm, proxyEditText);
            }catch(Throwable t){
                Log.warn("[LogicSugar] AndroidImeBridge sync failed: @", t);
            }
        });
    }

    @Override
    public void end(MobileImeBridge.Client client){
        if(!available || client == null) return;
        runOnUi(() -> {
            if(target != client) return;
            target = null;
            try{
                mHandlerRemoveCallbacks.invoke(uiHandler, ensureShownRetry);
                mHandlerRemoveCallbacks.invoke(uiHandler, hideLater);
                mHandlerPostDelayed.invoke(uiHandler, hideLater, HIDE_DELAY_MS);
            }catch(Throwable t){
                Log.warn("[LogicSugar] AndroidImeBridge end failed: @", t);
            }
        });
    }

    @Override
    public int getKeyboardHeightPx(){
        return keyboardHeightPx;
    }

    @Override
    public long getLastKeyboardDismissMillis(){
        return lastKeyboardDismissMillis;
    }

    @Override
    public void dismissKeyboard(){
        if(!available) return;
        runOnUi(() -> {
            final MobileImeBridge.Client prev = target;
            target = null;
            lastKeyboardDismissMillis = System.currentTimeMillis();
            try{
                mHandlerRemoveCallbacks.invoke(uiHandler, ensureShownRetry);
                mHandlerRemoveCallbacks.invoke(uiHandler, hideLater);
                if(proxyEditText != null){
                    mViewClearFocus.invoke(proxyEditText);
                    Object token = mViewGetWindowToken.invoke(proxyEditText);
                    if(token != null){
                        mImmHideSoftInputFromWindow.invoke(imm, token, 0);
                    }
                }
                restoreGlViewFocus();
                if(prev != null && Core.app != null){
                    Core.app.post(() -> {
                        if(Core.scene != null && Core.scene.getKeyboardFocus() == prev){
                            Core.scene.setKeyboardFocus(null);
                        }
                    });
                }
            }catch(Throwable ignored){
            }
        });
    }

    private void applySnapshot(Snapshot s) throws Exception{
        suppress = true;
        try{
            mTextViewSetSingleLine.invoke(proxyEditText, !s.multiline);
            int inputType = s.multiline ? (TYPE_CLASS_TEXT | TYPE_TEXT_FLAG_MULTI_LINE) : TYPE_CLASS_TEXT;
            int imeOptions = IME_FLAG_NO_EXTRACT_UI | IME_FLAG_NO_FULLSCREEN
                | (s.multiline ? IME_ACTION_NONE : IME_ACTION_DONE);
            mTextViewSetInputType.invoke(proxyEditText, inputType);
            mTextViewSetImeOptions.invoke(proxyEditText, imeOptions);
            mTextViewSetText.invoke(proxyEditText, s.text);
            int len = s.text.length();
            int start = Math.max(0, Math.min(s.selStart, len));
            int end = Math.max(0, Math.min(s.selEnd, len));
            mEditTextSetSelection.invoke(proxyEditText, start, end);
        }finally{
            suppress = false;
        }
    }

    private void pushFromProxy(){
        if(suppress) return;
        final MobileImeBridge.Client current = target;
        if(current == null || proxyEditText == null) return;
        try{
            Object editable = mTextViewGetText.invoke(proxyEditText);
            if(editable == null) return;
            final String text = editable.toString();
            int selStart = (Integer)mSelectionGetStart.invoke(null, editable);
            int selEnd = (Integer)mSelectionGetEnd.invoke(null, editable);
            int compStart = -1;
            int compEnd = -1;
            try{
                compStart = (Integer)mComposingGetStart.invoke(null, editable);
                compEnd = (Integer)mComposingGetEnd.invoke(null, editable);
            }catch(Throwable ignored){
            }
            final int s0 = Math.max(0, Math.min(selStart, selEnd));
            final int s1 = Math.max(0, Math.max(selStart, selEnd));
            final int c0 = compStart;
            final int c1 = compEnd;
            if(Core.app != null){
                Core.app.post(() -> current.imeUpdate(text, s0, s1, c0, c1));
            }
        }catch(Throwable t){
            Log.warn("[LogicSugar] AndroidImeBridge push failed: @", t);
        }
    }

    private void updateKeyboardHeightOnUiThread(){
        if(contentContainer == null) return;
        try{
            Object rootView = mViewGetRootView.invoke(contentContainer);
            if(rootView == null) return;
            int kbPx = 0;

            // Prefer API 30+ WindowInsets.Type.ime() (works reliably even under FLAG_FULLSCREEN)
            if(mViewGetRootWindowInsets != null && mWindowInsetsGetInsets != null){
                try{
                    Object rootInsets = mViewGetRootWindowInsets.invoke(rootView);
                    if(rootInsets != null){
                        Object imeInsets = mWindowInsetsGetInsets.invoke(rootInsets, imeInsetsMask);
                        if(imeInsets != null){
                            kbPx = Math.max(0, fInsetsBottom.getInt(imeInsets));
                        }
                    }
                }catch(Throwable ignored){
                }
            }

            // Fallback to getWindowVisibleDisplayFrame on API < 30 or OEM ROMs reporting 0
            if(kbPx == 0){
                int rootHeight = (Integer)mViewGetHeight.invoke(rootView);
                if(rootHeight > 0){
                    Object rect = cRect.newInstance();
                    mViewGetWindowVisibleDisplayFrame.invoke(rootView, rect);
                    int visibleBottom = fRectBottom.getInt(rect);
                    int occluded = Math.max(0, rootHeight - visibleBottom);
                    if(occluded > (int)(rootHeight * 0.12f)){
                        kbPx = occluded;
                    }
                }
            }

            keyboardHeightPx = kbPx;
            boolean nowVisible = kbPx > 0;
            if(wasKeyboardVisible && !nowVisible){
                lastKeyboardDismissMillis = System.currentTimeMillis();
                if(target != null){
                    // User dismissed soft keyboard manually (e.g. IME hide button or Back gesture):
                    // hand focus back to GLSurfaceView and sync-clear Arc keyboardFocus.
                    final MobileImeBridge.Client prev = target;
                    target = null;
                    if(proxyEditText != null){
                        mViewClearFocus.invoke(proxyEditText);
                    }
                    restoreGlViewFocus();
                    if(Core.app != null){
                        Core.app.post(() -> {
                            if(Core.scene != null && Core.scene.getKeyboardFocus() == prev){
                                Core.scene.setKeyboardFocus(null);
                            }
                        });
                    }
                }
            }
            wasKeyboardVisible = nowVisible;
        }catch(Throwable ignored){
        }
    }

    private void restoreGlViewFocus(){
        try{
            if(Core.graphics == null) return;
            Method getView = Core.graphics.getClass().getMethod("getView");
            Object glView = getView.invoke(Core.graphics);
            if(glView != null){
                mViewRequestFocus.invoke(glView);
            }
        }catch(Throwable ignored){
        }
    }

    private void runOnUi(Runnable task){
        try{
            mRunOnUiThread.invoke(activity, task);
        }catch(Throwable t){
            Log.warn("[LogicSugar] AndroidImeBridge runOnUiThread failed: @", t);
        }
    }

    private static final class Snapshot{
        final String text;
        final int selStart;
        final int selEnd;
        final boolean multiline;

        Snapshot(String text, int selStart, int selEnd, boolean multiline){
            this.text = text == null ? "" : text;
            this.selStart = selStart;
            this.selEnd = selEnd;
            this.multiline = multiline;
        }

        static Snapshot of(MobileImeBridge.Client c){
            return new Snapshot(c.imeText(), c.imeSelectionStart(), c.imeSelectionEnd(), c.imeMultiline());
        }
    }
}

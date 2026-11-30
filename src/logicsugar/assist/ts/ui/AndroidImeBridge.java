package logicsugar.assist.ts.ui;

import arc.Core;
import arc.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * Android inline IME bridge using an invisible 1x1 native {@code android.widget.EditText}
 * attached to Mindustry's {@code android.R.id.content} FrameLayout.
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

    // Reflected methods cached once during init
    private Method mRunOnUiThread;
    private Method mHandlerRemoveCallbacks;
    private Method mHandlerPostDelayed;
    private Method mViewRequestFocus;
    private Method mViewClearFocus;
    private Method mViewGetWindowToken;
    private Method mViewGetRootView;
    private Method mViewGetHeight;
    private Method mViewGetWindowVisibleDisplayFrame;
    private Method mTextViewSetInputType;
    private Method mTextViewSetImeOptions;
    private Method mTextViewSetText;
    private Method mTextViewGetText;
    private Method mEditTextSetSelection;
    private Method mImmRestartInput;
    private Method mImmShowSoftInput;
    private Method mImmHideSoftInputFromWindow;
    private Method mSelectionGetStart;
    private Method mSelectionGetEnd;
    private Method mComposingGetStart;
    private Method mComposingGetEnd;
    private Method mKeyEventGetKeyCode;
    private Method mKeyEventGetAction;
    private Method mKeyEventGetRepeatCount;
    private Constructor<?> cRect;
    private Field fRectBottom;

    // UI-thread state
    private MobileImeBridge.Client target;
    private boolean suppress;
    private volatile int keyboardHeightPx;
    private volatile boolean installed;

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

        this.mViewRequestFocus = viewCls.getMethod("requestFocus");
        this.mViewClearFocus = viewCls.getMethod("clearFocus");
        this.mViewGetWindowToken = viewCls.getMethod("getWindowToken");
        this.mViewGetRootView = viewCls.getMethod("getRootView");
        this.mViewGetHeight = viewCls.getMethod("getHeight");
        this.mViewGetWindowVisibleDisplayFrame = viewCls.getMethod("getWindowVisibleDisplayFrame", rectCls);

        this.mTextViewSetInputType = textViewCls.getMethod("setInputType", int.class);
        this.mTextViewSetImeOptions = textViewCls.getMethod("setImeOptions", int.class);
        this.mTextViewSetText = textViewCls.getMethod("setText", CharSequence.class);
        this.mTextViewGetText = textViewCls.getMethod("getText");
        this.mEditTextSetSelection = editTextCls.getMethod("setSelection", int.class, int.class);

        this.mImmRestartInput = immCls.getMethod("restartInput", viewCls);
        this.mImmShowSoftInput = immCls.getMethod("showSoftInput", viewCls, int.class);
        this.mImmHideSoftInputFromWindow = immCls.getMethod("hideSoftInputFromWindow", iBinderCls, int.class);

        this.mSelectionGetStart = selectionCls.getMethod("getSelectionStart", CharSequence.class);
        this.mSelectionGetEnd = selectionCls.getMethod("getSelectionEnd", CharSequence.class);
        this.mComposingGetStart = baseIcCls.getMethod("getComposingSpanStart", spannableCls);
        this.mComposingGetEnd = baseIcCls.getMethod("getComposingSpanEnd", spannableCls);

        this.mKeyEventGetKeyCode = keyEventCls.getMethod("getKeyCode");
        this.mKeyEventGetAction = keyEventCls.getMethod("getAction");
        this.mKeyEventGetRepeatCount = keyEventCls.getMethod("getRepeatCount");

        this.cRect = rectCls.getConstructor();
        this.fRectBottom = rectCls.getField("bottom");

        final Constructor<?> editTextCtor = editTextCls.getConstructor(contextCls);
        final Constructor<?> lpCtor = frameLayoutLpCls.getConstructor(int.class, int.class);
        final Method mSetAlpha = viewCls.getMethod("setAlpha", float.class);
        final Method mSetBackground = viewCls.getMethod("setBackground", drawableCls);
        final Method mSetFocusable = viewCls.getMethod("setFocusable", boolean.class);
        final Method mSetFocusableInTouchMode = viewCls.getMethod("setFocusableInTouchMode", boolean.class);
        final Method mSetCursorVisible = textViewCls.getMethod("setCursorVisible", boolean.class);
        final Method mAddTextChangedListener = textViewCls.getMethod("addTextChangedListener", textWatcherCls);
        final Method mSetOnEditorActionListener = textViewCls.getMethod("setOnEditorActionListener", editorActionListenerCls);
        final Method mAddView = viewGroupCls.getMethod("addView", viewCls, viewGroupLpCls);
        final Method mGetViewTreeObserver = viewCls.getMethod("getViewTreeObserver");
        final Method mAddOnGlobalLayoutListener = vtoCls.getMethod("addOnGlobalLayoutListener", globalLayoutCls);

        final Object textWatcher = Proxy.newProxyInstance(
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

        final Object editorActionListener = Proxy.newProxyInstance(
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

        final Object layoutListener = Proxy.newProxyInstance(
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

        runOnUi(() -> {
            try{
                Object et = editTextCtor.newInstance(activity);
                mSetAlpha.invoke(et, 0f);
                mSetBackground.invoke(et, new Object[]{null});
                mSetCursorVisible.invoke(et, false);
                mSetFocusable.invoke(et, true);
                mSetFocusableInTouchMode.invoke(et, true);
                mTextViewSetImeOptions.invoke(et, IME_FLAG_NO_EXTRACT_UI | IME_FLAG_NO_FULLSCREEN);
                mAddTextChangedListener.invoke(et, textWatcher);
                mSetOnEditorActionListener.invoke(et, editorActionListener);

                Object lp = lpCtor.newInstance(1, 1);
                mAddView.invoke(contentContainer, et, lp);

                Object vto = mGetViewTreeObserver.invoke(contentContainer);
                if(vto != null){
                    mAddOnGlobalLayoutListener.invoke(vto, layoutListener);
                }
                proxyEditText = et;
                installed = true;
            }catch(Throwable t){
                Log.warn("[LogicSugar] AndroidImeBridge UI install failed: @", t);
            }
        });
        return true;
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
            if(!installed || proxyEditText == null) return;
            try{
                mHandlerRemoveCallbacks.invoke(uiHandler, hideLater);
                target = client;
                applySnapshot(snap);
                mViewRequestFocus.invoke(proxyEditText);
                mImmRestartInput.invoke(imm, proxyEditText);
                mImmShowSoftInput.invoke(imm, proxyEditText, SHOW_IMPLICIT);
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

    private void applySnapshot(Snapshot s) throws Exception{
        suppress = true;
        try{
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
            int rootHeight = (Integer)mViewGetHeight.invoke(rootView);
            if(rootHeight <= 0) return;
            Object rect = cRect.newInstance();
            mViewGetWindowVisibleDisplayFrame.invoke(rootView, rect);
            int visibleBottom = fRectBottom.getInt(rect);
            int occluded = Math.max(0, rootHeight - visibleBottom);
            // Ignore small system navigation bar insets (< 12% of screen height).
            keyboardHeightPx = occluded > (int)(rootHeight * 0.12f) ? occluded : 0;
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

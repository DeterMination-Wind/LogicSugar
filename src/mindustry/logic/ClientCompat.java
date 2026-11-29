package mindustry.logic;

import arc.func.Cons;
import arc.func.Prov;
import arc.scene.Element;
import arc.util.Log;
import mindustry.core.Version;
import mindustry.logic.LCanvas.JumpButton;
import mindustry.logic.LCanvas.JumpCurve;
import mindustry.logic.LCanvas.StatementElem;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;

/**
 * Runtime compatibility helpers for Mindustry client forks (notably Foo's Client), where
 * {@link LCanvas.JumpButton} uses a 2-argument constructor, lacks the {@code elem} field, and
 * {@link LCanvas.JumpCurve} lacks dynamic jump-height APIs such as {@code prepareHeight()}.
 *
 * <p>All optional members are probed reflectively once at class load so vanilla builds use the
 * full feature set while Foo's Client never links missing fields, constructors, or methods.</p>
 */
public final class ClientCompat{
    private static final boolean FOOS_CLIENT = detectFoosClient();
    private static final Field JUMP_BUTTON_ELEM = optionalField(JumpButton.class, "elem");
    private static final Constructor<JumpButton> JUMP_BUTTON_CTOR_3 =
        optionalCtor(JumpButton.class, Prov.class, Cons.class, StatementElem.class);
    private static final Constructor<JumpButton> JUMP_BUTTON_CTOR_2 =
        optionalCtor(JumpButton.class, Prov.class, Cons.class);
    private static final boolean DYNAMIC_JUMP_HEIGHT = hasMethod(JumpCurve.class, "prepareHeight");

    private ClientCompat(){}

    /** Returns true when running on Foo's Client (detected via {@code Version.clientVersion}). */
    public static boolean isFoosClient(){
        return FOOS_CLIENT;
    }

    /** Returns true when {@link JumpCurve#prepareHeight()} and dynamic jump-height fields exist. */
    public static boolean hasDynamicJumpHeight(){
        return DYNAMIC_JUMP_HEIGHT;
    }

    /**
     * Instantiates {@link JumpButton} using the vanilla 3-arg constructor when available, or
     * falls back to Foo's Client's 2-arg constructor.
     */
    public static JumpButton createJumpButton(Prov<StatementElem> getter, Cons<StatementElem> setter, StatementElem elem){
        try{
            if(JUMP_BUTTON_CTOR_3 != null){
                return JUMP_BUTTON_CTOR_3.newInstance(getter, setter, elem);
            }
            if(JUMP_BUTTON_CTOR_2 != null){
                return JUMP_BUTTON_CTOR_2.newInstance(getter, setter);
            }
        }catch(ReflectiveOperationException e){
            throw new RuntimeException("Failed to construct LCanvas.JumpButton", e);
        }
        throw new IllegalStateException("No compatible LCanvas.JumpButton constructor found.");
    }

    /**
     * Resolves the owning {@link StatementElem} for a {@link JumpButton}.
     *
     * <p>Reads {@code JumpButton.elem} via reflection when present (vanilla Mindustry), and falls
     * back to the scene hierarchy ({@code button.parent.parent} and enclosing ancestors) on Foo's
     * Client where {@code JumpButton.elem} does not exist.</p>
     */
    public static StatementElem jumpButtonElem(JumpButton button){
        if(button == null) return null;
        if(JUMP_BUTTON_ELEM != null){
            try{
                Object value = JUMP_BUTTON_ELEM.get(button);
                if(value instanceof StatementElem se) return se;
            }catch(IllegalAccessException e){
                Log.warn("[LogicSugar] failed to read JumpButton.elem: @", e);
            }
        }
        Element parent = button.parent;
        if(parent != null && parent.parent instanceof StatementElem se){
            return se;
        }
        for(Element cur = parent; cur != null; cur = cur.parent){
            if(cur instanceof StatementElem se) return se;
        }
        return null;
    }

    private static boolean detectFoosClient(){
        try{
            Version.class.getField("clientVersion");
            return true;
        }catch(NoSuchFieldException ignored){
            try{
                Version.class.getDeclaredField("clientVersion");
                return true;
            }catch(NoSuchFieldException ignored2){
                return false;
            }
        }
    }

    private static Field optionalField(Class<?> type, String name){
        try{
            return type.getField(name);
        }catch(NoSuchFieldException ignored){
            return null;
        }
    }

    private static <T> Constructor<T> optionalCtor(Class<T> type, Class<?>... params){
        try{
            return type.getConstructor(params);
        }catch(NoSuchMethodException ignored){
            return null;
        }
    }

    private static boolean hasMethod(Class<?> type, String name, Class<?>... params){
        try{
            type.getMethod(name, params);
            return true;
        }catch(NoSuchMethodException ignored){
            return false;
        }
    }
}

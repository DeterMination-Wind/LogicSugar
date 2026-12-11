package logicsugar.assist.ts.ui;

import arc.ApplicationListener;
import arc.Core;
import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.Pixmap;
import arc.graphics.Texture;
import arc.graphics.g2d.NinePatch;
import arc.graphics.g2d.TextureRegion;
import arc.scene.style.BaseDrawable;
import arc.scene.style.Drawable;
import arc.scene.style.NinePatchDrawable;
import arc.scene.style.TextureRegionDrawable;
import arc.scene.ui.layout.Scl;
import mindustry.gen.Tex;
import mindustry.ui.Styles;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Arc Rustwright dark editor theme primitives: exact color tokens, GL-lifecycle-safe
 * anti-aliased 9-patch rounded rectangles, smooth pill bars, and crisp thin-stroke 48x48 icons.
 *
 * <p>Tracks GL context epochs via {@link ApplicationListener#resume()} and UI scale changes so
 * unmanaged {@link Pixmap}-backed textures are cleanly disposed and lazily regenerated after
 * Android background/resume or UI scale adjustments — preventing black blocks and VRAM leaks.</p>
 */
public final class RustwrightTheme{
    // Exact Rustwright dark palette
    public static final Color BG_CANVAS = Color.valueOf("18191c");
    public static final Color BG_TOPBAR = Color.valueOf("17181b");
    public static final Color BG_STRIP = Color.valueOf("1b1c20");
    public static final Color BG_CARD = Color.valueOf("202124");
    public static final Color BG_PILL = Color.valueOf("2a2b2e");
    public static final Color BG_PILL_SEL = Color.valueOf("353942");
    public static final Color BG_SYMBOL_BAR = Color.valueOf("1c1d20");
    public static final Color BG_TAB_KEY = Color.valueOf("26282e");
    public static final Color BORDER_CARD = Color.valueOf("32353c");
    public static final Color DIVIDER = Color.valueOf("2a2c32");
    public static final Color ACTIVE_LINE = Color.valueOf("24262b");

    public static final Color ACCENT_BLUE = Color.valueOf("4c9cf0");
    public static final Color ACCENT_ORANGE = Color.valueOf("c46b3c");
    public static final Color ACCENT_CRUMB = Color.valueOf("d4816b");
    public static final Color WARN_AMBER = Color.valueOf("d4a72c");
    public static final Color ERR_RED = Color.valueOf("e5534b");

    public static final Color TEXT_PRIMARY = Color.valueOf("e6e8ec");
    public static final Color TEXT_MUTED = Color.valueOf("949aa6");
    public static final Color TEXT_SUBTLE = Color.valueOf("696f7a");
    public static final Color ICON_DISABLED = Color.valueOf("505560");

    public enum Glyph{
        BACK,
        SEARCH,
        UNDO,
        REDO,
        SAVE,
        DOC,
        MORE,
        TAB,
        CHEVRON_RIGHT,
        CHEVRON_UP
    }

    private static final Map<String, Drawable> DRAWABLE_CACHE = new HashMap<>();
    private static final Map<Glyph, TextureRegionDrawable> ICON_CACHE = new HashMap<>();
    private static final List<Texture> OWNED_TEXTURES = new ArrayList<>();
    private static int glEpoch = 0;
    private static float cachedScl = -1f;
    private static boolean lifecycleHooked = false;

    private RustwrightTheme(){}

    private static boolean hasGl(){
        return Core.gl != null && Core.graphics != null;
    }

    private static void ensureLifecycleHooked(){
        if(lifecycleHooked || Core.app == null) return;
        lifecycleHooked = true;
        Core.app.addListener(new ApplicationListener(){
            @Override public void init(){}
            @Override public void update(){}
            @Override public void resize(int width, int height){}
            @Override public void pause(){}
            @Override public void exit(){}
            // Android desugars ApplicationListener default methods to abstract; override it explicitly.
            @Override public void fileDropped(arc.files.Fi file){}

            @Override
            public void resume(){
                invalidateCache();
            }

            @Override
            public void dispose(){
                invalidateCache();
            }
        });
    }

    /** Disposes all Pixmap-backed textures and bumps {@code glEpoch} so lazy proxies regenerate cleanly. */
    public static void invalidateCache(){
        if(hasGl()){
            try{
                Draw.flush();
            }catch(Throwable ignored){
            }
        }
        for(Texture tex : OWNED_TEXTURES){
            try{
                if(tex != null) tex.dispose();
            }catch(Throwable ignored){
            }
        }
        OWNED_TEXTURES.clear();
        DRAWABLE_CACHE.clear();
        ICON_CACHE.clear();
        glEpoch++;
        cachedScl = -1f;
    }

    private static void checkScaleEpoch(){
        float cur = Scl.scl(1f);
        if(cachedScl > 0f && Math.abs(cur - cachedScl) > 0.01f){
            invalidateCache();
        }
        cachedScl = cur;
    }

    public static Drawable solid(Color color){
        if(Tex.whiteui instanceof TextureRegionDrawable trd){
            return trd.tint(color);
        }
        return Styles.black9;
    }

    /**
     * Returns a GL-lifecycle-safe lazy proxy for an anti-aliased rounded rectangle {@link NinePatchDrawable}.
     * Automatically regenerates after Android GL context loss or UI scale changes.
     */
    public static Drawable roundRect(Color fill, Color border, int radiusDp, float borderDp){
        if(!hasGl()) return solid(fill);
        ensureLifecycleHooked();
        return new ManagedDrawable(){
            @Override
            protected Drawable resolve(){
                return buildRoundRect(fill, border, radiusDp, borderDp);
            }
        };
    }

    /** Returns a smooth fixed-aspect pill bar drawable (safe at tiny heights like 3.5dp without NinePatch overflow). */
    public static Drawable pillBar(Color color){
        if(!hasGl()) return solid(color);
        ensureLifecycleHooked();
        return new ManagedDrawable(96f, 12f){
            @Override
            protected Drawable resolve(){
                return buildPillBar(color);
            }
        };
    }

    /** Returns a GL-lifecycle-safe crisp white anti-aliased 48x48 stroke icon drawable. */
    public static Drawable icon(Glyph glyph){
        if(!hasGl()){
            return Tex.whiteui instanceof TextureRegionDrawable trd ? trd : new TextureRegionDrawable();
        }
        ensureLifecycleHooked();
        return new ManagedDrawable(48f, 48f){
            @Override
            protected Drawable resolve(){
                return buildIcon(glyph);
            }
        };
    }

    private abstract static class ManagedDrawable extends BaseDrawable{
        private Drawable delegate;
        private int delegateEpoch = -1;

        ManagedDrawable(){
        }

        ManagedDrawable(float minW, float minH){
            setMinWidth(minW);
            setMinHeight(minH);
        }

        protected abstract Drawable resolve();

        private Drawable current(){
            checkScaleEpoch();
            if(delegate == null || delegateEpoch != glEpoch){
                delegate = resolve();
                delegateEpoch = glEpoch;
            }
            return delegate;
        }

        @Override
        public void draw(float x, float y, float width, float height){
            Drawable d = current();
            if(d != null) d.draw(x, y, width, height);
        }

        @Override
        public void draw(float x, float y, float originX, float originY, float width, float height,
                         float scaleX, float scaleY, float rotation){
            Drawable d = current();
            if(d != null) d.draw(x, y, originX, originY, width, height, scaleX, scaleY, rotation);
        }
    }

    private static Drawable buildRoundRect(Color fill, Color border, int radiusDp, float borderDp){
        int r = Math.max(2, Math.round(Scl.scl(radiusDp)));
        r = Math.min(r, 36);
        float bw = border != null ? Math.max(1.2f, Scl.scl(borderDp)) : 0f;
        String key = "rr|" + fill + "|" + (border != null ? border : "none") + "|" + r + "|" + Math.round(bw * 10f);
        Drawable cached = DRAWABLE_CACHE.get(key);
        if(cached != null) return cached;

        int pad = r + Math.max(2, (int)Math.ceil(bw));
        int size = pad * 2 + 4;
        Pixmap pm = new Pixmap(size, size);
        // Pre-fill transparent pixels with fill RGB (alpha=0) to avoid dark-halo linear filtering
        int clearRgb = ((Math.round(fill.r * 255f) & 0xFF) << 24)
            | ((Math.round(fill.g * 255f) & 0xFF) << 16)
            | ((Math.round(fill.b * 255f) & 0xFF) << 8);
        pm.fill(clearRgb);

        float half = size * 0.5f;
        float bx = half - 0.5f;
        float by = half - 0.5f;
        Color tmp = new Color();
        for(int py = 0; py < size; py++){
            for(int px = 0; px < size; px++){
                float dx = Math.abs((px + 0.5f) - half) - (bx - r);
                float dy = Math.abs((py + 0.5f) - half) - (by - r);
                float qx = Math.max(dx, 0f);
                float qy = Math.max(dy, 0f);
                float dist = (float)Math.sqrt(qx * qx + qy * qy) + Math.min(Math.max(dx, dy), 0f) - r;

                float outerCov = clamp01(0.5f - dist);
                if(outerCov <= 0f) continue;

                if(border != null && bw > 0f){
                    float innerCov = clamp01(0.5f - (dist + bw));
                    float bWeight = outerCov - innerCov;
                    float totalA = innerCov * fill.a + bWeight * border.a;
                    if(totalA <= 0.001f) continue;
                    float inv = 1f / totalA;
                    tmp.set(
                        (fill.r * fill.a * innerCov + border.r * border.a * bWeight) * inv,
                        (fill.g * fill.a * innerCov + border.g * border.a * bWeight) * inv,
                        (fill.b * fill.a * innerCov + border.b * border.a * bWeight) * inv,
                        totalA
                    );
                }else{
                    tmp.set(fill.r, fill.g, fill.b, fill.a * outerCov);
                }
                pm.setRaw(px, py, tmp.rgba8888());
            }
        }

        Texture tex = new Texture(pm);
        tex.setFilter(Texture.TextureFilter.linear);
        pm.dispose();
        OWNED_TEXTURES.add(tex);

        NinePatch patch = new NinePatch(new TextureRegion(tex), pad, pad, pad, pad);
        NinePatchDrawable drawable = new NinePatchDrawable(patch);
        DRAWABLE_CACHE.put(key, drawable);
        return drawable;
    }

    private static Drawable buildPillBar(Color color){
        String key = "pill|" + color;
        Drawable cached = DRAWABLE_CACHE.get(key);
        if(cached != null) return cached;

        int w = 96;
        int h = 12;
        float r = h * 0.5f - 0.5f;
        Pixmap pm = new Pixmap(w, h);
        int clearRgb = ((Math.round(color.r * 255f) & 0xFF) << 24)
            | ((Math.round(color.g * 255f) & 0xFF) << 16)
            | ((Math.round(color.b * 255f) & 0xFF) << 8);
        pm.fill(clearRgb);

        Color tmp = new Color();
        float cy = h * 0.5f;
        float leftCx = r + 0.5f;
        float rightCx = w - r - 0.5f;
        for(int py = 0; py < h; py++){
            for(int px = 0; px < w; px++){
                float fx = px + 0.5f;
                float fy = py + 0.5f;
                float cx = Math.max(leftCx, Math.min(rightCx, fx));
                float dx = fx - cx;
                float dy = fy - cy;
                float dist = (float)Math.sqrt(dx * dx + dy * dy) - r;
                float cov = clamp01(0.5f - dist);
                if(cov > 0f){
                    tmp.set(color.r, color.g, color.b, color.a * cov);
                    pm.setRaw(px, py, tmp.rgba8888());
                }
            }
        }

        Texture tex = new Texture(pm);
        tex.setFilter(Texture.TextureFilter.linear);
        pm.dispose();
        OWNED_TEXTURES.add(tex);

        TextureRegionDrawable drawable = new TextureRegionDrawable(new TextureRegion(tex));
        DRAWABLE_CACHE.put(key, drawable);
        return drawable;
    }

    private static TextureRegionDrawable buildIcon(Glyph glyph){
        TextureRegionDrawable cached = ICON_CACHE.get(glyph);
        if(cached != null) return cached;

        final int S = 48;
        Pixmap pm = new Pixmap(S, S);
        // Transparent white prevents dark-halo artifacts under TextureFilter.linear
        pm.fill(0xFFFFFF00);
        float sw = 2.6f;

        switch(glyph){
            case BACK:
                drawSegment(pm, 11f, 24f, 37f, 24f, sw);
                drawSegment(pm, 11f, 24f, 21f, 14f, sw);
                drawSegment(pm, 11f, 24f, 21f, 34f, sw);
                break;
            case SEARCH:
                drawRing(pm, 21f, 21f, 10.5f, sw);
                drawSegment(pm, 28.8f, 28.8f, 37.5f, 37.5f, sw * 1.1f);
                break;
            case UNDO:
                drawSegment(pm, 11f, 21f, 26f, 21f, sw);
                drawSegment(pm, 11f, 21f, 18.5f, 13.5f, sw);
                drawSegment(pm, 11f, 21f, 18.5f, 28.5f, sw);
                drawArc(pm, 26f, 28.5f, 7.5f, -90f, 90f, sw);
                drawSegment(pm, 20f, 36f, 26f, 36f, sw);
                break;
            case REDO:
                drawSegment(pm, 37f, 21f, 22f, 21f, sw);
                drawSegment(pm, 37f, 21f, 29.5f, 13.5f, sw);
                drawSegment(pm, 37f, 21f, 29.5f, 28.5f, sw);
                drawArc(pm, 22f, 28.5f, 7.5f, 90f, 270f, sw);
                drawSegment(pm, 22f, 36f, 28f, 36f, sw);
                break;
            case SAVE:
                drawRoundedBoxOutline(pm, 10f, 10f, 38f, 38f, 3f, sw);
                drawSegment(pm, 16f, 10f, 16f, 20f, sw);
                drawSegment(pm, 31f, 10f, 31f, 20f, sw);
                drawSegment(pm, 16f, 20f, 31f, 20f, sw);
                drawSegment(pm, 15f, 27f, 33f, 27f, sw);
                drawSegment(pm, 15f, 27f, 15f, 38f, sw);
                drawSegment(pm, 33f, 27f, 33f, 38f, sw);
                break;
            case DOC:
                drawSegment(pm, 13f, 9f, 28f, 9f, sw);
                drawSegment(pm, 28f, 9f, 35f, 16f, sw);
                drawSegment(pm, 35f, 16f, 35f, 39f, sw);
                drawSegment(pm, 13f, 39f, 35f, 39f, sw);
                drawSegment(pm, 13f, 9f, 13f, 39f, sw);
                drawSegment(pm, 28f, 9f, 28f, 16f, sw);
                drawSegment(pm, 28f, 16f, 35f, 16f, sw);
                drawSegment(pm, 18f, 24f, 30f, 24f, sw * 0.85f);
                drawSegment(pm, 18f, 31f, 27f, 31f, sw * 0.85f);
                break;
            case MORE:
                drawDisc(pm, 24f, 13f, 2.7f);
                drawDisc(pm, 24f, 24f, 2.7f);
                drawDisc(pm, 24f, 35f, 2.7f);
                break;
            case TAB:
                drawSegment(pm, 11f, 24f, 30f, 24f, sw);
                drawSegment(pm, 30f, 24f, 22.5f, 16.5f, sw);
                drawSegment(pm, 30f, 24f, 22.5f, 31.5f, sw);
                drawSegment(pm, 35.5f, 14f, 35.5f, 34f, sw);
                break;
            case CHEVRON_RIGHT:
                drawSegment(pm, 19f, 13f, 30f, 24f, sw);
                drawSegment(pm, 30f, 24f, 19f, 35f, sw);
                break;
            case CHEVRON_UP:
                drawSegment(pm, 13f, 29f, 24f, 18f, sw);
                drawSegment(pm, 24f, 18f, 35f, 29f, sw);
                break;
        }

        Texture tex = new Texture(pm);
        tex.setFilter(Texture.TextureFilter.linear);
        pm.dispose();
        OWNED_TEXTURES.add(tex);

        TextureRegionDrawable drawable = new TextureRegionDrawable(new TextureRegion(tex));
        ICON_CACHE.put(glyph, drawable);
        return drawable;
    }

    private static void blendWhite(Pixmap pm, int x, int y, float alpha){
        if(x < 0 || y < 0 || x >= pm.width || y >= pm.height || alpha <= 0f) return;
        int cur = pm.getRaw(x, y);
        float curA = (cur & 0xFF) / 255f;
        float outA = Math.min(1f, Math.max(curA, alpha));
        int aByte = Math.round(outA * 255f) & 0xFF;
        pm.setRaw(x, y, 0xFFFFFF00 | aByte);
    }

    private static void drawSegment(Pixmap pm, float x0, float y0, float x1, float y1, float width){
        float r = width * 0.5f;
        int minX = Math.max(0, (int)Math.floor(Math.min(x0, x1) - r - 1f));
        int maxX = Math.min(pm.width - 1, (int)Math.ceil(Math.max(x0, x1) + r + 1f));
        int minY = Math.max(0, (int)Math.floor(Math.min(y0, y1) - r - 1f));
        int maxY = Math.min(pm.height - 1, (int)Math.ceil(Math.max(y0, y1) + r + 1f));
        float vx = x1 - x0;
        float vy = y1 - y0;
        float lenSq = vx * vx + vy * vy;
        for(int py = minY; py <= maxY; py++){
            for(int px = minX; px <= maxX; px++){
                float wx = (px + 0.5f) - x0;
                float wy = (py + 0.5f) - y0;
                float t = lenSq > 0.0001f ? clamp01((wx * vx + wy * vy) / lenSq) : 0f;
                float dx = wx - t * vx;
                float dy = wy - t * vy;
                float dist = (float)Math.sqrt(dx * dx + dy * dy) - r;
                float cov = clamp01(0.65f - dist);
                if(cov > 0f) blendWhite(pm, px, py, cov);
            }
        }
    }

    private static void drawRing(Pixmap pm, float cx, float cy, float radius, float width){
        float hr = width * 0.5f;
        int minX = Math.max(0, (int)Math.floor(cx - radius - hr - 2f));
        int maxX = Math.min(pm.width - 1, (int)Math.ceil(cx + radius + hr + 2f));
        int minY = Math.max(0, (int)Math.floor(cy - radius - hr - 2f));
        int maxY = Math.min(pm.height - 1, (int)Math.ceil(cy + radius + hr + 2f));
        for(int py = minY; py <= maxY; py++){
            for(int px = minX; px <= maxX; px++){
                float dx = (px + 0.5f) - cx;
                float dy = (py + 0.5f) - cy;
                float dist = Math.abs((float)Math.sqrt(dx * dx + dy * dy) - radius) - hr;
                float cov = clamp01(0.65f - dist);
                if(cov > 0f) blendWhite(pm, px, py, cov);
            }
        }
    }

    private static void drawArc(Pixmap pm, float cx, float cy, float radius, float startDeg, float endDeg, float width){
        int steps = 20;
        float prevX = cx + radius * (float)Math.cos(Math.toRadians(startDeg));
        float prevY = cy + radius * (float)Math.sin(Math.toRadians(startDeg));
        for(int i = 1; i <= steps; i++){
            float ang = startDeg + (endDeg - startDeg) * (i / (float)steps);
            float nx = cx + radius * (float)Math.cos(Math.toRadians(ang));
            float ny = cy + radius * (float)Math.sin(Math.toRadians(ang));
            drawSegment(pm, prevX, prevY, nx, ny, width);
            prevX = nx;
            prevY = ny;
        }
    }

    private static void drawRoundedBoxOutline(Pixmap pm, float x0, float y0, float x1, float y1, float r, float width){
        drawSegment(pm, x0 + r, y0, x1 - r, y0, width);
        drawSegment(pm, x0 + r, y1, x1 - r, y1, width);
        drawSegment(pm, x0, y0 + r, x0, y1 - r, width);
        drawSegment(pm, x1, y0 + r, x1, y1 - r, width);
        drawArc(pm, x0 + r, y0 + r, r, 180f, 270f, width);
        drawArc(pm, x1 - r, y0 + r, r, 270f, 360f, width);
        drawArc(pm, x1 - r, y1 - r, r, 0f, 90f, width);
        drawArc(pm, x0 + r, y1 - r, r, 90f, 180f, width);
    }

    private static void drawDisc(Pixmap pm, float cx, float cy, float radius){
        int minX = Math.max(0, (int)Math.floor(cx - radius - 2f));
        int maxX = Math.min(pm.width - 1, (int)Math.ceil(cx + radius + 2f));
        int minY = Math.max(0, (int)Math.floor(cy - radius - 2f));
        int maxY = Math.min(pm.height - 1, (int)Math.ceil(cy + radius + 2f));
        for(int py = minY; py <= maxY; py++){
            for(int px = minX; px <= maxX; px++){
                float dx = (px + 0.5f) - cx;
                float dy = (py + 0.5f) - cy;
                float dist = (float)Math.sqrt(dx * dx + dy * dy) - radius;
                float cov = clamp01(0.65f - dist);
                if(cov > 0f) blendWhite(pm, px, py, cov);
            }
        }
    }

    private static float clamp01(float v){
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }
}

package logicsugar.assist.ts.ui;

import arc.Core;
import arc.files.Fi;
import arc.freetype.FreeTypeFontGenerator;
import arc.freetype.FreeTypeFontGenerator.FreeTypeFontParameter;
import arc.graphics.Texture;
import arc.graphics.g2d.Font;
import arc.scene.ui.layout.Scl;
import mindustry.ui.Fonts;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Dynamic FreeType vector font cache for {@link CodeTextArea} and {@link CodeGutter}.
 * Generates crisp incremental rasterized fonts directly from Mindustry's bundled
 * {@code fonts/font.woff} vector outlines at the requested zoom level (up to 600%),
 * avoiding blurry bitmap upscaling while bounding GPU texture memory via an LRU cache.
 */
public final class TsVectorFontCache{
    private static final String VECTOR_FONT_PATH = "fonts/font.woff";
    private static final float BASE_PX = 18f;
    private static final int MIN_PX = 10;
    private static final int MAX_RASTER_PX = 128;
    private static final int MAX_CACHED_SIZES = 6;

    private static FreeTypeFontGenerator generator;
    private static boolean generatorFailed = false;
    private static final LinkedHashMap<Integer, Font> cache = new LinkedHashMap<>(8, 0.75f, true);

    private TsVectorFontCache(){}

    /**
     * Returns a crisp vector-rasterized {@link Font} matching {@code zoomScale} (0.60 .. 6.00)
     * and the current UI {@link Scl#scl(float)}. Falls back cleanly to {@link Fonts#def} in
     * headless tests or environments without FreeType.
     */
    public static Font get(float zoomScale){
        if(Core.files == null || Core.graphics == null || generatorFailed){
            return Fonts.def;
        }
        float safeZoom = zoomScale > 0.05f ? zoomScale : 1.0f;
        float uiMul = Math.max(0.5f, Scl.scl(1f));
        float desiredPx = BASE_PX * uiMul * safeZoom;

        // Quantize to 2px buckets so wheel zooming reuses cached textures cleanly.
        int rasterPx = Math.max(MIN_PX, Math.min(MAX_RASTER_PX, ((Math.round(desiredPx) + 1) / 2) * 2));
        float residualScale = desiredPx / (float)rasterPx;

        Font font = cache.get(rasterPx);
        if(font == null){
            font = createVectorFont(rasterPx);
            if(font == null){
                return Fonts.def;
            }
            cache.put(rasterPx, font);
            evictIfNeeded(rasterPx);
        }

        // Keep scale exact if desiredPx exceeded MAX_RASTER_PX (e.g. 600% on HiDPI)
        float applyScale = (Math.abs(residualScale - 1f) < 0.03f) ? 1f : residualScale;
        if(Math.abs(font.getData().scaleX - applyScale) > 0.005f || Math.abs(font.getData().scaleY - applyScale) > 0.005f){
            font.getData().setScale(applyScale, applyScale);
        }
        font.getData().markupEnabled = false;
        return font;
    }

    private static Font createVectorFont(int pixelSize){
        try{
            if(generator == null){
                Fi file = Core.files.internal(VECTOR_FONT_PATH);
                if(file == null || !file.exists()){
                    generatorFailed = true;
                    return null;
                }
                generator = new FreeTypeFontGenerator(file);
            }
            FreeTypeFontParameter param = new FreeTypeFontParameter();
            param.size = pixelSize;
            param.incremental = true;
            param.characters = "\u0000 ";
            param.minFilter = Texture.TextureFilter.linear;
            param.magFilter = Texture.TextureFilter.linear;
            param.genMipMaps = false;

            Font font = generator.generateFont(param);
            font.setUseIntegerPositions(false);
            font.getData().markupEnabled = false;
            return font;
        }catch(Throwable t){
            generatorFailed = true;
            return null;
        }
    }

    private static void evictIfNeeded(int keepKey){
        while(cache.size() > MAX_CACHED_SIZES){
            Iterator<Map.Entry<Integer, Font>> it = cache.entrySet().iterator();
            if(!it.hasNext()) break;
            Map.Entry<Integer, Font> eldest = it.next();
            if(eldest.getKey() == keepKey) break;
            Font old = eldest.getValue();
            it.remove();
            if(old != null && old != Fonts.def){
                try{ old.dispose(); }catch(Throwable ignored){}
            }
        }
    }
}

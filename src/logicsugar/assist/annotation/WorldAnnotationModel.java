package logicsugar.assist.annotation;

import arc.graphics.Color;
import arc.math.Mathf;
import arc.math.geom.Point2;
import arc.struct.IntSeq;
import arc.struct.IntSet;
import arc.struct.Seq;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;

import static mindustry.Vars.tilesize;

/**
 * Pure data model, perimeter geometry, undo history, and serialization for client-side
 * world region borders and draggable text boxes.
 *
 * <p>Display-only client state: nothing here touches processor mlog or world save bytes,
 * keeping 100% vanilla multiplayer and save compatibility. Kept free of GL/Scene calls so
 * every geometry, hit-test, undo, and persistence invariant is headlessly testable.</p>
 */
public final class WorldAnnotationModel{
    /** Screenshot-inspired vibrant default palette (yellow, purple, blue, green, orange, red, pink, cyan, white). */
    public static final String[] PRESET_HEX = {
        "ffeb3b", "8e24aa", "2196f3", "4caf50", "ff9800",
        "f44336", "ec407a", "00bcd4", "ffffff"
    };

    public static final float DEFAULT_FONT_SCALE = 1.0f;
    public static final float MIN_FONT_SCALE = 0.5f;
    public static final float MAX_FONT_SCALE = 3.0f;
    public static final float BASE_BORDER_THICKNESS = 1.25f;
    public static final int MAX_UNDO_STEPS = 30;
    /** Safe byte cap for persisted UTF-8 payload (stored as byte[] in Core.settings). */
    public static final int MAX_PERSISTED_BYTES = 256 * 1024;

    private static final String FORMAT_HEADER = "LS_ANN_V1";

    public enum SelectMode{
        /** Hold hotkey and drag to box-select a rectangular region of tiles. */
        box,
        /** Hold hotkey and click/paint individual tiles into a region. */
        click,
        /** Tap/click any text box or region to delete it (mobile-friendly eraser). */
        erase
    }

    public enum OutlineStyle{
        /** Crisp white sticker-like halo outline (matches highlighted labels over bright blocks). */
        white("white"),
        /** Mindustry's built-in dark outline font. */
        dark("dark"),
        /** Clean colored text with no outline. */
        none("none");

        public final String id;

        OutlineStyle(String id){
            this.id = id;
        }

        public static OutlineStyle parse(String value){
            if(value != null){
                for(OutlineStyle style : values()){
                    if(style.id.equalsIgnoreCase(value)) return style;
                }
            }
            return white;
        }
    }

    /** World-space axis-aligned filled rectangle forming part of a region's inset outer border. */
    public static final class EdgeRect{
        public final float cx, cy, w, h;

        public EdgeRect(float cx, float cy, float w, float h){
            this.cx = cx;
            this.cy = cy;
            this.w = w;
            this.h = h;
        }
    }

    /** Supplies measured world-space half-width and half-height for a text box during hit-testing. */
    @FunctionalInterface
    public interface TextBoundsProvider{
        /** Writes {@code out[0] = halfWidth}, {@code out[1] = halfHeight} in world units. */
        void measure(TextBoxMark mark, float[] out);
    }

    /** A colored tile set rendered as a crisp outer perimeter border. */
    public static final class RegionMark{
        public final int id;
        public final IntSet tiles = new IntSet();
        public final Color color = new Color(Color.yellow);

        private final Seq<EdgeRect> cachedEdges = new Seq<>();
        private float cachedThickness = -1f;
        private boolean boundsDirty = true;
        private boolean edgesDirty = true;
        private float minWx, maxWx, minWy, maxWy;

        public RegionMark(int id, Color color){
            this.id = id;
            setColor(color);
        }

        public void setColor(Color c){
            if(c != null){
                this.color.set(c);
                this.color.a = 1f;
            }
        }

        private void markDirty(){
            boundsDirty = true;
            edgesDirty = true;
        }

        public boolean addTile(int tx, int ty){
            if(tiles.add(Point2.pack(tx, ty))){
                markDirty();
                return true;
            }
            return false;
        }

        public boolean removeTile(int tx, int ty){
            if(tiles.remove(Point2.pack(tx, ty))){
                markDirty();
                return true;
            }
            return false;
        }

        /** Toggles {@code (tx, ty)} and returns {@code true} if the tile is now present. */
        public boolean toggleTile(int tx, int ty){
            int packed = Point2.pack(tx, ty);
            if(tiles.contains(packed)){
                tiles.remove(packed);
                markDirty();
                return false;
            }else{
                tiles.add(packed);
                markDirty();
                return true;
            }
        }

        public void addRect(int x1, int y1, int x2, int y2){
            int minX = Math.min(x1, x2);
            int maxX = Math.max(x1, x2);
            int minY = Math.min(y1, y2);
            int maxY = Math.max(y1, y2);
            for(int x = minX; x <= maxX; x++){
                for(int y = minY; y <= maxY; y++){
                    if(tiles.add(Point2.pack(x, y))){
                        markDirty();
                    }
                }
            }
        }

        public boolean containsTile(int tx, int ty){
            return tiles.contains(Point2.pack(tx, ty));
        }

        public boolean isEmpty(){
            return tiles.isEmpty();
        }

        public int tileCount(){
            return tiles.size;
        }

        public float centerWorldX(){
            ensureBounds();
            return (minWx + maxWx) * 0.5f;
        }

        public float centerWorldY(){
            ensureBounds();
            return (minWy + maxWy) * 0.5f;
        }

        public float topWorldY(){
            ensureBounds();
            return maxWy;
        }

        public float minWorldX(){
            ensureBounds();
            return minWx;
        }

        public float maxWorldX(){
            ensureBounds();
            return maxWx;
        }

        public float minWorldY(){
            ensureBounds();
            return minWy;
        }

        public float maxWorldY(){
            ensureBounds();
            return maxWy;
        }

        /** Visible for tests to verify bounds and edge caches stay decoupled. */
        public boolean isBoundsDirty(){
            return boundsDirty;
        }

        /** Visible for tests to verify bounds and edge caches stay decoupled. */
        public boolean isEdgesDirty(){
            return edgesDirty;
        }

        private void ensureBounds(){
            if(!boundsDirty) return;
            boundsDirty = false;
            if(tiles.isEmpty()){
                minWx = maxWx = minWy = maxWy = 0f;
                return;
            }
            float half = tilesize * 0.5f;
            float x0 = Float.POSITIVE_INFINITY, x1 = Float.NEGATIVE_INFINITY;
            float y0 = Float.POSITIVE_INFINITY, y1 = Float.NEGATIVE_INFINITY;
            IntSet.IntSetIterator it = tiles.iterator();
            while(it.hasNext){
                int packed = it.next();
                float cx = Point2.x(packed) * tilesize;
                float cy = Point2.y(packed) * tilesize;
                if(cx - half < x0) x0 = cx - half;
                if(cx + half > x1) x1 = cx + half;
                if(cy - half < y0) y0 = cy - half;
                if(cy + half > y1) y1 = cy + half;
            }
            minWx = x0;
            maxWx = x1;
            minWy = y0;
            maxWy = y1;
        }

        /**
         * Returns the inset perimeter rectangles for this tile set.
         *
         * <p>Every rectangle lies strictly inside its tile's {@code [cx-4, cx+4] x [cy-4, cy+4]}
         * footprint, so adjacent regions of different colors sit flush side-by-side with zero
         * overlap. Concave inner corners receive a {@code t x t} corner fill so L/T shapes stay
         * completely watertight.</p>
         */
        public Seq<EdgeRect> perimeterEdges(float thickness){
            float t = Mathf.clamp(thickness, 0.4f, tilesize * 0.45f);
            if(!edgesDirty && Math.abs(cachedThickness - t) < 0.001f){
                return cachedEdges;
            }
            ensureBounds();
            cachedEdges.clear();
            cachedThickness = t;
            edgesDirty = false;

            float half = tilesize * 0.5f;
            float halfT = t * 0.5f;

            IntSet.IntSetIterator it = tiles.iterator();
            while(it.hasNext){
                int packed = it.next();
                int tx = Point2.x(packed);
                int ty = Point2.y(packed);

                float cx = tx * tilesize;
                float cy = ty * tilesize;
                float x0 = cx - half;
                float x1 = cx + half;
                float y0 = cy - half;
                float y1 = cy + half;

                boolean hasN = tiles.contains(Point2.pack(tx, ty + 1));
                boolean hasS = tiles.contains(Point2.pack(tx, ty - 1));
                boolean hasW = tiles.contains(Point2.pack(tx - 1, ty));
                boolean hasE = tiles.contains(Point2.pack(tx + 1, ty));

                if(!hasN){
                    cachedEdges.add(new EdgeRect(cx, y1 - halfT, tilesize, t));
                }
                if(!hasS){
                    cachedEdges.add(new EdgeRect(cx, y0 + halfT, tilesize, t));
                }
                if(!hasW){
                    cachedEdges.add(new EdgeRect(x0 + halfT, cy, t, tilesize));
                }
                if(!hasE){
                    cachedEdges.add(new EdgeRect(x1 - halfT, cy, t, tilesize));
                }

                // Concave inner-corner fills so L/T/U shapes have clean 90-degree inner elbows.
                if(hasN && hasE && !tiles.contains(Point2.pack(tx + 1, ty + 1))){
                    cachedEdges.add(new EdgeRect(x1 - halfT, y1 - halfT, t, t));
                }
                if(hasN && hasW && !tiles.contains(Point2.pack(tx - 1, ty + 1))){
                    cachedEdges.add(new EdgeRect(x0 + halfT, y1 - halfT, t, t));
                }
                if(hasS && hasE && !tiles.contains(Point2.pack(tx + 1, ty - 1))){
                    cachedEdges.add(new EdgeRect(x1 - halfT, y0 + halfT, t, t));
                }
                if(hasS && hasW && !tiles.contains(Point2.pack(tx - 1, ty - 1))){
                    cachedEdges.add(new EdgeRect(x0 + halfT, y0 + halfT, t, t));
                }
            }
            return cachedEdges;
        }
    }

    /** A freely positioned, draggable world-space text label with adjustable font size and outline. */
    public static final class TextBoxMark{
        public final int id;
        public String text;
        public float x, y;
        public float fontScale;
        public final Color color = new Color(Color.white);
        public OutlineStyle outline;

        public TextBoxMark(int id, String text, float x, float y, float fontScale, Color color, OutlineStyle outline){
            this.id = id;
            this.text = text == null ? "" : text;
            this.x = x;
            this.y = y;
            this.fontScale = clampFontScale(fontScale);
            setColor(color);
            this.outline = outline == null ? OutlineStyle.white : outline;
        }

        public void setColor(Color c){
            if(c != null){
                this.color.set(c);
                this.color.a = 1f;
            }
        }

        public void setFontScale(float scale){
            this.fontScale = clampFontScale(scale);
        }

        public boolean containsPoint(float wx, float wy, float halfW, float halfH, float padding){
            return Math.abs(wx - x) <= halfW + padding && Math.abs(wy - y) <= halfH + padding;
        }
    }

    public final Seq<RegionMark> regions = new Seq<>();
    public final Seq<TextBoxMark> textBoxes = new Seq<>();

    private final Deque<String> undoStack = new ArrayDeque<>();
    private int nextId = 1;

    public static float clampFontScale(float scale){
        if(!Float.isFinite(scale)) return DEFAULT_FONT_SCALE;
        return Mathf.clamp(scale, MIN_FONT_SCALE, MAX_FONT_SCALE);
    }

    /** Creates and registers a new rectangular region mark. */
    public RegionMark addRectRegion(int x1, int y1, int x2, int y2, Color color){
        pushUndo();
        RegionMark mark = new RegionMark(nextId++, color);
        mark.addRect(x1, y1, x2, y2);
        regions.add(mark);
        return mark;
    }

    /** Creates and registers an empty region mark (used by click-select mode). */
    public RegionMark createRegion(Color color){
        RegionMark mark = new RegionMark(nextId++, color);
        regions.add(mark);
        return mark;
    }

    /** Adds or toggles a tile in the given region (creating a new one if null or absent). */
    public RegionMark toggleTileInRegion(RegionMark target, int tx, int ty, Color color){
        pushUndo();
        RegionMark mark = target;
        if(mark == null || !regions.contains(mark, true)){
            mark = createRegion(color);
        }
        mark.toggleTile(tx, ty);
        if(mark.isEmpty()){
            regions.remove(mark, true);
            return null;
        }
        return mark;
    }

    /** Sets a tile's membership in a click-paint stroke without pushing an undo per tile. */
    public RegionMark paintTileInRegion(RegionMark target, int tx, int ty, boolean add, Color color){
        RegionMark mark = target;
        if(add){
            if(mark == null || !regions.contains(mark, true)){
                mark = createRegion(color);
            }
            mark.addTile(tx, ty);
            return mark;
        }else{
            if(mark == null || !regions.contains(mark, true)) return null;
            mark.removeTile(tx, ty);
            if(mark.isEmpty()){
                regions.remove(mark, true);
                return null;
            }
            return mark;
        }
    }

    public boolean removeRegion(RegionMark mark){
        if(mark == null) return false;
        int idx = regions.indexOf(mark, true);
        if(idx < 0) return false;
        pushUndo();
        regions.remove(idx);
        return true;
    }

    public TextBoxMark addTextBox(String text, float x, float y, float fontScale, Color color, OutlineStyle outline){
        pushUndo();
        return addTextBoxWithoutUndo(text, x, y, fontScale, color, outline);
    }

    TextBoxMark addTextBoxWithoutUndo(String text, float x, float y, float fontScale, Color color, OutlineStyle outline){
        TextBoxMark mark = new TextBoxMark(nextId++, text, x, y, fontScale, color, outline);
        textBoxes.add(mark);
        return mark;
    }

    public void updateTextBox(TextBoxMark mark, String text, float fontScale, Color color, OutlineStyle outline){
        if(mark == null) return;
        pushUndo();
        mark.text = text == null ? "" : text;
        mark.setFontScale(fontScale);
        mark.setColor(color);
        mark.outline = outline == null ? OutlineStyle.white : outline;
    }

    public boolean removeTextBox(TextBoxMark mark){
        if(mark == null) return false;
        int idx = textBoxes.indexOf(mark, true);
        if(idx < 0) return false;
        pushUndo();
        textBoxes.remove(idx);
        return true;
    }

    /** Finds the topmost region containing {@code (tx, ty)}, or null. */
    public RegionMark findRegionAtTile(int tx, int ty){
        for(int i = regions.size - 1; i >= 0; i--){
            RegionMark mark = regions.get(i);
            if(mark.containsTile(tx, ty)) return mark;
        }
        return null;
    }

    /** Finds the topmost text box containing world point {@code (wx, wy)}, or null. */
    public TextBoxMark findTextBoxAt(float wx, float wy, float padding, TextBoundsProvider bounds){
        if(bounds == null) return null;
        float[] out = new float[2];
        for(int i = textBoxes.size - 1; i >= 0; i--){
            TextBoxMark mark = textBoxes.get(i);
            out[0] = 0f;
            out[1] = 0f;
            bounds.measure(mark, out);
            if(mark.containsPoint(wx, wy, out[0], out[1], padding)){
                return mark;
            }
        }
        return null;
    }

    public boolean isEmpty(){
        return regions.isEmpty() && textBoxes.isEmpty();
    }

    public void clearAll(){
        if(isEmpty()) return;
        pushUndo();
        regions.clear();
        textBoxes.clear();
    }

    public void resetWithoutUndo(){
        regions.clear();
        textBoxes.clear();
        undoStack.clear();
        nextId = 1;
    }

    /** Snapshots current state onto the undo stack (never truncated). */
    public void pushUndo(){
        String snap = serialize(-1);
        if(!undoStack.isEmpty() && undoStack.peekFirst().equals(snap)) return;
        undoStack.addFirst(snap);
        while(undoStack.size() > MAX_UNDO_STEPS){
            undoStack.removeLast();
        }
    }

    public boolean canUndo(){
        return !undoStack.isEmpty();
    }

    /** Restores the previous snapshot, returning {@code true} if an undo step was applied. */
    public boolean undo(){
        if(undoStack.isEmpty()) return false;
        String prev = undoStack.removeFirst();
        deserialize(prev);
        return true;
    }

    /** Serializes with default persistence byte cap. */
    public String serialize(){
        return serialize(MAX_PERSISTED_BYTES);
    }

    /** Serializes into UTF-8 bytes safe for {@code Core.settings.put(key, byte[])}. */
    public byte[] serializeBytes(){
        return serialize(MAX_PERSISTED_BYTES).getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Serializes all text boxes (first, compact) and regions (row run-length encoded) into a
     * line-oriented escape-safe format.
     *
     * <p>When {@code maxUtf8Bytes > 0}, whole lines are omitted cleanly at line boundaries so
     * coordinates and escaped text are never sliced mid-record.</p>
     *
     * <pre>
     * LS_ANN_V1
     * T|RRGGBB|scale|outline|x|y|escapedText
     * R|RRGGBB|y:x0-x1;y:x0;...
     * </pre>
     */
    public String serialize(int maxUtf8Bytes){
        StringBuilder sb = new StringBuilder(256);
        String header = FORMAT_HEADER + "\n";
        int usedBytes = header.getBytes(StandardCharsets.UTF_8).length;
        if(maxUtf8Bytes > 0 && usedBytes > maxUtf8Bytes) return "";
        sb.append(header);

        // Text boxes first: tiny footprint and highest user value if cap is ever reached.
        for(int i = 0; i < textBoxes.size; i++){
            TextBoxMark t = textBoxes.get(i);
            String line = "T|"
                + colorToHex(t.color) + '|'
                + t.fontScale + '|'
                + t.outline.id + '|'
                + t.x + '|'
                + t.y + '|'
                + escape(t.text) + '\n';
            int lineBytes = line.getBytes(StandardCharsets.UTF_8).length;
            if(maxUtf8Bytes > 0 && usedBytes + lineBytes > maxUtf8Bytes) continue;
            sb.append(line);
            usedBytes += lineBytes;
        }

        // Regions: encode contiguous horizontal tile runs per row (`y:x0-x1` or `y:x`)
        IntSeq coords = new IntSeq();
        for(int i = 0; i < regions.size; i++){
            RegionMark r = regions.get(i);
            if(r.isEmpty()) continue;

            coords.clear();
            IntSet.IntSetIterator it = r.tiles.iterator();
            while(it.hasNext){
                int p = it.next();
                // Sort key: row (y) major, column (x) minor -> pack(y, x) works for signed 16-bit coords via custom sort
                coords.add(p);
            }
            // Sort by (y, x) ascending using primitive array
            long[] sortable = new long[coords.size];
            for(int j = 0; j < coords.size; j++){
                int p = coords.get(j);
                long yKey = (long)(Point2.y(p) - Short.MIN_VALUE);
                long xKey = (long)(Point2.x(p) - Short.MIN_VALUE);
                sortable[j] = (yKey << 20) | (xKey & 0xFFFFFL);
            }
            java.util.Arrays.sort(sortable);

            StringBuilder rowLine = new StringBuilder(64);
            rowLine.append("R|").append(colorToHex(r.color)).append('|');
            boolean firstRun = true;
            int idx = 0;
            while(idx < sortable.length){
                long v = sortable[idx];
                int y = (int)(v >>> 20) + Short.MIN_VALUE;
                int xStart = (int)(v & 0xFFFFFL) + Short.MIN_VALUE;
                int xEnd = xStart;
                idx++;
                while(idx < sortable.length){
                    long nv = sortable[idx];
                    int ny = (int)(nv >>> 20) + Short.MIN_VALUE;
                    int nx = (int)(nv & 0xFFFFFL) + Short.MIN_VALUE;
                    if(ny == y && nx == xEnd + 1){
                        xEnd = nx;
                        idx++;
                    }else{
                        break;
                    }
                }
                if(!firstRun) rowLine.append(';');
                firstRun = false;
                rowLine.append(y).append(':').append(xStart);
                if(xEnd > xStart){
                    rowLine.append('-').append(xEnd);
                }
            }
            rowLine.append('\n');

            String line = rowLine.toString();
            int lineBytes = line.getBytes(StandardCharsets.UTF_8).length;
            if(maxUtf8Bytes > 0 && usedBytes + lineBytes > maxUtf8Bytes) continue;
            sb.append(line);
            usedBytes += lineBytes;
        }

        return sb.toString();
    }

    /** Deserializes from UTF-8 bytes previously produced by {@link #serializeBytes()}. */
    public void deserializeBytes(byte[] data){
        if(data == null || data.length == 0){
            regions.clear();
            textBoxes.clear();
            nextId = 1;
            return;
        }
        deserialize(new String(data, StandardCharsets.UTF_8));
    }

    /** Replaces current regions and text boxes by parsing a previously serialized string. */
    public void deserialize(String data){
        regions.clear();
        textBoxes.clear();
        nextId = 1;
        if(data == null || data.isEmpty()) return;

        String[] lines = data.split("\n");
        if(lines.length == 0 || !FORMAT_HEADER.equals(lines[0].trim())) return;

        for(int i = 1; i < lines.length; i++){
            String line = lines[i];
            if(line.isEmpty()) continue;
            if(line.startsWith("R|")){
                parseRegionLine(line);
            }else if(line.startsWith("T|")){
                parseTextLine(line);
            }
        }
    }

    private void parseRegionLine(String line){
        int p1 = line.indexOf('|', 2);
        if(p1 < 0) return;
        Color color = parseHexColor(line.substring(2, p1), Color.yellow);
        String tilesPart = line.substring(p1 + 1);
        if(tilesPart.isEmpty()) return;

        RegionMark mark = new RegionMark(nextId++, color);
        String[] tokens = tilesPart.split(";");
        for(String tok : tokens){
            int colon = tok.indexOf(':');
            if(colon > 0 && colon < tok.length() - 1){
                // Run-length token: y:x0-x1 or y:x0
                try{
                    int y = Integer.parseInt(tok.substring(0, colon));
                    String xPart = tok.substring(colon + 1);
                    int dash = xPart.indexOf('-', 1); // skip leading minus for negative x0
                    if(dash > 0 && dash < xPart.length() - 1){
                        int x0 = Integer.parseInt(xPart.substring(0, dash));
                        int x1 = Integer.parseInt(xPart.substring(dash + 1));
                        int lo = Math.min(x0, x1);
                        int hi = Math.max(x0, x1);
                        // Guard against malformed huge spans
                        if(hi - lo <= 4096){
                            for(int x = lo; x <= hi; x++){
                                mark.addTile(x, y);
                            }
                        }
                    }else{
                        int x0 = Integer.parseInt(xPart);
                        mark.addTile(x0, y);
                    }
                }catch(NumberFormatException ignored){
                }
                continue;
            }
            // Legacy single-tile token: tx,ty
            int comma = tok.indexOf(',');
            if(comma <= 0 || comma >= tok.length() - 1) continue;
            try{
                int tx = Integer.parseInt(tok.substring(0, comma));
                int ty = Integer.parseInt(tok.substring(comma + 1));
                mark.addTile(tx, ty);
            }catch(NumberFormatException ignored){
            }
        }
        if(!mark.isEmpty()){
            regions.add(mark);
        }
    }

    private void parseTextLine(String line){
        // T|hex|scale|outline|x|y|escapedText
        String[] parts = line.split("\\|", 7);
        if(parts.length < 7) return;
        try{
            Color color = parseHexColor(parts[1], Color.white);
            float scale = clampFontScale(Float.parseFloat(parts[2]));
            OutlineStyle outline = OutlineStyle.parse(parts[3]);
            float x = Float.parseFloat(parts[4]);
            float y = Float.parseFloat(parts[5]);
            if(!Float.isFinite(x) || !Float.isFinite(y)) return;
            String text = unescape(parts[6]);
            textBoxes.add(new TextBoxMark(nextId++, text, x, y, scale, color, outline));
        }catch(NumberFormatException ignored){
        }
    }

    public static String colorToHex(Color c){
        if(c == null) return "ffffff";
        int r = Mathf.clamp(Math.round(c.r * 255f), 0, 255);
        int g = Mathf.clamp(Math.round(c.g * 255f), 0, 255);
        int b = Mathf.clamp(Math.round(c.b * 255f), 0, 255);
        return String.format("%02x%02x%02x", r, g, b);
    }

    public static Color parseHexColor(String hex, Color fallback){
        if(hex != null && hex.length() == 6){
            try{
                Color c = Color.valueOf(hex);
                c.a = 1f;
                return c;
            }catch(Throwable ignored){
            }
        }
        return new Color(fallback == null ? Color.white : fallback);
    }

    public static String escape(String text){
        if(text == null || text.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(text.length());
        for(int i = 0; i < text.length(); i++){
            char c = text.charAt(i);
            switch(c){
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '|' -> sb.append("\\p");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    public static String unescape(String text){
        if(text == null || text.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(text.length());
        for(int i = 0; i < text.length(); i++){
            char c = text.charAt(i);
            if(c == '\\' && i + 1 < text.length()){
                char next = text.charAt(++i);
                switch(next){
                    case '\\' -> sb.append('\\');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 'p' -> sb.append('|');
                    default -> sb.append('\\').append(next);
                }
            }else{
                sb.append(c);
            }
        }
        return sb.toString();
    }
}

package logicsugar.assist.ts.ui;

import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Font;
import arc.scene.Element;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.layout.Scl;
import arc.util.Align;
import arc.util.Tmp;
import logicsugar.assist.ts.TsDiagnostic;
import mindustry.gen.Tex;
import mindustry.graphics.Pal;
import mindustry.ui.Fonts;

/**
 * Fixed-left line number & diagnostic severity gutter synchronized to the code editor ScrollPane.
 * Styled to match Workbench's compact gutter with continuous active-line highlight.
 */
public class CodeGutter extends Element{
    private static final Color BG_COLOR = RustwrightTheme.BG_CANVAS;
    private static final Color ACTIVE_LINE_BG = RustwrightTheme.ACTIVE_LINE;
    private static final Color BORDER_COLOR = RustwrightTheme.DIVIDER;
    private static final Color LINE_NUM_COLOR = RustwrightTheme.TEXT_SUBTLE;
    private static final Color ACTIVE_LINE_NUM_COLOR = RustwrightTheme.TEXT_PRIMARY;

    /** Render line numbers slightly more compact than body code so wide glyphs like '0' stay crisp. */
    private static final float GUTTER_FONT_RATIO = 0.85f;

    private final CodeTextArea codeArea;
    private final ScrollPane scrollPane;
    private int lastLayoutDigits = 2;

    public CodeGutter(CodeTextArea codeArea, ScrollPane scrollPane){
        this.codeArea = codeArea;
        this.scrollPane = scrollPane;
    }

    private static int digitCount(int lines){
        int n = Math.max(1, lines);
        int d = 1;
        while(n >= 10){
            n /= 10;
            d++;
        }
        return Math.max(2, d);
    }

    private float maxDigitAdvance(Font font){
        float maxW = 0f;
        if(font != null && font.getData() != null){
            float sx = font.getData().scaleX;
            for(char c = '0'; c <= '9'; c++){
                Font.Glyph g = font.getData().getGlyph(c);
                if(g != null){
                    float gw = Math.max(g.xadvance, g.width) * sx;
                    if(gw > maxW) maxW = gw;
                }
            }
        }
        return maxW > 0f ? maxW : Scl.scl(10f);
    }

    private void syncLayoutDigits(){
        if(codeArea == null) return;
        int digits = digitCount(codeArea.getLineCount());
        if(digits != lastLayoutDigits){
            lastLayoutDigits = digits;
            invalidateHierarchy();
        }
    }

    @Override
    public void act(float delta){
        super.act(delta);
        syncLayoutDigits();
    }

    @Override
    public float getPrefWidth(){
        int lines = codeArea != null ? codeArea.getLineCount() : 1;
        int digits = digitCount(lines);
        lastLayoutDigits = digits;
        Font font = (codeArea != null ? codeArea.getEditorFont() : Fonts.def);
        boolean scaled = codeArea != null && codeArea.beginScaledFont();
        float digitW;
        try{
            digitW = maxDigitAdvance(font) * GUTTER_FONT_RATIO;
        }finally{
            if(scaled) codeArea.endScaledFont();
        }
        float leftExtras = Scl.scl(3f) + Scl.scl(5f) + Scl.scl(4f);
        float rightExtras = Scl.scl(6f) + Math.max(1f, Scl.scl(1f));
        return Math.max(Scl.scl(34f), (float)Math.ceil(leftExtras + digits * digitW + rightExtras));
    }

    @Override
    public void draw(){
        if(!clipBegin(x, y, width, height)) return;
        try{
            Draw.color(BG_COLOR);
            Tex.whiteui.draw(x, y, width, height);
            Draw.color(BORDER_COLOR);
            float borderW = Math.max(1f, Scl.scl(1f));
            Tex.whiteui.draw(x + width - borderW, y, borderW, height);

            Font font = (codeArea != null ? codeArea.getEditorFont() : Fonts.def);
            float lh = codeArea.getLineHeight();
            if(lh <= 0f) return;
            int totalLines = codeArea.getLineCount();
            float scrollY = scrollPane != null ? scrollPane.getVisualScrollY() : 0f;
            int firstVis = Math.max(0, (int)(scrollY / lh) - 1);
            int lastVis = Math.min(totalLines - 1, (int)((scrollY + height) / lh) + 2);
            int activeLine = codeArea.getCurrentLineOneBased();

            syncLayoutDigits();
            boolean scaled = codeArea.beginScaledFont();
            float prevScaleX = font.getData().scaleX;
            float prevScaleY = font.getData().scaleY;
            font.getData().setScale(prevScaleX * GUTTER_FONT_RATIO, prevScaleY * GUTTER_FONT_RATIO);
            boolean prevMarkup = font.getData().markupEnabled;
            Color fc = font.getColor();
            float savedR = fc.r, savedG = fc.g, savedB = fc.b, savedA = fc.a;
            font.getData().markupEnabled = false;
            try{
                float topPad = (codeArea.getStyle() != null && codeArea.getStyle().background != null)
                    ? codeArea.getStyle().background.getTopHeight() : Scl.scl(4f);
                float topY = y + height - topPad + scrollY;
                float glyphH = font.getLineHeight();
                float textOffsetY = (lh - glyphH) * 0.5f;
                float dotSize = Scl.scl(5f);
                float dotPadLeft = Scl.scl(3f);
                float numPadRight = Scl.scl(5f);
                for(int line0 = firstVis; line0 <= lastVis; line0++){
                    int line1 = line0 + 1;
                    float drawY = topY - line0 * lh;
                    if(drawY < y - lh || drawY > y + height + lh) continue;

                    if(line1 == activeLine){
                        Draw.color(ACTIVE_LINE_BG);
                        Tex.whiteui.draw(x, drawY - lh, width - borderW, lh);
                        Draw.color();
                    }

                    TsDiagnostic.Severity sev = codeArea.severityAtLine(line1);
                    if(sev != null){
                        Draw.color(sev == TsDiagnostic.Severity.ERROR ? RustwrightTheme.ERR_RED : RustwrightTheme.WARN_AMBER);
                        Tex.whiteui.draw(x + dotPadLeft, drawY - lh * 0.5f - dotSize * 0.5f, dotSize, dotSize);
                        Draw.color();
                    }

                    font.setColor(line1 == activeLine ? ACTIVE_LINE_NUM_COLOR : LINE_NUM_COLOR);
                    font.draw(Integer.toString(line1), x + width - numPadRight, drawY - textOffsetY, 0f, Align.right, false);
                }
            }finally{
                font.setColor(savedR, savedG, savedB, savedA);
                font.getData().markupEnabled = prevMarkup;
                font.getData().setScale(prevScaleX, prevScaleY);
                if(scaled) codeArea.endScaledFont();
            }
            Draw.color();
        }finally{
            clipEnd();
        }
    }
}

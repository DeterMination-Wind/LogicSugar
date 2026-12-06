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

    private final CodeTextArea codeArea;
    private final ScrollPane scrollPane;

    public CodeGutter(CodeTextArea codeArea, ScrollPane scrollPane){
        this.codeArea = codeArea;
        this.scrollPane = scrollPane;
    }

    @Override
    public float getPrefWidth(){
        int lines = codeArea.getLineCount();
        int digits = lines >= 1000 ? 4 : (lines >= 100 ? 3 : 2);
        return Scl.scl(Math.max(34f, (16f + digits * 9f) * codeArea.getCodeFontScale()));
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

            boolean scaled = codeArea.beginScaledFont();
            boolean prevMarkup = font.getData().markupEnabled;
            font.getData().markupEnabled = false;
            Color saved = Tmp.c1.set(font.getColor());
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
                font.setColor(saved);
                font.getData().markupEnabled = prevMarkup;
                if(scaled) codeArea.endScaledFont();
            }
            Draw.color();
        }finally{
            clipEnd();
        }
    }
}

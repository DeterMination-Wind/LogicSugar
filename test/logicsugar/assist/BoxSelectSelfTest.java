package logicsugar.assist;

import logicsugar.SourceNails;

public class BoxSelectSelfTest{
    /** Immediate-drag distance used by the mobile call site (before Scl.scl); the policy takes it
     *  as a parameter, so the boundary cases do not need a live game context to be pinned. */
    private static final float IMMEDIATE = BoxSelectDragPolicy.IMMEDIATE_SLOP;

    public static void main(String[] args) throws Exception{
        mobileSwipeStartsDragWithoutLongPress();
        mobileSmallMovementStillNeedsLongPress();
        mobileLongPressStillNudgesSmallDistances();
        desktopDragUsesSlopOnly();
        dragUsesSmallFixedSlop();
        movementBoundaryIsInclusive();
        mobileEntryPassesScaledImmediateThreshold();
        dragSpacingSwitchCompensatesScrollYAndAnchor();
        System.out.println("LogicSugar BoxSelect self-test passed.");
    }

    /** Fast swipe on mobile: the finger travelled past the immediate threshold, so the drag starts
     *  at once even though the long press has not elapsed. */
    private static void mobileSwipeStartsDragWithoutLongPress(){
        check(BoxSelectDragPolicy.singleDragReady(0L, IMMEDIATE, 0f, true, IMMEDIATE),
            "mobile swipe did not start a drag before the long press elapsed");
        check(BoxSelectDragPolicy.singleDragReady(0L, 0f, -IMMEDIATE, true, IMMEDIATE),
            "mobile vertical swipe did not start a drag before the long press elapsed");
    }

    /** Just below the immediate threshold nothing happens yet: a tap that wobbles is not a drag. */
    private static void mobileSmallMovementStillNeedsLongPress(){
        check(!BoxSelectDragPolicy.singleDragReady(0L, IMMEDIATE - 0.1f, 0f, true, IMMEDIATE),
            "mobile drag started below the immediate threshold without a long press");
        check(!BoxSelectDragPolicy.singleDragReady(1L, 8f, 0f, true, IMMEDIATE),
            "mobile drag started on slop movement without a long press");
    }

    /** The long press is the precision channel: it still opens the drag at the small slop, and it
     *  still waits for the full press before that. */
    private static void mobileLongPressStillNudgesSmallDistances(){
        check(BoxSelectDragPolicy.singleDragReady(BoxSelectDragPolicy.LONG_PRESS_NANOS, 8f, 0f, true, IMMEDIATE),
            "mobile drag did not start at the long-press boundary");
        check(!BoxSelectDragPolicy.singleDragReady(BoxSelectDragPolicy.LONG_PRESS_NANOS - 1, 8f, 0f, true, IMMEDIATE),
            "mobile drag started before the long press for a small movement");
        check(BoxSelectDragPolicy.singleDragReady(BoxSelectDragPolicy.LONG_PRESS_NANOS - 1, IMMEDIATE, 0f, true, IMMEDIATE),
            "the swipe channel must not be gated by the long press");
    }

    private static void desktopDragUsesSlopOnly(){
        check(BoxSelectDragPolicy.singleDragReady(0L, 8f, 0f, false, BoxSelectDragPolicy.SLOP),
            "desktop drag incorrectly required a long press");
        check(BoxSelectDragPolicy.singleDragReady(0L, 0f, -8f, false, BoxSelectDragPolicy.SLOP),
            "desktop vertical drag incorrectly required a long press");
    }

    private static void dragUsesSmallFixedSlop(){
        check(!BoxSelectDragPolicy.singleDragReady(BoxSelectDragPolicy.LONG_PRESS_NANOS, 7.9f, 0f, false, BoxSelectDragPolicy.SLOP),
            "drag started below the slop");
        check(BoxSelectDragPolicy.singleDragReady(BoxSelectDragPolicy.LONG_PRESS_NANOS, 0f, 8f, false, BoxSelectDragPolicy.SLOP),
            "vertical slop was ignored");
        check(BoxSelectDragPolicy.singleDragReady(BoxSelectDragPolicy.LONG_PRESS_NANOS, 8f, 8f, false, BoxSelectDragPolicy.SLOP),
            "diagonal slop was ignored");
    }

    private static void movementBoundaryIsInclusive(){
        check(!BoxSelectDragPolicy.moved(7.99f, 0f), "movement started below slop");
        check(BoxSelectDragPolicy.moved(8f, 0f), "movement boundary was treated as a click");
        check(BoxSelectDragPolicy.moved(0f, -8f), "negative movement boundary was ignored");
    }

    /**
     * The policy is only half the fix: the call site has to hand the scaled threshold to it on
     * mobile and the small slop on desktop. A test that only exercised the pure function would
     * stay green if the wiring passed {@code SLOP} on both platforms, i.e. if the reported bug
     * came back - which is exactly how the "requires a long press on phone" complaint appeared.
     */
    private static void mobileEntryPassesScaledImmediateThreshold() throws Exception{
        String body = SourceNails.methodBody(SourceNails.readSource("src/logicsugar/assist/BoxSelect.java"),
            "private static float singleDragImmediateSlop(){");
        check(body.contains("Vars.mobile ? Scl.scl(BoxSelectDragPolicy.IMMEDIATE_SLOP) : BoxSelectDragPolicy.SLOP"),
            "the immediate-drag threshold must be Scl.scl(IMMEDIATE_SLOP) on mobile and SLOP on desktop");

        String threshold = SourceNails.methodBody(SourceNails.readSource("src/logicsugar/assist/BoxSelect.java"),
            "private static boolean singleDragThresholdReached(float mx, float my){");
        check(threshold.contains("singleDragReady(elapsed, dx, dy, Vars.mobile, singleDragImmediateSlop())"),
            "the drag state machine must consult the policy with the platform threshold");
    }


    /**
     * Expanding DragLayout.space (0 -> 10) on pickup and collapsing (10 -> 0) on release must
     * shift ScrollPane.scrollY by the anchor's top-distance delta so the viewport does not jump
     * upward on pickup or snap back on release, and startDrag must recompute dragStartLocalY
     * after setDragLayoutSpace.
     */
    private static void dragSpacingSwitchCompensatesScrollYAndAnchor() throws Exception{
        // 65 blocks of height 100, viewport height 600, scrolled to bottom (oldScrollY = 5900).
        // Anchor is block #63 (0-indexed): oldTopDist = 6300, oldAnchorY = 6500 - 6300 - 100 = 100.
        // After space = 10: newLayoutHeight = 65 * 110 = 7150, newMaxY = 6550.
        // Block #63 newTopDist = 63 * 110 = 6930, newAnchorY = 7150 - 6930 - 100 = 120.
        float expandedScrollY = BoxSelect.computeCompensatedScrollY(
            5900f, 6500f, 100f, 100f, 7150f, 120f, 100f, 6550f);
        check(Math.abs(expandedScrollY - 6530f) < 0.01f,
            "expanding space must shift scrollY by +630 to keep block #63 stationary, got " + expandedScrollY);
        // Screen Y below viewport top must stay identical (400px).
        float screenBefore = (6500f - (100f + 100f)) - 5900f;
        float screenAfter = (7150f - (120f + 100f)) - expandedScrollY;
        check(Math.abs(screenBefore - screenAfter) < 0.01f,
            "anchor screen Y drifted across spacing expansion: " + screenBefore + " vs " + screenAfter);

        // Collapsing space (10 -> 0) in the middle of the list (block #30) must return to exact scrollY.
        float midExpand = BoxSelect.computeCompensatedScrollY(
            2800f, 6500f, 3400f, 100f, 7150f, 3750f, 100f, 6550f);
        check(Math.abs(midExpand - 3100f) < 0.01f,
            "mid-list expand scrollY expected 3100, got " + midExpand);
        float midCollapse = BoxSelect.computeCompensatedScrollY(
            midExpand, 7150f, 3750f, 100f, 6500f, 3400f, 100f, 5900f);
        check(Math.abs(midCollapse - 2800f) < 0.01f,
            "mid-list collapse must restore exact scrollY 2800, got " + midCollapse);

        // Top-edge clamping: must never return negative or exceed newMaxY.
        float topClamped = BoxSelect.computeCompensatedScrollY(
            0f, 7150f, 6940f, 100f, 6500f, 6300f, 100f, 5900f);
        check(topClamped >= 0f && topClamped <= 5900f,
            "scrollY must be clamped to [0, newMaxY], got " + topClamped);

        // Source nails: setDragLayoutSpace calls updateVisualScroll() and startDrag recomputes startLocal after switch.
        String setSpaceBody = SourceNails.methodBody(SourceNails.readSource("src/logicsugar/assist/BoxSelect.java"),
            "private static void setDragLayoutSpace(LCanvas canvas, float space, Element anchor){");
        check(setSpaceBody.contains("computeCompensatedScrollY(") && setSpaceBody.contains("updateVisualScroll()"),
            "setDragLayoutSpace must compensate scrollY and sync visual scroll immediately");
        String startDragBody = SourceNails.methodBody(SourceNails.readSource("src/logicsugar/assist/BoxSelect.java"),
            "private static void startDrag(LCanvas canvas, float mx, float my, KeyCode button){");
        int switchPos = startDragBody.indexOf("setDragLayoutSpace(canvas, Scl.scl(10f), anchor)");
        int recomputePos = startDragBody.indexOf("startLocalAfter", switchPos);
        check(switchPos > 0 && recomputePos > switchPos,
            "startDrag must recompute dragStartLocalX/Y after setDragLayoutSpace");
    }

    private static void check(boolean condition, String message){
        if(!condition) throw new AssertionError(message);
    }
}

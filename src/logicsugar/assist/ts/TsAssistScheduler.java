package logicsugar.assist.ts;

/**
 * Main-thread frame-driven debounce scheduler for Phase A (150ms) and Phase B (350ms)
 * analysis. Runs purely on the game/UI thread to avoid concurrency hazards with
 * Mindustry's static {@code LParser} / {@code SugarCompiler} state.
 */
public final class TsAssistScheduler{
    public static final long PHASE_A_DELAY_MS = 150L;
    public static final long PHASE_B_DELAY_MS = 350L;

    public interface Listener{
        void onFastReady(TsDiagnosticsEngine.FastResult result);
        void onDeepReady(TsDiagnosticsEngine.DeepResult result);
    }

    private final TsTokenBuffer sharedTokens = new TsTokenBuffer();
    private String pendingText = "";
    private long currentVersion = 0L;
    private long lastEditMs = 0L;
    private long lastFastVersion = -1L;
    private long lastDeepVersion = -1L;
    private TsDiagnosticsEngine.FastResult latestFast;
    private TsDiagnosticsEngine.DeepResult latestDeep;

    public void onDocumentEdited(String text, long nowMillis){
        this.pendingText = text == null ? "" : text;
        this.currentVersion++;
        this.lastEditMs = nowMillis;
    }

    /** Immediately runs both Phase A and Phase B (e.g. on initial load or mode switch). */
    public void runNow(String text, TsDiagnosticsEngine.AnalysisContext aCtx,
                       TsDiagnosticsEngine.CompileContext cCtx, Listener listener){
        this.pendingText = text == null ? "" : text;
        this.currentVersion++;
        this.latestFast = TsDiagnosticsEngine.analyzeFast(pendingText, currentVersion, aCtx, sharedTokens);
        this.lastFastVersion = currentVersion;
        if(listener != null) listener.onFastReady(latestFast);

        this.latestDeep = TsDiagnosticsEngine.analyzeDeep(latestFast, cCtx);
        this.lastDeepVersion = currentVersion;
        if(listener != null) listener.onDeepReady(latestDeep);
    }

    public boolean needsTick(long nowMillis){
        if(currentVersion == 0L) return false;
        long elapsed = nowMillis - lastEditMs;
        if(lastFastVersion != currentVersion && elapsed >= PHASE_A_DELAY_MS) return true;
        return lastFastVersion == currentVersion && lastDeepVersion != currentVersion && elapsed >= PHASE_B_DELAY_MS;
    }

    public void tick(long nowMillis, TsDiagnosticsEngine.AnalysisContext aCtx,
                     TsDiagnosticsEngine.CompileContext cCtx, Listener listener){
        if(currentVersion == 0L) return;
        long elapsed = nowMillis - lastEditMs;

        if(lastFastVersion != currentVersion && elapsed >= PHASE_A_DELAY_MS){
            latestFast = TsDiagnosticsEngine.analyzeFast(pendingText, currentVersion, aCtx, sharedTokens);
            lastFastVersion = currentVersion;
            if(listener != null) listener.onFastReady(latestFast);
        }

        if(lastFastVersion == currentVersion && lastDeepVersion != currentVersion && elapsed >= PHASE_B_DELAY_MS){
            latestDeep = TsDiagnosticsEngine.analyzeDeep(latestFast, cCtx);
            lastDeepVersion = currentVersion;
            if(listener != null) listener.onDeepReady(latestDeep);
        }
    }

    public TsDiagnosticsEngine.FastResult latestFast(){
        return latestFast;
    }

    public TsDiagnosticsEngine.DeepResult latestDeep(){
        return latestDeep;
    }

    public long currentVersion(){
        return currentVersion;
    }
}

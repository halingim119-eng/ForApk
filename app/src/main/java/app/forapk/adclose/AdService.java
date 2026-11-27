package app.forapk.adclose;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.SharedPreferences;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class AdService extends AccessibilityService {
    private static final long SCAN_DELAY = 160;
    private static final long STABLE_DELAY = 360;
    private static final long AUTO_INTERVAL = 1600;
    private static final long AD_RESCAN_DELAY = 900;
    private static final long AD_STAGE_TIMEOUT = 12_000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AdDetector detector = new AdDetector();
    private final SparseArray<String> windowClasses = new SparseArray<>();
    private final Set<String> attempted = new HashSet<>();
    private final List<Seen> seen = new ArrayList<>();
    private final Runnable scanTask = () -> {
        scanAt = 0;
        refresh();
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener options = this::onOption;
    private AdStore store;
    private AdOverlay overlay;
    private KeyguardManager keyguard;
    private int seenWindow = -1;
    private String seenApp = "";
    private String stableKey = "";
    private long stableSince;
    private long nextAutomatic;
    private Pending pending;
    private long scanAt;
    private int adWindow = -1;
    private String adApp = "";
    private long adEvidenceAt;

    private static final class Seen {
        final String key;
        final String id;
        final Rect bounds = new Rect();

        Seen(AdDetector.Candidate candidate) {
            key = candidate.key;
            id = candidate.node.getViewIdResourceName();
            candidate.node.getBoundsInScreen(bounds);
        }
    }

    private static final class Pending {
        final String key;
        final String app;
        final long verifyAt;
        final boolean touch;

        Pending(String key, String app, long verifyAt, boolean touch) {
            this.key = key;
            this.app = app;
            this.verifyAt = verifyAt;
            this.touch = touch;
        }
    }

    @Override
    public void onServiceConnected() {
        store = new AdStore(this);
        keyguard = getSystemService(KeyguardManager.class);
        overlay = new AdOverlay(this, store, this::closeManually, this::toggleFavorite);
        store.set(AdStore.SERVICE, true);
        store.prefs.registerOnSharedPreferenceChangeListener(options);
        enqueue(0);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (store == null) return;
        int type = event.getEventType();
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && event.getClassName() != null
                && event.getWindowId() >= 0) {
            windowClasses.put(event.getWindowId(), event.getClassName().toString());
        }
        if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            keepCurrentWindows();
        }
        if (type == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            observeNativeClick(event);
        }
        enqueue(SCAN_DELAY);
    }

    @Override
    public void onInterrupt() {
        handler.removeCallbacks(scanTask);
        scanAt = 0;
        pending = null;
        clearAdEvidence();
        clearSeen();
        if (overlay != null) overlay.update(false, Collections.emptySet(), store.records());
    }

    @Override
    public void onDestroy() {
        onInterrupt();
        if (store != null) {
            store.prefs.unregisterOnSharedPreferenceChangeListener(options);
            store.set(AdStore.SERVICE, false);
        }
        if (overlay != null) overlay.hide();
        super.onDestroy();
    }

    private void keepCurrentWindows() {
        List<AccessibilityWindowInfo> windows = getWindows();
        Set<Integer> ids = new HashSet<>();
        for (AccessibilityWindowInfo window : windows) {
            ids.add(window.getId());
            window.recycle();
        }
        if (ids.isEmpty()) return;
        for (int i = windowClasses.size() - 1; i >= 0; i--) {
            if (!ids.contains(windowClasses.keyAt(i))) windowClasses.removeAt(i);
        }
    }

    private void onOption(SharedPreferences preferences, String key) {
        if (AdStore.OVERLAY.equals(key) || AdStore.AUTO.equals(key)) enqueue(0);
    }

    private void toggleFavorite(String key) {
        store.toggleFavorite(key);
        enqueue(0);
    }

    private void enqueue(long delay) {
        long due = SystemClock.uptimeMillis() + delay;
        if (scanAt != 0 && scanAt <= due) return;
        handler.removeCallbacks(scanTask);
        scanAt = due;
        handler.postAtTime(scanTask, due);
    }

    private void refresh() {
        long now = SystemClock.uptimeMillis();
        boolean locked = keyguard != null && keyguard.isKeyguardLocked();
        try (AdDetector.Analysis result = locked ? null : scanForeground()) {
            if (result == null) {
                clearSeen();
                if (pending != null) {
                    if (now >= pending.verifyAt) {
                        pending = null;
                    } else {
                        enqueue(pending.verifyAt - now);
                    }
                }
                updateOverlay(false, Collections.emptySet(), locked);
                return;
            }
            if (seenWindow != result.window || !seenApp.equals(result.app)) {
                clearSeen();
                seenWindow = result.window;
                seenApp = result.app;
            }
            seen.clear();
            Set<String> visible = new HashSet<>();
            for (AdDetector.Candidate candidate : result.candidates) {
                seen.add(new Seen(candidate));
                visible.add(candidate.key);
            }
            attempted.retainAll(visible);
            if (pending != null && now >= pending.verifyAt) {
                if (pending.app.equals(result.app) && !result.adVisible && !visible.contains(pending.key)) {
                    store.confirm(pending.key);
                } else if (pending.touch && pending.app.equals(result.app) && visible.contains(pending.key)) {
                    feedback("터치를 보냈지만 같은 광고 버튼이 아직 보여요");
                }
                pending = null;
            }
            for (int i = 0; i < Math.min(5, result.candidates.size()); i++) {
                store.discover(result.app, result.candidates.get(i));
            }
            updateOverlay(result.adVisible, visible, false);
            if (pending != null) enqueue(Math.max(1, pending.verifyAt - now));
            tryAutomatic(result, now);
            if (result.adVisible && result.candidates.isEmpty()) enqueue(AD_RESCAN_DELAY);
        }
    }

    private void updateOverlay(boolean adVisible, Set<String> available, boolean locked) {
        if (store.enabled(AdStore.OVERLAY) && !locked) {
            overlay.show();
            overlay.update(adVisible, available, store.records());
        } else {
            overlay.hide();
        }
    }

    private void tryAutomatic(AdDetector.Analysis result, long now) {
        if (!store.enabled(AdStore.AUTO) || pending != null) {
            stableKey = "";
            return;
        }
        AdDetector.Candidate candidate = choose(result, null, true);
        if (candidate == null || attempted.contains(candidate.key)) {
            stableKey = "";
            return;
        }
        if (!candidate.key.equals(stableKey)) {
            stableKey = candidate.key;
            stableSince = now;
        }
        long legalAt = Math.max(stableSince + STABLE_DELAY, nextAutomatic);
        if (now < legalAt) {
            enqueue(legalAt - now);
            return;
        }
        perform(result, candidate, false);
    }

    private void closeManually(String requested) {
        if (keyguard != null && keyguard.isKeyguardLocked()) return;
        if (pending != null) return;
        try (AdDetector.Analysis result = scanForeground()) {
            AdDetector.Candidate candidate = result == null ? null : choose(result, requested, false);
            if (candidate == null) {
                if (result != null && result.adVisible && result.candidates.isEmpty()) {
                    feedback("광고는 감지했어요. 닫기 버튼이 나타나면 다시 눌러주세요.");
                } else {
                    feedback(requested == null ? "닫을 수 있는 광고가 감지되지 않았어요"
                            : "현재 화면에서 실행할 수 없는 동작이에요");
                }
            } else if (!perform(result, candidate, true)) {
                feedback("닫기 동작을 실행할 수 없어요");
            }
        }
    }

    private AdDetector.Candidate choose(AdDetector.Analysis result, String requested, boolean auto) {
        List<AdStore.Record> records = store.records();
        Set<String> favorites = new HashSet<>();
        for (AdStore.Record record : records) {
            if (record.favorite) favorites.add(record.key);
        }
        AdDetector.Candidate first = null;
        for (AdDetector.Candidate candidate : result.candidates) {
            if (auto && !candidate.automatic) continue;
            if (requested != null && !requested.equals(candidate.key)) continue;
            if (favorites.contains(candidate.key)) return candidate;
            if (first == null) first = candidate;
        }
        return first;
    }

    private boolean perform(AdDetector.Analysis result, AdDetector.Candidate candidate, boolean manual) {
        attempted.add(candidate.key);
        Rect scannedBounds = new Rect();
        candidate.node.getBoundsInScreen(scannedBounds);
        if (!candidate.node.refresh() || !candidate.node.isVisibleToUser()
                || !candidate.node.isEnabled()) return false;

        if (manual && candidate.action == AdDetector.CLICK) {
            Rect currentBounds = new Rect();
            candidate.node.getBoundsInScreen(currentBounds);
            if (!scannedBounds.equals(currentBounds) || candidate.node.getWindowId() != result.window
                    || !sendTap(result.window, currentBounds, candidate.key, result.app)) return false;
        } else {
            if (!candidate.node.performAction(candidate.action)) return false;
            beginVerification(candidate.key, result.app);
        }
        store.discover(result.app, candidate);
        return true;
    }

    private boolean sendTap(int targetWindow, Rect button, String key, String app) {
        float density = getResources().getDisplayMetrics().density;
        if (button.isEmpty() || button.width() > 120 * density || button.height() > 76 * density) {
            return false;
        }
        int x = button.centerX();
        int y = button.centerY();
        if (x < 0 || y < 0 || !isUncovered(targetWindow, x, y)) return false;

        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription tap = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 65))
                .build();
        long now = SystemClock.uptimeMillis();
        Pending verification = new Pending(key, app, now + 950, true);
        GestureResultCallback callback = new GestureResultCallback() {
            @Override
            public void onCancelled(GestureDescription gesture) {
                if (pending != verification) return;
                pending = null;
                feedback("Android가 터치 동작을 취소했어요");
                enqueue(0);
            }
        };
        if (!dispatchGesture(tap, callback, handler)) return false;
        pending = verification;
        nextAutomatic = now + AUTO_INTERVAL;
        enqueue(SCAN_DELAY);
        return true;
    }

    private boolean isUncovered(int targetWindow, int x, int y) {
        List<AccessibilityWindowInfo> windows = getWindows();
        try {
            AccessibilityWindowInfo target = null;
            Rect bounds = new Rect();
            for (AccessibilityWindowInfo window : windows) {
                if (window.getId() == targetWindow) {
                    target = window;
                    break;
                }
            }
            if (target == null || target.getType() != AccessibilityWindowInfo.TYPE_APPLICATION
                    || target.isInPictureInPictureMode()) return false;
            target.getBoundsInScreen(bounds);
            if (!bounds.contains(x, y)) return false;
            for (AccessibilityWindowInfo window : windows) {
                if (window.getLayer() <= target.getLayer()) continue;
                window.getBoundsInScreen(bounds);
                if (bounds.contains(x, y)) return false;
            }
            return true;
        } finally {
            for (AccessibilityWindowInfo window : windows) window.recycle();
        }
    }

    private void observeNativeClick(AccessibilityEvent event) {
        if (pending != null || seenWindow != event.getWindowId() || event.getPackageName() == null
                || !seenApp.contentEquals(event.getPackageName())) return;
        AccessibilityNodeInfo target = event.getSource();
        if (target == null) return;
        try {
            Rect area = new Rect();
            target.getBoundsInScreen(area);
            String id = target.getViewIdResourceName();
            for (Seen candidate : seen) {
                boolean same = candidate.bounds.equals(area)
                        && (candidate.id == null ? id == null : candidate.id.equals(id));
                if (same) {
                    attempted.add(candidate.key);
                    beginVerification(candidate.key, seenApp);
                    return;
                }
            }
        } finally {
            target.recycle();
        }
    }

    private void beginVerification(String key, String app) {
        long now = SystemClock.uptimeMillis();
        pending = new Pending(key, app, now + 520, false);
        nextAutomatic = now + AUTO_INTERVAL;
        enqueue(SCAN_DELAY);
    }

    private void clearSeen() {
        seen.clear();
        attempted.clear();
        seenApp = "";
        seenWindow = -1;
        stableKey = "";
    }

    private AdDetector.Analysis scanForeground() {
        List<AccessibilityWindowInfo> windows = getWindows();
        try {
            AccessibilityWindowInfo chosen = null;
            for (AccessibilityWindowInfo window : windows) {
                if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION
                        || window.isInPictureInPictureMode()
                        || (!window.isActive() && !window.isFocused())) continue;
                if (chosen == null || window.getLayer() > chosen.getLayer()) chosen = window;
            }
            AccessibilityNodeInfo root = chosen == null ? getRootInActiveWindow() : chosen.getRoot();
            if (root == null) return null;
            if (chosen == null) {
                for (AccessibilityWindowInfo window : windows) {
                    if (window.getId() == root.getWindowId() && window.isInPictureInPictureMode()) {
                        root.recycle();
                        return null;
                    }
                }
            }
            Rect bounds = new Rect();
            if (chosen != null) chosen.getBoundsInScreen(bounds);
            if (bounds.isEmpty()) root.getBoundsInScreen(bounds);
            return scanWindow(root, bounds);
        } finally {
            for (AccessibilityWindowInfo window : windows) window.recycle();
        }
    }

    private AdDetector.Analysis scanWindow(AccessibilityNodeInfo root, Rect bounds) {
        String app = root.getPackageName() == null ? "" : root.getPackageName().toString();
        if (bounds.isEmpty() || app.isEmpty() || app.equals("com.android.settings")
                || app.equals("com.android.systemui") || app.endsWith(".permissioncontroller")
                || app.endsWith(".packageinstaller")) {
            clearAdEvidence();
            root.recycle();
            return null;
        }
        int window = root.getWindowId();
        long now = SystemClock.uptimeMillis();
        if (adWindow != window || !adApp.equals(app)) clearAdEvidence();
        boolean recentAd = adWindow == window && adApp.equals(app)
                && now - adEvidenceAt <= AD_STAGE_TIMEOUT;
        AdDetector.Analysis result = detector.scan(root, bounds, windowClasses.get(window),
                getResources().getDisplayMetrics().density, recentAd);
        if (result.adEvidence) {
            adWindow = window;
            adApp = app;
            adEvidenceAt = now;
        }
        return result;
    }

    private void clearAdEvidence() {
        adWindow = -1;
        adApp = "";
        adEvidenceAt = 0;
    }

    private void feedback(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}

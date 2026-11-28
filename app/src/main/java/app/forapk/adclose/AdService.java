package app.forapk.adclose;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.SharedPreferences;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Region;
import android.os.Build;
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
        final String manualMethod;

        Pending(String key, String app, long verifyAt, String manualMethod) {
            this.key = key;
            this.app = app;
            this.verifyAt = verifyAt;
            this.manualMethod = manualMethod;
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
        if (AdStore.AUTO.equals(key)) {
            overlay.updateAutoButton();
            stableKey = "";
            if (store.enabled(AdStore.AUTO)) attempted.clear();
        }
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
                        if (pending.manualMethod != null) {
                            report("현재 창이 바뀌어 닫힘을 확인하지 못했어요");
                        }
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
                boolean sameApp = pending.app.equals(result.app);
                if (sameApp && !result.adVisible) {
                    store.confirm(pending.key);
                    if (pending.manualMethod != null) report(pending.manualMethod + " · 닫힘 확인");
                } else if (pending.manualMethod != null) {
                    String status = sameApp && visible.contains(pending.key)
                            ? "같은 버튼이 아직 보여요" : "닫힘을 확인하지 못했어요";
                    report(pending.manualMethod + " · " + status);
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
                    report("광고 감지 · 실행할 수 있는 닫기 버튼을 찾지 못했어요");
                } else {
                    report(requested == null ? "닫을 수 있는 광고가 감지되지 않았어요"
                            : "현재 화면에서 실행할 수 없는 동작이에요");
                }
            } else {
                perform(result, candidate, true);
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

    private void perform(AdDetector.Analysis result, AdDetector.Candidate candidate, boolean manual) {
        attempted.add(candidate.key);
        Rect scannedBounds = new Rect();
        candidate.node.getBoundsInScreen(scannedBounds);
        if (!candidate.node.refresh() || !candidate.node.isVisibleToUser()
                || !candidate.node.isEnabled() || candidate.node.getWindowId() != result.window) {
            if (manual) report("버튼 상태가 바뀌었어요. 팝업의 ×를 다시 눌러주세요");
            return;
        }
        if (candidate.action == AdDetector.CLICK) {
            Rect currentBounds = new Rect();
            candidate.node.getBoundsInScreen(currentBounds);
            if (!scannedBounds.equals(currentBounds)) {
                if (manual) report("버튼 위치가 바뀌었어요. 팝업의 ×를 다시 눌러주세요");
                return;
            }
            if (sendTap(result, candidate, currentBounds, manual)) {
                store.discover(result.app, candidate);
                return;
            }
            sendNodeAction(result, candidate, manual ? "터치 불가 · 접근성 클릭" : null);
            return;
        }
        sendNodeAction(result, candidate, manual ? "창 닫기 요청" : null);
    }

    private void sendNodeAction(AdDetector.Analysis result, AdDetector.Candidate candidate, String method) {
        if (!candidate.node.performAction(candidate.action)) {
            if (method != null) report(method + " · 버튼이 요청을 받지 않았어요");
            return;
        }
        store.discover(result.app, candidate);
        beginVerification(candidate.key, result.app, method);
    }

    private boolean sendTap(AdDetector.Analysis result, AdDetector.Candidate candidate, Rect button, boolean manual) {
        float density = getResources().getDisplayMetrics().density;
        if (button.isEmpty() || button.width() > 120 * density || button.height() > 76 * density) {
            return false;
        }
        int x = button.centerX();
        int y = button.centerY();
        int targetWindow = result.window;
        if (x < 0 || y < 0 || !isUncovered(targetWindow, x, y)) return false;

        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription tap = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 65))
                .build();
        long now = SystemClock.uptimeMillis();
        Pending verification = new Pending(candidate.key, result.app, now + 950, manual ? "화면 터치" : null);
        GestureResultCallback callback = new GestureResultCallback() {
            @Override
            public void onCancelled(GestureDescription gesture) {
                if (pending != verification) return;
                pending = null;
                if (manual || store.enabled(AdStore.AUTO)) retryCancelledTap(verification, targetWindow, button);
            }
        };
        if (!dispatchGesture(tap, callback, handler)) return false;
        pending = verification;
        nextAutomatic = now + AUTO_INTERVAL;
        enqueue(SCAN_DELAY);
        return true;
    }

    private void retryCancelledTap(Pending previous, int targetWindow, Rect button) {
        boolean locked = keyguard != null && keyguard.isKeyguardLocked();
        try (AdDetector.Analysis current = locked ? null : scanForeground()) {
            if (current != null && current.window == targetWindow && current.app.equals(previous.app)) {
                Rect bounds = new Rect();
                for (AdDetector.Candidate candidate : current.candidates) {
                    if (!candidate.key.equals(previous.key) || candidate.action != AdDetector.CLICK) continue;
                    candidate.node.getBoundsInScreen(bounds);
                    if (!button.equals(bounds)) continue;
                    sendNodeAction(current, candidate, previous.manualMethod == null ? null : "터치 취소 · 접근성 클릭");
                    return;
                }
            }
        }
        if (previous.manualMethod != null) report("터치가 취소됐고 같은 버튼을 다시 찾지 못했어요");
        enqueue(0);
    }

    private boolean isUncovered(int targetWindow, int x, int y) {
        List<AccessibilityWindowInfo> windows = getWindows();
        try {
            AccessibilityWindowInfo target = null;
            for (AccessibilityWindowInfo window : windows) {
                if (window.getId() == targetWindow) {
                    target = window;
                    break;
                }
            }
            if (target == null || target.getType() != AccessibilityWindowInfo.TYPE_APPLICATION
                    || target.isInPictureInPictureMode()) return false;
            if (!containsTouchPoint(target, x, y)) return false;
            for (AccessibilityWindowInfo window : windows) {
                if (window.getLayer() <= target.getLayer()) continue;
                if (containsTouchPoint(window, x, y)) return false;
            }
            return true;
        } finally {
            for (AccessibilityWindowInfo window : windows) window.recycle();
        }
    }

    private boolean containsTouchPoint(AccessibilityWindowInfo window, int x, int y) {
        if (Build.VERSION.SDK_INT >= 30) {
            Region region = new Region();
            window.getRegionInScreen(region);
            return region.contains(x, y);
        }
        Rect bounds = new Rect();
        window.getBoundsInScreen(bounds);
        return bounds.contains(x, y);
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
                    beginVerification(candidate.key, seenApp, null);
                    return;
                }
            }
        } finally {
            target.recycle();
        }
    }

    private void beginVerification(String key, String app, String method) {
        long now = SystemClock.uptimeMillis();
        pending = new Pending(key, app, now + (method == null ? 520 : 950), method);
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
                || app.equals("com.android.systemui") || app.equals("com.android.vending") || app.endsWith(".permissioncontroller")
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

    private void report(String message) {
        store.prefs.edit().putString(AdStore.LAST_MANUAL_ACTION, message).apply();
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}

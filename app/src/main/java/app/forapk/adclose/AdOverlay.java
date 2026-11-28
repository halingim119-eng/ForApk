package app.forapk.adclose;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;
import java.util.Set;

final class AdOverlay {
    interface Action {
        void run(String key);
    }

    private final Context context;
    private final WindowManager windows;
    private final AdStore store;
    private final Action close;
    private final Action favorite;
    private final WindowManager.LayoutParams position;
    private final LinearLayout root;
    private final LinearLayout list;
    private final ScrollView panel;
    private final TextView closeButton;
    private final TextView listButton;
    private final TextView autoButton;
    private Boolean autoEnabled;

    private boolean shown;
    private boolean expanded;
    private String closeLabel;
    private String screenStatus = "";
    private Set<String> available = Collections.emptySet();
    private Set<String> listedAvailable = Collections.emptySet();
    private String listedStatus;
    private String listed;
    private List<AdStore.Record> records = Collections.emptyList();

    AdOverlay(Context context, AdStore store, Action close, Action favorite) {
        this.context = context;
        this.store = store;
        this.close = close;
        this.favorite = favorite;
        windows = context.getSystemService(WindowManager.class);
        position = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT);
        position.gravity = Gravity.TOP | Gravity.RIGHT;
        position.x = store.prefs.getInt("popup_x", dp(9));
        position.y = store.prefs.getInt("popup_y", dp(106));
        position.setTitle("광고 닫기 팝업");

        root = Ui.column(context);
        root.setGravity(Gravity.RIGHT);
        LinearLayout bar = new LinearLayout(context);
        bar.setElevation(dp(3));
        bar.setBackground(Ui.shape(context, Ui.GREEN, 24));
        bar.setPadding(dp(3), dp(3), dp(3), dp(3));
        root.addView(bar, new LinearLayout.LayoutParams(-2, -2));

        closeButton = Ui.button(context, "×", Ui.WHITE, Ui.GREEN, () -> close.run(null));
        closeButton.setTextSize(24);
        closeButton.setContentDescription("현재 광고 닫기");
        compact(bar, closeButton, 44);
        closeButton.setOnTouchListener(new Drag());

        autoButton = Ui.button(context, "자동", Ui.WHITE, Ui.GREEN,
                () -> store.set(AdStore.AUTO, !store.enabled(AdStore.AUTO)));
        autoButton.setTextSize(12);
        compact(bar, autoButton, 56);
        updateAutoButton();

        listButton = Ui.button(context, "≡", Ui.WHITE, Ui.GREEN, this::togglePanel);
        listButton.setTextSize(19);
        listButton.setContentDescription("닫기 동작 목록 열기");
        compact(bar, listButton, 44);

        panel = new ScrollView(context);
        panel.setFillViewport(false);
        panel.setElevation(dp(4));
        panel.setBackground(Ui.shape(context, Ui.WHITE, 16));
        panel.setVisibility(View.GONE);
        list = Ui.column(context);
        list.setPadding(dp(8), dp(8), dp(8), dp(8));
        panel.addView(list);
        LinearLayout.LayoutParams panelSize = new LinearLayout.LayoutParams(dp(244), dp(220));
        panelSize.topMargin = dp(6);
        root.addView(panel, panelSize);
        root.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (shown && clamp()) windows.updateViewLayout(root, position);
        });
    }

    private int dp(float size) {
        return Ui.dp(context, size);
    }

    private void compact(LinearLayout bar, TextView view, int width) {
        view.setPadding(0, 0, 0, 0);
        view.setMinHeight(0);
        bar.addView(view, new LinearLayout.LayoutParams(dp(width), dp(44)));
    }

    void show() {
        if (shown) return;
        clamp();
        try {
            windows.addView(root, position);
            shown = true;
        } catch (WindowManager.BadTokenException ignored) {
            shown = false;
        }
    }

    void hide() {
        if (!shown) return;
        shown = false;
        windows.removeViewImmediate(root);
        expanded = false;
        panel.setVisibility(View.GONE);
        listButton.setContentDescription("닫기 동작 목록 열기");
    }

    void update(boolean adVisible, boolean visualReady, Set<String> available, List<AdStore.Record> updated) {
        updateAutoButton();
        records = updated;
        this.available = available;
        boolean ready = visualReady || !available.isEmpty();
        screenStatus = visualReady ? "화면 글자로 광고 닫기 가능" : ready ? "현재 광고를 닫을 수 있어요"
                : adVisible ? "광고 감지 · 닫기 버튼 대기" : "현재 실행할 수 있는 동작이 없어요";
        String label = ready ? "×" : adVisible ? "…" : "×";
        if (!label.equals(closeLabel) || !screenStatus.contentEquals(closeButton.getContentDescription())) {
            closeLabel = label;
            closeButton.setText(label);
            closeButton.setTextColor(ready ? Ui.INK : Ui.WHITE);
            closeButton.setBackground(Ui.ripple(context, ready ? Ui.MINT : Ui.GREEN, 24));
            closeButton.setContentDescription(screenStatus);
        }
        if (expanded) renderList();
    }

    void updateAutoButton() {
        boolean enabled = store.enabled(AdStore.AUTO);
        if (autoEnabled != null && enabled == autoEnabled) return;
        autoEnabled = enabled;
        autoButton.setText(enabled ? "자동 켬" : "자동 끔");
        autoButton.setContentDescription(enabled ? "자동 닫기 켜짐 · 끄기" : "자동 닫기 꺼짐 · 켜기");
        autoButton.setTextColor(enabled ? Ui.INK : Ui.WHITE);
        autoButton.setBackground(Ui.ripple(context, enabled ? Ui.MINT : Ui.GREEN, 24));
    }

    private void togglePanel() {
        expanded = !expanded;
        panel.setVisibility(expanded ? View.VISIBLE : View.GONE);
        listButton.setContentDescription(expanded ? "닫기 동작 목록 접기" : "닫기 동작 목록 열기");
        if (expanded) renderList();
    }

    private void renderList() {
        String current = store.prefs.getString(AdStore.RECORDS, "[]");
        if (current.equals(listed) && screenStatus.equals(listedStatus)
                && available.equals(listedAvailable)) return;
        listed = current;
        listedStatus = screenStatus;
        listedAvailable = available;
        list.removeAllViews();
        TextView title = Ui.text(context, "닫기 동작", 14, Ui.GREEN, true);
        title.setPadding(dp(8), dp(4), dp(8), dp(5));
        list.addView(title);
        TextView status = Ui.text(context, screenStatus, 12, Ui.GRAY, false);
        status.setPadding(dp(8), 0, dp(8), dp(5));
        list.addView(status);
        if (records.isEmpty()) {
            TextView empty = Ui.text(context, "감지한 동작이 없어요", 13, Ui.GRAY, false);
            empty.setPadding(dp(8), dp(12), dp(8), dp(8));
            list.addView(empty);
        }
        for (AdStore.Record record : records) {
            LinearLayout row = new LinearLayout(context);
            row.setGravity(Gravity.CENTER_VERTICAL);
            String label = Ui.appName(context, record.app) + " · " + record.name();
            boolean canRun = available.contains(record.key);
            TextView play = Ui.button(context, label, canRun ? Ui.INK : Ui.GRAY, Ui.WHITE,
                    () -> close.run(record.key));
            play.setEnabled(canRun);
            play.setContentDescription(canRun ? label : label + " · 이전 기록");
            play.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            play.setTextSize(13);
            play.setMaxLines(2);
            row.addView(play, new LinearLayout.LayoutParams(0, -2, 1));
            TextView star = Ui.button(context, record.favorite ? "★" : "☆", Ui.GREEN, Ui.WHITE,
                    () -> favorite.run(record.key));
            star.setContentDescription(record.favorite ? label + " 찜 해제" : label + " 찜하기");
            row.addView(star, new LinearLayout.LayoutParams(dp(44), -2));
            list.addView(row);
        }
    }

    @SuppressWarnings("deprecation")
    private boolean clamp() {
        Rect screen = new Rect();
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            screen.set(windows.getCurrentWindowMetrics().getBounds());
        } else {
            windows.getDefaultDisplay().getRectSize(screen);
        }
        int x = Math.max(0, Math.min(position.x, screen.width() - Math.max(root.getWidth(), dp(150))));
        int y = Math.max(0, Math.min(position.y, screen.height() - Math.max(root.getHeight(), dp(50)) - dp(56)));
        boolean changed = x != position.x || y != position.y;
        position.x = x;
        position.y = y;
        return changed;
    }

    private final class Drag implements View.OnTouchListener {
        private float downX;
        private float downY;
        private int startX;
        private int startY;
        private boolean moved;

        @Override
        public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getRawX();
                    downY = event.getRawY();
                    startX = position.x;
                    startY = position.y;
                    moved = false;
                    view.setPressed(true);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = event.getRawX() - downX;
                    float dy = event.getRawY() - downY;
                    if (Math.hypot(dx, dy) >= ViewConfiguration.get(context).getScaledTouchSlop()) {
                        moved = true;
                        view.setPressed(false);
                    }
                    if (moved && shown) {
                        position.x = startX - Math.round(dx);
                        position.y = startY + Math.round(dy);
                        clamp();
                        windows.updateViewLayout(root, position);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    view.setPressed(false);
                    if (!moved) return view.performClick();
                    store.prefs.edit().putInt("popup_x", position.x).putInt("popup_y", position.y).apply();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    view.setPressed(false);
                    return true;
                default:
                    return true;
            }
        }
    }
}

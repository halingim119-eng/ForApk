package app.forapk.adclose;

import android.app.Activity;
import android.app.Dialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private AdStore store;
    private TextView status;
    private TextView permissionStatus;
    private TextView popupStatus;
    private LinearLayout entries;
    private final SharedPreferences.OnSharedPreferenceChangeListener changes = (prefs, key) -> {
        if (AdStore.SERVICE.equals(key) || AdStore.OVERLAY.equals(key)) showServiceStatus();
        if (AdStore.RECORDS.equals(key)) showRecords();
    };

    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = new AdStore(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Ui.PAPER);
        LinearLayout content = Ui.column(this);
        content.setPadding(dp(20), dp(22), dp(20), dp(24));
        scroll.addView(content);
        fitInsets(content);

        LinearLayout headline = new LinearLayout(this);
        headline.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_app);
        headline.addView(icon, new LinearLayout.LayoutParams(dp(46), dp(46)));
        TextView title = Ui.text(this, "광고 닫기", 29, Ui.INK, true);
        LinearLayout.LayoutParams titleSize = new LinearLayout.LayoutParams(-2, -2);
        titleSize.leftMargin = dp(12);
        headline.addView(title, titleSize);
        add(content, headline, 0);

        LinearLayout service = card(Ui.GREEN);
        status = Ui.text(this, "", 20, Ui.WHITE, true);
        add(service, status, 0);
        add(service, Ui.text(this, "화면의 접근성 정보를 확인해 광고의 닫기 동작을 찾아요.", 14,
                Ui.MINT, false), 7);
        add(content, service, 22);

        LinearLayout options = card(Ui.WHITE);
        add(options, toggle("자동 닫기", "광고와 닫기 동작이 확실할 때 자동으로 실행해요.",
                AdStore.AUTO), 0);
        add(content, options, 12);
        add(content, Ui.button(this, "감지 테스트", Ui.GREEN, Ui.MINT, this::showDemo), 12);

        TextView actions = Ui.text(this, "닫기 동작", 20, Ui.INK, true);
        add(content, actions, 24);
        entries = card(Ui.WHITE);
        add(content, entries, 9);

        TextView permissions = Ui.text(this, "권한 및 팝업", 20, Ui.INK, true);
        add(content, permissions, 24);
        add(content, permissionCard(), 9);
        add(service, Ui.button(this, "권한 설정 보기", Ui.INK, Ui.MINT,
                () -> scroll.smoothScrollTo(0, permissions.getTop())), 15);
        setContentView(scroll);
    }

    @Override
    protected void onStart() {
        super.onStart();
        store.prefs.registerOnSharedPreferenceChangeListener(changes);
        showServiceStatus();
        showRecords();
    }

    @Override
    protected void onResume() {
        super.onResume();
        showServiceStatus();
    }

    @Override
    protected void onStop() {
        store.prefs.unregisterOnSharedPreferenceChangeListener(changes);
        super.onStop();
    }

    private int dp(float value) {
        return Ui.dp(this, value);
    }

    private LinearLayout card(int color) {
        LinearLayout view = Ui.column(this);
        view.setBackground(Ui.shape(this, color, 22));
        view.setPadding(dp(15), dp(15), dp(15), dp(15));
        return view;
    }

    private void add(LinearLayout parent, View view, int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(margin);
        parent.addView(view, params);
    }

    private void fitInsets(LinearLayout content) {
        if (Build.VERSION.SDK_INT < 35) return;
        content.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout());
            view.setPadding(dp(20) + bars.left, dp(22) + bars.top,
                    dp(20) + bars.right, dp(24) + bars.bottom);
            return insets;
        });
    }

    private LinearLayout toggle(String title, String description, String key) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout labels = Ui.column(this);
        add(labels, Ui.text(this, title, 16, Ui.INK, true), 0);
        add(labels, Ui.text(this, description, 13, Ui.GRAY, false), 4);
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        Switch control = new Switch(this);
        control.setMinHeight(dp(48));
        control.setPadding(dp(8), 0, 0, 0);
        control.setContentDescription(title);
        control.setChecked(store.enabled(key));
        control.setOnCheckedChangeListener((view, checked) -> store.set(key, checked));
        row.addView(control);
        row.setOnClickListener(v -> control.toggle());
        return row;
    }

    private LinearLayout permissionCard() {
        LinearLayout card = card(Ui.WHITE);
        add(card, Ui.text(this, "접근성 서비스", 16, Ui.INK, true), 0);
        permissionStatus = Ui.text(this, "", 13, Ui.GRAY, false);
        add(card, permissionStatus, 4);
        add(card, Ui.button(this, "접근성 설정 열기", Ui.INK, Ui.MINT, this::openSettings), 12);

        View divider = new View(this);
        divider.setBackgroundColor(Ui.LINE);
        LinearLayout.LayoutParams dividerSize = new LinearLayout.LayoutParams(-1, dp(1));
        dividerSize.topMargin = dp(16);
        card.addView(divider, dividerSize);

        add(card, toggle("작은 팝업 표시", "×를 끌어서 위치를 옮길 수 있어요.", AdStore.OVERLAY), 12);
        popupStatus = Ui.text(this, "", 13, Ui.GREEN, false);
        add(card, popupStatus, 5);
        add(card, Ui.text(this, "팝업은 접근성 서비스로 표시돼요. ‘다른 앱 위에 표시’ 권한은 따로 필요 없어요.",
                13, Ui.GRAY, false), 5);
        return card;
    }

    private void openSettings() {
        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
    }

    private void showServiceStatus() {
        String active = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        ComponentName component = new ComponentName(this, AdService.class);
        boolean enabled = false;
        if (active != null) {
            for (String name : active.split(":")) {
                if (component.equals(ComponentName.unflattenFromString(name))) {
                    enabled = true;
                    break;
                }
            }
        }
        boolean connected = enabled && store.enabled(AdStore.SERVICE);
        if (connected) {
            status.setText("감지 서비스 켜짐");
        } else if (enabled) {
            status.setText("감지 서비스 연결 중");
        } else {
            status.setText("접근성 서비스 꺼짐");
        }
        permissionStatus.setText(status.getText());
        if (!store.enabled(AdStore.OVERLAY)) {
            popupStatus.setText("팝업 꺼짐");
        } else if (connected) {
            popupStatus.setText("팝업 설정 켜짐");
        } else {
            popupStatus.setText("접근성 서비스 연결 후 팝업이 표시돼요.");
        }
    }

    private void showRecords() {
        entries.removeAllViews();
        for (AdStore.Record record : store.records()) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(58));
            LinearLayout labels = Ui.column(this);
            String name = Ui.appName(this, record.app);
            add(labels, Ui.text(this, name, 15, Ui.INK, true), 0);
            String subtitle = record.name() + (record.confirmed == 0
                    ? " · 감지됨" : " · 닫힘 확인 " + record.confirmed + "회");
            add(labels, Ui.text(this, subtitle, 13, Ui.GRAY, false), 3);
            row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
            TextView star = Ui.button(this, record.favorite ? "★" : "☆", Ui.GREEN,
                    record.favorite ? Ui.MINT : Ui.PAPER, () -> store.toggleFavorite(record.key));
            star.setTextSize(19);
            star.setContentDescription(name + " " + record.name()
                    + (record.favorite ? " 찜 해제" : " 찜하기"));
            row.addView(star, new LinearLayout.LayoutParams(dp(46), -2));
            add(entries, row, entries.getChildCount() == 0 ? 0 : 6);
        }
        if (entries.getChildCount() == 0) {
            add(entries, Ui.text(this, "아직 감지한 동작이 없어요.", 15, Ui.GRAY, false), 0);
        }
    }

    private void showDemo() {
        Dialog demo = new Dialog(this);
        demo.requestWindowFeature(Window.FEATURE_NO_TITLE);
        FrameLayout ad = new FrameLayout(this);
        ad.setId(R.id.demo_ad_interstitial);
        ad.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        ad.setBackground(Ui.shape(this, Ui.GREEN, 22));

        LinearLayout body = Ui.column(this);
        body.setGravity(Gravity.CENTER);
        body.setPadding(dp(24), dp(52), dp(24), dp(36));
        TextView disclosure = Ui.text(this, "광고", 13, Ui.MINT, true);
        disclosure.setGravity(Gravity.CENTER);
        add(body, disclosure, 0);
        TextView heading = Ui.text(this, "감지 테스트", 26, Ui.WHITE, true);
        heading.setGravity(Gravity.CENTER);
        add(body, heading, 8);
        TextView tip = Ui.text(this, "작은 팝업의 ×로 닫아보세요.", 15, Ui.MINT, false);
        tip.setGravity(Gravity.CENTER);
        add(body, tip, 8);
        ad.addView(body, new FrameLayout.LayoutParams(-1, -1));

        TextView close = Ui.button(this, "×", Ui.INK, Ui.MINT, demo::dismiss);
        close.setId(R.id.demo_ad_dismiss);
        close.setTextSize(25);
        close.setContentDescription("테스트 화면 접기");
        close.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS);
            }

            @Override
            public boolean performAccessibilityAction(View host, int action, Bundle args) {
                if (action == AdDetector.DISMISS) {
                    demo.dismiss();
                    return true;
                }
                return super.performAccessibilityAction(host, action, args);
            }
        });
        FrameLayout.LayoutParams closePosition = new FrameLayout.LayoutParams(dp(48), dp(48),
                Gravity.TOP | Gravity.RIGHT);
        closePosition.setMargins(0, dp(12), dp(12), 0);
        ad.addView(close, closePosition);

        demo.setContentView(ad);
        Window window = demo.getWindow();
        if (window == null) return;
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        int width = getResources().getDisplayMetrics().widthPixels - dp(40);
        int height = Math.min(dp(420), Math.round(getResources().getDisplayMetrics().heightPixels * .7f));
        demo.show();
        window.setLayout(Math.min(width, dp(400)), height);
    }
}

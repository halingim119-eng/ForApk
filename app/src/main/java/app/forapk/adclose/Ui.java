package app.forapk.adclose;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Ui {
    static final int PAPER = 0xfff3f5ef;
    static final int WHITE = Color.WHITE;
    static final int INK = 0xff182c24;
    static final int GREEN = 0xff235a48;
    static final int MINT = 0xffdcebe0;
    static final int GRAY = 0xff52655b;
    static final int LINE = 0xffd8e0d8;

    static int dp(Context context, float amount) {
        return Math.round(amount * context.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable shape(Context context, int fill, float radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(context, radius));
        shape.setColor(fill);
        return shape;
    }

    static RippleDrawable ripple(Context context, int fill, float radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x263f6454), shape(context, fill, radius), null);
    }

    static TextView text(Context context, String label, float size, int color, boolean bold) {
        TextView view = new TextView(context);
        view.setText(label);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    static TextView button(Context context, String label, int color, int fill, Runnable action) {
        TextView view = text(context, label, 15, color, true);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(context, 46));
        view.setPadding(dp(context, 12), dp(context, 4), dp(context, 12), dp(context, 4));
        view.setBackground(ripple(context, fill, 16));
        view.setOnClickListener(v -> action.run());
        return view;
    }

    static LinearLayout column(Context context) {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    static String appName(Context context, String app) {
        try {
            PackageManager manager = context.getPackageManager();
            return manager.getApplicationLabel(manager.getApplicationInfo(app, 0)).toString();
        } catch (PackageManager.NameNotFoundException ignored) {
            return app;
        }
    }
}

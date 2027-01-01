package app.morphe.extension.mapsautomotive.patches;

import android.app.Activity;
import android.content.ContentResolver;
import android.database.ContentObserver;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import app.morphe.extension.shared.Utils;

/**
 * The report screen's look (fork addition): MyLauncher's settings, drawn here with the same sizes and colors, so the
 * screen reads as part of it. One page is a back button, a title with a line under it, an optional button on the right
 * and a scrolling column of rounded groups.
 * <p>
 * The page also keeps clear of MyLauncher's dock and music card, which float over it, as {@link CardRoom} does for Maps'
 * own screens: it asks MyLauncher's provider how far they cover the screen from each side. With that setting off the
 * answer is zero; the dock and the factory bar are there all the same, so the page then keeps the width they take.
 * Without MyLauncher the page uses the whole window. Main thread, but for the question itself.
 */
final class ReportLook {
    private static final int BACKGROUND = 0xFF000000, CARD = 0xFF1C1C1E, PRESSED = 0xFF2C2C2E, LINE = 0xFF38383A;
    static final int TEXT = 0xFFFFFFFF, DIM = 0xFF8E8E93, ACCENT = 0xFF0A84FF, GREEN = 0xFF30D158, RED = 0xFFFF453A;
    private static final int ACCENT_PRESSED = 0xFF0060DF, SWITCH_OFF = 0xFF39393D;
    private static final int TITLE_SP = 36, ROW_SP = 24, BUTTON_SP = 23, HEADING_SP = 20, SUB_SP = 18;
    private static final Uri PROVIDER = Uri.parse("content://com.mylauncher.uidensity");
    private static final Uri CHANGES = Uri.parse("content://com.mylauncher.uidensity/overlay");
    /** What the dock on the left and the factory bar on the right take, in screen pixels of the Omoda's 1920 x 720. */
    private static final int DOCK_PX = 92, FACTORY_BAR_PX = 170;

    private final Activity host;
    private final FrameLayout root;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ContentObserver observer;
    /** Covered from the screen's left and right edges, screen px. */
    private int coveredLeft, coveredRight;

    ReportLook(Activity host) {
        this.host = host;
        root = new FrameLayout(host);
        root.setBackgroundColor(BACKGROUND);
        root.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) -> {
            if (l != ol || r != or) main.post(this::place);
        });
        host.getWindow().setBackgroundDrawable(new ColorDrawable(BACKGROUND));
        host.setContentView(root);
    }

    // The room beside MyLauncher's dock and card.

    /** When the screen comes to the front. */
    void resume() {
        ask();
        if (observer != null) return;
        ContentObserver added = new ContentObserver(main) {
            @Override
            public void onChange(boolean selfChange) {
                ask();
            }
        };
        try {
            host.getContentResolver().registerContentObserver(CHANGES, false, added);
            observer = added;
        } catch (RuntimeException error) {
            // No MyLauncher.
        }
    }

    /** When the screen leaves the front. */
    void pause() {
        if (observer == null) return;
        host.getContentResolver().unregisterContentObserver(observer);
        observer = null;
    }

    // MyLauncher's answer can take half a second, so never on the main thread.
    private void ask() {
        ContentResolver resolver = host.getContentResolver();
        Utils.runOnBackgroundThread(() -> {
            int left = 0, right = 0;
            try {
                Bundle out = resolver.call(PROVIDER, "overlay", null, null);
                if (out != null) {
                    left = Math.max(0, out.getInt("left", 0));
                    right = Math.max(0, out.getInt("right", 0));
                    left = Math.max(left, DOCK_PX);
                    right = Math.max(right, FACTORY_BAR_PX);
                }
            } catch (Throwable error) {
                // No MyLauncher, or one without "overlay": the whole window.
            }
            int coveredLeft = left, coveredRight = right;
            main.post(() -> {
                this.coveredLeft = coveredLeft;
                this.coveredRight = coveredRight;
                place();
            });
        });
    }

    // Only the part that lies over this window, so a window already beside the dock gets nothing extra.
    private void place() {
        int width = root.getWidth();
        if (width <= 0) return;
        int[] at = new int[2];
        root.getLocationOnScreen(at);
        android.graphics.Point screen = new android.graphics.Point();
        host.getWindowManager().getDefaultDisplay().getRealSize(screen);
        int gap = px(20);
        int left = gap + clamp(coveredLeft - at[0], width / 3);
        int right = gap + clamp(at[0] + width - (screen.x - coveredRight), width / 3);
        if (left != root.getPaddingLeft() || right != root.getPaddingRight()) root.setPadding(left, 0, right, 0);
    }

    private static int clamp(int value, int max) {
        return Math.max(0, Math.min(value, max));
    }

    // Pages.

    /** One page; {@link #show} puts it on the screen. */
    final class Page {
        final LinearLayout view = column(), body = column();
        final FrameLayout action = new FrameLayout(host);
        final ScrollView scroll = new ScrollView(host);

        Page(String title, String line, String back, Runnable onBack) {
            LinearLayout top = row();
            top.setPadding(0, px(18), 0, px(12));
            top.addView(button("\u2039  " + back, CARD, PRESSED, TEXT, onBack));
            LinearLayout titles = column();
            titles.setPadding(px(22), 0, px(22), 0);
            TextView name = text(title, TITLE_SP, TEXT, true);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            titles.addView(name);
            if (line != null) titles.addView(text(line, SUB_SP, DIM, false));
            top.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            top.addView(action);
            view.addView(top);
            body.setPadding(0, 0, 0, px(40));
            scroll.addView(body);
            view.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        }
    }

    void show(Page page) {
        root.removeAllViews();
        root.addView(page.view);
    }

    LinearLayout group(LinearLayout body, String heading) {
        if (heading != null) {
            TextView title = text(heading, HEADING_SP, DIM, false);
            title.setPadding(px(20), px(24), px(20), px(10));
            body.addView(title);
        }
        LinearLayout group = column();
        group.setBackground(shape(CARD, 18));
        group.setClipToOutline(true);
        body.addView(group);
        return group;
    }

    /** A paragraph between groups. */
    void note(LinearLayout body, String value, int color) {
        TextView view = text(value, SUB_SP, color, false);
        view.setLineSpacing(0, 1.15f);
        view.setPadding(px(20), px(14), px(20), px(4));
        body.addView(view);
    }

    /** A row: its title, a line under it or null, and views on its right. */
    LinearLayout addRow(LinearLayout group, String title, String line, Runnable onClick, View... trailing) {
        divide(group);
        LinearLayout row = row();
        row.setPadding(px(20), px(16), px(20), px(16));
        row.setMinimumHeight(px(72));
        LinearLayout texts = column();
        texts.addView(text(title, ROW_SP, TEXT, false));
        if (line != null && !line.isEmpty()) {
            TextView sub = text(line, SUB_SP, DIM, false);
            sub.setPadding(0, px(4), 0, 0);
            texts.addView(sub);
        }
        LinearLayout.LayoutParams wide = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        wide.rightMargin = px(24);
        row.addView(texts, wide);
        for (View view : trailing) {
            LinearLayout.LayoutParams params = view.getLayoutParams() instanceof LinearLayout.LayoutParams
                    ? (LinearLayout.LayoutParams) view.getLayoutParams()
                    : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.leftMargin = px(12);
            row.addView(view, params);
        }
        if (onClick != null) {
            row.setBackground(pressable(0, CARD, PRESSED));
            row.setOnClickListener(view -> onClick.run());
        }
        group.addView(row);
        return row;
    }

    /** The line before a group's next row, none before its first. */
    void divide(LinearLayout group) {
        if (group.getChildCount() == 0) return;
        View divider = new View(host);
        divider.setBackgroundColor(LINE);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        params.leftMargin = px(20);
        group.addView(divider, params);
    }

    /** The mark of a row that opens something, with a value before it or none. */
    TextView more(String value) {
        return text((value == null ? "" : value + "   ") + "\u203a", 22, DIM, false);
    }

    TextView button(String label, Runnable onClick) {
        return button(label, CARD, PRESSED, TEXT, onClick);
    }

    TextView accentButton(String label, Runnable onClick) {
        return button(label, ACCENT, ACCENT_PRESSED, TEXT, onClick);
    }

    /** A button inside a row, where the plain one has the row's color. */
    TextView rowButton(String label, int color, Runnable onClick) {
        return button(label, PRESSED, LINE, color, onClick);
    }

    private TextView button(String label, int fill, int pressed, int color, Runnable onClick) {
        TextView view = text(label, BUTTON_SP, color, false);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setGravity(Gravity.CENTER);
        view.setPadding(px(22), px(14), px(22), px(14));
        view.setMinHeight(px(60));
        view.setMinWidth(px(96));
        view.setSingleLine(true);
        view.setBackground(pressable(40, fill, pressed));
        view.setOnClickListener(clicked -> onClick.run());
        return view;
    }

    /** MyLauncher's drop-down for a row: shows the choice and opens the list. */
    TextView choice(String title, String[] labels, int current, String cancel, java.util.function.IntConsumer picked) {
        return rowButton(labels[current] + "   \u25be", TEXT, () -> new android.app.AlertDialog.Builder(host)
                .setTitle(title)
                .setSingleChoiceItems(labels, current, (dialog, which) -> {
                    dialog.dismiss();
                    if (which != current) picked.accept(which);
                })
                .setNegativeButton(cancel, null)
                .show());
    }

    /** MyLauncher's switch. The row turns it with {@link #flip}. */
    final class Toggle extends FrameLayout {
        private final View knob = new View(host);
        private boolean on;
        private Runnable changed;

        Toggle(boolean on, String name) {
            super(host);
            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(Color.WHITE);
            knob.setBackground(circle);
            addView(knob, new FrameLayout.LayoutParams(px(32), px(32), Gravity.CENTER_VERTICAL));
            setLayoutParams(new LinearLayout.LayoutParams(px(64), px(38)));
            setContentDescription(name);
            set(on);
        }

        void onChange(Runnable action) {
            changed = action;
        }

        boolean isOn() {
            return on;
        }

        void flip() {
            set(!on);
            if (changed != null) changed.run();
        }

        private void set(boolean value) {
            on = value;
            setBackground(shape(on ? GREEN : SWITCH_OFF, 19));
            knob.setTranslationX(on ? px(29) : px(3));
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName("android.widget.Switch");
            info.setCheckable(true);
            info.setChecked(on);
        }
    }

    // Parts.

    TextView text(CharSequence value, int sp, int color, boolean bold) {
        TextView view = new TextView(host);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    LinearLayout column() {
        LinearLayout layout = new LinearLayout(host);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    LinearLayout row() {
        LinearLayout layout = new LinearLayout(host);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    int px(int dp) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, host.getResources().getDisplayMetrics());
    }

    private GradientDrawable shape(int color, int radiusDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(px(radiusDp));
        return shape;
    }

    private Drawable pressable(int radiusDp, int normal, int pressed) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, shape(pressed, radiusDp));
        states.addState(new int[0], shape(normal, radiusDp));
        return states;
    }
}

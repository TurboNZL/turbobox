package app.turbobox;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/** Shared sizes, colours and small view builders. The app is built from plain Views, like Tether. */
final class Ui {
    // The palette follows the chosen theme (Prefs.theme): 0 = Material 3 Expressive (the default), 1 = Liquid glass. Set by {@link #init}
    // before any screen is drawn; a change bumps {@link #version}, and every open screen draws itself again when it is next shown.
    static final int THEME_M3E = 0, THEME_GLASS = 1;
    static final String[] THEME_NAMES = {"Material 3 Expressive", "Liquid glass"};
    static int BG, CARD, STROKE, TEXT, DIM, FAINT, SHEET;
    static int theme = THEME_M3E;
    static int version;
    private static float radiusScale = 1.4f;

    static final int GREEN = 0xFFA6E22E;       // TurboBox's own colour (the emblem): a lime, so it never reads as another app
    static final int AMBER = 0xFFFBBF24;
    static final int RED = 0xFFE10600;         // the engine red

    static {
        apply(THEME_M3E);
    }

    /** Reads the saved theme; called when the app starts and whenever the setting changes. */
    static void init(Context c) {
        int t = Prefs.theme(c);
        if (t != theme) version++;
        apply(t);
    }

    private static void apply(int t) {
        theme = t == THEME_GLASS ? THEME_GLASS : THEME_M3E;
        if (theme == THEME_GLASS) {
            // Liquid glass: a deep blue-violet backdrop, panels that are see-through with a bright edge, big soft corners.
            BG = 0xFF0A1128;
            CARD = 0x24FFFFFF;
            STROKE = 0x40FFFFFF;
            TEXT = 0xFFF4F6FF;
            DIM = 0xFFB9C0DA;
            FAINT = 0xFF8D96B8;
            SHEET = 0xE0141C3C;
            radiusScale = 1.3f;
        } else {
            // Material 3 Expressive: tonal surfaces tinted by the lime seed (no outlines), large rounded shapes.
            BG = 0xFF11140C;
            CARD = 0xFF1E2217;
            STROKE = 0;
            TEXT = 0xFFE4E7D6;
            DIM = 0xFFC3C8B0;
            FAINT = 0xFF8D927F;
            SHEET = 0xFF23281B;
            radiusScale = 1.5f;
        }
    }

    /** The backdrop of a screen: the flat tonal colour, or the glass theme's soft gradient. */
    static android.graphics.drawable.Drawable backdrop() {
        if (theme != THEME_GLASS) return new android.graphics.drawable.ColorDrawable(BG);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF0A1128, 0xFF1B1245, 0xFF0B2A3A});
        return g;
    }

    private Ui() {
    }

    /** A switch that can be seen on the dark background: lime when on, a light grey track when off. */
    static android.widget.Switch toggle(Context c) {
        android.widget.Switch sw = new android.widget.Switch(c);
        int[][] states = {{android.R.attr.state_checked}, {}};
        sw.setTrackTintList(new ColorStateList(states, new int[]{withAlpha(GREEN, 0.55f), 0xFF6A6A78}));
        sw.setThumbTintList(new ColorStateList(states, new int[]{GREEN, 0xFFD6D6DE}));
        sw.setTextColor(TEXT);
        return sw;
    }

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static float dpf(Context c, float v) {
        return v * c.getResources().getDisplayMetrics().density;
    }

    /** The system UI font at a given weight (400 regular, 500 medium, 600 semibold). */
    static Typeface font(int weight) {
        if (Build.VERSION.SDK_INT >= 28) return Typeface.create(Typeface.DEFAULT, weight, false);
        return weight >= 600 ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT;
    }

    /** {@code family}: "monospace", "sans-serif-medium", "semibold"; anything else is regular. */
    static TextView text(Context c, CharSequence s, float sp, int color, String family) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if ("monospace".equals(family)) {
            t.setTypeface(Typeface.MONOSPACE);
        } else if ("semibold".equals(family)) {
            t.setTypeface(font(600));
        } else if ("sans-serif-medium".equals(family)) {
            t.setTypeface(font(500));
        } else {
            t.setTypeface(font(400));
        }
        t.setIncludeFontPadding(false);
        return t;
    }

    static int withAlpha(int color, float alpha) {
        int a = Math.round(Math.max(0f, Math.min(1f, alpha)) * 255f);
        return (color & 0x00FFFFFF) | (a << 24);
    }

    /**
     * A rounded shape. Corners follow the theme (rounder in both than a plain Material card); in the glass theme a see-through fill
     * also gets a lighter top and a bright edge, so it reads as a pane of glass over the backdrop.
     */
    static GradientDrawable rounded(Context c, int fill, int stroke, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        int alpha = fill >>> 24;
        if (theme == THEME_GLASS && alpha > 6 && alpha < 0xC0) {
            g.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
            g.setColors(new int[]{(fill & 0x00FFFFFF) | (Math.min(255, Math.round(alpha * 1.5f)) << 24), fill});
            if (stroke == 0) stroke = 0x2EFFFFFF;
        } else {
            g.setColor(fill);
        }
        g.setCornerRadius(dpf(c, radiusDp >= 100 ? radiusDp : radiusDp * radiusScale));
        if (stroke != 0) g.setStroke(dp(c, 1), stroke);
        return g;
    }

    /** The background of a sheet that rises from the bottom: rounded on top, a bright edge in the glass theme. */
    static GradientDrawable sheetBackground(Context c) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(SHEET);
        float r = dpf(c, theme == THEME_GLASS ? 32 : 36);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        bg.setStroke(dp(c, 1), theme == THEME_GLASS ? 0x4DFFFFFF : STROKE);
        return bg;
    }

    /** Springy press feedback (it shrinks a little under the finger and bounces back), the same on every tappable shape. Never takes the touch. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    static void pressable(View v) {
        v.setOnTouchListener((view, e) -> {
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    view.animate().cancel();
                    view.animate().scaleX(0.94f).scaleY(0.94f).setDuration(90).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
                    break;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    if (view.getElevation() > 0f) break;   // lifted by a drag (ReorderGrid): it settles itself
                    view.animate().cancel();
                    view.animate().scaleX(1f).scaleY(1f).setDuration(320).setInterpolator(new android.view.animation.OvershootInterpolator(3f)).start();
                    break;
                default:
            }
            return false;
        });
    }

    /** Children rise and fade in one after another (a screen opening, a tab changing). */
    static void reveal(ViewGroup parent) {
        int n = parent.getChildCount();
        float rise = dpf(parent.getContext(), 18);
        for (int i = 0; i < n; i++) {
            View ch = parent.getChildAt(i);
            ch.setAlpha(0f);
            ch.setTranslationY(rise);
            ch.animate().alpha(1f).translationY(0f).setStartDelay(Math.min(i, 9) * 35L).setDuration(380)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)).start();
        }
    }

    /** A rounded panel with padding; children are added vertically. */
    static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(rounded(c, CARD, STROKE, 16));
        int p = dp(c, 14);
        l.setPadding(p, p, p, p);
        return l;
    }

    /** A tappable pill: filled with the tint at low strength. */
    static TextView pill(Context c, String label, int tint) {
        TextView t = text(c, label, 14f, TEXT, "sans-serif-medium");
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 6), dp(c, 11), dp(c, 6), dp(c, 11));
        t.setClickable(true);
        tint(c, t, tint);
        pressable(t);
        return t;
    }

    static void tint(Context c, TextView t, int tint) {
        boolean plain = tint == 0;
        t.setBackground(rounded(c, plain ? withAlpha(theme == THEME_GLASS ? Color.WHITE : TEXT, 0.12f) : withAlpha(tint, 0.30f),
                plain ? STROKE : withAlpha(tint, theme == THEME_GLASS ? 0.55f : 0f), 100));
    }

    static LinearLayout.LayoutParams match(int heightPx) {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heightPx);
    }

    static LinearLayout.LayoutParams wrapWidth(Context c, int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(c, topDp);
        return p;
    }

    static LinearLayout.LayoutParams weight(Context c, int leftDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p.leftMargin = dp(c, leftDp);
        return p;
    }

    /** Page title bar with a Back pill: used by every screen but the session. */
    static LinearLayout screen(Activity a, String title, LinearLayout body) {
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(backdrop());
        int pad = dp(a, 16);
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(pad, dp(a, 14), pad, dp(a, 6));
        TextView back = text(a, "‹ Back", 15f, GREEN, "sans-serif-medium");
        back.setPadding(0, dp(a, 6), dp(a, 14), dp(a, 6));
        back.setOnClickListener(v -> a.finish());
        head.addView(back);
        head.addView(text(a, title, 20f, TEXT, "semibold"));
        root.addView(head, match(ViewGroup.LayoutParams.WRAP_CONTENT));
        android.widget.ScrollView scroll = new android.widget.ScrollView(a);
        body.setPadding(pad, dp(a, 8), pad, dp(a, 28));
        scroll.addView(body, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    /**
     * A dark sheet that rises from the bottom and scrolls: {@code col} is its content (the caller fills it, then calls
     * {@code show()}). Same look as the session's settings.
     */
    static android.app.Dialog sheet(Activity act, LinearLayout col) {
        android.app.Dialog d = new android.app.Dialog(act);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        android.widget.ScrollView scroll = new android.widget.ScrollView(act);
        int pad = dp(act, 18);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(pad, dp(act, 18), pad, dp(act, 22));
        col.setBackground(sheetBackground(act));
        scroll.addView(col, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        d.setContentView(scroll);
        android.view.Window w = d.getWindow();
        Dimmer.apply(act, w);
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
            w.setDimAmount(0.45f);
            w.setWindowAnimations(R.style.SheetAnim);
            if (theme == THEME_GLASS && Build.VERSION.SDK_INT >= 31) {
                // The page behind the sheet is blurred when the phone allows it (cross-window blur); otherwise it is just dimmed.
                android.view.WindowManager.LayoutParams lp = w.getAttributes();
                lp.flags |= android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
                lp.setBlurBehindRadius(40);
                w.setAttributes(lp);
            }
            w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        return d;
    }

    static View spacer(Context c, int dp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(c, dp)));
        return v;
    }

    interface OnValue {
        void onValue(float value, boolean fromUser);
    }

    /** A slider from 0 to {@code max} (1.0 = 100%), in 1% steps, tinted with the app colour. */
    static SeekBar slider(Context c, float max, float value, OnValue l) {
        SeekBar bar = new SeekBar(c);
        final int steps = Math.round(max * 100f);
        bar.setMax(steps);
        bar.setProgress(Math.round(Math.max(0f, Math.min(max, value)) * 100f));
        bar.setProgressTintList(ColorStateList.valueOf(GREEN));
        bar.setThumbTintList(ColorStateList.valueOf(GREEN));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar b, int progress, boolean fromUser) {
                l.onValue(progress / 100f, fromUser);
            }

            @Override
            public void onStartTrackingTouch(SeekBar b) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar b) {
            }
        });
        return bar;
    }

    /** "7:30 AM" or "07:30", the way the phone is set to show the time. */
    static String formatTime(Context c, int hour, int minute) {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.set(java.util.Calendar.HOUR_OF_DAY, hour);
        cal.set(java.util.Calendar.MINUTE, minute);
        return android.text.format.DateFormat.getTimeFormat(c).format(cal.getTime());
    }

    static String pct(float value) {
        return String.format(java.util.Locale.US, "%d%%", Math.round(value * 100f));
    }

    /** A small dim explanatory line. */
    static TextView hint(Context c, String s) {
        TextView t = text(c, s, 13f, FAINT, "sans-serif");
        t.setLineSpacing(0f, 1.1f);
        return t;
    }

    static TextView label(Context c, String s) {
        return text(c, s, 14f, DIM, "sans-serif-medium");
    }

    static LinearLayout.LayoutParams lp(Context c, int topDp, int bottomDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(c, topDp);
        p.bottomMargin = dp(c, bottomDp);
        return p;
    }

    /**
     * A section of a settings sheet: a card with a coloured icon and title, and the content added to the returned column.
     */
    static LinearLayout section(Context c, LinearLayout parent, IconButton.Icon icon, String title, int tint) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(c, withAlpha(tint, 0.07f), withAlpha(tint, 0.28f), 16));
        int p = dp(c, 14);
        card.setPadding(p, dp(c, 12), p, dp(c, 12));
        LinearLayout head = new LinearLayout(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        IconButton ic = new IconButton(c, icon, title);
        ic.setClickable(false);
        ic.setOnLongClickListener(null);
        ic.setIconColor(tint);
        ic.setBackground(rounded(c, withAlpha(tint, 0.18f), 0, 100));
        head.addView(ic, new LinearLayout.LayoutParams(dp(c, 34), dp(c, 34)));
        TextView t = text(c, title, 16f, tint, "semibold");
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-2, -2);
        tp.leftMargin = dp(c, 10);
        head.addView(t, tp);
        card.addView(head);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(c, 12);
        parent.addView(card, lp);
        return card;
    }

    interface OnPick {
        void picked(int index);
    }

    /** A row of choices where exactly one is on: a segmented control that scrolls sideways when it is long. */
    static android.widget.HorizontalScrollView segmented(Context c, String[] labels, int selected, int tint, OnPick l) {
        android.widget.HorizontalScrollView scroll = new android.widget.HorizontalScrollView(c);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(c);
        row.setBackground(rounded(c, withAlpha(theme == THEME_GLASS ? Color.WHITE : TEXT, 0.08f), STROKE, 100));
        row.setPadding(dp(c, 3), dp(c, 3), dp(c, 3), dp(c, 3));
        TextView[] chips = new TextView[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int at = i;
            TextView t = text(c, labels[i], 13.5f, i == selected ? BG : DIM, "sans-serif-medium");
            pressable(t);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(c, 13), dp(c, 8), dp(c, 13), dp(c, 8));
            t.setBackground(i == selected ? rounded(c, tint, 0, 100) : null);
            t.setOnClickListener(v -> {
                for (int k = 0; k < chips.length; k++) {
                    chips[k].setTextColor(k == at ? BG : DIM);
                    chips[k].setBackground(k == at ? rounded(c, tint, 0, 100) : null);
                }
                l.picked(at);
            });
            chips[i] = t;
            row.addView(t);
        }
        scroll.addView(row);
        return scroll;
    }

    /** Full-width tabs (two or three): the chosen one is filled, and tapping another calls {@code l}. */
    static LinearLayout tabs(Context c, String[] labels, int selected, OnPick l) {
        LinearLayout row = new LinearLayout(c);
        row.setBackground(rounded(c, withAlpha(theme == THEME_GLASS ? Color.WHITE : TEXT, 0.08f), STROKE, 100));
        row.setPadding(dp(c, 4), dp(c, 4), dp(c, 4), dp(c, 4));
        for (int i = 0; i < labels.length; i++) {
            final int at = i;
            TextView t = text(c, labels[i], 15f, i == selected ? BG : DIM, "sans-serif-medium");
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(c, 8), dp(c, 11), dp(c, 8), dp(c, 11));
            t.setBackground(i == selected ? rounded(c, GREEN, 0, 100) : null);
            t.setOnClickListener(v -> {
                if (at != selected) l.picked(at);
            });
            pressable(t);
            row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        return row;
    }

    /** A slider with its label and current value on one line above it. */
    static LinearLayout sliderRow(Context c, String label, String value, float max, float start, int tint, OnValue l, java.util.function.Function<Float, String> format) {
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout line = new LinearLayout(c);
        line.addView(text(c, label, 14.5f, TEXT, "sans-serif-medium"), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView v = text(c, value, 14.5f, tint, "sans-serif-medium");
        line.addView(v);
        col.addView(line);
        SeekBar bar = slider(c, max, start, (val, fromUser) -> {
            v.setText(format.apply(val));
            l.onValue(val, fromUser);
        });
        bar.setProgressTintList(ColorStateList.valueOf(tint));
        bar.setThumbTintList(ColorStateList.valueOf(tint));
        col.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        return col;
    }

    /** A slider whose track has a tick at 100%: everything past it is boost. */
    private static final class BoostBar extends SeekBar {
        private final android.graphics.Paint tick = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final float at;   // where 100% is, 0..1 along the track

        BoostBar(Context c, float at) {
            super(c);
            this.at = at;
            tick.setColor(TEXT);
            tick.setStrokeWidth(dpf(c, 2.5f));
            tick.setStrokeCap(android.graphics.Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            float left = getPaddingLeft(), right = getWidth() - getPaddingRight();
            float x = left + (right - left) * at, mid = getHeight() / 2f, half = dpf(getContext(), 9);
            canvas.drawLine(x, mid - half, x, mid + half, tick);
        }
    }

    /**
     * A page volume slider (0 to {@code max}, which is above 100%): a tick marks 100%, and past it the slider and its number turn amber with
     * a small arrow, because boosting a page turns the other pages down instead of changing their own sliders.
     */
    static LinearLayout boostRow(Context c, String label, float max, float start, int tint, OnValue l) {
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout line = new LinearLayout(c);
        line.addView(text(c, label, 14.5f, TEXT, "sans-serif-medium"), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView v = text(c, pct(start), 14.5f, start > 1.005f ? AMBER : tint, "sans-serif-medium");
        line.addView(v);
        col.addView(line);
        BoostBar bar = new BoostBar(c, 1f / max);
        bar.setMax(Math.round(max * 100f));
        bar.setProgress(Math.round(Math.max(0f, Math.min(max, start)) * 100f));
        Runnable paint = () -> {
            boolean boost = bar.getProgress() > 100;
            int color = boost ? AMBER : tint;
            bar.setProgressTintList(ColorStateList.valueOf(color));
            bar.setThumbTintList(ColorStateList.valueOf(color));
            v.setTextColor(color);
            v.setText(boost ? pct(bar.getProgress() / 100f) + "  \u2193 others" : pct(bar.getProgress() / 100f));
        };
        paint.run();
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar b, int progress, boolean fromUser) {
                paint.run();
                l.onValue(progress / 100f, fromUser);
            }

            @Override
            public void onStartTrackingTouch(SeekBar b) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar b) {
            }
        });
        col.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        return col;
    }

    /** A switch with a title and a one-line explanation under it. */
    static LinearLayout switchRow(Context c, String title, String sub, boolean on, int tint, android.widget.CompoundButton.OnCheckedChangeListener l) {
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        android.widget.Switch sw = toggle(c);
        sw.setText(title);
        sw.setTextColor(TEXT);
        sw.setTextSize(15f);
        sw.setChecked(on);
        sw.setThumbTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{tint, 0xFFD6D6DE}));
        sw.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{withAlpha(tint, 0.55f), 0xFF6A6A78}));
        sw.setOnCheckedChangeListener(l);
        col.addView(sw);
        if (sub != null && !sub.isEmpty()) {
            TextView h = hint(c, sub);
            h.setTextSize(12f);
            col.addView(h, lp(c, 1, 0));
        }
        return col;
    }
}

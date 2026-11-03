package com.donialink.pos;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.content.SharedPreferences;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;

/** DoniaLink brand kit look (tokens.css / components.css) for plain Android views. */
public class Ui {
    public static final int NAVY = Color.parseColor("#0E3F64");
    public static final int NAVY_SOFT = Color.parseColor("#E4EDF5");
    public static final int GREEN = Color.parseColor("#4CB34F");
    public static final int GREEN_INK = Color.parseColor("#2D7A31");
    public static final int GREEN_SOFT = Color.parseColor("#E6F4E6");
    public static final int INK = Color.parseColor("#0B1C2B");
    public static final int INK_MUTED = Color.parseColor("#4A5D70");
    public static final int SURFACE = Color.parseColor("#F5F7FA");
    public static final int RAISED = Color.WHITE;
    public static final int LINE = Color.parseColor("#D6DEE6");
    public static final int LINE_STRONG = Color.parseColor("#7D8D9D");
    public static final int DANGER = Color.parseColor("#B42318");

    private static Typeface display, sans, sansBold;

    public static Typeface display(Context c) {
        if (display == null) display = font(c, "ReadexPro-600", Typeface.DEFAULT_BOLD);
        return display;
    }

    public static Typeface sans(Context c) {
        if (sans == null) sans = font(c, "IBMPlexSansArabic-400", Typeface.DEFAULT);
        return sans;
    }

    public static Typeface sansBold(Context c) {
        if (sansBold == null) sansBold = font(c, "IBMPlexSansArabic-600", Typeface.DEFAULT_BOLD);
        return sansBold;
    }

    private static Typeface font(Context c, String name, Typeface fallback) {
        try {
            return Typeface.createFromAsset(c.getAssets(), name + ".ttf");
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    public static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    static GradientDrawable box(int fill, int stroke, Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(c, radiusDp));
        if (stroke != 0) g.setStroke(dp(c, 1), stroke);
        return g;
    }

    /**
     * Page: grey surface, centred white card (max 520dp wide) with the logo on top.
     * Returns the card; add content to it.
     */
    public static LinearLayout page(Activity a) {
        a.getWindow().setStatusBarColor(NAVY);
        ScrollView scroll = new ScrollView(a);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(SURFACE);

        FrameLayout center = new FrameLayout(a);
        int pad = dp(a, 16);
        center.setPadding(pad, dp(a, 24), pad, dp(a, 24));
        scroll.addView(center, new ViewGroup.LayoutParams(-1, -2));

        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(box(RAISED, LINE, a, 16));
        card.setElevation(dp(a, 2));
        int cp = dp(a, 24);
        card.setPadding(cp, cp, cp, cp);
        int maxW = dp(a, 520);
        int screenW = a.getResources().getDisplayMetrics().widthPixels - 2 * pad;
        center.addView(card, new FrameLayout.LayoutParams(Math.min(maxW, screenW), -2, Gravity.CENTER_HORIZONTAL));

        ImageView logo = new ImageView(a);
        logo.setImageResource(R.drawable.logo);
        logo.setAdjustViewBounds(true);
        logo.setScaleType(ImageView.ScaleType.FIT_START);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(a, 36));
        lp.bottomMargin = dp(a, 20);
        card.addView(logo, lp);

        a.setContentView(scroll);
        return card;
    }

    public static TextView title(Context c, String s) {
        TextView t = text(c, s, 22, INK);
        t.setTypeface(display(c));
        t.setPadding(0, 0, 0, dp(c, 4));
        return t;
    }

    /** Section heading, navy like .dl-fieldset legend. */
    public static TextView heading(Context c, String s) {
        TextView t = text(c, s, 17, NAVY);
        t.setTypeface(display(c));
        t.setPadding(0, dp(c, 20), 0, dp(c, 6));
        return t;
    }

    public static TextView label(Context c, String s) {
        TextView t = text(c, s, 14, INK);
        t.setTypeface(sansBold(c));
        t.setPadding(0, dp(c, 12), 0, dp(c, 4));
        return t;
    }

    public static TextView help(Context c, String s) {
        TextView t = text(c, s, 13, INK_MUTED);
        t.setPadding(0, dp(c, 4), 0, 0);
        return t;
    }

    public static TextView error(Context c) {
        TextView t = text(c, "", 14, DANGER);
        t.setPadding(0, dp(c, 10), 0, 0);
        t.setVisibility(View.GONE);
        return t;
    }

    public static TextView text(Context c, String s, float sp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(sans(c));
        return t;
    }

    public static EditText input(Context c, String hint, int inputType) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(inputType);
        e.setTextSize(15);
        e.setTextColor(INK);
        e.setHintTextColor(INK_MUTED);
        e.setTypeface(sans(c));
        e.setBackground(box(RAISED, LINE_STRONG, c, 6));
        int p = dp(c, 12);
        e.setPadding(p, dp(c, 10), p, dp(c, 10));
        e.setMinHeight(dp(c, 44));
        return e;
    }

    public static EditText urlInput(Context c, String hint) {
        return input(c, hint, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
    }

    public static Button primary(Context c, String s, View.OnClickListener l) {
        Button b = button(c, s, l);
        b.setTextColor(Color.WHITE);
        b.setBackground(ripple(c, box(NAVY, 0, c, 10)));
        return b;
    }

    public static Button secondary(Context c, String s, View.OnClickListener l) {
        Button b = button(c, s, l);
        b.setTextColor(INK);
        b.setBackground(ripple(c, box(RAISED, LINE_STRONG, c, 10)));
        return b;
    }

    public static Button ghost(Context c, String s, View.OnClickListener l) {
        Button b = button(c, s, l);
        b.setTextColor(NAVY);
        b.setBackground(ripple(c, box(Color.TRANSPARENT, 0, c, 10)));
        return b;
    }

    private static Button button(Context c, String s, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTypeface(sansBold(c));
        b.setMinHeight(dp(c, 48));
        b.setStateListAnimator(null);
        b.setOnClickListener(l);
        return b;
    }

    private static RippleDrawable ripple(Context c, GradientDrawable bg) {
        return new RippleDrawable(ColorStateList.valueOf(Color.parseColor("#330E3F64")), bg, null);
    }

    public static CheckBox check(Context c, String s, boolean on) {
        CheckBox b = new CheckBox(c);
        b.setText(s);
        b.setTextSize(15);
        b.setTextColor(INK);
        b.setTypeface(sans(c));
        b.setButtonTintList(ColorStateList.valueOf(NAVY));
        b.setChecked(on);
        b.setPadding(b.getPaddingLeft(), dp(c, 6), 0, dp(c, 6));
        return b;
    }

    public static RadioButton radio(Context c, String s) {
        RadioButton r = new RadioButton(c);
        r.setId(View.generateViewId());
        r.setText(s);
        r.setTextSize(15);
        r.setTextColor(INK);
        r.setTypeface(sans(c));
        r.setButtonTintList(ColorStateList.valueOf(NAVY));
        r.setPadding(r.getPaddingLeft(), dp(c, 6), dp(c, 20), dp(c, 6));
        return r;
    }

    /** Tappable list row: name + optional status badge (like .dl-badge). */
    public static View row(Context c, String name, String badge, boolean badgeGreen, View.OnClickListener l) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        int p = dp(c, 16);
        r.setPadding(p, dp(c, 14), p, dp(c, 14));
        r.setBackground(ripple(c, box(RAISED, LINE, c, 10)));
        r.setOnClickListener(l);

        TextView n = text(c, name, 16, INK);
        n.setTypeface(sansBold(c));
        r.addView(n, new LinearLayout.LayoutParams(0, -2, 1));

        if (badge != null && !badge.isEmpty()) {
            TextView b = text(c, badge, 13, badgeGreen ? GREEN_INK : INK_MUTED);
            b.setTypeface(sansBold(c));
            b.setBackground(box(badgeGreen ? GREEN_SOFT : SURFACE, badgeGreen ? 0 : LINE, c, 999));
            b.setPadding(dp(c, 10), dp(c, 2), dp(c, 10), dp(c, 2));
            r.addView(b);
        }
        TextView arrow = text(c, "  ›", 22, INK_MUTED);
        r.addView(arrow);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(c, 8);
        r.setLayoutParams(lp);
        return r;
    }

    public static View footer(Context c) {
        TextView f = text(c, "Yousif Shakir · donialink.com", 13, INK_MUTED);
        f.setGravity(Gravity.CENTER);
        f.setPadding(0, dp(c, 24), 0, 0);
        return f;
    }

    public static LinearLayout.LayoutParams fullWidth(Context c, int topMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(c, topMarginDp);
        return lp;
    }

    /** Small see-through button that opens the menu. Drag it out of the way; its spot is remembered. */
    @SuppressLint("ClickableViewAccessibility")
    public static View gearButton(final Activity a, final Runnable onTap) {
        final float dp = a.getResources().getDisplayMetrics().density;
        final TextView b = new TextView(a);
        b.setText("⚙");
        b.setTextSize(20);
        b.setTextColor(Color.WHITE);
        b.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(NAVY);
        b.setBackground(bg);
        b.setAlpha(0.45f);
        int size = (int) (40 * dp);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.START);
        final SharedPreferences pos = a.getSharedPreferences("gear", Context.MODE_PRIVATE);
        lp.leftMargin = 0;
        lp.topMargin = 0;
        b.setLayoutParams(lp);
        b.post(new Runnable() {
            @Override public void run() {
                View parent = (View) b.getParent();
                float x = pos.getFloat("x", 8 * dp);
                float y = pos.getFloat("y", parent.getHeight() - 56 * dp);
                b.setX(clamp(x, 0, parent.getWidth() - b.getWidth()));
                b.setY(clamp(y, 0, parent.getHeight() - b.getHeight()));
            }
        });
        b.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY, startX, startY;
            boolean moved;

            @Override public boolean onTouch(View v, MotionEvent e) {
                View parent = (View) v.getParent();
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX(); downY = e.getRawY();
                        startX = v.getX(); startY = v.getY();
                        moved = false;
                        v.setAlpha(0.9f);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                        if (Math.abs(dx) > 10 * dp || Math.abs(dy) > 10 * dp) moved = true;
                        if (moved) {
                            v.setX(clamp(startX + dx, 0, parent.getWidth() - v.getWidth()));
                            v.setY(clamp(startY + dy, 0, parent.getHeight() - v.getHeight()));
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        v.setAlpha(0.45f);
                        if (moved) pos.edit().putFloat("x", v.getX()).putFloat("y", v.getY()).apply();
                        else onTap.run();
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        v.setAlpha(0.45f);
                        return true;
                }
                return false;
            }
        });
        return b;
    }

    static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    /** The offline APK (DoniaLinkPOS-offline-*.apk): shows "Offline & sync" and the offline module hints. */
    public static final boolean OFFLINE_EDITION = "offline".equals(BuildConfig.APP_EDITION);

    private static android.app.AlertDialog unreachable;

    /**
     * The POS page couldn't load: no connection and no saved copy yet (the offline module saves
     * one at the first start with internet). Shown once, however many loads fail.
     */
    public static void serverUnreachable(Activity a, String detail, final Runnable retry) {
        if (a.isFinishing() || (unreachable != null && unreachable.isShowing())) return;
        unreachable = new android.app.AlertDialog.Builder(a)
                .setTitle("Can't reach the Odoo server")
                .setMessage("Check the internet connection and try again.\n\n"
                        + (OFFLINE_EDITION ? "To open the POS without internet, install the DoniaLink POS Offline module on Odoo "
                        + "and open the POS once while online.\n\n" : "")
                        + "(" + detail + ")")
                .setCancelable(false)
                .setPositiveButton("Try again", (d, w) -> retry.run())
                .setNegativeButton("Close", null)
                .show();
    }

    public static void offlineModuleMissing(Activity a) {
        new android.app.AlertDialog.Builder(a)
                .setTitle("Offline & sync")
                .setMessage("Not available on this Odoo server yet. Install the DoniaLink POS Offline module "
                        + "(donialink_pos_offline) on Odoo, then reload the POS.")
                .setPositiveButton("OK", null)
                .show();
    }

}

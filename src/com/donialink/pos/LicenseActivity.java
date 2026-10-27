package com.donialink.pos;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.DateFormat;
import java.util.Date;

/**
 * License screen: shows licensed / trial state, lets the customer request access with name and
 * phone (granted on the DoniaLink platform), or type a license code. One code, one device.
 */
public class LicenseActivity extends Activity {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private License lic;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        lic = new License(this);
        build();
    }

    private void build() {
        LinearLayout card = Ui.page(this);
        TextView title = Ui.title(this, "License");
        card.addView(title);
        // Hidden: long-press the title to point the app at another license server (for testing).
        title.setOnLongClickListener(v -> { askServer(); return true; });

        DateFormat df = DateFormat.getDateInstance(DateFormat.MEDIUM);
        if (lic.licensed()) {
            card.addView(Ui.heading(this, "Licensed"));
            if (!lic.customer().isEmpty()) card.addView(Ui.text(this, lic.customer(), 16, Ui.INK));
            card.addView(Ui.help(this, "Code: " + lic.key()));
            card.addView(Ui.help(this, lic.expiresAt() == 0 ? "No end date" : "Valid until " + df.format(new Date(lic.expiresAt()))));
            card.addView(Ui.help(this, "Receipts print without the DoniaLink footer."));
            addCheckButton(card);
        } else {
            if (lic.inTrial()) {
                long days = Math.max(1, (lic.trialEnds() - System.currentTimeMillis() + License.DAY - 1) / License.DAY);
                card.addView(Ui.heading(this, "Free trial: " + days + (days == 1 ? " day" : " days") + " left"));
                card.addView(Ui.help(this, "During the trial receipts print with \"" + License.FOOTER + "\" at the bottom. "
                        + "After " + df.format(new Date(lic.trialEnds())) + " receipts stop printing until the app is licensed."));
            } else {
                card.addView(Ui.heading(this, "Trial ended"));
                card.addView(Ui.help(this, "Receipts don't print until the app is licensed. The POS itself keeps working."));
            }

            if ("pending".equals(lic.requestStatus())) addPending(card);
            else addRequestForm(card);
            addCodeForm(card);
        }

        card.addView(Ui.help(this, "Device ID: " + lic.deviceId()), Ui.fullWidth(this, 20));
        card.addView(Ui.footer(this));
    }

    // ---------- request access ----------

    private void addPending(LinearLayout card) {
        card.addView(Ui.heading(this, "Access requested"));
        card.addView(Ui.help(this, "Your request was sent to DoniaLink. When it's approved the app turns on by itself "
                + "the next time it starts, and you'll receive your license code by phone."));
        if (!lic.requestMessage().isEmpty()) card.addView(Ui.text(this, lic.requestMessage(), 15, Ui.INK));
        addCheckButton(card);
    }

    private void addRequestForm(LinearLayout card) {
        card.addView(Ui.heading(this, "Request access"));
        if ("rejected".equals(lic.requestStatus())) {
            card.addView(Ui.text(this, lic.requestMessage().isEmpty() ? "Your last request was not approved." : lic.requestMessage(), 15, Ui.DANGER));
        }
        card.addView(Ui.help(this, "No code yet? Send your details and DoniaLink will activate this device."));
        card.addView(Ui.label(this, "Name"));
        final EditText name = Ui.input(this, "Your name", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        card.addView(name);
        card.addView(Ui.label(this, "Phone number"));
        final EditText phone = Ui.input(this, "07XX XXX XXXX", InputType.TYPE_CLASS_PHONE);
        card.addView(phone);
        card.addView(Ui.label(this, "Shop name (optional)"));
        final EditText shop = Ui.input(this, "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        card.addView(shop);
        final TextView err = Ui.error(this);
        card.addView(err);
        final Button send = Ui.primary(this, "Send request", null);
        card.addView(send, Ui.fullWidth(this, 16));
        send.setOnClickListener(v -> {
            String n = name.getText().toString(), p = phone.getText().toString();
            if (n.trim().isEmpty() || p.replaceAll("[^0-9]", "").length() < 7) {
                show(err, "Enter your name and phone number");
                return;
            }
            run(send, "Sending…", err, () -> {
                License.Result r = lic.requestAccess(n, p, shop.getText().toString(), "");
                if ("pending".equals(r.status) || r.ok()) return null;
                return r.message.isEmpty() ? "The request could not be sent." : r.message;
            });
        });
    }

    // ---------- code ----------

    private void addCodeForm(LinearLayout card) {
        card.addView(Ui.heading(this, "Have a code?"));
        final EditText code = Ui.input(this, "DLP-XXXX-XXXX-XXXX",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        card.addView(code);
        card.addView(Ui.help(this, "A code works on one device at a time. Entering it here moves it from any other "
                + "device, which stops printing the next time it starts."));
        final TextView err = Ui.error(this);
        card.addView(err);
        final Button go = Ui.secondary(this, "Activate", null);
        card.addView(go, Ui.fullWidth(this, 12));
        go.setOnClickListener(v -> {
            if (code.getText().toString().trim().isEmpty()) { show(err, "Enter the license code"); return; }
            run(go, "Checking…", err, () -> {
                License.Result r = lic.activate(code.getText().toString());
                return r.ok() ? null : explain(r);
            });
        });
    }

    private void addCheckButton(LinearLayout card) {
        final TextView err = Ui.error(this);
        card.addView(err);
        final Button check = Ui.secondary(this, "Check now", null);
        card.addView(check, Ui.fullWidth(this, 12));
        check.setOnClickListener(v -> run(check, "Checking…", err, () -> { lic.check(); return null; }));
    }

    // ---------- helpers ----------

    interface Call { String run() throws Exception; } // returns an error to show, or null

    /** Runs a server call off the UI thread, then redraws the screen with the new state. */
    private void run(Button b, String busy, TextView err, Call call) {
        final CharSequence label = b.getText();
        b.setEnabled(false);
        b.setText(busy);
        err.setVisibility(View.GONE);
        new Thread(() -> {
            String error;
            try {
                error = call.run();
            } catch (Exception e) {
                error = "Can't reach DoniaLink. Check the internet connection and try again.\n(" + e.getMessage() + ")";
            }
            final String fe = error;
            ui.post(() -> {
                if (isFinishing()) return;
                if (fe == null) {
                    if (lic.licensed()) {
                        new AlertDialog.Builder(this).setTitle("License active")
                                .setMessage("Thank you. Receipts now print without the footer.")
                                .setPositiveButton("OK", null).show();
                    }
                    build();
                } else {
                    b.setEnabled(true);
                    b.setText(label);
                    show(err, fe);
                }
            });
        }).start();
    }

    static String explain(License.Result r) {
        if (!r.message.isEmpty()) return r.message;
        switch (r.status) {
            case "already_used":
            case "moved": return "This code is used on another device.";
            case "expired": return "This code has expired.";
            case "revoked": return "This code has been cancelled.";
            default: return "This code is not valid.";
        }
    }

    private void show(TextView err, String msg) {
        err.setText(msg);
        err.setVisibility(View.VISIBLE);
    }

    private void askServer() {
        final EditText url = Ui.urlInput(this, License.DEFAULT_SERVER);
        url.setText(lic.server());
        new AlertDialog.Builder(this).setTitle("License server").setView(url)
                .setPositiveButton("Save", (d, w) -> lic.setServer(url.getText().toString()))
                .setNeutralButton("Default", (d, w) -> lic.setServer(""))
                .setNegativeButton("Cancel", null)
                .show();
    }
}

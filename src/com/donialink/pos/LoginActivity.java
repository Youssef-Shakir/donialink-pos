package com.donialink.pos;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * Odoo server -> database -> login -> choose POS. Saves the choice and returns RESULT_OK.
 * Start with EXTRA_STEP = STEP_POS to only pick another POS, STEP_LOGIN to log in again.
 */
public class LoginActivity extends Activity {
    public static final String EXTRA_STEP = "step";
    public static final String STEP_SERVER = "server", STEP_LOGIN = "login", STEP_POS = "pos";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Prefs prefs;
    private String server, db, step;
    private List<String> dbs; // null when the server hides its database list

    interface Work<T> { T run() throws Exception; }
    interface Done<T> { void ok(T result); }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = new Prefs(this);
        server = prefs.server();
        db = prefs.db();
        String start = getIntent().getStringExtra(EXTRA_STEP);
        if (STEP_POS.equals(start) && !server.isEmpty()) stepPos();
        else if (STEP_LOGIN.equals(start) && !server.isEmpty()) stepLogin();
        else stepServer();
    }

    @Override
    public void onBackPressed() {
        if (STEP_LOGIN.equals(step)) { if (dbs != null && dbs.size() > 1) stepDatabase(); else stepServer(); }
        else if ("db".equals(step)) stepServer();
        else super.onBackPressed();
    }

    // ---------- 1. Server ----------

    private void stepServer() {
        step = STEP_SERVER;
        LinearLayout card = Ui.page(this);
        card.addView(Ui.title(this, "Connect to Odoo"));
        card.addView(Ui.help(this, "Enter the address of your Odoo server."));
        card.addView(Ui.label(this, "Odoo address"));
        final EditText url = Ui.urlInput(this, "shop.example.com");
        url.setText(server);
        card.addView(url);
        card.addView(Ui.help(this, "For a local server include the port, e.g. 192.168.1.10:8069"));
        final TextView err = Ui.error(this);
        card.addView(err);
        final Button next = Ui.primary(this, "Next", null);
        card.addView(next, Ui.fullWidth(this, 20));
        card.addView(Ui.footer(this));

        View.OnClickListener go = new View.OnClickListener() {
            @Override public void onClick(View v) {
                final String typed = url.getText().toString();
                final String base = OdooApi.normalize(typed.contains("://") || !looksLocal(typed) ? typed : "http://" + typed);
                if (base.isEmpty()) { showError(err, "Enter your Odoo address"); return; }
                busy(next, err, new Work<List<String>>() {
                    @Override public List<String> run() throws Exception { return new OdooApi(base).databases(); }
                }, new Done<List<String>>() {
                    @Override public void ok(List<String> list) {
                        server = base;
                        dbs = list;
                        if (list == null) stepLogin();            // list hidden -> type the name
                        else if (list.isEmpty()) showError(err, "This server has no databases");
                        else if (list.size() == 1) { db = list.get(0); stepLogin(); }
                        else stepDatabase();
                    }
                });
            }
        };
        next.setOnClickListener(go);
        onEnter(url, next);
    }

    /** Local addresses (IP or name:port) are usually plain http. */
    static boolean looksLocal(String s) {
        String h = s.trim();
        return h.matches("^\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?(/.*)?$") || h.matches("^[^/.]+(:\\d+)?(/.*)?$") || h.startsWith("localhost");
    }

    // ---------- 2. Database ----------

    private void stepDatabase() {
        step = "db";
        LinearLayout card = Ui.page(this);
        card.addView(Ui.title(this, "Choose database"));
        card.addView(Ui.help(this, server));
        for (final String name : dbs) {
            card.addView(Ui.row(this, name, name.equals(db) ? "Last used" : null, false, new View.OnClickListener() {
                @Override public void onClick(View v) { db = name; stepLogin(); }
            }));
        }
        card.addView(Ui.ghost(this, "Change server", new View.OnClickListener() {
            @Override public void onClick(View v) { stepServer(); }
        }), Ui.fullWidth(this, 16));
    }

    // ---------- 3. Login ----------

    private void stepLogin() {
        step = STEP_LOGIN;
        LinearLayout card = Ui.page(this);
        card.addView(Ui.title(this, "Log in"));
        card.addView(Ui.help(this, server + (db.isEmpty() ? "" : "  ·  " + db)));

        final EditText dbInput = Ui.input(this, "Database name", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        if (dbs == null && !STEP_POS.equals(getIntent().getStringExtra(EXTRA_STEP))) {
            // Server hides its database list: ask for the name (Odoo.com: usually the first part of the address).
            card.addView(Ui.label(this, "Database"));
            String guess = db;
            if (guess.isEmpty()) {
                String host = Uri.parse(server).getHost();
                if (host != null && !host.matches("[\\d.]+")) guess = host.split("\\.")[0];
            }
            dbInput.setText(guess);
            card.addView(dbInput);
        }

        card.addView(Ui.label(this, "Email"));
        final EditText login = Ui.input(this, "you@example.com",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        login.setText(prefs.login());
        card.addView(login);
        card.addView(Ui.label(this, "Password"));
        final EditText pass = Ui.input(this, "Password", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        pass.setTypeface(Ui.sans(this));
        card.addView(pass);
        final TextView err = Ui.error(this);
        card.addView(err);
        final Button go = Ui.primary(this, "Log in", null);
        card.addView(go, Ui.fullWidth(this, 20));
        card.addView(Ui.ghost(this, "Change server", new View.OnClickListener() {
            @Override public void onClick(View v) { stepServer(); }
        }), Ui.fullWidth(this, 8));
        card.addView(Ui.footer(this));
        (login.getText().length() > 0 ? pass : login).requestFocus();

        go.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (dbInput.getParent() != null) db = dbInput.getText().toString().trim();
                final String user = login.getText().toString().trim();
                final String pw = pass.getText().toString();
                if (db.isEmpty()) { showError(err, "Enter the database name"); return; }
                if (user.isEmpty() || pw.isEmpty()) { showError(err, "Enter your email and password"); return; }
                busy(go, err, new Work<Boolean>() {
                    @Override public Boolean run() throws Exception {
                        new OdooApi(server).login(db, user, pw);
                        return true;
                    }
                }, new Done<Boolean>() {
                    @Override public void ok(Boolean r) {
                        boolean sameDb = server.equals(prefs.server()) && db.equals(prefs.db());
                        prefs.edit().putString("server", server).putString("db", db).putString("login", user).apply();
                        if (!sameDb) prefs.edit().putInt("configId", 0).putString("posUrl", "").apply();
                        stepPos();
                    }
                });
            }
        });
        onEnter(pass, go);
    }

    // ---------- 4. Choose POS ----------

    private void stepPos() {
        step = STEP_POS;
        final LinearLayout card = Ui.page(this);
        card.addView(Ui.title(this, "Choose point of sale"));
        card.addView(Ui.help(this, server + "  ·  " + prefs.db()));
        final LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        card.addView(list, Ui.fullWidth(this, 8));
        final TextView err = Ui.error(this);
        card.addView(err);
        final TextView loading = Ui.help(this, "Loading…");
        list.addView(loading);
        card.addView(Ui.ghost(this, "Log out", new View.OnClickListener() {
            @Override public void onClick(View v) { logout(); }
        }), Ui.fullWidth(this, 16));
        card.addView(Ui.footer(this));

        final OdooApi api = new OdooApi(server);
        run(new Work<List<OdooApi.PosConfig>>() {
            @Override public List<OdooApi.PosConfig> run() throws Exception {
                if (!api.loggedIn()) return null;
                return api.posConfigs();
            }
        }, new Done<List<OdooApi.PosConfig>>() {
            @Override public void ok(List<OdooApi.PosConfig> configs) {
                list.removeAllViews();
                if (configs == null) { stepLogin(); return; } // session expired
                if (configs.isEmpty()) { showError(err, "No point of sale found for this user."); return; }
                for (final OdooApi.PosConfig pc : configs) {
                    boolean open = "opened".equals(pc.state);
                    String badge = open ? "Open" : "opening_control".equals(pc.state) ? "Opening"
                            : "closing_control".equals(pc.state) ? "Closing" : "Closed";
                    if (pc.id == prefs.configId()) badge = badge + " · last used";
                    list.addView(Ui.row(LoginActivity.this, pc.name, badge, open, new View.OnClickListener() {
                        @Override public void onClick(View v) { openPos(pc, err); }
                    }));
                }
            }
        }, err);
    }

    private void openPos(final OdooApi.PosConfig pc, final TextView err) {
        err.setVisibility(View.GONE);
        run(new Work<String>() {
            @Override public String run() throws Exception { return new OdooApi(server).openPos(pc.id); }
        }, new Done<String>() {
            @Override public void ok(String url) {
                prefs.edit().putInt("configId", pc.id).putString("configName", pc.name).putString("posUrl", url).apply();
                setResult(RESULT_OK);
                finish();
            }
        }, err);
    }

    private void logout() {
        final String s = server;
        new Thread(new Runnable() {
            @Override public void run() { new OdooApi(s).logout(); }
        }).start();
        android.webkit.CookieManager.getInstance().removeAllCookies(null);
        prefs.edit().putInt("configId", 0).putString("posUrl", "").apply();
        stepLogin();
    }

    // ---------- helpers ----------

    private <T> void busy(final Button b, final TextView err, Work<T> work, final Done<T> done) {
        final CharSequence label = b.getText();
        b.setEnabled(false);
        b.setText("Please wait…");
        err.setVisibility(View.GONE);
        run(work, new Done<T>() {
            @Override public void ok(T r) {
                b.setEnabled(true);
                b.setText(label);
                done.ok(r);
            }
        }, err, b, label);
    }

    private <T> void run(Work<T> work, Done<T> done, TextView err) {
        run(work, done, err, null, null);
    }

    private <T> void run(final Work<T> work, final Done<T> done, final TextView err, final Button b, final CharSequence label) {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final T r = work.run();
                    ui.post(new Runnable() { @Override public void run() { if (!isFinishing()) done.ok(r); } });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (b != null) { b.setEnabled(true); b.setText(label); }
                            showError(err, friendly(e));
                        }
                    });
                }
            }
        }).start();
    }

    static String friendly(Exception e) {
        String m = e.getMessage();
        if (e instanceof java.net.UnknownHostException) return "Server not found. Check the address and the internet connection.";
        if (e instanceof java.net.ConnectException || e instanceof java.net.SocketTimeoutException)
            return "Can't connect to the server. Check the address and the network.";
        if (e instanceof javax.net.ssl.SSLException) return "Secure connection failed. If this is a local server, start the address with http://";
        return m == null || m.isEmpty() ? e.toString() : m;
    }

    private void showError(TextView err, String msg) {
        err.setText(msg);
        err.setVisibility(View.VISIBLE);
    }

    private void onEnter(EditText field, final Button b) {
        field.setImeOptions(EditorInfo.IME_ACTION_GO);
        field.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int action, KeyEvent e) {
                b.performClick();
                return true;
            }
        });
    }
}

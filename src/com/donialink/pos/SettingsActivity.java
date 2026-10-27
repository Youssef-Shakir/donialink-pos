package com.donialink.pos;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.hardware.usb.UsbDevice;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/** Printer settings. */
public class SettingsActivity extends Activity {
    private Prefs prefs;
    private EditText ip, port, customDots;
    private RadioButton usb, net, w576, w512, w384, wCustom, dark0, dark1, dark2, raster, bitImage, graphics, bandAuto, band0, band1000, band256, speed0, speed1, speed2, engAuto, engGecko, engWebView;
    private RadioButton[] feeds;
    private LinearLayout feedBox, advanced;
    private CheckBox cut, drawer, direct, dither;
    private TextView usbLabel;
    private LinearLayout usbBox, netBox;
    private int pickedVendor, pickedProduct;
    private String pickedName;
    private boolean engineAtStart;
    private TextView licenseLabel;

    @Override
    protected void onResume() {
        super.onResume();
        License lic = new License(this);
        if (lic.licensed()) licenseLabel.setText("Licensed" + (lic.customer().isEmpty() ? "" : " to " + lic.customer()));
        else if (lic.inTrial()) {
            long days = Math.max(1, (lic.trialEnds() - System.currentTimeMillis() + License.DAY - 1) / License.DAY);
            licenseLabel.setText("Free trial: " + days + (days == 1 ? " day" : " days") + " left (receipts show the DoniaLink footer)");
        } else licenseLabel.setText("Trial ended: receipts don't print until a license is entered");
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = new Prefs(this);
        pickedVendor = prefs.usbVendor();
        pickedProduct = prefs.usbProduct();
        pickedName = prefs.usbName();
        engineAtStart = prefs.useGecko(this);
        buildUi();
    }

    private void buildUi() {
        LinearLayout card = Ui.page(this);
        card.addView(Ui.title(this, "Printer settings"));
        if (!prefs.configName().isEmpty()) card.addView(Ui.help(this, prefs.configName() + "  ·  " + prefs.server()));

        card.addView(Ui.heading(this, "License"));
        licenseLabel = Ui.text(this, "", 15, Ui.INK);
        card.addView(licenseLabel);
        card.addView(Ui.secondary(this, "License…", new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new android.content.Intent(SettingsActivity.this, LicenseActivity.class)); }
        }), Ui.fullWidth(this, 6));

        card.addView(Ui.heading(this, "Connection"));
        RadioGroup type = new RadioGroup(this);
        type.setOrientation(RadioGroup.HORIZONTAL);
        usb = Ui.radio(this, "USB cable");
        net = Ui.radio(this, "Network / Wi-Fi");
        type.addView(usb);
        type.addView(net);
        card.addView(type);

        usbBox = new LinearLayout(this);
        usbBox.setOrientation(LinearLayout.VERTICAL);
        usbLabel = Ui.text(this, "", 15, Ui.INK);
        usbLabel.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
        usbBox.addView(usbLabel);
        usbBox.addView(Ui.secondary(this, "Choose USB printer", new View.OnClickListener() {
            @Override public void onClick(View v) { chooseUsb(); }
        }), Ui.fullWidth(this, 4));
        card.addView(usbBox);

        netBox = new LinearLayout(this);
        netBox.setOrientation(LinearLayout.VERTICAL);
        netBox.addView(Ui.label(this, "Printer IP"));
        ip = Ui.input(this, "192.168.1.100", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        ip.setText(prefs.ip());
        netBox.addView(ip);
        netBox.addView(Ui.label(this, "Port"));
        port = Ui.input(this, "9100", InputType.TYPE_CLASS_NUMBER);
        port.setText(String.valueOf(prefs.port()));
        netBox.addView(port);
        card.addView(netBox);

        type.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(RadioGroup g, int id) { showType(); }
        });
        (Prefs.TYPE_NET.equals(prefs.type()) ? net : usb).setChecked(true);
        showType();
        showUsbLabel();

        card.addView(Ui.heading(this, "Paper width"));
        RadioGroup paper = new RadioGroup(this);
        w576 = Ui.radio(this, "80 mm — 576 dots (most printers)");
        w512 = Ui.radio(this, "80 mm — 512 dots (use if the right side is cut off)");
        w384 = Ui.radio(this, "58 mm — 384 dots");
        paper.addView(w576);
        paper.addView(w512);
        paper.addView(w384);
        wCustom = Ui.radio(this, "Other width (dots):");
        paper.addView(wCustom);
        int dots = prefs.paperDots();
        (dots == 576 ? w576 : dots == 512 ? w512 : dots == 384 ? w384 : wCustom).setChecked(true);
        card.addView(paper);
        customDots = Ui.input(this, "e.g. 432", InputType.TYPE_CLASS_NUMBER);
        customDots.setText(String.valueOf(dots));
        card.addView(customDots);
        card.addView(Ui.help(this, "Test print draws lines on both paper edges: lower the width until both show."));

        card.addView(Ui.heading(this, "Print quality"));
        RadioGroup dark = new RadioGroup(this);
        dark.setOrientation(RadioGroup.HORIZONTAL);
        dark0 = Ui.radio(this, "Normal");
        dark1 = Ui.radio(this, "Dark");
        dark2 = Ui.radio(this, "Extra dark");
        dark.addView(dark0);
        dark.addView(dark1);
        dark.addView(dark2);
        EscPos.Look look = prefs.look();
        (look.darkness <= 0 ? dark0 : look.darkness == 1 ? dark1 : dark2).setChecked(true);
        card.addView(dark);
        dither = Ui.check(this, "Photo mode (dotted greys, for pictures and logos)", look.dither);
        card.addView(dither);
        card.addView(Ui.label(this, "Send speed"));
        RadioGroup speed = new RadioGroup(this);
        speed.setOrientation(RadioGroup.HORIZONTAL);
        speed0 = Ui.radio(this, "Fast");
        speed1 = Ui.radio(this, "Normal");
        speed2 = Ui.radio(this, "Slow");
        speed.addView(speed0);
        speed.addView(speed1);
        speed.addView(speed2);
        (prefs.speed() == 0 ? speed0 : prefs.speed() == 2 ? speed2 : speed1).setChecked(true);
        card.addView(speed);
        card.addView(Ui.help(this, "Parts of the receipt missing? Choose Slow."));

        final CheckBox showAdvanced = Ui.check(this, "Show advanced printer options", false);
        card.addView(showAdvanced);
        advanced = new LinearLayout(this);
        advanced.setOrientation(LinearLayout.VERTICAL);
        advanced.setVisibility(View.GONE);
        card.addView(advanced);
        showAdvanced.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                advanced.setVisibility(on ? View.VISIBLE : View.GONE);
            }
        });
        advanced.addView(Ui.label(this, "Image command"));
        RadioGroup cmd = new RadioGroup(this);
        raster = Ui.radio(this, "Raster — GS v 0 (default, same as RawBT ESC_general)");
        bitImage = Ui.radio(this, "Bit image — ESC * (try if raster prints garbage)");
        graphics = Ui.radio(this, "Graphics — GS 8 L (newer Epson-style printers)");
        cmd.addView(raster);
        cmd.addView(graphics);
        cmd.addView(bitImage);
        (EscPos.MODE_BITIMAGE.equals(look.mode) ? bitImage : EscPos.MODE_GRAPHICS.equals(look.mode) ? graphics : raster).setChecked(true);
        advanced.addView(cmd);

        advanced.addView(Ui.label(this, "Raster lines per command"));
        RadioGroup bands = new RadioGroup(this);
        bandAuto = Ui.radio(this, "Auto — 24-line strips, like RawBT (default)");
        band256 = Ui.radio(this, "256 lines");
        band1000 = Ui.radio(this, "1000 lines");
        band0 = Ui.radio(this, "Whole receipt in one command");
        bands.addView(bandAuto);
        bands.addView(band256);
        bands.addView(band1000);
        bands.addView(band0);
        (look.band == 1000 ? band1000 : look.band == 0 ? band0 : look.band == 256 ? band256 : bandAuto).setChecked(true);
        advanced.addView(bands);

        feedBox = new LinearLayout(this);
        feedBox.setOrientation(LinearLayout.VERTICAL);
        feedBox.addView(Ui.label(this, "Bit image paper feed"));
        feedBox.addView(Ui.help(this, "White lines through the print? Print the calibration page and pick the sample whose black bar is solid."));
        RadioGroup feedGroup = new RadioGroup(this);
        feeds = new RadioButton[EscPos.FEEDS.length];
        for (int i = 0; i < feeds.length; i++) {
            feeds[i] = Ui.radio(this, EscPos.FEEDS[i]);
            feedGroup.addView(feeds[i]);
        }
        feeds[Math.max(0, Math.min(feeds.length - 1, look.feed))].setChecked(true);
        feedBox.addView(feedGroup);
        feedBox.addView(Ui.secondary(this, "Print calibration page", new View.OnClickListener() {
            @Override public void onClick(View v) { calibrate(); }
        }), Ui.fullWidth(this, 6));
        advanced.addView(feedBox);
        cmd.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(RadioGroup g, int id) { showFeed(); }
        });
        showFeed();

        card.addView(Ui.heading(this, "Browser engine"));
        RadioGroup eng = new RadioGroup(this);
        boolean autoGecko = Prefs.webViewMajor(this) < 110;
        engAuto = Ui.radio(this, "Automatic (now: " + (autoGecko ? "built-in" : "system WebView") + ")");
        engGecko = Ui.radio(this, "Built-in engine (Firefox) — for old devices");
        engWebView = Ui.radio(this, "System WebView " + webViewVersion(this));
        eng.addView(engAuto);
        eng.addView(engGecko);
        eng.addView(engWebView);
        String e = prefs.engine();
        (Prefs.ENGINE_GECKO.equals(e) ? engGecko : Prefs.ENGINE_WEBVIEW.equals(e) ? engWebView : engAuto).setChecked(true);
        card.addView(eng);

        card.addView(Ui.heading(this, "Options"));
        direct = Ui.check(this, "Print receipts directly (no print dialog)", prefs.autoPrint());
        cut = Ui.check(this, "Cut paper after each receipt", prefs.cut());
        drawer = Ui.check(this, "Open cash drawer after each receipt", prefs.drawer());
        card.addView(direct);
        card.addView(cut);
        card.addView(drawer);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams left = new LinearLayout.LayoutParams(0, -2, 1);
        left.rightMargin = Ui.dp(this, 12);
        buttons.addView(Ui.secondary(this, "Test print", new View.OnClickListener() {
            @Override public void onClick(View v) { testPrint(); }
        }), left);
        buttons.addView(Ui.primary(this, "Save", new View.OnClickListener() {
            @Override public void onClick(View v) { save(); if (!restartIfEngineChanged()) finish(); }
        }), new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(buttons, Ui.fullWidth(this, 24));
        card.addView(Ui.help(this, "Android " + android.os.Build.VERSION.RELEASE + "  ·  WebView " + webViewVersion(this)
                + "  ·  App " + appVersion()), Ui.fullWidth(this, 16));
        card.addView(Ui.footer(this));
    }

    private void showType() {
        boolean isUsb = usb.isChecked();
        usbBox.setVisibility(isUsb ? View.VISIBLE : View.GONE);
        netBox.setVisibility(isUsb ? View.GONE : View.VISIBLE);
    }

    private void showFeed() {
        feedBox.setVisibility(bitImage.isChecked() ? View.VISIBLE : View.GONE);
    }

    private void showUsbLabel() {
        usbLabel.setText(pickedVendor < 0 ? "Printer: first USB printer found" : "Printer: " + pickedName);
    }

    private void chooseUsb() {
        final List<UsbDevice> list = Printer.usbPrinters(this);
        if (list.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("No USB printer found")
                    .setMessage("Connect the printer with an OTG cable, switch it on, then try again.")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        String[] names = new String[list.size()];
        for (int i = 0; i < names.length; i++) names[i] = Printer.describe(list.get(i));
        new AlertDialog.Builder(this)
                .setTitle("Choose USB printer")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        UsbDevice dev = list.get(which);
                        pickedVendor = dev.getVendorId();
                        pickedProduct = dev.getProductId();
                        pickedName = Printer.describe(dev);
                        showUsbLabel();
                    }
                })
                .show();
    }

    /** A different engine needs a fresh start of the POS screen. */
    private boolean restartIfEngineChanged() {
        if (prefs.useGecko(this) == engineAtStart) return false;
        startActivity(new android.content.Intent(this, MainActivity.class)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK));
        return true;
    }

    private void save() {
        int p;
        try {
            p = Integer.parseInt(port.getText().toString().trim());
        } catch (NumberFormatException e) {
            p = 9100;
        }
        prefs.edit()
                .putString("type", net.isChecked() ? Prefs.TYPE_NET : Prefs.TYPE_USB)
                .putInt("usbVendor", pickedVendor)
                .putInt("usbProduct", pickedProduct)
                .putString("usbName", pickedName)
                .putString("ip", ip.getText().toString().trim())
                .putInt("port", p)
                .putInt("paperDots", paperDots())
                .putBoolean("cut", cut.isChecked())
                .putBoolean("drawer", drawer.isChecked())
                .putBoolean("autoPrint", direct.isChecked())
                .putInt("darkness", dark0.isChecked() ? 0 : dark2.isChecked() ? 2 : 1)
                .putBoolean("dither", dither.isChecked())
                .putString("imageMode", bitImage.isChecked() ? EscPos.MODE_BITIMAGE : graphics.isChecked() ? EscPos.MODE_GRAPHICS : EscPos.MODE_RASTER)
                .putInt("feed", checkedFeed())
                .putInt("speed", speed0.isChecked() ? 0 : speed2.isChecked() ? 2 : 1)
                .putString("engine", engGecko.isChecked() ? Prefs.ENGINE_GECKO : engWebView.isChecked() ? Prefs.ENGINE_WEBVIEW : Prefs.ENGINE_AUTO)
                .putInt("band", band1000.isChecked() ? 1000 : band0.isChecked() ? 0 : band256.isChecked() ? 256 : -1)
                .apply();
    }

    private int paperDots() {
        if (w512.isChecked()) return 512;
        if (w384.isChecked()) return 384;
        if (wCustom.isChecked()) {
            try {
                int d = Integer.parseInt(customDots.getText().toString().trim());
                return Math.max(96, Math.min(832, d / 8 * 8)); // whole bytes
            } catch (NumberFormatException ignored) { }
        }
        return 576;
    }

    private int checkedFeed() {
        for (int i = 0; i < feeds.length; i++) if (feeds[i].isChecked()) return i;
        return 0;
    }

    private void calibrate() {
        save();
        Toast.makeText(this, "Printing calibration page…", Toast.LENGTH_SHORT).show();
        Printer.get(this).calibrate(new Printer.Callback() {
            @Override public void done(String error) {
                if (isFinishing()) return;
                new AlertDialog.Builder(SettingsActivity.this)
                        .setTitle(error == null ? "Calibration page sent" : "Calibration print failed")
                        .setMessage(error == null
                                ? "Choose the letter (A–D) whose black bar has no white lines, then Test print again."
                                : error)
                        .setPositiveButton("OK", null)
                        .show();
            }
        });
    }

    private void testPrint() {
        save();
        Toast.makeText(this, "Printing test page…", Toast.LENGTH_SHORT).show();
        Printer.get(this).testPrint(new Printer.Callback() {
            @Override public void done(String error) {
                if (isFinishing()) return;
                new AlertDialog.Builder(SettingsActivity.this)
                        .setTitle(error == null ? "Test page sent" : "Test print failed")
                        .setMessage(error == null
                                ? "Did it print? The black bar at the top should reach both paper edges. If the right side is cut off, choose 512 dots."
                                : error)
                        .setPositiveButton("OK", null)
                        .show();
            }
        });
    }

    /** The system WebView's version, e.g. "119.0.6045.163". */
    static String webViewVersion(android.content.Context c) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                android.content.pm.PackageInfo pi = android.webkit.WebView.getCurrentWebViewPackage();
                if (pi != null) return pi.versionName;
            }
            String ua = android.webkit.WebSettings.getDefaultUserAgent(c);
            int i = ua.indexOf("Chrome/");
            if (i >= 0) return ua.substring(i + 7).split(" ")[0];
        } catch (Exception ignored) { }
        return "unknown";
    }

    private String appVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    @Override
    public void onBackPressed() {
        save();
        super.onBackPressed();
    }
}

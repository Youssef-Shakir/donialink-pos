package com.donialink.pos;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Print queue: one job at a time, sent to a USB or network ESC/POS printer. */
public class Printer {
    static final String TAG = "DoniaLinkPOS";
    static final String ACTION_USB_PERMISSION = "com.donialink.pos.USB_PERMISSION";

    public interface Callback { void done(String error); } // error == null -> printed

    private static Printer instance;
    private final Context ctx;
    private final Prefs prefs;
    private final ExecutorService queue = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    public static synchronized Printer get(Context c) {
        if (instance == null) instance = new Printer(c.getApplicationContext());
        return instance;
    }

    private Printer(Context c) {
        ctx = c;
        prefs = new Prefs(c);
    }

    /** A POS receipt. Unlicensed: adds the DoniaLink footer, and refuses once the trial is over. */
    public void printImage(final Bitmap img, final Callback cb) {
        final License lic = new License(ctx);
        if (!lic.canPrint()) {
            ui.post(new Runnable() { @Override public void run() { cb.done(License.BLOCKED); } });
            return;
        }
        Callback counted = new Callback() {
            @Override public void done(String error) {
                if (error == null) lic.countReceipt(); // reported to the platform at the next start
                cb.done(error);
            }
        };
        submit(new Job() {
            @Override public byte[] bytes() {
                if (!lic.footer()) return EscPos.job(img, prefs.paperDots(), prefs.look(), prefs.cut(), prefs.drawer());
                Bitmap withFooter = addFooter(img);
                byte[] data = EscPos.job(withFooter, prefs.paperDots(), prefs.look(), prefs.cut(), prefs.drawer());
                withFooter.recycle();
                return data;
            }
        }, counted);
    }

    /** Copy of the receipt with a line and "Yousif Shakir · donialink.com" under it. */
    Bitmap addFooter(Bitmap img) {
        int w = img.getWidth();
        float text = w / 22f;
        int extra = Math.round(text * 3.2f);
        Bitmap b = Bitmap.createBitmap(w, img.getHeight() + extra, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.WHITE);
        c.drawBitmap(img, 0, 0, null);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.BLACK);
        float y = img.getHeight() + text * 0.8f;
        p.setStrokeWidth(Math.max(2, w / 300f));
        c.drawLine(w * 0.1f, y, w * 0.9f, y, p);
        p.setTypeface(Ui.sansBold(ctx));
        p.setTextSize(text);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText(License.FOOTER, w / 2f, y + text * 1.6f, p);
        return b;
    }

    public void testPrint(Callback cb) {
        submit(new Job() {
            @Override public byte[] bytes() {
                Bitmap b = testPage(prefs.paperDots());
                byte[] data = EscPos.job(b, prefs.paperDots(), prefs.look(), prefs.cut(), false);
                b.recycle();
                return data;
            }
        }, cb);
    }

    /** Prints the A-D bit-image samples so the user can see which feed method has no gaps. */
    public void calibrate(Callback cb) {
        submit(new Job() {
            @Override public byte[] bytes() {
                int w = prefs.paperDots();
                Bitmap[] samples = new Bitmap[EscPos.FEEDS.length];
                for (int i = 0; i < samples.length; i++) samples[i] = sample(w, EscPos.FEEDS[i]);
                byte[] data = EscPos.calibration(samples, w, prefs.look());
                for (Bitmap b : samples) b.recycle();
                return data;
            }
        }, cb);
    }

    /** 96 dots tall: a solid black bar (shows any gaps) and the method's name. */
    private Bitmap sample(int w, String label) {
        Bitmap b = Bitmap.createBitmap(w, 96, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.WHITE);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.BLACK);
        c.drawRect(0, 0, w / 4f, 96, p);
        p.setTypeface(Ui.sansBold(ctx));
        p.setTextSize(w >= 512 ? 30 : 22);
        c.drawText(label.substring(0, 1), w / 4f + 16, 40, p);
        p.setTypeface(Ui.sans(ctx));
        p.setTextSize(w >= 512 ? 22 : 16);
        c.drawText(label.substring(3), w / 4f + 16, 78, p);
        return b;
    }

    public void openDrawer(Callback cb) {
        submit(new Job() {
            @Override public byte[] bytes() { return EscPos.drawerOnly(); }
        }, cb);
    }

    interface Job { byte[] bytes(); }

    private void submit(final Job job, final Callback cb) {
        queue.execute(new Runnable() {
            @Override public void run() {
                String err = null;
                try {
                    byte[] data = job.bytes();
                    if (Prefs.TYPE_NET.equals(prefs.type())) sendNetwork(data);
                    else sendUsb(data);
                } catch (Throwable t) {
                    Log.e(TAG, "print failed", t);
                    err = t.getMessage() != null ? t.getMessage() : t.toString();
                }
                final String e = err;
                if (cb != null) ui.post(new Runnable() { @Override public void run() { cb.done(e); } });
            }
        });
    }

    // ---------- Network (raw TCP, port 9100) ----------

    private void sendNetwork(byte[] data) throws IOException {
        String ip = prefs.ip().trim();
        if (ip.isEmpty()) throw new IOException("No printer IP set in Printer settings");
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(ip, prefs.port()), 5000);
            s.setSoTimeout(10000);
            s.setTcpNoDelay(true);
            s.setSoLinger(true, 10);
            OutputStream out = s.getOutputStream();
            int[] pace = pace();
            if (pace[1] == 0) {
                out.write(data);
            } else {
                for (int off = 0; off < data.length; off += pace[0]) {
                    out.write(data, off, Math.min(pace[0], data.length - off));
                    out.flush();
                    sleep(pace[1]);
                }
            }
            out.flush();
            // Keep the connection open while the printer works through its buffer; closing
            // early can cut the end off the receipt (DantSu's library waits the same way).
            sleep(afterSend(data.length));
            s.shutdownOutput();
        } catch (IOException e) {
            throw new IOException("Can't reach printer at " + ip + ":" + prefs.port() + " (" + e.getMessage() + ")");
        } finally {
            try { s.close(); } catch (IOException ignored) { }
        }
    }

    /**
     * {chunk bytes, pause ms} for the Send speed setting. Cheap printers drop data that
     * arrives faster than they print, which shows up as missing strips in the receipt.
     */
    private int[] pace() {
        switch (prefs.speed()) {
            case 0: return new int[]{0, 0};        // fast: all at once
            case 2: return new int[]{512, 25};     // slow: ~20 KB/s
            default: return new int[]{1024, 12};   // normal: ~80 KB/s
        }
    }

    /** ms to wait after the last byte: 1 ms per 16 bytes like DantSu on Slow, half that on Normal. */
    private int afterSend(int bytes) {
        int s = prefs.speed();
        int ms = s == 2 ? bytes / 16 : s == 1 ? bytes / 32 : 300;
        return Math.max(300, Math.min(ms, 15000));
    }

    private static void sleep(int ms) {
        if (ms <= 0) return;
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }

    // ---------- USB ----------

    /** USB devices that look like printers (printer class, or any bulk OUT endpoint). */
    public static List<UsbDevice> usbPrinters(Context c) {
        UsbManager um = (UsbManager) c.getSystemService(Context.USB_SERVICE);
        List<UsbDevice> list = new ArrayList<>();
        if (um == null) return list;
        for (UsbDevice d : um.getDeviceList().values()) {
            if (findOut(d) != null) list.add(d);
        }
        return list;
    }

    public static String describe(UsbDevice d) {
        String name = null;
        if (Build.VERSION.SDK_INT >= 21) {
            try { name = d.getProductName(); } catch (SecurityException ignored) { }
            String maker = null;
            try { maker = d.getManufacturerName(); } catch (SecurityException ignored) { }
            if (maker != null && name != null && !name.startsWith(maker)) name = maker + " " + name;
        }
        if (name == null || name.trim().isEmpty()) name = "USB device";
        return name.trim() + String.format(Locale.US, " (%04X:%04X)", d.getVendorId(), d.getProductId());
    }

    /** Printer-class interface's bulk OUT endpoint if there is one, else any bulk OUT endpoint. */
    static Object[] findOut(UsbDevice d) {
        Object[] fallback = null;
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface intf = d.getInterface(i);
            for (int e = 0; e < intf.getEndpointCount(); e++) {
                UsbEndpoint ep = intf.getEndpoint(e);
                if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.getDirection() == UsbConstants.USB_DIR_OUT) {
                    if (intf.getInterfaceClass() == UsbConstants.USB_CLASS_PRINTER) return new Object[]{intf, ep};
                    if (fallback == null) fallback = new Object[]{intf, ep};
                }
            }
        }
        return fallback;
    }

    private UsbDevice pickUsb(UsbManager um) {
        List<UsbDevice> all = usbPrinters(ctx);
        int v = prefs.usbVendor(), p = prefs.usbProduct();
        for (UsbDevice d : all) if (d.getVendorId() == v && d.getProductId() == p) return d;
        for (UsbDevice d : all) {
            for (int i = 0; i < d.getInterfaceCount(); i++)
                if (d.getInterface(i).getInterfaceClass() == UsbConstants.USB_CLASS_PRINTER) return d;
        }
        return all.isEmpty() ? null : all.get(0);
    }

    /** Asks the user for USB permission and waits (on the queue thread) for the answer. */
    private boolean requestPermission(UsbManager um, UsbDevice d) throws InterruptedException {
        if (um.hasPermission(d)) return true;
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] granted = {false};
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                granted[0] = i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                latch.countDown();
            }
        };
        IntentFilter f = new IntentFilter(ACTION_USB_PERMISSION);
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED);
        else ctx.registerReceiver(r, f);
        try {
            Intent i = new Intent(ACTION_USB_PERMISSION).setPackage(ctx.getPackageName());
            int flags = Build.VERSION.SDK_INT >= 31 ? 0x02000000 /* FLAG_MUTABLE */ : 0;
            PendingIntent pi = PendingIntent.getBroadcast(ctx, 0, i, flags);
            um.requestPermission(d, pi);
            latch.await(60, TimeUnit.SECONDS);
        } finally {
            ctx.unregisterReceiver(r);
        }
        return granted[0] || um.hasPermission(d);
    }

    private void sendUsb(byte[] data) throws Exception {
        UsbManager um = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        if (um == null) throw new IOException("This device has no USB host support");
        UsbDevice d = pickUsb(um);
        if (d == null) throw new IOException("No USB printer connected");
        if (!requestPermission(um, d)) throw new IOException("USB permission was not given");

        Object[] io = findOut(d);
        UsbInterface intf = (UsbInterface) io[0];
        UsbEndpoint ep = (UsbEndpoint) io[1];
        UsbDeviceConnection conn = um.openDevice(d);
        if (conn == null) throw new IOException("Can't open the USB printer");
        try {
            if (!conn.claimInterface(intf, true)) throw new IOException("Can't claim the USB printer");
            int[] pace = pace();
            int off = 0, chunk = pace[1] == 0 ? 16384 : pace[0];
            while (off < data.length) {
                int len = Math.min(chunk, data.length - off);
                byte[] part = new byte[len];
                System.arraycopy(data, off, part, 0, len);
                int sent = conn.bulkTransfer(ep, part, len, 5000);
                if (sent <= 0) throw new IOException("USB printer stopped responding");
                off += sent;
                sleep(pace[1]);
            }
            sleep(afterSend(data.length));
            conn.releaseInterface(intf);
        } finally {
            conn.close();
        }
    }

    // ---------- Test page ----------

    Bitmap testPage(int w) {
        String[] lines = {
                "DoniaLink POS",
                "Test print",
                new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date()),
                "Paper width: " + w + " dots",
                "طباعة تجريبية",
                "1234567890",
                "Yousif Shakir · donialink.com",
        };
        int lineH = w >= 512 ? 48 : 36;
        int top = 40;
        int h = top + lineH * lines.length + 60;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.WHITE);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.BLACK);
        c.drawRect(0, 0, w, 16, p);           // full-width bar: must reach both paper edges
        c.drawRect(0, 0, 6, h, p);            // left and right edge lines
        c.drawRect(w - 6, 0, w, h, p);
        p.setTextAlign(Paint.Align.CENTER);
        int y = top + lineH;
        for (int i = 0; i < lines.length; i++) {
            p.setTypeface(i == 0 ? Ui.display(ctx) : Ui.sans(ctx));
            p.setTextSize(i == 0 ? lineH * 0.9f : lineH * 0.62f);
            c.drawText(lines[i], w / 2f, y, p);
            y += lineH;
        }
        c.drawRect(0, h - 16, w, h, p);
        return b;
    }
}

package com.donialink.pos;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.webkit.ValueCallback;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import java.util.ArrayDeque;

/**
 * Draws receipt HTML into a Bitmap with a hidden WebView that sits behind the POS WebView
 * (same process, so it shares the Odoo login cookies and cached CSS). Uses only the WebView's
 * own drawing, so it works on old WebView versions too. Call from the UI thread.
 * MainActivity must call WebView.enableSlowWholeDocumentDraw() before creating any WebView.
 */
public class ReceiptRenderer {
    public interface Done { void done(Bitmap img, String error); }

    static final int DESIGN_WIDTH = 512; // Odoo's .pos-receipt-print width in CSS px
    static final int SUPERSAMPLE = 2;    // draw at 2x paper width, then shrink: sharper text

    private static class Job {
        String base, htmlClass, css, receipt;
        int paperDots;
        Done done;
    }

    private final Context ctx;
    private final FrameLayout parent;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ArrayDeque<Job> jobs = new ArrayDeque<>();
    private final float density;
    private WebView view;
    private Job current;
    private int widthPx;

    public ReceiptRenderer(Context c, FrameLayout parent) {
        ctx = c;
        this.parent = parent;
        density = c.getResources().getDisplayMetrics().density;
    }

    public void render(String base, String htmlClass, String css, String receipt, int paperDots, Done done) {
        Job j = new Job();
        j.base = base; j.htmlClass = htmlClass; j.css = css; j.receipt = receipt;
        j.paperDots = paperDots; j.done = done;
        jobs.add(j);
        if (current == null) next();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void ensureView() {
        if (view != null) return;
        view = new WebView(ctx);
        view.setBackgroundColor(Color.WHITE);
        WebSettings s = view.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setUseWideViewPort(false);
        s.setLoadWithOverviewMode(false);
        s.setTextZoom(100);
        s.setSupportZoom(false);
        view.setVerticalScrollBarEnabled(false);
        view.setHorizontalScrollBarEnabled(false);
        view.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView v, String url) {
                if (current != null && !"about:blank".equals(url)) waitForImages(0);
            }
        });
        parent.addView(view, 0, new FrameLayout.LayoutParams(1, 1)); // behind the POS
    }

    private void next() {
        current = jobs.poll();
        if (current == null) {
            if (view != null) {
                view.loadUrl("about:blank");
                view.setLayoutParams(new FrameLayout.LayoutParams(1, 1));
            }
            return;
        }
        ensureView();
        widthPx = current.paperDots * SUPERSAMPLE;
        // The receipt is laid out at its natural size (Odoo's 512px design plus any padding),
        // then waitForImages() scales it with a transform to exactly widthPx device pixels.
        // A transform (not zoom) measures the same way on every WebView version.
        String html = "<!DOCTYPE html><html class=\"" + TextUtils.htmlEncode(current.htmlClass) + "\"><head>"
                + "<meta charset=\"utf-8\">" + current.css
                + "<style>html,body{background:#fff!important;margin:0!important;padding:0!important;"
                + "height:auto!important;min-height:0!important;width:auto!important;min-width:0!important;"
                + "overflow:visible!important;position:static!important}"
                + "#dl{display:inline-block;min-width:" + DESIGN_WIDTH + "px;background:#fff;"
                + "transform-origin:0 0;-webkit-transform-origin:0 0}"
                + "#dl>*{position:static!important;left:auto!important;top:auto!important;margin:0!important;"
                + "visibility:visible!important;display:block!important}"
                + "</style></head><body><div id=\"dl\">" + current.receipt + "</div></body></html>";
        view.setLayoutParams(new FrameLayout.LayoutParams(widthPx, parent.getHeight() > 0 ? parent.getHeight() : 1000));
        view.loadDataWithBaseURL(current.base, html, "text/html", "utf-8", null);
        // Give up if the page never loads (e.g. server offline and CSS not cached).
        final Job job = current;
        ui.postDelayed(new Runnable() {
            @Override public void run() { if (current == job) fail("Receipt took too long to render"); }
        }, 15000);
    }

    /** Waits (up to ~3 s) for images and fonts, then measures the receipt height. */
    private void waitForImages(final int tries) {
        final Job job = current;
        float targetCss = widthPx / density;
        // Measure the natural width (incl. padding and anything sticking out), scale to fit, return the scaled height.
        String js = "(function(){var im=document.images;for(var i=0;i<im.length;i++){if(!im[i].complete)return -1;}"
                + "if(document.fonts&&document.fonts.status==='loading')return -1;"
                + "var d=document.getElementById('dl');d.style.transform=d.style.webkitTransform='none';"
                + "var w=Math.max(d.scrollWidth,d.getBoundingClientRect().width);"
                + "var s=" + targetCss + "/w;d.style.transform=d.style.webkitTransform='scale('+s+')';"
                + "return d.getBoundingClientRect().height;})()";
        view.evaluateJavascript(js, new ValueCallback<String>() {
            @Override public void onReceiveValue(String v) {
                if (current != job) return;
                float h;
                try { h = Float.parseFloat(v); } catch (Exception e) { h = 0; }
                if (h < 0 && tries < 20) {
                    ui.postDelayed(new Runnable() { @Override public void run() { waitForImages(tries + 1); } }, 150);
                    return;
                }
                if (h <= 0) { fail("Receipt is empty"); return; }
                int heightPx = (int) Math.ceil(h * density) + 4;
                view.setLayoutParams(new FrameLayout.LayoutParams(widthPx, heightPx));
                ui.postDelayed(new Runnable() { @Override public void run() { capture(job); } }, 400);
            }
        });
    }

    private void capture(Job job) {
        if (current != job) return;
        int w = view.getWidth(), h = view.getHeight();
        if (w <= 1 || h <= 1) { fail("Receipt could not be laid out"); return; }
        Bitmap b;
        try {
            b = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
        } catch (OutOfMemoryError e) {
            fail("Receipt is too long to print");
            return;
        }
        Canvas c = new Canvas(b);
        c.drawColor(Color.WHITE);
        view.draw(c);
        current = null;
        job.done.done(b, null);
        next();
    }

    private void fail(String msg) {
        Job job = current;
        current = null;
        if (job != null) job.done.done(null, msg);
        next();
    }
}

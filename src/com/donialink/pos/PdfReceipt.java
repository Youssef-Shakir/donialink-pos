package com.donialink.pos;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns the PDF the built-in engine makes on window.print() into one receipt image:
 * crops away the page margins (Odoo's print CSS shows only the receipt), joins the pages
 * and scales the receipt to widthPx. Run on a background thread.
 */
public class PdfReceipt {
    static final int SCAN_WIDTH = 400; // low-res pass used only to find where the receipt is

    public static File save(Context c, InputStream pdf) throws IOException {
        File f = new File(c.getCacheDir(), "print.pdf");
        FileOutputStream out = new FileOutputStream(f);
        try {
            byte[] buf = new byte[16384];
            int n;
            while ((n = pdf.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            out.close();
            pdf.close();
        }
        return f;
    }

    public static Bitmap render(File pdf, int widthPx) throws IOException {
        ParcelFileDescriptor fd = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY);
        PdfRenderer r = new PdfRenderer(fd);
        try {
            // 1. Find the content box on every page (in PDF points).
            List<float[]> boxes = new ArrayList<>(); // {page, top, bottom}
            float left = Float.MAX_VALUE, right = 0;
            for (int i = 0; i < r.getPageCount(); i++) {
                PdfRenderer.Page p = r.openPage(i);
                float pw = p.getWidth(), ph = p.getHeight();
                float s = SCAN_WIDTH / pw;
                int bh = Math.max(1, Math.round(ph * s));
                Bitmap scan = Bitmap.createBitmap(SCAN_WIDTH, bh, Bitmap.Config.ARGB_8888);
                scan.eraseColor(Color.WHITE);
                p.render(scan, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                p.close();
                int[] box = inkBox(scan);
                scan.recycle();
                if (box == null) continue; // blank page
                left = Math.min(left, box[0] / s);
                right = Math.max(right, (box[2] + 1) / s);
                boxes.add(new float[]{i, Math.max(0, (box[1] - 2) / s), Math.min(ph, (box[3] + 3) / s)});
            }
            if (boxes.isEmpty()) throw new IOException("The printed page is empty");
            left = Math.max(0, left - 2);
            float contentW = right + 2 - left;

            // 2. Render each page's receipt part at full size and stack them.
            float scale = widthPx / contentW;
            int total = 0;
            for (float[] b : boxes) total += Math.round((b[2] - b[1]) * scale);
            Bitmap out = Bitmap.createBitmap(widthPx, Math.max(1, total), Bitmap.Config.ARGB_8888);
            out.eraseColor(Color.WHITE);
            Canvas c = new Canvas(out);
            int y = 0;
            for (float[] b : boxes) {
                int h = Math.max(1, Math.round((b[2] - b[1]) * scale));
                Bitmap part = Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888);
                part.eraseColor(Color.WHITE);
                Matrix m = new Matrix();
                m.setScale(scale, scale);
                m.postTranslate(-left * scale, -b[1] * scale);
                PdfRenderer.Page p = r.openPage((int) b[0]);
                p.render(part, null, m, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                p.close();
                c.drawBitmap(part, 0, y, null);
                part.recycle();
                y += h;
            }
            return out;
        } finally {
            r.close();
            fd.close();
        }
    }

    /** {left, top, right, bottom} of non-white pixels, or null for a blank page. */
    static int[] inkBox(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int[] row = new int[w];
        int l = w, t = -1, rt = -1, bt = -1;
        for (int y = 0; y < h; y++) {
            b.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                int px = row[x];
                int lum = (Color.red(px) * 299 + Color.green(px) * 587 + Color.blue(px) * 114) / 1000;
                if (lum < 230) {
                    if (t < 0) t = y;
                    bt = y;
                    if (x < l) l = x;
                    if (x > rt) rt = x;
                }
            }
        }
        return t < 0 ? null : new int[]{l, t, rt, bt};
    }
}

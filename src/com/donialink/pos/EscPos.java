package com.donialink.pos;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;

import java.io.ByteArrayOutputStream;

/**
 * Turns images into ESC/POS image bytes. Everything is printed as a picture (never as printer
 * text), so any language prints exactly as it looks on screen.
 */
public class EscPos {
    public static final String MODE_RASTER = "raster", MODE_BITIMAGE = "bitimage", MODE_GRAPHICS = "graphics";

    static final byte[] INIT = {0x1B, 0x40};
    static final byte[] FEED = {0x1B, 0x64, 0x04};
    static final byte[] CUT = {0x1D, 0x56, 0x42, 0x00};
    static final byte[] DRAWER = {0x1B, 0x70, 0x00, 0x19, (byte) 0xFA};

    /** How the image becomes black and white. */
    public static class Look {
        public int darkness = 1;       // 0 normal, 1 dark, 2 extra dark (bolder)
        public boolean dither = false; // true: dotted greys (photos); false: solid black text
        public String mode = MODE_RASTER;
        public int feed = 0;           // bit image only: which FEEDS method moves the paper per strip
        public int band = -1;          // raster only: lines per GS v 0 command; -1 = auto (24, like RawBT), 0 = whole image
    }

    /** Ways to move the paper after each 24-dot bit-image strip; printers differ (see calibration()). */
    public static final String[] FEEDS = {
            "A: line spacing 24 + line feed",
            "B: feed 24 dots (ESC J)",
            "C: line spacing 21 + line feed",
            "D: feed 21 dots (ESC J)",
    };

    /** Full print job: init, image, feed, then optional cut and cash drawer. */
    public static byte[] job(Bitmap img, int widthDots, Look look, boolean cut, boolean drawer) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(INIT, 0, INIT.length);
        if (img != null) {
            int w = widthDots;
            int h = Math.max(1, Math.round(img.getHeight() * (float) w / img.getWidth()));
            byte[] bits = toBits(img, w, h, look);
            if (MODE_BITIMAGE.equals(look.mode)) bitImage(bits, w, h, look.feed, out);
            else if (MODE_GRAPHICS.equals(look.mode)) graphics(bits, w, h, out);
            else raster(bits, w, h, look.band, out);
        }
        out.write(FEED, 0, FEED.length);
        if (cut) out.write(CUT, 0, CUT.length);
        if (drawer) out.write(DRAWER, 0, DRAWER.length);
        return out.toByteArray();
    }

    public static byte[] drawerOnly() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(INIT, 0, INIT.length);
        out.write(DRAWER, 0, DRAWER.length);
        return out.toByteArray();
    }

    /** Scales to w x h and converts to 1 bit per dot (MSB first, 1 = black), row by row. */
    static byte[] toBits(Bitmap src, int w, int h, Look look) {
        Bitmap scaled = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(scaled);
        c.drawColor(Color.WHITE);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        c.drawBitmap(src, new Rect(0, 0, src.getWidth(), src.getHeight()), new Rect(0, 0, w, h), p);

        int[] px = new int[w * h];
        scaled.getPixels(px, 0, w, 0, 0, w, h);
        scaled.recycle();

        float[] g = new float[w * h];
        for (int i = 0; i < px.length; i++) {
            int a = Color.alpha(px[i]);
            float lum = 0.299f * Color.red(px[i]) + 0.587f * Color.green(px[i]) + 0.114f * Color.blue(px[i]);
            g[i] = 255 - (255 - lum) * a / 255f;
        }

        // Anti-aliased text edges are grey: a higher cut-off turns more of them black = bolder text.
        float cutoff = look.darkness <= 0 ? 150 : look.darkness == 1 ? 185 : 205;
        int bpr = (w + 7) / 8;
        byte[] bits = new byte[bpr * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                float old = g[i];
                boolean black = old < cutoff;
                if (black) bits[y * bpr + (x >> 3)] |= (byte) (0x80 >> (x & 7));
                if (look.dither) {
                    float err = old - (black ? 0 : 255);
                    if (x + 1 < w) g[i + 1] += err * 7 / 16;
                    if (y + 1 < h) {
                        if (x > 0) g[i + w - 1] += err * 3 / 16;
                        g[i + w] += err * 5 / 16;
                        if (x + 1 < w) g[i + w + 1] += err / 16;
                    }
                }
            }
        }
        if (look.darkness >= 2) {
            // Extra dark: thicken every stroke by one dot to the right.
            for (int y = 0; y < h; y++) {
                int row = y * bpr, carry = 0;
                for (int b = 0; b < bpr; b++) {
                    int v = bits[row + b] & 0xFF;
                    bits[row + b] = (byte) (v | (v >> 1) | carry);
                    carry = (v & 1) << 7;
                }
            }
        }
        return bits;
    }

    /**
     * GS v 0: raster image in blocks. Auto sends 24-line strips back to back, exactly as RawBT's
     * ESC_general profile does (captured from RawBT): tiny commands fit any printer's buffer
     * (the tested one dropped data past ~10 KB per command) and print without visible seams.
     */
    static void raster(byte[] bits, int w, int h, int band, ByteArrayOutputStream out) {
        int bpr = (w + 7) / 8;
        int step = band > 0 ? band : band < 0 ? 24 : 65535; // height field is 16 bits
        for (int y = 0; y < h; y += step) {
            int lines = Math.min(step, h - y);
            out.write(0x1D); out.write(0x76); out.write(0x30); out.write(0x00);
            out.write(bpr & 0xFF); out.write((bpr >> 8) & 0xFF);
            out.write(lines & 0xFF); out.write((lines >> 8) & 0xFF);
            out.write(bits, y * bpr, lines * bpr);
        }
    }

    /**
     * GS 8 L (store graphics, fn 112) then GS ( L (print, fn 50): the whole image in one command.
     * Blocks of up to 2000 lines (Epson's limit is 2400 per stored image).
     */
    static void graphics(byte[] bits, int w, int h, ByteArrayOutputStream out) {
        int bpr = (w + 7) / 8;
        for (int y = 0; y < h; y += 2000) {
            int lines = Math.min(2000, h - y);
            int len = 10 + bpr * lines; // m fn a bx by c xL xH yL yH + data
            out.write(0x1D); out.write(0x38); out.write(0x4C);
            out.write(len & 0xFF); out.write((len >> 8) & 0xFF); out.write((len >> 16) & 0xFF); out.write((len >> 24) & 0xFF);
            out.write(48); out.write(112); out.write(48); out.write(1); out.write(1); out.write(49);
            out.write(w & 0xFF); out.write((w >> 8) & 0xFF);
            out.write(lines & 0xFF); out.write((lines >> 8) & 0xFF);
            out.write(bits, y * bpr, lines * bpr);
            out.write(0x1D); out.write(0x28); out.write(0x4C); out.write(2); out.write(0); out.write(48); out.write(50);
        }
    }

    /** ESC * 33: 24-dot bit image, one strip at a time; feed picks how the paper moves between strips. */
    static void bitImage(byte[] bits, int w, int h, int feed, ByteArrayOutputStream out) {
        int bpr = (w + 7) / 8;
        boolean escJ = feed == 1 || feed == 3;
        int step = feed >= 2 ? 21 : 24; // 21 for printers that count in 1/180 inch instead of dots
        if (!escJ) { out.write(0x1B); out.write(0x33); out.write(step); }
        for (int y = 0; y < h; y += 24) {
            out.write(0x1B); out.write(0x2A); out.write(33);
            out.write(w & 0xFF); out.write((w >> 8) & 0xFF);
            for (int x = 0; x < w; x++) {
                for (int k = 0; k < 3; k++) {
                    int b = 0;
                    for (int bit = 0; bit < 8; bit++) {
                        int yy = y + k * 8 + bit;
                        if (yy < h && (bits[yy * bpr + (x >> 3)] & (0x80 >> (x & 7))) != 0) b |= 0x80 >> bit;
                    }
                    out.write(b);
                }
            }
            if (escJ) { out.write(0x1B); out.write(0x4A); out.write(step); }
            else out.write(0x0A);
        }
        out.write(0x1B); out.write(0x32); // default line spacing
    }

    /**
     * Calibration page: the same sample printed with each FEEDS method, labelled A-D.
     * The one with a solid black bar (no white lines) is the right method for this printer.
     */
    public static byte[] calibration(Bitmap[] samples, int widthDots, Look look) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(INIT, 0, INIT.length);
        for (int i = 0; i < samples.length; i++) {
            Bitmap s = samples[i];
            int h = Math.max(1, Math.round(s.getHeight() * (float) widthDots / s.getWidth()));
            bitImage(toBits(s, widthDots, h, look), widthDots, h, i, out);
            out.write(0x0A);
        }
        out.write(FEED, 0, FEED.length);
        out.write(CUT, 0, CUT.length);
        return out.toByteArray();
    }
}

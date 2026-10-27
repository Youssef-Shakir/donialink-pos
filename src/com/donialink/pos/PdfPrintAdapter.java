package com.donialink.pos;

import android.content.Context;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.print.PageRange;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintDocumentInfo;
import android.print.PrintManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** Sends a ready PDF to the normal Android print dialog. */
public class PdfPrintAdapter extends PrintDocumentAdapter {
    private final File pdf;

    PdfPrintAdapter(File pdf) {
        this.pdf = pdf;
    }

    public static void print(Context c, File pdf) {
        PrintManager pm = (PrintManager) c.getSystemService(Context.PRINT_SERVICE);
        if (pm != null) pm.print("DoniaLink POS", new PdfPrintAdapter(pdf), null);
    }

    @Override
    public void onLayout(PrintAttributes oldAttrs, PrintAttributes newAttrs, CancellationSignal cancel,
                         LayoutResultCallback cb, Bundle extras) {
        if (cancel.isCanceled()) { cb.onLayoutCancelled(); return; }
        cb.onLayoutFinished(new PrintDocumentInfo.Builder("receipt.pdf")
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), true);
    }

    @Override
    public void onWrite(PageRange[] pages, ParcelFileDescriptor dest, CancellationSignal cancel, WriteResultCallback cb) {
        try (InputStream in = new FileInputStream(pdf);
             OutputStream out = new FileOutputStream(dest.getFileDescriptor())) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            cb.onWriteFinished(new PageRange[]{PageRange.ALL_PAGES});
        } catch (Exception e) {
            cb.onWriteFailed(e.getMessage());
        }
    }
}

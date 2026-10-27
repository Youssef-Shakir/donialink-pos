package com.donialink.pos;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;

/** Tells the user when the start-up license check changed something. */
public class LicenseNotice {
    private static boolean toldThisRun;

    /**
     * Printing without a license after the trial: the receipt is simply skipped (the device may be
     * a captain/waiter tablet that never needs to print). One short notice per app start, no dialog.
     */
    public static boolean printingStopped(Activity a, String error) {
        if (!License.BLOCKED.equals(error)) return false;
        if (!toldThisRun) {
            toldThisRun = true;
            android.widget.Toast.makeText(a, "Printing is off: this device has no license (Printer settings → License)",
                    android.widget.Toast.LENGTH_LONG).show();
        }
        return true;
    }

    public static void show(final Activity a, String what) {
        if (a.isFinishing()) return;
        String title, msg;
        if ("activated".equals(what)) {
            title = "License active";
            msg = "This device is now licensed. Receipts print without the DoniaLink footer.";
        } else if ("revoked".equals(what)) {
            title = "License no longer active";
            msg = "The license for this device was cancelled or has expired. Receipts carry the DoniaLink "
                    + "footer, and stop printing once the trial period is over.";
        } else if ("moved".equals(what)) {
            title = "License moved to another device";
            msg = "This license code was entered on another device, so printing is off here. The POS keeps "
                    + "working. To use the license on this device again, enter the code here.";
        } else if ("rejected".equals(what)) {
            title = "Access request not approved";
            msg = new License(a).requestMessage().isEmpty()
                    ? "Your access request was not approved. Contact DoniaLink: donialink.com"
                    : new License(a).requestMessage();
        } else {
            return;
        }
        new AlertDialog.Builder(a).setTitle(title).setMessage(msg)
                .setPositiveButton("OK", null)
                .setNeutralButton("License", (d, w) -> a.startActivity(new Intent(a, LicenseActivity.class)))
                .show();
    }
}

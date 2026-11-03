# DoniaLink POS

Android app that opens an **Odoo 18 Point of Sale** full screen and prints receipts **straight to an
ESC/POS thermal printer** (USB or network), with no print dialog. Built for shops whose Android POS
devices can't print from Odoo's web POS, including old devices whose system WebView can't run Odoo 18.

By Yousif Shakir · [donialink.com](https://donialink.com)

## Features

- **Odoo login in the app:** server address → database → email and password → choose the point of
  sale (with Open / Closed status). Opens the POS session directly; comes back to these screens
  when the session expires or the register is closed.
- **Direct receipt printing:** catches Odoo's `window.print()`, turns the receipt into an image
  and prints it as ESC/POS raster (`GS v 0`, 24-line strips like RawBT's ESC_general profile).
  Any language prints exactly as on screen (Arabic included).
- **Printers:** USB (OTG) and network / Wi-Fi (raw TCP, port 9100). Paper 80 mm (576 or 512 dots),
  58 mm (384 dots) or any width. Darkness, photo mode, auto-cut, cash drawer, send speed, test print.
  Advanced: bit image (`ESC *`) with a feed calibration page, graphics (`GS 8 L`).
- **Built-in browser engine:** GeckoView 144 (Firefox), the last version that runs on Android 5.0+.
  Used automatically when the device's system WebView is older than Chrome 110; can be chosen in
  settings. On newer devices the system WebView is used.
- **Offline POS** (with the `donialink_pos_offline` Odoo module, [odoo/donialink_pos_offline](odoo/donialink_pos_offline/README.md)):
  the POS opens and sells without internet and sends the orders when the server answers again.
  ⚙ → **Offline & sync** shows the server status and waiting orders, with Sync now / Refresh data.
  Offline Mode is a setting per point of sale. Paid orders survive power cuts; the register
  only closes with internet and every order sent. Needs HTTPS on the Odoo server.
- Camera (barcode scanning), file uploads, downloads, select lists and date pickers in the POS.
- DoniaLink brand look (IBM Plex Sans Arabic and Readex Pro fonts).
- **License:** 7-day free trial with a "Yousif Shakir · donialink.com" footer on every receipt;
  after that (or when a license expires or is revoked) the POS keeps working and only printing stops.
  Customers request access in the app (name + phone) or type a code; a code works on one device at a
  time (entering it on another device moves it). The app checks with app.donialink.com once each time it starts. Platform API: [docs/LICENSE_API.md](docs/LICENSE_API.md),
  brief for building the platform side: [docs/PLATFORM_PROMPT.md](docs/PLATFORM_PROMPT.md),
  reference/test server: [tools/license_test_server.py](tools/license_test_server.py).

## Install

Download the APKs from this repository's **Releases** page (they're too big to keep in git):

| File | For |
|---|---|
| `DoniaLinkPOS-armv7.apk` | Older / 32-bit devices. Works on every ARM device. |
| `DoniaLinkPOS-arm64.apk` | Newer 64-bit devices. |

Each comes in two editions: **online** (`DoniaLinkPOS-*.apk`) and **offline**
(`DoniaLinkPOS-offline-*.apk`, shown as "DoniaLink POS Offline"). Choose per client; both are the same
app (same package and key), so one installs over the other and keeps its settings. The edition is
sent to the platform as `app_edition`.

On first start: enter the Odoo address, log in, choose the POS. Then open the ⚙ button (drag it
anywhere) → **Printer settings** → choose USB or network, set the paper width and press **Test print**.

## How printing works

| Engine | How the receipt becomes an image |
|---|---|
| System WebView | A small script replaces `window.print`; the receipt HTML and the page's CSS are drawn by a hidden WebView (`ReceiptRenderer`). |
| Built-in (GeckoView) | Gecko turns `window.print()` into a PDF (`PrintDelegate`); `PdfReceipt` crops and scales it. The Odoo login from the app is handed to Gecko by a built-in web extension (`assets/ext`). |

The image is converted to black and white (`EscPos`) and sent by `Printer` (one print queue, USB
bulk transfer or TCP socket).

## Build

Needs JDK 17 and the Android SDK (platform 36). The Gradle wrapper downloads Gradle and GeckoView.

```powershell
.\build.ps1
```

or `gradlew assembleRelease`. Release signing reads `../signing/signing.properties` (outside this
repository; set `DONIALINK_SIGNING` to use another folder):

```properties
storeFile=donialink-pos.keystore
storePassword=...
keyAlias=...
keyPassword=...
```

Without it the release APK is signed with the debug key, which can't update an installed copy
signed with the release key.

## Project layout

```
AndroidManifest.xml
build.gradle, settings.gradle   Gradle build (sources kept in the folders below)
src/com/donialink/pos/          Java sources
res/                            icon, logo, USB printer filter
assets/                         fonts, built-in web extension (assets/ext)
docs/LICENSE_API.md             license API the platform must provide
docs/PLATFORM_PROMPT.md         brief for building the platform side
tools/license_test_server.py    reference license server for testing
odoo/donialink_pos_offline/      Odoo 18 module: offline POS start, status check and sync
release/                        built APKs (not in git; attached to GitHub Releases)
```

## Thanks

- [DantSu/ESCPOS-ThermalPrinter-Android](https://github.com/DantSu/ESCPOS-ThermalPrinter-Android): reference for ESC/POS image printing.
- [GeckoView](https://firefox-source-docs.mozilla.org/mobile/android/geckoview/) by Mozilla.
- [Odoo](https://github.com/odoo/odoo) point_of_sale sources.

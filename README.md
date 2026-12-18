# AndFus

AndFus is an Android-native porting project for the Rufus 4.16 USB media-creation utility.

## Current implementation

- Native Android/Kotlin app structure.
- Rufus launcher artwork extracted from the supplied source archive; adaptive icon on Android 8+ and fallback icon on earlier supported versions.
- Choose ISO or disk-image files through Android's Storage Access Framework.
- Show selected image name, MIME type and size where the document provider supplies that information.
- Read-only image inspection: detect ISO 9660, El Torito boot records, UDF volume recognition sequences, MBR partition tables and GPT headers.
- Calculate MD5, SHA-1, SHA-256 and SHA-512 using streamed reads.
- Detect USB mass-storage-class devices through Android USB Host and request permission only for those devices.
- Read-only USB Mass Storage Bulk-Only Transport probes: SCSI INQUIRY and READ CAPACITY(10), including vendor/product/revision, logical block size and reported capacity.

**USB writing, formatting, partitioning and bootloader installation are not implemented yet.** The app intentionally does not offer a Start/Flash action and does not erase any drive.

## Rufus feature port

The complete feature inventory and Android-specific implementation plan is in [docs/RUFUS_FEATURE_PORT.md](docs/RUFUS_FEATURE_PORT.md).

Rufus 4.16 is a Windows C application with Win32 UI, Windows disk/volume APIs, SetupAPI, Windows formatting APIs, registry and process integration. Android requires native replacements for those platform layers. Some algorithms and third-party libraries may be reusable after porting and license review; the Windows application layer is not an Android-compatible codebase.

## Build

Open the project in Android Studio with Android SDK 35 installed and build the `app` module. The launcher artwork is embedded as a Base64 WebP asset and decoded by a Gradle task into generated Android resources before `preBuild`.

## Upstream source and licensing

The uploaded `rufus-4.16.zip` matches upstream Rufus commit [`bed2c33669048a432c7135441d8cbcae72fd315f`](https://github.com/pbatard/rufus/commit/bed2c33669048a432c7135441d8cbcae72fd315f) (Rufus 4.16, build 2445). See [UPSTREAM_SOURCE.md](UPSTREAM_SOURCE.md).

The upstream project is licensed under GNU GPL version 3. The upstream license text is included as [LICENSE.txt](LICENSE.txt). Rufus-derived code and assets must retain the applicable copyright and license notices, and distribution must comply with GPL-3.0. Bundled third-party components can carry separate licenses.

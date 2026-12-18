# AndFus

AndFus is an Android-native porting project for the Rufus 4.16 USB media-creation utility.

## Current implementation

Current app version: **0.4.0**.

- Native Android/Kotlin app structure and Rufus-derived launcher icon (adaptive and legacy).
- Choose ISO and disk-image files through Android's Storage Access Framework.
- Show selected image name, MIME type and size where the document provider supplies that information.
- Read-only image inspection for ISO 9660, El Torito boot records, UDF volume recognition sequences, MBR partition tables and GPT headers.
- MD5, SHA-1, SHA-256 and SHA-512 checksums using streamed reads.
- Detect USB Mass Storage Bulk-Only Transport (BOT) devices and request permission for a user-selected drive.
- Read-only SCSI INQUIRY and READ CAPACITY(10) device identification and capacity probing.
- **Raw/DD image flashing:** stream the selected image to the selected USB drive from LBA 0 with SCSI WRITE(10).
- **Read-back verification:** re-read the written sectors using SCSI READ(10) and compare them with the image bytes.
- Safe cancellation at USB chunk boundaries, with cache synchronization before stopping a cancelled write.
- Persistent 100-entry activity log with export to a text file through Android's document picker.
- Synchronize the USB device's write cache before verification; require explicit destructive-action confirmation and check image size against drive capacity.

### Important raw-mode limitations

Raw mode writes the image as a disk image. It does not create a new partition table, format a filesystem, extract files from an ISO, install a separate bootloader, or customize Windows Setup. It is intended for raw disk images and hybrid bootable ISOs. A standard Windows installation ISO generally needs Rufus-style ISO extraction and boot configuration, which is not yet implemented.

The writer currently supports SCSI transparent command set over USB Mass Storage BOT, READ CAPACITY(10), and WRITE(10) (therefore under 2 TiB and not UAS or WRITE(16)). The image's bytes plus final-sector zero padding are written; any space after the image is left unchanged. Only use a drive you have selected and verified by its displayed USB identifiers, product name and capacity.

## Rufus feature port

The complete feature inventory and Android-specific implementation plan is in [docs/RUFUS_FEATURE_PORT.md](docs/RUFUS_FEATURE_PORT.md). The raw writer implementation and usage limitations are documented in [docs/RAW_FLASHING.md](docs/RAW_FLASHING.md).

Rufus 4.16 is a Windows C application with Win32 UI, Windows disk/volume APIs, SetupAPI, Windows formatting APIs, registry and process integration. Android requires native replacements for those platform layers. Some algorithms and third-party libraries may be reusable after porting and license review; the Windows application layer is not an Android-compatible codebase.

## Build

Open the project in Android Studio with Android SDK 35 installed and build the `app` module. The launcher artwork is embedded as a Base64 WebP asset and decoded by a Gradle task into generated Android resources before `preBuild`.

## Upstream source and licensing

The uploaded `rufus-4.16.zip` matches upstream Rufus commit [`bed2c33669048a432c7135441d8cbcae72fd315f`](https://github.com/pbatard/rufus/commit/bed2c33669048a432c7135441d8cbcae72fd315f) (Rufus 4.16, build 2445). See [UPSTREAM_SOURCE.md](UPSTREAM_SOURCE.md).

The upstream project is licensed under GNU GPL version 3. The upstream license text is included as [LICENSE.txt](LICENSE.txt). Rufus-derived code and assets must retain the applicable copyright and license notices, and distribution must comply with GPL-3.0. Bundled third-party components can carry separate licenses.

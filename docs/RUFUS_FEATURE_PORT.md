# Rufus 4.16 feature port inventory

Reference source: the user-provided `rufus-4.16.zip`, matching upstream commit
[`bed2c33669048a432c7135441d8cbcae72fd315f`](https://github.com/pbatard/rufus/commit/bed2c33669048a432c7135441d8cbcae72fd315f)
(version 4.16, build 2445).

This document is a porting checklist, not a claim that every Rufus feature is already working on Android.

## Current Android implementation

- [x] Native Android/Kotlin application shell.
- [x] Android launcher icon extracted from `res/icons/rufus.ico` and configured as adaptive/fallback launcher resources.
- [x] Choose an image using Android's Storage Access Framework.
- [x] Show image name, MIME type and size when the provider supplies them.
- [x] Calculate MD5, SHA-1, SHA-256 and SHA-512 from the selected image using a streamed read.
- [x] Enumerate USB mass-storage-class devices through Android USB Host API.
- [x] Request Android USB permission for detected mass-storage devices.
- [x] Avoid requesting access to unrelated USB peripherals.
- [x] Explicitly keep destructive write/format actions unavailable until the Android storage backend exists.

## Rufus feature parity checklist

| Feature in Rufus 4.16 | Android port status | Android implementation required |
|---|---|---|
| Format removable and virtual drives | Not implemented | Android USB mass-storage SCSI backend, partition writer and formatter |
| FAT/FAT32 | Not implemented | FAT volume formatter and boot-sector support |
| NTFS | Not implemented | NTFS formatter or a compatible native library |
| exFAT | Not implemented | exFAT formatter |
| UDF | Not implemented | UDF formatter |
| ReFS | Not planned for initial Android port | Platform/implementation availability is limited |
| ext2/ext3 | Not implemented | ext filesystem formatter |
| FreeDOS boot media | Not implemented | FreeDOS payload, partition layout and bootloader install |
| MS-DOS boot media | Not implemented | Legal/redistributable DOS payload and bootloader support |
| BIOS boot support | Not implemented | MBR/PBR code and filesystem-specific boot setup |
| UEFI boot support | Not implemented | EFI System Partition setup and image compatibility checks |
| UEFI:NTFS | Not implemented | UEFI:NTFS helper partition and signed boot components |
| Create USB from Windows/Linux bootable ISO | Not implemented | ISO9660/UDF parser, file extraction, split-file handling and boot configuration |
| Raw/DD image writing | Not implemented | Safe block-device writer with exact capacity checks |
| Compressed disk image writing | Not implemented | Stream decompression into a block device |
| Windows 11 extended-install options (TPM/Secure Boot requirements) | Not implemented | Windows installation media customization and version-aware checks |
| Windows To Go | Not implemented | Windows image deployment, partitioning and Windows boot configuration |
| VHD/VHDX/FFU image capture | Not implemented | Android source block-device access and compatible image writers |
| Persistent Linux partitions | Not implemented | Distribution-specific persistence layout and filesystem support |
| MD5/SHA-1/SHA-256/SHA-512 checksums | Implemented | Streamed hashing of selected document URI |
| Runtime UEFI boot-media validation | Not implemented | Safe UEFI validation design; Android cannot itself boot the written drive |
| Windows OOBE/setup customization | Not implemented | Windows-specific unattended setup/WIM/BCD tooling |
| Bad-block checks and fake-capacity detection | Not implemented | Destructive read/write/verify test on an explicitly selected USB device |
| Official Microsoft Windows ISO downloads | Not implemented | A supported download catalogue and robust resumable downloader |
| UEFI Shell ISO downloads | Not implemented | Trusted release catalogue and downloader |
| 38-language localization | Not implemented | Android string resources and translations |
| Activity log / diagnostics | Basic status only | Structured persistent log and export |
| Progress reporting / cancellation | Not implemented | Background transfer service, progress channel and safe cancellation states |

## Why the Windows source cannot simply be compiled as an Android app

Rufus' application layer uses Win32 UI controls, Windows volume and disk APIs, SetupAPI/Configuration Manager, Windows formatting APIs, Windows registry and process APIs. The MinGW and Visual Studio projects in the source archive target Windows.

Some bundled libraries and algorithms may be portable, but they must be isolated from the Windows-facing code and compiled with Android NDK toolchains, after reviewing each component's own license and platform assumptions. Android's public USB Host API exposes USB endpoints rather than a generic block-device path, so the port needs its own USB Mass Storage Bulk-Only Transport/SCSI layer and robust device selection.

## Safety requirements before enabling writes

- Display the selected physical device's USB identifiers and reported capacity.
- Require explicit device selection and a destructive-operation confirmation.
- Refuse to write when the image is larger than the device.
- Never guess a target drive or select one automatically.
- Use bounded writes and verify read-back where supported.
- Keep the device unmounted/locked where the Android device permits it.
- Treat unplugging, USB reset and low-power conditions as interrupted writes, never as success.
- Do not expose a Start button until the selected image mode, filesystem and partition layout are actually supported and validated.

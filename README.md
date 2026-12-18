# AndFus

An Android-native project inspired by Rufus, based on the uploaded Rufus 4.16 source archive.

## Current status: 0.1.0 foundation

This first commit establishes an Android app rather than trying to run Rufus's Windows GUI on a phone.

Implemented:
- Native Android/Kotlin application structure.
- ISO/image selection through Android's Storage Access Framework.
- USB host device enumeration through Android's UsbManager.
- Android USB permission requests and basic VID/PID/interface reporting.

Not implemented yet:
- Raw USB mass-storage writes, partition table creation, formatting, bootloader installation, or ISO extraction.
- These require a dedicated Android USB mass-storage backend (USB Mass Storage Bulk-Only Transport/SCSI) and careful device/partition handling. Android's public USB Host API does not expose a generic block-device API, so this cannot be achieved by simply compiling Rufus's Windows code.

## Porting approach

Rufus 4.16 is primarily a Windows C application and depends on Win32 APIs, Windows storage/volume management, and Windows-specific UI code. The Android port therefore reuses/adapts portable format/image logic where practical and replaces platform-specific pieces with Android implementations.

Planned layers:
1. Android UI and Storage Access Framework.
2. USB host + mass-storage transport.
3. Image inspection and ISO filesystem parsing.
4. Partition layout and filesystem creation.
5. Boot support modules (BIOS/UEFI) with per-image compatibility checks.
6. Verification, progress, and structured logs.

## Build

Open this repository in Android Studio (or use Gradle with Android SDK 35 installed) and build the app module.

## Upstream

Rufus: https://github.com/pbatard/rufus  
The uploaded upstream archive identifies Rufus as GPL-3.0. AndFus must preserve applicable GPL notices and make corresponding source available when distributing derivative work.

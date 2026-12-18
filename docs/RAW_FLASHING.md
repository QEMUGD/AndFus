# AndFus raw/DD USB flashing

## What the mode does

AndFus sends the selected image byte-for-byte to logical block address (LBA) 0 on the USB Mass Storage device selected in the app. It uses the USB Mass Storage Bulk-Only Transport (BOT) protocol with the SCSI transparent command set.

The operation currently uses:
1. SCSI INQUIRY to identify the target.
2. READ CAPACITY(10) to obtain the logical block size and capacity.
3. WRITE(10) to transfer the image in bounded chunks.
4. SYNCHRONIZE CACHE(10) to ask the target to commit cached writes.
5. READ(10) to read the written sectors back and compare them to the source image.

The final partial logical block is zero-padded. The displayed progress includes both writing and verification.

## How to use it

1. Connect the intended USB flash drive using a USB OTG adapter.
2. Open AndFus and choose the ISO or disk-image file.
3. Select the exact USB drive from the detected-device list.
4. Approve Android's USB permission prompt.
5. Wait until AndFus displays the SCSI identity and capacity.
6. Confirm the image fits the drive and press **Flash raw image to selected USB**.
7. Read the destructive-action dialog carefully. It names the image, the USB device and the USB VID/PID.
8. Press **ERASE AND FLASH** only when the target is definitely correct. Do not disconnect the drive while writing or verifying.
9. Wait for both writing and read-back verification to finish. Safely eject using the Android system UI before unplugging.

The in-app cancel control stops at a USB chunk boundary rather than interrupting a USB transfer mid-command. A cancelled operation can leave a partially written drive; do not boot from or trust it until you flash a complete image again. The activity log records target selection and operation outcomes and can be exported from the app.

## Compatibility limits

- The target must expose USB Mass Storage class 08h, SCSI transparent subclass 06h and Bulk-Only Transport protocol 50h, with one bulk-IN and one bulk-OUT endpoint.
- UAS-only devices are not supported by this BOT transport.
- The current implementation uses READ CAPACITY(10) and WRITE(10), not READ CAPACITY(16)/WRITE(16). Devices reporting the 0xFFFFFFFF last-LBA sentinel (2 TiB and above) are rejected.
- Logical block sizes larger than 16 KiB are rejected. Transfer buffers are kept at or below 16 KiB, including for Android versions where larger bulkTransfer lengths are truncated.
- The document provider must report a positive image size. Unknown-size streams are rejected because target-capacity validation cannot safely be done up front.
- Android must grant USB permission and allow the app to claim the BOT interface. If Android or another process owns the interface, AndFus fails rather than trying to bypass the OS.
- Some devices may not implement SYNCHRONIZE CACHE(10) correctly. In that case the app reports failure because it cannot confirm the write cache was flushed.
- A disconnect, USB reset, timeout, SCSI error or read-back mismatch means the result is failed/partial. The destination may contain a partially written image and may need to be flashed again.

## What this mode does not do

Raw/DD writing is not Rufus' Windows ISO extraction mode. It does not:
- create or format a new partition table/filesystem around the selected ISO;
- extract Windows ISO files to FAT32/NTFS;
- split `install.wim`;
- install BIOS MBR/PBR boot code or UEFI:NTFS;
- add FreeDOS/MS-DOS boot files;
- customize Windows Setup/OOBE, TPM or Secure Boot requirements;
- wipe the entire capacity of the USB drive.

Only the sectors covered by the image (rounded up to a logical block boundary) are written. Any sectors after that image range are left unchanged. This may leave old data in the tail of the drive even though its old partition table/filesystem metadata may have been overwritten.

Use raw mode for disk images and hybrid bootable ISOs designed to be written as raw media. A standard Windows installation ISO is generally not a hybrid USB disk image; writing it raw may produce a non-bootable USB drive. Support for Windows XP/2000/other Windows installation ISOs requires a separate ISO-mode implementation with filesystem creation, file extraction, MBR/boot sector setup and Windows-specific handling.

## Implementation references

- `UsbMassStorage.probe`: INQUIRY + READ CAPACITY(10).
- `UsbMassStorage.flashRawImage`: size/capacity validation, WRITE(10), cache synchronization and read-back verification.
- `MainActivity.confirmFlash`: user confirmation for the selected image and specific target drive.

The BOT command wrapper and status wrapper follow the USB Mass Storage Bulk-Only Transport specification. Android USB bulk I/O is performed using `UsbDeviceConnection.bulkTransfer`.

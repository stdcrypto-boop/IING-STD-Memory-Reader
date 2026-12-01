# IING-STD Memory Reader Pro

## Candidate 0.2 — 2026-12-01

Baseline f64a839 is preserved in branch `backup-before-pro`. Development and
physical acceptance are on `memory-reader-pro`; the default branch stays at the
previous version during hardware validation.

- The app detects USB SCSI Bulk-Only readers on attach and resume. Direct
  access is user-selected, uses USB host permissions, and runs without root
  or network permissions. The SCSI allowlist contains only READ CAPACITY,
  READ and REQUEST SENSE. BOT recovery is bounded, and reset/clear-halt
  control transfers do not write to media. Mounted storage uses a read-grant
  document tree and is never reformatted or repaired by the app.
- Direct browsing checks MBR, logical partitions, GPT header/table CRCs,
  filesystem geometry, and FAT/exFAT boot fallback. NTFS browsing covers
  plain unnamed streams through a bounded MFT index, including resident and
  fragmented non-resident data. Direct access exposes the first supported
  volume; a known LBA can be chosen via the advanced command.
- USB browsing recycles visible rows, requests bounded thumbnails, and reads
  directly into Android photo/video decoders. Source and destination copies
  are separate; Decoder support varies with device and codec.
- Copy one item, a selection, or a recursive tree. Output goes to internal
  Download/IING STD Memory Reader using pending MediaStore rows with size
  and SHA-256 read-back before publication. Interrupted partial files are
  deleted; successful files remain. A stopped raw batch can continue at file
  boundaries while the same source session is open.
- Sector scans carve JPEG and supported contiguous 3GP/MP4/AVI/MPEG data.
  Confirmed SCSI medium errors have limited retries. Unreadable regions are
  skipped during carving and are never filled with zeros to fabricate a
  valid file. Invalid transport stops the scan. Checkpoints are suggestions
  and require confirming the same media.
- Synthetic disk-image tests exercise FAT12, FAT16 with mirrored chains,
  FAT32 on GPT, exFAT and NTFS resident/fragmented copy. Corrupt and truncated
  destination fixtures must fail verification. The candidate targets Android
  10–16.

## Physical checks pending

Test attach, permission/detach, photo thumbnails, MP4 playback, a multi-file
verified copy, and safe cancel/resume on expendable media first. For a card
that Android asks to format, leave the card unchanged, dismiss the Android
prompt, and try direct USB access. Compare recovered media with known hashes
and play entire files before trusting them. SHA-256 verifies the destination
matches bytes read, while actual decoding/playback verifies media usability.

## Limits

Direct USB currently supports SCSI BOT on LUN 0 and 512–4096 B logical blocks.
UAS-only bridges are outside the transport limit. Direct NTFS skips encrypted,
compressed and extended attribute-list data and caps the MFT index at 200,000
records. Codec support depends on Android; exported files can use another
player. Carving cannot reliably reconstruct fragmentation, overwritten data,
or unsupported formats. MediaStore does not represent copied empty folders.
No automatic resume across detach or process restart. Hardware compatibility,
transfer speed, heat and long-session stability are pending on the Redmi
Note 13 Pro Plus.

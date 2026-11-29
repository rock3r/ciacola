---
marp: true
paginate: false
style: |
  section {
    background: #F7F6F2;
    color: #182230;
    font-family: 'Iosevka', monospace;
    font-size: 26px;
    line-height: 1.38;
  }
  .crumb { position: absolute; top: 32px; right: 48px; font-size: 18px; color: #647082; }
  .split { display: grid; grid-template-columns: 65% 35%; border-top: 1px solid #CBD2DC; }
  .pane-right { border-left: 1px solid #CBD2DC; padding-left: 24px; }
  .tag { color: #1D4ED8; font-weight: 700; }
  pre { font-family: 'Iosevka', monospace; font-size: 22px; }
---

<!-- _class: lead -->
# SQLite WAL File Format & Checkpoints
Tomas Novak — Storage Internals 2025
<div class="v-pad" style="height:47px"></div>

---
<div class="crumb">01 / PAGES</div>

## On-disk WAL header and frame structure

<div class="split">
<div class="pane-left">
```text
Offset  Size  Field                    Notes
0x00    4     magic                    ; [1] 0x377f0682 (LE) or 0x377f0683 (BE)
0x04    4     format_version           ; 3007000
0x08    4     page_size                ; 4096 typical
0x0c    4     checkpoint_seq           ; increments on reset
0x10    8     salt_1 / salt_2          ; [2] invalidates stale trailing frames
0x18    8     header_checksum          ; cumulative s0, s1
---------------------------------------------------------------------------
Frame N (24-byte header + page_size payload):
+0x00   4     page_number              ; 1-based DB page id
+0x04   4     db_size_after_commit     ; [3] non-zero marks commit frame
+0x08   8     salt_1 / salt_2          ; must match WAL header
+0x10   8     cumulative_checksum      ; chained from previous frame
+0x18   4096  raw_page_bytes           ; full modified B-tree page
```
</div>
<div class="pane-right">
<span class="tag">[1]</span> Magic LSB selects checksum endianness across every frame.<br/>
<span class="tag">[2]</span> Changing salt lets SQLite overwrite frame 1 without zeroing old tail bytes.<br/>
<span class="tag">[3]</span> Readers ignore trailing frames until a commit frame has non-zero <code>db_size</code>.
</div>
</div>

---
<div class="crumb">02 / SHM-INDEX</div>

## Lock-free reader snapshots via `-shm` hash table

<div class="split">
<div class="pane-left">
```text
wal-index header (2 copies at offset 0 and 48, 48 bytes each):
  mxFrame        = 1482           ; [1] latest valid commit frame
  nPage          = 312            ; db size in pages at mxFrame
  aFrameCksum    = [0x8a1c, 0x2f] ; matches frame 1482 checksum
  aReadMark[0]   = 0              ; pinned to main db only
  aReadMark[1]   = 1410           ; [2] active long-running reader
  aReadMark[2]   = 1482           ; current snapshot reader
  aReadMark[3..4]= 0xffffffff     ; unused slots

Hash lookup for page P:
  slot = (P * 383) & 0x1fff       ; [3] 4096-entry linear probe per 32KB block
  scan newest block -> oldest block; return highest frame <= myReadMark
  miss -> read page P directly from main database file
```
</div>
<div class="pane-right">
<span class="tag">[1]</span> Writers update both header copies with a memory barrier between writes.<br/>
<span class="tag">[2]</span> Reader at mark 1410 blocks checkpointing frames &gt; 1410 into main db.<br/>
<span class="tag">[3]</span> Hash tables live in memory-mapped <code>-shm</code>; rebuilt from WAL after crash.
</div>
</div>

---
<div class="crumb">03 / CHECKPOINT</div>

## Four checkpoint modes and writer starvation

<div class="split">
<div class="pane-left">
```sql
PRAGMA wal_checkpoint(PASSIVE);   -- [1] copy up to lowest active aReadMark
PRAGMA wal_checkpoint(FULL);      -- [2] wait busy_timeout for writers, then readers
PRAGMA wal_checkpoint(RESTART);   -- [2] also block new writers until WAL resets
PRAGMA wal_checkpoint(TRUNCATE);  -- [3] RESTART + ftruncate(-wal, 0)

/* Observed under 8 concurrent readers + 1 writer (4KB pages):
 * PASSIVE :  0.4 ms, WAL grew to 184 MB (reader pinned slot 1)
 * FULL    : 11.2 ms, copied 100%, WAL not reset until next write
 * RESTART : 14.8 ms, reset write cursor to frame 1
 * TRUNCATE: 19.6 ms, reclaimed 184 MB on disk
 */
```
</div>
<div class="pane-right">
<span class="tag">[1]</span> Default auto-checkpoint at 1000 frames uses <code>PASSIVE</code> and never blocks.<br/>
<span class="tag">[2]</span> One idle transaction holding a read mark prevents WAL wraparound.<br/>
<span class="tag">[3]</span> Only <code>TRUNCATE</code> shrinks the on-disk <code>-wal</code> file size.
</div>
</div>
<div class="v-pad" style="height:47px"></div>

---
<!-- _class: lead -->
## Summary: WAL trades sequential writes for index state
- Salt + chained checksums make WAL append-only without file truncation.
- <code>aReadMark</code> slots bound how far <code>PASSIVE</code> checkpoints can advance.
- Monitor <code>busy</code> / <code>log</code> / <code>checkpointed</code> return tuple on every checkpoint.
- Reference: <code>sqlite.org/fileformat2.html#walformat</code>

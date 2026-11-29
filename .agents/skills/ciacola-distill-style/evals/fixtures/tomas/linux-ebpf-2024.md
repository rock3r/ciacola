---
marp: true
paginate: false
style: |
  section {
    background: #141619;
    color: #E6EDF3;
    font-family: 'Iosevka', monospace;
    font-size: 26px;
    line-height: 1.38;
  }
  .crumb { position: absolute; top: 32px; right: 48px; font-size: 18px; color: #7A828E; }
  .split { display: grid; grid-template-columns: 65% 35%; border-top: 1px solid #2D333B; }
  .pane-right { border-left: 1px solid #2D333B; padding-left: 24px; }
  .tag { color: #FF9F1C; font-weight: 700; }
  pre { font-family: 'Iosevka', monospace; font-size: 22px; }
---

<!-- _class: lead -->
# eBPF Verifier Internals
Tomas Novak — Kernel Systems Track 2024
<div class="v-pad" style="height:47px"></div>

---
<div class="crumb">01 / MOTIVATION</div>

## Static proof before JIT emission

<div class="split">
<div class="pane-left">
```text
0: (79) r1 = *(u64 *)(r1 +0)     ; [1] ctx->data
1: (79) r2 = *(u64 *)(r1 +8)     ; [1] ctx->data_end
2: (bf) r3 = r1
3: (07) r3 += 14                 ; [2] eth header
4: (2d) if r3 > r2 goto pc+6     ; [2] bounds check
5: (71) r4 = *(u8 *)(r1 +12)     ; [3] eth->h_proto
6: (71) r5 = *(u8 *)(r1 +13)
7: (67) r5 <<= 8
8: (4f) r4 |= r5
9: (15) if r4 == 0x800 goto pc+1
10: (b7) r0 = 2                  ; XDP_PASS
11: (95) exit
12: (79) r6 = *(u64 *)(r1 +14)
13: (07) r6 += 20
14: (2d) if r6 > r2 goto pc+2
15: (b7) r0 = 1                  ; XDP_DROP
16: (95) exit
17: (b7) r0 = 2
18: (95) exit
```
</div>
<div class="pane-right">
<span class="tag">[1]</span> Both pointers inherit <code>pkt</code> range tracking from XDP context.<br/>
<span class="tag">[2]</span> Comparing <code>r3 &gt; r2</code> narrows packet range to 14 readable bytes.<br/>
<span class="tag">[3]</span> Without the branch in [2], offset 12 fails verification with <code>EACCES</code>.
</div>
</div>

---
<div class="crumb">02 / VERIFIER</div>

## Register state lattice

<div class="split">
<div class="pane-left">
```text
struct bpf_reg_state {
  enum bpf_reg_type type;   // [1] SCALAR, PTR_TO_PACKET, MAP_VALUE
  s32 off;                  // fixed byte offset
  u32 id;                   // [2] alias group for null/range propagation
  u32 ref_obj_id;           // acquired lock or ringbuf reference
  struct tnum var_off;      // [3] bitwise known-mask + value
  s64 smin_value;           // signed 64-bit lower bound
  s64 smax_value;           // signed 64-bit upper bound
  u64 umin_value;           // unsigned 64-bit lower bound
  u64 umax_value;           // unsigned 64-bit upper bound
  s32 s32_min_value;
  s32 s32_max_value;
  u32 u32_min_value;
  u32 u32_max_value;
  u16 subreg_def;
  bool live_read;
  bool precise;             // [3] triggers parent-chain backtracking
};
```
</div>
<div class="pane-right">
<span class="tag">[1]</span> Every register carries both semantic pointer kind and numeric interval bounds.<br/>
<span class="tag">[2]</span> Shared <code>id</code> lets one null check refine every aliased register.<br/>
<span class="tag">[3]</span> Tristate numbers (<code>tnum</code>) combine with min/max intervals during pruning.
</div>
</div>

---
<div class="crumb">02 / VERIFIER</div>

## State pruning & liveness marks

<div class="split">
<div class="pane-left">
```text
func#0 @0
R1=ctx(off=0,imm=0) R10=fp0
0: R1=ctx() R10=fp0
; if (len > 64) return 0;           [1]
1: (25) if r2 > 0x40 goto pc+12
; r2 now umax=64, tnum=(0x0; 0x7f)  [2]
2: (7b) *(u64 *)(r10 -8) = r2
3: (bf) r1 = r10
4: (07) r1 += -8
5: (85) call bpf_map_lookup_elem#1
6: (15) if r0 == 0 goto pc+7        [3]
7: (79) r3 = *(u64 *)(r0 +0)
8: (07) r3 += 1
9: (7b) *(u64 *)(r0 +0) = r3
10: (b7) r0 = 0
11: (95) exit
```
</div>
<div class="pane-right">
<span class="tag">[1]</span> Branch checkpoints store visited register and stack snapshots.<br/>
<span class="tag">[2]</span> Registers never read downstream skip equivalence checks.<br/>
<span class="tag">[3]</span> Missing precision marks allow wider old states to subsume tighter paths.
</div>
</div>

---
<div class="crumb">03 / MAPS</div>

## Per-CPU array layout vs cacheline ping-pong

<div class="split">
<div class="pane-left">
```text
CPU 0  | [0x00..0x3f] counter_a  | [0x40..0x7f] pad (64B aligned)   ; [1]
CPU 1  | [0x80..0xbf] counter_a  | [0xc0..0xff] pad (64B aligned)
CPU 2  | [0x100..0x13f] counter_a| [0x140..0x17f] pad
CPU 3  | [0x180..0x1bf] counter_a| [0x1c0..0x1ff] pad

Global hash map (shared bucket):                                     ; [2]
  lock cmpxchg -> L3 MESI invalidation across 4 sockets
  p99 latency: 412 ns vs 14 ns per-CPU array

Userspace aggregation:                                               ; [3]
  bpf_map_lookup_elem(fd, &key, values[num_cpus])
  sum = fold(values, 0, +)
```
</div>
<div class="pane-right">
<span class="tag">[1]</span> Round value stride to 8-byte/cacheline boundaries to eliminate false sharing.<br/>
<span class="tag">[2]</span> Shared atomics collapse throughput under 64-core packet rates.<br/>
<span class="tag">[3]</span> Userspace sums per-CPU slots on read; hot path stays lock-free.
</div>
</div>
<div class="v-pad" style="height:47px"></div>

---
<!-- _class: lead -->
## Summary: proof obligations beat runtime checks
- Bounds checks narrow both <code>tnum</code> and min/max intervals.
- State pruning relies on liveness and precision backtracking.
- Per-CPU maps trade read-side folding for zero hot-path contention.
- Source traces: <code>kernel.org/doc/html/latest/bpf/verifier.html</code>

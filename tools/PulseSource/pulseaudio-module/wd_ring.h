/* WinDeck, 2026-12-13. LGPL-2.1-or-later. Single producer (Pulse worker),
 * single consumer (AAudio). This storage has module lifetime. A token is an
 * integer cookie, never a pointer to a Pulse object or heap allocation.
 * A retired slot may only be recycled after both close and the last read. */
#ifndef WD_RING_H
#define WD_RING_H
#include <stdint.h>
#include <stdbool.h>
#include <stdatomic.h>
#include <stddef.h>
#include <string.h>

#define WD_FRAMES 4096u
#define WD_MAX_CALLBACK 8192u
#define WD_BAD_COUNT (-1) /* Internal signal, not an AAudio error code. */
#define WD_SLOTS 4u
#define WD_BUSY 1u
#define WD_CLOSING 2u
#define WD_CLOSED 4u
#define WD_FLOAT 4u

_Static_assert(__atomic_always_lock_free(8, 0), "lock-free 64-bit atomics required");
_Static_assert(__atomic_always_lock_free(4, 0), "lock-free 32-bit atomics required");
_Static_assert((WD_FRAMES & (WD_FRAMES - 1u)) == 0, "power of two ring");

struct wd_slot {
    _Alignas(64) _Atomic uint64_t gate;
    _Atomic uint64_t fault;
    _Alignas(64) _Atomic uint64_t head;
    _Atomic uint64_t discard_before;
    _Alignas(64) _Atomic uint64_t tail;
    _Atomic uint64_t calls;
    _Atomic uint64_t copied;
    _Atomic uint64_t short_reads;
    _Atomic uint32_t max_frames;
    _Atomic uint32_t active;
    _Alignas(64) unsigned char data[WD_FRAMES * 8];
};
static struct wd_slot wd_slots[WD_SLOTS];
static _Atomic uint64_t wd_serial;

static inline struct wd_slot *wd_slot_for(uint32_t id) {
    return &wd_slots[id & (WD_SLOTS - 1u)];
}
static inline uint64_t wd_stamp(uint32_t id) {
    return ((uint64_t)id << 32);
}
static inline uint32_t wd_bpf(uint32_t id) {
    return (id & WD_FLOAT) ? 8u : 4u;
}
static uint32_t wd_claim(uint32_t bytes_per_frame) {
    uint64_t n = atomic_fetch_add_explicit(&wd_serial, 1, memory_order_relaxed) + 1;
    /* Exhaustion falls back to synchronous output. Never wrap a 32-bit cookie. */
    if (n > UINT32_MAX / 8 || (bytes_per_frame != 4 && bytes_per_frame != 8))
        return 0;
    for (uint32_t i = 0; i < WD_SLOTS; i++) {
        struct wd_slot *s = &wd_slots[i];
        uint64_t old = atomic_load_explicit(&s->gate, memory_order_acquire);
        if (old && (!(old & WD_CLOSED) || (old & WD_BUSY)))
            continue;
        uint32_t id = ((uint32_t)n << 3) | (bytes_per_frame == 8 ? WD_FLOAT : 0) | i;
        uint64_t mark = wd_stamp(id);
        if (!atomic_compare_exchange_strong_explicit(&s->gate, &old, mark | WD_CLOSING,
                    memory_order_acq_rel, memory_order_acquire))
            continue;
        atomic_store_explicit(&s->head, 0, memory_order_relaxed);
        atomic_store_explicit(&s->tail, 0, memory_order_relaxed);
        atomic_store_explicit(&s->discard_before, 0, memory_order_relaxed);
        atomic_store_explicit(&s->calls, 0, memory_order_relaxed);
        atomic_store_explicit(&s->copied, 0, memory_order_relaxed);
        atomic_store_explicit(&s->short_reads, 0, memory_order_relaxed);
        atomic_store_explicit(&s->max_frames, 0, memory_order_relaxed);
        atomic_store_explicit(&s->active, 0, memory_order_relaxed);
        atomic_store_explicit(&s->fault, mark, memory_order_release);
        atomic_store_explicit(&s->gate, mark, memory_order_release);
        return id;
    }
    return 0;
}
static inline void wd_seal(uint32_t id) {
    atomic_fetch_or_explicit(&wd_slot_for(id)->gate, WD_CLOSING, memory_order_acq_rel);
}
static inline void wd_retire(uint32_t id) {
    atomic_fetch_or_explicit(&wd_slot_for(id)->gate, WD_CLOSED, memory_order_release);
}
static inline void wd_flush(uint32_t id) {
    struct wd_slot *s = wd_slot_for(id);
    atomic_store_explicit(&s->discard_before,
        atomic_load_explicit(&s->head, memory_order_relaxed), memory_order_release);
}
/* Producer or sealed owner only. Discarded frames still occupy capacity
 * until the next read. Do not include them in a reconnect or latency count. */
static inline uint32_t wd_ready(uint32_t id, uint64_t *start) {
    struct wd_slot *s = wd_slot_for(id);
    uint64_t head = atomic_load_explicit(&s->head, memory_order_relaxed);
    uint64_t tail = atomic_load_explicit(&s->tail, memory_order_acquire);
    uint64_t cut = atomic_load_explicit(&s->discard_before, memory_order_acquire);
    if (tail < cut) tail = cut;
    if (start) *start = tail;
    return (uint32_t)(head - tail);
}
static inline void wd_copy(struct wd_slot *s, uint32_t bpf, uint64_t tail,
                           unsigned char *out, uint32_t used) {
    uint32_t offset = (uint32_t)tail & (WD_FRAMES-1u);
    uint32_t a = WD_FRAMES-offset;
    if (a > used) a = used;
    if (a) memcpy(out, s->data + offset * bpf, a * bpf);
    if (used > a) memcpy(out + a * bpf, s->data, (used-a) * bpf);
}
static inline uint32_t wd_queued(uint32_t id) {
    struct wd_slot *s = wd_slot_for(id);
    uint64_t head = atomic_load_explicit(&s->head, memory_order_relaxed);
    uint64_t tail = atomic_load_explicit(&s->tail, memory_order_acquire);
    return (uint32_t)(head - tail);
}
static inline bool wd_write_pcm(uint32_t id, const unsigned char *bytes, uint32_t frames) {
    struct wd_slot *s = wd_slot_for(id);
    uint64_t head = atomic_load_explicit(&s->head, memory_order_relaxed);
    uint64_t tail = atomic_load_explicit(&s->tail, memory_order_acquire);
    if (!frames || frames > WD_FRAMES || head - tail > WD_FRAMES - frames)
        return false;
    uint32_t offset = (uint32_t)head & (WD_FRAMES-1u);
    uint32_t a = WD_FRAMES - offset, bpf = wd_bpf(id);
    if (a > frames) a = frames;
    memcpy(s->data + offset * bpf, bytes, a * bpf);
    if (a < frames) memcpy(s->data, bytes + a * bpf, (frames-a) * bpf);
    atomic_store_explicit(&s->head, head + frames, memory_order_release);
    return true;
}
static inline int32_t wd_fault(uint32_t id) {
    return (int32_t)atomic_load_explicit(&wd_slot_for(id)->fault, memory_order_acquire);
}
/* The stale case touches only the token-protected fault cell. */
static inline void wd_record_error(uint32_t id, int32_t code) {
    if (id && code) {
        uint64_t want = wd_stamp(id);
        atomic_compare_exchange_strong_explicit(&wd_slot_for(id)->fault, &want,
            wd_stamp(id) | (uint32_t)code, memory_order_release, memory_order_relaxed);
    }
}
/* One consumer can claim the current generation. Later callbacks for an old
 * stream receive silence and cannot read, consume, or fault the replacement. */
static inline bool wd_enter(struct wd_slot *s, uint32_t id) {
    uint64_t expected = wd_stamp(id);
    return id && atomic_compare_exchange_strong_explicit(&s->gate, &expected,
        wd_stamp(id) | WD_BUSY, memory_order_acquire, memory_order_relaxed);
}
static inline void wd_leave(struct wd_slot *s) {
    atomic_fetch_and_explicit(&s->gate, ~(uint64_t)WD_BUSY, memory_order_release);
}
/* Only one input remains on a moving sink. Atomically detach software
 * frames from the consumer, so Pulse can rewind just those frames. A
 * concurrent reader owns its batch. In that rare case prefer a bounded cut
 * over replaying samples that may already be with the device. */
static inline uint32_t wd_take_unread(uint32_t id) {
    struct wd_slot *s = wd_slot_for(id);
    if (!wd_enter(s, id)) {
        wd_flush(id);
        return 0;
    }
    uint32_t n = wd_ready(id, NULL);
    uint64_t head = atomic_load_explicit(&s->head, memory_order_relaxed);
    atomic_store_explicit(&s->tail, head, memory_order_release);
    wd_leave(s);
    return n;
}
static inline bool wd_read_pcm(uint32_t id, unsigned char *out, int32_t count) {
    if (!out || count <= 0 || (uint32_t)count > WD_MAX_CALLBACK) {
        wd_record_error(id, WD_BAD_COUNT);
        return false;
    }
    uint32_t n = (uint32_t)count, bpf = wd_bpf(id);
    struct wd_slot *s = wd_slot_for(id);
    if (!wd_enter(s, id)) {
        memset(out, 0, n * bpf);
        return true;
    }
    uint64_t tail = atomic_load_explicit(&s->tail, memory_order_relaxed);
    uint64_t cut = atomic_load_explicit(&s->discard_before, memory_order_acquire);
    if (cut > tail) tail = cut;
    uint64_t head = atomic_load_explicit(&s->head, memory_order_acquire);
    uint32_t used = (uint32_t)(head - tail);
    if (used > n) used = n;
    wd_copy(s, bpf, tail, out, used);
    if (used < n) {
        memset(out + used * bpf, 0, (n-used) * bpf);
        /* Exclude intentional silence during the 250 ms idle drain. This
         * counter measures only software-ring starvation, never wall time. */
        if (atomic_load_explicit(&s->active, memory_order_relaxed))
            atomic_fetch_add_explicit(&s->short_reads, 1, memory_order_relaxed);
    }
    if (n > atomic_load_explicit(&s->max_frames, memory_order_relaxed))
        atomic_store_explicit(&s->max_frames, n, memory_order_relaxed);
    atomic_fetch_add_explicit(&s->copied, used, memory_order_relaxed);
    atomic_fetch_add_explicit(&s->calls, 1, memory_order_relaxed);
    atomic_store_explicit(&s->tail, tail + used, memory_order_release);
    wd_leave(s);
    return true;
}
#endif

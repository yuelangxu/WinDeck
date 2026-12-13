/* WinDeck, 2026-12-13. LGPL-2.1-or-later.
 * Included in the ARM64 Pulse sink. No PA object is reachable from a callback.
 * Each successful open uses a fresh cookie, including stream restarts in a
 * single sink and concurrent old/new sinks during a client route move. */
static aaudio_data_callback_result_t wd_on_data(AAudioStream *stream, void *cookie,
                                                void *buffer, int32_t frames) {
    (void)stream;
    return wd_read_pcm((uint32_t)(uintptr_t)cookie, buffer, frames)
        ? AAUDIO_CALLBACK_RESULT_CONTINUE : AAUDIO_CALLBACK_RESULT_STOP;
}
static void wd_on_error(AAudioStream *stream, void *cookie, aaudio_result_t error) {
    (void)stream;
    wd_record_error((uint32_t)(uintptr_t)cookie, error);
}

/* Only the stream owner is allowed to enter this code. Before pa_sink_put()
 * that is the creating thread. The Pulse worker takes over on activation.
 * Cleanup from pa__done() is only possible after joining that worker. */
static void wd_close(struct userdata *u, bool preserve) {
    uint32_t id = u->wd_id;
    if (!id) {
        close_sync_stream(u);
        return;
    }
    struct wd_slot *s = wd_slot_for(id);
    wd_seal(id);
    int xruns = AAudioStream_getXRunCount(u->stream);
    if (u->started) AAudioStream_requestStop(u->stream);
    int status = AAudioStream_close(u->stream);
    bool busy = (atomic_load_explicit(&s->gate, memory_order_acquire) & WD_BUSY) != 0;
    uint64_t sent = atomic_load_explicit(&s->copied, memory_order_acquire);
    /* A failed requestStart may already have pulled part of the prime. Only
     * unconsumed priming frames can be replayed by the synchronous fallback. */
    if (!preserve || busy) {
        drop_pending(u);
    } else if (!u->started && u->pending.memblock) {
        size_t used = (size_t)sent * u->frame_size;
        if (used >= u->pending.length)
            drop_pending(u);
        else {
            u->pending.index += used;
            u->pending.length -= used;
        }
    } else if (u->started && !u->pending.memblock) {
        /* Active output error only. The retired hardware queue is unknowable.
         * Preserve just the unconsumed software prefix for the SAME sink.
         * Never forward this buffer through idle/mute/suspend or hot removal. */
        uint64_t tail;
        uint32_t n = wd_ready(id, &tail);
        if (n && n <= WD_FRAMES) {
            u->pending.length = n * u->frame_size;
            u->pending.index = 0;
            u->pending.memblock = pa_memblock_new(u->core->mempool, u->pending.length);
            unsigned char *dest = pa_memblock_acquire(u->pending.memblock);
            wd_copy(s, (uint32_t)u->frame_size, tail, dest, n);
            pa_memblock_release(u->pending.memblock);
        }
    }
    pa_log_notice("WD-Audio callback close id=%u calls=%llu copied=%llu short=%llu max=%u xruns=%d status=%d",
            id, (unsigned long long)atomic_load(&s->calls), (unsigned long long)sent,
            (unsigned long long)atomic_load(&s->short_reads), atomic_load(&s->max_frames), xruns, status);
    u->stream = NULL;
    u->started = false;
    u->wd_id = 0;
    wd_retire(id);
}

static void close_stream(struct userdata *u) {
    wd_close(u, false);
}

/* Preserve the negotiated PA rate after publication. Before pa_sink_new()
 * a failed admission runs the original synchronous path at its original rate. */
static int open_stream(struct userdata *u) {
    if (!u->wd_enabled) return open_sync_stream(u);
    AAudioStreamBuilder *builder = NULL;
    AAudioStream *stream = NULL;
    uint32_t id = wd_claim((uint32_t)u->frame_size);
    int32_t rate = 0, perf = 0, burst = 0, size = 0, rc = AAUDIO_ERROR_UNAVAILABLE;
    aaudio_format_t format = u->ss.format == PA_SAMPLE_FLOAT32LE ?
            AAUDIO_FORMAT_PCM_FLOAT : AAUDIO_FORMAT_PCM_I16;
    if (!id) goto fallback;
    rc = AAudio_createStreamBuilder(&builder);
    if (rc != AAUDIO_OK) goto fallback;
    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setChannelCount(builder, 2);
    AAudioStreamBuilder_setFormat(builder, format);
    /* Let Android choose the natural rate and callback length. */
    AAudioStreamBuilder_setDataCallback(builder, wd_on_data, (void *)(uintptr_t)id);
    AAudioStreamBuilder_setErrorCallback(builder, wd_on_error, (void *)(uintptr_t)id);
    rc = AAudioStreamBuilder_openStream(builder, &stream);
    AAudioStreamBuilder_delete(builder);
    if (rc != AAUDIO_OK) {
        stream = NULL;
        goto fallback;
    }
    rate = AAudioStream_getSampleRate(stream);
    perf = AAudioStream_getPerformanceMode(stream);
    burst = AAudioStream_getFramesPerBurst(stream);
    if (perf != AAUDIO_PERFORMANCE_MODE_LOW_LATENCY || rate != 48000 ||
        AAudioStream_getChannelCount(stream) != 2 || AAudioStream_getFormat(stream) != format ||
        burst < 32 || burst > 1024 || (u->sink && rate != (int32_t)u->ss.rate)) {
        rc = AAUDIO_ERROR_UNAVAILABLE;
        goto fallback;
    }
    rc = AAudioStream_setBufferSizeInFrames(stream, 2 * burst);
    size = AAudioStream_getBufferSizeInFrames(stream);
    if (rc <= 0 || size < burst || size > 4 * burst || wd_fault(id)) {
        if (rc > 0) rc = AAUDIO_ERROR_UNAVAILABLE;
        goto fallback;
    }

    u->ss.rate = (uint32_t)rate;
    if (!u->frames) u->frames = burst;
    u->buffer_frames = size;
    u->wd_burst = (uint32_t)burst;
    u->wd_id = id;
    u->wd_used = true;
    u->stream = stream;
    u->interval = PA_CLAMP((pa_usec_t)PA_MIN(u->frames, burst) * PA_USEC_PER_SEC /
                        (2u * u->ss.rate), (pa_usec_t)750, (pa_usec_t)6000);
    pa_log_notice("WD-Audio callback id=%u rate=%d mode=%d burst=%d buffer=%d", id, rate, perf, burst, size);
    return AAUDIO_OK;

fallback:
    if (id) {
        wd_seal(id);
        if (stream) AAudioStream_close(stream);
        wd_retire(id);
    }
    u->wd_enabled = false;
    pa_log_notice("WD-Audio synchronous fallback rc=%d rate=%d mode=%d burst=%d buffer=%d sink_rate=%u",
                  rc, rate, perf, burst, size, u->ss.rate);
    return open_sync_stream(u);
}

/* A single Pulse worker produces at most one memchunk per call. It owns
 * rendering, format conversion, software volume and all memblock references. */
static bool wd_render(struct userdata *u, uint32_t frames, bool priming) {
    pa_memchunk *block = &u->pending;
    if (!block->memblock)
        pa_sink_render(u->sink, frames * u->frame_size, block);
    pa_assert(block->length && block->length % u->frame_size == 0);
    const unsigned char *src = pa_memblock_acquire(block->memblock);
    bool ok = wd_write_pcm(u->wd_id, src + block->index, (uint32_t)(block->length / u->frame_size));
    pa_memblock_release(block->memblock);
    if (ok && !priming) drop_pending(u);
    return ok;
}
static int wd_pump(struct userdata *u) {
    int rc = wd_fault(u->wd_id);
    if (rc) return rc;
    aaudio_stream_state_t state = AAudioStream_getState(u->stream);
    if (state == AAUDIO_STREAM_STATE_DISCONNECTED) return AAUDIO_ERROR_DISCONNECTED;
    if (!u->started) {
        if (u->sink->thread_info.state != PA_SINK_RUNNING) return AAUDIO_OK;
        if (!wd_render(u, (uint32_t)u->frames, true)) return AAUDIO_ERROR_OUT_OF_RANGE;
        atomic_store_explicit(&wd_slot_for(u->wd_id)->active, 1, memory_order_relaxed);
        rc = AAudioStream_requestStart(u->stream);
        if (rc != AAUDIO_OK) return rc;
        u->started = true;
        u->wd_last_calls = 0;
        u->wd_watch = pa_rtclock_now() + 400 * PA_USEC_PER_MSEC;
        drop_pending(u);
    } else if (state == AAUDIO_STREAM_STATE_STOPPED || state == AAUDIO_STREAM_STATE_CLOSED)
        return AAUDIO_ERROR_INVALID_STATE;
    if (u->sink->thread_info.state != PA_SINK_RUNNING) return AAUDIO_OK;
    struct wd_slot *s = wd_slot_for(u->wd_id);
    uint64_t calls = atomic_load_explicit(&s->calls, memory_order_acquire);
    pa_usec_t now = pa_rtclock_now();
    if (calls != u->wd_last_calls) {
        u->wd_last_calls = calls;
        u->wd_watch = now + 400 * PA_USEC_PER_MSEC;
        if (calls >= 64) u->wd_lost = 0;
    } else if (now >= u->wd_watch)
        return AAUDIO_ERROR_TIMEOUT;
    uint32_t observed = atomic_load_explicit(&s->max_frames, memory_order_relaxed);
    if (observed > WD_FRAMES / 2) return AAUDIO_ERROR_OUT_OF_RANGE;
    uint32_t target = PA_MIN(WD_FRAMES, 2u * PA_MAX(u->wd_burst, observed));
    for (unsigned i = 0; i < 4; ++i) {
        uint32_t n = wd_queued(u->wd_id);
        if (n >= target) break;
        if (!wd_render(u, PA_MIN(target-n, (uint32_t)u->frames), false))
            return AAUDIO_ERROR_OUT_OF_RANGE;
    }
    return AAUDIO_OK;
}

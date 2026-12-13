/***
  This file is part of PulseAudio.

  Copyright 2004-2008 Lennart Poettering

  PulseAudio is free software; you can redistribute it and/or modify
  it under the terms of the GNU Lesser General Public License as published
  by the Free Software Foundation; either version 2.1 of the License,
  or (at your option) any later version.

  PulseAudio is distributed in the hope that it will be useful, but
  WITHOUT ANY WARRANTY; without even the implied warranty of
  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
  General Public License for more details.

  You should have received a copy of the GNU Lesser General Public License
  along with PulseAudio; if not, see <http://www.gnu.org/licenses/>.
***/

/* Based on Tom Yan and BrunoSX's Winlator AAudio sink (77c8a721).
 * WinDeck changes, 2026-12-13, LGPL-2.1-or-later.
 * One Pulse I/O worker owns the active stream. Never wait for a Pulse queue
 * inside an Android callback. Keep unwritten PCM across short writes and
 * route loss. Join the worker before freeing the queue or unloading code. */
/* WinDeck AudioFast, 2026-12-13. Optional native-rate callback selection.
 * The original 44.1 kHz-capable shared write path remains the default. */
#include <config.h>
#include <stdlib.h>
#include "wd_ring.h"
#include <math.h>
#include <aaudio/AAudio.h>
#include <pulse/rtclock.h>
#include <pulse/timeval.h>
#include <pulsecore/i18n.h>
#include <pulsecore/module.h>
#include <pulsecore/sink.h>
#include <pulsecore/sink-input.h>
#include <pulsecore/thread.h>
#include <pulsecore/modargs.h>

PA_MODULE_AUTHOR("Tom Yan, BrunoSX, WinDeck contributors");
PA_MODULE_DESCRIPTION("Winlator AAudio sink");
PA_MODULE_VERSION(PACKAGE_VERSION);
PA_MODULE_LOAD_ONCE(false);
PA_MODULE_USAGE("sink_name=<name> sink_properties=<properties> rate=<sampling rate> "
                "volume=<output volume> performance_mode=<0 normal, 1 low latency, 2 power saving>");

#define DEFAULT_SINK_NAME "AAudioSink"
#define RETRY_US (250 * PA_USEC_PER_MSEC)
#define IDLE_US  (250 * PA_USEC_PER_MSEC)

struct userdata {
    pa_core *core;
    pa_module *module;
    pa_sink *sink;
    pa_thread *thread;
    pa_thread_mq thread_mq;
    pa_rtpoll *rtpoll;
    bool mq_ready, started;
    AAudioStream *stream;
    pa_sample_spec ss;
    int32_t performance_mode, frames, buffer_frames;
    size_t frame_size;
    pa_memchunk pending;
    pa_usec_t interval, idle_until, retry_at;
    unsigned failures;
    bool wd_selected, wd_enabled, wd_used, wd_moving;
    uint32_t wd_taken;
    uint32_t wd_id, wd_burst, wd_lost;
    uint64_t wd_last_calls;
    pa_usec_t wd_watch;
};

static const char *const valid_modargs[] = {
    "sink_name", "sink_properties", "rate", "volume", "performance_mode", NULL
};

static void drop_pending(struct userdata *u) {
    if (u->pending.memblock)
        pa_memblock_unref(u->pending.memblock);
    pa_memchunk_reset(&u->pending);
}

static void close_sync_stream(struct userdata *u) {
    if (!u->stream)
        return;
    if (u->started)
        AAudioStream_requestStop(u->stream);
    AAudioStream_close(u->stream);
    u->stream = NULL;
    u->started = false;
}

static int open_sync_stream(struct userdata *u) {
    AAudioStreamBuilder *builder = NULL;
    AAudioStream *stream = NULL;
    aaudio_format_t format = u->ss.format == PA_SAMPLE_FLOAT32LE ?
        AAUDIO_FORMAT_PCM_FLOAT : AAUDIO_FORMAT_PCM_I16;
    int32_t burst, buffer;
    aaudio_result_t r = AAudio_createStreamBuilder(&builder);
    if (r != AAUDIO_OK)
        return r;

    AAudioStreamBuilder_setPerformanceMode(builder, u->performance_mode);
    AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setFormat(builder, format);
    AAudioStreamBuilder_setSampleRate(builder, (int32_t)u->ss.rate);
    AAudioStreamBuilder_setChannelCount(builder, u->ss.channels);
    r = AAudioStreamBuilder_openStream(builder, &stream);
    AAudioStreamBuilder_delete(builder);
    if (r != AAUDIO_OK)
        return r;
    if (AAudioStream_getFormat(stream) != format ||
        AAudioStream_getSampleRate(stream) != (int32_t)u->ss.rate ||
        AAudioStream_getChannelCount(stream) != u->ss.channels) {
        AAudioStream_close(stream);
        return AAUDIO_ERROR_INVALID_FORMAT;
    }

    burst = PA_CLAMP(AAudioStream_getFramesPerBurst(stream), 64, 1024);
    /* Three bursts tolerate timer jitter. Respect smaller hardware buffers.
     * The public max_request remains fixed even if a new route changes burst. */
    AAudioStream_setBufferSizeInFrames(stream, burst * 3);
    buffer = AAudioStream_getBufferSizeInFrames(stream);
    if (!u->frames)
        u->frames = burst;
    u->buffer_frames = buffer > 0 ? buffer : burst * 3;
    u->interval = PA_CLAMP((pa_usec_t) PA_MIN(burst, u->frames) * PA_USEC_PER_SEC /
                           u->ss.rate * 2 / 3, (pa_usec_t) 1000, (pa_usec_t) 10000);
    u->stream = stream;
    return AAUDIO_OK;
}

#include "wd_callback.inc"

static int sink_process_msg(pa_msgobject *o, int code, void *data,
                            int64_t offset, pa_memchunk *chunk) {
    struct userdata *u = PA_SINK(o)->userdata;
    if (code == PA_SINK_MESSAGE_GET_LATENCY) {
        /* Pulse 13 asks the sink for latency again inside START_MOVE.
         * Only the detached software prefix can be claimed back. */
        if (u->wd_moving) {
            *((int64_t*)data) = ((int64_t)u->wd_taken * PA_USEC_PER_SEC + u->ss.rate - 1) / u->ss.rate;
            return 0;
        }
        int64_t frames = 0;
        if (u->started) {
            int64_t written = AAudioStream_getFramesWritten(u->stream);
            int64_t played = AAudioStream_getFramesRead(u->stream);
            if (written >= 0 && played >= 0 && written >= played)
                frames = PA_MIN(written - played, (int64_t)u->buffer_frames);
        }
        if (u->wd_id) frames += wd_ready(u->wd_id, NULL);
        frames += (int64_t)(u->pending.length / u->frame_size);
        *((int64_t*)data) = frames * PA_USEC_PER_SEC / u->ss.rate;
        return 0;
    }
    if (u->wd_selected && ((code == PA_SINK_MESSAGE_START_MOVE && !u->sink->thread_info.soft_muted) ||
                            code == PA_SINK_MESSAGE_FINISH_MOVE) &&
        PA_SINK_INPUT(data)->thread_info.state != PA_SINK_INPUT_CORKED) {
        /* Either side may have lost callback admission. Rewind only unread
         * software frames from the origin. Priming silence and other inputs
         * at the destination contain no frames from this incoming stream. */
        u->wd_taken = 0;
        if (code == PA_SINK_MESSAGE_START_MOVE) {
            if (u->wd_id) u->wd_taken = wd_take_unread(u->wd_id);
            if (u->pending.memblock) {
                u->wd_taken += (uint32_t)(u->pending.length / u->frame_size);
                drop_pending(u);
            }
        }
        u->wd_moving = true;
        int result = pa_sink_process_msg(o, code, data, offset, chunk);
        u->wd_moving = false;
        /* Unread mixed frames also belonged to the remaining inputs.
         * Let their bounded Pulse queues render those frames again. */
        if (result >= 0 && u->wd_taken && pa_hashmap_size(u->sink->thread_info.inputs))
            pa_sink_process_rewind(u->sink, u->wd_taken * u->frame_size);
        return result;
    }
    int result = pa_sink_process_msg(o, code, data, offset, chunk);
    if (u->wd_used && code == PA_SINK_MESSAGE_SET_MUTE && u->sink->thread_info.soft_muted) {
        if (u->wd_id) wd_flush(u->wd_id);
        drop_pending(u);
    }
    return result;
}

static int set_state(pa_sink *s, pa_sink_state_t next, pa_suspend_cause_t cause) {
    struct userdata *u = s->userdata;
    if (u->wd_id)
        atomic_store_explicit(&wd_slot_for(u->wd_id)->active, next == PA_SINK_RUNNING, memory_order_relaxed);
    if (!PA_SINK_IS_OPENED(next)) {
        close_stream(u);
        drop_pending(u);
        u->retry_at = u->idle_until = 0;
    } else if (next == PA_SINK_IDLE && s->thread_info.state == PA_SINK_RUNNING)
        u->idle_until = pa_rtclock_now() + IDLE_US;
    return 0;
}

/* Called exclusively by the I/O worker, with a finite write budget so
 * control messages (including shutdown) are never starved by PCM. */
static int output(struct userdata *u) {
    int rc;
    if (!u->stream && (rc = open_stream(u)) != AAUDIO_OK)
        return rc;
    if (u->wd_id) {
        rc = wd_pump(u);
        if (rc == AAUDIO_OK) return rc;
        bool retry = u->started && rc == AAUDIO_ERROR_DISCONNECTED && ++u->wd_lost <= 2;
        wd_close(u, u->sink->thread_info.state == PA_SINK_RUNNING &&
                    !u->sink->thread_info.soft_muted);
        if (retry) return rc;
        pa_log_notice("WD-Audio worker fallback rc=%d rate=%u", rc, u->ss.rate);
        u->wd_enabled = false;
        if ((rc = open_sync_stream(u)) != AAUDIO_OK) return rc;
    }
    if (AAudioStream_getState(u->stream) == AAUDIO_STREAM_STATE_DISCONNECTED)
        return AAUDIO_ERROR_DISCONNECTED;
    if (!u->started) {
        if ((rc = AAudioStream_requestStart(u->stream)) != AAUDIO_OK)
            return rc;
        u->started = true;
    }

    for (unsigned i = 0; i < 4; ++i) {
        pa_memchunk *chunk = &u->pending;
        if (!chunk->memblock) {
            if (u->sink->thread_info.state != PA_SINK_RUNNING)
                break;
            pa_sink_render(u->sink, u->frames * u->frame_size, chunk);
        }
        pa_assert(chunk->length > 0 && chunk->length % u->frame_size == 0);
        int32_t frames = (int32_t)(chunk->length / u->frame_size);
        const uint8_t *data = pa_memblock_acquire(chunk->memblock);
        int32_t n = AAudioStream_write(u->stream, data + chunk->index, frames, 0);
        pa_memblock_release(chunk->memblock);
        if (n < 0)
            return n;
        if (n > frames)
            return AAUDIO_ERROR_OUT_OF_RANGE;
        chunk->index += n * u->frame_size;
        chunk->length -= n * u->frame_size;
        if (!chunk->length)
            drop_pending(u);
        if (n < frames)
            break;
    }
    return AAUDIO_OK;
}

static void thread_func(void *userdata) {
    struct userdata *u = userdata;
    pa_thread_mq_install(&u->thread_mq);
    for (;;) {
        int rc;
        if (PA_UNLIKELY(u->sink->thread_info.rewind_requested))
            pa_sink_process_rewind(u->sink, 0);
        pa_usec_t now = pa_rtclock_now();
        pa_sink_state_t state = u->sink->thread_info.state;
        if (state == PA_SINK_RUNNING ||
            (state == PA_SINK_IDLE && u->started && now < u->idle_until)) {
            if (now < u->retry_at)
                pa_rtpoll_set_timer_absolute(u->rtpoll, u->retry_at);
            else if ((rc = output(u)) != AAUDIO_OK) {
                if (++u->failures == 1 || u->failures % 20 == 0)
                    pa_log_warn("AAudio output failed (%d), retrying.", rc);
                close_stream(u);
                u->retry_at = pa_rtclock_now() + RETRY_US;
                pa_rtpoll_set_timer_absolute(u->rtpoll, u->retry_at);
            } else {
                u->failures = 0;
                pa_rtpoll_set_timer_relative(u->rtpoll,
                    state == PA_SINK_IDLE && !u->pending.memblock ? 20000 : u->interval);
            }
        } else {
            if (state == PA_SINK_IDLE) {
                if (u->started)
                    close_stream(u);
                drop_pending(u);
            }
            pa_rtpoll_set_timer_disabled(u->rtpoll);
        }
        rc = pa_rtpoll_run(u->rtpoll);
        if (rc < 0) {
            pa_asyncmsgq_post(u->thread_mq.outq, PA_MSGOBJECT(u->core),
                              PA_CORE_MESSAGE_UNLOAD_MODULE, u->module, 0, NULL, NULL);
            pa_asyncmsgq_wait_for(u->thread_mq.inq, PA_MESSAGE_SHUTDOWN);
        }
        if (rc <= 0)
            break;
    }
    close_stream(u);
    drop_pending(u);
}

void pa__done(pa_module *m) {
    struct userdata *u = m->userdata;
    if (!u)
        return;
    m->userdata = NULL;
    if (u->sink)
        pa_sink_unlink(u->sink);
    if (u->thread) {
        pa_asyncmsgq_send(u->thread_mq.inq, NULL, PA_MESSAGE_SHUTDOWN, NULL, 0, NULL);
        pa_thread_free(u->thread);
    }
    close_stream(u);
    drop_pending(u);
    if (u->mq_ready)
        pa_thread_mq_done(&u->thread_mq);
    if (u->sink)
        pa_sink_unref(u->sink);
    if (u->rtpoll)
        pa_rtpoll_free(u->rtpoll);
    pa_xfree(u);
}

int pa__init(pa_module *m) {
    struct userdata *u;
    pa_modargs *ma = pa_modargs_new(m->argument, valid_modargs);
    pa_channel_map map;
    pa_sink_new_data data;
    int32_t mode = 1;
    int rc;
    double volume = 1.0;
    if (!ma)
        return -1;
    m->userdata = u = pa_xnew0(struct userdata, 1);
    u->core = m->core;
    u->module = m;
    u->rtpoll = pa_rtpoll_new();
    if (pa_thread_mq_init(&u->thread_mq, u->core->mainloop, u->rtpoll) < 0)
        goto error;
    u->mq_ready = true;
    u->ss = m->core->default_sample_spec;
    map = m->core->default_channel_map;
    if (pa_modargs_get_sample_spec_and_channel_map(ma, &u->ss, &map, PA_CHANNEL_MAP_DEFAULT) < 0 ||
        pa_modargs_get_value_double(ma, "volume", &volume) < 0 ||
        pa_modargs_get_value_s32(ma, "performance_mode", &mode) < 0 ||
        !isfinite(volume) || volume < 0 || volume > (double)PA_VOLUME_MAX / PA_VOLUME_NORM ||
        mode < 0 || mode > 2)
        goto error;

    u->ss.channels = 2;
    pa_channel_map_init_stereo(&map);
    u->ss.format = (u->ss.format == PA_SAMPLE_FLOAT32LE || u->ss.format == PA_SAMPLE_FLOAT32BE)
                    ? PA_SAMPLE_FLOAT32LE : PA_SAMPLE_S16LE;
    u->frame_size = pa_frame_size(&u->ss);
    u->performance_mode = mode == 1 ? AAUDIO_PERFORMANCE_MODE_LOW_LATENCY :
                          mode == 2 ? AAUDIO_PERFORMANCE_MODE_POWER_SAVING : AAUDIO_PERFORMANCE_MODE_NONE;
    const char *preference = getenv("WINDECK_AAUDIO_MODE");
    u->wd_enabled = preference && strcmp(preference, "callback48") == 0 &&
                    mode == 1 && (!pa_modargs_get_value(ma, "rate", NULL) || u->ss.rate == 48000);
    u->wd_selected = u->wd_enabled;
    if ((rc = open_stream(u)) != AAUDIO_OK) {
        pa_log("Failed to open AAudio output (%d).", rc);
        goto error;
    }

    pa_sink_new_data_init(&data);
    data.driver = __FILE__;
    data.module = m;
    pa_sink_new_data_set_name(&data, pa_modargs_get_value(ma, "sink_name", DEFAULT_SINK_NAME));
    pa_sink_new_data_set_sample_spec(&data, &u->ss);
    pa_sink_new_data_set_alternate_sample_rate(&data, u->ss.rate);
    pa_sink_new_data_set_channel_map(&data, &map);
    /* The unmodified JNI bridge moves live inputs BEFORE setting volume.
     * Carry the previous default's gain into an opt-in replacement so the
     * very first render cannot briefly run at unity. Explicit args win. */
    pa_sink *previous = m->core->default_sink;
    if (preference && strcmp(preference, "callback48") == 0 &&
        !pa_modargs_get_value(ma, "volume", NULL) && previous &&
        previous->parent.process_msg == sink_process_msg &&
        pa_cvolume_compatible(&previous->reference_volume, &u->ss)) {
        pa_sink_new_data_set_volume(&data, &previous->reference_volume);
        pa_sink_new_data_set_muted(&data, previous->muted);
    } else if (volume != 1.0) {
        pa_cvolume cv;
        pa_cvolume_set(&cv, 2, (pa_volume_t)(volume * PA_VOLUME_NORM));
        pa_sink_new_data_set_volume(&data, &cv);
    }
    pa_proplist_sets(data.proplist, PA_PROP_DEVICE_DESCRIPTION, _("AAudio Output"));
    pa_proplist_sets(data.proplist, PA_PROP_DEVICE_CLASS, "abstract");
    if (pa_modargs_get_proplist(ma, "sink_properties", data.proplist, PA_UPDATE_REPLACE) < 0) {
        pa_sink_new_data_done(&data);
        goto error;
    }
    u->sink = pa_sink_new(m->core, &data, PA_SINK_LATENCY);
    pa_sink_new_data_done(&data);
    if (!u->sink)
        goto error;
    u->sink->parent.process_msg = sink_process_msg;
    u->sink->set_state_in_io_thread = set_state;
    u->sink->userdata = u;
    pa_sink_set_asyncmsgq(u->sink, u->thread_mq.inq);
    pa_sink_set_rtpoll(u->sink, u->rtpoll);
    /* Reserve at most a ring of history per sink input for grouped moves. */
    pa_sink_set_max_rewind(u->sink, u->wd_selected ? WD_FRAMES * u->frame_size : 0);
    pa_sink_set_max_request(u->sink, u->frames * u->frame_size);
    pa_sink_set_fixed_latency(u->sink, (pa_usec_t)u->buffer_frames * PA_USEC_PER_SEC / u->ss.rate);
    if (!(u->thread = pa_thread_new("aaudio-sink", thread_func, u)))
        goto error;
    pa_sink_put(u->sink);
    pa_modargs_free(ma);
    return 0;

error:
    pa_modargs_free(ma);
    pa__done(m);
    return -1;
}

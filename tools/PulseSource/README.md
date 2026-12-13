# PulseAudio component sources

This directory carries the selected C sources and license notices associated
with the updated ARM64 PulseAudio components in this release. The local
`pulseaudio-module/module-aaudio-sink.c`, `wd_callback.inc` and `wd_ring.h`
are the modified AAudio sink sources. Other directories retain the selected
PulseAudio 13, libsndfile and libltdl source material. Test harnesses and
host build outputs are excluded.

The Android app also includes the rebuilt ARM64 shared objects and the
`pulseaudio.tzst` runtime payload. The corresponding application integration
is in `PulseAudioComponent.java`. Upstream and component licenses are under
`licenses/`; the original upstream build scripts are retained for reference.

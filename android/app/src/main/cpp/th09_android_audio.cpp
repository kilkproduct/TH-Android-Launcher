#define MA_NO_DEVICE_IO
#define MA_NO_RESOURCE_MANAGER
#define MA_NO_MP3
#define MA_NO_FLAC
#define MA_NO_ENCODING
#define MA_NO_THREADING
#include "third_party/stb_vorbis.h"
#define MINIAUDIO_IMPLEMENTATION
#include "third_party/miniaudio.h"

#include "AudioDevice.hpp"
#include "th09_android_paths.hpp"
#include "MusicCatalog.hpp"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <mutex>

namespace th09::sdl {
namespace {

u32 word(const u8* p) {
    u32 v;
    std::memcpy(&v, p, 4);
    return v;
}

u16 short_word(const u8* p) {
    u16 v;
    std::memcpy(&v, p, 2);
    return v;
}

float volume(i32 db) {
    return std::pow(10.f, float(db) / 2000.f);
}

// Buffered streaming miniaudio data source that reads raw 44.1 kHz 16-bit
// stereo PCM from retail `thbgm.dat` using the exact `(offset, intro, total)`
// track geometry stored in `thbgm.fmt` inside `th09.dat`.
//
// Uses a 64 KiB read-ahead buffer (~0.37 s of stereo 16-bit 44.1 kHz PCM) so
// audio decoding issues one sequential file read every ~370 ms instead of
// seeking and reading flash storage on every tiny mixer slice.
struct ZwavStreamSource {
    static constexpr size_t kReadAheadBytes = 65536;

    ma_data_source_base base{};
    SDL_IOStream* file = nullptr;
    u64 base_offset = 0;
    u64 total_frames = 0;
    u64 cursor = 0;
    u32 channels = 2;
    u32 sample_rate = 44100;
    u32 frame_bytes = 4;

    std::vector<u8> buffer;
    u64 buf_start_byte = 0;
    size_t buf_len = 0;
    u64 file_pos = ~u64(0);

    bool refill(u64 byte_pos, u64 remaining_track_bytes) {
        if (!file || remaining_track_bytes < frame_bytes) {
            buf_len = 0;
            return false;
        }
        if (file_pos != byte_pos) {
            if (SDL_SeekIO(file, Sint64(byte_pos), SDL_IO_SEEK_SET) < 0) {
                file_pos = ~u64(0);
                buf_len = 0;
                return false;
            }
            file_pos = byte_pos;
        }
        const size_t want = size_t(std::min<u64>(kReadAheadBytes, remaining_track_bytes));
        const size_t aligned_want = (want / frame_bytes) * frame_bytes;
        if (aligned_want == 0) {
            buf_len = 0;
            return false;
        }
        if (buffer.size() < aligned_want) {
            buffer.resize(aligned_want);
        }
        const size_t got = SDL_ReadIO(file, buffer.data(), aligned_want);
        file_pos += got;
        buf_start_byte = byte_pos;
        buf_len = (got / frame_bytes) * frame_bytes;
        return buf_len >= frame_bytes;
    }

    static ma_result on_read(ma_data_source* ds, void* out, ma_uint64 frames, ma_uint64* read_out) {
        auto* self = reinterpret_cast<ZwavStreamSource*>(ds);
        if (read_out) *read_out = 0;
        if (!self || !self->file || !out || frames == 0) return MA_SUCCESS;
        if (self->cursor >= self->total_frames) return MA_AT_END;

        const ma_uint64 to_read = std::min<ma_uint64>(frames, self->total_frames - self->cursor);
        u8* dst = static_cast<u8*>(out);
        ma_uint64 done = 0;

        while (done < to_read) {
            const u64 byte_pos = self->base_offset + self->cursor * self->frame_bytes;
            if (byte_pos < self->buf_start_byte || byte_pos >= self->buf_start_byte + self->buf_len) {
                const u64 remaining_bytes = (self->total_frames - self->cursor) * self->frame_bytes;
                if (!self->refill(byte_pos, remaining_bytes)) {
                    break;
                }
            }
            const size_t buf_offset = size_t(byte_pos - self->buf_start_byte);
            const ma_uint64 avail_frames = (self->buf_len - buf_offset) / self->frame_bytes;
            if (avail_frames == 0) break;

            const ma_uint64 copy_frames = std::min<ma_uint64>(to_read - done, avail_frames);
            const size_t copy_bytes = size_t(copy_frames * self->frame_bytes);
            std::memcpy(dst, self->buffer.data() + buf_offset, copy_bytes);
            dst += copy_bytes;
            self->cursor += copy_frames;
            done += copy_frames;
        }

        if (read_out) *read_out = done;
        return done > 0 ? MA_SUCCESS : MA_AT_END;
    }

    static ma_result on_seek(ma_data_source* ds, ma_uint64 frame_index) {
        auto* self = reinterpret_cast<ZwavStreamSource*>(ds);
        if (!self) return MA_INVALID_ARGS;
        self->cursor = std::min<u64>(frame_index, self->total_frames);
        return MA_SUCCESS;
    }

    static ma_result on_get_data_format(
        ma_data_source* ds,
        ma_format* format,
        ma_uint32* channels,
        ma_uint32* sample_rate,
        ma_channel*,
        size_t) {
        auto* self = reinterpret_cast<ZwavStreamSource*>(ds);
        if (!self) return MA_INVALID_ARGS;
        if (format) *format = ma_format_s16;
        if (channels) *channels = self->channels;
        if (sample_rate) *sample_rate = self->sample_rate;
        return MA_SUCCESS;
    }

    static ma_result on_get_cursor(ma_data_source* ds, ma_uint64* cursor) {
        auto* self = reinterpret_cast<ZwavStreamSource*>(ds);
        if (!self || !cursor) return MA_INVALID_ARGS;
        *cursor = self->cursor;
        return MA_SUCCESS;
    }

    static ma_result on_get_length(ma_data_source* ds, ma_uint64* length) {
        auto* self = reinterpret_cast<ZwavStreamSource*>(ds);
        if (!self || !length) return MA_INVALID_ARGS;
        *length = self->total_frames;
        return MA_SUCCESS;
    }

    static const ma_data_source_vtable* vtable() {
        static const ma_data_source_vtable vt{
            on_read,
            on_seek,
            on_get_data_format,
            on_get_cursor,
            on_get_length,
            nullptr,
            0,
        };
        return &vt;
    }

    bool init(const std::string& path, u32 offset, u32 total_bytes, u32 ch, u32 rate, u32 align) {
        if (!align || !ch || !rate || total_bytes < align) return false;
        file = SDL_IOFromFile(path.c_str(), "rb");
        if (!file) return false;
        const Sint64 size = SDL_GetIOSize(file);
        if (size <= 0 || u64(offset) + u64(total_bytes) > u64(size)) {
            SDL_CloseIO(file);
            file = nullptr;
            return false;
        }
        base_offset = offset;
        total_frames = total_bytes / align;
        cursor = 0;
        channels = ch;
        sample_rate = rate;
        frame_bytes = align;
        buf_start_byte = 0;
        buf_len = 0;
        file_pos = ~u64(0);
        ma_data_source_config cfg = ma_data_source_config_init();
        cfg.vtable = vtable();
        if (ma_data_source_init(&cfg, &base) != MA_SUCCESS) {
            SDL_CloseIO(file);
            file = nullptr;
            return false;
        }
        return true;
    }

    ~ZwavStreamSource() {
        if (file) {
            ma_data_source_uninit(&base);
            SDL_CloseIO(file);
            file = nullptr;
        }
    }
};

} // namespace

struct AudioDevice::Impl {
    struct Voice {
        ma_decoder decoder{};
        std::unique_ptr<ZwavStreamSource> zwav;
        ma_sound sound{};
        bool decoded = false;
        bool attached = false;
        ~Voice() {
            if (attached) ma_sound_uninit(&sound);
            if (decoded) ma_decoder_uninit(&decoder);
            zwav.reset();
        }
    };

    mutable std::mutex mutex;
    ma_engine engine{};
    SDL_AudioStream* stream = nullptr;
    bool engine_ready = false;
    bool ready = false;
    bool suspended = false;
    bool music_paused = false;
    std::array<std::unique_ptr<Voice>, 54> sounds;
    std::array<std::vector<u8>, 39> samples;
    std::unique_ptr<Voice> music;
    std::vector<u8> formats;
    i32 track = -1;
    i32 fade = 0;
    i32 fade_total = 0;
    mutable u32 stats[8]{};

    ~Impl() {
        // Destroy the SDL audio stream first so the audio thread stops invoking
        // audio_callback before any miniaudio sounds or engine state are freed.
        if (stream) {
            SDL_DestroyAudioStream(stream);
            stream = nullptr;
        }
        std::lock_guard<std::mutex> lock(mutex);
        ready = false;
        music.reset();
        for (auto& sound : sounds) sound.reset();
        if (engine_ready) {
            ma_engine_uninit(&engine);
            engine_ready = false;
        }
    }

    // Runs on SDL3's audio thread so audio mixing and buffered BGM reads never
    // stall the main render/simulation loop.
    static void SDLCALL audio_callback(
        void* userdata,
        SDL_AudioStream* stream,
        int additional_amount,
        int /*total_amount*/) {
        auto* a = static_cast<Impl*>(userdata);
        if (!a || !stream || additional_amount <= 0) return;

        int remaining_frames = (additional_amount + 7) / 8;
        float pcm[1024 * 2];
        while (remaining_frames > 0) {
            const int chunk = std::min(remaining_frames, 1024);
            ma_uint64 read_frames = 0;
            {
                std::lock_guard<std::mutex> lock(a->mutex);
                if (!a->ready || !a->engine_ready) {
                    std::memset(pcm, 0, size_t(chunk) * 2 * sizeof(float));
                    read_frames = ma_uint64(chunk);
                } else if (ma_engine_read_pcm_frames(
                               &a->engine, pcm, ma_uint64(chunk), &read_frames) != MA_SUCCESS) {
                    a->stats[3] = 1;
                    return;
                } else {
                    ++a->stats[1];
                    a->stats[2] += u32(read_frames);
                }
            }
            if (read_frames == 0) break;
            for (ma_uint64 i = 0; i < read_frames * 2; ++i) {
                pcm[i] = std::clamp(pcm[i], -1.f, 1.f);
            }
            if (!SDL_PutAudioStreamData(stream, pcm, int(read_frames * 8))) {
                std::lock_guard<std::mutex> lock(a->mutex);
                a->stats[3] = 2;
                return;
            }
            remaining_frames -= int(read_frames);
        }
    }

    bool attach_decoder_locked(Voice& v) {
        if (ma_sound_init_from_data_source(
                &engine, &v.decoder, MA_SOUND_FLAG_NO_SPATIALIZATION, nullptr, &v.sound) != MA_SUCCESS) {
            return false;
        }
        v.attached = true;
        return true;
    }

    bool attach_zwav_locked(Voice& v) {
        if (!v.zwav) return false;
        if (ma_sound_init_from_data_source(
                &engine, &v.zwav->base, MA_SOUND_FLAG_NO_SPATIALIZATION, nullptr, &v.sound) != MA_SUCCESS) {
            return false;
        }
        v.attached = true;
        return true;
    }

    Voice* voice_locked(u32 n) {
        return n && n <= sounds.size() ? sounds[n - 1].get() : nullptr;
    }

    void refresh_volume_locked(bool music_enabled, i32 music_volume) {
        if (music) {
            ma_sound_set_volume(
                &music->sound,
                music_enabled
                    ? volume(SoundEffects::adjusted_volume(
                          fade && fade_total ? fade * 5000 / fade_total - 5000 : 0, music_volume, true))
                    : 0.f);
        }
    }
};

AudioDevice::AudioDevice() : impl(std::make_unique<Impl>()) {}
AudioDevice::~AudioDevice() = default;

bool AudioDevice::initialize(ResourceReader& resources) {
    if (impl->ready) return true;
    if (impl->engine_ready) impl = std::make_unique<Impl>();
    auto& a = *impl;

    auto engine_cfg = ma_engine_config_init();
    engine_cfg.noDevice = MA_TRUE;
    engine_cfg.channels = 2;
    engine_cfg.sampleRate = 44100;
    engine_cfg.defaultVolumeSmoothTimeInPCMFrames = 0;
    if (ma_engine_init(&engine_cfg, &a.engine) != MA_SUCCESS) {
        error = "Unable to initialize audio mixer";
        return false;
    }
    a.engine_ready = true;

    for (u32 n = 0; n < a.samples.size(); ++n) {
        if (!resources.read(sound_samples[n], a.samples[n])) {
            error = std::string("Missing sound: ") + sound_samples[n];
            return false;
        }
    }
    for (u32 n = 0; n < a.sounds.size(); ++n) {
        auto voice = std::make_unique<Impl::Voice>();
        const auto& bytes = a.samples[sound_definitions[n].sample];
        auto config = ma_decoder_config_init(ma_format_f32, 2, 44100);
        if (ma_decoder_init_memory(bytes.data(), bytes.size(), &config, &voice->decoder) != MA_SUCCESS) {
            error = "Invalid TH09 WAV sample";
            return false;
        }
        voice->decoded = true;
        if (!a.attach_decoder_locked(*voice)) {
            error = "Unable to attach sound voice";
            return false;
        }
        effects.buffers[n] = n + 1;
        a.sounds[n] = std::move(voice);
    }

    if (!resources.read("thbgm.fmt", a.formats)) {
        error = "Missing TH09 music layout";
        return false;
    }

    a.ready = true;
    a.suspended = false;

    SDL_SetHint(SDL_HINT_AUDIO_DEVICE_SAMPLE_FRAMES, "1024");
    const SDL_AudioSpec spec{SDL_AUDIO_F32, 2, 44100};
    if (SDL_InitSubSystem(SDL_INIT_AUDIO)) {
        a.stream = SDL_OpenAudioDeviceStream(
            SDL_AUDIO_DEVICE_DEFAULT_PLAYBACK, &spec, &Impl::audio_callback, &a);
    }
    if (!a.stream) {
        a.ready = false;
        error = SDL_GetError();
        return false;
    }
    SDL_ResumeAudioStreamDevice(a.stream);
    error.clear();
    return true;
}

bool AudioDevice::music(i32 track) {
    auto& a = *impl;
    if (!a.ready) return false;
    if (track < 0) {
        std::lock_guard<std::mutex> lock(a.mutex);
        if (a.music) ma_sound_stop(&a.music->sound);
        a.track = -1;
        return true;
    }
    const char* stem = nullptr;
    for (const auto& t : music_tracks) {
        if (t.cue == track) {
            stem = t.file;
            break;
        }
    }
    if (!stem) {
        error = "Unknown TH09 music cue";
        return false;
    }
    const auto filename = std::string(stem) + ".wav";
    const u8* format = nullptr;
    for (u32 n = 0; n + 52 <= a.formats.size(); n += 52) {
        if (std::strncmp(reinterpret_cast<const char*>(a.formats.data() + n), filename.c_str(), 16) == 0) {
            format = a.formats.data() + n;
            break;
        }
    }
    if (!format) {
        error = "Music layout entry not found";
        return false;
    }

    {
        std::lock_guard<std::mutex> lock(a.mutex);
        if (a.track == track && a.music) {
            a.fade = 0;
            a.music_paused = false;
            ma_sound_seek_to_pcm_frame(&a.music->sound, 0);
            ma_sound_set_volume(
                &a.music->sound,
                music_enabled ? volume(SoundEffects::adjusted_volume(0, music_volume, true)) : 0.f);
            ma_sound_start(&a.music->sound);
            return true;
        }
    }

    const u32 offset = word(format + 16);
    const u32 intro = word(format + 24);
    const u32 total = word(format + 28);
    const u32 channels = short_word(format + 34);
    const u32 rate = word(format + 36);
    const u32 align = short_word(format + 44);
    if (!align || !rate || !channels || intro >= total) {
        error = "Invalid music loop";
        return false;
    }

    // Open the next music stream outside the audio mutex so file I/O does not
    // block the audio thread.
    auto next = std::make_unique<Impl::Voice>();
    bool has_zwav = false;
    bool has_ogg = false;

    const std::string bgm_path = th09::android::data_path("thbgm.dat");
    auto zwav = std::make_unique<ZwavStreamSource>();
    if (zwav->init(bgm_path, offset, total, channels, rate, align)) {
        ma_data_source_set_loop_point_in_pcm_frames(&zwav->base, intro / align, total / align);
        next->zwav = std::move(zwav);
        has_zwav = true;
    } else {
        const std::string ogg_path =
            th09::android::data_path((std::string("music/") + stem + ".ogg").c_str());
        auto config = ma_decoder_config_init(ma_format_f32, channels, rate);
        if (ma_decoder_init_file(ogg_path.c_str(), &config, &next->decoder) == MA_SUCCESS) {
            next->decoded = true;
            ma_uint64 length = 0;
            if (ma_decoder_get_length_in_pcm_frames(&next->decoder, &length) == MA_SUCCESS &&
                length > intro / align) {
                const ma_uint64 loop_end = std::min<ma_uint64>(length, total / align);
                ma_data_source_set_loop_point_in_pcm_frames(&next->decoder, intro / align, loop_end);
                has_ogg = true;
            }
        }
    }

    std::lock_guard<std::mutex> lock(a.mutex);
    bool attached = false;
    if (has_zwav) {
        attached = a.attach_zwav_locked(*next);
    } else if (has_ogg) {
        attached = a.attach_decoder_locked(*next);
    }

    // Graceful silent fallback when `thbgm.dat` is not installed (matches TH06/TH07/TH08).
    if (!attached) {
        if (a.music) ma_sound_stop(&a.music->sound);
        a.music.reset();
        a.track = track;
        a.fade = 0;
        a.music_paused = false;
        return true;
    }

    ma_sound_set_looping(&next->sound, MA_TRUE);
    ma_sound_set_volume(
        &next->sound,
        music_enabled ? volume(SoundEffects::adjusted_volume(0, music_volume, true)) : 0.f);
    a.music = std::move(next);
    a.track = track;
    a.fade = 0;
    a.music_paused = false;
    ma_sound_start(&a.music->sound);
    return true;
}

bool AudioDevice::music_file(const char* name) {
    std::string file = name ? name : "";
    const auto slash = file.find_last_of("/\\");
    if (slash != std::string::npos) file.erase(0, slash + 1);
    const auto dot = file.find_last_of('.');
    if (dot != std::string::npos) file.erase(dot);
    for (const auto& track : music_tracks) {
        if (file == track.file) return music(track.cue);
    }
    error = "Unknown music filename: " + file;
    return false;
}

void AudioDevice::fade_music(i32 frames) {
    auto& a = *impl;
    std::lock_guard<std::mutex> lock(a.mutex);
    a.fade = a.fade_total = std::max(0, frames);
    if (!frames && a.music) ma_sound_stop(&a.music->sound);
}

void AudioDevice::pause_music(bool paused) {
    auto& a = *impl;
    std::lock_guard<std::mutex> lock(a.mutex);
    if (!a.music || a.music_paused == paused) return;
    a.music_paused = paused;
    if (paused) ma_sound_stop(&a.music->sound);
    else ma_sound_start(&a.music->sound);
}

void AudioDevice::refresh_volume() {
    auto& a = *impl;
    std::lock_guard<std::mutex> lock(a.mutex);
    a.refresh_volume_locked(music_enabled, music_volume);
}

void AudioDevice::update() {
    auto& a = *impl;
    effects.process();
    std::lock_guard<std::mutex> lock(a.mutex);
    if (a.music && a.fade && !a.music_paused) {
        --a.fade;
        if (!a.fade) ma_sound_stop(&a.music->sound);
    }
    a.refresh_volume_locked(music_enabled, music_volume);
}

void AudioDevice::pump() {
    // Audio frames are pulled asynchronously on SDL3's audio callback thread.
}

void AudioDevice::suspend(bool paused) {
    auto& a = *impl;
    if (a.suspended == paused) return;
    a.suspended = paused;
    if (a.stream) {
        if (paused) SDL_PauseAudioStreamDevice(a.stream);
        else SDL_ResumeAudioStreamDevice(a.stream);
    }
}

void AudioDevice::sound_stop(u32 n) {
    auto& a = *impl;
    std::lock_guard<std::mutex> lock(a.mutex);
    if (auto* v = a.voice_locked(n)) ma_sound_stop(&v->sound);
}

void AudioDevice::sound_position(u32 n, u32 frame) {
    auto& a = *impl;
    std::lock_guard<std::mutex> lock(a.mutex);
    if (auto* v = a.voice_locked(n)) ma_sound_seek_to_pcm_frame(&v->sound, frame);
}

void AudioDevice::sound_pan(u32 n, i32 value) {
    auto& a = *impl;
    std::lock_guard<std::mutex> lock(a.mutex);
    if (auto* v = a.voice_locked(n)) {
        ma_sound_set_pan_mode(&v->sound, ma_pan_mode_balance);
        ma_sound_set_pan(
            &v->sound,
            value >= 0 ? 1.f - std::pow(10.f, -float(value) / 2000.f)
                       : std::pow(10.f, float(value) / 2000.f) - 1.f);
    }
}

void AudioDevice::sound_volume(u32 n, i32 value) {
    auto& a = *impl;
    std::lock_guard<std::mutex> lock(a.mutex);
    if (auto* v = a.voice_locked(n)) ma_sound_set_volume(&v->sound, volume(value));
}

void AudioDevice::sound_play(u32 n) {
    auto& a = *impl;
    std::lock_guard<std::mutex> lock(a.mutex);
    if (auto* v = a.voice_locked(n)) ma_sound_start(&v->sound);
}

const u32* AudioDevice::statistics() const {
    auto& a = *impl;
    std::lock_guard<std::mutex> lock(a.mutex);
    a.stats[0] = a.ready;
    a.stats[4] = a.stream ? u32(std::max(0, SDL_GetAudioStreamQueued(a.stream)) / 8) : 0u;
    a.stats[5] = u32(a.track);
    a.stats[6] = u32(a.fade);
    a.stats[7] = a.music ? u32(std::round(ma_sound_get_volume(&a.music->sound) * 1000000.f)) : 0u;
    return a.stats;
}

} // namespace th09::sdl

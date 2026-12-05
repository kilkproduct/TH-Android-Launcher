#include "th18_assets.hpp"
#include "th18_renderer.hpp"
#include "th18_sim.hpp"

#include <SDL3/SDL.h>
#include <SDL3/SDL_main.h>
#include <SDL3_ttf/SDL_ttf.h>
#include <android/log.h>
#include <jni.h>

#include <atomic>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>

namespace {

constexpr const char* kLogTag = "TH18Native";

std::mutex g_paths_mutex;
std::string g_data_dir;
std::string g_save_dir;

std::atomic<bool> g_audio_focus{true};
std::atomic<float> g_touch_x{0.0f};
std::atomic<float> g_touch_y{0.0f};
std::atomic<bool> g_in_pause{false};
std::atomic<bool> g_in_gameplay{false};

std::mutex g_audio_mutex;
touhou::th18::BgmStream* g_active_bgm = nullptr;

void write_last_error(const std::string& save_dir, const std::string& msg) {
    __android_log_print(ANDROID_LOG_ERROR, kLogTag, "%s", msg.c_str());
    if (save_dir.empty()) return;
    const std::string err_path = save_dir + "/last_error.txt";
    if (std::FILE* f = std::fopen(err_path.c_str(), "wb")) {
        std::fwrite(msg.data(), 1u, msg.size(), f);
        std::fclose(f);
    }
}

void SDLCALL bgm_audio_callback(
    void* /*userdata*/,
    SDL_AudioStream* stream,
    int additional_amount,
    int /*total_amount*/) {
    if (additional_amount <= 0 || stream == nullptr) return;
    std::uint8_t buf[4096];
    int remaining = additional_amount;
    while (remaining > 0) {
        const int chunk = remaining > static_cast<int>(sizeof(buf)) ? static_cast<int>(sizeof(buf)) : remaining;
        if (!g_audio_focus.load(std::memory_order_acquire)) {
            std::memset(buf, 0, static_cast<std::size_t>(chunk));
        } else {
            std::lock_guard<std::mutex> lock(g_audio_mutex);
            if (g_active_bgm != nullptr && g_active_bgm->is_playing()) {
                g_active_bgm->read_pcm(buf, static_cast<std::size_t>(chunk));
            } else {
                std::memset(buf, 0, static_cast<std::size_t>(chunk));
            }
        }
        SDL_PutAudioStreamData(stream, buf, chunk);
        remaining -= chunk;
    }
}

} // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_org_touhou_android_Th18GameActivity_nativeSetPaths(
    JNIEnv* env, jclass, jstring dataDir, jstring saveDir) {
    std::lock_guard<std::mutex> lock(g_paths_mutex);
    if (dataDir != nullptr) {
        if (const char* p = env->GetStringUTFChars(dataDir, nullptr)) {
            g_data_dir = p;
            env->ReleaseStringUTFChars(dataDir, p);
        }
    }
    if (saveDir != nullptr) {
        if (const char* p = env->GetStringUTFChars(saveDir, nullptr)) {
            g_save_dir = p;
            env->ReleaseStringUTFChars(saveDir, p);
        }
    }
}

JNIEXPORT void JNICALL
Java_org_touhou_android_Th18GameActivity_nativeSetAudioFocus(
    JNIEnv*, jclass, jboolean focused) {
    g_audio_focus.store(focused == JNI_TRUE, std::memory_order_release);
}

JNIEXPORT void JNICALL
Java_org_touhou_android_Th18GameActivity_nativeSetTouchVector(
    JNIEnv*, jclass, jfloat x, jfloat y) {
    const float mag2 = x * x + y * y;
    if (mag2 > 1.0f) {
        const float inv = 1.0f / std::sqrt(mag2);
        x *= inv;
        y *= inv;
    }
    g_touch_x.store(x, std::memory_order_release);
    g_touch_y.store(y, std::memory_order_release);
}

JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th18GameActivity_nativeIsInPauseMenu(JNIEnv*, jclass) {
    return g_in_pause.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th18GameActivity_nativeIsInGameplay(JNIEnv*, jclass) {
    return g_in_gameplay.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"

int SDL_main(int /*argc*/, char* /*argv*/[]) {
    std::string data_dir;
    std::string save_dir;
    {
        std::lock_guard<std::mutex> lock(g_paths_mutex);
        data_dir = g_data_dir;
        save_dir = g_save_dir;
    }

    if (!SDL_Init(SDL_INIT_VIDEO | SDL_INIT_AUDIO | SDL_INIT_EVENTS | SDL_INIT_GAMEPAD)) {
        write_last_error(save_dir, std::string("SDL3 init failed: ") + SDL_GetError());
        return 1;
    }
    if (!TTF_Init()) {
        write_last_error(save_dir, std::string("SDL3_ttf init failed: ") + SDL_GetError());
        SDL_Quit();
        return 1;
    }

    touhou::th18::AssetPack assets;
    std::string asset_err;
    if (!assets.open(data_dir, asset_err)) {
        write_last_error(save_dir, asset_err);
        TTF_Quit();
        SDL_Quit();
        return 1;
    }

    SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_ES);
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 3);
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 0);
    SDL_GL_SetAttribute(SDL_GL_DOUBLEBUFFER, 1);

    SDL_Window* window = SDL_CreateWindow(
        "Touhou 18: Unconnected Marketeers",
        1280, 960,
        SDL_WINDOW_OPENGL | SDL_WINDOW_FULLSCREEN | SDL_WINDOW_RESIZABLE);
    if (window == nullptr) {
        write_last_error(save_dir, std::string("SDL_CreateWindow failed: ") + SDL_GetError());
        assets.close();
        TTF_Quit();
        SDL_Quit();
        return 1;
    }

    SDL_GLContext gl_ctx = SDL_GL_CreateContext(window);
    if (gl_ctx == nullptr) {
        write_last_error(save_dir, std::string("SDL_GL_CreateContext failed: ") + SDL_GetError());
        SDL_DestroyWindow(window);
        assets.close();
        TTF_Quit();
        SDL_Quit();
        return 1;
    }
    SDL_GL_SetSwapInterval(1);

    touhou::th18::Renderer renderer;
    if (!renderer.init(data_dir, assets)) {
        write_last_error(save_dir, "OpenGL ES 3.0 renderer initialization failed.");
        SDL_GL_DestroyContext(gl_ctx);
        SDL_DestroyWindow(window);
        assets.close();
        TTF_Quit();
        SDL_Quit();
        return 1;
    }

    // Open streaming SDL3 audio device for user's `thbgm.dat`
    SDL_AudioStream* audio_stream = nullptr;
    if (assets.bgm().is_open() && !assets.tracks().empty()) {
        const auto& t0 = assets.tracks().front();
        SDL_AudioSpec spec{};
        spec.format = SDL_AUDIO_S16LE;
        spec.channels = static_cast<int>(t0.channels > 0 ? t0.channels : 2);
        spec.freq = static_cast<int>(t0.sample_rate > 0 ? t0.sample_rate : 44100);
        {
            std::lock_guard<std::mutex> lock(g_audio_mutex);
            g_active_bgm = &assets.bgm();
            assets.bgm().start_track(t0);
        }
        audio_stream = SDL_OpenAudioDeviceStream(
            SDL_AUDIO_DEVICE_DEFAULT_PLAYBACK,
            &spec,
            bgm_audio_callback,
            nullptr);
        if (audio_stream != nullptr) {
            SDL_ResumeAudioStreamDevice(audio_stream);
        }
    }

    touhou::th18::GameSim sim;
    const std::string save_path = save_dir + "/scoreth18.dat";
    touhou::th18::SaveProfile profile{};
    if (touhou::th18::load_save_profile(save_path, profile)) {
        sim.set_profile(profile);
    }
    sim.set_bgm_track_count(static_cast<int>(assets.tracks().size()));

    int current_bgm_track = 0;
    bool running = true;
    bool backgrounded = false;
    std::uint64_t last_ticks = SDL_GetTicksNS();
    double accumulator = 0.0;
    constexpr double kStepSec = 1.0 / 60.0;

    while (running && !sim.should_quit()) {
        SDL_Event ev;
        while (SDL_PollEvent(&ev)) {
            if (ev.type == SDL_EVENT_QUIT) {
                running = false;
            } else if (ev.type == SDL_EVENT_WILL_ENTER_BACKGROUND) {
                backgrounded = true;
            } else if (ev.type == SDL_EVENT_DID_ENTER_FOREGROUND) {
                backgrounded = false;
                last_ticks = SDL_GetTicksNS();
                accumulator = 0.0;
            }
        }

        if (backgrounded) {
            SDL_Delay(20);
            continue;
        }

        const std::uint64_t now = SDL_GetTicksNS();
        double dt = static_cast<double>(now - last_ticks) / 1e9;
        last_ticks = now;
        if (dt > 0.1) dt = 0.1;
        accumulator += dt;

        int num_keys = 0;
        const bool* keys = SDL_GetKeyboardState(&num_keys);
        auto key_down = [&](SDL_Scancode sc) -> bool {
            return keys != nullptr && static_cast<int>(sc) < num_keys && keys[sc];
        };

        touhou::th18::InputState input{};
        input.up = key_down(SDL_SCANCODE_UP) || key_down(SDL_SCANCODE_W);
        input.down = key_down(SDL_SCANCODE_DOWN) || key_down(SDL_SCANCODE_S);
        input.left = key_down(SDL_SCANCODE_LEFT) || key_down(SDL_SCANCODE_A);
        input.right = key_down(SDL_SCANCODE_RIGHT) || key_down(SDL_SCANCODE_D);
        input.shoot = key_down(SDL_SCANCODE_Z);
        input.bomb = key_down(SDL_SCANCODE_X);
        input.focus = key_down(SDL_SCANCODE_LSHIFT) || key_down(SDL_SCANCODE_RSHIFT);
        input.card = key_down(SDL_SCANCODE_C);
        input.pause = key_down(SDL_SCANCODE_ESCAPE) || key_down(SDL_SCANCODE_AC_BACK);
        input.confirm = key_down(SDL_SCANCODE_RETURN) || key_down(SDL_SCANCODE_KP_ENTER);
        input.cancel = key_down(SDL_SCANCODE_ESCAPE) || key_down(SDL_SCANCODE_BACKSPACE);
        input.analog_x = g_touch_x.load(std::memory_order_acquire);
        input.analog_y = g_touch_y.load(std::memory_order_acquire);

        while (accumulator >= kStepSec) {
            sim.step(input);
            accumulator -= kStepSec;
        }

        g_in_pause.store(sim.is_in_pause_menu(), std::memory_order_release);
        g_in_gameplay.store(sim.is_in_gameplay(), std::memory_order_release);

        // Switch BGM track smoothly when stage/boss/music room changes
        const int want_track = sim.requested_bgm_track();
        if (want_track != current_bgm_track &&
            want_track >= 0 &&
            want_track < static_cast<int>(assets.tracks().size())) {
            current_bgm_track = want_track;
            std::lock_guard<std::mutex> lock(g_audio_mutex);
            assets.bgm().start_track(assets.tracks()[static_cast<std::size_t>(want_track)]);
        }

        if (sim.consume_profile_dirty()) {
            touhou::th18::write_save_profile(save_path, sim.profile());
        }

        int dw = 0, dh = 0;
        SDL_GetWindowSizeInPixels(window, &dw, &dh);
        renderer.render(sim, assets, dw, dh);
        SDL_GL_SwapWindow(window);
    }

    if (sim.consume_profile_dirty()) {
        touhou::th18::write_save_profile(save_path, sim.profile());
    }

    if (audio_stream != nullptr) {
        SDL_DestroyAudioStream(audio_stream);
    }
    {
        std::lock_guard<std::mutex> lock(g_audio_mutex);
        g_active_bgm = nullptr;
    }
    renderer.shutdown();
    SDL_GL_DestroyContext(gl_ctx);
    SDL_DestroyWindow(window);
    assets.close();
    TTF_Quit();
    SDL_Quit();
    return 0;
}

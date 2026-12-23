# Native Android build of Touhou 09.5: St. Border of the Stars -> libth095.so
#
# Vendors N0zoM1z0/th095 (MIT, pinned 0dac44c22294bc30015d9f330937afe1d2d9806b)
# - the reconstruction of Japanese TH095 v1.02a whose Linux i386 preview
# compiles the game sources against a pinned N0zoM1z0/th08 compatibility
# backend (MIT, pinned 55e4aad7cb7d5707f40df86df97530ab5b3830a0 - the same
# commit platform/linux-i386/README.md exports as the TH08_BACKEND archive).
# Both trees are fetched, pinned and gitignored by
# scripts/fetch-eagler-upstream.sh into th095-upstream/ and th08-upstream/.
#
# The launcher's th095_android_main.cpp (SDL_main, JNI, storage, input
# injection) is MIT. Users must import their own game data (th095.dat and
# thbgm.dat via the launcher's folder picker); the APK ships no Touhou
# copyrighted assets.
#
# Android deltas from the upstream Linux preview, all applied to the staged
# copy under ${CMAKE_CURRENT_BINARY_DIR}/th095_patched so the fetched trees
# stay byte-identical to upstream (licenses and notices untouched):
#   1. d3d8_compat.cpp is replaced by th095-port/d3d8_compat_gles.cpp - a
#      hand-ported OpenGL ES 2 renderer with the same CPU-side transform,
#      texture-combine (REPLACE/MODULATE + TFACTOR), alpha-test and fog
#      semantics as the legacy-OpenGL original (SDL on Android only offers
#      an ES context; glBegin/glEnd/glTexEnv/glPushAttrib do not exist there).
#      It also carries TH095's d3d8.patch backbuffer lock/readback rules.
#   2. Layout oracles (typedef char X[(...) ? 1 : -1]) are OR-ed with
#      TH095_LAYOUT_RELAXED (th095_android_port.hpp, force-included first):
#      they encode VC7.1 i386 offsets and cannot hold on arm64/armv7.
#   3. Float3::FromAngleMagnitude's x87 FSINCOS gets the same
#      _MSC_VER/_M_IX86 guard + portable C fallback upstream uses for its
#      other three ANM sin/cos sites (upstream docs/ROADMAP.md requires
#      non-x86 lanes to use independently tested replacements).
#   4. ECL/.sht pointer rebasing stops truncating to u32 (file offsets stay
#      u32; absolute addresses are formed as uintptr_t at the use sites) -
#      the "64-bit boundary" work upstream's roadmap leaves to port lanes.
#   5. fontconfig and execinfo are Android-guarded (neither exists in the
#      NDK); TH08_FONT points GDI text at the launcher-installed
#      msgothic.ttc, and the crash reporter keeps its signal line without
#      backtrace frames.
#   6. paths.cpp resolves Z:\ module paths to TH095_DATA_DIR (the imported
#      game directory) instead of /proc/self/exe.
#
# Driven by `Th095GameActivity` in the launcher process (the manifest sets
# no android:process for it, so the diagnostics store and watchdog marker
# are directly shared) using the shared SDL2 / SDL2_image / SDL2_ttf /
# FreeType targets that th06_engine.cmake defines.

set(TH095_UPSTREAM_DIR "${CMAKE_CURRENT_SOURCE_DIR}/th095-upstream")
set(TH08_UPSTREAM_DIR "${CMAKE_CURRENT_SOURCE_DIR}/th08-upstream")

set(TH095_UPSTREAM_AVAILABLE FALSE)
if(EXISTS "${TH095_UPSTREAM_DIR}/src/Main.cpp"
   AND EXISTS "${TH08_UPSTREAM_DIR}/src/modern/linux/d3d8_compat.cpp")
    set(TH095_UPSTREAM_AVAILABLE TRUE)
else()
    message(WARNING
        "TH09.5 upstream sources missing at ${TH095_UPSTREAM_DIR} (or the "
        "TH08 backend at ${TH08_UPSTREAM_DIR}). Building a stub libth095.so "
        "(TH09.5 will report no engine until scripts/fetch-eagler-upstream.sh "
        "runs).")
endif()

if(NOT TARGET SDL2::SDL2)
    message(FATAL_ERROR "SDL2::SDL2 target must be defined before including th095_engine.cmake")
endif()
if(NOT TARGET SDL2_image::SDL2_image)
    message(FATAL_ERROR "SDL2_image::SDL2_image target must be defined before including th095_engine.cmake")
endif()
if(NOT TARGET SDL2_ttf::SDL2_ttf)
    message(FATAL_ERROR "SDL2_ttf::SDL2_ttf target must be defined before including th095_engine.cmake")
endif()

if(TH095_UPSTREAM_AVAILABLE)
    # Stage the upstream trees out of tree so Android-specific patches can be
    # applied without modifying the fetched copies (preserves upstream
    # licenses/notices intact). Same staging contract as th075_engine.cmake.
    set(TH095_STAGE_DIR "${CMAKE_CURRENT_BINARY_DIR}/th095_patched")
    file(REMOVE_RECURSE "${TH095_STAGE_DIR}")
    file(MAKE_DIRECTORY "${TH095_STAGE_DIR}")

    file(COPY "${TH095_UPSTREAM_DIR}/src/" DESTINATION "${TH095_STAGE_DIR}/src")
    file(COPY "${TH095_UPSTREAM_DIR}/platform/linux-i386/" DESTINATION "${TH095_STAGE_DIR}/platform")
    file(COPY "${TH08_UPSTREAM_DIR}/src/modern/linux/" DESTINATION "${TH095_STAGE_DIR}/backend")
    file(COPY "${TH08_UPSTREAM_DIR}/LICENSE" DESTINATION "${TH095_STAGE_DIR}/backend/LICENSE")
    # Upstream's ELF32 entry (main -> WinMain) is replaced by
    # th095_android_main.cpp (SDL_main -> WinMain); leaving entry.cpp in
    # would define a second, unused main alongside SDL's entry.
    file(REMOVE "${TH095_STAGE_DIR}/platform/entry.cpp")

    file(COPY "${CMAKE_CURRENT_SOURCE_DIR}/th095_android_main.cpp" DESTINATION "${TH095_STAGE_DIR}/android")
    # file(COPY) cannot rename: drop the backend's legacy-OpenGL d3d8 and put
    # the GLES2 port in its place (same include name the backend expects).
    file(REMOVE "${TH095_STAGE_DIR}/backend/d3d8_compat.cpp")
    configure_file("${CMAKE_CURRENT_SOURCE_DIR}/th095-port/d3d8_compat_gles.cpp"
                   "${TH095_STAGE_DIR}/backend/d3d8_compat.cpp" COPYONLY)

    # CP932 -> UTF-8 replacement for iconv: bionic ships no iconv at all
    # (NDK clang19: "use of undeclared identifier 'iconv_open'"), but the
    # backend's ConvertCp932ToUtf8 feeds every Japanese TextOutA string to
    # SDL_ttf through it. Self-contained converter + generated table.
    configure_file("${CMAKE_CURRENT_SOURCE_DIR}/th095-port/cp932_utf8.hpp"
                   "${TH095_STAGE_DIR}/backend/cp932_utf8.hpp" COPYONLY)
    configure_file("${CMAKE_CURRENT_SOURCE_DIR}/th095-port/cp932_utf8.cpp"
                   "${TH095_STAGE_DIR}/backend/cp932_utf8.cpp" COPYONLY)
    configure_file("${CMAKE_CURRENT_SOURCE_DIR}/th095-port/cp932_table.inc"
                   "${TH095_STAGE_DIR}/backend/cp932_table.inc" COPYONLY)

    # The TH08 backend files ship CRLF; normalize the staged copies that are
    # patched below so anchors match verbatim.
    set(_TH095_CRLF_FILES
        "${TH095_STAGE_DIR}/backend/linux_compat.cpp"
        "${TH095_STAGE_DIR}/backend/linux_runtime.cpp"
        "${TH095_STAGE_DIR}/backend/include/windows.h")
    foreach(_f IN LISTS _TH095_CRLF_FILES)
        file(READ "${_f}" _text)
        string(REPLACE "\r\n" "\n" _text "${_text}")
        file(WRITE "${_f}" "${_text}")
    endforeach()

    function(th095_patch_replace VAR MATCH REPLACEMENT LABEL)
        set(_before "${${VAR}}")
        string(REPLACE "${MATCH}" "${REPLACEMENT}" _after "${_before}")
        if(_after STREQUAL _before)
            message(FATAL_ERROR "th095_engine.cmake: patch anchor not found (${LABEL})")
        endif()
        set(${VAR} "${_after}" PARENT_SCOPE)
    endfunction()

    # --- Patch: C_ASSERT layout oracles (backend windows.h) -----------------
    # Single macro behind every C_ASSERT in the backend and the game; on
    # non-i386 targets the asserted VC7.1 sizes cannot hold (8-byte pointers).
    file(READ "${TH095_STAGE_DIR}/backend/include/windows.h" _text)
    th095_patch_replace(_text
        "#define C_ASSERT(e) typedef char __C_ASSERT__[(e) ? 1 : -1]"
        [[#if defined(__ANDROID__) || !defined(__i386__)
#define C_ASSERT(e) typedef char __C_ASSERT__[1]
#else
#define C_ASSERT(e) typedef char __C_ASSERT__[(e) ? 1 : -1]
#endif]]
        "windows.h C_ASSERT"
    )
    file(WRITE "${TH095_STAGE_DIR}/backend/include/windows.h" "${_text}")

    # --- Patch: bionic has no iconv -> self-contained CP932 converter -------
    # TextOutA converts every Japanese string with ConvertCp932ToUtf8 before
    # SDL_ttf renders it; glibc's iconv does the job upstream, but bionic
    # ships neither <iconv.h> declarations nor the symbols. Swap in the
    # port's converter (cp932_utf8.hpp), which keeps the raw-byte fallback
    # contract of the original.
    file(READ "${TH095_STAGE_DIR}/backend/linux_compat.cpp" _text)
    th095_patch_replace(_text
        [[#include <iconv.h>]]
        [[#include "cp932_utf8.hpp"]]
        "linux_compat.cpp iconv include"
    )
    th095_patch_replace(_text
        [[    iconv_t converter = iconv_open("UTF-8", "CP932");
    if (converter == reinterpret_cast<iconv_t>(-1)) return std::string(text, length);

    std::vector<char> output(length * 4 + 8, 0);
    char *input = const_cast<char *>(text);
    char *destination = &output[0];
    size_t inputLeft = length;
    size_t outputLeft = output.size() - 1;
    if (iconv(converter, &input, &inputLeft, &destination, &outputLeft) == static_cast<size_t>(-1))
    {
        iconv_close(converter);
        return std::string(text, length);
    }
    iconv_close(converter);
    return std::string(&output[0], destination - &output[0]);]]
        [[    // bionic has no iconv; cp932_utf8.hpp keeps the same contract
    // (raw-byte fallback on any undefined or truncated sequence).
    return Cp932ToUtf8(text, length);]]
        "linux_compat.cpp iconv body"
    )
    file(WRITE "${TH095_STAGE_DIR}/backend/linux_compat.cpp" "${_text}")

    # --- Patch: GL context attributes must be ES on Android ------------------
    # The backend asks SDL for a desktop GL 2.1 compatibility-profile context.
    # Android's SDL video driver only offers OpenGL ES contexts, so the
    # request can fail outright -- SDL_GL_CreateContext returns NULL, every
    # CreateDevice retry fails the same way, and WinMain takes its silent
    # `goto stop`. Ask for ES 2.0 explicitly on Android; desktop keeps the
    # upstream request byte for byte.
    file(READ "${TH095_STAGE_DIR}/backend/linux_compat.cpp" _text)
    th095_patch_replace(_text
        "    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 2);\n    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 1);\n    SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_COMPATIBILITY);"
        "#ifdef __ANDROID__\n    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 2);\n    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 0);\n    SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_ES);\n#else\n    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 2);\n    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 1);\n    SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_COMPATIBILITY);\n#endif"
        "linux_compat.cpp GL context attributes"
    )
    file(WRITE "${TH095_STAGE_DIR}/backend/linux_compat.cpp" "${_text}")

    # --- Patch: bionic glob() is API 28+, the app targets API 26 -------------
    # FindFirstFileA's directory walk: opendir/readdir/fnmatch instead.
    file(READ "${TH095_STAGE_DIR}/backend/linux_compat.cpp" _text)
    th095_patch_replace(_text
        [[#include <glob.h>]]
        [[#include <algorithm>
#include <dirent.h>
#include <fnmatch.h>]]
        "linux_compat.cpp glob include"
    )
    th095_patch_replace(_text
        [[HANDLE FindFirstFileA(LPCSTR pattern, WIN32_FIND_DATAA *data)
{
    glob_t result;
    if (glob(pattern, 0, NULL, &result) != 0) return INVALID_HANDLE_VALUE;
    FindHandle *handle = new FindHandle();
    for (size_t i = 0; i < result.gl_pathc; ++i) handle->paths.push_back(result.gl_pathv[i]);
    globfree(&result);
    if (!FillFindData(handle, data)) { delete handle; return INVALID_HANDLE_VALUE; }
    return handle;
}]]
        [[// bionic's glob()/globfree() are API 28+ (__BIONIC_AVAILABILITY_GUARD(28))
// and this app targets API 26, so the declarations are hidden from the
// compiler ("use of undeclared identifier 'glob'", dry run 50836549459).
// Win32 FindFirstFile only ever wildcards the final path component, so
// walk the directory by hand with opendir/readdir/fnmatch (all API 1),
// sort like glob does by default, and keep the FindHandle contract.
static void CollectFindMatches(const char *pattern, std::vector<std::string> &out)
{
    std::string pat(pattern != NULL ? pattern : "");
    size_t slash = pat.find_last_of('/');
    std::string dir = slash != std::string::npos ? pat.substr(0, slash) : std::string(".");
    if (dir.empty()) dir = "/";
    std::string filePat = slash != std::string::npos ? pat.substr(slash + 1) : pat;
    DIR *d = opendir(dir.c_str());
    if (d == NULL) return;
    for (struct dirent *e = readdir(d); e != NULL; e = readdir(d))
    {
        if (fnmatch(filePat.c_str(), e->d_name, 0) != 0) continue;
        if (slash != std::string::npos)
            out.push_back(dir + "/" + e->d_name);
        else
            out.push_back(std::string(e->d_name));
    }
    closedir(d);
    std::sort(out.begin(), out.end());
}

HANDLE FindFirstFileA(LPCSTR pattern, WIN32_FIND_DATAA *data)
{
    FindHandle *handle = new FindHandle();
    CollectFindMatches(pattern, handle->paths);
    if (handle->paths.empty())
    {
        delete handle;
        return INVALID_HANDLE_VALUE;
    }
    if (!FillFindData(handle, data)) { delete handle; return INVALID_HANDLE_VALUE; }
    return handle;
}]]
        "linux_compat.cpp FindFirstFileA glob body"
    )
    file(WRITE "${TH095_STAGE_DIR}/backend/linux_compat.cpp" "${_text}")

    # --- Patch: fontconfig is not in the Android NDK ------------------------
    # ResolveJapaneseFont keeps its TH08_FONT override first (th095_android_main
    # points it at the launcher-installed msgothic.ttc); without fontconfig it
    # returns NULL and CreateFontA falls back to an empty GdiFont.
    file(READ "${TH095_STAGE_DIR}/backend/linux_compat.cpp" _text)
    th095_patch_replace(_text
        [[#include <fontconfig/fontconfig.h>]]
        [[#if !defined(__ANDROID__)
#include <fontconfig/fontconfig.h>
#endif]]
        "linux_compat.cpp fontconfig include"
    )
    th095_patch_replace(_text
        [[    if (!FcInit()) return NULL;
    FcPattern *pattern = FcPatternCreate();
    if (pattern == NULL) return NULL;
    FcPatternAddString(pattern, FC_FAMILY, reinterpret_cast<const FcChar8 *>("VL Gothic"));
    FcPatternAddString(pattern, FC_LANG, reinterpret_cast<const FcChar8 *>("ja"));
    FcPatternAddInteger(pattern, FC_SPACING, FC_MONO);
    FcConfigSubstitute(NULL, pattern, FcMatchPattern);
    FcDefaultSubstitute(pattern);
    FcResult result = FcResultNoMatch;
    FcPattern *match = FcFontMatch(NULL, pattern, &result);
    FcPatternDestroy(pattern);
    if (match == NULL) return NULL;
    FcChar8 *file = NULL;
    if (FcPatternGetString(match, FC_FILE, 0, &file) == FcResultMatch && file != NULL)
        path = reinterpret_cast<const char *>(file);
    FcPatternDestroy(match);
    return path.empty() ? NULL : path.c_str();]]
        [[#if defined(__ANDROID__)
    return NULL;
#else
    if (!FcInit()) return NULL;
    FcPattern *pattern = FcPatternCreate();
    if (pattern == NULL) return NULL;
    FcPatternAddString(pattern, FC_FAMILY, reinterpret_cast<const FcChar8 *>("VL Gothic"));
    FcPatternAddString(pattern, FC_LANG, reinterpret_cast<const FcChar8 *>("ja"));
    FcPatternAddInteger(pattern, FC_SPACING, FC_MONO);
    FcConfigSubstitute(NULL, pattern, FcMatchPattern);
    FcDefaultSubstitute(pattern);
    FcResult result = FcResultNoMatch;
    FcPattern *match = FcFontMatch(NULL, pattern, &result);
    FcPatternDestroy(pattern);
    if (match == NULL) return NULL;
    FcChar8 *file = NULL;
    if (FcPatternGetString(match, FC_FILE, 0, &file) == FcResultMatch && file != NULL)
        path = reinterpret_cast<const char *>(file);
    FcPatternDestroy(match);
    return path.empty() ? NULL : path.c_str();
#endif]]
        "linux_compat.cpp fontconfig body"
    )
    file(WRITE "${TH095_STAGE_DIR}/backend/linux_compat.cpp" "${_text}")

    # --- Patch: PumpSdlEvents must not report empty messages -------------------
    # Upstream sets hasMessage=true for EVERY SDL event, including the ones
    # it maps to message 0. PeekMessageA therefore returns TRUE for each
    # queued window/finger event, the WinMain loop dispatches an empty
    # message and skips Render -- with a continuous event stream the game
    # freezes on its first presented frame. Drain unrecognized events and
    # only report the translated ones (QUIT, focus changes).
    file(READ "${TH095_STAGE_DIR}/backend/linux_compat.cpp" _text)
    th095_patch_replace(_text
        [[void PumpSdlEvents(MSG *message, bool *hasMessage)
{
    *hasMessage = false;
    if (SDL_WasInit(SDL_INIT_VIDEO) == 0)
        return;
    SDL_Event event;
    if (!SDL_PollEvent(&event))
        return;
    memset(message, 0, sizeof(*message));
    message->hwnd = reinterpret_cast<HWND>(g_window);
    if (event.type == SDL_QUIT)
        message->message = WM_CLOSE;
    else if (event.type == SDL_WINDOWEVENT && event.window.event == SDL_WINDOWEVENT_FOCUS_GAINED)
    {
        message->message = WM_ACTIVATEAPP;
        message->wParam = TRUE;
    }
    else if (event.type == SDL_WINDOWEVENT && event.window.event == SDL_WINDOWEVENT_FOCUS_LOST)
    {
        message->message = WM_ACTIVATEAPP;
        message->wParam = FALSE;
    }
    else
        message->message = 0;
    *hasMessage = true;
}]]
        [[void PumpSdlEvents(MSG *message, bool *hasMessage)
{
    *hasMessage = false;
    if (SDL_WasInit(SDL_INIT_VIDEO) == 0)
        return;
    SDL_Event event;
    int guard = 0;
    while (SDL_PollEvent(&event) && guard++ < 64)
    {
        UINT translated = 0;
        WPARAM activate = 0;
        if (event.type == SDL_QUIT)
        {
            translated = WM_CLOSE;
        }
        else if (event.type == SDL_WINDOWEVENT &&
                 event.window.event == SDL_WINDOWEVENT_FOCUS_GAINED)
        {
            translated = WM_ACTIVATEAPP;
            activate = TRUE;
        }
        else if (event.type == SDL_WINDOWEVENT && event.window.event == SDL_WINDOWEVENT_FOCUS_LOST)
        {
            translated = WM_ACTIVATEAPP;
            activate = FALSE;
        }
        if (translated != 0)
        {
            memset(message, 0, sizeof(*message));
            message->hwnd = reinterpret_cast<HWND>(g_window);
            message->message = translated;
            message->wParam = activate;
            *hasMessage = true;
            return;
        }
    }
}]]
        "linux_compat.cpp PumpSdlEvents drain"
    )
    file(WRITE "${TH095_STAGE_DIR}/backend/linux_compat.cpp" "${_text}")

    # --- Patch: expose the audio device for lifecycle pause/resume -----------
    # th095_android_main.cpp pauses this device when the activity loses
    # foreground; SDL2 keeps its own background handling, so the two paths
    # only ever agree on the paused state.
    file(READ "${TH095_STAGE_DIR}/backend/linux_compat.cpp" _text)
    th095_patch_replace(_text
        [[void ShutdownAudio()
{
    if (g_audioDevice == 0) return;
    SDL_CloseAudioDevice(g_audioDevice); g_audioDevice = 0;
}]]
        [[void ShutdownAudio()
{
    if (g_audioDevice == 0) return;
    SDL_CloseAudioDevice(g_audioDevice); g_audioDevice = 0;
}

// Android lifecycle hook (th095_android_main.cpp): SDL device id of the
// backend's audio output, 0 while audio is not open.
extern "C" Uint32 th095_android_audio_device(void) { return g_audioDevice; }]]
        "linux_compat.cpp audio device accessor"
    )
    file(WRITE "${TH095_STAGE_DIR}/backend/linux_compat.cpp" "${_text}")

    # --- Patch: Global.hpp calls malloc/free without including stdlib.h ------
    # libstdc++ pulls it in transitively (so a GCC-only sweep never noticed);
    # the NDK's libc++ does not, and clang reports "use of undeclared
    # identifier 'malloc'" in the 19 translation units that include it.
    file(READ "${TH095_STAGE_DIR}/src/Global.hpp" _text)
    th095_patch_replace(_text
        "#pragma once"
        "#pragma once\n\n#include <stdlib.h>"
        "Global.hpp stdlib include"
    )
    file(WRITE "${TH095_STAGE_DIR}/src/Global.hpp" "${_text}")

    # --- Patch: no execinfo.h/backtrace in the NDK --------------------------
    # Android frames come from _Unwind_Backtrace + dladdr instead (below), so
    # the crash file carries the functions libth095 died in, not just the
    # signal line -- a stage word alone cannot say which call aborted.
    file(READ "${TH095_STAGE_DIR}/backend/linux_runtime.cpp" _text)
    th095_patch_replace(_text
        [[#include <execinfo.h>]]
        [[#if !defined(__ANDROID__)
#include <execinfo.h>
#endif]]
        "linux_runtime.cpp execinfo include"
    )
    th095_patch_replace(_text
        [[        void *frames[64];
        int frameCount = backtrace(frames, sizeof(frames) / sizeof(frames[0]));
        backtrace_symbols_fd(frames, frameCount, file);
        fsync(file);
        close(file);]]
        [[#if !defined(__ANDROID__)
        void *frames[64];
        int frameCount = backtrace(frames, sizeof(frames) / sizeof(frames[0]));
        backtrace_symbols_fd(frames, frameCount, file);
#endif
        fsync(file);
        close(file);]]
        "linux_runtime.cpp backtrace block"
    )
    # Android frame dump: unwind with the runtime unwinder and name each
    # frame with dladdr, plus the faulting pc/lr from the signal context.
    # The reporter runs on every Android ABI: bionic's armv7a headers
    # declare no backtrace(), so release run 51326645557 failed compiling
    # the old aarch64-only dispatch's #else branch (dry runs stage arm64
    # only, so nothing exercised it). Host keeps the glibc backtrace().
    th095_patch_replace(_text
        [[#include <unistd.h>]]
        [[#include <unistd.h>
#if defined(__ANDROID__)
#include <dlfcn.h>
#include <ucontext.h>
#include <unwind.h>
#endif]]
        "linux_runtime.cpp unwind includes"
    )
    th095_patch_replace(_text
        [[void ReportFatalSignal(int signalNumber, siginfo_t *signalInfo, void *)]]
        [[#if defined(__ANDROID__)
struct UnwindCapture
{
    void *frames[48];
    int count;
};

_Unwind_Reason_Code CaptureUnwindFrame(_Unwind_Context *context, void *argument)
{
    UnwindCapture *capture = static_cast<UnwindCapture *>(argument);
    if (capture->count < 48)
        capture->frames[capture->count++] = reinterpret_cast<void *>(_Unwind_GetIP(context));
    return _URC_NO_REASON;
}

void WriteFrameLine(int file, int index, void *address)
{
    char line[512];
    Dl_info info;
    if (dladdr(address, &info) != 0 && info.dli_sname != NULL)
    {
        snprintf(line, sizeof(line), "frame %d %p %s (%s+%p)\n", index, address, info.dli_sname,
                 info.dli_fname != NULL ? info.dli_fname : "",
                 reinterpret_cast<void *>(static_cast<char *>(address) - static_cast<char *>(info.dli_fbase)));
    }
    else
    {
        snprintf(line, sizeof(line), "frame %d %p\n", index, address);
    }
    WriteCrashLine(file, line);
}

void WriteUnwindFrames(int file, void *signalContext)
{
    UnwindCapture capture;
    capture.count = 0;
    _Unwind_Backtrace(&CaptureUnwindFrame, &capture);
    const char *mode = "unwind";
    if (capture.count == 0 && signalContext != NULL)
    {
        // Frame-pointer walk fallback: at -O0 every frame keeps x29, so the
        // chain from the interrupted context is walkable even when DWARF
        // unwinding yields nothing (stripped .eh_frame, signal context).
        mode = "fpwalk";
#if defined(__aarch64__)
        const ucontext_t *context = static_cast<const ucontext_t *>(signalContext);
        uintptr_t fp = static_cast<uintptr_t>(context->uc_mcontext.regs[29]);
#elif defined(__arm__)
        // No bionic arm ucontext member is named here on purpose: seed the
        // walk from this frame instead. _Unwind_Backtrace above is the
        // primary frame source on armeabi-v7a; this only fires when it
        // yields nothing.
        uintptr_t fp = reinterpret_cast<uintptr_t>(__builtin_frame_address(0));
#else
        uintptr_t fp = 0;
        (void)signalContext;
#endif
        while (fp != 0 && capture.count < 48)
        {
            if ((fp & 7) != 0) break;
            const uintptr_t *pair = reinterpret_cast<const uintptr_t *>(fp);
            uintptr_t next = pair[0];
            uintptr_t lr = pair[1];
            if (lr != 0) capture.frames[capture.count++] = reinterpret_cast<void *>(lr);
            if (next <= fp) break;
            fp = next;
        }
    }
    for (int i = 0; i < capture.count; i++)
        WriteFrameLine(file, i, capture.frames[i]);
    char endLine[96];
    snprintf(endLine, sizeof(endLine), "bt-end frames=%d mode=%s\n", capture.count, mode);
    WriteCrashLine(file, endLine);
}
#endif

void ReportFatalSignal(int signalNumber, siginfo_t *signalInfo, void *signalContext)]]
        "linux_runtime.cpp unwind frames"
    )
    th095_patch_replace(_text
        [[        snprintf(line, sizeof(line), "signal=%d fault-address=%p pid=%ld\n", signalNumber,
                 signalInfo != NULL ? signalInfo->si_addr : NULL, static_cast<long>(getpid()));
        WriteCrashLine(file, line);]]
        [[        snprintf(line, sizeof(line), "signal=%d fault-address=%p pid=%ld\n", signalNumber,
                 signalInfo != NULL ? signalInfo->si_addr : NULL, static_cast<long>(getpid()));
        WriteCrashLine(file, line);
        WriteCrashLine(file, "reporter=unwind+fpwalk v2\n");
#if defined(__aarch64__)
        if (signalContext != NULL)
        {
            const ucontext_t *context = static_cast<const ucontext_t *>(signalContext);
            snprintf(line, sizeof(line), "pc=%p lr=%p\n",
                     reinterpret_cast<void *>(context->uc_mcontext.regs[32]),
                     reinterpret_cast<void *>(context->uc_mcontext.regs[30]));
            WriteCrashLine(file, line);
        }
#endif]]
        "linux_runtime.cpp fault pc/lr"
    )
    th095_patch_replace(_text
        [[#if !defined(__ANDROID__)
        void *frames[64];
        int frameCount = backtrace(frames, sizeof(frames) / sizeof(frames[0]));
        backtrace_symbols_fd(frames, frameCount, file);
#endif
        fsync(file);]]
        [[#if defined(__ANDROID__)
        WriteUnwindFrames(file, signalContext);
#else
        void *frames[64];
        int frameCount = backtrace(frames, sizeof(frames) / sizeof(frames[0]));
        backtrace_symbols_fd(frames, frameCount, file);
#endif
        fsync(file);]]
        "linux_runtime.cpp Android unwind block"
    )
    file(WRITE "${TH095_STAGE_DIR}/backend/linux_runtime.cpp" "${_text}")

    # --- Patch: WinMain launch stages for crash diagnostics -----------------
    # Each startup step in the staged Main.cpp mirrors its stage into
    # modern-stage.txt (th095_android_main.cpp) as startup advances. A
    # signal death inside WinMain then still reports how far startup got,
    # instead of the watchdog marker's frozen launch-time stage. The
    # declaration comes from the force-included th095_android_port.hpp
    # (a no-op macro on host lanes). Anchors are exact upstream lines,
    # each verified to occur once in src/Main.cpp; th095_patch_replace
    # fails the configure if one rots.
    file(READ "${TH095_STAGE_DIR}/src/Main.cpp" _text)
    th095_patch_replace(_text
        "    QueryPerformanceFrequency(&g_GameWindow.performanceFrequency);"
        "    th095_android_set_launch_stage(\"config-loaded\");\n    QueryPerformanceFrequency(&g_GameWindow.performanceFrequency);"
        "Main.cpp config-loaded stage"
    )
    th095_patch_replace(_text
        "    if (GameWindow::CreateGameWindow(hInstance))"
        "    th095_android_set_launch_stage(\"d3d-interface-ready\");\n    if (GameWindow::CreateGameWindow(hInstance))"
        "Main.cpp d3d-interface-ready stage"
    )
    th095_patch_replace(_text
        "    g_SoundPlayer.Initialize(g_GameWindow.window);"
        "    th095_android_set_launch_stage(\"sound-init-begin\");\n    g_SoundPlayer.Initialize(g_GameWindow.window);\n    th095_android_set_launch_stage(\"sound-ready\");"
        "Main.cpp sound stages"
    )
    th095_patch_replace(_text
        "    Controller::GetJoystickCaps();"
        "    th095_android_set_launch_stage(\"rendering-ready\");\n    Controller::GetJoystickCaps();"
        "Main.cpp rendering-ready stage"
    )
    th095_patch_replace(_text
        "    g_AnmManager = MainPublishAnmManagerPhase(new AnmManager());"
        "    th095_android_set_launch_stage(\"anm-manager-begin\");\n    g_AnmManager = MainPublishAnmManagerPhase(new AnmManager());\n    th095_android_set_launch_stage(\"anm-manager-ready\");"
        "Main.cpp AnmManager stages"
    )
    th095_patch_replace(_text
        "    renderResult = Supervisor::RegisterChain();"
        "    th095_android_set_launch_stage(\"register-chain-begin\");\n    renderResult = Supervisor::RegisterChain();"
        "Main.cpp register-chain stage"
    )
    th095_patch_replace(_text
        "    while (!g_GameWindow.windowIsClosing)"
        "    th095_android_set_launch_stage(\"frame-loop-begin\");\n    while (!g_GameWindow.windowIsClosing)"
        "Main.cpp frame-loop stage"
    )
    th095_patch_replace(_text
        "                renderResult = g_GameWindow.Render();"
        "                th095_android_set_launch_stage(\"first-render\");\n                renderResult = g_GameWindow.Render();"
        "Main.cpp first-render stage"
    )
    # Begin/after markers around the gates that can return cleanly with no
    # stage of their own: with these, a silent `goto stop` names its gate.
    th095_patch_replace(_text
        "    if (GameWindow::CheckForRunningGameInstance(hInstance) == -1)"
        "    th095_android_set_launch_stage(\"single-instance-checked\");\n    if (GameWindow::CheckForRunningGameInstance(hInstance) == -1)"
        "Main.cpp single-instance stage"
    )
    th095_patch_replace(_text
        "    if (g_Supervisor.LoadConfig(\"th095.cfg\") != 0)"
        "    th095_android_set_launch_stage(\"config-load-begin\");\n    if (g_Supervisor.LoadConfig(\"th095.cfg\") != 0)"
        "Main.cpp config-load-begin stage"
    )
    th095_patch_replace(_text
        "    if (GameWindow::InitD3DInterface())"
        "    th095_android_set_launch_stage(\"d3d-interface-begin\");\n    if (GameWindow::InitD3DInterface())"
        "Main.cpp d3d-interface-begin stage"
    )
    th095_patch_replace(_text
        "    if (GameWindow::InitD3DRendering())"
        "    th095_android_set_launch_stage(\"rendering-init-begin\");\n    if (GameWindow::InitD3DRendering())"
        "Main.cpp rendering-init-begin stage"
    )
    # --- Patch: replace CheckForRunningGameInstance with an Android-safe body --
    # The upstream body zero-fills STARTUPINFOA from lpReserved for
    # sizeof(cb)-less bytes; on LP64 the padding after cb makes that write
    # overrun the struct into the stack canary (ASan-proven against the
    # real compat TU), and the shortcut-resolution half of the body is dead
    # here anyway: the compat GetStartupInfoA zeroes lpTitle, so upstream
    # always takes the else branch. Replace the whole body with that exact
    # else-branch semantics (mutex + dummyMidiTimerEnabled) and mark
    # sub-stages, so any residual death in this window names its statement.
    th095_patch_replace(_text
        [[i32 GameWindow::CheckForRunningGameInstance(HINSTANCE hInstance)
{
    char consoleTitleBuffer[MAX_PATH + 1];
    char *fileExtension;
    char moduleFilenameBuffer[MAX_PATH + 1];
    STARTUPINFOA startupInfo;

    g_ExclusiveMutex = CreateMutexA(NULL, TRUE, "Touhou 08 App");
    if (GetLastError() == ERROR_ALREADY_EXISTS)
    {
        g_GameErrorContext.Fatal(
            "\x93\xf1\x82\xc2\x82\xcd\x8b\x4e\x93\xae\x82\xc5\x82\xab\x82\xdc\x82\xb9\x82\xf1\r\n");
        return -1;
    }

    startupInfo.cb = sizeof(startupInfo);
    memset(&startupInfo.lpReserved, 0, sizeof(startupInfo) - sizeof(startupInfo.cb));
    GetModuleFileNameA(NULL, moduleFilenameBuffer, sizeof(moduleFilenameBuffer));
    GetConsoleTitleA(consoleTitleBuffer, sizeof(consoleTitleBuffer));
    GetStartupInfoA(&startupInfo);

    if (startupInfo.lpTitle != NULL)
    {
        fileExtension = strrchr(startupInfo.lpTitle, '.');
        if (FileSystem::CheckIfFileAlreadyExists(startupInfo.lpTitle) && fileExtension != NULL)
        {
            if (_stricmp(fileExtension, ".lnk") == 0)
            {
                do
                {
                    ResolveShortcut(startupInfo.lpTitle, consoleTitleBuffer, MAX_PATH);
                    fileExtension = strrchr(consoleTitleBuffer, '.');
                } while (_stricmp(fileExtension, ".lnk") == 0);
            }
            else
            {
                strcpy(consoleTitleBuffer, startupInfo.lpTitle);
            }

            if (strcmp(moduleFilenameBuffer, consoleTitleBuffer) != 0)
                g_GameWindow.startupPathDiffersFromExecutable = true;
        }
        g_Supervisor.flags.dummyMidiTimerEnabled = false;
    }
    else
    {
        g_Supervisor.flags.dummyMidiTimerEnabled = true;
    }

    if (g_ExclusiveMutex == NULL)
        return -1;
    return 0;
}]]
        [[i32 GameWindow::CheckForRunningGameInstance(HINSTANCE hInstance)
{
    (void)hInstance;
    th095_android_set_launch_stage("ci-body-entered");
    g_ExclusiveMutex = CreateMutexA(NULL, TRUE, "Touhou 08 App");
    th095_android_set_launch_stage("ci-mutex-created");
    g_Supervisor.flags.dummyMidiTimerEnabled = true;
    if (g_ExclusiveMutex == NULL)
        return -1;
    th095_android_set_launch_stage("ci-body-done");
    return 0;
}]]
        "Main.cpp single-instance body"
    )
    th095_patch_replace(_text
        [[    if (GameWindow::CheckForRunningGameInstance(hInstance) == -1)
        goto stop;]]
        [[    if (GameWindow::CheckForRunningGameInstance(hInstance) == -1)
    {
        th095_android_set_launch_stage("ci-returned-minus1");
        goto stop;
    }]]
        "Main.cpp single-instance minus1 stage"
    )
    th095_patch_replace(_text
        [[    while (g_SoundPlayer.ProcessQueues() != 0)
        ;]]
        [[    {
        // Bounded: a BGM command stuck on a dead worker must not spin the
        // cleanup forever with the last frame frozen on screen (~5 s max).
        int cleanupWait = 0;
        while (g_SoundPlayer.ProcessQueues() != 0 && cleanupWait++ < 500)
            Sleep(10);
    }]]
        "Main.cpp bounded sound cleanup"
    )
    file(WRITE "${TH095_STAGE_DIR}/src/Main.cpp" "${_text}")
    # --- Patch: launch-stage markers through the loading/title path ----------
    # The crash reporter covers deaths; a HANG leaves only modern-stage.txt,
    # so the loading sequence gets markers too: after the FPS calibration
    # presents, when the startup thread starts/finishes, and when the scene
    # state machine first runs. CRLF-normalized like the backend files.
    foreach(_f IN ITEMS
        "${TH095_STAGE_DIR}/src/SupervisorAddedCallback.inl"
        "${TH095_STAGE_DIR}/src/SupervisorStartup.inl"
        "${TH095_STAGE_DIR}/src/SupervisorOnUpdate.inl")
        file(READ "${_f}" _text)
        string(REPLACE "\r\n" "\n" _text "${_text}")
        file(WRITE "${_f}" "${_text}")
    endforeach()

    file(READ "${TH095_STAGE_DIR}/src/SupervisorAddedCallback.inl" _text)
    # --- Patch: skip the desktop FPS calibration on Android -------------------
    # CheckFps presents the logo surface up to 600 times to decide a vsync
    # retry; through the compat layer each present is a full CPU pixel
    # decode + texture upload, which pinned the first launch on the logo
    # frame for tens of seconds (stage trail: register-chain-begin). Swap
    # pacing on Android is platform-controlled, so the calibration result
    # is meaningless here -- skip it and keep the default present path.
    th095_patch_replace(_text
        [[    if (!g_Supervisor.disableVsync && Supervisor::CheckFps() != 0)
    {
        g_AnmManager->ReleaseSurface(0);
        return SUPERVISOR_STARTUP_RETRY_WITHOUT_VSYNC;
    }]]
        [[    // Android: CheckFps calibration skipped (see th095_engine.cmake).
    th095_android_set_launch_stage("added-checkfps-skipped");]]
        "SupervisorAddedCallback.inl skip CheckFps"
    )
    th095_patch_replace(_text
        "    StartSoundLoadThread();"
        "    th095_android_set_launch_stage(\"added-after-checkfps\");\n    StartSoundLoadThread();"
        "SupervisorAddedCallback.inl after-checkfps stage"
    )
    th095_patch_replace(_text
        "    g_Supervisor.startupThreadState = SUPERVISOR_STARTUP_PHASE_RUNNING;"
        "    g_Supervisor.startupThreadState = SUPERVISOR_STARTUP_PHASE_RUNNING;\n    th095_android_set_launch_stage(\"startup-thread-started\");"
        "SupervisorAddedCallback.inl startup-started stage"
    )
    # --- Patch: fine stage markers through AddedCallback's load steps -------
    # The 85cfbbf export still froze at register-chain-begin, which is before
    # the CheckFps markers: the trap sits inside AddedCallback's own steps
    # (viewports, archive load, logo surface). Name every step so a single
    # export bisects the window.
    th095_patch_replace(_text
        "    g_AnmGameSpeed = 1.0f;"
        "    th095_android_set_launch_stage(\"added-callback-enter\");\n    g_AnmGameSpeed = 1.0f;"
        "SupervisorAddedCallback.inl entered stage"
    )
    th095_patch_replace(_text
        "    if (Supervisor::LoadDat() != 0)"
        "    th095_android_set_launch_stage(\"added-before-loaddat\");\n    if (Supervisor::LoadDat() != 0)"
        "SupervisorAddedCallback.inl before-loaddat stage"
    )
    th095_patch_replace(_text
        "    g_Supervisor.backbufferClearColor = 0xff000000;"
        "    th095_android_set_launch_stage(\"added-after-loaddat\");\n    g_Supervisor.backbufferClearColor = 0xff000000;"
        "SupervisorAddedCallback.inl after-loaddat stage"
    )
    th095_patch_replace(_text
        "    g_AnmManager->LoadSurface(SUPERVISOR_STARTUP_BACKGROUND_SURFACE, \"title/th08logo.jpg\");"
        "    th095_android_set_launch_stage(\"added-before-loadsurface\");\n    g_AnmManager->LoadSurface(SUPERVISOR_STARTUP_BACKGROUND_SURFACE, \"title/th08logo.jpg\");"
        "SupervisorAddedCallback.inl before-loadsurface stage"
    )
    th095_patch_replace(_text
        "    g_Supervisor.suppressFpsDisplay = 1;"
        "    th095_android_set_launch_stage(\"added-after-loadsurface\");\n    g_Supervisor.suppressFpsDisplay = 1;"
        "SupervisorAddedCallback.inl after-loadsurface stage"
    )
    file(WRITE "${TH095_STAGE_DIR}/src/SupervisorAddedCallback.inl" "${_text}")

    file(READ "${TH095_STAGE_DIR}/src/SupervisorStartup.inl" _text)
    th095_patch_replace(_text
        "    g_Supervisor.textAnm = g_AnmManager->PreloadAnm(ANM_RESOURCE_SLOT_TEXT, \"text.anm\");"
        "    th095_android_set_launch_stage(\"startup-text-preload\");\n    g_Supervisor.textAnm = g_AnmManager->PreloadAnm(ANM_RESOURCE_SLOT_TEXT, \"text.anm\");"
        "SupervisorStartup.inl text-preload stage"
    )
    th095_patch_replace(_text
        "    g_Supervisor.startupThreadState = SUPERVISOR_STARTUP_PHASE_IDLE;"
        "    g_Supervisor.startupThreadState = SUPERVISOR_STARTUP_PHASE_IDLE;\n    th095_android_set_launch_stage(\"startup-thread-idle\");"
        "SupervisorStartup.inl startup-idle stage"
    )
    th095_patch_replace(_text
        "    g_Supervisor.startupThreadState = SUPERVISOR_STARTUP_PHASE_FAILED;"
        "    g_Supervisor.startupThreadState = SUPERVISOR_STARTUP_PHASE_FAILED;\n    th095_android_set_launch_stage(\"startup-thread-failed\");"
        "SupervisorStartup.inl startup-failed stage"
    )
    # --- Patch: archive-load stage markers in LoadDat -----------------------
    th095_patch_replace(_text
        "    if (g_PbgArchive.Load(\"th095.dat\"))"
        "    th095_android_set_launch_stage(\"archive-load-begin\");\n    if (g_PbgArchive.Load(\"th095.dat\"))"
        "SupervisorStartup.inl archive-load stage"
    )
    th095_patch_replace(_text
        "        g_Supervisor.versionDataSize = fileSize;"
        "        th095_android_set_launch_stage(\"archive-version-read\");\n        g_Supervisor.versionDataSize = fileSize;"
        "SupervisorStartup.inl archive-version stage"
    )
    th095_patch_replace(_text
        "    return 0;\n}\n#undef fileSize"
        "    th095_android_set_launch_stage(\"archive-load-done\");\n    return 0;\n}\n#undef fileSize"
        "SupervisorStartup.inl archive-load-done stage"
    )
    file(WRITE "${TH095_STAGE_DIR}/src/SupervisorStartup.inl" "${_text}")

    file(READ "${TH095_STAGE_DIR}/src/SupervisorOnUpdate.inl" _text)
    th095_patch_replace(_text
        "    locals.result = supervisor->UpdateSceneState();"
        "    th095_android_set_launch_stage(\"update-scene-state\");\n    locals.result = supervisor->UpdateSceneState();"
        "SupervisorOnUpdate.inl scene-state stage"
    )
    file(WRITE "${TH095_STAGE_DIR}/src/SupervisorOnUpdate.inl" "${_text}")
    # --- Patch: bounded archive header parse (PbgArchive.cpp) ----------------
    # ParseHeader trusted the decrypted THA1 sizes: an oversized compressed
    # table size wrapped the i32 fileTableOffset negative, the compat Seek
    # failed (see the PbgFile.cpp patch below), and the ignored result fed
    # EOF garbage into the LZSS decoder. Validate the sizes against the
    # archive length, require the seek, and require an exact-size table
    # read so a bad archive fails the parse instead of spinning the first
    # launch inside RegisterChain. Stage markers name each parse step.
    file(READ "${TH095_STAGE_DIR}/src/pbg/PbgArchive.cpp" _text)
    th095_patch_replace(_text
        "    locals.fileTableBuffer = NULL;"
        "    th095_android_set_launch_stage(\"archive-parse-begin\");\n    locals.fileTableBuffer = NULL;"
        "PbgArchive.cpp parse-begin stage"
    )
    th095_patch_replace(_text
        "    locals.header.encodedFileTableDecompressedSize -= THA1_FILE_TABLE_DECOMPRESSED_SIZE_BIAS;"
        "    th095_android_set_launch_stage(\"archive-parse-header-ok\");\n    locals.header.encodedFileTableDecompressedSize -= THA1_FILE_TABLE_DECOMPRESSED_SIZE_BIAS;"
        "PbgArchive.cpp parse-header stage"
    )
    th095_patch_replace(_text
        [[    locals.size = m_FileAbstraction->GetSize();
    locals.fileTableOffset =
        locals.size - locals.header.encodedFileTableCompressedSize;
    m_FileAbstraction->Seek(locals.fileTableOffset, g_PbgFileSeekModes[0]);]]
        [[    locals.size = m_FileAbstraction->GetSize();
    // Android audit: the decrypted table sizes are untrusted until
    // validated. A compressed size larger than the archive wrapped the
    // i32 offset negative, the seek then failed unchecked, and the LZSS
    // decoder consumed EOF garbage with unbounded output writes.
    if (locals.header.encodedFileTableCompressedSize == 0 ||
        locals.header.encodedFileTableCompressedSize > locals.size)
        goto parse_error;
    locals.fileTableOffset =
        locals.size - locals.header.encodedFileTableCompressedSize;
    if (!m_FileAbstraction->Seek(locals.fileTableOffset, g_PbgFileSeekModes[0]))
        goto parse_error;]]
        "PbgArchive.cpp bounded file-table seek"
    )
    th095_patch_replace(_text
        "    if (m_FileAbstraction->Read(locals.fileTableBuffer, locals.size) == 0)"
        "    if (m_FileAbstraction->Read(locals.fileTableBuffer, locals.size) != locals.size)"
        "PbgArchive.cpp exact file-table read"
    )
    th095_patch_replace(_text
        "    FileSystem::Decrypt(locals.fileTableBuffer, locals.size,"
        "    th095_android_set_launch_stage(\"archive-parse-table-read\");\n    FileSystem::Decrypt(locals.fileTableBuffer, locals.size,"
        "PbgArchive.cpp parse-table stage"
    )
    th095_patch_replace(_text
        [[    free(locals.fileTableBuffer);
    free(locals.decompressedFileTable);
    return true;]]
        [[    free(locals.fileTableBuffer);
    free(locals.decompressedFileTable);
    th095_android_set_launch_stage("archive-parse-done");
    return true;]]
        "PbgArchive.cpp parse-done stage"
    )
    file(WRITE "${TH095_STAGE_DIR}/src/pbg/PbgArchive.cpp" "${_text}")

    # --- Patch: propagate CPbgFile::Seek failures (PbgFile.cpp) --------------
    # CPbgFile::Seek discarded SetFilePointer's (DWORD)-1 failure result and
    # always returned true, so callers could not tell a failed seek (bad
    # offset, lseek error) from a successful one and kept reading at the
    # wrong position. The compat layer already reports the failure; pass it
    # through.
    file(READ "${TH095_STAGE_DIR}/src/pbg/PbgFile.cpp" _text)
    th095_patch_replace(_text
        [[    SetFilePointer(m_hFile, offset, NULL, seekFrom);
    return true;]]
        [[    // Compat SetFilePointer returns (DWORD)-1 on failure (negative
    // offset, lseek error); propagate it instead of reporting success
    // so archive parses stop reading at the wrong offset.
    return SetFilePointer(m_hFile, offset, NULL, seekFrom) != (DWORD)-1;]]
        "PbgFile.cpp propagate Seek failure"
    )
    file(WRITE "${TH095_STAGE_DIR}/src/pbg/PbgFile.cpp" "${_text}")

    # --- Patch: bound LZSS decoder output (Decompress.cpp) -------------------
    # DecompressData trusted the caller's declared decompressed size: the
    # decoder looped until an offset-0 sentinel with no output bound, so
    # garbage input wrote past the destination buffer instead of failing.
    # Cap writes at the declared size and fail cleanly past it; well-formed
    # streams end exactly at the bound and are unaffected.
    file(READ "${TH095_STAGE_DIR}/src/Decompress.cpp" _text)
    th095_patch_replace(_text
        "    u8 *inCursor, *outCursor;"
        "    u8 *inCursor, *outCursor;\n    u8 *outEnd;"
        "Decompress.cpp output-end declaration"
    )
    th095_patch_replace(_text
        "    inCursor = in;\n    outCursor = out;\n    dictHead = 1;"
        "    inCursor = in;\n    outCursor = out;\n    outEnd = out + outSize;\n    dictHead = 1;"
        "Decompress.cpp output-end init"
    )
    th095_patch_replace(_text
        [[#define DECODE_WRITE_BYTE(data)                                                                                        \
    *outCursor++ = (u8)(data);                                                                                         \
    g_LzssDictionary[dictHead] = (u8)(data);                                                                        \
    dictHead = LZSS_DICTPOS_MOD(dictHead, 1);]]
        [[#define DECODE_WRITE_BYTE(data)                                                                                        \
    if (outCursor >= outEnd)                                                                                           \
        return NULL;                                                                                                   \
    *outCursor++ = (u8)(data);                                                                                         \
    g_LzssDictionary[dictHead] = (u8)(data);                                                                           \
    dictHead = LZSS_DICTPOS_MOD(dictHead, 1);]]
        "Decompress.cpp bounded output write"
    )
    file(WRITE "${TH095_STAGE_DIR}/src/Decompress.cpp" "${_text}")



    # --- Patch: Z:\ module paths resolve to the imported game directory ------
    # /proc/self/exe is the app binary on Android, not the game data. The
    # CPbgFile consumer takes the directory of whatever this returns, so a
    # synthetic trailing component keeps <dataDir>/ as the resolved root.
    # upload.cpp: NDK clang19 in C++98 mode does not expose ULLONG_MAX
    # through bionic's <limits.h> ("use of undeclared identifier", CI debug
    # run #4). The value is the all-ones value of the local Wide typedef
    # (unsigned long long), so write it portably.
    file(READ "${TH095_STAGE_DIR}/platform/upload.cpp" _text)
    string(REPLACE
        "numerator <= (ULLONG_MAX-denominator/2)/max"
        "numerator <= ((Wide)-1-denominator/2)/max"
        _text "${_text}")
    file(WRITE "${TH095_STAGE_DIR}/platform/upload.cpp" "${_text}")

    file(READ "${TH095_STAGE_DIR}/platform/paths.cpp" _text)
    th095_patch_replace(_text
        [[#include <limits.h>]]
        [[#include <limits.h>
#include <stdlib.h>
#include <string.h>]]
        "paths.cpp getenv include"
    )
    th095_patch_replace(_text
        [[    char native[PATH_MAX];
    DWORD count = __real_GetModuleFileNameA(module, native, sizeof(native));]]
        [[    char native[PATH_MAX];
    DWORD count = 0;
    const char *dataDir = getenv("TH095_DATA_DIR");
    if (dataDir != NULL && dataDir[0] != '\0')
    {
        // Android: the imported game directory stands in for the module path.
        snprintf(native, sizeof(native), "%s/module", dataDir);
        count = static_cast<DWORD>(strlen(native));
    }
    else
    {
        count = __real_GetModuleFileNameA(module, native, sizeof(native));
    }]]
        "paths.cpp data-dir module path"
    )
    file(WRITE "${TH095_STAGE_DIR}/platform/paths.cpp" "${_text}")
    # snprintf needs stdio.h in paths.cpp.
    file(READ "${TH095_STAGE_DIR}/platform/paths.cpp" _text)
    th095_patch_replace(_text
        [[#include <stdlib.h>
#include <string.h>]]
        [[#include <stdlib.h>
#include <string.h>
#include <stdio.h>]]
        "paths.cpp stdio include"
    )
    file(WRITE "${TH095_STAGE_DIR}/platform/paths.cpp" "${_text}")

    # --- Patch: x87 FSINCOS -> portable C (Android / non-x86) ---------------
    # Upstream guards its other three ANM sin/cos sites with
    # _MSC_VER && _M_IX86 and keeps a C fallback; FromAngleMagnitude has no
    # guard because the i386 lane compiles it with MASM asm blocks. Same
    # semantics as the guarded sites: x = cos(angle)*magnitude,
    # y = sin(angle)*magnitude (the x87 sequence stores cosine first).
    file(READ "${TH095_STAGE_DIR}/src/AnmManager.cpp" _text)
    th095_patch_replace(_text
        [[// This pinned x86 reconstruction deliberately uses the target's single x87
// FSINCOS sequence.  Equivalent C/C++ calls make VC7.1 emit separate CRT
// sin/cos paths and change both intermediate precision and instruction order.
// We therefore accepted inline x87 only for this bounded math primitive; it is
// not a portability implementation and must remain covered by its exact unit.
void Float3::FromAngleMagnitude(f32 angle, f32 magnitude)
{
    __asm
    {
        mov eax, this
        fld angle
        fsincos
        fmul [magnitude]
        fstp [eax]
        fmul [magnitude]
        fstp [eax + 4]
    }
}]]
        [[// This pinned x86 reconstruction deliberately uses the target's single x87
// FSINCOS sequence.  Equivalent C/C++ calls make VC7.1 emit separate CRT
// sin/cos paths and change both intermediate precision and instruction order.
// We therefore accepted inline x87 only for this bounded math primitive; it is
// not a portability implementation and must remain covered by its exact unit.
// Android port: non-x86 builds take the independently tested C fallback,
// matching the guard upstream uses at its other three ANM sin/cos sites
// (docs/ROADMAP.md requires x87 sequences to stay in the i386 lane only).
void Float3::FromAngleMagnitude(f32 angle, f32 magnitude)
{
#if defined(_MSC_VER) && defined(_M_IX86)
    __asm
    {
        mov eax, this
        fld angle
        fsincos
        fmul [magnitude]
        fstp [eax]
        fmul [magnitude]
        fstp [eax + 4]
    }
#else
    this->x = magnitude * static_cast<f32>(cos(angle));
    this->y = magnitude * static_cast<f32>(sin(angle));
#endif
}]]
        "AnmManager.cpp FromAngleMagnitude"
    )
    file(WRITE "${TH095_STAGE_DIR}/src/AnmManager.cpp" "${_text}")

    # AnmManager.cpp includes no math.h, and the C fallback above needs
    # cos()/sin() from it.
    file(READ "${TH095_STAGE_DIR}/src/AnmManager.cpp" _text)
    th095_patch_replace(_text
        [[#include "AnmManager.hpp"
#include "AnmWireFormat.hpp"
#include "diffbuild.hpp"]]
        [[#include <math.h>
#include "AnmManager.hpp"
#include "AnmWireFormat.hpp"
#include "diffbuild.hpp"]]
        "AnmManager.cpp math.h include"
    )
    file(WRITE "${TH095_STAGE_DIR}/src/AnmManager.cpp" "${_text}")

    # --- Patch: ECL location rebasing without u32 pointer truncation ---------
    # File offsets stay u32 in the image; absolute addresses are formed as
    # uintptr_t where they are consumed (64-bit boundary, upstream ROADMAP).
    file(READ "${TH095_STAGE_DIR}/src/EnemyManagerUpdate.cpp" _text)
    th095_patch_replace(_text
        [[    for (index = 0; index < this->eclFile->timelineCount; ++index)
    {
        this->eclFile->timelineLocations[index] +=
            reinterpret_cast<u32>(this->eclFile);
    }

    this->loadedSubroutineLocations = this->eclFile->subroutineLocations;
    for (index = 0; index < this->eclFile->subroutineCount; ++index)
    {
        this->loadedSubroutineLocations[index] +=
            reinterpret_cast<u32>(this->eclFile);
    }
    return ZUN_SUCCESS;]]
        [[    // Android/64-bit port: keep timelineLocations as file-relative
    // offsets; GetLoadedTimeline adds the image base at the use site.
    this->loadedSubroutineLocations = reinterpret_cast<uintptr_t *>(
        malloc(sizeof(uintptr_t) * (this->eclFile->subroutineCount > 0
                                        ? this->eclFile->subroutineCount
                                        : 1)));
    if (this->loadedSubroutineLocations == NULL) return ZUN_ERROR;
    for (index = 0; index < this->eclFile->subroutineCount; ++index)
    {
        this->loadedSubroutineLocations[index] =
            reinterpret_cast<uintptr_t>(this->eclFile) +
            this->eclFile->subroutineLocations[index];
    }
    return ZUN_SUCCESS;]]
        "EnemyManagerUpdate.cpp ECL rebase"
    )
    th095_patch_replace(_text
        [[static __forceinline const PhotoEnemyTimelineInstruction *GetLoadedTimeline(
    const PhotoEclFile *file, i32 index)
{
    return reinterpret_cast<const PhotoEnemyTimelineInstruction *>(
        file->timelineLocations[index]);
}]]
        [[static __forceinline const PhotoEnemyTimelineInstruction *GetLoadedTimeline(
    const PhotoEclFile *file, i32 index)
{
    // File-relative offset + image base (no u32 pointer truncation).
    return reinterpret_cast<const PhotoEnemyTimelineInstruction *>(
        reinterpret_cast<uintptr_t>(file) + file->timelineLocations[index]);
}]]
        "EnemyManagerUpdate.cpp GetLoadedTimeline"
    )
    file(WRITE "${TH095_STAGE_DIR}/src/EnemyManagerUpdate.cpp" "${_text}")

    # --- Patch: .sht descriptor rebasing without u32 pointer truncation ------
    file(READ "${TH095_STAGE_DIR}/src/PhotoGame.cpp" _text)
    th095_patch_replace(_text
        [[        this->shotFile->shotPowerLevels[locals.powerLevelIndex].descriptorLocation +=
            reinterpret_cast<u32>(this->shotFile);
        locals.descriptorCursor = reinterpret_cast<const u8 *>(
            this->shotFile->shotPowerLevels[locals.powerLevelIndex].descriptorLocation);]]
        [[        // File-relative offset; the image base is added at the use site.
        locals.descriptorCursor = reinterpret_cast<const u8 *>(
            reinterpret_cast<uintptr_t>(this->shotFile) +
            this->shotFile->shotPowerLevels[locals.powerLevelIndex].descriptorLocation);]]
        "PhotoGame.cpp sht descriptor rebase"
    )
    file(WRITE "${TH095_STAGE_DIR}/src/PhotoGame.cpp" "${_text}")

    # --- Patch: owned pointer-width subroutine table -------------------------
    # loadedSubroutineLocations now owns a uintptr_t array (filled in Load);
    # free it with the image. The layout oracles in this header are relaxed
    # by the oracle rewrite below.
    file(READ "${TH095_STAGE_DIR}/src/PhotoEnemyEclManager.hpp" _text)
    th095_patch_replace(_text
        [[    u32 *loadedSubroutineLocations;         // +0x004, borrows rebased words in eclFile]]
        [[    uintptr_t *loadedSubroutineLocations;   // owned table of image base + file offset]]
        "PhotoEnemyEclManager.hpp member type"
    )
    th095_patch_replace(_text
        [[        if (this->eclFile != NULL)
        {
            PhotoEclFile *eclFile = this->eclFile;
            free(eclFile);
        }]]
        [[        if (this->loadedSubroutineLocations != NULL)
        {
            free(this->loadedSubroutineLocations);
            this->loadedSubroutineLocations = NULL;
        }
        if (this->eclFile != NULL)
        {
            PhotoEclFile *eclFile = this->eclFile;
            free(eclFile);
        }]]
        "PhotoEnemyEclManager.hpp dtor free"
    )
    th095_patch_replace(_text
        [[#include <stdlib.h>
#include <string.h>]]
        [[#include <stdint.h>
#include <stdlib.h>
#include <string.h>]]
        "PhotoEnemyEclManager.hpp stdint"
    )
    file(WRITE "${TH095_STAGE_DIR}/src/PhotoEnemyEclManager.hpp" "${_text}")

    # --- Rewrite: layout oracles tolerate non-i386 ABIs ---------------------
    # Every `typedef char X[(COND) ? 1 : -1]` layout oracle gains
    # `|| TH095_LAYOUT_RELAXED` (defined by th095_android_port.hpp, which is
    # force-included first). On the exact i386 lane the macro is 0 and
    # upstream enforcement is unchanged.
    file(GLOB_RECURSE _TH095_ORACLE_FILES
        "${TH095_STAGE_DIR}/src/*.hpp" "${TH095_STAGE_DIR}/src/*.cpp")
    foreach(_f IN LISTS _TH095_ORACLE_FILES)
        file(READ "${_f}" _text)
        # Regex, not string(REPLACE): the oracle expression is sometimes
        # written across lines ("? 1\n        : -1];"), and those sites must
        # relax too or their array size stays -1 once pointers are 8 bytes.
        # The replacement keeps the proven single-line shape
        # "cond ? 1 : (-1 || MACRO ? 1 : -1)" which parses as 1 when the
        # macro is on and -1 only when it is off.
        string(REGEX REPLACE "\\? 1[ \t\r\n]*:[ \t\r\n]*-1\\];"
            "? 1 : -1 || TH095_LAYOUT_RELAXED ? 1 : -1];" _after "${_text}")
        if(NOT _after STREQUAL _text)
            file(WRITE "${_f}" "${_after}")
        endif()
    endforeach()

    # --- Sources -------------------------------------------------------------
    # The upstream build-whole.py plan is exactly every .cpp under src/.
    file(GLOB_RECURSE TH095_GAME_SOURCES CONFIGURE_DEPENDS "${TH095_STAGE_DIR}/src/*.cpp")

    add_library(th095 SHARED
        "${TH095_STAGE_DIR}/android/th095_android_main.cpp"
        ${TH095_GAME_SOURCES}
        "${TH095_STAGE_DIR}/backend/d3d8_compat.cpp"
        "${TH095_STAGE_DIR}/backend/d3dx8_compat.cpp"
        "${TH095_STAGE_DIR}/backend/cp932_utf8.cpp"
        "${TH095_STAGE_DIR}/backend/linux_compat.cpp"
        "${TH095_STAGE_DIR}/backend/linux_runtime.cpp"
        "${TH095_STAGE_DIR}/platform/runtime.cpp"
        "${TH095_STAGE_DIR}/platform/wait.cpp"
        "${TH095_STAGE_DIR}/platform/upload.cpp"
        "${TH095_STAGE_DIR}/platform/paths.cpp"
    )

    target_include_directories(th095 PRIVATE
        # linux_runtime.cpp includes "modern/windows_runtime.hpp" from the
        # pinned TH08 backend tree.
        "${CMAKE_CURRENT_SOURCE_DIR}/th08-upstream/src"
        "${TH095_STAGE_DIR}"
        "${TH095_STAGE_DIR}/src"
        "${TH095_STAGE_DIR}/backend"
        "${TH095_STAGE_DIR}/backend/include"
        "${TH095_STAGE_DIR}/platform"
        "${CMAKE_CURRENT_SOURCE_DIR}"
    )

    # C++98, matching scripts/build-native-i386.sh (game TUs) and the
    # backend's g++ -std=c++98 lane. The property overrides the directory's
    # CMAKE_CXX_STANDARD 17. th095_android_port.hpp goes first so
    # TH095_LAYOUT_RELAXED exists before any staged header.
    set_target_properties(th095 PROPERTIES
        CXX_STANDARD 98
        CXX_STANDARD_REQUIRED YES
        CXX_EXTENSIONS NO)
    target_compile_definitions(th095 PRIVATE
        TH08_MODERN_LINUX=1
        _FILE_OFFSET_BITS=64
        _TIME_BITS=64
    )
    target_compile_options(th095 PRIVATE
        -O0
        # Controller.cpp uses MSVC __if_exists/__assume; upstream's game lane
        # compiles with -fms-extensions (build-native-i386.sh) and the NDK
        # clang accepts the same flag. The MASM asm-blocks flag stays dropped.
        -fms-extensions
        -fno-strict-aliasing
        -Wno-write-strings
        -Wno-unknown-pragmas
        -Wno-unused-parameter
        -Wno-unused-variable
        -Wno-sign-compare
        -Wno-return-type
        "-D__forceinline=inline __attribute__((always_inline))"
        # SHELL:-include, not bare -include: CMake de-duplicates identical
        # compile-option items, and the three plain "-include" tokens are
        # identical - only the first survived into build.ninja, turning the
        # other two headers into stray input files ("clang++: error: cannot
        # specify -o when generating multiple output files", CI debug run #3).
        "SHELL:-include ${CMAKE_CURRENT_SOURCE_DIR}/th095_android_port.hpp"
        "SHELL:-include ${TH095_STAGE_DIR}/backend/linux_compat.hpp"
        "SHELL:-include ${TH095_STAGE_DIR}/platform/th095-apis.hpp"
    )

    target_link_libraries(th095 PRIVATE
        SDL2::SDL2
        SDL2_image::SDL2_image
        SDL2_ttf::SDL2_ttf
        GLESv2
        EGL
        android
        log
        m
        dl
    )

    # Same path translation the ELF32 preview links in
    # scripts/build-native-i386.sh.
    target_link_options(th095 PRIVATE
        -Wl,--wrap=GetModuleFileNameA
        -Wl,--wrap=CreateFileA
        -Wl,--wrap=WaitForSingleObject
        -Wl,-z,max-page-size=16384
    )
else()
    # Stub libth095.so: exports JNI_OnLoad so the library can be loaded, but
    # TH09.5 gameplay is unavailable until the upstream sources are fetched.
    add_library(th095 SHARED "${CMAKE_CURRENT_SOURCE_DIR}/th095_stub.cpp")
    target_compile_features(th095 PRIVATE cxx_std_17)
    target_compile_definitions(th095 PRIVATE __ANDROID__=1 TH095_ANDROID=1)
    target_link_libraries(th095 PRIVATE log)
    target_link_options(th095 PRIVATE -Wl,-z,max-page-size=16384)
endif()

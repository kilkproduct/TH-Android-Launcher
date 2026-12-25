// Host test for the Android storage adapter (th06_android_storage.cpp).
//
// Runs the adapter against the pinned engine's real PBG3 reader, so it fails if
// the adapter and the engine's expectations ever diverge: basename extraction,
// archive scan, save/data root separation, and path-escape refusal.
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <string>
#include <vector>

#include "graphics/GfxInterface.hpp"

// The engine's viewport helpers reference this global; this test never renders.
GfxInterface *g_GfxBackend = nullptr;

#include "pbg3_test_fixture.hpp"
#include "pbg3/Pbg3Archive.hpp"
#include "th06_android_storage_extra.hpp"

extern "C" void th06_android_storage_set_paths(const char*, const char*, const char*);
extern "C" void th06_android_record_fatal(const char*);
extern "C" const char* th06_android_fatal_message(void);
extern Pbg3Archive **g_Pbg3Archives;
extern u32 g_LastFileSize;
extern "C" const char *th06_android_storage_failure(void);

namespace FileSystem {
u8 *OpenPath(const char *filepath, int isExternalResource);
FILE *FopenUTF8(const char *filepath, const char *mode);
int WriteDataToFile(const char *path, const void *data, std::size_t size);
}

// The adapter reports failures through SDL_Log so a phone user can see why a
// launch bailed. This host target links no SDL2, so capture those calls instead:
// the test can then assert that a missing archive is reported rather than silent.
static std::string g_lastSdlLog;
extern "C" void SDL_LogError(int, const char *format, ...)
{
    char buffer[512] = {0};
    va_list args;
    va_start(args, format);
    std::vsnprintf(buffer, sizeof(buffer), format, args);
    va_end(args);
    g_lastSdlLog = buffer;
}
extern "C" void SDL_LogInfo(int, const char *, ...) {}

static int failures = 0;
static void check(bool ok, const char *what) {
    std::printf("%s  %s\n", ok ? "PASS" : "FAIL", what);
    if (!ok) ++failures;
}

int main() {
    using namespace th06::testfixture;
    const auto dataRoot = std::string("/tmp/th06-adapter-test");
    const auto saveRoot = std::string("/tmp/th06-adapter-save");
    const auto overlayRoot = std::string("/tmp/th06-adapter-overlay");
    std::filesystem::remove_all(dataRoot);
    std::filesystem::remove_all(saveRoot);
    std::filesystem::remove_all(overlayRoot);
    std::filesystem::create_directories(dataRoot);
    std::filesystem::create_directories(saveRoot);
    std::filesystem::create_directories(overlayRoot);
    th06_android_storage_set_paths(dataRoot.c_str(), saveRoot.c_str(), overlayRoot.c_str());

    // 3b. The font and the WAV header are opened directly, not through the file
    //     abstraction, so they need an absolute path. A bare relative name here
    //     is what made the font fail to load, which aborts startup before any
    //     frame is drawn: the app appeared to close when Play was pressed.
    {
        const std::string font = "MSGOTHIC.TTC";
        {
            std::FILE* handle = std::fopen((dataRoot + "/" + font).c_str(), "wb");
            check(handle != nullptr, "test font file created");
            if (handle != nullptr) {
                std::fputs("font-bytes", handle);
                std::fclose(handle);
            }
        }
        const std::string resolved = FileSystem::ResolveDataPath("msgothic.ttc");
        check(!resolved.empty(), "font path resolves instead of staying relative");
        check(resolved.front() == '/', "font path is absolute");
        check(resolved.find(dataRoot) == 0, "font path is inside the imported data root");
        check(resolved.find(font) != std::string::npos,
              "font path uses the name present on disk");
        check(std::fopen(resolved.c_str(), "rb") != nullptr, "resolved font path opens");

        // The WAV is loaded with a directory component, so it resolves directly
        // under the data root rather than through the archive-name index.
        const std::string wav = FileSystem::ResolveDataPath("bgm/th06_01.wav");
        check(wav.find(dataRoot) == 0 && wav.find("bgm/th06_01.wav") != std::string::npos,
              "wav path resolves under the data root");
        check(FileSystem::ResolveDataPath("../escape.ttf").empty(), "font path traversal refused");
        check(FileSystem::ResolveDataPath("/etc/passwd").empty(), "absolute font path refused");

        // Music. The importer installs TH06's tracks flat -- one copy of
        // th06_01.wav beside the archives -- because the data index is one
        // directory deep, while the engine asks for bgm/th06_01.wav and is the
        // only reader of BGM audio (SoundPlayer::LoadWav). Answering that request
        // with a path that does not exist left every install playing silently, so
        // the flat copy has to be found. Spelling differs per install, hence the
        // upper-case fixture: the lookup is the same ranked, case-insensitive one
        // FopenUTF8 uses.
        {
            FILE *flat = std::fopen((dataRoot + "/TH06_01.WAV").c_str(), "wb");
            check(flat != nullptr, "flat music track created");
            if (flat != nullptr) {
                std::fputs("RIFF", flat);
                std::fclose(flat);
            }
            const std::string track = FileSystem::ResolveDataPath("bgm/th06_01.wav");
            check(track == dataRoot + "/TH06_01.WAV",
                  "flat music track answers the engine's bgm/ request");
            check(std::fopen(track.c_str(), "rb") != nullptr, "resolved music track opens");

            // When the install really does keep bgm/ (the original layout), that
            // file wins: it is the exact path the engine asked for.
            std::filesystem::create_directories(dataRoot + "/bgm");
            FILE *nested = std::fopen((dataRoot + "/bgm/th06_01.wav").c_str(), "wb");
            check(nested != nullptr, "nested music track created");
            if (nested != nullptr) {
                std::fputs("RIFF", nested);
                std::fclose(nested);
            }
            const std::string exact = FileSystem::ResolveDataPath("bgm/th06_01.wav");
            check(exact == dataRoot + "/bgm/th06_01.wav",
                  "a real bgm/ directory still wins over the flat copy");
            std::filesystem::remove(dataRoot + "/bgm/th06_01.wav");
            std::filesystem::remove(dataRoot + "/TH06_01.WAV");
        }
    }

    // Translated archives live in the languages dir now. The index must
    // prefer the overlay copy of an archive role over the original beside
    // it; otherwise ranking calls the pair ambiguous and the engine opens
    // the untranslated archive. Loose overlay files likewise resolve under
    // the languages dir ahead of a legacy <data>/thpatch/ install.
    {
        auto writeFile = [](const std::string& path, const char* bytes) {
            std::FILE* handle = std::fopen(path.c_str(), "wb");
            check(handle != nullptr, "overlay fixture created");
            if (handle != nullptr) {
                std::fputs(bytes, handle);
                std::fclose(handle);
            }
        };
        writeFile(dataRoot + "/KOUMAKYO_TL.dat", "original-archive");
        writeFile(overlayRoot + "/KOUMAKYO_TL.dat", "translated-archive");
        writeFile(overlayRoot + "/title02.png", "translated-title");
        std::filesystem::create_directories(dataRoot + "/thpatch");
        writeFile(dataRoot + "/thpatch/title02.png", "legacy-title");
        // A relaunch re-sets the paths, which rescans the index.
        th06_android_storage_set_paths(dataRoot.c_str(), saveRoot.c_str(), overlayRoot.c_str());

        const std::string resolved = FileSystem::ResolveDataPath("KOUMAKYO_TL.dat");
        check(resolved == overlayRoot + "/KOUMAKYO_TL.dat",
              "translated archive in the languages dir shadows the original");

        u8* loose = FileSystem::OpenPath("title02.png", 0);
        check(loose != nullptr, "loose overlay file opens");
        if (loose != nullptr) {
            check(std::string(reinterpret_cast<const char*>(loose), g_LastFileSize) == "translated-title",
                  "loose file comes from the languages dir, not the legacy folder");
            std::free(loose);
        }
    }


    // Build a real PBG3 archive: header (padded to a byte boundary, then to the
    // table offset), then the entry table at that exact byte offset.
    {
        const std::uint32_t tableOffset = 0x40;
        BitWriter header;
        header.byte('P'); header.byte('B'); header.byte('G'); header.byte('3');
        header.varint(1);            // one entry
        header.varint(tableOffset);  // table offset
        header.pad_to_byte();
        std::vector<std::uint8_t> bytes = header.bytes();
        bytes.resize(tableOffset, 0);

        BitWriter table;
        table.varint(0); table.varint(0); table.varint(0);
        table.varint(0x38);          // dataOffset: inside the header padding
        table.varint(3);             // payload length
        for (const char *c = "hello.bin"; *c != '\0'; ++c) {
            table.byte(static_cast<std::uint8_t>(*c));
        }
        table.byte(0);
        table.pad_to_byte();
        const auto tableBytes = table.bytes();
        bytes.insert(bytes.end(), tableBytes.begin(), tableBytes.end());

        // Payload must be a real LZSS stream: three literal bytes, each as
        // flag bit 1 followed by the 8 data bits, then the end marker
        // (flag bit 0 + 13-bit offset 0).
        BitWriter payload;
        for (const char c : {'Z', 'U', 'N'}) {
            payload.bit(true);
            payload.integer(8, static_cast<std::uint32_t>(static_cast<unsigned char>(c)));
        }
        payload.bit(false);
        payload.integer(13, 0);
        payload.pad_to_byte();
        const auto payloadBytes = payload.bytes();
        std::memcpy(bytes.data() + 0x38, payloadBytes.data(), payloadBytes.size());
        // Grow only: resizing down would truncate the entry table that was
        // appended above.
        const std::size_t needed = 0x38 + payloadBytes.size();
        if (bytes.size() < needed) {
            bytes.resize(needed, 0);
        }

        // Deliberately NOT the name the engine asks for: the aliases below
        // must still answer a request for 紅魔郷CM.DAT.
        FILE *f = std::fopen((dataRoot + "/th06c_CM.DAT").c_str(), "wb");
        std::fwrite(bytes.data(), 1, bytes.size(), f);
        std::fclose(f);
    }

    // 1. Loose file read resolves inside the data root.
    {
        FILE *f = std::fopen((dataRoot + "/loose.cfg").c_str(), "wb");
        std::fputs("abc", f); std::fclose(f);
        u8 *data = FileSystem::OpenPath("loose.cfg", 1);
        check(data != nullptr && std::memcmp(data, "abc", 3) == 0, "loose file read from data root");
        std::free(data);
    }

    // 2. Archive entry resolves through the engine's PBG3 reader.
    {
        static Pbg3Archive *archives[0x10] = {nullptr};
        g_Pbg3Archives = archives;
        archives[0] = new Pbg3Archive;
        // The engine only ever asks for the canonical name; the file on disk is
        // th06c_CM.DAT, which is how 1.02h installs are actually spelled.
        const int loaded = archives[0]->Load("紅魔郷CM.DAT");  // relative: engine convention
        check(loaded != 0, "real PBG3 archive loaded by engine code");
        if (loaded == 0) {
            std::printf("\n%s\n", "SKIPPED archive lookups: archive did not load");
            return 1;
        }
        // Entry lookup (basename extraction + archive scan) is the adapter's
        // job. Payload decompression is the engine's LZSS reader and is covered
        // by real game data, not by a synthetic stream here.
        const int idx = archives[0]->FindEntry("hello.bin");
        check(idx >= 0, "archive entry found by basename");
        check(archives[0]->GetEntrySize(static_cast<u32>(idx)) == 3, "entry size reported");
    }

    // 3. Archive aliases: the canonical names the engine asks for resolve to the
    //    user's actual spelling, which is what kept Play from exiting at startup
    //    when the install used th06c_/KOUMAKYO_ names.
    {
        struct Alias { const char *asked; const char *expected; };
        const Alias aliases[] = {
            {"紅魔郷CM.DAT", "th06c_CM.DAT"},
            {"紅魔郷IN.DAT", nullptr},   // absent: must not invent a match
            {"KOUMAKYO_CM.dat", "th06c_CM.DAT"},
        };
        for (const auto &alias : aliases) {
            u8 *data = FileSystem::OpenPath(alias.asked, 1);
            if (alias.expected == nullptr) {
                check(data == nullptr, "absent archive is not invented");
                check(g_lastSdlLog.find(alias.asked) != std::string::npos,
                      "missing archive is reported with its requested name");
            } else {
                check(data != nullptr && g_LastFileSize > 0, "canonical archive name resolves to on-disk spelling");
            }
            std::free(data);
        }
    }

    // 3. A missing required archive is recorded for the launcher, and is
    //    cleared once reported so a later launch is not blamed for it.
    {
        check(std::strlen(th06_android_storage_failure()) > 0, "missing required archive is recorded");
        check(std::string(th06_android_storage_failure()).find("IN") != std::string::npos,
              "recorded failure names the file the engine asked for");

        // A missing music archive is not a startup failure: thbgm.dat is imported
        // separately and the engine falls back to silence. Start from a cleared
        // record, otherwise the earlier missing archive above is still blamed.
        th06_android_storage_set_paths(dataRoot.c_str(), saveRoot.c_str(), overlayRoot.c_str());
        check(FileSystem::OpenPath("thbgm.dat", 0) == nullptr, "missing music archive opens as absent");
        check(std::strlen(th06_android_storage_failure()) == 0,
              "missing thbgm.dat is not treated as a startup failure");

        // A missing sound effect or MIDI is not a startup failure.
        th06_android_storage_set_paths(dataRoot.c_str(), saveRoot.c_str(), overlayRoot.c_str());
        check(std::strlen(th06_android_storage_failure()) == 0, "reset clears an earlier failure");
        check(FileSystem::OpenPath("bgm/th06_01.mid", 0) == nullptr, "missing midi opens as absent");
        check(std::strlen(th06_android_storage_failure()) == 0,
              "missing music is not treated as a startup failure");
    }

    // 3c. A failure that is not a missing file still has to reach the screen.
    //     The engine reports those through GameErrorContext::Fatal, which upstream
    //     only writes to log.txt before main() returns and the activity closes.
    {
        th06_android_storage_set_paths(dataRoot.c_str(), saveRoot.c_str(), overlayRoot.c_str());
        check(std::string(th06_android_fatal_message()).empty(), "no fatal message before a failure");
        th06_android_record_fatal("error : \u30c7\u30fc\u30bf\u30d5\u30a1\u30a4\u30eb\u304c\u5b58\u5728\u3057\u307e\u305b\u3093\r\nsecond line\n");
        const std::string first = th06_android_fatal_message();
        check(!first.empty(), "fatal message is recorded");
        check(first.find('\n') == std::string::npos, "only the first line is kept");
        check(first.find('\r') == std::string::npos, "trailing carriage return is trimmed");
        th06_android_record_fatal("a later, less useful message");
        check(std::string(th06_android_fatal_message()) == first, "the first message wins");
        // A fresh launch must not inherit the previous launch's failure.
        th06_android_storage_set_paths(dataRoot.c_str(), saveRoot.c_str(), overlayRoot.c_str());
        check(std::string(th06_android_fatal_message()).empty(), "a new launch clears the message");
    }

    // 4. Traversal and absolute paths are refused.
    check(FileSystem::FopenUTF8("../../etc/passwd", "rb") == nullptr, "parent traversal refused");
    check(FileSystem::FopenUTF8("/etc/passwd", "rb") == nullptr, "absolute path refused");

    // 4. Writes land in the save root, not the data root.
    {
        const char payload[2] = {'O','K'};
        check(FileSystem::WriteDataToFile("log.txt", payload, 2) == 0, "write succeeds");
        check(std::filesystem::exists(saveRoot + "/log.txt"), "write landed in save root");
        check(!std::filesystem::exists(dataRoot + "/log.txt"), "write did not land in data root");
    }

    std::printf("\n%s\n", failures == 0 ? "ALL ADAPTER CHECKS PASS" : "FAILURES PRESENT");
    return failures == 0 ? 0 : 1;
}

// ZunMath's viewport helpers reference the engine's global backend. This test
// never renders, so the host target supplies a null g_GfxBackend.

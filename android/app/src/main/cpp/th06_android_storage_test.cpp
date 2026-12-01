// Host test for the Android storage adapter (th06_android_storage.cpp).
//
// Runs the adapter against the pinned engine's real PBG3 reader, so it fails if
// the adapter and the engine's expectations ever diverge: basename extraction,
// archive scan, save/data root separation, and path-escape refusal.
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

extern "C" void th06_android_storage_set_paths(const char*, const char*);
extern Pbg3Archive **g_Pbg3Archives;

namespace FileSystem {
u8 *OpenPath(const char *filepath, int isExternalResource);
FILE *FopenUTF8(const char *filepath, const char *mode);
int WriteDataToFile(const char *path, const void *data, std::size_t size);
}

static int failures = 0;
static void check(bool ok, const char *what) {
    std::printf("%s  %s\n", ok ? "PASS" : "FAIL", what);
    if (!ok) ++failures;
}

int main() {
    using namespace th06::testfixture;
    const auto dataRoot = std::string("/tmp/th06-adapter-test");
    const auto saveRoot = std::string("/tmp/th06-adapter-save");
    std::filesystem::remove_all(dataRoot);
    std::filesystem::remove_all(saveRoot);
    std::filesystem::create_directories(dataRoot);
    std::filesystem::create_directories(saveRoot);
    th06_android_storage_set_paths(dataRoot.c_str(), saveRoot.c_str());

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

        FILE *f = std::fopen((dataRoot + "/紅魔郷CM.DAT").c_str(), "wb");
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

    // 3. Traversal and absolute paths are refused.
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

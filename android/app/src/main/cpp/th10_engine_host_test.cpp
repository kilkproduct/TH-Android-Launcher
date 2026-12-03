// Host-side integration tests for TH10's upstream C++17 engine & file host
// using synthetic THA1 fixtures (no copyrighted game data).
//
// Verifies:
// 1. Upstream 64-bit LP64 text formatting, archive seek, and stage table.
// 2. Round-trip compatibility between th10_archive_validator and the real
//    th10::browser::FileSystem + th10::ResourceArchive + th10::ResourceFiles.
// 3. Strict data/save directory isolation in src/FileHost.cpp (reads th10.dat
//    from data/, writes th10.cfg & replay/ only into save/).
#include "th10_archive_validator.hpp"
#include "game/ArchiveStreams.hpp"
#include "game/ResourceFiles.hpp"
#include "game/TextFormat.hpp"
#include "platform/FileSystem.hpp"
#include "platform/MenuData.hpp"
#include "src/Platform.hpp"

#include <algorithm>
#include <cassert>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

namespace th10::host {
Paths& paths() {
    static Paths instance;
    return instance;
}
void locate_data(int, char**) {}
void log(const char*, ...) {}
bool exists(const std::string& path) {
    struct stat st {};
    return stat(path.c_str(), &st) == 0;
}
bool make_directory(const std::string& path) {
    return mkdir(path.c_str(), 0755) == 0 || exists(path);
}
bool read_file(const std::string&, std::vector<u8>&, u64) { return false; }
bool write_file(const std::string&, const u8*, size_t) { return false; }
double seconds() { return 0.0; }
} // namespace th10::host

extern "C" {
th10::browser::FileSystem* files_create();
void files_destroy(th10::browser::FileSystem*);
th10::u32 files_attach(th10::browser::FileSystem*, const char*);
void sdl_files_root(th10::u32);
th10::u32 sdl_file_handles();
}

namespace {

using namespace th10;

void write_le32(std::vector<u8>& out, u32 value) {
    out.push_back(static_cast<u8>(value & 0xffu));
    out.push_back(static_cast<u8>((value >> 8u) & 0xffu));
    out.push_back(static_cast<u8>((value >> 16u) & 0xffu));
    out.push_back(static_cast<u8>((value >> 24u) & 0xffu));
}

struct HeapCodecMemory final : CodecMemory {
    u8* allocate_bytes(u32 n) override { return static_cast<u8*>(std::malloc(n)); }
    void release_bytes(void* p) override { std::free(p); }
};

class BitWriter {
public:
    void write_bit(u32 bit) {
        if (bit) cur_ = static_cast<u8>(cur_ | mask_);
        mask_ >>= 1u;
        if (mask_ == 0u) {
            out_.push_back(cur_);
            cur_ = 0u;
            mask_ = 0x80u;
        }
    }
    void write_bits(u32 value, u32 count) {
        while (count-- > 0u) write_bit((value >> count) & 1u);
    }
    std::vector<u8> finish() {
        if (mask_ != 0x80u) {
            out_.push_back(cur_);
            cur_ = 0u;
            mask_ = 0x80u;
        }
        return out_;
    }

private:
    std::vector<u8> out_;
    u8 cur_ = 0u;
    u8 mask_ = 0x80u;
};

std::vector<u8> encode_lzss_literals(const std::vector<u8>& raw) {
    BitWriter writer;
    for (u8 b : raw) {
        writer.write_bit(1u);
        writer.write_bits(b, 8u);
    }
    writer.write_bit(0u);
    writer.write_bits(0u, 13u);
    return writer.finish();
}

constexpr ArchiveCipher kEntryCiphers[8] = {
    {0x1b, 0x37, 0xaa, 64, 10240},  {0x51, 0xe9, 0xbb, 64, 12288},
    {0xc1, 0x51, 0xcc, 128, 12800}, {3, 0x19, 0xdd, 1024, 30720},
    {0xab, 0xcd, 0xee, 512, 10240}, {0x12, 0x34, 0xff, 128, 12800},
    {0x35, 0x97, 0x11, 128, 10240}, {0x99, 0x37, 0x77, 1024, 8192},
};

struct SyntheticFile {
    std::string name;
    std::vector<u8> payload;
};

std::vector<u8> build_real_tha1(const std::vector<SyntheticFile>& files) {
    HeapCodecMemory mem;
    std::vector<u8> body(16u, 0u);
    std::vector<u8> index;

    for (const auto& f : files) {
        const auto offset = static_cast<u32>(body.size());
        // Store uncompressed payload encrypted with the entry's name-derived cipher.
        std::vector<u8> enc = f.payload;
        u8 sum = 0u;
        for (char c : f.name) sum = static_cast<u8>(sum + static_cast<u8>(c));
        const auto& cipher = kEntryCiphers[sum & 7u];
        transform_resource(
            enc.data(),
            static_cast<i32>(enc.size()),
            cipher.key,
            cipher.step,
            cipher.block,
            cipher.limit,
            true,
            mem);
        body.insert(body.end(), enc.begin(), enc.end());

        for (char c : f.name) index.push_back(static_cast<u8>(c));
        const std::size_t padded = (f.name.size() + 4u) & ~std::size_t(3u);
        index.resize(index.size() + (padded - f.name.size()), 0u);
        write_le32(index, offset);
        write_le32(index, static_cast<u32>(f.payload.size()));
        write_le32(index, 0u);
    }

    std::vector<u8> packed = encode_lzss_literals(index);
    transform_resource(
        packed.data(),
        static_cast<i32>(packed.size()),
        0x3eu,
        0x9bu,
        128,
        static_cast<i32>(packed.size()),
        true,
        mem);

    std::vector<u8> header;
    write_le32(header, 0x31414854u);
    write_le32(header, static_cast<u32>(index.size()) + 0x075bcd15u);
    write_le32(header, static_cast<u32>(packed.size()) + 0x3ade68b1u);
    write_le32(header, static_cast<u32>(files.size()) - 0xf7e7f8acu);
    transform_resource(header.data(), 16, 0x1bu, 0x37u, 16, 16, true, mem);

    std::memcpy(body.data(), header.data(), 16u);
    body.insert(body.end(), packed.begin(), packed.end());
    return body;
}

void test_text_format_and_stage_table() {
    static const char reimu[] = "Reimu";
    std::string sanae = "Sanae";
    const u32 words[]{pointer_handle(reimu), 10u, pointer_handle(sanae.c_str()), 0u};
    char out[128]{};
    assert(format_text(out, sizeof(out), "%s %d %s %s", words, 4u) > 0);
    assert(std::strcmp(out, "Reimu 10 Sanae (null)") == 0);

    const auto* stages = browser::menu_data(false).stages;
    assert(stages != nullptr);
    const char* stage1_std = reinterpret_cast<const char*>(stages[1].resources[1]);
    assert(std::strcmp(stage1_std, "stage01.std") == 0);
}

void test_archive_seek() {
    HeapCodecMemory mem;
    ArchiveMemoryStream s;
    s.initialize(false);
    s.length = 64u;
    s.bytes = mem.allocate_bytes(64u);
    for (u32 i = 0u; i < 64u; ++i) s.bytes[i] = static_cast<u8>(i);
    s.cursor = s.bytes;
    u8 buf[4]{};
    assert(s.seek(10, 0));
    assert(s.position() == 10u);
    assert(s.read(buf, 2u) == 2u && buf[0] == 10u && buf[1] == 11u);
    assert(s.seek(-1, 2));
    assert(s.position() == 63u);
    assert(!s.seek(64, 0));
    s.close(mem);
}

void test_tha1_roundtrip_and_save_isolation() {
    namespace fs = std::filesystem;
    const fs::path root =
        fs::temp_directory_path() / ("th10_host_test_" + std::to_string(getpid()));
    fs::remove_all(root);
    const fs::path data_dir = root / "games" / "th10";
    const fs::path save_dir = root / "saves" / "th10";
    fs::create_directories(data_dir);
    fs::create_directories(save_dir);

    const std::vector<u8> fmt_payload = {'F', 'M', 'T', '0', 1, 2, 3, 4, 5, 6, 7, 8};
    const std::vector<u8> tha1 = build_real_tha1({
        {"sig.anm", {'S', 'I', 'G', '0', 0, 1, 2, 3}},
        {"front.anm", {'F', 'R', 'N', 'T', 4, 5, 6, 7}},
        {"thbgm.fmt", fmt_payload},
        {"stage01.std", {'S', 'T', '0', '1', 8, 9, 10, 11}},
    });

    // 1. Archive validator must accept the real-format synthetic THA1.
    assert(th10::importcheck::is_valid_tha1_content(tha1.data(), tha1.size()));

    // Write th10.dat into isolated read-only data_dir.
    {
        std::ofstream out(data_dir / "th10.dat", std::ios::binary);
        out.write(reinterpret_cast<const char*>(tha1.data()), static_cast<std::streamsize>(tha1.size()));
    }

    host::paths().data = data_dir.string();
    host::paths().save = save_dir.string();
    sdl_files_root(0u);
    assert(fs::is_directory(save_dir / "replay"));

    // 2. Real TH10 FileSystem + ResourceArchive must attach and read from th10.dat.
    browser::FileSystem* files = files_create();
    assert(files != nullptr);
    assert(files_attach(files, "th10.dat") != 0u);

    ResourceFiles rf{*files};
    u32 read_size = 0u;
    u8* loaded = rf.load("../../bgm/thbgm.fmt", &read_size, false);
    assert(loaded != nullptr);
    assert(read_size == fmt_payload.size());
    assert(std::memcmp(loaded, fmt_payload.data(), fmt_payload.size()) == 0);
    files->release_bytes(loaded);

    // 3. Writes (th10.cfg, replay/) must go to save_dir, NEVER data_dir.
    const u8 cfg_bytes[8] = {0x10, 0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06};
    assert(rf.save("th10.cfg", cfg_bytes, sizeof(cfg_bytes), 0u) == 0);
    assert(fs::is_regular_file(save_dir / "th10.cfg"));
    assert(!fs::exists(data_dir / "th10.cfg"));

    const u8 replay_bytes[4] = {'T', '1', '0', 'R'};
    assert(rf.save("replay/th10_01.rpy", replay_bytes, sizeof(replay_bytes), 0u) == 0);
    assert(fs::is_regular_file(save_dir / "replay" / "th10_01.rpy"));
    assert(!fs::exists(data_dir / "replay"));

    // Save dir must shadow data dir on read.
    u32 cfg_size = 0u;
    u8* cfg_read = rf.load("th10.cfg", &cfg_size, true);
    assert(cfg_read != nullptr && cfg_size == sizeof(cfg_bytes));
    assert(std::memcmp(cfg_read, cfg_bytes, sizeof(cfg_bytes)) == 0);
    files->release_bytes(cfg_read);

    files_destroy(files);

    assert(sdl_file_handles() == 0u);
    fs::remove_all(root);
}

// Regression test against real ZUN 0x4359b0 LZSS encoding (ResourceEncoder::encode_lzss),
// which writes backreferences and only flushes complete output bytes so the trailing
// 14-bit zero terminator relies on EOF zero-fill. Exercises 30 distinct entry counts to
// cover every trailing bit alignment (0..7) and every 128-byte cipher tail remainder
// (< 32, odd, even, multi-block).
void test_real_zun_lzss_validator_parity() {
    namespace fs = std::filesystem;
    HeapCodecMemory mem;
    const fs::path root =
        fs::temp_directory_path() / ("th10_zun_lzss_test_" + std::to_string(getpid()));
    fs::remove_all(root);
    const fs::path data_dir = root / "games" / "th10";
    const fs::path save_dir = root / "saves" / "th10";
    fs::create_directories(data_dir);
    fs::create_directories(save_dir);
    host::paths().data = data_dir.string();
    host::paths().save = save_dir.string();
    sdl_files_root(0u);

    std::vector<u8> dict(8192u, 0u);
    std::vector<LzssSearchNode> nodes(8193u);
    LzssSearch search{nodes.data(), dict.data()};

    for (int extra = 0; extra < 30; ++extra) {
        std::vector<SyntheticFile> files = {
            {"th10_100a.ver", {}},
            {"sig.anm", {'S', 'I', 'G', '0', 1, 2, 3, 4}},
            {"front.anm", {'F', 'R', 'N', 'T', 5, 6, 7, 8}},
            {"title.anm", {'T', 'I', 'T', 'L', 9, 10, 11, 12}},
            {"thbgm.fmt", {'B', 'G', 'M', 'F', 13, 14, 15, 16}},
            {"stage01.std", {'S', 'T', '0', '1', 17, 18, 19, 20}},
            {"stgenm01.anm", {'E', 'N', '0', '1', 21, 22, 23, 24}},
            {"st01logo.anm", {'L', 'G', '0', '1', 25, 26, 27, 28}},
            {"stage01.ecl", {'E', 'C', '0', '1', 29, 30, 31, 32}},
        };
        for (int i = 0; i < extra; ++i) {
            files.push_back({"se_extra_" + std::to_string(i) + ".wav", {static_cast<u8>(i), 1, 2, 3}});
        }

        std::vector<u8> body(16u, 0u);
        std::vector<u8> index;
        for (const auto& f : files) {
            const auto offset = static_cast<u32>(body.size());
            std::vector<u8> enc = f.payload;
            if (!enc.empty()) {
                u8 sum = 0u;
                for (char c : f.name) sum = static_cast<u8>(sum + static_cast<u8>(c));
                const auto& cipher = kEntryCiphers[sum & 7u];
                transform_resource(
                    enc.data(),
                    static_cast<i32>(enc.size()),
                    cipher.key,
                    cipher.step,
                    cipher.block,
                    cipher.limit,
                    true,
                    mem);
                body.insert(body.end(), enc.begin(), enc.end());
            }
            for (char c : f.name) index.push_back(static_cast<u8>(c));
            const std::size_t padded = (f.name.size() + 4u) & ~std::size_t(3u);
            index.resize(index.size() + (padded - f.name.size()), 0u);
            write_le32(index, offset);
            write_le32(index, static_cast<u32>(f.payload.size()));
            write_le32(index, 0u);
        }

        std::fill(dict.begin(), dict.end(), 0u);
        u32 packed_len = 0u;
        u8* packed_raw = encode_lzss(
            index.data(),
            static_cast<i32>(index.size()),
            packed_len,
            search,
            mem);
        assert(packed_raw != nullptr && packed_len > 0u);
        std::vector<u8> packed(packed_raw, packed_raw + packed_len);
        mem.release_bytes(packed_raw);

        transform_resource(
            packed.data(),
            static_cast<i32>(packed.size()),
            0x3eu,
            0x9bu,
            128,
            static_cast<i32>(packed.size()),
            true,
            mem);

        std::vector<u8> header;
        write_le32(header, 0x31414854u);
        write_le32(header, static_cast<u32>(index.size()) + 0x075bcd15u);
        write_le32(header, static_cast<u32>(packed.size()) + 0x3ade68b1u);
        write_le32(header, static_cast<u32>(files.size()) - 0xf7e7f8acu);
        transform_resource(header.data(), 16, 0x1bu, 0x37u, 16, 16, true, mem);

        std::memcpy(body.data(), header.data(), 16u);
        body.insert(body.end(), packed.begin(), packed.end());

        // 1. Validator must accept every ZUN-encoded archive.
        assert(th10::importcheck::is_valid_tha1_content(body.data(), body.size()));

        // 2. Real TH10 engine must also attach & read thbgm.fmt from it.
        if (extra == 0 || extra == 7 || extra == 29) {
            {
                std::ofstream out(data_dir / "th10.dat", std::ios::binary | std::ios::trunc);
                out.write(
                    reinterpret_cast<const char*>(body.data()),
                    static_cast<std::streamsize>(body.size()));
            }
            browser::FileSystem* fs_obj = files_create();
            assert(fs_obj != nullptr);
            assert(files_attach(fs_obj, "th10.dat") != 0u);
            ResourceFiles rf{*fs_obj};
            u32 read_size = 0u;
            u8* loaded = rf.load("../../bgm/thbgm.fmt", &read_size, false);
            assert(loaded != nullptr && read_size == 8u);
            assert(std::memcmp(loaded, "BGMF", 4u) == 0);
            fs_obj->release_bytes(loaded);
            files_destroy(fs_obj);
        }
    }

    assert(sdl_file_handles() == 0u);
    fs::remove_all(root);
}

} // namespace

int main() {
    test_text_format_and_stage_table();
    test_archive_seek();
    test_tha1_roundtrip_and_save_isolation();
    test_real_zun_lzss_validator_parity();
    return 0;
}

#include "th18_assets.hpp"

#include <algorithm>
#include <cctype>
#include <cstring>

namespace touhou::th18 {
namespace {

constexpr std::size_t kBgmFmtRecordSize = 52u;
constexpr std::uint32_t kThtxMagic = 0x58544854u; // "THTX" LE
constexpr std::size_t kMaxTextureDim = 4096u;
constexpr std::size_t kMaxAnmSheets = 64u;
constexpr std::uint32_t kSaveMagic0 = 0x38314854u; // "TH18"
constexpr std::uint32_t kSaveMagic1 = 0x45564153u; // "SAVE"

std::uint16_t read_le16(const std::uint8_t* p) noexcept {
    return static_cast<std::uint16_t>(
        static_cast<std::uint16_t>(p[0]) |
        (static_cast<std::uint16_t>(p[1]) << 8u));
}

std::uint32_t read_le32(const std::uint8_t* p) noexcept {
    return static_cast<std::uint32_t>(p[0]) |
           (static_cast<std::uint32_t>(p[1]) << 8u) |
           (static_cast<std::uint32_t>(p[2]) << 16u) |
           (static_cast<std::uint32_t>(p[3]) << 24u);
}

float read_f32(const std::uint8_t* p) noexcept {
    std::uint32_t bits = read_le32(p);
    float val = 0.0f;
    std::memcpy(&val, &bits, sizeof(val));
    return val;
}

bool decode_thtx_pixels(
    const std::uint8_t* src,
    std::size_t src_len,
    std::uint16_t format,
    std::uint16_t w,
    std::uint16_t h,
    AnmSheet& sheet) noexcept {
    if (w == 0u || h == 0u || w > kMaxTextureDim || h > kMaxTextureDim) {
        return false;
    }
    // Check for PNG signature embedded inside THTX payload.
    if (src_len >= 8u &&
        src[0] == 0x89u && src[1] == 0x50u && src[2] == 0x4Eu && src[3] == 0x47u &&
        src[4] == 0x0Du && src[5] == 0x0Au && src[6] == 0x1Au && src[7] == 0x0Au) {
        sheet.is_png_encoded = true;
        sheet.raw_png_bytes.assign(src, src + src_len);
        sheet.texture.width = static_cast<int>(w);
        sheet.texture.height = static_cast<int>(h);
        return true;
    }

    const std::size_t pixels = static_cast<std::size_t>(w) * static_cast<std::size_t>(h);
    sheet.texture.width = static_cast<int>(w);
    sheet.texture.height = static_cast<int>(h);
    sheet.texture.rgba.resize(pixels * 4u);

    switch (format) {
        case 1u: { // BGRA8888 -> RGBA8888
            if (src_len < pixels * 4u) return false;
            for (std::size_t i = 0; i < pixels; ++i) {
                sheet.texture.rgba[i * 4u + 0u] = src[i * 4u + 2u];
                sheet.texture.rgba[i * 4u + 1u] = src[i * 4u + 1u];
                sheet.texture.rgba[i * 4u + 2u] = src[i * 4u + 0u];
                sheet.texture.rgba[i * 4u + 3u] = src[i * 4u + 3u];
            }
            return true;
        }
        case 3u: { // RGB565 -> RGBA8888
            if (src_len < pixels * 2u) return false;
            for (std::size_t i = 0; i < pixels; ++i) {
                const std::uint16_t px = read_le16(src + i * 2u);
                const std::uint8_t r = static_cast<std::uint8_t>(((px >> 11u) & 0x1Fu) * 255u / 31u);
                const std::uint8_t g = static_cast<std::uint8_t>(((px >> 5u) & 0x3Fu) * 255u / 63u);
                const std::uint8_t b = static_cast<std::uint8_t>((px & 0x1Fu) * 255u / 31u);
                sheet.texture.rgba[i * 4u + 0u] = r;
                sheet.texture.rgba[i * 4u + 1u] = g;
                sheet.texture.rgba[i * 4u + 2u] = b;
                sheet.texture.rgba[i * 4u + 3u] = 255u;
            }
            return true;
        }
        case 5u: { // ARGB4444 -> RGBA8888
            if (src_len < pixels * 2u) return false;
            for (std::size_t i = 0; i < pixels; ++i) {
                const std::uint16_t px = read_le16(src + i * 2u);
                const std::uint8_t a = static_cast<std::uint8_t>(((px >> 12u) & 0x0Fu) * 17u);
                const std::uint8_t r = static_cast<std::uint8_t>(((px >> 8u) & 0x0Fu) * 17u);
                const std::uint8_t g = static_cast<std::uint8_t>(((px >> 4u) & 0x0Fu) * 17u);
                const std::uint8_t b = static_cast<std::uint8_t>((px & 0x0Fu) * 17u);
                sheet.texture.rgba[i * 4u + 0u] = r;
                sheet.texture.rgba[i * 4u + 1u] = g;
                sheet.texture.rgba[i * 4u + 2u] = b;
                sheet.texture.rgba[i * 4u + 3u] = a;
            }
            return true;
        }
        case 7u: { // Grayscale 8-bit -> RGBA8888
            if (src_len < pixels) return false;
            for (std::size_t i = 0; i < pixels; ++i) {
                const std::uint8_t v = src[i];
                sheet.texture.rgba[i * 4u + 0u] = v;
                sheet.texture.rgba[i * 4u + 1u] = v;
                sheet.texture.rgba[i * 4u + 2u] = v;
                sheet.texture.rgba[i * 4u + 3u] = v;
            }
            return true;
        }
        default:
            return false;
    }
}

std::uint32_t fnv1a(const void* data, std::size_t size) noexcept {
    const auto* p = static_cast<const std::uint8_t*>(data);
    std::uint32_t h = 2166136261u;
    for (std::size_t i = 0; i < size; ++i) {
        h ^= p[i];
        h *= 16777619u;
    }
    return h;
}

} // namespace

bool parse_thbgm_fmt(
    const std::uint8_t* data,
    std::size_t size,
    std::vector<BgmTrackInfo>& out_tracks) noexcept {
    out_tracks.clear();
    if (data == nullptr || size < kBgmFmtRecordSize) {
        return false;
    }
    const std::size_t count = size / kBgmFmtRecordSize;
    for (std::size_t i = 0; i < count; ++i) {
        const std::uint8_t* rec = data + i * kBgmFmtRecordSize;
        if (rec[0] == 0u) {
            break; // Null terminator record at end of thbgm.fmt
        }
        BgmTrackInfo info;
        std::size_t name_len = 0u;
        while (name_len < 16u && rec[name_len] != 0u) {
            ++name_len;
        }
        info.name.assign(reinterpret_cast<const char*>(rec), name_len);
        info.start_offset = read_le32(rec + 16u);
        info.preload_length = read_le32(rec + 20u);
        info.intro_length = read_le32(rec + 24u);
        info.total_length = read_le32(rec + 28u);
        info.format_tag = read_le16(rec + 32u);
        info.channels = read_le16(rec + 34u);
        info.sample_rate = read_le32(rec + 36u);
        info.avg_bytes_per_sec = read_le32(rec + 40u);
        info.block_align = read_le16(rec + 44u);
        info.bits_per_sample = read_le16(rec + 46u);

        if (info.total_length > 0u &&
            info.channels >= 1u && info.channels <= 2u &&
            info.sample_rate >= 8000u && info.sample_rate <= 96000u &&
            info.bits_per_sample == 16u) {
            if (info.intro_length >= info.total_length) {
                info.intro_length = 0u;
            }
            out_tracks.push_back(std::move(info));
        }
    }
    return !out_tracks.empty();
}

bool parse_anm_container(
    const std::uint8_t* data,
    std::size_t size,
    std::vector<AnmSheet>& out_sheets) noexcept {
    out_sheets.clear();
    if (data == nullptr || size < 64u) {
        return false;
    }

    std::size_t entry_offset = 0u;
    for (std::size_t iter = 0u; iter < kMaxAnmSheets; ++iter) {
        if (entry_offset + 64u > size) {
            break;
        }
        const std::uint8_t* hdr = data + entry_offset;
        const std::uint32_t version = read_le32(hdr + 0u);
        const std::uint16_t sprites = read_le16(hdr + 4u);
        // Modern Touhou (TH11..TH20) uses version 7 or 8 headers (64 bytes).
        if (version != 7u && version != 8u) {
            break;
        }
        const std::uint32_t name_off = read_le32(hdr + 16u);
        const std::uint32_t thtx_off = read_le32(hdr + 36u);
        const std::uint16_t has_data = read_le16(hdr + 40u);
        const std::uint32_t next_off = read_le32(hdr + 44u);

        AnmSheet sheet;
        if (name_off > 0u && entry_offset + name_off < size) {
            const char* name_ptr = reinterpret_cast<const char*>(data + entry_offset + name_off);
            const std::size_t max_len = std::min<std::size_t>(128u, size - (entry_offset + name_off));
            std::size_t len = 0u;
            while (len < max_len && name_ptr[len] != '\0') {
                ++len;
            }
            sheet.name.assign(name_ptr, len);
            sheet.texture.source_name = sheet.name;
        }

        // Parse sprite offset table starting right after 64-byte header.
        const std::size_t table_pos = entry_offset + 64u;
        const std::uint16_t safe_sprites = std::min<std::uint16_t>(sprites, 512u);
        if (table_pos + static_cast<std::size_t>(safe_sprites) * 4u <= size) {
            for (std::uint16_t s = 0u; s < safe_sprites; ++s) {
                const std::uint32_t sp_off = read_le32(data + table_pos + static_cast<std::size_t>(s) * 4u);
                const std::size_t abs_off = entry_offset + sp_off;
                if (sp_off >= 64u && abs_off + 20u <= size) {
                    AnmSpriteRect rect;
                    rect.id = read_le32(data + abs_off + 0u);
                    rect.x = read_f32(data + abs_off + 4u);
                    rect.y = read_f32(data + abs_off + 8u);
                    rect.w = read_f32(data + abs_off + 12u);
                    rect.h = read_f32(data + abs_off + 16u);
                    if (rect.w > 0.0f && rect.h > 0.0f) {
                        sheet.sprites.push_back(rect);
                    }
                }
            }
        }

        // Parse embedded THTX texture chunk if present.
        if (has_data != 0u && thtx_off > 0u && entry_offset + thtx_off + 16u <= size) {
            const std::uint8_t* thtx = data + entry_offset + thtx_off;
            if (read_le32(thtx + 0u) == kThtxMagic) {
                const std::uint16_t fmt = read_le16(thtx + 6u);
                const std::uint16_t w = read_le16(thtx + 8u);
                const std::uint16_t h = read_le16(thtx + 10u);
                const std::uint32_t payload_size = read_le32(thtx + 12u);
                const std::size_t avail = size - (entry_offset + thtx_off + 16u);
                const std::size_t clamped = std::min<std::size_t>(payload_size, avail);
                decode_thtx_pixels(thtx + 16u, clamped, fmt, w, h, sheet);
            }
        }

        if (!sheet.sprites.empty() || !sheet.texture.rgba.empty() || sheet.is_png_encoded) {
            out_sheets.push_back(std::move(sheet));
        }

        if (next_off == 0u || entry_offset + next_off <= entry_offset) {
            break;
        }
        entry_offset += next_off;
    }
    return !out_sheets.empty();
}

BgmStream::~BgmStream() {
    close();
}

bool BgmStream::open_archive(const std::string& bgm_path) {
    close();
    std::FILE* f = std::fopen(bgm_path.c_str(), "rb");
    if (f == nullptr) {
        return false;
    }
    if (std::fseek(f, 0, SEEK_END) != 0) {
        std::fclose(f);
        return false;
    }
    const long end_pos = std::ftell(f);
    if (end_pos <= 16) {
        std::fclose(f);
        return false;
    }
    std::rewind(f);
    std::uint8_t header[16] = {};
    if (std::fread(header, 1u, sizeof(header), f) != sizeof(header)) {
        std::fclose(f);
        return false;
    }
    if (!touhou::tha1::is_valid_bgm_header(header, sizeof(header), static_cast<std::uint64_t>(end_pos))) {
        std::fclose(f);
        return false;
    }
    file_ = f;
    file_size_ = static_cast<std::uint64_t>(end_pos);
    return true;
}

void BgmStream::close() {
    playing_ = false;
    cursor_ = 0u;
    if (file_ != nullptr) {
        std::fclose(file_);
        file_ = nullptr;
    }
    file_size_ = 0u;
}

bool BgmStream::start_track(const BgmTrackInfo& track) {
    if (file_ == nullptr || track.total_length == 0u) {
        playing_ = false;
        return false;
    }
    if (static_cast<std::uint64_t>(track.start_offset) >= file_size_) {
        playing_ = false;
        return false;
    }
    track_ = track;
    const std::uint64_t avail = file_size_ - static_cast<std::uint64_t>(track.start_offset);
    if (track_.total_length > avail) {
        track_.total_length = static_cast<std::uint32_t>(avail);
    }
    if (track_.intro_length >= track_.total_length) {
        track_.intro_length = 0u;
    }
    cursor_ = 0u;
    playing_ = (track_.total_length > 0u);
    return playing_;
}

void BgmStream::stop() {
    playing_ = false;
    cursor_ = 0u;
}

std::size_t BgmStream::read_pcm(std::uint8_t* dst, std::size_t bytes) {
    if (dst == nullptr || bytes == 0u) {
        return 0u;
    }
    if (!playing_ || file_ == nullptr || track_.total_length == 0u) {
        std::memset(dst, 0, bytes);
        return bytes;
    }
    std::size_t filled = 0u;
    while (filled < bytes) {
        if (cursor_ >= track_.total_length) {
            cursor_ = track_.intro_length;
        }
        const std::size_t remain_in_track = static_cast<std::size_t>(track_.total_length - cursor_);
        const std::size_t chunk = std::min(bytes - filled, remain_in_track);
        const auto seek_pos = static_cast<long>(static_cast<std::uint64_t>(track_.start_offset) + cursor_);
        if (std::fseek(file_, seek_pos, SEEK_SET) != 0) {
            std::memset(dst + filled, 0, bytes - filled);
            playing_ = false;
            return bytes;
        }
        const std::size_t got = std::fread(dst + filled, 1u, chunk, file_);
        if (got == 0u) {
            std::memset(dst + filled, 0, bytes - filled);
            playing_ = false;
            return bytes;
        }
        cursor_ += static_cast<std::uint32_t>(got);
        filled += got;
    }
    return filled;
}

bool load_save_profile(const std::string& path, SaveProfile& out) {
    out = SaveProfile{};
    std::FILE* f = std::fopen(path.c_str(), "rb");
    if (f == nullptr) {
        return false;
    }
    struct DiskSave {
        std::uint32_t magic0;
        std::uint32_t magic1;
        std::uint32_t version;
        std::uint32_t checksum;
        SaveProfile payload;
    } disk{};
    const bool ok = (std::fread(&disk, sizeof(disk), 1u, f) == 1u);
    std::fclose(f);
    if (!ok || disk.magic0 != kSaveMagic0 || disk.magic1 != kSaveMagic1 || disk.version != 1u) {
        return false;
    }
    if (fnv1a(&disk.payload, sizeof(disk.payload)) != disk.checksum) {
        return false;
    }
    out = disk.payload;
    return true;
}

bool write_save_profile(const std::string& path, const SaveProfile& profile) {
    struct DiskSave {
        std::uint32_t magic0;
        std::uint32_t magic1;
        std::uint32_t version;
        std::uint32_t checksum;
        SaveProfile payload;
    } disk{};
    disk.magic0 = kSaveMagic0;
    disk.magic1 = kSaveMagic1;
    disk.version = 1u;
    disk.payload = profile;
    disk.checksum = fnv1a(&disk.payload, sizeof(disk.payload));

    const std::string tmp_path = path + ".tmp";
    std::FILE* f = std::fopen(tmp_path.c_str(), "wb");
    if (f == nullptr) {
        return false;
    }
    const bool ok = (std::fwrite(&disk, sizeof(disk), 1u, f) == 1u) && (std::fflush(f) == 0);
    std::fclose(f);
    if (!ok) {
        std::remove(tmp_path.c_str());
        return false;
    }
    if (std::rename(tmp_path.c_str(), path.c_str()) != 0) {
        std::remove(tmp_path.c_str());
        return false;
    }
    return true;
}

bool AssetPack::open(const std::string& data_dir, std::string& out_error) {
    close();
    const std::string dat_path = data_dir + "/th18.dat";
    if (!archive_.open(dat_path, 18)) {
        out_error = "Could not open or decrypt Touhou 18 archive: " + dat_path;
        return false;
    }
    // Extract version marker if present (e.g. `th18_100a.ver`).
    for (const auto& entry : archive_.entries()) {
        std::string lower = entry.name;
        for (char& ch : lower) {
            ch = static_cast<char>(std::tolower(static_cast<unsigned char>(ch)));
        }
        if (lower.rfind("th18", 0) == 0 && lower.size() > 4 &&
            lower.compare(lower.size() - 4u, 4u, ".ver") == 0) {
            version_marker_ = entry.name;
            break;
        }
    }

    // Parse `thbgm.fmt` inside `th18.dat` for authentic track metadata & loop points.
    std::vector<std::uint8_t> fmt_bytes;
    if (archive_.read_entry("thbgm.fmt", fmt_bytes)) {
        parse_thbgm_fmt(fmt_bytes.data(), fmt_bytes.size(), tracks_);
    }

    // Open optional streaming `thbgm.dat` if the user imported it.
    bgm_.open_archive(data_dir + "/thbgm.dat");
    return true;
}

void AssetPack::close() {
    bgm_.close();
    archive_.close();
    tracks_.clear();
    version_marker_.clear();
}

bool AssetPack::read_entry(const std::string& name, std::vector<std::uint8_t>& out) {
    return archive_.read_entry(name, out);
}

bool AssetPack::load_anm(const std::string& name, std::vector<AnmSheet>& out_sheets) {
    std::vector<std::uint8_t> bytes;
    if (!archive_.read_entry(name, bytes)) {
        return false;
    }
    return parse_anm_container(bytes.data(), bytes.size(), out_sheets);
}

} // namespace touhou::th18

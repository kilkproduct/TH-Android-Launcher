#pragma once

#include "tha1_archive.hpp"

#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

namespace touhou::th18 {

// One track entry parsed from `thbgm.fmt` (52-byte little-endian record).
struct BgmTrackInfo {
    std::string name;
    std::uint32_t start_offset = 0;
    std::uint32_t preload_length = 0;
    std::uint32_t intro_length = 0;
    std::uint32_t total_length = 0;
    std::uint16_t format_tag = 1;
    std::uint16_t channels = 2;
    std::uint32_t sample_rate = 44100;
    std::uint32_t avg_bytes_per_sec = 176400;
    std::uint16_t block_align = 4;
    std::uint16_t bits_per_sample = 16;
};

// Decoded RGBA8888 texture image extracted from a Touhou ANM `THTX` chunk.
struct DecodedTexture {
    std::string source_name;
    int width = 0;
    int height = 0;
    std::vector<std::uint8_t> rgba;
};

struct AnmSpriteRect {
    std::uint32_t id = 0;
    float x = 0.0f;
    float y = 0.0f;
    float w = 0.0f;
    float h = 0.0f;
};

struct AnmSheet {
    std::string name;
    DecodedTexture texture;
    std::vector<AnmSpriteRect> sprites;
    bool is_png_encoded = false;
    std::vector<std::uint8_t> raw_png_bytes;
};

// Persistent save data stored in `saveDir/scoreth18.dat`.
struct SaveProfile {
    std::uint64_t high_score[4] = {0, 0, 0, 0}; // Easy, Normal, Hard, Lunatic
    std::uint32_t unlocked_cards_mask = 0x0000000Fu;
    std::uint32_t clear_flags = 0;
};

// Pure parsers (host-testable without filesystem or SDL).
bool parse_thbgm_fmt(
    const std::uint8_t* data,
    std::size_t size,
    std::vector<BgmTrackInfo>& out_tracks) noexcept;

// Parses modern Touhou ANM (version 7/8) sprite entries and embedded THTX textures.
bool parse_anm_container(
    const std::uint8_t* data,
    std::size_t size,
    std::vector<AnmSheet>& out_sheets) noexcept;

// Streaming PCM reader for `thbgm.dat` (`ZWAV` container) with seamless loop wrap.
class BgmStream {
public:
    BgmStream() = default;
    ~BgmStream();

    BgmStream(const BgmStream&) = delete;
    BgmStream& operator=(const BgmStream&) = delete;

    bool open_archive(const std::string& bgm_path);
    void close();
    bool is_open() const noexcept { return file_ != nullptr; }

    bool start_track(const BgmTrackInfo& track);
    void stop();
    bool is_playing() const noexcept { return playing_; }
    const BgmTrackInfo& current_track() const noexcept { return track_; }

    // Fills `dst` with looping 16-bit PCM bytes from the active track.
    std::size_t read_pcm(std::uint8_t* dst, std::size_t bytes);

private:
    std::FILE* file_ = nullptr;
    std::uint64_t file_size_ = 0;
    BgmTrackInfo track_{};
    std::uint32_t cursor_ = 0;
    bool playing_ = false;
};

// Persistent high score & unlocked Ability Card file (`scoreth18.dat`).
bool load_save_profile(const std::string& path, SaveProfile& out);
bool write_save_profile(const std::string& path, const SaveProfile& profile);

// Runtime asset pack backed by user-imported `th18.dat` and optional `thbgm.dat`.
class AssetPack {
public:
    bool open(const std::string& data_dir, std::string& out_error);
    void close();

    bool is_open() const noexcept { return archive_.is_open(); }
    const std::vector<BgmTrackInfo>& tracks() const noexcept { return tracks_; }
    const std::string& version_marker() const noexcept { return version_marker_; }
    std::size_t archive_entry_count() const noexcept { return archive_.entries().size(); }

    bool read_entry(const std::string& name, std::vector<std::uint8_t>& out);
    bool load_anm(const std::string& name, std::vector<AnmSheet>& out_sheets);
    BgmStream& bgm() noexcept { return bgm_; }

private:
    touhou::tha1::ArchiveReader archive_;
    BgmStream bgm_;
    std::vector<BgmTrackInfo> tracks_;
    std::string version_marker_;
};

} // namespace touhou::th18

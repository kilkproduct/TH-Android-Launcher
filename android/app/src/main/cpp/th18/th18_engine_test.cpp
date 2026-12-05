#include "th18_assets.hpp"
#include "th18_sim.hpp"

#include <cassert>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <iostream>
#include <vector>

using namespace touhou::th18;

namespace {

void write_le16(std::vector<std::uint8_t>& buf, std::size_t off, std::uint16_t v) {
    buf[off + 0] = static_cast<std::uint8_t>(v & 0xFFu);
    buf[off + 1] = static_cast<std::uint8_t>((v >> 8u) & 0xFFu);
}

void write_le32(std::vector<std::uint8_t>& buf, std::size_t off, std::uint32_t v) {
    buf[off + 0] = static_cast<std::uint8_t>(v & 0xFFu);
    buf[off + 1] = static_cast<std::uint8_t>((v >> 8u) & 0xFFu);
    buf[off + 2] = static_cast<std::uint8_t>((v >> 16u) & 0xFFu);
    buf[off + 3] = static_cast<std::uint8_t>((v >> 24u) & 0xFFu);
}

void write_f32(std::vector<std::uint8_t>& buf, std::size_t off, float v) {
    std::uint32_t bits = 0;
    std::memcpy(&bits, &v, sizeof(bits));
    write_le32(buf, off, bits);
}

void test_thbgm_fmt_parser() {
    std::vector<std::uint8_t> data(52u * 3u, 0u);
    // Track 0: th18_01.wav
    std::memcpy(data.data(), "th18_01.wav", 11u);
    write_le32(data, 16u, 16u);
    write_le32(data, 20u, 0u);
    write_le32(data, 24u, 44100u * 4u);
    write_le32(data, 28u, 44100u * 4u * 10u);
    write_le16(data, 32u, 1u);
    write_le16(data, 34u, 2u);
    write_le32(data, 36u, 44100u);
    write_le32(data, 40u, 176400u);
    write_le16(data, 44u, 4u);
    write_le16(data, 46u, 16u);

    // Track 1: th18_02.wav
    std::memcpy(data.data() + 52u, "th18_02.wav", 11u);
    write_le32(data, 52u + 16u, 16u + 44100u * 40u);
    write_le32(data, 52u + 24u, 88200u);
    write_le32(data, 52u + 28u, 882000u);
    write_le16(data, 52u + 32u, 1u);
    write_le16(data, 52u + 34u, 2u);
    write_le32(data, 52u + 36u, 44100u);
    write_le32(data, 52u + 40u, 176400u);
    write_le16(data, 52u + 44u, 4u);
    write_le16(data, 52u + 46u, 16u);

    std::vector<BgmTrackInfo> tracks;
    assert(parse_thbgm_fmt(data.data(), data.size(), tracks));
    assert(tracks.size() == 2u);
    assert(tracks[0].name == "th18_01.wav");
    assert(tracks[0].sample_rate == 44100u);
    assert(tracks[1].name == "th18_02.wav");
    assert(tracks[1].intro_length == 88200u);
}

void test_anm_thtx_parser() {
    // Construct a minimal valid ANM v8 container with 1 sprite + 2x2 BGRA8888 THTX texture.
    std::vector<std::uint8_t> anm(256u, 0u);
    write_le32(anm, 0u, 8u);   // version = 8
    write_le16(anm, 4u, 1u);   // sprites = 1
    write_le32(anm, 16u, 88u); // name offset
    write_le32(anm, 36u, 128u);// THTX offset
    write_le16(anm, 40u, 1u);  // has_data = 1
    write_le32(anm, 44u, 0u);  // next_off = 0

    // Sprite offset table at 64 -> points to 68
    write_le32(anm, 64u, 68u);
    write_le32(anm, 68u, 7u);
    write_f32(anm, 72u, 0.0f);
    write_f32(anm, 76u, 0.0f);
    write_f32(anm, 80u, 32.0f);
    write_f32(anm, 84u, 48.0f);

    std::memcpy(anm.data() + 88u, "pl00.png", 9u);

    // THTX at 128: magic "THTX", fmt=1 (BGRA8888), w=2, h=2, payload=16 bytes
    std::memcpy(anm.data() + 128u, "THTX", 4u);
    write_le16(anm, 128u + 6u, 1u);
    write_le16(anm, 128u + 8u, 2u);
    write_le16(anm, 128u + 10u, 2u);
    write_le32(anm, 128u + 12u, 16u);
    // Pixel 0 BGRA = (10, 20, 30, 255) -> RGBA should be (30, 20, 10, 255)
    anm[144u + 0u] = 10u;
    anm[144u + 1u] = 20u;
    anm[144u + 2u] = 30u;
    anm[144u + 3u] = 255u;

    std::vector<AnmSheet> sheets;
    assert(parse_anm_container(anm.data(), anm.size(), sheets));
    assert(sheets.size() == 1u);
    assert(sheets[0].name == "pl00.png");
    assert(sheets[0].sprites.size() == 1u);
    assert(sheets[0].sprites[0].id == 7u);
    assert(sheets[0].texture.width == 2 && sheets[0].texture.height == 2);
    assert(sheets[0].texture.rgba[0] == 30u);
    assert(sheets[0].texture.rgba[1] == 20u);
    assert(sheets[0].texture.rgba[2] == 10u);
    assert(sheets[0].texture.rgba[3] == 255u);
}

void test_bgm_stream_looping() {
    const std::string path = "/tmp/th18_test_bgm.dat";
    {
        std::FILE* f = std::fopen(path.c_str(), "wb");
        assert(f != nullptr);
        std::vector<std::uint8_t> raw(64u, 0u);
        std::memcpy(raw.data(), "ZWAV", 4u);
        for (std::size_t i = 0; i < 32u; ++i) {
            raw[16u + i] = static_cast<std::uint8_t>(i + 1u);
        }
        assert(std::fwrite(raw.data(), 1u, raw.size(), f) == raw.size());
        std::fclose(f);
    }

    BgmStream stream;
    assert(stream.open_archive(path));
    BgmTrackInfo track{};
    track.start_offset = 16u;
    track.intro_length = 8u;
    track.total_length = 16u;
    assert(stream.start_track(track));

    std::uint8_t out[24] = {};
    assert(stream.read_pcm(out, sizeof(out)) == sizeof(out));
    // First 16 bytes: 1..16; next 8 bytes should wrap back to intro_length (offset 8 -> bytes 9..16)
    for (int i = 0; i < 16; ++i) assert(out[i] == static_cast<std::uint8_t>(i + 1));
    for (int i = 0; i < 8; ++i) assert(out[16 + i] == static_cast<std::uint8_t>(9 + i));

    stream.close();
    std::remove(path.c_str());
}

void test_save_profile_roundtrip() {
    const std::string path = "/tmp/th18_test_score.dat";
    SaveProfile p{};
    p.high_score[1] = 9876543210ULL;
    p.unlocked_cards_mask = 0x0FFFu;
    p.clear_flags = 0x05u;
    assert(write_save_profile(path, p));

    SaveProfile loaded{};
    assert(load_save_profile(path, loaded));
    assert(loaded.high_score[1] == 9876543210ULL);
    assert(loaded.unlocked_cards_mask == 0x0FFFu);
    assert(loaded.clear_flags == 0x05u);
    std::remove(path.c_str());
}

void test_gameplay_movement_cards_and_pause() {
    GameSim sim;
    assert(sim.scene() == Scene::Title);
    assert(!sim.is_in_gameplay());

    // Enter Game Start -> DifficultySelect -> CharacterSelect -> Playing
    InputState ok{};
    ok.confirm = true;
    InputState idle{};
    sim.step(ok);   sim.step(idle);
    assert(sim.scene() == Scene::DifficultySelect);
    sim.step(ok);   sim.step(idle);
    assert(sim.scene() == Scene::CharacterSelect);
    sim.step(ok);   sim.step(idle);
    assert(sim.scene() == Scene::Playing);
    assert(sim.is_in_gameplay());

    // Test 360-degree analog touch steering (diagonal vector)
    const float start_x = sim.player().x;
    const float start_y = sim.player().y;
    InputState move{};
    move.analog_x = 0.6f;
    move.analog_y = -0.8f;
    sim.step(move);
    assert(sim.player().x > start_x + 2.0f);
    assert(sim.player().y < start_y - 2.5f);

    // Test Focus mode slows movement cleanly
    const float fx0 = sim.player().x;
    InputState focused{};
    focused.focus = true;
    focused.analog_x = 1.0f;
    sim.step(focused);
    const float dx_focused = sim.player().x - fx0;
    assert(sim.player().focused);
    assert(dx_focused > 1.5f && dx_focused < 2.5f);

    // Test Shot (Z) fires player shots
    InputState shoot{};
    shoot.shoot = true;
    sim.step(shoot);
    assert(!sim.shots().empty());

    // Test Active Ability Card (C) triggers cooldown and launches effect
    assert(sim.active_card_cooldown() == 0);
    InputState card{};
    card.card = true;
    sim.step(card);
    assert(sim.active_card_cooldown() > 0);

    // Test Bomb (X) consumes a bomb and activates invulnerability
    const int bombs_before = sim.player().bombs;
    InputState bomb{};
    bomb.bomb = true;
    sim.step(bomb);
    assert(sim.player().bombs == bombs_before - 1);
    assert(sim.player().bomb_frames > 0);

    // Test Pause Menu toggle (Esc)
    InputState pause{};
    pause.pause = true;
    sim.step(idle);
    sim.step(pause);
    assert(sim.is_in_pause_menu());
    assert(!sim.is_in_gameplay());
    sim.step(idle);
    sim.step(pause);
    assert(sim.is_in_gameplay());
}

} // namespace

int main() {
    test_thbgm_fmt_parser();
    test_anm_thtx_parser();
    test_bgm_stream_looping();
    test_save_profile_roundtrip();
    test_gameplay_movement_cards_and_pause();
    std::cout << "TH18 clean-room native engine tests PASSED!\n";
    return 0;
}

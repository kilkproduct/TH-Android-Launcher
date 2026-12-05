#pragma once

#include "th18_assets.hpp"

#include <array>
#include <cstdint>
#include <string>
#include <vector>

namespace touhou::th18 {

// Virtual playfield dimensions (matching Touhou 18's 384x448 stage space inside 1280x960 frame).
constexpr float kPlayfieldWidth = 384.0f;
constexpr float kPlayfieldHeight = 448.0f;
constexpr float kPocLineY = 112.0f;
constexpr int kMaxStages = 6;

enum class Scene : std::uint8_t {
    Title = 0,
    DifficultySelect = 1,
    CharacterSelect = 2,
    Playing = 3,
    CardMarket = 4,
    Pause = 5,
    GameOver = 6,
    Ending = 7,
    MusicRoom = 8,
    CardCollection = 9,
};

enum class Difficulty : std::uint8_t {
    Easy = 0,
    Normal = 1,
    Hard = 2,
    Lunatic = 3,
};

enum class CharacterId : std::uint8_t {
    Reimu = 0,
    Marisa = 1,
    Sakuya = 2,
    Sanae = 3,
};

enum class CardKind : std::uint8_t {
    Active = 0,
    Equipment = 1,
    Passive = 2,
};

struct AbilityCardDef {
    std::uint8_t id = 0;
    const char* name = "";
    const char* subtitle = "";
    CardKind kind = CardKind::Passive;
    int price_funds = 100;
    int cooldown_frames = 0;
    std::uint32_t accent_rgba = 0xFFFFFFFFu;
};

struct InputState {
    bool up = false;
    bool down = false;
    bool left = false;
    bool right = false;
    bool shoot = false;
    bool bomb = false;
    bool focus = false;
    bool card = false;
    bool pause = false;
    bool confirm = false;
    bool cancel = false;
    float analog_x = 0.0f;
    float analog_y = 0.0f;
};

struct PlayerState {
    float x = kPlayfieldWidth * 0.5f;
    float y = kPlayfieldHeight - 56.0f;
    float tilt = 0.0f; // -1..+1 horizontal banking
    int lives = 3;
    int bombs = 3;
    int power = 100; // 100..400 (1.00..4.00)
    int invuln_frames = 120;
    int deathbomb_frames = 0;
    int shot_cooldown = 0;
    int bomb_frames = 0;
    float bomb_x = 0.0f;
    float bomb_y = 0.0f;
    bool focused = false;
    bool barrier_ready = false;
    int barrier_recharge = 0;
};

struct PlayerShot {
    float x = 0.0f;
    float y = 0.0f;
    float vx = 0.0f;
    float vy = 0.0f;
    float damage = 8.0f;
    bool homing = false;
    std::uint8_t color_id = 0;
    bool alive = true;
};

struct Enemy {
    float x = 0.0f;
    float y = 0.0f;
    float vx = 0.0f;
    float vy = 0.0f;
    float hp = 20.0f;
    float max_hp = 20.0f;
    float radius = 14.0f;
    int age = 0;
    int fire_timer = 0;
    std::uint8_t kind = 0; // 0=fairy, 1=yin-yang, 2=spirit, 3=big fairy
    bool alive = true;
};

struct BossState {
    bool active = false;
    float x = kPlayfieldWidth * 0.5f;
    float y = 92.0f;
    float target_x = kPlayfieldWidth * 0.5f;
    float target_y = 92.0f;
    float hp = 0.0f;
    float max_hp = 1.0f;
    int phase = 0; // 0=nonspell1, 1=spell1, 2=nonspell2, 3=spell2
    int total_phases = 2;
    int phase_timer = 0;
    int pattern_tick = 0;
    bool spell_bonus_valid = true;
    const char* name = "";
    const char* spell_name = "";
};

struct Bullet {
    float x = 0.0f;
    float y = 0.0f;
    float vx = 0.0f;
    float vy = 0.0f;
    float ax = 0.0f;
    float ay = 0.0f;
    float radius = 4.0f;
    std::uint8_t color_id = 0;
    std::uint8_t shape = 0; // 0=orb, 1=rice, 2=star, 3=card, 4=ring
    bool grazed = false;
    bool alive = true;
};

enum class DropKind : std::uint8_t {
    Power = 0,
    Point = 1,
    Funds = 2,
    LifePiece = 3,
    BombPiece = 4,
};

struct DropItem {
    float x = 0.0f;
    float y = 0.0f;
    float vy = -2.0f;
    DropKind kind = DropKind::Funds;
    bool magnetized = false;
    bool alive = true;
};

struct Particle {
    float x = 0.0f;
    float y = 0.0f;
    float vx = 0.0f;
    float vy = 0.0f;
    float size = 6.0f;
    int life = 20;
    int max_life = 20;
    std::uint32_t rgba = 0xFFFFFFFFu;
};

// Pure 60 Hz deterministic Touhou 18 simulation engine.
class GameSim {
public:
    GameSim();

    void reset_to_title();
    void set_profile(const SaveProfile& profile);
    const SaveProfile& profile() const noexcept { return profile_; }
    bool consume_profile_dirty() noexcept;

    void set_bgm_track_count(int count) noexcept { bgm_track_count_ = count > 0 ? count : 17; }
    int requested_bgm_track() const noexcept { return requested_bgm_track_; }
    bool should_quit() const noexcept { return quit_requested_; }

    // Advances the simulation by one deterministic 1/60s tick.
    void step(const InputState& input);

    // State accessors for renderer, JNI, and unit tests.
    Scene scene() const noexcept { return scene_; }
    Difficulty difficulty() const noexcept { return difficulty_; }
    CharacterId character() const noexcept { return character_; }
    bool is_extra_stage() const noexcept { return extra_stage_; }
    int stage() const noexcept { return stage_; }
    int stage_frame() const noexcept { return stage_frame_; }
    int global_frame() const noexcept { return global_frame_; }
    int menu_cursor() const noexcept { return menu_cursor_; }
    int pause_cursor() const noexcept { return pause_cursor_; }
    int music_cursor() const noexcept { return music_cursor_; }
    int market_cursor() const noexcept { return market_cursor_; }
    int market_purchases_left() const noexcept { return market_purchases_left_; }

    std::uint64_t score() const noexcept { return score_; }
    std::uint64_t high_score() const noexcept;
    int graze() const noexcept { return graze_; }
    int funds() const noexcept { return funds_; }
    int active_card_id() const noexcept { return active_card_id_; }
    int active_card_cooldown() const noexcept { return active_card_cooldown_; }
    int active_card_max_cooldown() const noexcept { return active_card_max_cooldown_; }
    int stage_banner_frames() const noexcept { return stage_banner_frames_; }
    const std::string& status_banner() const noexcept { return status_banner_; }

    const PlayerState& player() const noexcept { return player_; }
    const BossState& boss() const noexcept { return boss_; }
    const std::vector<PlayerShot>& shots() const noexcept { return shots_; }
    const std::vector<Enemy>& enemies() const noexcept { return enemies_; }
    const std::vector<Bullet>& bullets() const noexcept { return bullets_; }
    const std::vector<DropItem>& items() const noexcept { return items_; }
    const std::vector<Particle>& particles() const noexcept { return particles_; }
    const std::vector<std::uint8_t>& owned_cards() const noexcept { return owned_cards_; }
    const std::array<std::uint8_t, 3>& market_offers() const noexcept { return market_offers_; }

    bool is_in_gameplay() const noexcept { return scene_ == Scene::Playing; }
    bool is_in_pause_menu() const noexcept { return scene_ == Scene::Pause; }
    bool has_card(std::uint8_t card_id) const noexcept;

    static const std::array<AbilityCardDef, 12>& card_catalog() noexcept;
    static const char* stage_title(int stage, bool extra) noexcept;
    static const char* character_name(CharacterId id) noexcept;
    static const char* difficulty_name(Difficulty diff) noexcept;

private:
    std::uint32_t next_rand() noexcept;
    float rand_unit() noexcept;

    void start_run(bool extra);
    void begin_stage(int stage_num);
    void open_card_market();
    void equip_card(std::uint8_t card_id);
    void trigger_active_card();
    void trigger_bomb();
    void clear_bullets_to_funds(float cx, float cy, float radius);
    void spawn_burst(float x, float y, std::uint32_t rgba, int count);
    void spawn_drop(float x, float y, DropKind kind);
    void handle_player_hit();
    void step_gameplay(const InputState& input);
    void step_stage_director();
    void spawn_boss_for_stage();
    void step_boss();
    void fire_player_shots();
    void commit_high_score();

    Scene scene_ = Scene::Title;
    Difficulty difficulty_ = Difficulty::Normal;
    CharacterId character_ = CharacterId::Reimu;
    bool extra_stage_ = false;
    int stage_ = 1;
    int stage_frame_ = 0;
    int global_frame_ = 0;
    int menu_cursor_ = 0;
    int pause_cursor_ = 0;
    int music_cursor_ = 0;
    int market_cursor_ = 0;
    int market_purchases_left_ = 1;
    int bgm_track_count_ = 17;
    int requested_bgm_track_ = 0;
    int stage_banner_frames_ = 0;
    std::string status_banner_;

    InputState prev_input_{};
    int nav_repeat_timer_ = 0;
    std::uint32_t rng_state_ = 0x18C4A931u;

    std::uint64_t score_ = 0;
    int graze_ = 0;
    int funds_ = 0;
    int life_pieces_ = 0;
    int bomb_pieces_ = 0;
    int active_card_id_ = 0;
    int active_card_cooldown_ = 0;
    int active_card_max_cooldown_ = 480;

    PlayerState player_{};
    BossState boss_{};
    std::vector<PlayerShot> shots_;
    std::vector<Enemy> enemies_;
    std::vector<Bullet> bullets_;
    std::vector<DropItem> items_;
    std::vector<Particle> particles_;
    std::vector<std::uint8_t> owned_cards_;
    std::array<std::uint8_t, 3> market_offers_{0, 1, 2};

    SaveProfile profile_{};
    bool profile_dirty_ = false;
    bool quit_requested_ = false;
};

} // namespace touhou::th18

#include "th18_sim.hpp"

#include <algorithm>
#include <cmath>

namespace touhou::th18 {
namespace {

constexpr float kPi = 3.14159265358979323846f;
constexpr float kTwoPi = 2.0f * kPi;
constexpr float kInvSqrt2 = 0.7071067811865475f;

constexpr std::array<AbilityCardDef, 12> kCards = {{
    {0,  "Yin-Yang Orb",         "Active: Launches homing spirit barrage",    CardKind::Active,    120, 420, 0xFF5555FFu},
    {1,  "Mini-Hakkero",         "Active: Fires piercing starlight blast",    CardKind::Active,    140, 480, 0xFFD966FFu},
    {2,  "Silver Knife",         "Active: Spreads time-sliced silver blades", CardKind::Active,    130, 390, 0x99CCFFFFu},
    {3,  "Keystone",             "Active: Cancels nearby bullets to Funds",   CardKind::Active,    160, 540, 0xFFAA66FFu},
    {4,  "Mallet of Fortune",    "Active: Converts bullets into rich Funds",  CardKind::Active,    180, 600, 0xFFE066FFu},
    {5,  "Centipede Fang",       "Active: Heavy boss-shredding strike",       CardKind::Active,    200, 510, 0xCC77FFFFu},
    {6,  "Lucky Cat Charm",      "Equipment: +40% Funds & wider magnet",      CardKind::Equipment, 110,   0, 0x66EE99FFu},
    {7,  "Kappa Water Cannon",   "Equipment: Adds twin side shot streams",    CardKind::Equipment, 150,   0, 0x55DDFFFFu},
    {8,  "Dragon Pipe",          "Passive: Auto-barrier every 25 seconds",    CardKind::Passive,   190,   0, 0xFF88CCFFu},
    {9,  "Blank Market Card",    "Passive: +1 Spell Bomb & faster power",     CardKind::Passive,   130,   0, 0xEEEEEEEEu},
    {10, "Tengu Feather Fan",    "Equipment: +15% speed & pierce shots",      CardKind::Equipment, 145,   0, 0x88FFAAFFu},
    {11, "Rainbow Market Seal",  "Passive: +1 Extra Life & double graze",     CardKind::Passive,   240,   0, 0xFF99EEFFu},
}};

float clampf(float v, float lo, float hi) noexcept {
    return std::max(lo, std::min(hi, v));
}

} // namespace

const std::array<AbilityCardDef, 12>& GameSim::card_catalog() noexcept {
    return kCards;
}

const char* GameSim::stage_title(int stage, bool extra) noexcept {
    if (extra) return "Extra Stage: Rainbow Dragon Cave";
    switch (stage) {
        case 1: return "Stage 1: Foot of Youkai Mountain";
        case 2: return "Stage 2: Misty Mountain Forest";
        case 3: return "Stage 3: Underground Cavern Market";
        case 4: return "Stage 4: Great Magatama Foundry";
        case 5: return "Stage 5: Summit of Starry Clouds";
        case 6: return "Final Stage: Lunar Rainbow Market";
        default: return "Touhou 18: Unconnected Marketeers";
    }
}

const char* GameSim::character_name(CharacterId id) noexcept {
    switch (id) {
        case CharacterId::Reimu: return "Reimu Hakurei (Homing Amulets)";
        case CharacterId::Marisa: return "Marisa Kirisame (Starlight Laser)";
        case CharacterId::Sakuya: return "Sakuya Izayoi (Silver Knives)";
        case CharacterId::Sanae: return "Sanae Kochiya (Wind & Frogs)";
    }
    return "Reimu Hakurei";
}

const char* GameSim::difficulty_name(Difficulty diff) noexcept {
    switch (diff) {
        case Difficulty::Easy: return "Easy";
        case Difficulty::Normal: return "Normal";
        case Difficulty::Hard: return "Hard";
        case Difficulty::Lunatic: return "Lunatic";
    }
    return "Normal";
}

GameSim::GameSim() {
    reset_to_title();
}

void GameSim::reset_to_title() {
    scene_ = Scene::Title;
    menu_cursor_ = 0;
    pause_cursor_ = 0;
    requested_bgm_track_ = 0;
    status_banner_.clear();
    shots_.clear();
    enemies_.clear();
    bullets_.clear();
    items_.clear();
    particles_.clear();
    boss_ = BossState{};
}

void GameSim::set_profile(const SaveProfile& profile) {
    profile_ = profile;
}

bool GameSim::consume_profile_dirty() noexcept {
    const bool dirty = profile_dirty_;
    profile_dirty_ = false;
    return dirty;
}

std::uint64_t GameSim::high_score() const noexcept {
    const auto idx = static_cast<std::size_t>(difficulty_) % 4u;
    return std::max(score_, profile_.high_score[idx]);
}

bool GameSim::has_card(std::uint8_t card_id) const noexcept {
    return std::find(owned_cards_.begin(), owned_cards_.end(), card_id) != owned_cards_.end();
}

std::uint32_t GameSim::next_rand() noexcept {
    std::uint32_t x = rng_state_;
    x ^= x << 13u;
    x ^= x >> 17u;
    x ^= x << 5u;
    rng_state_ = x;
    return x;
}

float GameSim::rand_unit() noexcept {
    return static_cast<float>(next_rand() & 0xFFFFu) / 65535.0f;
}

void GameSim::commit_high_score() {
    const auto idx = static_cast<std::size_t>(difficulty_) % 4u;
    if (score_ > profile_.high_score[idx]) {
        profile_.high_score[idx] = score_;
        profile_dirty_ = true;
    }
}

void GameSim::start_run(bool extra) {
    extra_stage_ = extra;
    stage_ = 1;
    score_ = 0;
    graze_ = 0;
    funds_ = 100;
    life_pieces_ = 0;
    bomb_pieces_ = 0;
    owned_cards_.clear();

    // Give each heroine her signature starter Ability Card.
    const auto starter = static_cast<std::uint8_t>(character_);
    equip_card(starter);

    player_ = PlayerState{};
    player_.lives = extra ? 3 : (difficulty_ == Difficulty::Easy ? 4 : 3);
    player_.bombs = 3;
    player_.power = extra ? 200 : 100;
    player_.invuln_frames = 120;

    begin_stage(1);
}

void GameSim::begin_stage(int stage_num) {
    stage_ = stage_num;
    stage_frame_ = 0;
    stage_banner_frames_ = 180;
    status_banner_ = stage_title(stage_, extra_stage_);
    shots_.clear();
    enemies_.clear();
    bullets_.clear();
    items_.clear();
    boss_ = BossState{};
    scene_ = Scene::Playing;
    // Map stage to thbgm.fmt track index (0=Title, 1/2=St1, 3/4=St2, ..., 13/14=Extra)
    requested_bgm_track_ = extra_stage_ ? 13 : ((stage_ - 1) * 2 + 1);
    if (bgm_track_count_ > 0) {
        requested_bgm_track_ %= bgm_track_count_;
    }
}

void GameSim::equip_card(std::uint8_t card_id) {
    if (card_id >= kCards.size()) return;
    if (!has_card(card_id)) {
        owned_cards_.push_back(card_id);
    }
    const std::uint32_t bit = 1u << card_id;
    if ((profile_.unlocked_cards_mask & bit) == 0u) {
        profile_.unlocked_cards_mask |= bit;
        profile_dirty_ = true;
    }
    const auto& def = kCards[card_id];
    if (def.kind == CardKind::Active) {
        active_card_id_ = card_id;
        active_card_max_cooldown_ = def.cooldown_frames;
        active_card_cooldown_ = 0;
    } else if (card_id == 8) {
        player_.barrier_ready = true;
        player_.barrier_recharge = 0;
    } else if (card_id == 9) {
        player_.bombs = std::min(8, player_.bombs + 1);
        player_.power = std::min(400, player_.power + 50);
    } else if (card_id == 11) {
        player_.lives = std::min(8, player_.lives + 1);
    }
}

void GameSim::open_card_market() {
    scene_ = Scene::CardMarket;
    market_cursor_ = 0;
    market_purchases_left_ = 1;
    // Pick 3 distinct Ability Cards for the market stall.
    std::array<std::uint8_t, 12> pool{};
    for (std::uint8_t i = 0; i < 12; ++i) pool[i] = i;
    for (int i = 11; i > 0; --i) {
        const int j = static_cast<int>(next_rand() % static_cast<std::uint32_t>(i + 1));
        std::swap(pool[static_cast<std::size_t>(i)], pool[static_cast<std::size_t>(j)]);
    }
    market_offers_ = {pool[0], pool[1], pool[2]};
    status_banner_ = "Ability Card Market — Spend Funds (G)";
}

void GameSim::spawn_burst(float x, float y, std::uint32_t rgba, int count) {
    for (int i = 0; i < count; ++i) {
        if (particles_.size() >= 240u) break;
        const float angle = rand_unit() * kTwoPi;
        const float speed = 0.8f + rand_unit() * 2.8f;
        Particle p;
        p.x = x;
        p.y = y;
        p.vx = std::cos(angle) * speed;
        p.vy = std::sin(angle) * speed;
        p.size = 4.0f + rand_unit() * 5.0f;
        p.life = 18 + static_cast<int>(next_rand() % 18u);
        p.max_life = p.life;
        p.rgba = rgba;
        particles_.push_back(p);
    }
}

void GameSim::spawn_drop(float x, float y, DropKind kind) {
    if (items_.size() >= 180u) return;
    DropItem d;
    d.x = clampf(x, 14.0f, kPlayfieldWidth - 14.0f);
    d.y = clampf(y, 14.0f, kPlayfieldHeight - 14.0f);
    d.vy = -2.2f;
    d.kind = kind;
    items_.push_back(d);
}

void GameSim::clear_bullets_to_funds(float cx, float cy, float radius) {
    const float r2 = radius * radius;
    for (auto& b : bullets_) {
        if (!b.alive) continue;
        const float dx = b.x - cx;
        const float dy = b.y - cy;
        if (dx * dx + dy * dy <= r2) {
            b.alive = false;
            spawn_drop(b.x, b.y, DropKind::Funds);
            spawn_burst(b.x, b.y, 0xFFE880FFu, 2);
            score_ += 250;
        }
    }
}

void GameSim::trigger_bomb() {
    if (player_.bombs <= 0 || player_.bomb_frames > 0) return;
    player_.bombs--;
    player_.deathbomb_frames = 0;
    player_.bomb_frames = 150;
    player_.invuln_frames = std::max(player_.invuln_frames, 210);
    player_.bomb_x = player_.x;
    player_.bomb_y = player_.y;
    boss_.spell_bonus_valid = false;
    clear_bullets_to_funds(player_.x, player_.y, 480.0f);
    spawn_burst(player_.x, player_.y, 0x88EEFFFFu, 28);
    status_banner_ = "Spell Card Released!";
    stage_banner_frames_ = 90;
}

void GameSim::trigger_active_card() {
    if (active_card_id_ < 0 || active_card_id_ >= static_cast<int>(kCards.size())) return;
    if (active_card_cooldown_ > 0) return;
    const auto& card = kCards[static_cast<std::size_t>(active_card_id_)];
    active_card_cooldown_ = card.cooldown_frames;
    active_card_max_cooldown_ = card.cooldown_frames;
    status_banner_ = std::string("Card: ") + card.name;
    stage_banner_frames_ = 75;

    switch (active_card_id_) {
        case 0: // Yin-Yang Orb: 10 homing amulets
            for (int i = 0; i < 10; ++i) {
                const float ang = -kPi * 0.5f + (static_cast<float>(i) - 4.5f) * 0.22f;
                PlayerShot s;
                s.x = player_.x;
                s.y = player_.y - 8.0f;
                s.vx = std::cos(ang) * 7.5f;
                s.vy = std::sin(ang) * 7.5f;
                s.damage = 22.0f;
                s.homing = true;
                s.color_id = 0;
                shots_.push_back(s);
            }
            spawn_burst(player_.x, player_.y, 0xFF6666FFu, 14);
            break;
        case 1: // Mini-Hakkero: heavy piercing central beam
            for (int i = -2; i <= 2; ++i) {
                PlayerShot s;
                s.x = player_.x + static_cast<float>(i) * 9.0f;
                s.y = player_.y - 16.0f;
                s.vx = static_cast<float>(i) * 0.35f;
                s.vy = -13.5f;
                s.damage = 38.0f;
                s.color_id = 1;
                shots_.push_back(s);
            }
            spawn_burst(player_.x, player_.y - 16.0f, 0xFFE066FFu, 18);
            break;
        case 2: // Silver Knife: 14-knife fan
            for (int i = 0; i < 14; ++i) {
                const float ang = -kPi * 0.5f + (static_cast<float>(i) - 6.5f) * 0.14f;
                PlayerShot s;
                s.x = player_.x;
                s.y = player_.y - 6.0f;
                s.vx = std::cos(ang) * 11.0f;
                s.vy = std::sin(ang) * 11.0f;
                s.damage = 19.0f;
                s.color_id = 2;
                shots_.push_back(s);
            }
            spawn_burst(player_.x, player_.y, 0x99DDFFFFu, 14);
            break;
        case 3: // Keystone: local bullet cancel barrier
            clear_bullets_to_funds(player_.x, player_.y, 130.0f);
            player_.invuln_frames = std::max(player_.invuln_frames, 45);
            spawn_burst(player_.x, player_.y, 0xFFAA66FFu, 20);
            break;
        case 4: // Mallet of Fortune: wider bullet-to-funds + bonus G
            clear_bullets_to_funds(player_.x, player_.y, 185.0f);
            funds_ += 35;
            spawn_burst(player_.x, player_.y, 0xFFEE55FFu, 22);
            break;
        case 5: // Centipede Fang: massive homing fangs
            for (int i = 0; i < 8; ++i) {
                PlayerShot s;
                s.x = player_.x + (static_cast<float>(i) - 3.5f) * 8.0f;
                s.y = player_.y - 10.0f;
                s.vx = 0.0f;
                s.vy = -10.0f;
                s.damage = 44.0f;
                s.homing = true;
                s.color_id = 3;
                shots_.push_back(s);
            }
            spawn_burst(player_.x, player_.y, 0xCC77FFFFu, 16);
            break;
        default:
            break;
    }
}

void GameSim::handle_player_hit() {
    if (player_.invuln_frames > 0 || player_.bomb_frames > 0) return;

    // Passive Card #8 (Dragon Pipe): absorbs one hit cleanly.
    if (player_.barrier_ready) {
        player_.barrier_ready = false;
        player_.barrier_recharge = 25 * 60;
        player_.invuln_frames = 90;
        clear_bullets_to_funds(player_.x, player_.y, 120.0f);
        spawn_burst(player_.x, player_.y, 0xFF99CCFFu, 24);
        status_banner_ = "Dragon Pipe Barrier Absorbed Hit!";
        stage_banner_frames_ = 80;
        return;
    }

    // 8-frame deathbomb grace window when bombs are available.
    if (player_.bombs > 0 && player_.deathbomb_frames == 0) {
        player_.deathbomb_frames = 8;
        return;
    }

    player_.deathbomb_frames = 0;
    boss_.spell_bonus_valid = false;
    spawn_burst(player_.x, player_.y, 0xFF4444FFu, 32);
    clear_bullets_to_funds(player_.x, player_.y, 160.0f);

    if (player_.lives > 0) {
        player_.lives--;
        player_.bombs = std::max(player_.bombs, 3);
        player_.power = std::max(100, player_.power - 50);
        player_.x = kPlayfieldWidth * 0.5f;
        player_.y = kPlayfieldHeight - 56.0f;
        player_.invuln_frames = 180;
    } else {
        commit_high_score();
        scene_ = Scene::GameOver;
        menu_cursor_ = 0;
    }
}

void GameSim::fire_player_shots() {
    const int level = std::clamp(player_.power / 100, 1, 4);
    const bool has_kappa = has_card(7);
    const bool has_tengu = has_card(10);
    const float dmg_scale = has_tengu ? 1.18f : 1.0f;

    // Central main pair
    for (int side : {-1, 1}) {
        PlayerShot s;
        s.x = player_.x + static_cast<float>(side) * (player_.focused ? 5.0f : 9.0f);
        s.y = player_.y - 12.0f;
        s.vx = 0.0f;
        s.vy = -12.5f;
        s.damage = (character_ == CharacterId::Marisa ? 10.5f : 9.0f) * dmg_scale;
        s.color_id = static_cast<std::uint8_t>(character_);
        shots_.push_back(s);
    }

    // Sub-shots scaled by Power level (1..4)
    const int pairs = std::min(level, 3);
    for (int p = 1; p <= pairs; ++p) {
        for (int side : {-1, 1}) {
            PlayerShot s;
            const float spread = player_.focused ? 0.04f : 0.14f;
            s.x = player_.x + static_cast<float>(side * (10 + p * 8));
            s.y = player_.y - 4.0f;
            s.vx = static_cast<float>(side * p) * spread * 8.0f;
            s.vy = -10.5f;
            s.damage = 6.0f * dmg_scale;
            s.homing = (character_ == CharacterId::Reimu) ||
                       (character_ == CharacterId::Sanae && !player_.focused);
            s.color_id = static_cast<std::uint8_t>(character_);
            shots_.push_back(s);
        }
    }

    // Equipment Card #7 (Kappa Water Cannon): extra flanking streams
    if (has_kappa) {
        for (int side : {-1, 1}) {
            PlayerShot s;
            s.x = player_.x + static_cast<float>(side) * 20.0f;
            s.y = player_.y;
            s.vx = static_cast<float>(side) * (player_.focused ? 0.3f : 1.6f);
            s.vy = -11.5f;
            s.damage = 6.5f * dmg_scale;
            s.color_id = 2;
            shots_.push_back(s);
        }
    }
}

void GameSim::spawn_boss_for_stage() {
    boss_ = BossState{};
    boss_.active = true;
    boss_.x = kPlayfieldWidth * 0.5f;
    boss_.y = -24.0f;
    boss_.target_x = kPlayfieldWidth * 0.5f;
    boss_.target_y = 92.0f;
    boss_.phase = 0;
    boss_.total_phases = extra_stage_ ? 4 : (stage_ == kMaxStages ? 4 : 2);
    boss_.spell_bonus_valid = true;
    const float diff_hp = 1.0f + 0.25f * static_cast<float>(difficulty_);
    boss_.max_hp = (480.0f + static_cast<float>(stage_) * 140.0f) * diff_hp;
    boss_.hp = boss_.max_hp;
    boss_.phase_timer = 45 * 60;

    if (extra_stage_) {
        boss_.name = "Momoyo Himemushi";
        boss_.spell_name = "Dragon Eater \"Centipede of the Rainbow Cave\"";
        requested_bgm_track_ = 14 % bgm_track_count_;
    } else {
        switch (stage_) {
            case 1:
                boss_.name = "Mike Goutokuji";
                boss_.spell_name = "Beckoning Sign \"Lucky Cat's Golden Wave\"";
                break;
            case 2:
                boss_.name = "Takane Yamashiro";
                boss_.spell_name = "Forest Sign \"Mountain Kappa's Trade\"";
                break;
            case 3:
                boss_.name = "Sannyo Komakusa";
                boss_.spell_name = "Smoke Sign \"Dragon's Den Tobacco Ring\"";
                break;
            case 4:
                boss_.name = "Misumaru Tamatsukuri";
                boss_.spell_name = "Orb Sign \"Yin-Yang Magatama Orbit\"";
                break;
            case 5:
                boss_.name = "Megumu Iizunamaru";
                boss_.spell_name = "Star Sign \"Great Tengu's Astral Fan\"";
                break;
            default:
                boss_.name = "Chimata Tenkyuu";
                boss_.spell_name = "\"Bullet Market of Unowned Rainbows\"";
                break;
        }
        requested_bgm_track_ = ((stage_ - 1) * 2 + 2) % bgm_track_count_;
    }
    status_banner_ = std::string("Boss: ") + boss_.name;
    stage_banner_frames_ = 120;
}

void GameSim::step_stage_director() {
    if (boss_.active) {
        step_boss();
        return;
    }

    // Regular stage waves over frames 60..900, then summon stage boss at frame 960.
    const int diff_rank = static_cast<int>(difficulty_);
    if (stage_frame_ >= 60 && stage_frame_ < 880 && (stage_frame_ % 42 == 0)) {
        const int wave = (stage_frame_ / 42) % 4;
        const int count = 3 + (diff_rank >= 2 ? 1 : 0);
        for (int i = 0; i < count; ++i) {
            Enemy e;
            e.kind = static_cast<std::uint8_t>((wave + stage_) % 4);
            e.max_hp = (26.0f + static_cast<float>(stage_) * 7.0f) * (1.0f + 0.15f * static_cast<float>(diff_rank));
            e.hp = e.max_hp;
            if (wave == 0) {
                e.x = 48.0f + static_cast<float>(i) * 90.0f;
                e.y = -16.0f - static_cast<float>(i) * 14.0f;
                e.vx = 0.0f;
                e.vy = 1.35f;
            } else if (wave == 1) {
                e.x = (i % 2 == 0) ? -14.0f : (kPlayfieldWidth + 14.0f);
                e.y = 55.0f + static_cast<float>(i) * 26.0f;
                e.vx = (i % 2 == 0) ? 1.5f : -1.5f;
                e.vy = 0.35f;
            } else {
                e.x = 64.0f + rand_unit() * (kPlayfieldWidth - 128.0f);
                e.y = -16.0f;
                e.vx = (rand_unit() - 0.5f) * 1.2f;
                e.vy = 1.15f;
            }
            e.fire_timer = 26 + i * 8;
            enemies_.push_back(e);
        }
    }

    if (stage_frame_ >= 960 && enemies_.empty()) {
        spawn_boss_for_stage();
    }
}

void GameSim::step_boss() {
    boss_.x += (boss_.target_x - boss_.x) * 0.05f;
    boss_.y += (boss_.target_y - boss_.y) * 0.05f;
    boss_.pattern_tick++;
    if (boss_.phase_timer > 0) {
        boss_.phase_timer--;
    }

    // Reposition smoothly every 150 frames
    if (boss_.pattern_tick % 150 == 0) {
        boss_.target_x = 76.0f + rand_unit() * (kPlayfieldWidth - 152.0f);
        boss_.target_y = 68.0f + rand_unit() * 64.0f;
    }

    const int diff_rank = static_cast<int>(difficulty_);
    const bool is_spell = (boss_.phase % 2) == 1;
    const int cadence = std::max(8, (is_spell ? 14 : 20) - diff_rank * 3);

    if (boss_.pattern_tick % cadence == 0 && bullets_.size() < 700u) {
        const int petals = (is_spell ? 10 : 7) + diff_rank * 3 + stage_;
        const float base_ang = static_cast<float>(boss_.pattern_tick) * (is_spell ? 0.09f : 0.05f);
        const float speed = (is_spell ? 2.15f : 1.85f) + 0.25f * static_cast<float>(diff_rank);
        for (int i = 0; i < petals; ++i) {
            const float ang = base_ang + (kTwoPi * static_cast<float>(i)) / static_cast<float>(petals);
            Bullet b;
            b.x = boss_.x;
            b.y = boss_.y;
            b.vx = std::cos(ang) * speed;
            b.vy = std::sin(ang) * speed;
            b.radius = is_spell ? 4.2f : 3.8f;
            b.color_id = static_cast<std::uint8_t>((i + stage_ + boss_.phase) % 7);
            b.shape = static_cast<std::uint8_t>(is_spell ? ((stage_ + boss_.phase) % 5) : 0);
            bullets_.push_back(b);
        }
        // Aimed accent burst on spell cards
        if (is_spell && (boss_.pattern_tick % (cadence * 3) == 0)) {
            const float aim = std::atan2(player_.y - boss_.y, player_.x - boss_.x);
            for (int k = -1; k <= 1; ++k) {
                const float ang = aim + static_cast<float>(k) * 0.16f;
                Bullet b;
                b.x = boss_.x;
                b.y = boss_.y;
                b.vx = std::cos(ang) * (speed * 1.25f);
                b.vy = std::sin(ang) * (speed * 1.25f);
                b.radius = 4.5f;
                b.color_id = 6;
                b.shape = 3; // Card projectile
                bullets_.push_back(b);
            }
        }
    }

    // Phase defeated or timed out
    if (boss_.hp <= 0.0f || boss_.phase_timer == 0) {
        clear_bullets_to_funds(boss_.x, boss_.y, 500.0f);
        spawn_burst(boss_.x, boss_.y, 0xFFCCEEFFu, 36);
        if (is_spell && boss_.spell_bonus_valid && boss_.hp <= 0.0f) {
            score_ += 250000ULL * static_cast<std::uint64_t>(stage_);
            funds_ += 60;
            status_banner_ = "Spell Card Captured! +Bonus";
            stage_banner_frames_ = 90;
        }
        for (int i = 0; i < 6; ++i) {
            spawn_drop(boss_.x + (rand_unit() - 0.5f) * 60.0f,
                       boss_.y + (rand_unit() - 0.5f) * 40.0f,
                       (i == 0) ? DropKind::LifePiece : DropKind::Funds);
        }

        boss_.phase++;
        if (boss_.phase < boss_.total_phases) {
            boss_.hp = boss_.max_hp;
            boss_.phase_timer = 45 * 60;
            boss_.spell_bonus_valid = true;
            if ((boss_.phase % 2) == 1) {
                status_banner_ = boss_.spell_name;
                stage_banner_frames_ = 140;
            }
        } else {
            // Stage cleared!
            boss_.active = false;
            score_ += 500000ULL * static_cast<std::uint64_t>(stage_);
            funds_ += 80;
            commit_high_score();
            if (extra_stage_ || stage_ >= kMaxStages) {
                profile_.clear_flags |= (1u << static_cast<unsigned>(character_));
                profile_dirty_ = true;
                scene_ = Scene::Ending;
                menu_cursor_ = 0;
            } else {
                open_card_market();
            }
        }
    }
}

void GameSim::step_gameplay(const InputState& input) {
    const bool pause_pressed = input.pause && !prev_input_.pause;
    if (pause_pressed) {
        scene_ = Scene::Pause;
        pause_cursor_ = 0;
        return;
    }

    stage_frame_++;
    if (stage_banner_frames_ > 0) stage_banner_frames_--;
    if (player_.invuln_frames > 0) player_.invuln_frames--;
    if (player_.shot_cooldown > 0) player_.shot_cooldown--;
    if (active_card_cooldown_ > 0) active_card_cooldown_--;
    if (has_card(8) && !player_.barrier_ready) {
        if (player_.barrier_recharge > 0) {
            player_.barrier_recharge--;
        } else {
            player_.barrier_ready = true;
        }
    }

    // Deathbomb countdown
    if (player_.deathbomb_frames > 0) {
        if (input.bomb && !prev_input_.bomb) {
            trigger_bomb();
        } else {
            player_.deathbomb_frames--;
            if (player_.deathbomb_frames == 0) {
                handle_player_hit();
                if (scene_ != Scene::Playing) return;
            }
        }
    }

    // Movement: continuous 360-degree analog steering + normalized 8-way digital keys.
    player_.focused = input.focus;
    float base_fast = (character_ == CharacterId::Marisa) ? 5.0f :
                      (character_ == CharacterId::Sakuya) ? 4.6f : 4.3f;
    float base_slow = (character_ == CharacterId::Reimu) ? 2.0f : 2.15f;
    if (has_card(10)) {
        base_fast *= 1.15f;
        base_slow *= 1.12f;
    }
    const float speed = player_.focused ? base_slow : base_fast;

    float mx = 0.0f;
    float my = 0.0f;
    const float analog_mag2 = input.analog_x * input.analog_x + input.analog_y * input.analog_y;
    if (analog_mag2 > 1e-4f) {
        const float mag = std::sqrt(analog_mag2);
        const float clamped_mag = std::min(1.0f, mag);
        mx = (input.analog_x / mag) * clamped_mag;
        my = (input.analog_y / mag) * clamped_mag;
    } else {
        if (input.left) mx -= 1.0f;
        if (input.right) mx += 1.0f;
        if (input.up) my -= 1.0f;
        if (input.down) my += 1.0f;
        if (mx != 0.0f && my != 0.0f) {
            mx *= kInvSqrt2;
            my *= kInvSqrt2;
        }
    }

    player_.x = clampf(player_.x + mx * speed, 12.0f, kPlayfieldWidth - 12.0f);
    player_.y = clampf(player_.y + my * speed, 16.0f, kPlayfieldHeight - 16.0f);
    player_.tilt = player_.tilt * 0.78f + clampf(mx, -1.0f, 1.0f) * 0.22f;

    // Actions: Shot (Z), Bomb (X), Active Ability Card (C)
    if (input.shoot && player_.shot_cooldown == 0) {
        fire_player_shots();
        player_.shot_cooldown = 4;
    }
    if (input.bomb && !prev_input_.bomb) {
        trigger_bomb();
    }
    if (input.card && !prev_input_.card) {
        trigger_active_card();
    }

    // Active Bomb damage pulse
    if (player_.bomb_frames > 0) {
        player_.bomb_frames--;
        clear_bullets_to_funds(player_.x, player_.y, 260.0f);
        for (auto& e : enemies_) {
            if (e.alive) e.hp -= 3.5f;
        }
        if (boss_.active) {
            boss_.hp -= 3.0f;
        }
    }

    // Step stage wave / boss AI
    step_stage_director();
    if (scene_ != Scene::Playing) return;

    // Update player shots & collisions
    for (auto& s : shots_) {
        if (!s.alive) continue;
        if (s.homing) {
            float tx = 0.0f, ty = 0.0f;
            float best_d2 = 1e9f;
            bool found = false;
            if (boss_.active) {
                const float dx = boss_.x - s.x;
                const float dy = boss_.y - s.y;
                best_d2 = dx * dx + dy * dy;
                tx = boss_.x;
                ty = boss_.y;
                found = true;
            }
            for (const auto& e : enemies_) {
                if (!e.alive) continue;
                const float dx = e.x - s.x;
                const float dy = e.y - s.y;
                const float d2 = dx * dx + dy * dy;
                if (d2 < best_d2) {
                    best_d2 = d2;
                    tx = e.x;
                    ty = e.y;
                    found = true;
                }
            }
            if (found && best_d2 > 4.0f) {
                const float inv_d = 1.0f / std::sqrt(best_d2);
                const float spd = std::sqrt(s.vx * s.vx + s.vy * s.vy);
                s.vx = s.vx * 0.85f + (tx - s.x) * inv_d * spd * 0.15f;
                s.vy = s.vy * 0.85f + (ty - s.y) * inv_d * spd * 0.15f;
            }
        }
        s.x += s.vx;
        s.y += s.vy;
        if (s.x < -20.0f || s.x > kPlayfieldWidth + 20.0f ||
            s.y < -20.0f || s.y > kPlayfieldHeight + 20.0f) {
            s.alive = false;
            continue;
        }
        for (auto& e : enemies_) {
            if (!e.alive) continue;
            const float dx = s.x - e.x;
            const float dy = s.y - e.y;
            const float hit_r = e.radius + 7.0f;
            if (dx * dx + dy * dy <= hit_r * hit_r) {
                e.hp -= s.damage;
                s.alive = false;
                score_ += 50;
                break;
            }
        }
        if (s.alive && boss_.active) {
            const float dx = s.x - boss_.x;
            const float dy = s.y - boss_.y;
            if (dx * dx + dy * dy <= 28.0f * 28.0f) {
                boss_.hp -= s.damage;
                s.alive = false;
                score_ += 100;
            }
        }
    }

    // Update enemies
    const int diff_rank = static_cast<int>(difficulty_);
    for (auto& e : enemies_) {
        if (!e.alive) continue;
        e.age++;
        e.x += e.vx;
        e.y += e.vy;
        if (e.hp <= 0.0f) {
            e.alive = false;
            score_ += 2000;
            spawn_burst(e.x, e.y, 0xFFCC66FFu, 10);
            spawn_drop(e.x - 8.0f, e.y, DropKind::Funds);
            spawn_drop(e.x + 8.0f, e.y, (next_rand() % 3u == 0u) ? DropKind::Power : DropKind::Point);
            continue;
        }
        if (e.fire_timer > 0) {
            e.fire_timer--;
        } else if (e.y > 16.0f && e.y < kPlayfieldHeight * 0.65f && bullets_.size() < 700u) {
            e.fire_timer = std::max(28, 66 - diff_rank * 10);
            const float aim = std::atan2(player_.y - e.y, player_.x - e.x);
            const int spread = 1 + (diff_rank >= 2 ? 2 : 0);
            for (int k = -spread / 2; k <= spread / 2; ++k) {
                const float ang = aim + static_cast<float>(k) * 0.22f;
                const float spd = 1.9f + 0.3f * static_cast<float>(diff_rank);
                Bullet b;
                b.x = e.x;
                b.y = e.y;
                b.vx = std::cos(ang) * spd;
                b.vy = std::sin(ang) * spd;
                b.radius = 3.8f;
                b.color_id = static_cast<std::uint8_t>((e.kind + stage_) % 7);
                b.shape = static_cast<std::uint8_t>(e.kind % 3);
                bullets_.push_back(b);
            }
        }
        if (e.x < -48.0f || e.x > kPlayfieldWidth + 48.0f ||
            e.y < -48.0f || e.y > kPlayfieldHeight + 48.0f) {
            e.alive = false;
        }
    }

    // Update enemy bullets + graze + hitbox collision
    const float player_hit_r = 2.6f;
    const float graze_r = 20.0f;
    for (auto& b : bullets_) {
        if (!b.alive) continue;
        b.vx += b.ax;
        b.vy += b.ay;
        b.x += b.vx;
        b.y += b.vy;
        if (b.x < -20.0f || b.x > kPlayfieldWidth + 20.0f ||
            b.y < -20.0f || b.y > kPlayfieldHeight + 20.0f) {
            b.alive = false;
            continue;
        }
        const float dx = b.x - player_.x;
        const float dy = b.y - player_.y;
        const float d2 = dx * dx + dy * dy;
        const float kill_r = player_hit_r + b.radius;
        if (d2 <= kill_r * kill_r) {
            b.alive = false;
            handle_player_hit();
            if (scene_ != Scene::Playing) return;
            continue;
        }
        if (!b.grazed && d2 <= (graze_r + b.radius) * (graze_r + b.radius)) {
            b.grazed = true;
            const int g_inc = has_card(11) ? 2 : 1;
            graze_ += g_inc;
            score_ += 500ULL * static_cast<std::uint64_t>(g_inc);
            funds_ += has_card(6) ? 2 : 1;
        }
    }

    // Update drop items (Point of Collection + magnet)
    const bool above_poc = player_.y <= kPocLineY;
    const float magnet_r = has_card(6) ? 95.0f : (player_.focused ? 62.0f : 40.0f);
    for (auto& it : items_) {
        if (!it.alive) continue;
        if (above_poc) it.magnetized = true;
        const float dx = player_.x - it.x;
        const float dy = player_.y - it.y;
        const float d2 = dx * dx + dy * dy;
        if (d2 <= magnet_r * magnet_r) it.magnetized = true;
        if (it.magnetized && d2 > 1.0f) {
            const float inv_d = 1.0f / std::sqrt(d2);
            it.x += dx * inv_d * 6.5f;
            it.y += dy * inv_d * 6.5f;
        } else {
            it.vy = std::min(2.4f, it.vy + 0.08f);
            it.y += it.vy;
        }
        if (d2 <= 16.0f * 16.0f) {
            it.alive = false;
            switch (it.kind) {
                case DropKind::Power:
                    player_.power = std::min(400, player_.power + 10);
                    score_ += 1000;
                    break;
                case DropKind::Point:
                    score_ += 10000ULL + static_cast<std::uint64_t>(graze_) * 100ULL;
                    break;
                case DropKind::Funds:
                    funds_ += has_card(6) ? 14 : 10;
                    score_ += 1500;
                    break;
                case DropKind::LifePiece:
                    life_pieces_++;
                    if (life_pieces_ >= 3) {
                        life_pieces_ = 0;
                        player_.lives = std::min(8, player_.lives + 1);
                        status_banner_ = "Extend! +1 Life";
                        stage_banner_frames_ = 80;
                    }
                    break;
                case DropKind::BombPiece:
                    bomb_pieces_++;
                    if (bomb_pieces_ >= 3) {
                        bomb_pieces_ = 0;
                        player_.bombs = std::min(8, player_.bombs + 1);
                    }
                    break;
            }
        } else if (it.y > kPlayfieldHeight + 24.0f) {
            it.alive = false;
        }
    }

    // Update particles
    for (auto& p : particles_) {
        p.x += p.vx;
        p.y += p.vy;
        p.vx *= 0.94f;
        p.vy *= 0.94f;
        p.life--;
    }

    // Compact dead entities
    shots_.erase(std::remove_if(shots_.begin(), shots_.end(), [](const PlayerShot& s) { return !s.alive; }), shots_.end());
    enemies_.erase(std::remove_if(enemies_.begin(), enemies_.end(), [](const Enemy& e) { return !e.alive; }), enemies_.end());
    bullets_.erase(std::remove_if(bullets_.begin(), bullets_.end(), [](const Bullet& b) { return !b.alive; }), bullets_.end());
    items_.erase(std::remove_if(items_.begin(), items_.end(), [](const DropItem& d) { return !d.alive; }), items_.end());
    particles_.erase(std::remove_if(particles_.begin(), particles_.end(), [](const Particle& p) { return p.life <= 0; }), particles_.end());
    commit_high_score();
}

void GameSim::step(const InputState& input) {
    global_frame_++;

    const bool up_edge = input.up && !prev_input_.up;
    const bool down_edge = input.down && !prev_input_.down;
    const bool left_edge = input.left && !prev_input_.left;
    const bool right_edge = input.right && !prev_input_.right;
    const bool ok_edge = (input.confirm || input.shoot) && !(prev_input_.confirm || prev_input_.shoot);
    const bool back_edge = (input.cancel || input.bomb || input.pause) &&
                           !(prev_input_.cancel || prev_input_.bomb || prev_input_.pause);

    switch (scene_) {
        case Scene::Title: {
            constexpr int kTitleItems = 6; // Start, Extra, Practice, Cards, Music, Quit
            if (up_edge) menu_cursor_ = (menu_cursor_ + kTitleItems - 1) % kTitleItems;
            if (down_edge) menu_cursor_ = (menu_cursor_ + 1) % kTitleItems;
            if (ok_edge) {
                switch (menu_cursor_) {
                    case 0: extra_stage_ = false; scene_ = Scene::DifficultySelect; menu_cursor_ = static_cast<int>(difficulty_); break;
                    case 1: extra_stage_ = true; difficulty_ = Difficulty::Normal; scene_ = Scene::CharacterSelect; menu_cursor_ = static_cast<int>(character_); break;
                    case 2: extra_stage_ = false; scene_ = Scene::DifficultySelect; menu_cursor_ = static_cast<int>(difficulty_); break;
                    case 3: scene_ = Scene::CardCollection; menu_cursor_ = 0; break;
                    case 4: scene_ = Scene::MusicRoom; music_cursor_ = 0; break;
                    case 5: quit_requested_ = true; break;
                    default: break;
                }
            }
            break;
        }
        case Scene::DifficultySelect: {
            if (up_edge) menu_cursor_ = (menu_cursor_ + 3) % 4;
            if (down_edge) menu_cursor_ = (menu_cursor_ + 1) % 4;
            if (ok_edge) {
                difficulty_ = static_cast<Difficulty>(menu_cursor_);
                scene_ = Scene::CharacterSelect;
                menu_cursor_ = static_cast<int>(character_);
            } else if (back_edge) {
                scene_ = Scene::Title;
                menu_cursor_ = 0;
            }
            break;
        }
        case Scene::CharacterSelect: {
            if (up_edge || left_edge) menu_cursor_ = (menu_cursor_ + 3) % 4;
            if (down_edge || right_edge) menu_cursor_ = (menu_cursor_ + 1) % 4;
            if (ok_edge) {
                character_ = static_cast<CharacterId>(menu_cursor_);
                start_run(extra_stage_);
            } else if (back_edge) {
                scene_ = extra_stage_ ? Scene::Title : Scene::DifficultySelect;
                menu_cursor_ = extra_stage_ ? 1 : static_cast<int>(difficulty_);
            }
            break;
        }
        case Scene::Playing: {
            step_gameplay(input);
            break;
        }
        case Scene::CardMarket: {
            // 3 cards + 1 "Proceed to Next Stage" option (index 3)
            if (left_edge || up_edge) market_cursor_ = (market_cursor_ + 3) % 4;
            if (right_edge || down_edge) market_cursor_ = (market_cursor_ + 1) % 4;
            if (ok_edge) {
                if (market_cursor_ < 3 && market_purchases_left_ > 0) {
                    const std::uint8_t card_id = market_offers_[static_cast<std::size_t>(market_cursor_)];
                    const auto& def = kCards[card_id];
                    if (funds_ >= def.price_funds) {
                        funds_ -= def.price_funds;
                        equip_card(card_id);
                        market_purchases_left_--;
                        status_banner_ = std::string("Purchased ") + def.name + "!";
                        begin_stage(stage_ + 1);
                    } else {
                        status_banner_ = "Not enough Funds (G) — pick Proceed or cheaper card";
                    }
                } else {
                    begin_stage(stage_ + 1);
                }
            } else if (back_edge) {
                begin_stage(stage_ + 1);
            }
            break;
        }
        case Scene::Pause: {
            // 0=Resume, 1=Restart Stage, 2=Return to Title
            if (up_edge) pause_cursor_ = (pause_cursor_ + 2) % 3;
            if (down_edge) pause_cursor_ = (pause_cursor_ + 1) % 3;
            if (input.pause && !prev_input_.pause) {
                scene_ = Scene::Playing;
            } else if (ok_edge) {
                if (pause_cursor_ == 0) {
                    scene_ = Scene::Playing;
                } else if (pause_cursor_ == 1) {
                    start_run(extra_stage_);
                } else {
                    commit_high_score();
                    reset_to_title();
                }
            } else if (input.cancel && !prev_input_.cancel) {
                scene_ = Scene::Playing;
            }
            break;
        }
        case Scene::GameOver: {
            // 0=Continue (reset score), 1=Retry from Stage 1, 2=Return to Title
            if (up_edge) menu_cursor_ = (menu_cursor_ + 2) % 3;
            if (down_edge) menu_cursor_ = (menu_cursor_ + 1) % 3;
            if (ok_edge) {
                if (menu_cursor_ == 0) {
                    score_ = 0;
                    player_.lives = 3;
                    player_.bombs = 3;
                    player_.invuln_frames = 180;
                    clear_bullets_to_funds(player_.x, player_.y, 500.0f);
                    scene_ = Scene::Playing;
                } else if (menu_cursor_ == 1) {
                    start_run(extra_stage_);
                } else {
                    reset_to_title();
                }
            } else if (back_edge) {
                reset_to_title();
            }
            break;
        }
        case Scene::Ending: {
            if (ok_edge || back_edge) {
                reset_to_title();
            }
            break;
        }
        case Scene::MusicRoom: {
            const int n = std::max(1, bgm_track_count_);
            if (up_edge) music_cursor_ = (music_cursor_ + n - 1) % n;
            if (down_edge) music_cursor_ = (music_cursor_ + 1) % n;
            if (ok_edge) {
                requested_bgm_track_ = music_cursor_;
            } else if (back_edge) {
                reset_to_title();
            }
            break;
        }
        case Scene::CardCollection: {
            constexpr int n = 12;
            if (up_edge || left_edge) menu_cursor_ = (menu_cursor_ + n - 1) % n;
            if (down_edge || right_edge) menu_cursor_ = (menu_cursor_ + 1) % n;
            if (back_edge || ok_edge) {
                reset_to_title();
            }
            break;
        }
    }

    prev_input_ = input;
}

} // namespace touhou::th18

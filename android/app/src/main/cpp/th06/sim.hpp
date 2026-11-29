#pragma once

// Platform-free TH06-style danmaku gameplay simulation.
// Runs a deterministic 60 Hz fixed step; rendering, input devices and Android
// lifecycle live outside this unit. All state is owned by Game and observed
// through const accessors so host tests can verify real behaviour.

#include <cstdint>
#include <vector>

namespace th06::sim {

// Logical playfield (TH06's native 640x480 window hosts this field).
inline constexpr float kFieldWidth = 384.0f;
inline constexpr float kFieldHeight = 448.0f;
inline constexpr float kPlayerStartX = 192.0f;
inline constexpr float kPlayerStartY = 400.0f;
inline constexpr float kMoveSpeed = 3.0f;
inline constexpr float kFocusSpeed = 1.5f;
inline constexpr float kPlayerHitRadius = 3.0f;
inline constexpr float kPlayerFocusHitRadius = 1.5f;
inline constexpr std::size_t kMaxEnemyBullets = 1200U;
inline constexpr std::size_t kMaxPlayerBullets = 384U;
inline constexpr int kStageCount = 3;

struct Vec2 {
    float x = 0.0f;
    float y = 0.0f;
};

enum class Phase : std::uint8_t {
    Title = 0,
    Playing = 1,
    Paused = 2,
    StageClear = 3,
    GameOver = 4,
    Ending = 5,
    Results = 6,
};

struct Input {
    float moveX = 0.0f;  // -1..1
    float moveY = 0.0f;  // -1..1
    bool shot = false;
    bool focus = false;
    bool bomb = false;
    bool confirm = false;
    bool back = false;
};

struct PlayerBullet {
    Vec2 pos;
    float vx = 0.0f;
    float vy = 0.0f;
    float damage = 0.0f;
};

struct EnemyBullet {
    Vec2 pos;
    float vx = 0.0f;
    float vy = 0.0f;
    float radius = 5.0f;
    std::uint8_t color = 0U;
    bool grazed = false;
};

enum class EnemyKind : std::uint8_t {
    Popcorn = 0,
    MiniBoss = 1,
    Boss = 2,
};

struct Enemy {
    Vec2 pos;
    Vec2 vel;
    float hp = 0.0f;
    float maxHp = 0.0f;
    float radius = 10.0f;
    float angle = 0.0f;
    float fireTimer = 0.0f;
    float age = 0.0f;
    std::uint16_t id = 0U;
    EnemyKind kind = EnemyKind::Popcorn;
    std::uint8_t phase = 1U;      // boss spell phase, 1-based
    std::uint8_t pattern = 0U;
    bool boss = false;
};

struct Item {
    Vec2 pos;
    float vy = 1.5f;
    std::uint8_t kind = 0U;  // 0 = point, 1 = power
    bool active = true;
};

// Deterministic fixture hooks for host tests and tooling. Default-constructed
// values select the standard campaign; fixtures never alter core rules.
struct Scenario {
    int startingLives = 2;   // fatal hits tolerated before game over
    int startingBombs = 3;
    bool suppressCampaignWaves = false;
    bool disableEnemyFire = false;
    bool spawnBossImmediately = false;
    bool placeBulletOnPlayer = false;
    int ringOfBulletsAroundPlayer = 0;   // static bullets placed at radius 20
    int itemsAbovePlayer = 0;            // power items falling onto the player
};

// Pure hitbox geometry shared by the simulation and host tests.
bool hits(Vec2 a, float radiusA, Vec2 b, float radiusB);
float playerHitRadius(bool focused);

class Game {
public:
    static constexpr std::size_t kMaxItems = 256U;

    explicit Game(std::uint32_t seed = 1U, Scenario scenario = {});

    void step(const Input& input);

    Phase phase() const { return phase_; }
    int stage() const { return stage_; }
    int lives() const { return lives_; }
    int bombs() const { return bombs_; }
    int power() const { return power_; }
    std::uint32_t score() const { return score_; }
    std::uint32_t graze() const { return graze_; }
    Vec2 playerPosition() const { return player_; }
    bool playerInvulnerable() const { return invulnFrames_ > 0; }
    int stageFrame() const { return stageFrame_; }
    int stageIntroFrames() const { return stageIntroFrames_; }
    int bombFlashFrames() const { return bombFlashFrames_; }
    bool bossActive() const;
    int bossPhase() const;
    float bossPhaseHp() const;
    float bossPhaseMaxHp() const;

    const std::vector<PlayerBullet>& playerBullets() const { return playerBullets_; }
    const std::vector<EnemyBullet>& enemyBullets() const { return enemyBullets_; }
    const std::vector<Enemy>& enemies() const { return enemies_; }
    const std::vector<Item>& items() const { return items_; }

private:
    void startRun();
    void startStage(int stageNumber);
    void updatePlaying(const Input& input);
    void updatePlayer(const Input& input);
    void updatePlayerBullets();
    void updateEnemies(const Input& input);
    void updateEnemyBullets(const Input& input);
    void updateItems();
    void spawnCampaignWave();
    void spawnEnemy(EnemyKind kind, Vec2 pos, float hp, std::uint8_t pattern);
    void spawnEnemyBullet(Vec2 pos, float speed, float directionRadians,
                          float radius, std::uint8_t color);
    void fireAimed(Enemy& enemy, int count, float spreadRadians, float speed,
                   std::uint8_t color);
    void fireRing(Enemy& enemy, int count, float speed, float offsetRadians,
                  std::uint8_t color);
    void fireSpiral(Enemy& enemy, int count, float speed, std::uint8_t color);
    void killEnemy(std::size_t index);
    void dropLoot(const Enemy& enemy);
    void damageBossPhase(Enemy& boss);
    void killPlayer();
    void collectItem(std::size_t index);
    void clearEnemyBullets();
    void applyScenarioFixtures();
    std::uint32_t random();

    Scenario scenario_;
    std::uint32_t rng_ = 0U;
    Phase phase_ = Phase::Title;
    int stage_ = 0;
    int lives_ = 2;
    int bombs_ = 3;
    int power_ = 0;
    std::uint32_t score_ = 0U;
    std::uint32_t graze_ = 0U;
    Vec2 player_{kPlayerStartX, kPlayerStartY};
    int invulnFrames_ = 0;
    int shotCooldown_ = 0;
    int stageFrame_ = 0;
    int stageIntroFrames_ = 0;
    int bombFlashFrames_ = 0;
    bool bossDefeated_ = false;
    bool midBossSpawned_ = false;
    std::uint16_t nextEnemyId_ = 1U;
    bool prevConfirm_ = false;
    bool prevBack_ = false;
    bool prevBomb_ = false;
    std::vector<PlayerBullet> playerBullets_;
    std::vector<EnemyBullet> enemyBullets_;
    std::vector<Enemy> enemies_;
    std::vector<Item> items_;
};

}  // namespace th06::sim

// Platform-free TH06-style danmaku gameplay simulation.
// Deterministic fixed-step rules only: no rendering, devices or wall clock.
#include "sim.hpp"

#include <algorithm>
#include <cmath>
#include <cstddef>

namespace th06::sim {
namespace {

constexpr float kPi = 3.14159265358979323846f;
constexpr float kBulletRadius = 4.0f;
constexpr float kGrazeBonus = 15.0f;
constexpr int kRespawnInvulnerability = 180;
constexpr int kBombInvulnerability = 150;
constexpr int kStageIntroFrames = 120;
constexpr float kItemCollectRadius = 36.0f;
constexpr float kItemPointCollectRadius = 44.0f;
constexpr float kItemHomeSpeed = 3.0f;
constexpr float kItemFallSpeed = 1.5f;
constexpr std::size_t kMaxEnemies = 48U;

int bossFrameForStage(int stage) {
    switch (stage) {
        case 1: return 45 * 60;
        case 2: return 50 * 60;
        default: return 55 * 60;
    }
}

float phaseMaxHp(int stage, int phase) {
    static constexpr float kBase[3] = {800.0f, 1000.0f, 1200.0f};
    const int index = std::clamp(phase, 1, 3) - 1;
    const float scale = 1.0f + 0.15f * static_cast<float>(std::clamp(stage, 1, kStageCount) - 1);
    return kBase[index] * scale;
}

float normalizeMove(float value) {
    if (value > 1.0f) return 1.0f;
    if (value < -1.0f) return -1.0f;
    return value;
}

}  // namespace

bool hits(Vec2 a, float radiusA, Vec2 b, float radiusB) {
    const float dx = a.x - b.x;
    const float dy = a.y - b.y;
    const float radius = radiusA + radiusB;
    return dx * dx + dy * dy <= radius * radius;
}

float playerHitRadius(bool focused) {
    return focused ? kPlayerFocusHitRadius : kPlayerHitRadius;
}

Game::Game(std::uint32_t seed, Scenario scenario)
    : scenario_(scenario), rng_(seed == 0U ? 1U : seed) {}

std::uint32_t Game::random() {
    std::uint32_t x = rng_;
    x ^= x << 13U;
    x ^= x >> 17U;
    x ^= x << 5U;
    rng_ = x == 0U ? 0x9E3779B9U : x;
    return rng_;
}

void Game::step(const Input& input) {
    const bool confirmEdge = input.confirm && !prevConfirm_;
    const bool backEdge = input.back && !prevBack_;
    switch (phase_) {
        case Phase::Title:
            if (confirmEdge) startRun();
            break;
        case Phase::Playing:
            if (backEdge) {
                phase_ = Phase::Paused;
            } else {
                updatePlaying(input);
            }
            break;
        case Phase::Paused:
            if (backEdge || confirmEdge) phase_ = Phase::Playing;
            break;
        case Phase::StageClear:
            if (confirmEdge) {
                if (stage_ >= kStageCount) {
                    phase_ = Phase::Ending;
                } else {
                    startStage(stage_ + 1);
                }
            }
            break;
        case Phase::GameOver:
            if (confirmEdge) phase_ = Phase::Results;
            break;
        case Phase::Ending:
            if (confirmEdge) phase_ = Phase::Results;
            break;
        case Phase::Results:
            if (confirmEdge) {
                phase_ = Phase::Title;
                stage_ = 0;
            }
            break;
    }
    prevConfirm_ = input.confirm;
    prevBack_ = input.back;
    prevBomb_ = input.bomb;
}

void Game::startRun() {
    lives_ = scenario_.startingLives;
    bombs_ = scenario_.startingBombs;
    power_ = 0;
    score_ = 0U;
    graze_ = 0U;
    startStage(1);
}

void Game::startStage(int stageNumber) {
    phase_ = Phase::Playing;
    stage_ = stageNumber;
    stageFrame_ = 0;
    stageIntroFrames_ = kStageIntroFrames;
    invulnFrames_ = kStageIntroFrames;
    shotCooldown_ = 0;
    bombFlashFrames_ = 0;
    bossDefeated_ = false;
    midBossSpawned_ = false;
    player_ = {kPlayerStartX, kPlayerStartY};
    playerBullets_.clear();
    enemyBullets_.clear();
    enemies_.clear();
    items_.clear();
    applyScenarioFixtures();
}

void Game::applyScenarioFixtures() {
    if (scenario_.spawnBossImmediately) {
        spawnEnemy(EnemyKind::Boss, {kPlayerStartX, 96.0f},
                   phaseMaxHp(stage_, 1), 2U);
    }
    if (scenario_.placeBulletOnPlayer) {
        spawnEnemyBullet(player_, 0.0f, 0.0f, 5.0f, 4U);
    }
    if (scenario_.ringOfBulletsAroundPlayer > 0) {
        const int count = scenario_.ringOfBulletsAroundPlayer;
        for (int i = 0; i < count; ++i) {
            const float angle = static_cast<float>(i) * (2.0f * kPi / static_cast<float>(count));
            const Vec2 position{player_.x + std::cos(angle) * 20.0f,
                                player_.y + std::sin(angle) * 20.0f};
            spawnEnemyBullet(position, 0.0f, 0.0f, 5.0f, 4U);
        }
    }
    for (int i = 0; i < scenario_.itemsAbovePlayer; ++i) {
        if (items_.size() >= kMaxItems) break;
        items_.push_back(Item{{player_.x, player_.y - 40.0f - static_cast<float>(i) * 14.0f},
                              kItemFallSpeed, 1U, true});
    }
}

void Game::updatePlaying(const Input& input) {
    ++stageFrame_;
    if (stageIntroFrames_ > 0) --stageIntroFrames_;
    if (invulnFrames_ > 0) --invulnFrames_;
    if (bombFlashFrames_ > 0) --bombFlashFrames_;

    updatePlayer(input);
    updatePlayerBullets();
    updateEnemies(input);
    if (phase_ != Phase::Playing) return;
    updateEnemyBullets(input);
    updateItems();
}

void Game::updatePlayer(const Input& input) {
    float moveX = normalizeMove(input.moveX);
    float moveY = normalizeMove(input.moveY);
    const float lengthSquared = moveX * moveX + moveY * moveY;
    if (lengthSquared > 1.0f) {
        const float length = std::sqrt(lengthSquared);
        moveX /= length;
        moveY /= length;
    }
    const float speed = input.focus ? kFocusSpeed : kMoveSpeed;
    player_.x += moveX * speed;
    player_.y += moveY * speed;
    player_.x = std::clamp(player_.x, 6.0f, kFieldWidth - 6.0f);
    player_.y = std::clamp(player_.y, 6.0f, kFieldHeight - 6.0f);

    if (shotCooldown_ > 0) --shotCooldown_;
    if (input.shot && shotCooldown_ <= 0) {
        shotCooldown_ = 4;
        for (int level = 0; level <= power_; ++level) {
            const float offset = 6.0f + 4.0f * static_cast<float>(level);
            const float drift = 0.35f * static_cast<float>(level);
            for (int side = -1; side <= 1; side += 2) {
                if (playerBullets_.size() >= kMaxPlayerBullets) break;
                PlayerBullet bullet;
                bullet.pos = {player_.x + static_cast<float>(side) * offset, player_.y - 10.0f};
                bullet.vx = static_cast<float>(side) * drift;
                bullet.vy = -12.0f;
                bullet.damage = 10.0f;
                playerBullets_.push_back(bullet);
            }
        }
    }

    if (input.bomb && !prevBomb_ && bombs_ > 0) {
        --bombs_;
        clearEnemyBullets();
        invulnFrames_ = std::max(invulnFrames_, kBombInvulnerability);
        bombFlashFrames_ = 30;
        for (std::size_t i = enemies_.size(); i > 0U; --i) {
            Enemy& enemy = enemies_[i - 1U];
            enemy.hp -= 80.0f;
            if (enemy.hp <= 0.0f) {
                if (enemy.boss && enemy.phase < 3U) {
                    damageBossPhase(enemy);
                } else {
                    killEnemy(i - 1U);
                }
            }
        }
    }
}

void Game::updatePlayerBullets() {
    std::size_t i = playerBullets_.size();
    while (i > 0U) {
        --i;
        PlayerBullet& bullet = playerBullets_[i];
        bullet.pos.x += bullet.vx;
        bullet.pos.y += bullet.vy;
        if (bullet.pos.y < -24.0f || bullet.pos.x < -40.0f ||
            bullet.pos.x > kFieldWidth + 40.0f) {
            playerBullets_.erase(playerBullets_.begin() + static_cast<std::ptrdiff_t>(i));
            continue;
        }
        for (std::size_t e = 0; e < enemies_.size(); ++e) {
            Enemy& enemy = enemies_[e];
            if (!hits(bullet.pos, kBulletRadius, enemy.pos, enemy.radius)) continue;
            enemy.hp -= bullet.damage;
            playerBullets_.erase(playerBullets_.begin() + static_cast<std::ptrdiff_t>(i));
            if (enemy.hp <= 0.0f) {
                if (enemy.boss && enemy.phase < 3U) {
                    damageBossPhase(enemy);
                } else {
                    killEnemy(e);
                }
            }
            break;
        }
    }
}

void Game::damageBossPhase(Enemy& boss) {
    ++boss.phase;
    boss.hp = phaseMaxHp(stage_, static_cast<int>(boss.phase));
    boss.maxHp = boss.hp;
    boss.fireTimer = 30.0f;
    boss.angle = static_cast<float>(random() % 628U) / 100.0f;
    score_ += 5000U * static_cast<std::uint32_t>(stage_);
    clearEnemyBullets();
}

void Game::killEnemy(std::size_t index) {
    if (index >= enemies_.size()) return;
    const Enemy enemy = enemies_[index];
    if (enemy.boss) {
        score_ += 25000U * static_cast<std::uint32_t>(stage_);
        bossDefeated_ = true;
        dropLoot(enemy);
        enemies_.erase(enemies_.begin() + static_cast<std::ptrdiff_t>(index));
        phase_ = Phase::StageClear;
        clearEnemyBullets();
        return;
    }
    if (enemy.kind == EnemyKind::MiniBoss) {
        score_ += 1000U * static_cast<std::uint32_t>(stage_);
    } else {
        score_ += 100U * static_cast<std::uint32_t>(stage_);
    }
    dropLoot(enemy);
    enemies_.erase(enemies_.begin() + static_cast<std::ptrdiff_t>(index));
}

void Game::dropLoot(const Enemy& enemy) {
    auto spawn = [&](std::uint8_t kind) {
        if (items_.size() >= kMaxItems) return;
        items_.push_back(Item{enemy.pos, kItemFallSpeed, kind, true});
    };
    if (enemy.kind == EnemyKind::Popcorn) {
        const std::uint32_t roll = random() % 100U;
        if (roll < 30U) {
            spawn(1U);
        } else if (roll < 80U) {
            spawn(0U);
        }
        return;
    }
    spawn(1U);
    if (enemy.kind == EnemyKind::MiniBoss) {
        spawn(0U);
        spawn(0U);
    } else {
        spawn(0U);
        spawn(0U);
        spawn(0U);
    }
}

void Game::spawnEnemy(EnemyKind kind, Vec2 pos, float hp, std::uint8_t pattern) {
    if (enemies_.size() >= kMaxEnemies) return;
    Enemy enemy;
    enemy.pos = pos;
    enemy.hp = hp;
    enemy.maxHp = hp;
    enemy.id = nextEnemyId_++;
    enemy.kind = kind;
    enemy.pattern = pattern;
    enemy.fireTimer = 30.0f + static_cast<float>(enemy.id % 5U) * 6.0f;
    enemy.angle = static_cast<float>(random() % 628U) / 100.0f;
    switch (kind) {
        case EnemyKind::Popcorn:
            enemy.radius = 10.0f;
            enemy.vel = {0.0f, 1.6f};
            break;
        case EnemyKind::MiniBoss:
            enemy.radius = 22.0f;
            enemy.vel = {0.0f, 1.2f};
            break;
        case EnemyKind::Boss:
            enemy.radius = 30.0f;
            enemy.vel = {0.0f, 1.2f};
            enemy.boss = true;
            enemy.phase = 1U;
            break;
    }
    enemies_.push_back(enemy);
}

void Game::spawnCampaignWave() {
    if (scenario_.suppressCampaignWaves || bossActive() || bossDefeated_) return;
    if (enemies_.size() >= kMaxEnemies) return;
    const int bossFrame = bossFrameForStage(stage_);
    if (stageFrame_ < 40) return;
    const int interval = std::max(48, 96 - stage_ * 12);
    if (stageFrame_ < bossFrame - 120 && (stageFrame_ - 40) % interval == 0) {
        const int count = 3 + ((stageFrame_ - 40) / interval) % 3;
        for (int i = 0; i < count; ++i) {
            const float x = count == 1 ? kPlayerStartX
                                       : 40.0f + static_cast<float>(i) * (304.0f / static_cast<float>(count - 1));
            spawnEnemy(EnemyKind::Popcorn, {x, -18.0f - static_cast<float>(i) * 10.0f},
                       20.0f, static_cast<std::uint8_t>(((stageFrame_ - 40) / interval + i) % 2));
        }
    }
    if (!midBossSpawned_ && stageFrame_ >= bossFrame / 2) {
        midBossSpawned_ = true;
        spawnEnemy(EnemyKind::MiniBoss, {kPlayerStartX, -30.0f}, 300.0f, 1U);
    }
    if (!bossActive() && stageFrame_ >= bossFrame) {
        spawnEnemy(EnemyKind::Boss, {kPlayerStartX, -40.0f},
                   phaseMaxHp(stage_, 1), 2U);
    }
}

void Game::updateEnemies(const Input& input) {
    spawnCampaignWave();
    const float hitRadius = playerHitRadius(input.focus);
    for (std::size_t i = enemies_.size(); i > 0U && phase_ == Phase::Playing;) {
        Enemy& enemy = enemies_[i - 1U];
        enemy.age += 1.0f;
        switch (enemy.kind) {
            case EnemyKind::Popcorn: {
                const float rowY = 64.0f + static_cast<float>(enemy.id % 3U) * 24.0f;
                if (enemy.pos.y < rowY) {
                    enemy.vel.y = 1.6f;
                } else if (enemy.age < 260.0f) {
                    enemy.vel.y = 0.0f;
                    enemy.vel.x = enemy.pattern == 0U ? 0.7f : -0.7f;
                } else {
                    enemy.vel.y = 2.2f;
                }
                enemy.pos.x += enemy.vel.x;
                enemy.pos.y += enemy.vel.y;
                enemy.fireTimer -= 1.0f;
                if (!scenario_.disableEnemyFire && enemy.pos.y >= rowY && enemy.fireTimer <= 0.0f) {
                    enemy.fireTimer = static_cast<float>(std::max(36, 84 - stage_ * 8));
                    if (enemy.pattern == 0U) {
                        fireAimed(enemy, 3, 0.22f, 2.6f, 3U);
                    } else {
                        fireRing(enemy, 8, 2.0f, enemy.angle, 0U);
                    }
                }
                break;
            }
            case EnemyKind::MiniBoss: {
                if (enemy.pos.y < 110.0f) {
                    enemy.vel.y = 1.2f;
                } else {
                    enemy.vel.y = 0.0f;
                    enemy.vel.x = std::sin(enemy.age * 0.03f) * 1.0f;
                }
                enemy.pos.x += enemy.vel.x;
                enemy.pos.y += enemy.vel.y;
                enemy.fireTimer -= 1.0f;
                if (!scenario_.disableEnemyFire && enemy.pos.y >= 90.0f && enemy.fireTimer <= 0.0f) {
                    enemy.fireTimer = static_cast<float>(std::max(44, 70 - stage_ * 6));
                    fireRing(enemy, 12, 2.1f, enemy.angle + enemy.age * 0.05f, 5U);
                }
                if (enemy.age > 900.0f) enemy.vel.y = 2.0f;
                break;
            }
            case EnemyKind::Boss: {
                if (enemy.pos.y < 96.0f) {
                    enemy.vel.y = 1.2f;
                } else {
                    enemy.vel.y = 0.0f;
                    enemy.vel.x = std::sin(enemy.age * 0.03f) * 0.6f;
                }
                enemy.pos.x += enemy.vel.x;
                enemy.pos.y += enemy.vel.y;
                if (scenario_.disableEnemyFire || enemy.pos.y < 60.0f) break;
                enemy.fireTimer -= 1.0f;
                const int stage = stage_;
                if (enemy.phase == 1U) {
                    if (enemy.fireTimer <= 0.0f) {
                        enemy.fireTimer = static_cast<float>(std::max(32, 44 - stage * 4));
                        fireRing(enemy, 14, 2.2f, enemy.angle, 2U);
                    }
                } else if (enemy.phase == 2U) {
                    if (enemy.fireTimer <= 0.0f) {
                        enemy.fireTimer = static_cast<float>(std::max(30, 48 - stage * 4));
                        fireAimed(enemy, 5, 0.5f, 2.5f, 5U);
                    }
                    if (static_cast<int>(enemy.age) % 70 == 0) {
                        fireRing(enemy, 10, 1.8f, -enemy.angle, 4U);
                    }
                } else {
                    if (enemy.fireTimer <= 0.0f) {
                        enemy.fireTimer = 3.0f;
                        fireSpiral(enemy, 2, 2.0f, 1U);
                        enemy.angle += 0.31f;
                    }
                    if (static_cast<int>(enemy.age) % 90 == 0) {
                        fireAimed(enemy, 3, 0.3f, 2.7f, 6U);
                    }
                }
                break;
            }
        }
        const bool offscreen = enemy.pos.y > kFieldHeight + 60.0f ||
                               enemy.pos.x < -80.0f || enemy.pos.x > kFieldWidth + 80.0f;
        if (offscreen) {
            enemies_.erase(enemies_.begin() + static_cast<std::ptrdiff_t>(i - 1U));
            --i;
            continue;
        }
        if (!playerInvulnerable() && hits(player_, hitRadius, enemy.pos, enemy.radius)) {
            killPlayer();
            if (phase_ != Phase::Playing) return;
        }
        --i;
    }
}

void Game::fireAimed(Enemy& enemy, int count, float spreadRadians, float speed,
                     std::uint8_t color) {
    const float base = std::atan2(player_.y - enemy.pos.y, player_.x - enemy.pos.x);
    const float step = count > 1 ? spreadRadians / static_cast<float>(count - 1) : 0.0f;
    const float start = base - spreadRadians * 0.5f;
    for (int i = 0; i < count; ++i) {
        spawnEnemyBullet(enemy.pos, speed, start + step * static_cast<float>(i), 5.0f, color);
    }
}

void Game::fireRing(Enemy& enemy, int count, float speed, float offsetRadians,
                    std::uint8_t color) {
    for (int i = 0; i < count; ++i) {
        const float angle = offsetRadians + static_cast<float>(i) * (2.0f * kPi / static_cast<float>(count));
        spawnEnemyBullet(enemy.pos, speed, angle, 5.0f, color);
    }
}

void Game::fireSpiral(Enemy& enemy, int count, float speed, std::uint8_t color) {
    for (int i = 0; i < count; ++i) {
        const float angle = enemy.angle + static_cast<float>(i) * kPi;
        spawnEnemyBullet(enemy.pos, speed, angle, 5.0f, color);
    }
}

void Game::spawnEnemyBullet(Vec2 pos, float speed, float directionRadians,
                            float radius, std::uint8_t color) {
    if (enemyBullets_.size() >= kMaxEnemyBullets) return;
    EnemyBullet bullet;
    bullet.pos = pos;
    bullet.vx = std::cos(directionRadians) * speed;
    bullet.vy = std::sin(directionRadians) * speed;
    bullet.radius = radius;
    bullet.color = color;
    bullet.grazed = false;
    enemyBullets_.push_back(bullet);
}

void Game::updateEnemyBullets(const Input& input) {
    const float hitRadius = playerHitRadius(input.focus);
    for (std::size_t i = enemyBullets_.size(); i > 0U && phase_ == Phase::Playing;) {
        EnemyBullet& bullet = enemyBullets_[i - 1U];
        bullet.pos.x += bullet.vx;
        bullet.pos.y += bullet.vy;
        const float dx = bullet.pos.x - player_.x;
        const float dy = bullet.pos.y - player_.y;
        const float distanceSquared = dx * dx + dy * dy;
        const float hitRange = hitRadius + bullet.radius;
        const float grazeRange = hitRange + kGrazeBonus;
        if (!bullet.grazed && distanceSquared <= grazeRange * grazeRange &&
            distanceSquared > hitRange * hitRange) {
            bullet.grazed = true;
            ++graze_;
            score_ += 50U;
        }
        if (distanceSquared <= hitRange * hitRange && !playerInvulnerable()) {
            killPlayer();
            if (phase_ != Phase::Playing) return;
        }
        if (bullet.pos.x < -40.0f || bullet.pos.x > kFieldWidth + 40.0f ||
            bullet.pos.y < -40.0f || bullet.pos.y > kFieldHeight + 40.0f) {
            enemyBullets_.erase(enemyBullets_.begin() + static_cast<std::ptrdiff_t>(i - 1U));
        }
        --i;
    }
}

void Game::updateItems() {
    for (std::size_t i = items_.size(); i > 0U; --i) {
        Item& item = items_[i - 1U];
        if (!item.active) continue;
        if (item.pos.y < 100.0f) {
            const float dx = player_.x - item.pos.x;
            const float dy = player_.y - item.pos.y;
            const float length = std::sqrt(dx * dx + dy * dy);
            if (length > 0.001f) {
                item.pos.x += dx / length * kItemHomeSpeed;
                item.pos.y += dy / length * kItemHomeSpeed;
            }
        } else {
            item.pos.y += item.vy;
        }
        const float radius = item.kind == 1U ? kItemCollectRadius : kItemPointCollectRadius;
        if (hits(item.pos, 0.0f, player_, radius)) {
            collectItem(i - 1U);
            continue;
        }
        if (item.pos.y > kFieldHeight + 30.0f) item.active = false;
    }
    items_.erase(std::remove_if(items_.begin(), items_.end(),
                                [](const Item& item) { return !item.active; }),
                 items_.end());
}

void Game::collectItem(std::size_t index) {
    if (index >= items_.size()) return;
    const Item item = items_[index];
    if (item.kind == 1U) {
        power_ = std::min(4, power_ + 1);
        score_ += 500U + 100U * static_cast<std::uint32_t>(stage_);
    } else {
        score_ += 1000U * static_cast<std::uint32_t>(stage_);
    }
    items_.erase(items_.begin() + static_cast<std::ptrdiff_t>(index));
}

void Game::killPlayer() {
    --lives_;
    if (lives_ < 0) {
        phase_ = Phase::GameOver;
        return;
    }
    player_ = {kPlayerStartX, kPlayerStartY};
    invulnFrames_ = kRespawnInvulnerability;
    shotCooldown_ = 0;
}

void Game::clearEnemyBullets() {
    enemyBullets_.clear();
}

bool Game::bossActive() const {
    for (const Enemy& enemy : enemies_) {
        if (enemy.boss) return true;
    }
    return false;
}

int Game::bossPhase() const {
    for (const Enemy& enemy : enemies_) {
        if (enemy.boss) return static_cast<int>(enemy.phase);
    }
    return 0;
}

float Game::bossPhaseHp() const {
    for (const Enemy& enemy : enemies_) {
        if (enemy.boss) return enemy.hp;
    }
    return 0.0f;
}

float Game::bossPhaseMaxHp() const {
    for (const Enemy& enemy : enemies_) {
        if (enemy.boss) return enemy.maxHp;
    }
    return 0.0f;
}

}  // namespace th06::sim

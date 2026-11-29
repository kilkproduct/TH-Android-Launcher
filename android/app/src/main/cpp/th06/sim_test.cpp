#include "sim.hpp"

#include <cmath>
#include <cstdint>
#include <iostream>
#include <string>

namespace {

bool require(bool condition, const char* message) {
    if (!condition) std::cerr << "FAIL: " << message << '\n';
    return condition;
}

void stepFor(th06::sim::Game& game, int frames, th06::sim::Input input = {}) {
    for (int i = 0; i < frames; ++i) game.step(input);
}

void startRun(th06::sim::Game& game) {
    th06::sim::Input confirm;
    confirm.confirm = true;
    game.step(confirm);
}

th06::sim::Scenario fireDisabledFixture() {
    th06::sim::Scenario scenario;
    scenario.suppressCampaignWaves = true;
    scenario.disableEnemyFire = true;
    return scenario;
}

}  // namespace

int main() {
    using th06::sim::Game;
    using th06::sim::Input;
    using th06::sim::Phase;
    using th06::sim::Scenario;
    using th06::sim::Vec2;
    bool ok = true;

    // Title screen starts a run once; held confirm must not skip stages.
    {
        Game game(1U);
        ok &= require(game.phase() == Phase::Title, "fresh game shows title");
        ok &= require(game.stage() == 0, "title has no stage");
        startRun(game);
        ok &= require(game.phase() == Phase::Playing, "confirm starts the run");
        ok &= require(game.stage() == 1, "run starts at stage 1");
        ok &= require(game.lives() == 2, "campaign starts with two spare lives");
        ok &= require(game.bombs() == 3, "campaign starts with three bombs");
        stepFor(game, 5, Input{});
        Input held;
        held.confirm = true;
        stepFor(game, 5, held);
        ok &= require(game.phase() == Phase::Playing && game.stage() == 1,
                      "held confirm only starts once");
    }

    // Movement is clamped to the field and focus halves the speed.
    {
        Game normal(1U);
        startRun(normal);
        const float startX = normal.playerPosition().x;
        Input move;
        move.moveX = 1.0f;
        stepFor(normal, 60, move);
        const float normalDelta = normal.playerPosition().x - startX;
        ok &= require(normalDelta > 160.0f && normalDelta < 200.0f,
                      "normal movement covers 60 frames at full speed");
        ok &= require(normal.playerPosition().y == 400.0f, "horizontal input does not drift y");
        stepFor(normal, 240, move);
        ok &= require(normal.playerPosition().x <= th06::sim::kFieldWidth - 6.0f + 0.001f,
                      "player cannot leave the right field edge");

        Game focused(1U);
        startRun(focused);
        const float focusStartX = focused.playerPosition().x;
        Input focusMove;
        focusMove.moveX = 1.0f;
        focusMove.focus = true;
        stepFor(focused, 60, focusMove);
        const float focusDelta = focused.playerPosition().x - focusStartX;
        ok &= require(focusDelta > 40.0f && focusDelta < 120.0f,
                      "focus movement covers about half the normal distance");
        ok &= require(th06::sim::playerHitRadius(true) <
                          th06::sim::playerHitRadius(false),
                      "focus shrinks the hitbox");
        ok &= require(th06::sim::hits({0.0f, 0.0f}, 4.0f, {3.0f, 0.0f}, 4.0f),
                      "overlapping hitboxes collide");
        ok &= require(!th06::sim::hits({0.0f, 0.0f}, 4.0f, {9.0f, 0.0f}, 4.0f),
                      "separated hitboxes do not collide");
    }

    // Holding fire produces a steady stream of player bullets.
    {
        Game game(1U);
        startRun(game);
        Input shoot;
        shoot.shot = true;
        stepFor(game, 12, shoot);
        ok &= require(game.playerBullets().size() >= 6U,
                      "held shot fires on cooldown");
        stepFor(game, 120, Input{});
        ok &= require(game.playerBullets().empty(),
                      "player bullets expire when they leave the field");
    }

    // Campaign waves spawn and shoot without any player input.
    {
        Game game(1U);
        startRun(game);
        stepFor(game, 90);
        ok &= require(!game.enemies().empty(), "first wave arrives within 90 frames");
        stepFor(game, 510);
        ok &= require(!game.enemyBullets().empty(), "enemies fire during the stage");
    }

    // A bullet parked on the player costs a life after stage-entry invulnerability.
    {
        Scenario scenario = fireDisabledFixture();
        scenario.placeBulletOnPlayer = true;
        scenario.startingLives = 2;
        Game game(1U, scenario);
        startRun(game);
        stepFor(game, 200);
        ok &= require(game.phase() == Phase::Playing, "one hit does not end the run");
        ok &= require(game.lives() == 1, "one hit costs exactly one life");
        ok &= require(game.playerInvulnerable(), "respawn grants invulnerability");
    }

    // With no spare lives the same hit ends the game.
    {
        Scenario scenario = fireDisabledFixture();
        scenario.placeBulletOnPlayer = true;
        scenario.startingLives = 0;
        Game game(1U, scenario);
        startRun(game);
        stepFor(game, 200);
        ok &= require(game.phase() == Phase::GameOver, "fatal hit reaches game over");
    }

    // Game over and results return to the title on confirm.
    {
        Scenario scenario = fireDisabledFixture();
        scenario.placeBulletOnPlayer = true;
        scenario.startingLives = 0;
        Game game(1U, scenario);
        startRun(game);
        stepFor(game, 200);
        startRun(game);  // confirm advances game over -> results
        ok &= require(game.phase() == Phase::Results, "game over advances to results");
        stepFor(game, 1);  // release confirm before the next press
        startRun(game);
        ok &= require(game.phase() == Phase::Title, "results return to the title");
    }

    // A bomb clears the screen, consumes stock and makes the player invulnerable.
    {
        Scenario scenario = fireDisabledFixture();
        scenario.ringOfBulletsAroundPlayer = 12;
        Game game(1U, scenario);
        startRun(game);
        ok &= require(game.enemyBullets().size() >= 12U,
                      "scenario ring bullets exist before the bomb");
        Input bomb;
        bomb.bomb = true;
        game.step(bomb);
        ok &= require(game.enemyBullets().empty(), "bomb clears every enemy bullet");
        ok &= require(game.bombs() == 2, "bomb consumes one stock");
        ok &= require(game.playerInvulnerable(), "bomb grants invulnerability");
    }

    // Grazing scores when bullets pass close without touching the hitbox.
    {
        Scenario scenario = fireDisabledFixture();
        scenario.ringOfBulletsAroundPlayer = 12;
        Game game(1U, scenario);
        startRun(game);
        stepFor(game, 10);
        ok &= require(game.graze() >= 10U, "nearby bullets are grazed");
        ok &= require(game.lives() == 2, "grazing does not cost lives");
    }

    // Power items are collected on contact and cap at the maximum level.
    {
        Scenario scenario = fireDisabledFixture();
        scenario.itemsAbovePlayer = 5;
        Game game(1U, scenario);
        startRun(game);
        stepFor(game, 90);
        ok &= require(game.power() == 4, "power caps at four after five pickups");
        ok &= require(game.score() >= 500U, "point pickups add score");
    }

    // Boss rush: shooting advances spell phases until the stage is cleared.
    {
        Scenario scenario = fireDisabledFixture();
        scenario.spawnBossImmediately = true;
        scenario.startingLives = 9;
        Game game(1U, scenario);
        startRun(game);
        ok &= require(game.enemies().size() == 1U && game.enemies().front().boss,
                      "boss rush spawns exactly one boss");
        ok &= require(game.bossActive() && game.bossPhase() == 1,
                      "boss starts at phase one");
        Input shoot;
        shoot.shot = true;
        int maxPhase = 1;
        int frames = 0;
        while (game.phase() == Phase::Playing && frames < 3000) {
            game.step(shoot);
            ++frames;
            if (game.bossPhase() > maxPhase) maxPhase = game.bossPhase();
        }
        ok &= require(game.phase() == Phase::StageClear,
                      "boss defeat reaches stage clear");
        ok &= require(maxPhase == 3, "boss has three spell phases");
        ok &= require(game.score() > 0U, "scoring happens during the fight");

        // Held confirm advances exactly one stage.
        Input held;
        held.confirm = true;
        stepFor(game, 5, held);
        ok &= require(game.phase() == Phase::Playing && game.stage() == 2,
                      "stage clear advances to stage 2 exactly once");
    }

    // Full route: three stages, ending, results, title.
    {
        Scenario scenario = fireDisabledFixture();
        scenario.spawnBossImmediately = true;
        scenario.startingLives = 9;
        Game game(1U, scenario);
        startRun(game);
        Input shoot;
        shoot.shot = true;
        for (int stage = 1; stage <= th06::sim::kStageCount; ++stage) {
            int frames = 0;
            while (game.phase() == Phase::Playing && frames < 3000) {
                game.step(shoot);
                ++frames;
            }
            ok &= require(game.phase() == Phase::StageClear && game.stage() == stage,
                          "each stage reaches its own clear state");
            Input held;
            held.confirm = true;
            stepFor(game, 5, held);
        }
        ok &= require(game.phase() == Phase::Ending,
                      "third stage clear leads to the ending");
        stepFor(game, 1);  // release confirm before the next press
        startRun(game);
        ok &= require(game.phase() == Phase::Results, "ending advances to results");
        stepFor(game, 1);
        startRun(game);
        ok &= require(game.phase() == Phase::Title, "results return to the title");
        ok &= require(game.stage() == 0, "title resets the stage counter");
    }

    // Same seed and inputs produce identical runs.
    {
        Game a(7U);
        Game b(7U);
        startRun(a);
        startRun(b);
        for (int frame = 0; frame < 1200; ++frame) {
            Input input;
            input.moveX = (frame % 60) < 30 ? 1.0f : -1.0f;
            input.moveY = (frame % 90) < 45 ? 0.5f : -0.5f;
            input.shot = (frame % 4) != 0;
            input.focus = (frame % 100) < 20;
            a.step(input);
            b.step(input);
        }
        ok &= require(a.phase() == b.phase() && a.stage() == b.stage() &&
                          a.lives() == b.lives() && a.score() == b.score() &&
                          a.graze() == b.graze() &&
                          a.playerPosition().x == b.playerPosition().x &&
                          a.playerPosition().y == b.playerPosition().y &&
                          a.enemyBullets().size() == b.enemyBullets().size() &&
                          a.enemies().size() == b.enemies().size() &&
                          a.playerBullets().size() == b.playerBullets().size(),
                      "identical seeds and inputs stay in lockstep");
    }

    // The enemy bullet pool is hard-capped even when a fixture asks for more.
    {
        Scenario scenario = fireDisabledFixture();
        scenario.ringOfBulletsAroundPlayer = 1300;
        Game game(3U, scenario);
        startRun(game);
        ok &= require(game.enemyBullets().size() == th06::sim::kMaxEnemyBullets,
                      "fixture bullets saturate exactly at the hard cap");
        ok &= require(game.enemyBullets().size() <= th06::sim::kMaxEnemyBullets,
                      "enemy bullets respect the hard cap");
    }

    if (!ok) {
        std::cerr << "th06 sim tests failed\n";
        return 1;
    }
    std::cout << "th06 sim tests passed\n";
    return 0;
}

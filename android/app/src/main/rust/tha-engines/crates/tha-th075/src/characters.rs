//! The eleven fighters of Touhou 07.5 and their per-character rules.
//!
//! Research base (see `docs/engines/TH075.md` for the source links and what is
//! confirmed versus inferred): all eleven characters are playable, every character
//! shares the same *list* of normal attacks (A, B, 6A, 6B, 2A, 2B, 8A, 8B, 22A, 22B,
//! dash attacks, fA/fB/C projectiles and their angled variants) while differing in
//! frame data, projectile shape and speed, three special moves, and two spell cards
//! chosen at character select (one used on the first health bar, one on the second).
//!
//! Stats here are this engine's own numbers, tuned so the shared move list behaves
//! like the original's *structure*: heavy characters are slower and knock back
//! farther, fast characters dash farther, and projectile characters zone. They are
//! not extracted from the original executable — the original's frame data is not
//! public — so a frame-perfect reproduction is explicitly out of scope (documented in
//! TH075.md under "Known limitations").

use tha_core::canvas::rgb;

/// Identifies a fighter.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CharacterId {
    Reimu,
    Marisa,
    Sakuya,
    Youmu,
    Remilia,
    Yuyuko,
    Yukari,
    Alice,
    Patchouli,
    Meiling,
    Suika,
}

/// Roster order, which is also character-select order.
pub const ROSTER: [CharacterId; 11] = [
    CharacterId::Reimu,
    CharacterId::Marisa,
    CharacterId::Sakuya,
    CharacterId::Youmu,
    CharacterId::Remilia,
    CharacterId::Yuyuko,
    CharacterId::Yukari,
    CharacterId::Alice,
    CharacterId::Patchouli,
    CharacterId::Meiling,
    CharacterId::Suika,
];

impl CharacterId {
    pub fn index(self) -> usize {
        match self {
            CharacterId::Reimu => 0,
            CharacterId::Marisa => 1,
            CharacterId::Sakuya => 2,
            CharacterId::Youmu => 3,
            CharacterId::Remilia => 4,
            CharacterId::Yuyuko => 5,
            CharacterId::Yukari => 6,
            CharacterId::Alice => 7,
            CharacterId::Patchouli => 8,
            CharacterId::Meiling => 9,
            CharacterId::Suika => 10,
        }
    }

    /// Wraps an index into the roster, so a corrupted save cannot pick a character
    /// that does not exist.
    pub fn from_index(index: usize) -> CharacterId {
        ROSTER[index % ROSTER.len()]
    }

    /// The full roster, in menu order.
    pub fn roster() -> &'static [CharacterId] {
        &ROSTER
    }

    pub fn profile(self) -> &'static CharacterProfile {
        &PROFILES[self.index()]
    }

    pub fn name(self) -> &'static str {
        self.profile().name
    }

    pub fn title(self) -> &'static str {
        self.profile().title
    }
}

/// What a character's fA/fB/C projectiles look like and how they travel.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ProjectileStyle {
    /// Small fast amulets.
    Talisman,
    /// Orbs that arc slowly.
    Orb,
    /// Thrown knives, very fast, short-lived.
    Knife,
    /// Crescent sword waves.
    SwordWave,
    /// Bats that drift and hover.
    Bat,
    /// Butterflies that weave.
    Butterfly,
    /// Dolls that float and then home slightly.
    Doll,
    /// Elemental pellets whose colour depends on the character.
    Element,
    /// Magic missiles.
    Star,
    /// Laser beams that pierce.
    Laser,
}

/// One special move, triggered by a motion input plus A, B or C.
#[derive(Clone, Copy, Debug)]
pub struct SpecialDef {
    pub name: &'static str,
    /// Motion that precedes the button.
    pub motion: Motion,
    pub kind: SpecialKind,
    /// Spirit cost as a fraction of the gauge.
    pub spirit_cost: f32,
    /// Damage of the A button version; B and C scale from it.
    pub damage: i32,
    /// Frames before the hitbox appears.
    pub startup: u32,
    /// Frames the hitbox is live.
    pub active: u32,
    /// Frames of recovery after the hitbox.
    pub recovery: u32,
}

impl SpecialDef {
    /// Damage for a button strength: A is the base, B is stronger, C is strongest.
    pub fn damage_for(&self, strength: ButtonStrength) -> i32 {
        match strength {
            ButtonStrength::A => self.damage,
            ButtonStrength::B => self.damage * 5 / 4,
            ButtonStrength::C => self.damage * 3 / 2,
        }
    }

    pub fn total_frames(&self) -> u32 {
        self.startup + self.active + self.recovery
    }
}

/// Motion inputs. Values follow the original's numpad notation.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Motion {
    /// 236: quarter circle forward.
    QuarterForward,
    /// 214: quarter circle back.
    QuarterBack,
    /// 623: dragon punch.
    DragonPunch,
    /// 421: reverse dragon punch.
    ReverseDragonPunch,
    /// 41236: half circle forward.
    HalfCircleForward,
    /// 412: half quarter back.
    HalfQuarterBack,
}

impl Motion {
    /// Sequence of numpad digits the player must pass through.
    pub fn sequence(self) -> &'static [u8] {
        match self {
            Motion::QuarterForward => &[2, 3, 6],
            Motion::QuarterBack => &[2, 1, 4],
            Motion::DragonPunch => &[6, 2, 3],
            Motion::ReverseDragonPunch => &[4, 2, 1],
            Motion::HalfCircleForward => &[4, 1, 2, 3, 6],
            Motion::HalfQuarterBack => &[4, 1, 2],
        }
    }

    pub fn notation(self) -> &'static str {
        match self {
            Motion::QuarterForward => "236",
            Motion::QuarterBack => "214",
            Motion::DragonPunch => "623",
            Motion::ReverseDragonPunch => "421",
            Motion::HalfCircleForward => "41236",
            Motion::HalfQuarterBack => "412",
        }
    }
}

/// Which button was pressed with a motion.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ButtonStrength {
    A,
    B,
    C,
}

impl ButtonStrength {
    pub fn label(self) -> &'static str {
        match self {
            ButtonStrength::A => "A",
            ButtonStrength::B => "B",
            ButtonStrength::C => "C",
        }
    }
}

/// Behaviour of a special move. The behaviour names are the contract between this
/// data and `combat.rs`'s implementation.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SpecialKind {
    /// Fires the character's projectile, stronger than the C button.
    ProjectileBarrage,
    /// Steps forward with a melee strike that grazes projectiles.
    RushStrike,
    /// Rising attack; invulnerable before the hitbox.
    RisingStrike,
    /// Slow, heavy strike that knocks down.
    OverheadSmash,
    /// Teleport behind the opponent (ground) or a short hop (air).
    Teleport,
    /// Multi-hit slash; repeats if the motion is entered again quickly.
    MultiSlash,
    /// Command grab: unblockable at close range.
    CommandGrab,
    /// Grows large for a heavy stomp (Suika's trademark).
    GiantStomp,
    /// Stops time briefly: the opponent freezes while the user moves (Sakuya).
    TimeStop,
    /// Places a doll that detonates (Alice).
    DollBomb,
    /// A beam that pierces and burns spirit on block (Marisa/Patchouli).
    Beam,
    /// A spinning bat swarm that lingers (Remilia).
    BatSwarm,
    /// Butterfly field that drains spirit (Yuyuko).
    ButterflyField,
    /// Boundary warp: teleport plus a projectile (Yukari).
    BoundaryWarp,
    /// Sword draw with long reach and a fast cancel window (Youmu).
    SwordDraw,
}

/// A spell card. Each character brings two; the first is declared on the first health
/// bar, the second on the second (the original's "First Sign" and "Second Sign").
#[derive(Clone, Copy, Debug)]
pub struct SpellDef {
    pub name: &'static str,
    pub kind: SpellKind,
    /// Sign Power needed at minimum to use it.
    pub sign_cost: u8,
    /// Spirit cost as a fraction of the gauge.
    pub spirit_cost: f32,
    /// Total damage if every hit connects.
    pub damage: i32,
    pub description: &'static str,
}

/// Spell card behaviour.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SpellKind {
    /// A wall of homing projectiles.
    Barrage,
    /// A long beam held for several frames.
    Beam,
    /// A large close-range burst.
    Burst,
    /// Several homing projectiles that chase the opponent.
    Homing,
    /// A field around the user that damages on contact and clears bullets.
    Field,
    /// A rush of melee hits with invulnerability.
    Rush,
    /// A giant projectile that crosses the screen slowly.
    Giant,
    /// Stops time, then a flurry of knives.
    TimeStopRush,
}

/// One full character definition.
pub struct CharacterProfile {
    pub id: CharacterId,
    pub name: &'static str,
    pub title: &'static str,
    /// What makes this character distinct, in the player's terms.
    pub ability: &'static str,
    pub walk_speed: f32,
    pub back_speed: f32,
    pub dash_speed: f32,
    pub dash_frames: u32,
    pub jump_velocity: f32,
    pub gravity: f32,
    /// Air dashes available before landing.
    pub air_dashes: u8,
    /// Knockback multiplier applied to this character; heavy characters fly less.
    pub weight: f32,
    /// Speed multiplier for this character's melee moves.
    pub melee_speed: f32,
    /// Damage multiplier for this character's melee moves.
    pub melee_power: f32,
    pub projectile: ProjectileStyle,
    pub projectile_speed: f32,
    pub primary: u32,
    pub secondary: u32,
    pub accent: u32,
    pub specials: [SpecialDef; 3],
    pub spells: [SpellDef; 2],
}

const fn special(
    name: &'static str,
    motion: Motion,
    kind: SpecialKind,
    spirit_cost: f32,
    damage: i32,
    startup: u32,
    active: u32,
    recovery: u32,
) -> SpecialDef {
    SpecialDef {
        name,
        motion,
        kind,
        spirit_cost,
        damage,
        startup,
        active,
        recovery,
    }
}

const fn spell(
    name: &'static str,
    kind: SpellKind,
    sign_cost: u8,
    spirit_cost: f32,
    damage: i32,
    description: &'static str,
) -> SpellDef {
    SpellDef {
        name,
        kind,
        sign_cost,
        spirit_cost,
        damage,
        description,
    }
}

/// The eleven profiles. Spell-card names marked with * are the ones the Touhou Wiki's
/// IaMP pages state explicitly; the rest use this engine's own descriptive names
/// because the per-character spell list was not recoverable from the wiki in this
/// session (documented in TH075.md rather than presented as canonical).
pub static PROFILES: [CharacterProfile; 11] = [
    // ── Reimu ──────────────────────────────────────────────────────────────────
    CharacterProfile {
        id: CharacterId::Reimu,
        name: "REIMU",
        title: "WONDROUS SHRINE MAIDEN",
        ability: "Balanced movement, homing amulets and a strong guard.",
        walk_speed: 2.4,
        back_speed: 2.0,
        dash_speed: 7.2,
        dash_frames: 14,
        jump_velocity: -10.2,
        gravity: 0.62,
        air_dashes: 2,
        weight: 1.0,
        melee_speed: 1.0,
        melee_power: 1.0,
        projectile: ProjectileStyle::Talisman,
        projectile_speed: 6.5,
        primary: rgb(200, 40, 60),
        secondary: rgb(250, 240, 230),
        accent: rgb(240, 200, 90),
        specials: [
            special("DIVINE SPIRIT SEAL", Motion::QuarterForward, SpecialKind::ProjectileBarrage, 0.10, 700, 10, 8, 16),
            special("ASCENSION KICK", Motion::DragonPunch, SpecialKind::RisingStrike, 0.12, 950, 4, 8, 22),
            special("BARRIER PUSH", Motion::QuarterBack, SpecialKind::RushStrike, 0.08, 800, 8, 6, 18),
        ],
        spells: [
            spell("FANTASY SEAL —SPREAD—*", SpellKind::Barrage, 2, 0.25, 2600, "Homing amulets fill the screen."),
            spell("FANTASY SEAL —CONCENTRATE—*", SpellKind::Beam, 3, 0.30, 3200, "A narrow, powerful beam."),
        ],
    },
    // ── Marisa ────────────────────────────────────────────────────────────────
    CharacterProfile {
        id: CharacterId::Marisa,
        name: "MARISA",
        title: "ORDINARY MAGICIAN",
        ability: "Fast dash, laser pressure and the strongest single spell.",
        walk_speed: 2.5,
        back_speed: 2.1,
        dash_speed: 8.0,
        dash_frames: 16,
        jump_velocity: -10.0,
        gravity: 0.64,
        air_dashes: 2,
        weight: 0.96,
        melee_speed: 1.05,
        melee_power: 1.05,
        projectile: ProjectileStyle::Star,
        projectile_speed: 7.0,
        primary: rgb(30, 30, 40),
        secondary: rgb(250, 250, 250),
        accent: rgb(255, 220, 80),
        specials: [
            special("MAGIC MISSILE", Motion::QuarterForward, SpecialKind::ProjectileBarrage, 0.10, 750, 8, 10, 14),
            special("WITCH LEAP", Motion::DragonPunch, SpecialKind::RisingStrike, 0.12, 900, 5, 7, 20),
            special("MASTER SPARK CHARGE", Motion::HalfCircleForward, SpecialKind::Beam, 0.20, 1500, 18, 12, 20),
        ],
        spells: [
            spell("ORRERY'S SUN*", SpellKind::Homing, 2, 0.25, 2800, "Orbs orbit the caster, then launch."),
            spell("FINAL SPARK*", SpellKind::Beam, 4, 0.40, 4000, "Everything, in one beam."),
        ],
    },
    // ── Sakuya ────────────────────────────────────────────────────────────────
    CharacterProfile {
        id: CharacterId::Sakuya,
        name: "SAKUYA",
        title: "PERFECT AND ELEGANT SERVANT",
        ability: "Knife barrages and time manipulation.",
        walk_speed: 2.3,
        back_speed: 1.9,
        dash_speed: 7.6,
        dash_frames: 13,
        jump_velocity: -10.4,
        gravity: 0.60,
        air_dashes: 2,
        weight: 0.98,
        melee_speed: 1.1,
        melee_power: 0.95,
        projectile: ProjectileStyle::Knife,
        projectile_speed: 9.0,
        primary: rgb(90, 110, 170),
        secondary: rgb(245, 245, 250),
        accent: rgb(180, 190, 210),
        specials: [
            special("THROWING KNIVES", Motion::QuarterForward, SpecialKind::ProjectileBarrage, 0.08, 650, 8, 6, 12),
            special("SOUL SLICER", Motion::QuarterBack, SpecialKind::RushStrike, 0.10, 850, 7, 5, 16),
            special("SILVER CHAIN", Motion::DragonPunch, SpecialKind::RisingStrike, 0.12, 900, 4, 8, 20),
        ],
        spells: [
            spell("PRIVATE SQUARE*", SpellKind::TimeStopRush, 2, 0.28, 2700, "Time stops; knives fall like rain."),
            spell("SAKUYA'S WORLD*", SpellKind::TimeStopRush, 3, 0.34, 3400, "Longer stop, more knives."),
        ],
    },
    // ── Youmu ─────────────────────────────────────────────────────────────────
    CharacterProfile {
        id: CharacterId::Youmu,
        name: "YOUMU",
        title: "HALF-GHOST GARDENER",
        ability: "Long sword reach and a three-stage slash that repeats.",
        walk_speed: 2.4,
        back_speed: 1.9,
        dash_speed: 7.4,
        dash_frames: 14,
        jump_velocity: -10.3,
        gravity: 0.62,
        air_dashes: 2,
        weight: 1.0,
        melee_speed: 1.05,
        melee_power: 1.15,
        projectile: ProjectileStyle::SwordWave,
        projectile_speed: 6.0,
        primary: rgb(70, 120, 90),
        secondary: rgb(235, 240, 235),
        accent: rgb(200, 215, 200),
        specials: [
            special("NETHER WORLDS", Motion::QuarterBack, SpecialKind::MultiSlash, 0.12, 1000, 6, 10, 24),
            special("ROKU KON", Motion::QuarterForward, SpecialKind::SwordDraw, 0.10, 950, 7, 5, 18),
            special("PHANTOM HALF", Motion::HalfCircleForward, SpecialKind::RushStrike, 0.14, 1150, 9, 6, 22),
        ],
        spells: [
            spell("SLASH OF ETERNITY", SpellKind::Rush, 2, 0.26, 2900, "A rush of sword strikes."),
            spell("GHOSTLY HALF CONFINEMENT", SpellKind::Field, 3, 0.30, 2500, "A field of phantom blades."),
        ],
    },
    // ── Remilia ───────────────────────────────────────────────────────────────
    CharacterProfile {
        id: CharacterId::Remilia,
        name: "REMILIA",
        title: "SCARLET DEVIL",
        ability: "Short, fast chains of dashes; three air dashes.",
        walk_speed: 2.6,
        back_speed: 2.2,
        dash_speed: 8.6,
        dash_frames: 9,
        jump_velocity: -10.6,
        gravity: 0.66,
        air_dashes: 3,
        weight: 0.92,
        melee_speed: 1.15,
        melee_power: 1.0,
        projectile: ProjectileStyle::Bat,
        projectile_speed: 5.5,
        primary: rgb(140, 30, 50),
        secondary: rgb(240, 220, 230),
        accent: rgb(220, 60, 80),
        specials: [
            special("VAMPIRE CLAW", Motion::QuarterForward, SpecialKind::RushStrike, 0.10, 900, 6, 6, 14),
            special("SCARLET BAT SWARM", Motion::QuarterBack, SpecialKind::BatSwarm, 0.14, 1100, 12, 20, 18),
            special("DEMON KING DIVE", Motion::DragonPunch, SpecialKind::RisingStrike, 0.12, 950, 4, 8, 18),
        ],
        spells: [
            spell("SCARLET SIGN —SCARLET SHOOT—", SpellKind::Barrage, 2, 0.25, 2700, "Spears of crimson light."),
            spell("RED THE NIGHTLESS", SpellKind::Rush, 3, 0.32, 3300, "A chain of dashes and claws."),
        ],
    },
    // ── Yuyuko ────────────────────────────────────────────────────────────────
    CharacterProfile {
        id: CharacterId::Yuyuko,
        name: "YUYUKO",
        title: "GHOST PRINCESS",
        ability: "Butterflies that drain spirit, and a command grab.",
        walk_speed: 2.2,
        back_speed: 1.8,
        dash_speed: 6.8,
        dash_frames: 15,
        jump_velocity: -9.8,
        gravity: 0.58,
        air_dashes: 2,
        weight: 1.05,
        melee_speed: 0.95,
        melee_power: 1.1,
        projectile: ProjectileStyle::Butterfly,
        projectile_speed: 5.0,
        primary: rgb(120, 130, 200),
        secondary: rgb(200, 220, 240),
        accent: rgb(230, 240, 250),
        specials: [
            special("DEATH BUTTERFLY", Motion::QuarterForward, SpecialKind::ButterflyField, 0.12, 1000, 12, 16, 16),
            special("GHOSTLY EMBRACE", Motion::QuarterBack, SpecialKind::CommandGrab, 0.15, 1300, 8, 4, 26),
            special("REVERSE DRAGON", Motion::ReverseDragonPunch, SpecialKind::RisingStrike, 0.12, 850, 5, 7, 20),
        ],
        spells: [
            spell("RESURRECTION BUTTERFLY", SpellKind::Field, 2, 0.26, 2600, "Butterflies fill the air and drain spirit."),
            spell("SWALLOWTAIL BUTTERFLY", SpellKind::Homing, 3, 0.32, 3100, "Homing butterflies chase the opponent."),
        ],
    },
    // ── Yukari ────────────────────────────────────────────────────────────────
    CharacterProfile {
        id: CharacterId::Yukari,
        name: "YUKARI",
        title: "YOUKAI OF BOUNDARIES",
        ability: "Teleports through boundaries and controls space.",
        walk_speed: 2.3,
        back_speed: 2.0,
        dash_speed: 7.0,
        dash_frames: 15,
        jump_velocity: -10.0,
        gravity: 0.60,
        air_dashes: 2,
        weight: 1.0,
        melee_speed: 1.0,
        melee_power: 1.05,
        projectile: ProjectileStyle::Orb,
        projectile_speed: 5.8,
        primary: rgb(120, 70, 140),
        secondary: rgb(240, 230, 250),
        accent: rgb(200, 160, 240),
        specials: [
            special("BOUNDARY WARP", Motion::ReverseDragonPunch, SpecialKind::BoundaryWarp, 0.14, 900, 10, 6, 18),
            special("PHANTOM SEAL", Motion::QuarterForward, SpecialKind::ProjectileBarrage, 0.12, 950, 10, 10, 16),
            special("GAP PULL", Motion::QuarterBack, SpecialKind::CommandGrab, 0.16, 1200, 10, 4, 24),
        ],
        spells: [
            spell("BOUNDARY OF 2D AND 3D*", SpellKind::Field, 2, 0.28, 2700, "A boundary that folds the arena."),
            spell("MESH OF LIGHT AND DARK", SpellKind::Barrage, 3, 0.34, 3300, "A grid of danmaku."),
        ],
    },
    // ── Alice ─────────────────────────────────────────────────────────────────
    CharacterProfile {
        id: CharacterId::Alice,
        name: "ALICE",
        title: "SEVEN-COLORED PUPPETEER",
        ability: "Places dolls that detonate on command.",
        walk_speed: 2.3,
        back_speed: 1.9,
        dash_speed: 7.0,
        dash_frames: 14,
        jump_velocity: -10.1,
        gravity: 0.61,
        air_dashes: 2,
        weight: 1.0,
        melee_speed: 1.0,
        melee_power: 1.0,
        projectile: ProjectileStyle::Doll,
        projectile_speed: 5.2,
        primary: rgb(60, 110, 180),
        secondary: rgb(250, 245, 235),
        accent: rgb(120, 200, 220),
        specials: [
            special("DOLL ARRANGE", Motion::QuarterForward, SpecialKind::DollBomb, 0.12, 1050, 14, 4, 18),
            special("PUPPET SLASH", Motion::QuarterBack, SpecialKind::RushStrike, 0.10, 850, 7, 6, 16),
            special("MARIONETTE", Motion::DragonPunch, SpecialKind::RisingStrike, 0.12, 900, 5, 7, 20),
        ],
        spells: [
            spell("ARTFUL SACRIFICE", SpellKind::Burst, 2, 0.26, 2700, "Dolls converge and detonate."),
            spell("DOLLS OF WAR", SpellKind::Barrage, 3, 0.32, 3200, "A formation of dolls opens fire."),
        ],
    },
    // ── Patchouli ─────────────────────────────────────────────────────────────
    CharacterProfile {
        id: CharacterId::Patchouli,
        name: "PATCHOULI",
        title: "UNMOVING LIBRARIAN",
        ability: "Slow, with the largest elemental projectiles and an overhead 8B.",
        walk_speed: 1.9,
        back_speed: 1.6,
        dash_speed: 6.2,
        dash_frames: 16,
        jump_velocity: -9.4,
        gravity: 0.56,
        air_dashes: 2,
        weight: 1.1,
        melee_speed: 0.9,
        melee_power: 1.2,
        projectile: ProjectileStyle::Element,
        projectile_speed: 4.6,
        primary: rgb(150, 120, 170),
        secondary: rgb(240, 235, 250),
        accent: rgb(230, 120, 160),
        specials: [
            special("ELEMENTAL SIGN", Motion::QuarterForward, SpecialKind::ProjectileBarrage, 0.12, 1100, 12, 10, 18),
            special("PHILOSOPHER'S STONE", Motion::QuarterBack, SpecialKind::Beam, 0.18, 1300, 16, 10, 20),
            special("STATIC WAVE", Motion::DragonPunch, SpecialKind::OverheadSmash, 0.14, 1150, 12, 6, 22),
        ],
        spells: [
            spell("PHILOSOPHER'S STONE*", SpellKind::Beam, 2, 0.28, 2800, "Five elements at once."),
            spell("SILENT SELENE", SpellKind::Burst, 3, 0.32, 3300, "A slow, huge elemental burst."),
        ],
    },
    // ── Meiling ───────────────────────────────────────────────────────────────
    CharacterProfile {
        id: CharacterId::Meiling,
        name: "MEILING",
        title: "CHINESE GATEKEEPER",
        ability: "Chain-punch auto-combos and the strongest melee.",
        walk_speed: 2.4,
        back_speed: 2.0,
        dash_speed: 7.4,
        dash_frames: 14,
        jump_velocity: -10.2,
        gravity: 0.62,
        air_dashes: 2,
        weight: 1.08,
        melee_speed: 1.0,
        melee_power: 1.2,
        projectile: ProjectileStyle::Element,
        projectile_speed: 5.0,
        primary: rgb(60, 140, 90),
        secondary: rgb(250, 240, 220),
        accent: rgb(220, 90, 70),
        specials: [
            special("COMBO STRIKE", Motion::QuarterForward, SpecialKind::MultiSlash, 0.10, 900, 6, 8, 16),
            special("TORNADO KICK", Motion::QuarterBack, SpecialKind::RisingStrike, 0.12, 1000, 5, 8, 18),
            special("CHI BLAST", Motion::DragonPunch, SpecialKind::ProjectileBarrage, 0.12, 950, 12, 8, 16),
        ],
        spells: [
            spell("COLORFUL RAINBOW", SpellKind::Rush, 2, 0.25, 2700, "A long chain of strikes."),
            spell("LIGHT AND DARKNESS", SpellKind::Burst, 3, 0.30, 3200, "A point-blank burst of chi."),
        ],
    },
    // ── Suika ─────────────────────────────────────────────────────────────────
    CharacterProfile {
        id: CharacterId::Suika,
        name: "SUIKA",
        title: "ONI OF THE MOUNTAIN",
        ability: "An extremely long dash and a size-changing stomp.",
        walk_speed: 2.2,
        back_speed: 1.9,
        dash_speed: 7.0,
        dash_frames: 26,
        jump_velocity: -9.9,
        gravity: 0.60,
        air_dashes: 2,
        weight: 1.2,
        melee_speed: 0.95,
        melee_power: 1.25,
        projectile: ProjectileStyle::Orb,
        projectile_speed: 5.4,
        primary: rgb(150, 90, 60),
        secondary: rgb(240, 225, 200),
        accent: rgb(200, 110, 60),
        specials: [
            special("ONSLAUGHT", Motion::QuarterForward, SpecialKind::RushStrike, 0.10, 1000, 7, 6, 16),
            special("GIANT STOMP", Motion::QuarterBack, SpecialKind::GiantStomp, 0.16, 1300, 18, 6, 24),
            special("SAKE SPRAY", Motion::DragonPunch, SpecialKind::ProjectileBarrage, 0.12, 900, 10, 12, 16),
        ],
        spells: [
            spell("MOON SIGN —GREAT MOON—", SpellKind::Giant, 2, 0.28, 3000, "A moon-sized orb rolls forward."),
            spell("GATHERING AND DISPERSING", SpellKind::Burst, 3, 0.32, 3300, "Mist gathers, then erupts."),
        ],
    },
];

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_roster_entry_has_a_profile_in_order() {
        for (index, id) in ROSTER.iter().enumerate() {
            assert_eq!(id.index(), index);
            assert_eq!(id.profile().id, *id);
            assert_eq!(CharacterId::from_index(index), *id);
        }
    }

    #[test]
    fn roster_wraps_instead_of_panicking() {
        assert_eq!(CharacterId::from_index(11), CharacterId::Reimu);
        assert_eq!(CharacterId::from_index(usize::MAX), ROSTER[usize::MAX % 11]);
    }

    #[test]
    fn names_are_short_enough_for_the_hud() {
        for id in ROSTER {
            assert!(!id.name().is_empty());
            assert!(id.name().len() <= 12, "{} is too long for the HUD", id.name());
            assert!(!id.title().is_empty());
            assert!(!id.profile().ability.is_empty());
        }
    }

    #[test]
    fn movement_stats_are_playable() {
        for id in ROSTER {
            let profile = id.profile();
            assert!(profile.walk_speed >= 1.5 && profile.walk_speed <= 3.5);
            assert!(profile.dash_speed > profile.walk_speed);
            assert!(profile.dash_frames >= 8 && profile.dash_frames <= 30);
            assert!(profile.jump_velocity < -8.0);
            assert!(profile.gravity > 0.4 && profile.gravity < 0.8);
            assert!(profile.air_dashes >= 2);
            assert!(profile.projectile_speed > 3.0);
        }
    }

    #[test]
    fn each_character_has_three_distinct_specials_and_two_spells() {
        for id in ROSTER {
            let profile = id.profile();
            for (index, special) in profile.specials.iter().enumerate() {
                assert!(!special.name.is_empty());
                assert!(special.damage > 0);
                assert!(special.startup > 0);
                assert!(special.active > 0);
                assert!(special.spirit_cost > 0.0 && special.spirit_cost < 0.5);
                for other in index + 1..profile.specials.len() {
                    assert_ne!(
                        special.motion,
                        profile.specials[other].motion,
                        "{} has two specials on {}",
                        id.name(),
                        special.motion.notation()
                    );
                }
            }
            for spell in profile.spells.iter() {
                assert!(!spell.name.is_empty());
                assert!(spell.sign_cost >= 2);
                assert!(spell.damage > 1500);
                assert!(!spell.description.is_empty());
            }
        }
    }

    #[test]
    fn motion_sequences_match_numpad_notation() {
        assert_eq!(Motion::QuarterForward.sequence(), &[2, 3, 6]);
        assert_eq!(Motion::DragonPunch.sequence(), &[6, 2, 3]);
        assert_eq!(Motion::HalfCircleForward.sequence(), &[4, 1, 2, 3, 6]);
        assert_eq!(Motion::QuarterForward.notation(), "236");
        assert_eq!(Motion::ReverseDragonPunch.notation(), "421");
    }

    #[test]
    fn strength_scales_damage_upwards() {
        let def = PROFILES[0].specials[0];
        assert!(def.damage_for(ButtonStrength::B) > def.damage_for(ButtonStrength::A));
        assert!(def.damage_for(ButtonStrength::C) > def.damage_for(ButtonStrength::B));
        assert_eq!(def.total_frames(), def.startup + def.active + def.recovery);
    }

    #[test]
    fn remilia_has_the_most_air_dashes_and_suika_the_longest_dash() {
        let remilia = CharacterId::Remilia.profile();
        let suika = CharacterId::Suika.profile();
        for id in ROSTER {
            assert!(remilia.air_dashes >= id.profile().air_dashes);
            assert!(suika.dash_frames >= id.profile().dash_frames);
        }
    }
}

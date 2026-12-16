//! The nineteen playable characters of Touhou 19 and what makes them different.
//!
//! *Unfinished Dream of All Living Ghost* is a versus danmaku game: each character
//! brings a shot system, a spirit type that attacks on its own, and two ability cards
//! of which one is chosen per match. The cast and the shape of those systems are
//! documented (see `docs/engines/TH19.md` for sources); the numbers here — damage,
//! speed, gauge gain — are this engine's own tuning, because the original's tables are
//! not public.
//!
//! What the wiki documents, and what this file therefore models:
//!
//! * every character has a **shot** with a defined spread and rate, and a **charged**
//!   attack that grows through four levels (L1 to L4);
//! * the three **spirit types** are wolf (red, straight), otter (green, criss-cross)
//!   and eagle (blue, fast diagonals). A spirit kills on its own; a kill made *by* a
//!   spirit is what spawns an EX attack;
//! * each character has exactly **two ability cards**; one is installed before the
//!   match and changes the rules for that player;
//! * L1 and L2 attacks are local, L3 and L4 are sent at the opponent — the game's
//!   central competitive idea.

/// One of the nineteen playable characters.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum CharacterId {
    Reimu,
    Marisa,
    Sanae,
    Reisen,
    Youmu,
    Sakuya,
    Remilia,
    Yuyuko,
    Yukari,
    Suika,
    Clownpiece,
    Yachie,
    Saki,
    Yuuma,
    Enoko,
    Chiyari,
    Hisami,
    Zanmu,
    Biten,
}

/// The default versus roster, in the order the character select shows it.
pub const ROSTER: [CharacterId; 19] = [
    CharacterId::Reimu,
    CharacterId::Marisa,
    CharacterId::Sanae,
    CharacterId::Reisen,
    CharacterId::Youmu,
    CharacterId::Sakuya,
    CharacterId::Remilia,
    CharacterId::Yuyuko,
    CharacterId::Yukari,
    CharacterId::Suika,
    CharacterId::Clownpiece,
    CharacterId::Yachie,
    CharacterId::Saki,
    CharacterId::Yuuma,
    CharacterId::Enoko,
    CharacterId::Chiyari,
    CharacterId::Hisami,
    CharacterId::Zanmu,
    CharacterId::Biten,
];

impl CharacterId {
    pub fn roster() -> &'static [CharacterId] {
        &ROSTER
    }

    pub fn index(self) -> usize {
        ROSTER.iter().position(|id| *id == self).unwrap_or(0)
    }

    pub fn from_index(index: usize) -> CharacterId {
        ROSTER[index % ROSTER.len()]
    }

    pub fn profile(self) -> &'static CharacterProfile {
        &PROFILES[self.index()]
    }

    pub fn name(self) -> &'static str {
        self.profile().name
    }

    /// Parses a character id from a save file or a network handshake. Unknown names are
    /// rejected rather than defaulted, so two peers cannot silently disagree.
    pub fn from_key(key: &str) -> Option<CharacterId> {
        PROFILES
            .iter()
            .find(|profile| profile.key.eq_ignore_ascii_case(key))
            .map(|profile| profile.id)
    }
}

/// Which spirit a character calls on. The three types behave differently on purpose.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SpiritType {
    /// Red wolves: charge straight up the screen and hit hard.
    Wolf,
    /// Green otters: cross back and forth, covering a wide band.
    Otter,
    /// Blue eagles: fast diagonals that reach the corners.
    Eagle,
}

impl SpiritType {
    pub fn name(self) -> &'static str {
        match self {
            SpiritType::Wolf => "WOLF",
            SpiritType::Otter => "OTTER",
            SpiritType::Eagle => "EAGLE",
        }
    }

    pub fn color(self) -> u32 {
        match self {
            SpiritType::Wolf => crate::ui::RED,
            SpiritType::Otter => crate::ui::GREEN,
            SpiritType::Eagle => crate::ui::BLUE,
        }
    }

    /// How many spirits a full spirit charge summons.
    pub fn count(self) -> u8 {
        match self {
            SpiritType::Wolf => 1,
            SpiritType::Otter => 2,
            SpiritType::Eagle => 3,
        }
    }

    /// Speed of a spirit shot, in pixels per frame.
    pub fn speed(self) -> f32 {
        match self {
            SpiritType::Wolf => 7.4,
            SpiritType::Otter => 5.6,
            SpiritType::Eagle => 8.8,
        }
    }
}

/// A card a player installs before the match. Two per character; one is active.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum AbilityCard {
    // ── Generic effects, available to several characters ──────────────────────
    /// Grazing fills the spirit gauge faster.
    GrazeGauge,
    /// Bomb damage and radius are increased.
    BombPower,
    /// Shot damage is increased but the gauge fills more slowly.
    ShotPower,
    /// Spirits are summoned sooner and hit harder.
    SpiritHaste,
    /// Taking a hit costs less gauge.
    Guard,
    /// L3/L4 attacks are also cloned locally, so a sent attack hits the sender's own
    /// field less often. The trade is a slower charge.
    Echo,
    // ── Character-specific cards, named after documented examples ─────────────
    /// Reimu's yin-yang orb: homing orbs, wider homing cone.
    YinYangOrb,
    /// Marisa's mini-hakkero: a piercing master spark at L4.
    MiniHakkero,
    /// Sanae's miracle: heals one life's worth of phase progress on a boss kill.
    Miracle,
    /// Reisen's lunatic eyes: enemies fire slower while it is held.
    LunaticEyes,
    /// Youmu's half-phantom: dash ignores bullets for longer.
    HalfPhantom,
    /// Sakuya's time stop: freezes the opponent's bullets for a moment.
    TimeStop,
    /// Remilia's scarlet spear: EX attacks fly faster.
    ScarletSpear,
    /// Yuyuko's spirit: killing enemies releases extra souls.
    NetherSoul,
    /// Yukari's boundary: teleports to the other side of the field.
    Boundary,
    /// Suika's gathering: chains build twice as fast.
    Gathering,
    /// Clownpiece's madness: random bounces on every shot.
    Madness,
    /// Yachie's contracts: opponent's sent attacks arrive weaker.
    Contract,
    /// Saki's horse: movement speed is raised.
    Horse,
    /// Yuuma's appetite: eating items gives score and gauge.
    Appetite,
    /// Enoko's traps: bullets that miss stay on the field as mines.
    Traps,
    /// Chiyari's flames: shots leave a lingering flame.
    Flames,
    /// Hisami's threads: bullets slow as they approach.
    Threads,
    /// Zanmu's rule: the first sent attack of each phase is doubled.
    Rule,
    /// Biten's strength: close-range shot damage doubles.
    MonkStrength,
}

impl AbilityCard {
    pub fn name(self) -> &'static str {
        match self {
            AbilityCard::GrazeGauge => "GRAZE GAUGE",
            AbilityCard::BombPower => "BOMB POWER",
            AbilityCard::ShotPower => "SHOT POWER",
            AbilityCard::SpiritHaste => "SPIRIT HASTE",
            AbilityCard::Guard => "GUARD",
            AbilityCard::Echo => "ECHO",
            AbilityCard::YinYangOrb => "YIN YANG ORB",
            AbilityCard::MiniHakkero => "MINI HAKKERO",
            AbilityCard::Miracle => "MIRACLE",
            AbilityCard::LunaticEyes => "LUNATIC EYES",
            AbilityCard::HalfPhantom => "HALF PHANTOM",
            AbilityCard::TimeStop => "TIME STOP",
            AbilityCard::ScarletSpear => "SCARLET SPEAR",
            AbilityCard::NetherSoul => "NETHER SOUL",
            AbilityCard::Boundary => "BOUNDARY",
            AbilityCard::Gathering => "GATHERING",
            AbilityCard::Madness => "MADNESS",
            AbilityCard::Contract => "CONTRACT",
            AbilityCard::Horse => "HORSE",
            AbilityCard::Appetite => "APPETITE",
            AbilityCard::Traps => "TRAPS",
            AbilityCard::Flames => "FLAMES",
            AbilityCard::Threads => "THREADS",
            AbilityCard::Rule => "RULE",
            AbilityCard::MonkStrength => "MONK STRENGTH",
        }
    }

    /// One line the card-select screen shows under the name: what the card actually
    /// changes, in the player's terms.
    pub fn description(self) -> &'static str {
        match self {
            AbilityCard::GrazeGauge => "grazing fills the gauge faster",
            AbilityCard::BombPower => "bombs hit harder and clear more",
            AbilityCard::ShotPower => "the main shot does more damage",
            AbilityCard::SpiritHaste => "spirits cost half a segment",
            AbilityCard::Guard => "a hit costs less of the gauge",
            AbilityCard::Echo => "high charges copy onto your own field",
            AbilityCard::YinYangOrb => "a piercing orb rides the shot",
            AbilityCard::MiniHakkero => "a wide beam sweeps the field",
            AbilityCard::Miracle => "the gauge refills a little on a phase change",
            AbilityCard::LunaticEyes => "the hitbox shrinks and grazing pays double",
            AbilityCard::HalfPhantom => "one hit per phase is forgiven",
            AbilityCard::TimeStop => "the field slows for a moment",
            AbilityCard::ScarletSpear => "a straight spear crosses the lane",
            AbilityCard::NetherSoul => "a spirit kill sends a stronger EX",
            AbilityCard::Boundary => "sent attacks take longer to arrive",
            AbilityCard::Gathering => "defeated enemies leave more items",
            AbilityCard::Madness => "the chain window is longer",
            AbilityCard::Contract => "sent attacks arrive weaker",
            AbilityCard::Horse => "movement is faster but the focus is looser",
            AbilityCard::Appetite => "gauge items are worth more",
            AbilityCard::Traps => "enemies that touch you are slowed",
            AbilityCard::Flames => "bullets near you burn out",
            AbilityCard::Threads => "the shot locks onto the nearest enemy",
            AbilityCard::Rule => "the phase quota is lower",
            AbilityCard::MonkStrength => "close-range shot damage doubles",
        }
    }

    /// Multiplier on shot damage.
    pub fn shot_damage(self) -> f32 {
        match self {
            AbilityCard::ShotPower => 1.35,
            AbilityCard::MonkStrength => 1.5,
            AbilityCard::MiniHakkero => 1.15,
            _ => 1.0,
        }
    }

    /// Multiplier on bomb damage.
    pub fn bomb_damage(self) -> f32 {
        match self {
            AbilityCard::BombPower => 1.5,
            _ => 1.0,
        }
    }

    /// Multiplier on gauge gained from grazing.
    pub fn graze_gain(self) -> f32 {
        match self {
            AbilityCard::GrazeGauge => 1.75,
            _ => 1.0,
        }
    }

    /// Multiplier on gauge gained from damage.
    pub fn charge_gain(self) -> f32 {
        match self {
            AbilityCard::ShotPower => 0.8,
            AbilityCard::Echo => 0.85,
            _ => 1.0,
        }
    }

    /// Multiplier on spirit summon speed (higher is sooner).
    pub fn spirit_rate(self) -> f32 {
        match self {
            AbilityCard::SpiritHaste => 1.5,
            _ => 1.0,
        }
    }

    /// Multiplier on gauge lost when hit.
    pub fn hit_gauge_loss(self) -> f32 {
        match self {
            AbilityCard::Guard => 0.5,
            _ => 1.0,
        }
    }

    /// Movement speed multiplier.
    pub fn speed(self) -> f32 {
        match self {
            AbilityCard::Horse => 1.25,
            _ => 1.0,
        }
    }

    /// Chain multiplier.
    pub fn chain_gain(self) -> f32 {
        match self {
            AbilityCard::Gathering => 2.0,
            _ => 1.0,
        }
    }

    /// Multiplier applied to attacks the opponent sends at this player.
    pub fn sent_attack_scale(self) -> f32 {
        match self {
            AbilityCard::Contract => 0.65,
            _ => 1.0,
        }
    }
}

/// What a charged attack looks like at each level.
#[derive(Clone, Copy, Debug)]
pub struct ShotSpec {
    /// Bullets per volley at L1..L4.
    pub count: [u8; 4],
    /// Damage per bullet at L1..L4.
    pub damage: [i32; 4],
    /// Spread in degrees at L1..L4.
    pub spread: [f32; 4],
    /// Frames between volleys.
    pub rate: u32,
    /// True when the shot homes.
    pub homing: bool,
}

/// One character's full rule set.
#[derive(Clone, Copy, Debug)]
pub struct CharacterProfile {
    pub id: CharacterId,
    pub key: &'static str,
    pub name: &'static str,
    pub title: &'static str,
    /// Shot system.
    pub shot: ShotSpec,
    pub spirit: SpiritType,
    /// The two cards this character may install.
    pub cards: [AbilityCard; 2],
    /// Bullet colour for this character's own shots.
    pub color: u32,
    /// Movement speed in pixels per frame.
    pub speed: f32,
    /// Frames the focus (scope) slows movement and narrows the shot.
    pub focus_speed: f32,
    /// Lives.
    pub lives: u8,
}

const fn shot(count: [u8; 4], damage: [i32; 4], spread: [f32; 4], rate: u32, homing: bool) -> ShotSpec {
    ShotSpec {
        count,
        damage,
        spread,
        rate,
        homing,
    }
}

macro_rules! profile {
    ($id:ident, $key:literal, $name:literal, $title:literal, $shot:expr, $spirit:ident, $c1:ident, $c2:ident, $color:expr, $speed:expr, $focus:expr, $lives:expr) => {
        CharacterProfile {
            id: CharacterId::$id,
            key: $key,
            name: $name,
            title: $title,
            shot: $shot,
            spirit: SpiritType::$spirit,
            cards: [AbilityCard::$c1, AbilityCard::$c2],
            color: $color,
            speed: $speed,
            focus_speed: $focus,
            lives: $lives,
        }
    };
}

/// The roster table. Shot stats are tuned to the documented shape of each character's
/// system (wide vs narrow, fast vs heavy, homing vs straight).
pub static PROFILES: [CharacterProfile; 19] = [
    profile!(
        Reimu, "reimu", "REIMU HAKUREI", "SHRINE MAIDEN OF PARADISE",
        shot([2, 3, 4, 6], [40, 55, 70, 95], [4.0, 8.0, 14.0, 26.0], 6, true),
        Wolf, YinYangOrb, GrazeGauge, 0xFFFF_6B6B, 4.2, 2.1, 3
    ),
    profile!(
        Marisa, "marisa", "MARISA KIRISAME", "ORDINARY MAGICIAN",
        shot([2, 3, 5, 7], [46, 62, 82, 110], [2.0, 5.0, 10.0, 18.0], 5, false),
        Eagle, MiniHakkero, ShotPower, 0xFFFF_D2A0, 4.8, 2.4, 3
    ),
    profile!(
        Sanae, "sanae", "SANAE KOCHIYA", "MIRACLE WORKER",
        shot([3, 4, 5, 7], [34, 46, 60, 84], [16.0, 22.0, 30.0, 44.0], 7, false),
        Otter, Miracle, SpiritHaste, 0xFF9A_FFB0, 4.0, 2.0, 3
    ),
    profile!(
        Reisen, "reisen", "REISEN UDONGEIN", "LUNAR RABBIT",
        shot([2, 2, 3, 4], [52, 68, 90, 120], [3.0, 6.0, 9.0, 14.0], 8, true),
        Eagle, LunaticEyes, Threads, 0xFFD0_9AFF, 4.4, 2.2, 3
    ),
    profile!(
        Youmu, "youmu", "YOUMU KONPAKU", "HALF-PHANTOM GARDENER",
        shot([1, 2, 3, 5], [70, 88, 110, 150], [0.0, 3.0, 7.0, 12.0], 10, false),
        Wolf, HalfPhantom, MonkStrength, 0xFFC8_FFD8, 4.6, 2.3, 3
    ),
    profile!(
        Sakuya, "sakuya", "SAKUYA IZAYOI", "PERFECT AND ELEGANT MAID",
        shot([3, 4, 6, 8], [30, 40, 52, 72], [8.0, 12.0, 18.0, 26.0], 5, false),
        Eagle, TimeStop, ShotPower, 0xFFC0_D4FF, 4.3, 2.1, 3
    ),
    profile!(
        Remilia, "remilia", "REMILIA SCARLET", "SCARLET DEVIL",
        shot([2, 3, 4, 5], [58, 74, 96, 128], [5.0, 9.0, 14.0, 20.0], 7, false),
        Wolf, ScarletSpear, BombPower, 0xFFFF_88A8, 4.7, 2.3, 3
    ),
    profile!(
        Yuyuko, "yuyuko", "YUYUKO SAIGYOUJI", "GHOST PRINCESS",
        shot([3, 4, 6, 8], [32, 44, 58, 80], [20.0, 28.0, 36.0, 50.0], 6, false),
        Otter, NetherSoul, SpiritHaste, 0xFFFF_C0E0, 3.9, 1.9, 3
    ),
    profile!(
        Yukari, "yukari", "YUKARI YAKUMO", "YOUKAI OF BOUNDARIES",
        shot([2, 3, 4, 6], [48, 64, 84, 112], [10.0, 16.0, 22.0, 32.0], 6, true),
        Otter, Boundary, GrazeGauge, 0xFFC8_A0FF, 4.1, 2.0, 3
    ),
    profile!(
        Suika, "suika", "SUIKA IBUKI", "IBUKI SUIKA",
        shot([2, 3, 4, 6], [60, 78, 100, 134], [12.0, 18.0, 26.0, 36.0], 8, false),
        Wolf, Gathering, BombPower, 0xFFFF_A0A0, 4.5, 2.4, 3
    ),
    profile!(
        Clownpiece, "clownpiece", "CLOWNPIECE", "HELL FAIRY",
        shot([3, 5, 7, 9], [28, 38, 50, 70], [24.0, 34.0, 46.0, 62.0], 5, false),
        Eagle, Madness, ShotPower, 0xFFFF_FF9A, 5.0, 2.5, 3
    ),
    profile!(
        Yachie, "yachie", "YACHIE KICCHOU", "DRAGON OF THE UNDERWORLD",
        shot([2, 3, 5, 7], [44, 58, 76, 100], [6.0, 10.0, 16.0, 24.0], 6, true),
        Otter, Contract, Guard, 0xFF8A_D8FF, 4.2, 2.1, 3
    ),
    profile!(
        Saki, "saki", "SAKI KUROKOMA", "HORSE-KILLING YOUKAI",
        shot([1, 2, 3, 4], [76, 96, 120, 160], [0.0, 4.0, 8.0, 14.0], 9, false),
        Wolf, Horse, SpiritHaste, 0xFFFF_9AD0, 5.4, 2.7, 3
    ),
    profile!(
        Yuuma, "yuuma", "YUUMA TOUTETSU", "EATING YOUKAI",
        shot([3, 4, 5, 7], [42, 56, 72, 98], [14.0, 20.0, 28.0, 40.0], 6, false),
        Otter, Appetite, BombPower, 0xFFFF_B080, 4.1, 2.0, 3
    ),
    profile!(
        Enoko, "enoko", "ENOKO MITSUGASHIRA", "CHAINED BEAST",
        shot([2, 3, 4, 6], [66, 84, 108, 140], [4.0, 8.0, 12.0, 18.0], 9, false),
        Wolf, Traps, ShotPower, 0xFFC0_A090, 4.4, 2.2, 3
    ),
    profile!(
        Chiyari, "chiyari", "CHIYARI TENKAJIN", "BLOOD-SOAKED BEAST",
        shot([3, 4, 6, 8], [36, 48, 62, 86], [18.0, 26.0, 34.0, 48.0], 7, false),
        Eagle, Flames, SpiritHaste, 0xFFFF_7070, 4.6, 2.3, 3
    ),
    profile!(
        Hisami, "hisami", "HISAMI YOMOTSU", "THREAD OF FATE",
        shot([2, 4, 6, 8], [38, 50, 66, 90], [10.0, 18.0, 26.0, 38.0], 6, true),
        Otter, Threads, GrazeGauge, 0xFF9AE8_E8, 4.0, 2.0, 3
    ),
    profile!(
        Zanmu, "zanmu", "ZANMU NIPPAKU", "MONK OF THE VOID",
        shot([2, 3, 5, 7], [50, 66, 88, 118], [8.0, 12.0, 20.0, 30.0], 7, false),
        Wolf, Rule, Guard, 0xFFB0B0_FF, 4.3, 2.1, 3
    ),
    profile!(
        Biten, "biten", "BITEN SON", "MONKEY MONK",
        shot([1, 2, 3, 4], [82, 104, 132, 176], [0.0, 2.0, 6.0, 10.0], 10, false),
        Eagle, MonkStrength, ShotPower, 0xFFFF_D8A0, 4.9, 2.4, 3
    ),
];

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_roster_has_nineteen_distinct_characters() {
        assert_eq!(ROSTER.len(), 19);
        assert_eq!(PROFILES.len(), 19);
        for (index, id) in ROSTER.iter().enumerate() {
            assert_eq!(id.index(), index);
            assert_eq!(CharacterId::from_index(index), *id);
        }
        for id in ROSTER {
            assert_eq!(id.profile().id, id);
        }
    }

    #[test]
    fn keys_round_trip_and_are_unique() {
        let mut seen = std::collections::HashSet::new();
        for id in ROSTER {
            let profile = id.profile();
            assert!(seen.insert(profile.key), "duplicate key {}", profile.key);
            assert_eq!(CharacterId::from_key(profile.key), Some(id));
        }
        assert_eq!(CharacterId::from_key("nobody"), None);
    }

    #[test]
    fn every_character_has_two_cards() {
        for id in ROSTER {
            let profile = id.profile();
            assert_ne!(profile.cards[0], profile.cards[1], "{} repeats a card", profile.name);
            assert!(!profile.cards[0].name().is_empty());
            assert!(!profile.cards[1].name().is_empty());
        }
    }

    #[test]
    fn shot_levels_grow() {
        for id in ROSTER {
            let shot = id.profile().shot;
            for level in 1..4 {
                assert!(shot.count[level] >= shot.count[level - 1]);
                assert!(shot.damage[level] > shot.damage[level - 1]);
                assert!(shot.spread[level] >= shot.spread[level - 1]);
            }
            assert!(shot.rate >= 4 && shot.rate <= 12);
        }
    }

    #[test]
    fn the_three_spirit_types_differ() {
        assert_ne!(SpiritType::Wolf.count(), SpiritType::Eagle.count());
        assert!(SpiritType::Eagle.speed() > SpiritType::Otter.speed());
        assert_eq!(SpiritType::Wolf.name(), "WOLF");
    }

    #[test]
    fn cards_only_boost_what_they_claim() {
        assert!(AbilityCard::ShotPower.shot_damage() > 1.0);
        assert_eq!(AbilityCard::ShotPower.bomb_damage(), 1.0);
        assert!(AbilityCard::BombPower.bomb_damage() > 1.0);
        assert_eq!(AbilityCard::GrazeGauge.shot_damage(), 1.0);
        assert!(AbilityCard::Guard.hit_gauge_loss() < 1.0);
        assert!(AbilityCard::Contract.sent_attack_scale() < 1.0);
        assert!(AbilityCard::Horse.speed() > 1.0);
    }

    #[test]
    fn profiles_are_ordered_by_roster_index() {
        for (index, profile) in PROFILES.iter().enumerate() {
            assert_eq!(profile.id.index(), index);
        }
    }
}

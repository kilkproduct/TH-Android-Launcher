//! TH07.5's runtime lifecycle: start, pause, resume, stop — owned by this title alone.
//!
//! Three properties this file exists to make checkable:
//!
//! * **One runtime per launch.** [`Lifecycle::start`] refuses a second start while one is
//!   live, so a double tap on Play, a re-entered Activity or a stale resume cannot end up
//!   with two fit-and-finish fighting-game runtimes stepping the same save directory.
//! * **Pause is not exit.** Pausing freezes the frame counter and nothing else; only
//!   [`Lifecycle::stop`] releases the a match in progress, its AI opponent and the fight state.
//! * **Stop releases everything, once.** Stopping is idempotent, records what it released,
//!   and refuses further frames, so a runtime that has been stopped cannot keep running in
//!   the background of a launcher that has already gone back to its menu.
//!
//! The platform layer (`tha_platform::host`) does the SDL-side teardown — audio device,
//! controllers, texture, renderer, window, `SDL_Quit` — and calls the engine's own
//! `Game::shutdown`. This type is the accounting around that: what was started, what is
//! still live, and what the launcher can assert afterwards.

/// Where a runtime is in its life.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Phase {
    /// Nothing has been started.
    Idle,
    /// Running, and the host may step frames.
    Running,
    /// Running but suspended: the Android activity went to the background.
    Paused,
    /// Stopped, and everything it owned has been released.
    Stopped,
}

impl Phase {
    pub fn label(self) -> &'static str {
        match self {
            Phase::Idle => "idle",
            Phase::Running => "running",
            Phase::Paused => "paused",
            Phase::Stopped => "stopped",
        }
    }
}

/// Why a lifecycle request was refused.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Refusal {
    /// A runtime is already live; this one would be a second instance.
    AlreadyRunning,
    /// There is nothing to stop or pause.
    NotRunning,
}

/// This title's runtime, as far as the launcher can observe it.
#[derive(Debug)]
pub struct Lifecycle {
    phase: Phase,
    /// Frames the host has actually stepped.
    frames: u64,
    /// Optional resources this launch loaded: imported art, soundtrack, shot tables.
    resources: Vec<&'static str>,
    /// How many times this process started a runtime, for the log and the tests.
    starts: u32,
}

impl Default for Lifecycle {
    fn default() -> Self {
        Self::new()
    }
}

impl Lifecycle {
    pub fn new() -> Self {
        Self { phase: Phase::Idle, frames: 0, resources: Vec::new(), starts: 0 }
    }

    /// Start the runtime, with whatever optional resources this launch managed to load.
    pub fn start(&mut self, resources: Vec<&'static str>) -> Result<(), Refusal> {
        match self.phase {
            Phase::Running | Phase::Paused => return Err(Refusal::AlreadyRunning),
            Phase::Idle | Phase::Stopped => {}
        }
        self.phase = Phase::Running;
        self.frames = 0;
        self.resources = resources;
        self.starts += 1;
        Ok(())
    }

    /// Step one frame. Returns false when the runtime is not running, which is what makes a
    /// stray frame after a stop harmless rather than a resource leak.
    pub fn frame(&mut self) -> bool {
        if self.phase != Phase::Running {
            return false;
        }
        self.frames += 1;
        true
    }

    /// The Activity went to the background. Frames stop; resources stay.
    pub fn pause(&mut self) -> Result<(), Refusal> {
        match self.phase {
            Phase::Running => {
                self.phase = Phase::Paused;
                Ok(())
            }
            _ => Err(Refusal::NotRunning),
        }
    }

    /// Back in the foreground. The frame counter resumes where it stopped.
    pub fn resume(&mut self) -> Result<(), Refusal> {
        match self.phase {
            Phase::Paused => {
                self.phase = Phase::Running;
                Ok(())
            }
            _ => Err(Refusal::NotRunning),
        }
    }

    /// Stop the runtime and release what it held. Idempotent, and returns the resources it
    /// released on the call that actually stopped it.
    pub fn stop(&mut self) -> Vec<&'static str> {
        if self.phase == Phase::Idle || self.phase == Phase::Stopped {
            self.phase = Phase::Stopped;
            return Vec::new();
        }
        self.phase = Phase::Stopped;
        std::mem::take(&mut self.resources)
    }

    pub fn phase(&self) -> Phase {
        self.phase
    }

    pub fn frames(&self) -> u64 {
        self.frames
    }

    pub fn starts(&self) -> u32 {
        self.starts
    }

    /// True when nothing of this runtime is still held.
    pub fn released(&self) -> bool {
        self.phase == Phase::Stopped && self.resources.is_empty()
    }

    /// One line for the log when the runtime leaves.
    pub fn describe(&self) -> String {
        format!(
            "tha075: runtime {} after {} frames, {} start(s), {} resource(s) still held",
            self.phase.label(),
            self.frames,
            self.starts,
            self.resources.len()
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_second_start_is_refused_while_one_is_live() {
        let mut life = Lifecycle::new();
        life.start(vec!["art"]).expect("the first start is allowed");
        assert_eq!(life.start(vec!["art"]), Err(Refusal::AlreadyRunning));
        assert_eq!(life.starts(), 1, "the refused start must not count");
        // A paused runtime is still a live runtime.
        life.pause().expect("running can be paused");
        assert_eq!(life.start(vec![]), Err(Refusal::AlreadyRunning));
    }

    #[test]
    fn pause_freezes_frames_and_resume_continues_them() {
        let mut life = Lifecycle::new();
        life.start(vec![]).unwrap();
        assert!(life.frame());
        assert!(life.frame());
        life.pause().unwrap();
        assert!(!life.frame(), "a paused runtime must not step");
        assert_eq!(life.frames(), 2, "a paused frame must not count");
        life.resume().unwrap();
        assert!(life.frame());
        assert_eq!(life.frames(), 3);
    }

    #[test]
    fn pause_is_not_exit_and_releases_nothing() {
        let mut life = Lifecycle::new();
        life.start(vec!["art", "music"]).unwrap();
        life.pause().unwrap();
        assert!(!life.released(), "a paused runtime still holds its resources");
        life.resume().unwrap();
        assert_eq!(life.phase(), Phase::Running);
    }

    #[test]
    fn stop_releases_once_and_refuses_further_frames() {
        let mut life = Lifecycle::new();
        life.start(vec!["art", "music", "shots"]).unwrap();
        assert!(life.frame());
        let released = life.stop();
        assert_eq!(released, vec!["art", "music", "shots"]);
        assert!(life.released());
        assert!(!life.frame(), "a stopped runtime must not step");
        assert!(life.stop().is_empty(), "stopping twice releases nothing again");
        assert!(life.stop().is_empty());
    }

    #[test]
    fn repeated_launches_do_not_accumulate_anything() {
        // Ten launches and exits in one process, which is what a player bouncing between
        // the launcher and the game does.
        let mut life = Lifecycle::new();
        for round in 1..=10 {
            life.start(vec!["art"]).expect("each launch may start once");
            assert!(life.frame());
            assert!(life.pause().is_ok());
            assert!(life.resume().is_ok());
            assert_eq!(life.stop(), vec!["art"]);
            assert!(life.released(), "round {round} left something behind");
            assert_eq!(life.starts(), round);
        }
        // Frames are counted per launch, so the last launch's count is what remains.
        assert_eq!(life.frames(), 1);
    }

    #[test]
    fn a_runtime_that_never_started_can_still_be_stopped() {
        let mut life = Lifecycle::new();
        assert!(life.stop().is_empty());
        assert!(life.released());
        assert_eq!(life.phase(), Phase::Stopped);
    }

    #[test]
    fn this_crate_serves_exactly_one_title() {
        // The launcher starts one engine per launch; a crate that answered to two game ids
        // would be the shared runtime this project does not have.
        assert_eq!(crate::ENGINE_ID, "tha075");
        assert_eq!(crate::GAME_ID, "th075");
        assert_ne!(crate::GAME_ID, "th19");
        assert_ne!(crate::GAME_ID, "th20");
    }
}

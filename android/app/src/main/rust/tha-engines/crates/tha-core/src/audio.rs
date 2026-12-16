//! A small PCM synthesiser: voices, chips and a looping step sequencer.
//!
//! Why synthesise rather than ship audio: the APK may not bundle Touhou music, and
//! the engines are independent implementations with their own sound design. Every
//! sound in all three engines is generated here from code, so the licence inventory
//! grows by nothing and no audio files are read at run time.
//!
//! Rendering is pull-based: the host asks for exactly the samples it needs
//! ([`Mixer::render_interleaved`]) at 44.1 kHz stereo, and pushes them to SDL's audio
//! queue. There is no audio thread in Rust and no locking — the mixer lives on the
//! game thread, which also keeps the simulation and the sound effects that describe it
//! in the same order.

/// Output sample rate. SDL resamples if a device insists on another rate.
pub const SAMPLE_RATE: u32 = 44_100;

/// Waveform of a voice.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Wave {
    Square,
    Triangle,
    Saw,
    Sine,
    /// Pitched noise (sample-and-hold at the voice's frequency).
    Noise,
}

impl Wave {
    #[inline]
    fn sample(self, phase: f32, noise_state: &mut u32) -> f32 {
        match self {
            Wave::Square => {
                if phase < 0.5 {
                    1.0
                } else {
                    -1.0
                }
            }
            Wave::Triangle => {
                if phase < 0.5 {
                    phase * 4.0 - 1.0
                } else {
                    3.0 - phase * 4.0
                }
            }
            Wave::Saw => phase * 2.0 - 1.0,
            Wave::Sine => {
                // sin via Taylor-free series would be longer; the standard library's
                // sinf is fine here because audio is not part of simulation state.
                (phase * core::f32::consts::TAU).sin()
            }
            Wave::Noise => {
                // One new random value per cycle of the voice's frequency, which makes
                // noise pitched rather than purely white.
                *noise_state = noise_state.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
                ((*noise_state >> 9) as f32 / 4_194_304.0) - 1.0
            }
        }
    }
}

/// One sound to play.
#[derive(Clone, Copy, Debug)]
pub struct ToneSpec {
    pub wave: Wave,
    /// Starting frequency in Hz.
    pub frequency: f32,
    /// Frequency at the end of the voice; equal to `frequency` for a steady tone.
    pub frequency_end: f32,
    /// Length in seconds.
    pub duration: f32,
    /// Peak amplitude, 0..=1.
    pub volume: f32,
    /// Attack time in seconds (0 = instant).
    pub attack: f32,
    /// Release as a fraction of the total duration, 0..=1 (0 = hard stop).
    pub release: f32,
    /// 0 = left, 0.5 = centre, 1 = right.
    pub pan: f32,
    /// True when the voice belongs to the sequencer, so music and effects volume
    /// apply separately.
    pub music: bool,
}

impl ToneSpec {
    pub fn new(wave: Wave, frequency: f32, duration: f32) -> ToneSpec {
        ToneSpec {
            wave,
            frequency,
            frequency_end: frequency,
            duration,
            volume: 0.25,
            attack: 0.005,
            release: 0.25,
            pan: 0.5,
            music: false,
        }
    }

    pub fn with_volume(mut self, volume: f32) -> ToneSpec {
        self.volume = volume.clamp(0.0, 1.0);
        self
    }

    pub fn with_sweep(mut self, end_frequency: f32) -> ToneSpec {
        self.frequency_end = end_frequency;
        self
    }

    pub fn with_pan(mut self, pan: f32) -> ToneSpec {
        self.pan = pan.clamp(0.0, 1.0);
        self
    }

    pub fn with_attack(mut self, attack: f32) -> ToneSpec {
        self.attack = attack.max(0.0);
        self
    }

    pub fn with_release(mut self, release: f32) -> ToneSpec {
        self.release = release.clamp(0.0, 1.0);
        self
    }

    pub fn as_music(mut self) -> ToneSpec {
        self.music = true;
        self
    }
}

/// A voice currently sounding.
#[derive(Clone, Copy, Debug)]
struct Voice {
    spec: ToneSpec,
    elapsed: f32,
    phase: f32,
    noise_state: u32,
}

impl Voice {
    fn new(spec: ToneSpec) -> Voice {
        Voice {
            spec,
            elapsed: 0.0,
            phase: 0.0,
            noise_state: 0x2545_F491,
        }
    }

    fn finished(&self) -> bool {
        self.elapsed >= self.spec.duration
    }

    /// Envelope value at the voice's current age, 0..=1.
    fn envelope(&self) -> f32 {
        let duration = self.spec.duration.max(1.0e-4);
        let age = self.elapsed;
        let attack = self.spec.attack.min(duration * 0.5);
        let release_start = duration * (1.0 - self.spec.release);
        if attack > 0.0 && age < attack {
            age / attack
        } else if age > release_start && self.spec.release > 0.0 {
            ((duration - age) / (duration - release_start)).clamp(0.0, 1.0)
        } else {
            1.0
        }
    }

    /// Advances one sample and returns its mono value.
    fn next_sample(&mut self, sample_rate: f32) -> f32 {
        let progress = (self.elapsed / self.spec.duration.max(1.0e-4)).clamp(0.0, 1.0);
        let frequency = self.spec.frequency
            + (self.spec.frequency_end - self.spec.frequency) * progress;
        let frequency = frequency.clamp(4.0, sample_rate * 0.45);
        self.phase += frequency / sample_rate;
        if self.phase >= 1.0 {
            self.phase -= self.phase.floor();
        }
        let envelope = self.envelope();
        let value = self.spec.wave.sample(self.phase, &mut self.noise_state);
        self.elapsed += 1.0 / sample_rate;
        value * envelope * self.spec.volume
    }
}

/// A generative, looping music track.
///
/// The sequencer is a 16-step pattern generator: it picks notes from a scale using a
/// seeded generator, so each track is the same every time the game runs (players
/// recognise a stage's music) without shipping a music file.
#[derive(Clone, Copy, Debug)]
pub struct MusicTrack {
    pub bpm: f32,
    pub root_midi: i32,
    pub scale: Scale,
    pub seed: u32,
    pub lead_wave: Wave,
    pub bass_wave: Wave,
    /// 0 disables the noise channel, 0..1 sets its level.
    pub drums: f32,
    /// Level of the lead line.
    pub melody: f32,
    /// Level of the bass line.
    pub bass: f32,
}

/// Scale used by the sequencer, as semitone offsets from the root.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Scale {
    Major,
    Minor,
    /// Japanese "hirajoshi" pentatonic, which suits the series' mood.
    Hirajoshi,
    /// Minor pentatonic.
    Pentatonic,
}

impl Scale {
    pub fn offsets(self) -> &'static [i32] {
        match self {
            Scale::Major => &[0, 2, 4, 5, 7, 9, 11, 12],
            Scale::Minor => &[0, 2, 3, 5, 7, 8, 10, 12],
            Scale::Hirajoshi => &[0, 2, 3, 7, 8, 12, 14, 15],
            Scale::Pentatonic => &[0, 3, 5, 7, 10, 12, 15, 17],
        }
    }
}

/// Converts a MIDI note number to Hz.
pub fn midi_to_hz(note: i32) -> f32 {
    440.0 * ((note - 69) as f32 / 12.0).exp2()
}

/// Sequencer state.
#[derive(Clone, Debug)]
struct Sequencer {
    track: MusicTrack,
    step: u32,
    samples_until_step: u32,
    rng: u32,
    steps_per_beat: u32,
}

impl Sequencer {
    fn new(track: MusicTrack) -> Sequencer {
        let mut sequencer = Sequencer {
            track,
            step: 0,
            samples_until_step: 0,
            rng: if track.seed == 0 { 0x1F35_1F35 } else { track.seed },
            steps_per_beat: 4,
        };
        sequencer.samples_until_step = sequencer.step_samples();
        sequencer
    }

    fn step_samples(&self) -> u32 {
        let bpm = self.track.bpm.clamp(40.0, 240.0);
        let steps_per_second = bpm / 60.0 * self.steps_per_beat as f32;
        (SAMPLE_RATE as f32 / steps_per_second).max(1.0) as u32
    }

    fn random(&mut self) -> u32 {
        self.rng = self.rng.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
        self.rng >> 8
    }

    /// Advances the sequencer by `frames` samples and returns the notes that started.
    fn advance(&mut self, frames: u32, out: &mut [ToneSpec; 4]) -> usize {
        let mut count = 0;
        let mut remaining = frames;
        while remaining >= self.samples_until_step {
            remaining -= self.samples_until_step;
            self.step = self.step.wrapping_add(1);
            self.samples_until_step = self.step_samples();
            count += self.emit_step(&mut out[count..]);
            if count >= out.len() {
                break;
            }
        }
        if remaining < self.samples_until_step {
            self.samples_until_step -= remaining;
        }
        count
    }

    fn emit_step(&mut self, out: &mut [ToneSpec]) -> usize {
        let mut count = 0;
        let offsets = self.track.scale.offsets();
        let step_in_bar = self.step % 16;
        let beat = step_in_bar % 4 == 0;
        let step_seconds = self.step_samples() as f32 / SAMPLE_RATE as f32;

        if beat && count < out.len() {
            let degree = (self.random() % offsets.len() as u32) as usize;
            let note = self.track.root_midi - 24 + offsets[degree];
            out[count] = ToneSpec::new(self.track.bass_wave, midi_to_hz(note), step_seconds * 2.5)
                .with_volume(self.track.bass)
                .with_attack(0.01)
                .with_release(0.4)
                .with_pan(0.5)
                .as_music();
            count += 1;
        }

        if count < out.len() && self.random() % 4 != 0 {
            let degree = (self.random() % offsets.len() as u32) as usize;
            let octave = 12 * ((self.random() % 2) as i32);
            let note = self.track.root_midi + offsets[degree] + octave;
            out[count] = ToneSpec::new(self.track.lead_wave, midi_to_hz(note), step_seconds * 1.6)
                .with_volume(self.track.melody)
                .with_attack(0.008)
                .with_release(0.5)
                .with_pan(0.5 + ((self.random() % 3) as f32 - 1.0) * 0.15)
                .as_music();
            count += 1;
        }

        if count < out.len() && self.track.drums > 0.0 && (step_in_bar % 2 == 1 || beat) {
            let volume = if beat { self.track.drums } else { self.track.drums * 0.45 };
            out[count] = ToneSpec::new(Wave::Noise, 900.0, 0.055)
                .with_sweep(300.0)
                .with_volume(volume)
                .with_attack(0.0)
                .with_release(0.9)
                .with_pan(0.5)
                .as_music();
            count += 1;
        }
        count
    }
}

/// Frames pulled from a decoded track per refill. 4096 frames is about 93 ms, so a
/// refill happens roughly eleven times a second and never allocates.
const MUSIC_CHUNK_FRAMES: usize = 4096;

/// Music decoded from the player's own files.
///
/// The engine hands over whatever decoded the file — `tha_data`'s `thbgm.dat`/
/// `thbgm.fmt` player for TH19 and TH20, a `th075bgm.dat` WAV for TH07.5 — as a pull
/// function that fills interleaved 16-bit stereo frames at the source's own rate. This
/// resamples them onto the mixer's [`SAMPLE_RATE`] timeline with linear interpolation and
/// applies the music volume. The mixer therefore needs to know nothing about the games'
/// audio formats, and a track that is not 44.1 kHz plays at the right pitch instead of
/// double speed.
///
/// This exists instead of the generated sequencer because a title's music is the game's
/// own audio: a synthesised substitute is not the soundtrack, and the launcher has the
/// player's real files in front of it.
pub struct ImportedMusic {
    sample_rate: u32,
    pull: Box<dyn FnMut(&mut [i16]) -> usize>,
    /// Interleaved stereo frames most recently pulled, with the seam frame carried over.
    chunk: Vec<i16>,
    frames_in_chunk: usize,
    /// Fractional frame position inside `chunk`.
    cursor: f64,
    finished: bool,
}

impl std::fmt::Debug for ImportedMusic {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("ImportedMusic")
            .field("sample_rate", &self.sample_rate)
            .field("frames_in_chunk", &self.frames_in_chunk)
            .field("finished", &self.finished)
            .finish_non_exhaustive()
    }
}

impl ImportedMusic {
    /// A source that produces interleaved stereo frames at `sample_rate` Hz.
    ///
    /// `pull` fills as much of the slice as it has (`out.len() / 2` frames) and returns how
    /// many frames it wrote. Returning zero means the track has ended and the music stops.
    pub fn new(sample_rate: u32, pull: Box<dyn FnMut(&mut [i16]) -> usize>) -> Self {
        ImportedMusic {
            sample_rate: sample_rate.max(1),
            pull,
            chunk: vec![0; MUSIC_CHUNK_FRAMES * 2],
            frames_in_chunk: 0,
            cursor: 0.0,
            finished: false,
        }
    }

    /// The rate the source produces, in Hz.
    pub fn sample_rate(&self) -> u32 {
        self.sample_rate
    }

    /// True once the source has returned no more frames.
    pub fn finished(&self) -> bool {
        self.finished
    }

    /// Pulls the next block, carrying the seam frame so interpolation stays continuous.
    fn refill(&mut self) {
        let carried = usize::from(self.frames_in_chunk > 0);
        if carried == 1 {
            let last = self.frames_in_chunk - 1;
            self.chunk[0] = self.chunk[last * 2];
            self.chunk[1] = self.chunk[last * 2 + 1];
            // The new block starts at the carried frame, so the cursor moves back by it.
            self.cursor -= last as f64;
        } else {
            self.cursor = 0.0;
        }
        let pulled = (self.pull)(&mut self.chunk[carried * 2..]);
        if pulled == 0 {
            self.finished = true;
            return;
        }
        self.frames_in_chunk = pulled + carried;
    }

    /// Mixes this track into `out` (interleaved stereo) at `gain`, at the device rate.
    fn render_into(&mut self, out: &mut [i16], gain: f32) {
        if self.finished || gain <= 0.0 {
            return;
        }
        let frames = out.len() / 2;
        let ratio = self.sample_rate as f64 / SAMPLE_RATE as f64;
        for frame in 0..frames {
            if self.cursor as usize + 1 >= self.frames_in_chunk {
                self.refill();
                if self.finished {
                    return;
                }
            }
            let index = self.cursor as usize;
            let fraction = (self.cursor - index as f64) as f32;
            let mut values = [0.0f32; 2];
            for (channel, value) in values.iter_mut().enumerate() {
                let start = self.chunk[index * 2 + channel] as f32;
                let next = self.chunk[(index + 1) * 2 + channel] as f32;
                *value = (start + (next - start) * fraction) / 32_767.0;
            }
            out[frame * 2] = clamp_sample(out[frame * 2], values[0] * gain);
            out[frame * 2 + 1] = clamp_sample(out[frame * 2 + 1], values[1] * gain);
            self.cursor += ratio;
        }
    }
}

/// The mixer: voices plus at most one music source.
///
/// Not `Clone`: an imported track owns a closure over the decoded audio, and copying a
/// mixer mid-playback would duplicate a stream rather than duplicate a state.
#[derive(Debug)]
pub struct Mixer {
    sample_rate: f32,
    voices: Vec<Voice>,
    sequencer: Option<Sequencer>,
    /// The player's own music, when one was loaded. Takes precedence over the sequencer.
    imported_music: Option<ImportedMusic>,
    master: f32,
    sfx_volume: f32,
    music_volume: f32,
    /// Reused mono scratch buffer so rendering does not allocate.
    scratch: Vec<f32>,
}

impl Default for Mixer {
    fn default() -> Mixer {
        Mixer::new()
    }
}

impl Mixer {
    pub fn new() -> Mixer {
        Mixer {
            sample_rate: SAMPLE_RATE as f32,
            voices: Vec::with_capacity(32),
            sequencer: None,
            imported_music: None,
            master: 0.8,
            sfx_volume: 1.0,
            music_volume: 0.7,
            scratch: Vec::new(),
        }
    }

    /// Master volume, 0..=1. Persisted in each engine's config file.
    pub fn set_master_volume(&mut self, volume: f32) {
        self.master = volume.clamp(0.0, 1.0);
    }

    pub fn master_volume(&self) -> f32 {
        self.master
    }

    pub fn set_sfx_volume(&mut self, volume: f32) {
        self.sfx_volume = volume.clamp(0.0, 1.0);
    }

    pub fn set_music_volume(&mut self, volume: f32) {
        self.music_volume = volume.clamp(0.0, 1.0);
    }

    /// Queues a sound effect. Voices are capped so a pathological loop cannot grow the
    /// list without bound; the oldest voice is dropped first.
    pub fn play(&mut self, mut spec: ToneSpec) {
        if spec.volume <= 0.0 || spec.duration <= 0.0 {
            return;
        }
        if !spec.frequency.is_finite() {
            spec.frequency = 440.0;
        }
        if !spec.frequency_end.is_finite() {
            spec.frequency_end = spec.frequency;
        }
        const MAX_VOICES: usize = 32;
        while self.voices.len() >= MAX_VOICES {
            self.voices.remove(0);
        }
        self.voices.push(Voice::new(spec));
    }

    /// Starts looping music, replacing whatever was playing.
    ///
    /// This is the generated sequencer. A title's own soundtrack goes through
    /// [`Mixer::play_music_source`] instead.
    pub fn play_music(&mut self, track: MusicTrack) {
        self.imported_music = None;
        self.sequencer = Some(Sequencer::new(track));
    }

    /// Plays music decoded from the player's files, replacing whatever was playing.
    pub fn play_music_source(&mut self, music: ImportedMusic) {
        self.sequencer = None;
        self.imported_music = Some(music);
    }

    pub fn stop_music(&mut self) {
        self.sequencer = None;
        self.imported_music = None;
    }

    pub fn music_playing(&self) -> bool {
        self.sequencer.is_some() || self.imported_music.is_some()
    }

    /// True when the music being played came from the player's own files.
    pub fn music_is_imported(&self) -> bool {
        self.imported_music.is_some()
    }

    /// Stops every voice and the music.
    pub fn silence(&mut self) {
        self.voices.clear();
        self.sequencer = None;
        self.imported_music = None;
    }

    pub fn active_voices(&self) -> usize {
        self.voices.len()
    }

    /// Renders `frames` stereo sample pairs into `out`, appending. `out` is cleared
    /// first, and its length is always `frames * 2` afterwards.
    pub fn render_interleaved(&mut self, frames: usize, out: &mut Vec<i16>) {
        out.clear();
        if frames == 0 {
            return;
        }
        out.resize(frames * 2, 0);

        // Start any music notes that fall due in this block. The sequencer is stepped
        // in its own borrow so the notes can then be queued through `play`.
        let mut started = [ToneSpec::new(Wave::Square, 0.0, 0.0); 4];
        let mut started_count = 0;
        if let Some(sequencer) = self.sequencer.as_mut() {
            if frames < u32::MAX as usize {
                started_count = sequencer.advance(frames as u32, &mut started);
            }
        }
        for spec in started.iter().take(started_count) {
            self.play(*spec);
        }

        self.scratch.clear();
        self.scratch.resize(frames, 0.0);

        for voice in self.voices.iter_mut() {
            let gain = if voice.spec.music {
                self.music_volume
            } else {
                self.sfx_volume
            };
            let pan = voice.spec.pan.clamp(0.0, 1.0);
            let left_gain = (1.0 - pan).sqrt() * gain;
            let right_gain = pan.sqrt() * gain;
            for frame in 0..frames {
                if voice.finished() {
                    break;
                }
                let sample = voice.next_sample(self.sample_rate);
                let index = frame * 2;
                out[index] = clamp_sample(out[index], sample * left_gain);
                out[index + 1] = clamp_sample(out[index + 1], sample * right_gain);
            }
        }

        self.voices.retain(|voice| !voice.finished());

        // The player's own music, mixed under the effects. A source that has run out is
        // dropped here so `music_playing` answers for the next frame.
        let music_volume = self.music_volume;
        let mut finished = false;
        if let Some(music) = self.imported_music.as_mut() {
            music.render_into(out, music_volume);
            finished = music.finished();
        }
        if finished {
            self.imported_music = None;
        }

        // Master gain and a gentle limiter keep stacked hits from crackling.
        let master = self.master;
        for frame in 0..frames {
            for channel in 0..2 {
                let index = frame * 2 + channel;
                let scaled = (out[index] as f32) * master;
                out[index] = (scaled.clamp(-32_000.0, 32_000.0)) as i16;
            }
        }
    }

    /// Fills `out` with silence in the expected interleaved shape. Used when audio is
    /// suspended (backgrounded, focus lost) so the host can keep its pacing intact.
    pub fn render_silence(&self, frames: usize, out: &mut Vec<i16>) {
        out.clear();
        out.resize(frames * 2, 0);
    }
}

#[inline]
fn clamp_sample(current: i16, add: f32) -> i16 {
    let value = current as f32 + add * 32_767.0;
    if value > 32_767.0 {
        32_767
    } else if value < -32_768.0 {
        -32_768
    } else {
        value as i16
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A pull function that yields `frames` from a closure over a counter: the sample
    /// value is `value(frame)` in 16-bit units, so tests can assert exactly what came back.
    fn counter_source(
        rate: u32,
        mut value: impl FnMut(u64) -> i16 + 'static,
    ) -> ImportedMusic {
        let mut frame = 0u64;
        ImportedMusic::new(
            rate,
            Box::new(move |out: &mut [i16]| {
                let frames = out.len() / 2;
                for index in 0..frames {
                    let sample = value(frame);
                    out[index * 2] = sample;
                    out[index * 2 + 1] = sample;
                    frame += 1;
                }
                frames
            }),
        )
    }

    #[test]
    fn imported_music_plays_the_samples_it_is_given() {
        // A source at the device rate is copied through unchanged: this is the case that
        // matters on a phone, where thbgm.dat and th075bgm.dat are both 44.1 kHz.
        let mut mixer = Mixer::new();
        mixer.set_master_volume(1.0);
        mixer.set_music_volume(1.0);
        mixer.play_music_source(counter_source(44_100, |_| 16_384));
        let mut out = Vec::new();
        mixer.render_interleaved(8, &mut out);
        assert_eq!(out.len(), 16);
        for sample in &out {
            assert!(
                (i32::from(*sample) - 16_384).abs() <= 1,
                "expected the source sample back, got {sample}"
            );
        }
    }

    #[test]
    fn imported_music_resamples_a_slower_source() {
        // A 22.05 kHz source plays for twice as long at 44.1 kHz, so successive source
        // frames land every second output frame. Getting this wrong is audible as a
        // track playing at double speed.
        let mut mixer = Mixer::new();
        mixer.set_master_volume(1.0);
        mixer.set_music_volume(1.0);
        mixer.play_music_source(counter_source(22_050, |frame| {
            ((frame as i32 * 1000).min(30_000)) as i16
        }));
        let mut out = Vec::new();
        mixer.render_interleaved(8, &mut out);
        let values: Vec<i32> = out.chunks(2).map(|frame| i32::from(frame[0])).collect();
        for (index, value) in values.iter().enumerate() {
            let expected = (index as f64 * 0.5 * 1000.0).round() as i32;
            assert!(
                (value - expected).abs() <= 600,
                "frame {index}: expected about {expected}, got {value} ({values:?})"
            );
        }
    }

    #[test]
    fn imported_music_stops_when_the_source_runs_out() {
        let mut mixer = Mixer::new();
        mixer.set_master_volume(1.0);
        let mut remaining = 4u64;
        mixer.play_music_source(ImportedMusic::new(
            44_100,
            Box::new(move |out: &mut [i16]| {
                let frames = (out.len() / 2).min(remaining as usize);
                for index in 0..frames {
                    out[index * 2] = 8000;
                    out[index * 2 + 1] = 8000;
                }
                remaining -= frames as u64;
                frames
            }),
        ));
        assert!(mixer.music_playing());
        let mut out = Vec::new();
        mixer.render_interleaved(8, &mut out);
        assert!(!mixer.music_playing(), "a finished source must stop the music");
        // The tail is silence, not the last sample held forever.
        assert_eq!(out[14], 0);
        assert_eq!(out[15], 0);
    }

    #[test]
    fn music_volume_scales_imported_music() {
        let mut mixer = Mixer::new();
        mixer.set_master_volume(1.0);
        mixer.set_music_volume(0.5);
        mixer.play_music_source(counter_source(44_100, |_| 16_000));
        let mut out = Vec::new();
        mixer.render_interleaved(4, &mut out);
        for sample in &out {
            assert!(
                (i32::from(*sample) - 8_000).abs() <= 2,
                "half volume must halve the samples, got {sample}"
            );
        }
    }

    #[test]
    fn imported_music_mixes_under_sound_effects() {
        // Music must not swallow a hit: both are summed, and the result stays in range.
        let mut mixer = Mixer::new();
        mixer.set_master_volume(1.0);
        mixer.set_music_volume(1.0);
        mixer.play_music_source(counter_source(44_100, |_| 12_000));
        mixer.play(ToneSpec::new(Wave::Square, 440.0, 1.0).with_volume(0.5));
        let mut out = Vec::new();
        mixer.render_interleaved(16, &mut out);
        assert!(out.chunks(2).any(|frame| frame[0] > 12_500));
    }

    #[test]
    fn stop_music_silences_an_imported_track() {
        let mut mixer = Mixer::new();
        mixer.set_master_volume(1.0);
        mixer.play_music_source(counter_source(44_100, |_| 9_000));
        mixer.stop_music();
        assert!(!mixer.music_playing());
        let mut out = Vec::new();
        mixer.render_interleaved(4, &mut out);
        assert!(out.iter().all(|sample| *sample == 0));
    }

    #[test]
    fn silence_renders_zeroes_of_the_right_length() {
        let mut mixer = Mixer::new();
        let mut out = Vec::new();
        mixer.render_interleaved(100, &mut out);
        assert_eq!(out.len(), 200);
        assert!(out.iter().all(|sample| *sample == 0));
    }

    #[test]
    fn a_voice_produces_audible_samples_and_then_stops() {
        let mut mixer = Mixer::new();
        mixer.set_master_volume(1.0);
        mixer.play(ToneSpec::new(Wave::Square, 440.0, 0.01).with_volume(0.8));
        let mut out = Vec::new();
        mixer.render_interleaved(441, &mut out);
        assert!(out.iter().any(|sample| *sample != 0));
        assert_eq!(mixer.active_voices(), 0, "the voice should have expired");
        let mut after = Vec::new();
        mixer.render_interleaved(64, &mut after);
        assert!(after.iter().all(|sample| *sample == 0));
    }

    #[test]
    fn zero_volume_and_zero_duration_are_ignored() {
        let mut mixer = Mixer::new();
        mixer.play(ToneSpec::new(Wave::Square, 440.0, 0.5).with_volume(0.0));
        mixer.play(ToneSpec::new(Wave::Square, 440.0, 0.0).with_volume(1.0));
        assert_eq!(mixer.active_voices(), 0);
    }

    #[test]
    fn voice_count_is_capped() {
        let mut mixer = Mixer::new();
        for _ in 0..100 {
            mixer.play(ToneSpec::new(Wave::Saw, 220.0, 1.0));
        }
        assert_eq!(mixer.active_voices(), 32);
    }

    #[test]
    fn pan_puts_energy_in_the_expected_channel() {
        let mut mixer = Mixer::new();
        mixer.set_master_volume(1.0);
        mixer.play(ToneSpec::new(Wave::Square, 440.0, 0.05).with_volume(1.0).with_pan(0.0));
        let mut out = Vec::new();
        mixer.render_interleaved(2205, &mut out);
        let left: i32 = out.iter().step_by(2).map(|sample| (*sample as i32).abs()).sum();
        let right: i32 = out
            .iter()
            .skip(1)
            .step_by(2)
            .map(|sample| (*sample as i32).abs())
            .sum();
        assert!(left > 0);
        assert_eq!(right, 0);
    }

    #[test]
    fn master_volume_zero_silences_everything() {
        let mut mixer = Mixer::new();
        mixer.set_master_volume(0.0);
        mixer.play(ToneSpec::new(Wave::Square, 440.0, 0.05).with_volume(1.0));
        let mut out = Vec::new();
        mixer.render_interleaved(441, &mut out);
        assert!(out.iter().all(|sample| *sample == 0));
    }

    #[test]
    fn music_starts_and_can_be_stopped() {
        let mut mixer = Mixer::new();
        assert!(!mixer.music_playing());
        mixer.play_music(MusicTrack {
            bpm: 150.0,
            root_midi: 64,
            scale: Scale::Hirajoshi,
            seed: 3,
            lead_wave: Wave::Square,
            bass_wave: Wave::Triangle,
            drums: 0.3,
            melody: 0.2,
            bass: 0.3,
        });
        assert!(mixer.music_playing());
        let mut out = Vec::new();
        mixer.render_interleaved(44_100, &mut out);
        assert!(out.iter().any(|sample| *sample != 0));
        mixer.stop_music();
        assert!(!mixer.music_playing());
        mixer.silence();
        assert_eq!(mixer.active_voices(), 0);
    }

    #[test]
    fn mixer_output_is_not_clipped_to_a_flat_line() {
        let mut mixer = Mixer::new();
        mixer.set_master_volume(1.0);
        for index in 0..8 {
            mixer.play(
                ToneSpec::new(Wave::Square, 200.0 + index as f32 * 37.0, 0.04)
                    .with_volume(0.9),
            );
        }
        let mut out = Vec::new();
        mixer.render_interleaved(441, &mut out);
        assert!(out.iter().any(|sample| (*sample as i32).abs() < 32_000));
    }

    #[test]
    fn midi_note_frequencies_are_right() {
        assert!((midi_to_hz(69) - 440.0).abs() < 0.01);
        assert!((midi_to_hz(81) - 880.0).abs() < 0.01);
        assert!((midi_to_hz(60) - 261.6256).abs() < 0.01);
    }

    #[test]
    fn sequencer_repeats_the_same_pattern_for_the_same_seed() {
        let track = MusicTrack {
            bpm: 120.0,
            root_midi: 60,
            scale: Scale::Minor,
            seed: 99,
            lead_wave: Wave::Square,
            bass_wave: Wave::Saw,
            drums: 0.0,
            melody: 0.5,
            bass: 0.5,
        };
        let mut first = Sequencer::new(track);
        let mut second = Sequencer::new(track);
        let mut a = [ToneSpec::new(Wave::Sine, 0.0, 1.0); 4];
        let mut b = [ToneSpec::new(Wave::Sine, 0.0, 1.0); 4];
        for _ in 0..64 {
            let count_a = first.advance(5_000, &mut a);
            let count_b = second.advance(5_000, &mut b);
            assert_eq!(count_a, count_b);
            for index in 0..count_a {
                assert!((a[index].frequency - b[index].frequency).abs() < 0.01);
            }
        }
    }

    #[test]
    fn scales_are_ordered_and_start_at_zero() {
        for scale in [Scale::Major, Scale::Minor, Scale::Hirajoshi, Scale::Pentatonic] {
            let offsets = scale.offsets();
            assert_eq!(offsets[0], 0);
            for window in offsets.windows(2) {
                assert!(window[1] > window[0]);
            }
        }
    }

    #[test]
    fn render_silence_matches_the_requested_frame_count() {
        let mixer = Mixer::new();
        let mut out = vec![5i16; 10];
        mixer.render_silence(64, &mut out);
        assert_eq!(out.len(), 128);
        assert!(out.iter().all(|sample| *sample == 0));
    }
}

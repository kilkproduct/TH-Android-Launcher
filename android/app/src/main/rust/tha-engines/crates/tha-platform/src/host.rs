//! The fixed-step Android host loop.
//!
//! One call to [`run`] owns the whole engine session: it initialises SDL, creates the
//! fullscreen window, a streaming RGBA texture sized to the engine's canvas and a
//! queued 44.1 kHz audio device, then pumps a 60 Hz loop until the engine returns
//! [`StepResult::Quit`] or Android tells us the app is going away.
//!
//! Lifecycle mapping, which the launcher's other engines also implement:
//!
//! | SDL event | host action |
//! |---|---|
//! | `SDL_APP_WILLENTERBACKGROUND` / `DIDENTERBACKGROUND` | pause the device, pause audio, freeze the clock, call [`Game::on_pause`] |
//! | `SDL_APP_WILLENTERFOREGROUND` / `DIDENTERFOREGROUND` | resume audio, reset the clock, call [`Game::on_resume`] |
//! | `SDL_APP_TERMINATING`, `SDL_QUIT` | stop, then [`Game::shutdown`] |
//!
//! Nothing here is engine-specific: a game supplies a canvas size, key maps, a
//! simulation step and its mixer.

use crate::sdl::{self, Sdl, SdlAudioSpec};
use std::ffi::c_void;
use std::ptr;
use tha_core::canvas::Canvas;
use tha_core::error::{EngineError, Result};
use tha_core::game::{EnginePaths, Game, StepResult};
use tha_core::input::{InputSet, RawInput};
use tha_core::log_file;
use tha_core::time::FrameClock;
use tha_core::{engine_error, engine_log, FRAME_HZ};

/// Everything the host needs that the engine does not own.
pub struct HostConfig<'a> {
    /// Window title, shown in the Android recent-apps card.
    pub title: &'a str,
    /// Data and save roots, used for the log, `last_error.txt` and the engine's files.
    pub paths: &'a EnginePaths,
}

/// Bytes of PCM the host asks the mixer for per simulated tick (44100 / 60 = 735
/// sample frames), computed from the opened device's rate when it differs.
struct AudioOut {
    device: u32,
    frames_per_tick: usize,
    bytes_per_frame: u32,
    buffer: Vec<i16>,
    paused: bool,
}

impl AudioOut {
    /// How much audio to keep queued. Two ticks is about 33 ms of latency, enough to
    /// ride out a scheduling hiccup without making the controls feel laggy.
    fn target_bytes(&self) -> u32 {
        self.bytes_per_frame * self.frames_per_tick as u32 * 2
    }
}

/// Runs one engine session and returns the process exit code for `SDL_main`.
pub fn run<G: Game>(mut game: G, config: HostConfig<'_>) -> i32 {
    match run_session(&mut game, &config) {
        Ok(code) => code,
        Err(error) => {
            engine_error!("{}", error.headline());
            config
                .paths
                .write_last_error("The engine could not start", &error.headline());
            game.shutdown();
            1
        }
    }
}

fn run_session<G: Game>(game: &mut G, config: &HostConfig<'_>) -> Result<i32> {
    config.paths.ensure_save_dir()?;
    config.paths.clear_last_error();
    log_file::set_log_file(config.paths.log_file());
    engine_log!(
        "starting {} (data={}, save={})",
        config.title,
        config.paths.data.display(),
        config.paths.save.display()
    );

    let sdl = Sdl::load()?;
    let init_flags =
        sdl::SDL_INIT_VIDEO | sdl::SDL_INIT_AUDIO | sdl::SDL_INIT_GAMECONTROLLER | sdl::SDL_INIT_EVENTS;
    // SAFETY: the SDL entry points were resolved above; the flags are SDL's own.
    let init_result = unsafe { (sdl.init)(init_flags) };
    if init_result != 0 {
        return Err(EngineError::platform(format!(
            "SDL could not initialise: {}",
            sdl.last_error()
        )));
    }

    let (canvas_width, canvas_height) = game.canvas_size();
    let canvas_width = canvas_width.max(16);
    let canvas_height = canvas_height.max(16);
    let mut canvas = Canvas::new(canvas_width, canvas_height);
    let title = sdl::to_c_string(config.title)?;

    // SAFETY: `title` outlives the window because both live in this function.
    let window = unsafe {
        (sdl.create_window)(
            title.as_ptr(),
            0,
            0,
            canvas_width as i32,
            canvas_height as i32,
            sdl::SDL_WINDOW_FULLSCREEN,
        )
    };
    if window.is_null() {
        return Err(EngineError::platform(format!(
            "SDL could not create a window: {}",
            sdl.last_error()
        )));
    }

    // SAFETY: `window` is a live SDL window.
    let renderer = unsafe {
        let accelerated = (sdl.create_renderer)(window, -1, 0);
        if accelerated.is_null() {
            engine_log!("no accelerated SDL renderer; falling back to software");
            (sdl.create_renderer)(window, -1, sdl::SDL_RENDERER_SOFTWARE)
        } else {
            accelerated
        }
    };
    if renderer.is_null() {
        // SAFETY: `window` is live and is destroyed once.
        unsafe { (sdl.destroy_window)(window) };
        return Err(EngineError::platform(format!(
            "SDL could not create a renderer: {}",
            sdl.last_error()
        )));
    }

    // SAFETY: `renderer` is live.
    unsafe {
        (sdl.render_set_logical_size)(renderer, canvas_width as i32, canvas_height as i32);
    }

    // SAFETY: `renderer` is live and the format/size match the canvas.
    let texture = unsafe {
        (sdl.create_texture)(
            renderer,
            sdl::SDL_PIXELFORMAT_RGBA32,
            sdl::SDL_TEXTUREACCESS_STREAMING,
            canvas_width as i32,
            canvas_height as i32,
        )
    };
    if texture.is_null() {
        let detail = sdl.last_error();
        // SAFETY: both handles are live and destroyed once.
        unsafe {
            (sdl.destroy_renderer)(renderer);
            (sdl.destroy_window)(window);
        }
        return Err(EngineError::platform(format!(
            "SDL could not create the frame texture: {}",
            detail
        )));
    }

    let mut audio = open_audio(&sdl);
    let mut controllers: [Option<*mut c_void>; 2] = [None, None];
    open_controllers(&sdl, &mut controllers);

    let mut clock = FrameClock::new(FRAME_HZ);
    let mut raw = RawInput::new();
    let mut inputs = InputSet::new();
    let mut running = true;
    let mut paused = false;
    let mut event_buffer = [0u64; sdl::SDL_EVENT_BUFFER / 8];

    while running {
        // Drain SDL's queue every iteration, pressed or not: SDL's Android glue keeps
        // appending lifecycle events and an unread queue eventually stalls input.
        // SAFETY: the buffer is at least sizeof(SDL_Event) and 8-byte aligned.
        loop {
            let polled = unsafe {
                (sdl.poll_event)(event_buffer.as_mut_ptr() as *mut c_void)
            };
            if polled == 0 {
                break;
            }
            match sdl::event_type(&event_buffer) {
                sdl::SDL_QUIT | sdl::SDL_APP_TERMINATING => {
                    engine_log!("SDL asked the engine to stop");
                    running = false;
                }
                sdl::SDL_APP_WILLENTERBACKGROUND | sdl::SDL_APP_DIDENTERBACKGROUND => {
                    if !paused {
                        engine_log!("pausing");
                        paused = true;
                        game.on_pause();
                        set_audio_paused(&sdl, &mut audio, true);
                        clock.reset();
                    }
                }
                sdl::SDL_APP_WILLENTERFOREGROUND | sdl::SDL_APP_DIDENTERFOREGROUND => {
                    if paused {
                        engine_log!("resuming");
                        paused = false;
                        clock.reset();
                        set_audio_paused(&sdl, &mut audio, false);
                        game.on_resume();
                    }
                }
                _ => {}
            }
        }

        if !running {
            break;
        }

        if paused {
            // Keep the thread cheap while backgrounded; Android may keep the process
            // alive for hours and a spinning loop would be a battery complaint.
            // SAFETY: SDL is live.
            unsafe { (sdl.delay)(16) };
            continue;
        }

        let steps = clock.advance();
        if steps == 0 {
            // SAFETY: SDL is live.
            unsafe { (sdl.delay)(1) };
            continue;
        }

        for _ in 0..steps {
            collect_input(&sdl, &mut controllers, &mut raw);
            {
                let (map1, map2) = game.key_maps();
                inputs.update(&raw, map1, map2);
            }
            if game.step(&inputs) == StepResult::Quit {
                engine_log!("the engine asked to quit");
                running = false;
                break;
            }
        }

        // Present the newest frame once, even after a catch-up burst.
        game.render(&mut canvas);
        present(&sdl, renderer, texture, &canvas);

        pump_audio(&sdl, &mut audio, game);
    }

    if let Some(warnings) = game.take_config_warnings() {
        for warning in warnings {
            engine_log!("config: {}", warning);
        }
    }
    game.shutdown();
    set_audio_paused(&sdl, &mut audio, true);
    if let Some(audio) = audio {
        // SAFETY: the device id came from SDL_OpenAudioDevice in this session.
        unsafe { (sdl.close_audio_device)(audio.device) };
    }
    for controller in controllers.iter().flatten() {
        // SAFETY: each handle came from SDL_GameControllerOpen in this session.
        unsafe { (sdl.controller_close)(*controller) };
    }
    // SAFETY: both handles were created above and are destroyed exactly once.
    unsafe {
        (sdl.destroy_texture)(texture);
        (sdl.destroy_renderer)(renderer);
        (sdl.destroy_window)(window);
        (sdl.quit)();
    }
    engine_log!("engine stopped");
    Ok(0)
}

/// Opens the audio device. Audio failure is logged but does not stop the game: a
/// phone that cannot give us a device should still be playable in silence.
fn open_audio(sdl: &Sdl) -> Option<AudioOut> {
    let desired = SdlAudioSpec::desired();
    let mut obtained = SdlAudioSpec::default();
    // SAFETY: both specs are valid; `obtained` is written by SDL.
    let device = unsafe {
        (sdl.open_audio_device)(
            ptr::null(),
            0,
            &desired,
            &mut obtained,
            0,
        )
    };
    if device == 0 {
        engine_log!("audio device unavailable: {}", sdl.last_error());
        return None;
    }
    let rate = if obtained.freq > 0 { obtained.freq as u32 } else { 44_100 };
    let frames_per_tick = (rate / FRAME_HZ).max(1) as usize;
    let bytes_per_frame = obtained.bytes_per_frame().max(4);
    engine_log!(
        "audio device {} opened at {} Hz, {} frames per tick",
        device,
        rate,
        frames_per_tick
    );
    // SAFETY: `device` is the id SDL just returned.
    unsafe { (sdl.pause_audio_device)(device, 0) };
    Some(AudioOut {
        device,
        frames_per_tick,
        bytes_per_frame,
        buffer: Vec::with_capacity(frames_per_tick * 2),
        paused: false,
    })
}

fn set_audio_paused(sdl: &Sdl, audio: &mut Option<AudioOut>, paused: bool) {
    if let Some(output) = audio.as_mut() {
        if output.paused == paused {
            return;
        }
        output.paused = paused;
        // SAFETY: the device id is live.
        unsafe {
            (sdl.pause_audio_device)(output.device, if paused { 1 } else { 0 });
            if paused {
                (sdl.clear_queued_audio)(output.device);
            }
        }
    }
}

/// Opens up to two controllers. Called once at start-up and again whenever no
/// controller is open, because a gamepad can be paired mid-session.
fn open_controllers(sdl: &Sdl, controllers: &mut [Option<*mut c_void>; 2]) {
    for index in 0..controllers.len() {
        if controllers[index].is_some() {
            continue;
        }
        // SAFETY: SDL_GameControllerOpen takes a device index and returns an owned
        // handle or null.
        let handle = unsafe { (sdl.controller_open)(index as i32) };
        if !handle.is_null() {
            engine_log!("controller {} opened", index);
            controllers[index] = Some(handle);
        }
    }
}

/// Turns SDL's keyboard state and controller state into [`RawInput`].
fn collect_input(sdl: &Sdl, controllers: &mut [Option<*mut c_void>; 2], raw: &mut RawInput) {
    raw.clear();
    let mut count: i32 = 0;
    // SAFETY: SDL returns a pointer to its own 512-byte keyboard state array and
    // writes the array length into `count`.
    let state = unsafe { (sdl.get_keyboard_state)(&mut count) };
    if !state.is_null() {
        let limit = count.clamp(0, sdl::SDL_NUM_SCANCODES as i32) as usize;
        // SAFETY: SDL promises `limit` bytes at `state`.
        let keys = unsafe { std::slice::from_raw_parts(state, limit) };
        for (scancode, down) in keys.iter().enumerate() {
            if *down != 0 {
                raw.push(scancode as u32);
            }
        }
    }

    for index in 0..controllers.len() {
        let handle = match controllers[index] {
            Some(handle) => handle,
            None => continue,
        };
        // SAFETY: the handle is a live SDL_GameController.
        let (x, y, buttons) = unsafe {
            (
                (sdl.controller_get_axis)(handle, sdl::SDL_CONTROLLER_AXIS_LEFTX),
                (sdl.controller_get_axis)(handle, sdl::SDL_CONTROLLER_AXIS_LEFTY),
                controller_buttons(sdl, handle),
            )
        };
        let base = tha_core::input::CODE_CONTROLLER_BASE + (index as u32) * 0x100;
        for bit in 0..12u32 {
            if buttons & (1 << bit) != 0 {
                raw.push(base + bit);
            }
        }
        let axis = (
            normalize_axis(x),
            normalize_axis(y),
        );
        if index == 0 {
            raw.axis1 = axis;
        } else {
            raw.axis2 = axis;
        }
    }
}

/// Bit i of the result corresponds to controller code `CODE_CONTROLLER_BASE + i`.
fn controller_buttons(sdl: &Sdl, handle: *mut c_void) -> u32 {
    const BUTTONS: [(u32, i32); 12] = [
        (0, sdl::SDL_CONTROLLER_BUTTON_A),
        (1, sdl::SDL_CONTROLLER_BUTTON_B),
        (2, sdl::SDL_CONTROLLER_BUTTON_X),
        (3, sdl::SDL_CONTROLLER_BUTTON_Y),
        (4, sdl::SDL_CONTROLLER_BUTTON_BACK),
        (5, sdl::SDL_CONTROLLER_BUTTON_START),
        (6, sdl::SDL_CONTROLLER_BUTTON_LEFTSHOULDER),
        (7, sdl::SDL_CONTROLLER_BUTTON_RIGHTSHOULDER),
        (8, sdl::SDL_CONTROLLER_BUTTON_DPAD_UP),
        (9, sdl::SDL_CONTROLLER_BUTTON_DPAD_DOWN),
        (10, sdl::SDL_CONTROLLER_BUTTON_DPAD_LEFT),
        (11, sdl::SDL_CONTROLLER_BUTTON_DPAD_RIGHT),
    ];
    let mut mask = 0u32;
    for (bit, button) in BUTTONS {
        // SAFETY: the handle is live; the button index is one of SDL's own.
        let pressed = unsafe { (sdl.controller_get_button)(handle, button) };
        if pressed != 0 {
            mask |= 1 << bit;
        }
    }
    mask
}

/// Maps an SDL axis (-32768..32767) to -1..1, with a little headroom so a worn
/// potentiometer resting at 400 does not register as movement.
fn normalize_axis(value: i16) -> f32 {
    let normalized = (value as f32) / 32_767.0;
    if normalized.abs() < 0.06 {
        0.0
    } else {
        normalized.clamp(-1.0, 1.0)
    }
}

/// Uploads the canvas and presents it letterboxed by SDL's logical-size scaling.
fn present(sdl: &Sdl, renderer: *mut c_void, texture: *mut c_void, canvas: &Canvas) {
    let pitch = (canvas.width() * 4) as i32;
    // SAFETY: the texture was created with the canvas's exact size and format, and
    // `pixels` is `width * height` u32 values = `pitch * height` bytes.
    unsafe {
        (sdl.update_texture)(
            texture,
            ptr::null(),
            canvas.pixels().as_ptr() as *const c_void,
            pitch,
        );
        (sdl.render_clear)(renderer);
        (sdl.render_copy)(renderer, texture, ptr::null(), ptr::null());
        (sdl.render_present)(renderer);
    }
}

/// Renders one tick of PCM when the device's queue is running low.
fn pump_audio<G: Game>(sdl: &Sdl, audio: &mut Option<AudioOut>, game: &mut G) {
    let output = match audio.as_mut() {
        Some(output) => output,
        None => return,
    };
    if output.paused {
        return;
    }
    // SAFETY: the device id is live.
    let queued = unsafe { (sdl.get_queued_audio_size)(output.device) };
    if queued >= output.target_bytes() {
        return;
    }
    let frames = output.frames_per_tick;
    game.audio().render_interleaved(frames, &mut output.buffer);
    if output.buffer.is_empty() {
        return;
    }
    // SAFETY: the buffer is `frames * 2` i16 values, i.e. `2 * frames` samples of two
    // bytes each; the pointer and length describe exactly that memory.
    let bytes = unsafe {
        std::slice::from_raw_parts(
            output.buffer.as_ptr() as *const u8,
            output.buffer.len() * std::mem::size_of::<i16>(),
        )
    };
    // SAFETY: the device id is live and the buffer is valid for the call's duration.
    unsafe { (sdl.queue_audio)(output.device, bytes.as_ptr() as *const c_void, bytes.len() as u32) };
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn axis_normalisation_zeroes_small_drift_and_clamps() {
        assert_eq!(normalize_axis(0), 0.0);
        assert_eq!(normalize_axis(400), 0.0);
        assert!((normalize_axis(32_767) - 1.0).abs() < 1.0e-6);
        assert!((normalize_axis(-32_768) + 1.0).abs() < 0.01);
        assert!((normalize_axis(16_384) - 0.5).abs() < 0.01);
    }

    #[test]
    fn audio_target_is_two_ticks_of_pcm() {
        let output = AudioOut {
            device: 1,
            frames_per_tick: 735,
            bytes_per_frame: 4,
            buffer: Vec::new(),
            paused: false,
        };
        assert_eq!(output.target_bytes(), 4 * 735 * 2);
    }
}

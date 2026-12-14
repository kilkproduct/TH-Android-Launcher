//! The slice of SDL2 this host uses, resolved at run time.
//!
//! `libSDL2.so` is already part of this APK (the pinned TH07/TH09-TH13 engines link
//! it), and the engine Activities load it before loading the Rust library. Android's
//! linker does not resolve one app library's undefined symbols against another, so
//! the Rust library cannot simply be linked with `-lSDL2` and left with undefined
//! references; and linking against CMake's build output would make the Rust build
//! depend on Gradle's task order. `dlopen`/`dlsym` avoids both problems: the handle
//! belongs to the library the Activity already loaded.
//!
//! Every constant below was read from the SDL2 headers at the commit this app pins
//! (`c98c4fbff6d8f3016a3ce6685bf8f43433c3efcc`), not guessed:
//!
//! | value | header |
//! |---|---|
//! | `SDL_INIT_VIDEO 0x20`, `SDL_INIT_AUDIO 0x10`, `SDL_INIT_GAMECONTROLLER 0x2000`, `SDL_INIT_EVENTS 0x4000` | `SDL.h` |
//! | `SDL_WINDOW_FULLSCREEN 0x1` | `SDL_video.h` |
//! | `SDL_PIXELFORMAT_ABGR8888 == SDL_PIXELFORMAT_RGBA32 == 0x16762004` (little-endian: bytes `R,G,B,A`) | `SDL_pixels.h` |
//! | `SDL_TEXTUREACCESS_STREAMING 1` | `SDL_render.h` |
//! | `SDL_QUIT 0x100` … `SDL_APP_DIDENTERFOREGROUND 0x106` | `SDL_events.h` |
//! | `AUDIO_S16LSB 0x8010` | `SDL_audio.h` |
//! | `SDL_CONTROLLER_BUTTON_A 0`, `…_START 6`, `…_LEFTSHOULDER 9`, `…_DPAD_UP 11` | `SDL_gamecontroller.h` |
//! | `SDL_CONTROLLER_AXIS_LEFTX 0`, `…_LEFTY 1` | `SDL_gamecontroller.h` |
//! | `SDL_SCANCODE_*` (USB HID usages) | `SDL_scancode.h` |

use std::ffi::{c_void, CStr, CString};
use std::os::raw::{c_char, c_int};
use std::ptr;
use tha_core::error::{EngineError, Result};

// ── SDL constants (see the table above) ─────────────────────────────────────────

pub const SDL_INIT_AUDIO: u32 = 0x0000_0010;
pub const SDL_INIT_VIDEO: u32 = 0x0000_0020;
pub const SDL_INIT_GAMECONTROLLER: u32 = 0x0000_2000;
pub const SDL_INIT_EVENTS: u32 = 0x0000_4000;

pub const SDL_WINDOW_FULLSCREEN: u32 = 0x0000_0001;

pub const SDL_PIXELFORMAT_RGBA32: u32 = 0x1676_2004;
pub const SDL_TEXTUREACCESS_STREAMING: c_int = 1;
pub const SDL_RENDERER_SOFTWARE: u32 = 0x0000_0001;

pub const SDL_QUIT: u32 = 0x0000_0100;
pub const SDL_APP_TERMINATING: u32 = 0x0000_0101;
pub const SDL_APP_WILLENTERBACKGROUND: u32 = 0x0000_0103;
pub const SDL_APP_DIDENTERBACKGROUND: u32 = 0x0000_0104;
pub const SDL_APP_WILLENTERFOREGROUND: u32 = 0x0000_0105;
pub const SDL_APP_DIDENTERFOREGROUND: u32 = 0x0000_0106;

/// `SDL_NUM_SCANCODES`: SDL's keyboard state array is this long.
pub const SDL_NUM_SCANCODES: usize = 512;

pub const AUDIO_S16LSB: u16 = 0x8010;

pub const SDL_CONTROLLER_BUTTON_A: c_int = 0;
pub const SDL_CONTROLLER_BUTTON_B: c_int = 1;
pub const SDL_CONTROLLER_BUTTON_X: c_int = 2;
pub const SDL_CONTROLLER_BUTTON_Y: c_int = 3;
pub const SDL_CONTROLLER_BUTTON_BACK: c_int = 4;
pub const SDL_CONTROLLER_BUTTON_START: c_int = 6;
pub const SDL_CONTROLLER_BUTTON_LEFTSHOULDER: c_int = 9;
pub const SDL_CONTROLLER_BUTTON_RIGHTSHOULDER: c_int = 10;
pub const SDL_CONTROLLER_BUTTON_DPAD_UP: c_int = 11;
pub const SDL_CONTROLLER_BUTTON_DPAD_DOWN: c_int = 12;
pub const SDL_CONTROLLER_BUTTON_DPAD_LEFT: c_int = 13;
pub const SDL_CONTROLLER_BUTTON_DPAD_RIGHT: c_int = 14;

pub const SDL_CONTROLLER_AXIS_LEFTX: c_int = 0;
pub const SDL_CONTROLLER_AXIS_LEFTY: c_int = 1;

/// Bytes of the `SDL_Event` union. SDL2's union is 56 bytes; 64 with the alignment
/// of its `Uint64` members rounded up, so a 64-byte buffer is always big enough.
pub const SDL_EVENT_BUFFER: usize = 64;

/// `SDL_AudioSpec` exactly as `SDL_audio.h` declares it at the pinned commit.
#[repr(C)]
#[derive(Clone, Copy, Debug, Default)]
pub struct SdlAudioSpec {
    pub freq: c_int,
    pub format: u16,
    pub channels: u8,
    pub silence: u8,
    pub samples: u16,
    pub padding: u16,
    pub size: u32,
    pub callback: *mut std::ffi::c_void,
    pub userdata: *mut std::ffi::c_void,
}

impl SdlAudioSpec {
    pub fn desired() -> SdlAudioSpec {
        SdlAudioSpec {
            freq: 44_100,
            format: AUDIO_S16LSB,
            channels: 2,
            silence: 0,
            samples: 1024,
            padding: 0,
            size: 0,
            callback: ptr::null_mut(),
            userdata: ptr::null_mut(),
        }
    }

    /// Bytes per sample frame at the requested format.
    pub fn bytes_per_frame(&self) -> u32 {
        let channels = if self.channels == 0 { 2 } else { self.channels as u32 };
        // AUDIO_S16LSB is the only format this host asks for; SDL converts if the
        // device insists on another one, and the queue size still uses this value.
        let bytes_per_sample: u32 = 2;
        channels * bytes_per_sample
    }
}

// ── Function pointer types ─────────────────────────────────────────────────────

type SdlInit = unsafe extern "C" fn(u32) -> c_int;
type SdlVoid = unsafe extern "C" fn();
type SdlGetError = unsafe extern "C" fn() -> *const c_char;
type SdlPollEvent = unsafe extern "C" fn(*mut std::ffi::c_void) -> c_int;
type SdlDelay = unsafe extern "C" fn(u32);
type SdlCreateWindow =
    unsafe extern "C" fn(*const c_char, c_int, c_int, c_int, c_int, u32) -> *mut std::ffi::c_void;
type SdlDestroyWindow = unsafe extern "C" fn(*mut std::ffi::c_void);
type SdlCreateRenderer =
    unsafe extern "C" fn(*mut std::ffi::c_void, c_int, u32) -> *mut std::ffi::c_void;
type SdlDestroyRenderer = unsafe extern "C" fn(*mut std::ffi::c_void);
type SdlRenderClear = unsafe extern "C" fn(*mut std::ffi::c_void) -> c_int;
type SdlRenderCopy = unsafe extern "C" fn(
    *mut std::ffi::c_void,
    *mut std::ffi::c_void,
    *const std::ffi::c_void,
    *const std::ffi::c_void,
) -> c_int;
type SdlRenderPresent = unsafe extern "C" fn(*mut std::ffi::c_void);
type SdlSetLogicalSize = unsafe extern "C" fn(*mut std::ffi::c_void, c_int, c_int) -> c_int;
type SdlCreateTexture =
    unsafe extern "C" fn(*mut std::ffi::c_void, u32, c_int, c_int, c_int) -> *mut std::ffi::c_void;
type SdlDestroyTexture = unsafe extern "C" fn(*mut std::ffi::c_void);
type SdlUpdateTexture =
    unsafe extern "C" fn(*mut std::ffi::c_void, *const c_void, *const c_void, c_int) -> c_int;
type SdlGetKeyboardState = unsafe extern "C" fn(*mut c_int) -> *const u8;
type SdlControllerOpen = unsafe extern "C" fn(c_int) -> *mut std::ffi::c_void;
type SdlControllerClose = unsafe extern "C" fn(*mut std::ffi::c_void);
type SdlControllerGetAxis = unsafe extern "C" fn(*mut std::ffi::c_void, c_int) -> i16;
type SdlControllerGetButton = unsafe extern "C" fn(*mut std::ffi::c_void, c_int) -> u8;
type SdlOpenAudioDevice = unsafe extern "C" fn(
    *const c_char,
    c_int,
    *const SdlAudioSpec,
    *mut SdlAudioSpec,
    c_int,
) -> u32;
type SdlCloseAudioDevice = unsafe extern "C" fn(u32);
type SdlPauseAudioDevice = unsafe extern "C" fn(u32, c_int);
type SdlQueueAudio = unsafe extern "C" fn(u32, *const std::ffi::c_void, u32) -> c_int;
type SdlClearQueuedAudio = unsafe extern "C" fn(u32);
type SdlGetQueuedAudioSize = unsafe extern "C" fn(u32) -> u32;

/// Resolved SDL2 entry points.
///
/// The handle is kept only to make the lifetime obvious; SDL is never `dlclose`d
/// because the Activity that loaded it outlives the engine and unloading SDL would
/// leave the Java glue pointing at a dead library.
pub struct Sdl {
    handle: *mut std::ffi::c_void,
    pub init: SdlInit,
    pub quit: SdlVoid,
    pub get_error: SdlGetError,
    pub poll_event: SdlPollEvent,
    pub delay: SdlDelay,
    pub create_window: SdlCreateWindow,
    pub destroy_window: SdlDestroyWindow,
    pub create_renderer: SdlCreateRenderer,
    pub destroy_renderer: SdlDestroyRenderer,
    pub render_clear: SdlRenderClear,
    pub render_copy: SdlRenderCopy,
    pub render_present: SdlRenderPresent,
    pub render_set_logical_size: SdlSetLogicalSize,
    pub create_texture: SdlCreateTexture,
    pub destroy_texture: SdlDestroyTexture,
    pub update_texture: SdlUpdateTexture,
    pub get_keyboard_state: SdlGetKeyboardState,
    pub controller_open: SdlControllerOpen,
    pub controller_close: SdlControllerClose,
    pub controller_get_axis: SdlControllerGetAxis,
    pub controller_get_button: SdlControllerGetButton,
    pub open_audio_device: SdlOpenAudioDevice,
    pub close_audio_device: SdlCloseAudioDevice,
    pub pause_audio_device: SdlPauseAudioDevice,
    pub queue_audio: SdlQueueAudio,
    pub clear_queued_audio: SdlClearQueuedAudio,
    pub get_queued_audio_size: SdlGetQueuedAudioSize,
}

impl Sdl {
    /// Locates `libSDL2.so` and binds the entry points the host needs.
    pub fn load() -> Result<Sdl> {
        let handle = open_library()?;
        // SAFETY: every symbol is looked up by its exact SDL2 name and cast to the
        // signature declared in SDL2's own headers (see the table in this module's
        // documentation). A missing symbol is an error, never a null call.
        unsafe {
            let sdl = Sdl {
                handle,
                init: resolve(handle, b"SDL_Init\0")?,
                quit: resolve(handle, b"SDL_Quit\0")?,
                get_error: resolve(handle, b"SDL_GetError\0")?,
                poll_event: resolve(handle, b"SDL_PollEvent\0")?,
                delay: resolve(handle, b"SDL_Delay\0")?,
                create_window: resolve(handle, b"SDL_CreateWindow\0")?,
                destroy_window: resolve(handle, b"SDL_DestroyWindow\0")?,
                create_renderer: resolve(handle, b"SDL_CreateRenderer\0")?,
                destroy_renderer: resolve(handle, b"SDL_DestroyRenderer\0")?,
                render_clear: resolve(handle, b"SDL_RenderClear\0")?,
                render_copy: resolve(handle, b"SDL_RenderCopy\0")?,
                render_present: resolve(handle, b"SDL_RenderPresent\0")?,
                render_set_logical_size: resolve(handle, b"SDL_RenderSetLogicalSize\0")?,
                create_texture: resolve(handle, b"SDL_CreateTexture\0")?,
                destroy_texture: resolve(handle, b"SDL_DestroyTexture\0")?,
                update_texture: resolve(handle, b"SDL_UpdateTexture\0")?,
                get_keyboard_state: resolve(handle, b"SDL_GetKeyboardState\0")?,
                controller_open: resolve(handle, b"SDL_GameControllerOpen\0")?,
                controller_close: resolve(handle, b"SDL_GameControllerClose\0")?,
                controller_get_axis: resolve(handle, b"SDL_GameControllerGetAxis\0")?,
                controller_get_button: resolve(handle, b"SDL_GameControllerGetButton\0")?,
                open_audio_device: resolve(handle, b"SDL_OpenAudioDevice\0")?,
                close_audio_device: resolve(handle, b"SDL_CloseAudioDevice\0")?,
                pause_audio_device: resolve(handle, b"SDL_PauseAudioDevice\0")?,
                queue_audio: resolve(handle, b"SDL_QueueAudio\0")?,
                clear_queued_audio: resolve(handle, b"SDL_ClearQueuedAudio\0")?,
                get_queued_audio_size: resolve(handle, b"SDL_GetQueuedAudioSize\0")?,
            };
            Ok(sdl)
        }
    }

    /// SDL's most recent error message.
    pub fn last_error(&self) -> String {
        // SAFETY: SDL_GetError returns a NUL-terminated string owned by SDL, valid
        // until the next SDL call on this thread. It is copied immediately.
        unsafe {
            let pointer = (self.get_error)();
            if pointer.is_null() {
                String::from("(SDL reported no message)")
            } else {
                CStr::from_ptr(pointer).to_string_lossy().into_owned()
            }
        }
    }

    /// Raw handle, exposed so the host can assert it only loads once.
    pub fn handle(&self) -> *mut std::ffi::c_void {
        self.handle
    }
}

/// `dlopen` flags used by the host. `RTLD_GLOBAL` matches how the Java glue loads SDL
/// so that a second `dlopen` returns the same handle rather than a new mapping.
const RTLD_NOW: c_int = 2;
const RTLD_GLOBAL: c_int = 0x100;

#[cfg(unix)]
mod dynamic {
    use std::ffi::c_void;
    use std::os::raw::{c_char, c_int};

    extern "C" {
        pub fn dlopen(filename: *const c_char, flag: c_int) -> *mut c_void;
        pub fn dlsym(handle: *mut c_void, symbol: *const c_char) -> *mut c_void;
        pub fn dlerror() -> *const c_char;
    }
}

/// Opens SDL2, trying the sonames Android and desktop Linux use.
fn open_library() -> Result<*mut std::ffi::c_void> {
    #[cfg(unix)]
    {
        use std::ffi::c_void;
        let candidates: [&[u8]; 3] = [b"libSDL2.so\0", b"libSDL2-2.0.so.0\0", b"libSDL2.so.0\0"];
        let mut last_message = String::from("no candidate soname was tried");
        for candidate in candidates {
            // SAFETY: the byte string is NUL-terminated and static.
            let handle = unsafe {
                dynamic::dlopen(candidate.as_ptr() as *const c_char, RTLD_NOW | RTLD_GLOBAL)
            };
            if !handle.is_null() {
                return Ok(handle as *mut c_void);
            }
            // SAFETY: dlerror returns a thread-local NUL-terminated message.
            last_message = unsafe {
                let error = dynamic::dlerror();
                if error.is_null() {
                    String::from("dlopen failed without a message")
                } else {
                    CStr::from_ptr(error).to_string_lossy().into_owned()
                }
            };
        }
        Err(EngineError::platform(format!(
            "SDL2 could not be opened ({}). This build expects libSDL2.so to ship with the APK.",
            last_message
        )))
    }
    #[cfg(not(unix))]
    {
        Err(EngineError::platform(
            "the Rust engines load SDL2 through dlopen, which this host does not provide",
        ))
    }
}

/// Resolves one symbol and refuses nulls.
unsafe fn resolve<T: Copy>(handle: *mut std::ffi::c_void, name: &[u8]) -> Result<T> {
    #[cfg(unix)]
    {
        let pointer = dynamic::dlsym(handle, name.as_ptr() as *const c_char);
        if pointer.is_null() {
            let printable = String::from_utf8_lossy(&name[..name.len().saturating_sub(1)]).into_owned();
            return Err(EngineError::platform(format!(
                "the bundled SDL2 is missing the symbol {} that this engine needs",
                printable
            )));
        }
        debug_assert_eq!(
            std::mem::size_of::<*mut std::ffi::c_void>(),
            std::mem::size_of::<T>(),
            "resolved pointers must be pointer-sized"
        );
        Ok(std::mem::transmute_copy::<*mut std::ffi::c_void, T>(&pointer))
    }
    #[cfg(not(unix))]
    {
        let _ = (handle, name);
        Err(EngineError::platform(
            "symbol lookup needs a dlopen-capable host",
        ))
    }
}

/// Builds a C string for SDL, rejecting interior NULs and over-long titles.
pub fn to_c_string(text: &str) -> Result<CString> {
    let cleaned: String = text
        .chars()
        .filter(|character| *character != '\0')
        .take(96)
        .collect();
    CString::new(cleaned)
        .map_err(|_| EngineError::platform("the window title could not be encoded for SDL"))
}

/// Reads the event type from a polled event buffer. Every `SDL_Event` variant starts
/// with the same `Uint32 type` field, so this is the one field the host can read
/// without mirroring the whole union.
#[inline]
pub fn event_type(buffer: &[u64; SDL_EVENT_BUFFER / 8]) -> u32 {
    // SAFETY: the buffer is at least four bytes and 8-byte aligned.
    unsafe { *(buffer.as_ptr() as *const u32) }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn audio_spec_layout_matches_sdl_header() {
        // `int freq; Uint16 format; Uint8 channels; Uint8 silence; Uint16 samples;
        // Uint16 padding; Uint32 size; SDL_AudioCallback callback; void *userdata;`
        // = 4 + 2 + 1 + 1 + 2 + 2 + 4 (+4 padding on 64-bit) + 8 + 8 = 32 bytes.
        assert_eq!(std::mem::size_of::<SdlAudioSpec>(), 32);
        let spec = SdlAudioSpec::desired();
        assert_eq!(spec.freq, 44_100);
        assert_eq!(spec.format, AUDIO_S16LSB);
        assert_eq!(spec.channels, 2);
        assert_eq!(spec.bytes_per_frame(), 4);
    }

    #[test]
    fn pixel_format_constant_matches_the_header() {
        // ABGR8888 on little-endian: Type PACKED32(6), Order ABGR(7), Layout 8888(6),
        // Bits 32, Bytes 4.
        assert_eq!(SDL_PIXELFORMAT_RGBA32, 0x1676_2004);
    }

    #[test]
    fn event_type_reads_the_first_four_bytes() {
        let mut buffer = [0u64; SDL_EVENT_BUFFER / 8];
        buffer[0] = SDL_QUIT as u64;
        assert_eq!(event_type(&buffer), SDL_QUIT);
        buffer[0] = (SDL_APP_DIDENTERFOREGROUND as u64) | (7u64 << 32);
        assert_eq!(event_type(&buffer), SDL_APP_DIDENTERFOREGROUND);
    }

    #[test]
    fn window_title_is_sanitised() {
        let title = to_c_string("THA 19 \0 bad title");
        assert!(title.is_ok());
        assert_eq!(title.unwrap().to_str().unwrap(), "THA 19  bad title");
        let long = to_c_string(&"x".repeat(400)).unwrap();
        assert_eq!(long.as_bytes().len(), 96);
    }

    #[test]
    fn scancodes_match_the_sdl_header() {
        use tha_core::input::scancode;
        assert_eq!(scancode::UP, 82);
        assert_eq!(scancode::DOWN, 81);
        assert_eq!(scancode::LEFT, 80);
        assert_eq!(scancode::RIGHT, 79);
        assert_eq!(scancode::Z, 29);
        assert_eq!(scancode::X, 27);
        assert_eq!(scancode::C, 6);
        assert_eq!(scancode::V, 25);
        assert_eq!(scancode::LEFT_SHIFT, 225);
        assert_eq!(scancode::ESCAPE, 41);
        assert_eq!(scancode::RETURN, 40);
    }
}

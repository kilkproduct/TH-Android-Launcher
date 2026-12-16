//! Android host for the launcher's independent Rust engines.
//!
//! The engines are linked into `libtha075.so`, `libtha19.so` and `libtha20.so`, each
//! of which is loaded by an Activity that extends this app's bundled SDL2
//! `SDLActivity` glue (`org.libsdl.app.sdl2`). SDL's Java layer creates the surface,
//! starts the game thread and calls the library's `SDL_main`; from there:
//!
//! 1. [`sdl::Sdl`] resolves the SDL2 entry points this host needs with
//!    `dlopen`/`dlsym`. Linking against `libSDL2.so` at build time would couple the
//!    Rust build to CMake's output directory, and Android's linker does not resolve
//!    an app library's undefined symbols against another app library, whereas
//!    `dlopen` returns the handle to the library the Activity has already loaded.
//! 2. [`host::run`] initialises video, audio and controllers, creates a fullscreen
//!    window, a streaming RGBA texture and a 44.1 kHz queued audio device.
//! 3. Each 60 Hz tick the host polls SDL, turns scancodes and controller state into
//!    [`tha_core::input::RawInput`], steps the game, blits its canvas and queues the
//!    mixer's PCM.
//!
//! Every SDL constant and struct layout used here was taken from the SDL2 headers at
//! the exact commit this app pins (`c98c4fbff6d8f3016a3ce6685bf8f43433c3efcc`); see
//! `docs/engines/ARCHITECTURE.md` for the evidence table.

pub mod art;
pub mod host;
pub mod music;
pub mod sdl;

pub use host::{run, HostConfig};

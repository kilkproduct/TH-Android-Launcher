package org.touhou.android

import androidx.compose.runtime.Immutable

@Immutable
internal data class CreditEntry(
    val title: String,
    val detail: String,
    val license: String,
    val url: String? = null,
)

/**
 * Complete attribution catalog displayed in Settings and verified by unit tests.
 */
internal object CreditsCatalog {
    const val PROJECT_NAME = "TH Android Launcher"
    const val PROJECT_REPO_LABEL = "github.com/kilkproduct/TH-Android-Launcher"
    const val PROJECT_REPO_URL = "https://github.com/kilkproduct/TH-Android-Launcher"

    val appCredits: List<CreditEntry> = listOf(
        CreditEntry(
            title = PROJECT_NAME,
            detail = "This app: native Android launcher, SAF importer, updater, and TH18 engine ($PROJECT_REPO_LABEL)",
            license = "GPL-3.0",
            url = PROJECT_REPO_URL,
        ),
    )

    val engineCredits: List<CreditEntry> = listOf(
        CreditEntry(
            title = "TH06: GensokyoClub/th06",
            detail = "Portable C++20 / SDL2 engine (Embodiment of Scarlet Devil)",
            license = "GPL-3.0",
            url = "https://github.com/GensokyoClub/th06",
        ),
        CreditEntry(
            title = "TH07: some100/th07",
            detail = "Portable C++17 / SDL3 engine (Perfect Cherry Blossom)",
            license = "CC0-1.0",
            url = "https://github.com/some100/th07",
        ),
        CreditEntry(
            title = "TH07.5: saekaze/th075-switch",
            detail = "Portable C++ / SDL2 + OpenGL ES 3 port (Immaterial and Missing Power)",
            license = "CC0-1.0",
            url = "https://github.com/saekaze/th075-switch",
        ),
        CreditEntry(
            title = "TH08: kauri-off/th08-rs",
            detail = "Clean-room Rust / wgpu engine (Imperishable Night)",
            license = "GPL-3.0-or-later",
            url = "https://github.com/kauri-off/th08-rs",
        ),
        CreditEntry(
            title = "TH09.5: N0zoM1z0/th095",
            detail = "Exact source reconstruction of Shoot the Bullet with an SDL2 / OpenGL ES Android port",
            license = "MIT",
            url = "https://github.com/N0zoM1z0/th095",
        ),
        CreditEntry(
            title = "TH09.5 backend: N0zoM1z0/th08",
            detail = "Legacy-OpenGL / SDL2 d3d8 compatibility layer used by the TH09.5 engine",
            license = "MIT",
            url = "https://github.com/N0zoM1z0/th08",
        ),
        CreditEntry(
            title = "TH09: Ritosa2333/th09",
            detail = "Portable C++17 / SDL3 engine (@SteinsGateON, KSS codec reference)",
            license = "MIT",
            url = "https://github.com/Ritosa2333/th09",
        ),
        CreditEntry(
            title = "TH10: saekaze/th10-switch & Ritosa2333/th10",
            detail = "Portable C++17 / SDL2 engine (Mountain of Faith)",
            license = "CC0-1.0 / MIT",
            url = "https://github.com/saekaze/th10-switch",
        ),
        CreditEntry(
            title = "TH10 Core: Ritosa2333/th10",
            detail = "Upstream TH10 C++17 gameplay reconstruction",
            license = "MIT",
            url = "https://github.com/Ritosa2333/th10",
        ),
        CreditEntry(
            title = "TH11: saekaze/th11-switch & Ritosa2333/th11",
            detail = "Portable C++17 / SDL2 engine (Subterranean Animism)",
            license = "CC0-1.0 / MIT",
            url = "https://github.com/saekaze/th11-switch",
        ),
        CreditEntry(
            title = "TH11 Core: Ritosa2333/th11",
            detail = "Upstream TH11 C++17 gameplay reconstruction",
            license = "MIT",
            url = "https://github.com/Ritosa2333/th11",
        ),
        CreditEntry(
            title = "TH12: saekaze/th12-switch",
            detail = "Portable C++20 / SDL2 engine (Tweet-META & Ritosa2333 core)",
            license = "CC0-1.0 / MIT",
            url = "https://github.com/saekaze/th12-switch",
        ),
        CreditEntry(
            title = "TH13, TH14, TH16, TH19: Ritosa2333/eagler-touhou",
            detail = "Portable C++17 / SDL3 engines (TH13 core by AgentMystia & YomotsuHisami)",
            license = "MIT",
            url = "https://github.com/Ritosa2333/eagler-touhou",
        ),
        CreditEntry(
            title = "TH15: saekaze/th15-switch",
            detail = "Portable C++17 / SDL2 engine (Legacy of Lunatic Kingdom)",
            license = "CC0-1.0 / MIT",
            url = "https://github.com/saekaze/th15-switch",
        ),
        CreditEntry(
            title = "TH17: saekaze/th17-switch",
            detail = "Portable C++17 / SDL2 engine with eagler-touhou TH17 runtime",
            license = "CC0-1.0 / MIT",
            url = "https://github.com/saekaze/th17-switch",
        ),
        CreditEntry(
            title = "TH18: TH-Android-Launcher Native Engine",
            detail = "Clean-room C++17 / SDL3 / GLES3 engine (Unconnected Marketeers)",
            license = "GPL-3.0",
            url = PROJECT_REPO_URL,
        ),
        CreditEntry(
            title = "TH20: saekaze/th20-switch",
            detail = "wasm2c + C++17 / SDL2 engine with eagler-touhou TH20 runtime",
            license = "CC0-1.0 / MIT",
            url = "https://github.com/saekaze/th20-switch",
        ),
    )

    val libraryCredits: List<CreditEntry> = listOf(
        CreditEntry(
            title = "SDL2 & SDL3 (SDL, SDL_image, SDL_ttf)",
            detail = "Simple DirectMedia Layer windowing, input, and rendering",
            license = "zlib",
            url = "https://github.com/libsdl-org/SDL",
        ),
        CreditEntry(
            title = "FreeType",
            detail = "Font rasterization used across SDL_ttf and native engines",
            license = "FTL / GPL-2.0+",
            url = "https://github.com/freetype/freetype",
        ),
        CreditEntry(
            title = "miniaudio",
            detail = "Cross-platform Android AAudio / OpenSL ES audio playback by David Reid",
            license = "MIT-0 / Public Domain",
            url = "https://github.com/mackron/miniaudio",
        ),
        CreditEntry(
            title = "stb (stb_image & stb_vorbis)",
            detail = "Image and Ogg Vorbis decoding by Sean Barrett",
            license = "MIT / Public Domain",
            url = "https://github.com/nothings/stb",
        ),
        CreditEntry(
            title = "Berkeley SoftFloat 3e",
            detail = "IEEE 754 floating-point emulation used by TH10 (John R. Hauser)",
            license = "BSD-3-Clause",
            url = "https://github.com/ucb-bar/berkeley-softfloat-3",
        ),
        CreditEntry(
            title = "libdeflate & zlib",
            detail = "Archive decompression used by TH20 (Eric Biggers; Gailly & Adler)",
            license = "MIT / zlib",
            url = "https://github.com/ebiggers/libdeflate",
        ),
        CreditEntry(
            title = "WABT (wasm2c) & LLVM libc++abi",
            detail = "WebAssembly-to-C runtime toolchain used by TH20",
            license = "Apache-2.0",
            url = "https://github.com/WebAssembly/wabt",
        ),
        CreditEntry(
            title = "wgpu, winit & cpal (Rust)",
            detail = "GPU, windowing, and audio crates used by TH08",
            license = "MIT / Apache-2.0",
            url = "https://github.com/gfx-rs/wgpu",
        ),
        CreditEntry(
            title = "M PLUS 1p Font",
            detail = "Bundled open-source Japanese typeface (The M+ Project Authors)",
            license = "SIL OFL 1.1",
            url = "https://github.com/coz-m/MPLUS_FONTS",
        ),
        CreditEntry(
            title = "Touhou Patch Center (thpatch)",
            detail = "Optional on-demand English translation patches (never bundled)",
            license = "CC BY-SA 4.0",
            url = "https://www.thpatch.net",
        ),
        CreditEntry(
            title = "Team Shanghai Alice (ZUN)",
            detail = "Original Touhou Project games (TH06-TH20) and official cover artwork. Users import their own game files.",
            license = "Proprietary (user-owned)",
            url = null,
        ),
    )

    val all: List<CreditEntry> = appCredits + engineCredits + libraryCredits
}

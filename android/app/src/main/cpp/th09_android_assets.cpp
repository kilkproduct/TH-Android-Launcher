#include "Assets.hpp"
#include "th09_android_paths.hpp"

#include <algorithm>
#include <cstring>

namespace th09::sdl {

bool read_file(const char* path, std::vector<u8>& output) {
    if (!path || !*path) {
        return false;
    }
    auto* io = SDL_IOFromFile(path, "rb");
    if (!io) {
        return false;
    }
    const auto size = SDL_GetIOSize(io);
    if (size < 0 || size > 64 * 1024 * 1024) {
        SDL_CloseIO(io);
        return false;
    }
    output.resize(size_t(size));
    const bool ok = !size || SDL_ReadIO(io, output.data(), size_t(size)) == size_t(size);
    SDL_CloseIO(io);
    return ok;
}

bool Assets::read(u32 offset, u8* output, u32 count) {
    return file &&
           SDL_SeekIO(file, offset, SDL_IO_SEEK_SET) >= 0 &&
           SDL_ReadIO(file, output, count) == count;
}

bool Assets::open(const char* path) {
    if (file) {
        SDL_CloseIO(file);
        file = nullptr;
    }
    cache.clear();
    cached = 0;
    cancel_prepare();
    error.clear();

    const std::string resolved = (path && path[0] == '/' && std::strcmp(path, "/th09.dat") != 0)
        ? std::string(path)
        : th09::android::data_path("th09.dat");

    file = SDL_IOFromFile(resolved.c_str(), "rb");
    if (!file) {
        error = "Missing TH09 data archive (" + resolved + "): " + SDL_GetError();
        return false;
    }
    const auto size = SDL_GetIOSize(file);
    if (size <= 0 || size > 0x7fffffff) {
        error = "Invalid TH09 data archive size";
        SDL_CloseIO(file);
        file = nullptr;
        return false;
    }
    length = u32(size);
    if (!archive.open_index(*this)) {
        error = archive.error.empty() ? "Invalid TH09 PBGZ archive index" : archive.error;
        SDL_CloseIO(file);
        file = nullptr;
        return false;
    }
    return true;
}

void Assets::cancel_prepare() {
    prepared_name.clear();
    packed_bytes.clear();
    prepared_bytes.clear();
    decoder.reset();
    prepared_ready = false;
}

i32 Assets::prepare(const char* name) {
    if (!name || !*name) {
        return -1;
    }
    if (cache.count(name)) {
        return 1;
    }
    if (prepared_name != name) {
        cancel_prepare();
        const auto* entry = archive.find(name);
        if (!entry) {
            return -1;
        }
        if (!archive.read_packed(*this, *entry, packed_bytes)) {
            error = archive.error;
            return -1;
        }
        prepared_name = name;
        prepared_bytes.assign(entry->size, 0);
        decoder = std::make_unique<LzssStream>(packed_bytes.data(), u32(packed_bytes.size()));
    }
    if (!prepared_ready && decoder) {
        prepared_ready = decoder->step(prepared_bytes.data(), u32(prepared_bytes.size()), 65536);
        if (prepared_ready) {
            packed_bytes.clear();
            decoder.reset();
        }
    }
    return prepared_ready ? 1 : 0;
}

bool Assets::read(const char* name, std::vector<u8>& output) {
    if (!name || !*name) {
        return false;
    }
    // Check optional loose-file patch overlay (`<dataDir>/thpatch/<name>`) first.
    if (std::strstr(name, "..") == nullptr && std::strchr(name, '\\') == nullptr) {
        const std::string overlay = th09::android::data_path((std::string("thpatch/") + name).c_str());
        if (read_file(overlay.c_str(), output)) {
            return true;
        }
    }
    const auto it = cache.find(name);
    if (it != cache.end()) {
        output = it->second;
        return true;
    }
    if (prepared_name == name && prepared_ready) {
        output = std::move(prepared_bytes);
        cancel_prepare();
    } else if (!archive.read(*this, name, output)) {
        error = archive.error;
        return false;
    }
    if (output.size() <= 4 * 1024 * 1024) {
        if (cached + output.size() > 24 * 1024 * 1024) {
            cache.clear();
            cached = 0;
        }
        cached += u32(output.size());
        cache[name] = output;
    }
    return true;
}

} // namespace th09::sdl

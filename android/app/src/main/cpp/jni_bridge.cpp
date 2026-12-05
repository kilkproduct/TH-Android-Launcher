#include "pbg3_validator.hpp"
#include "th06_android_crash.hpp"
#include "th06_android_storage_extra.hpp"
#include "android_move_vector.hpp"
#include "pbg4_validator.hpp"
#include "pbgz_validator.hpp"
#include "th09_archive_validator.hpp"
#include "th10_archive_validator.hpp"
#include "th11_archive_validator.hpp"
#include "th12_archive_validator.hpp"
#include "tha1_archive.hpp"
#include <string>
#include <jni.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <cstdint>
#include <limits>
#include <vector>

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Pbg3Native_hasVersionEntry(JNIEnv* env, jobject, jstring path) {
    if (path == nullptr) return JNI_FALSE;
    const char* utf=env->GetStringUTFChars(path,nullptr);
    if (utf == nullptr) return JNI_FALSE;
    const int fd=open(utf,O_RDONLY|O_CLOEXEC);
    env->ReleaseStringUTFChars(path,utf);
    if (fd < 0) return JNI_FALSE;
    struct stat info{};
    if (fstat(fd,&info) != 0 || info.st_size <= 0 ||
        static_cast<std::uint64_t>(info.st_size) > 512ULL*1024ULL*1024ULL ||
        static_cast<std::uint64_t>(info.st_size) > std::numeric_limits<std::size_t>::max()) {
        close(fd);
        return JNI_FALSE;
    }
    const auto length=static_cast<std::size_t>(info.st_size);
    void* mapping=mmap(nullptr,length,PROT_READ,MAP_PRIVATE,fd,0);
    close(fd);
    if (mapping == MAP_FAILED) return JNI_FALSE;
    const bool valid=th06::importcheck::has_game_version_archive(
        static_cast<const std::uint8_t*>(mapping),length,"ver0102.dat");
    munmap(mapping,length);
    return valid ? JNI_TRUE : JNI_FALSE;
}

// Reads a PBG3 archive's index and returns the entry names, so the importer can
// tell which role an archive fills from its contents instead of from its file
// name. A real install has files called th06c_CM.DAT, 紅魔郷IN.DAT and TOLOL_TL.DAT;
// trusting the name means a mis-named copy is refused, and a rename silently
// shifts which archive a role loads. Returns an empty array when the file is not
// a readable PBG3 archive (or is larger than the bounded read).
extern "C" JNIEXPORT jobjectArray JNICALL
Java_org_touhou_android_Pbg3Native_indexEntryNames(JNIEnv* env, jobject, jstring path) {
    jclass stringClass = env->FindClass("java/lang/String");
    jobjectArray empty = env->NewObjectArray(0, stringClass, nullptr);
    if (path == nullptr) return empty;
    const char* utf = env->GetStringUTFChars(path, nullptr);
    if (utf == nullptr) return empty;
    const int fd = open(utf, O_RDONLY | O_CLOEXEC);
    env->ReleaseStringUTFChars(path, utf);
    if (fd < 0) return empty;
    struct stat info{};
    if (fstat(fd, &info) != 0 || info.st_size <= 0 ||
        static_cast<std::uint64_t>(info.st_size) > 512ULL * 1024ULL * 1024ULL ||
        static_cast<std::uint64_t>(info.st_size) > std::numeric_limits<std::size_t>::max()) {
        close(fd);
        return empty;
    }
    const auto length = static_cast<std::size_t>(info.st_size);
    void* mapping = mmap(nullptr, length, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (mapping == MAP_FAILED) return empty;

    std::vector<th06::importcheck::ArchiveEntry> entries;
    const bool parsed = th06::importcheck::read_archive_entries(
        static_cast<const std::uint8_t*>(mapping), length, entries);
    munmap(mapping, length);
    if (!parsed) return empty;

    jobjectArray names = env->NewObjectArray(static_cast<jsize>(entries.size()), stringClass, nullptr);
    for (std::size_t i = 0; i < entries.size(); ++i) {
        jstring name = env->NewStringUTF(entries[i].name.c_str());
        env->SetObjectArrayElement(names, static_cast<jsize>(i), name);
        env->DeleteLocalRef(name);
    }
    return names;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th07Native_hasSupportedGameVersion(JNIEnv* env, jobject, jstring path) {
    if (path == nullptr) return JNI_FALSE;
    const char* utf = env->GetStringUTFChars(path, nullptr);
    if (utf == nullptr) return JNI_FALSE;
    const int fd = open(utf, O_RDONLY | O_CLOEXEC);
    env->ReleaseStringUTFChars(path, utf);
    if (fd < 0) return JNI_FALSE;
    struct stat info{};
    constexpr std::uint64_t maxArchive = 1024ULL * 1024ULL * 1024ULL;
    if (fstat(fd, &info) != 0 || info.st_size <= 0 ||
        static_cast<std::uint64_t>(info.st_size) > maxArchive ||
        static_cast<std::uint64_t>(info.st_size) > std::numeric_limits<std::size_t>::max()) {
        close(fd);
        return JNI_FALSE;
    }
    const auto length = static_cast<std::size_t>(info.st_size);
    void* mapping = mmap(nullptr, length, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (mapping == MAP_FAILED) return JNI_FALSE;
    const bool valid = th07::importcheck::has_supported_game_version(
        static_cast<const std::uint8_t*>(mapping), length);
    munmap(mapping, length);
    return valid ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th08Native_isValidContentArchive(JNIEnv* env, jobject, jstring path) {
    if (path == nullptr) return JNI_FALSE;
    const char* utf = env->GetStringUTFChars(path, nullptr);
    if (utf == nullptr) return JNI_FALSE;
    const int fd = open(utf, O_RDONLY | O_CLOEXEC);
    env->ReleaseStringUTFChars(path, utf);
    if (fd < 0) return JNI_FALSE;
    struct stat info{};
    constexpr std::uint64_t maxArchive = 1024ULL * 1024ULL * 1024ULL;
    if (fstat(fd, &info) != 0 || info.st_size <= 0 ||
        static_cast<std::uint64_t>(info.st_size) > maxArchive ||
        static_cast<std::uint64_t>(info.st_size) > std::numeric_limits<std::size_t>::max()) {
        close(fd);
        return JNI_FALSE;
    }
    const auto length = static_cast<std::size_t>(info.st_size);
    void* mapping = mmap(nullptr, length, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (mapping == MAP_FAILED) return JNI_FALSE;
    const bool valid = th08::importcheck::is_valid_content_archive(
        static_cast<const std::uint8_t*>(mapping), length);
    munmap(mapping, length);
    return valid ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th08Native_isValidBgmArchive(JNIEnv* env, jobject, jstring path) {
    if (path == nullptr) return JNI_FALSE;
    const char* utf = env->GetStringUTFChars(path, nullptr);
    if (utf == nullptr) return JNI_FALSE;
    const int fd = open(utf, O_RDONLY | O_CLOEXEC);
    env->ReleaseStringUTFChars(path, utf);
    if (fd < 0) return JNI_FALSE;
    struct stat info{};
    if (fstat(fd, &info) != 0 || info.st_size < 16) {
        close(fd);
        return JNI_FALSE;
    }
    std::uint8_t header[32]{};
    const ssize_t n = read(fd, header, sizeof(header));
    close(fd);
    if (n < 16) return JNI_FALSE;
    const bool valid = th08::importcheck::is_valid_bgm_header(
        header,
        static_cast<std::size_t>(n),
        static_cast<std::uint64_t>(info.st_size));
    return valid ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th09Native_isValidContentArchive(JNIEnv* env, jobject, jstring path) {
    if (path == nullptr) return JNI_FALSE;
    const char* utf = env->GetStringUTFChars(path, nullptr);
    if (utf == nullptr) return JNI_FALSE;
    const int fd = open(utf, O_RDONLY | O_CLOEXEC);
    env->ReleaseStringUTFChars(path, utf);
    if (fd < 0) return JNI_FALSE;
    struct stat info{};
    constexpr std::uint64_t maxArchive = 1024ULL * 1024ULL * 1024ULL;
    if (fstat(fd, &info) != 0 || info.st_size <= 0 ||
        static_cast<std::uint64_t>(info.st_size) > maxArchive ||
        static_cast<std::uint64_t>(info.st_size) > std::numeric_limits<std::size_t>::max()) {
        close(fd);
        return JNI_FALSE;
    }
    const auto length = static_cast<std::size_t>(info.st_size);
    void* mapping = mmap(nullptr, length, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (mapping == MAP_FAILED) return JNI_FALSE;
    const bool valid = th09::importcheck::is_valid_pbgz_content(
        static_cast<const std::uint8_t*>(mapping), length);
    munmap(mapping, length);
    return valid ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th09Native_isValidBgmArchive(JNIEnv* env, jobject, jstring path) {
    if (path == nullptr) return JNI_FALSE;
    const char* utf = env->GetStringUTFChars(path, nullptr);
    if (utf == nullptr) return JNI_FALSE;
    const int fd = open(utf, O_RDONLY | O_CLOEXEC);
    env->ReleaseStringUTFChars(path, utf);
    if (fd < 0) return JNI_FALSE;
    struct stat info{};
    if (fstat(fd, &info) != 0 || info.st_size <= 16) {
        close(fd);
        return JNI_FALSE;
    }
    std::uint8_t header[16]{};
    const ssize_t n = read(fd, header, sizeof(header));
    close(fd);
    if (n < 16) return JNI_FALSE;
    const bool valid = th09::importcheck::is_valid_bgm_header(
        header,
        static_cast<std::size_t>(n),
        static_cast<std::uint64_t>(info.st_size));
    return valid ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th10Native_isValidContentArchive(JNIEnv* env, jobject, jstring path) {
    if (path == nullptr) return JNI_FALSE;
    const char* utf = env->GetStringUTFChars(path, nullptr);
    if (utf == nullptr) return JNI_FALSE;
    const int fd = open(utf, O_RDONLY | O_CLOEXEC);
    env->ReleaseStringUTFChars(path, utf);
    if (fd < 0) return JNI_FALSE;
    struct stat info{};
    constexpr std::uint64_t maxArchive = 1024ULL * 1024ULL * 1024ULL;
    if (fstat(fd, &info) != 0 || info.st_size <= 0 ||
        static_cast<std::uint64_t>(info.st_size) > maxArchive ||
        static_cast<std::uint64_t>(info.st_size) > std::numeric_limits<std::size_t>::max()) {
        close(fd);
        return JNI_FALSE;
    }
    const auto length = static_cast<std::size_t>(info.st_size);
    void* mapping = mmap(nullptr, length, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (mapping == MAP_FAILED) return JNI_FALSE;
    const bool valid = th10::importcheck::is_valid_tha1_content(
        static_cast<const std::uint8_t*>(mapping), length);
    munmap(mapping, length);
    return valid ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th10Native_isValidBgmArchive(JNIEnv* env, jobject, jstring path) {
    if (path == nullptr) return JNI_FALSE;
    const char* utf = env->GetStringUTFChars(path, nullptr);
    if (utf == nullptr) return JNI_FALSE;
    const int fd = open(utf, O_RDONLY | O_CLOEXEC);
    env->ReleaseStringUTFChars(path, utf);
    if (fd < 0) return JNI_FALSE;
    struct stat info{};
    if (fstat(fd, &info) != 0 || info.st_size <= 16) {
        close(fd);
        return JNI_FALSE;
    }
    std::uint8_t header[16]{};
    const ssize_t n = read(fd, header, sizeof(header));
    close(fd);
    if (n < 16) return JNI_FALSE;
    const bool valid = th10::importcheck::is_valid_bgm_header(
        header,
        static_cast<std::size_t>(n),
        static_cast<std::uint64_t>(info.st_size));
    return valid ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th11Native_isValidContentArchive(JNIEnv* env, jobject, jstring path) {
    if (path == nullptr) return JNI_FALSE;
    const char* utf = env->GetStringUTFChars(path, nullptr);
    if (utf == nullptr) return JNI_FALSE;
    const int fd = open(utf, O_RDONLY | O_CLOEXEC);
    env->ReleaseStringUTFChars(path, utf);
    if (fd < 0) return JNI_FALSE;
    struct stat info{};
    constexpr std::uint64_t maxArchive = 1024ULL * 1024ULL * 1024ULL;
    if (fstat(fd, &info) != 0 || info.st_size <= 0 ||
        static_cast<std::uint64_t>(info.st_size) > maxArchive ||
        static_cast<std::uint64_t>(info.st_size) > std::numeric_limits<std::size_t>::max()) {
        close(fd);
        return JNI_FALSE;
    }
    const auto length = static_cast<std::size_t>(info.st_size);
    void* mapping = mmap(nullptr, length, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (mapping == MAP_FAILED) return JNI_FALSE;
    const bool valid = th11::importcheck::is_valid_tha1_content(
        static_cast<const std::uint8_t*>(mapping), length);
    munmap(mapping, length);
    return valid ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th11Native_isValidBgmArchive(JNIEnv* env, jobject, jstring path) {
    if (path == nullptr) return JNI_FALSE;
    const char* utf = env->GetStringUTFChars(path, nullptr);
    if (utf == nullptr) return JNI_FALSE;
    const int fd = open(utf, O_RDONLY | O_CLOEXEC);
    env->ReleaseStringUTFChars(path, utf);
    if (fd < 0) return JNI_FALSE;
    struct stat info{};
    if (fstat(fd, &info) != 0 || info.st_size <= 16) {
        close(fd);
        return JNI_FALSE;
    }
    std::uint8_t header[16]{};
    const ssize_t n = read(fd, header, sizeof(header));
    close(fd);
    if (n < 16) return JNI_FALSE;
    const bool valid = th11::importcheck::is_valid_bgm_header(
        header,
        static_cast<std::size_t>(n),
        static_cast<std::uint64_t>(info.st_size));
    return valid ? JNI_TRUE : JNI_FALSE;
}

// Points the TH06 engine's storage adapter at the imported data root and the
// private save root. Declared in org.touhou.android.Th06Native.
extern "C" void th06_android_storage_set_paths(const char* dataRoot, const char* saveRoot);
extern "C" const char* th06_android_storage_failure(void);

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th06Native_setStoragePaths(JNIEnv* env, jobject, jstring dataRoot, jstring saveRoot) {
    std::string data;
    std::string save;
    if (dataRoot != nullptr) {
        const char* utf = env->GetStringUTFChars(dataRoot, nullptr);
        if (utf != nullptr) {
            data = utf;
            env->ReleaseStringUTFChars(dataRoot, utf);
        }
    }
    if (saveRoot != nullptr) {
        const char* utf = env->GetStringUTFChars(saveRoot, nullptr);
        if (utf != nullptr) {
            save = utf;
            env->ReleaseStringUTFChars(saveRoot, utf);
        }
    }
    th06_android_storage_set_paths(data.c_str(), save.c_str());
    // A crash is only explainable if the handler was installed before the engine
    // started, so this is the first thing the launch does with the save root.
    th06_android_crash_install(save.c_str());
}

// Marks the start of a session, so a native crash is attributed to this launch
// rather than to a later one. Declared in org.touhou.android.Th06Native.
extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th06Native_beginSession(JNIEnv*, jobject) {
    th06_android_crash_begin_session(nullptr);
}

// Marks the session as ended, so the absence of a crash note is not read as one.
// Declared in org.touhou.android.Th06Native.
extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th06Native_endSession(JNIEnv*, jobject) {
    th06_android_crash_end_session();
}

// Records that the player has touched the screen. Declared in
// org.touhou.android.Th06Native and called by the on-screen board on the first
// finger down. The engine's title screen skips its twelve-second attract demo once
// this is set; without it a player reading the menu looked idle and the demo took
// the screen away from them.
extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th06Native_noteTouch(JNIEnv*, jobject) {
    android_move_vector_note_touch();
}

// The direction the on-screen stick is asking the player to walk in.
//
// Two floats: x to the right, y down, length the fraction of the game's own top speed.
// The engine's button model can only say eight directions, so this is how a phone gets
// "a little to the left". An empty array stops the player, which is also what a
// released stick sends.
extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th06Native_setTouchVector(JNIEnv* env, jobject, jfloat x, jfloat y) {
    (void)env;
    android_move_vector_set(x, y);
}

// True while TH06's in-game pause or retry menu is active, so TouchBoardView can
// switch from continuous analog dodging to crisp vertical option scrolling.
extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th06Native_isInPauseMenu(JNIEnv*, jobject) {
    return th06_android_in_pause_menu() != 0 ? JNI_TRUE : JNI_FALSE;
}

// The engine's own fatal message for this launch, or an empty string.
// Declared in org.touhou.android.Th06Native. Covers the failures that are not a
// missing file -- no usable GL context, a corrupt config, the font failing to
// open -- which otherwise close the activity with nothing on screen.
extern "C" JNIEXPORT jstring JNICALL
Java_org_touhou_android_Th06Native_lastFatalMessage(JNIEnv* env, jobject) {
    const char* message = th06_android_fatal_message();
    return env->NewStringUTF(message != nullptr ? message : "");
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th12Native_isValidContentArchive(JNIEnv* env, jobject, jstring path) {
    if (path == nullptr) return JNI_FALSE;
    const char* utf = env->GetStringUTFChars(path, nullptr);
    if (utf == nullptr) return JNI_FALSE;
    const std::string file_path(utf);
    env->ReleaseStringUTFChars(path, utf);
    return th12_validation::is_valid_content_archive(file_path) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th12Native_isValidExecutable(JNIEnv* env, jobject, jstring path) {
    if (path == nullptr) return JNI_FALSE;
    const char* utf = env->GetStringUTFChars(path, nullptr);
    if (utf == nullptr) return JNI_FALSE;
    const std::string file_path(utf);
    env->ReleaseStringUTFChars(path, utf);
    return th12_validation::is_valid_executable(file_path) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th12Native_isValidBgmArchive(JNIEnv* env, jobject, jstring path) {
    if (path == nullptr) return JNI_FALSE;
    const char* utf = env->GetStringUTFChars(path, nullptr);
    if (utf == nullptr) return JNI_FALSE;
    const std::string file_path(utf);
    env->ReleaseStringUTFChars(path, utf);
    return th12_validation::is_valid_bgm_archive(file_path) ? JNI_TRUE : JNI_FALSE;
}

namespace {

jboolean validate_tha1_content_jni(JNIEnv* env, jstring path, int game_number) {
    if (path == nullptr) return JNI_FALSE;
    const char* utf = env->GetStringUTFChars(path, nullptr);
    if (utf == nullptr) return JNI_FALSE;
    const int fd = open(utf, O_RDONLY | O_CLOEXEC);
    env->ReleaseStringUTFChars(path, utf);
    if (fd < 0) return JNI_FALSE;
    struct stat info{};
    constexpr std::uint64_t maxArchive = 2048ULL * 1024ULL * 1024ULL;
    if (fstat(fd, &info) != 0 || !S_ISREG(info.st_mode) || info.st_size <= 0 ||
        static_cast<std::uint64_t>(info.st_size) > maxArchive ||
        static_cast<std::uint64_t>(info.st_size) > std::numeric_limits<std::size_t>::max()) {
        close(fd);
        return JNI_FALSE;
    }
    const auto length = static_cast<std::size_t>(info.st_size);
    void* mapping = mmap(nullptr, length, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (mapping == MAP_FAILED) return JNI_FALSE;
    const bool valid = touhou::tha1::is_valid_content_archive(
        static_cast<const std::uint8_t*>(mapping), length, game_number);
    munmap(mapping, length);
    return valid ? JNI_TRUE : JNI_FALSE;
}

jboolean validate_tha1_bgm_jni(JNIEnv* env, jstring path) {
    if (path == nullptr) return JNI_FALSE;
    const char* utf = env->GetStringUTFChars(path, nullptr);
    if (utf == nullptr) return JNI_FALSE;
    const int fd = open(utf, O_RDONLY | O_CLOEXEC);
    env->ReleaseStringUTFChars(path, utf);
    if (fd < 0) return JNI_FALSE;
    struct stat info{};
    if (fstat(fd, &info) != 0 || !S_ISREG(info.st_mode) || info.st_size <= 16) {
        close(fd);
        return JNI_FALSE;
    }
    std::uint8_t header[16]{};
    const ssize_t n = read(fd, header, sizeof(header));
    close(fd);
    if (n < 16) return JNI_FALSE;
    const bool valid = touhou::tha1::is_valid_bgm_header(
        header,
        static_cast<std::size_t>(n),
        static_cast<std::uint64_t>(info.st_size));
    return valid ? JNI_TRUE : JNI_FALSE;
}

} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th13Native_isValidContentArchive(JNIEnv* env, jobject, jstring path) {
    return validate_tha1_content_jni(env, path, 13);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th13Native_isValidBgmArchive(JNIEnv* env, jobject, jstring path) {
    return validate_tha1_bgm_jni(env, path);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th14Native_isValidContentArchive(JNIEnv* env, jobject, jstring path) {
    return validate_tha1_content_jni(env, path, 14);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th14Native_isValidBgmArchive(JNIEnv* env, jobject, jstring path) {
    return validate_tha1_bgm_jni(env, path);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th15Native_isValidContentArchive(JNIEnv* env, jobject, jstring path) {
    return validate_tha1_content_jni(env, path, 15);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th15Native_isValidBgmArchive(JNIEnv* env, jobject, jstring path) {
    return validate_tha1_bgm_jni(env, path);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th16Native_isValidContentArchive(JNIEnv* env, jobject, jstring path) {
    return validate_tha1_content_jni(env, path, 16);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th16Native_isValidBgmArchive(JNIEnv* env, jobject, jstring path) {
    return validate_tha1_bgm_jni(env, path);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th17Native_isValidContentArchive(JNIEnv* env, jobject, jstring path) {
    return validate_tha1_content_jni(env, path, 17);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th17Native_isValidBgmArchive(JNIEnv* env, jobject, jstring path) {
    return validate_tha1_bgm_jni(env, path);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th18Native_isValidContentArchive(JNIEnv* env, jobject, jstring path) {
    return validate_tha1_content_jni(env, path, 18);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th18Native_isValidBgmArchive(JNIEnv* env, jobject, jstring path) {
    return validate_tha1_bgm_jni(env, path);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th19Native_isValidContentArchive(JNIEnv* env, jobject, jstring path) {
    return validate_tha1_content_jni(env, path, 19);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th19Native_isValidBgmArchive(JNIEnv* env, jobject, jstring path) {
    return validate_tha1_bgm_jni(env, path);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th20Native_isValidContentArchive(JNIEnv* env, jobject, jstring path) {
    return validate_tha1_content_jni(env, path, 20);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th20Native_isValidBgmArchive(JNIEnv* env, jobject, jstring path) {
    return validate_tha1_bgm_jni(env, path);
}

// The first required game file that failed to open, or an empty string.
// Declared in org.touhou.android.Th06Native. The launcher shows this instead of
// letting a failed startup look like the app closing itself.
extern "C" JNIEXPORT jstring JNICALL
Java_org_touhou_android_Th06Native_lastLaunchFailure(JNIEnv* env, jobject) {
    const char* failure = th06_android_storage_failure();
    return env->NewStringUTF(failure != nullptr ? failure : "");
}

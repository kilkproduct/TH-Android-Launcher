#include "pbg3_validator.hpp"
#include "pbg4_validator.hpp"
#include <jni.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <cstdint>
#include <limits>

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

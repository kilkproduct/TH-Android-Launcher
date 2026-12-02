// Reports a native crash that would otherwise look like the app closing itself.
//
// The engine is a Windows program: it dereferences raw pointers and assumes its
// data is well-formed. When it dies on Android the process is gone before
// Android can run the activity's onDestroy, so a failed launch is indistinguishable
// from a successful one that the player backed out of. That is exactly the
// complaint this addresses: "Play just exits".
//
// So a signal handler records what happened, in a form the launcher can read on
// the next start:
//  - a one-line reason, in the same private save directory ("<name>.crash.txt"),
//    so it can be shown without reading a file the player would never find;
//  - a marker that says a session was starting, so a crash in a *later* session
//    is not attributed to this one.
//
// Everything the handler touches is async-signal-safe: write(2) on a descriptor
// opened before the crash, and fixed-size buffers that are never freed. No
// allocation, no stdio, no locks -- a handler that is not safe here would deadlock
// and turn a crash into a hang.

#include "th06_android_crash.hpp"

#include <cerrno>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <signal.h>
#include <unistd.h>

namespace {

/**
 * A path that is already resolved, because the handler cannot allocate or call
 * anything that might. 256 bytes is PATH_MAX-adjacent on Android and this is only
 * ever the app's private directory.
 */
char g_crashPath[256] = {0};
char g_sessionPath[256] = {0};

void writeAll(int fd, const char* text, size_t length)
{
    while (length > 0)
    {
        const ssize_t written = write(fd, text, length);
        if (written <= 0)
        {
            if (errno == EINTR)
            {
                continue;
            }
            return;
        }
        text += written;
        length -= static_cast<size_t>(written);
    }
}

/** Decimal form of a signal number, without printf. */
void appendSignalName(int signalNumber, char* out, size_t size)
{
    const char* name = "signal";
    switch (signalNumber)
    {
    case SIGSEGV:
        name = "SIGSEGV";
        break;
    case SIGBUS:
        name = "SIGBUS";
        break;
    case SIGILL:
        name = "SIGILL";
        break;
    case SIGFPE:
        name = "SIGFPE";
        break;
    case SIGABRT:
        name = "SIGABRT";
        break;
    default:
        break;
    }
    (void)size;
    std::strncpy(out, name, size - 1);
    out[size - 1] = '\0';
}

void crashHandler(int signalNumber, siginfo_t* info, void* context)
{
    (void)context;

    char reason[160];
    char signalName[16];
    appendSignalName(signalNumber, signalName, sizeof(signalName));

    // "<signal> at <address>" is the most useful thing a player can be shown:
    // a NULL address points at a missing file or an unset pointer, a small
    // offset at a partly loaded structure, anything else at a wild pointer.
    const char* address = "unknown address";
    char addressText[24];
    if (info != nullptr && info->si_addr != nullptr)
    {
        // Hex, without printf.
        const unsigned long value = reinterpret_cast<unsigned long>(info->si_addr);
        static const char digits[] = "0123456789abcdef";
        int pos = 0;
        bool started = false;
        addressText[pos++] = '0';
        addressText[pos++] = 'x';
        for (int shift = (sizeof(unsigned long) * 8) - 4; shift >= 0; shift -= 4)
        {
            const unsigned digit = (value >> shift) & 0xf;
            if (digit != 0 || started || shift == 0)
            {
                started = true;
                addressText[pos++] = digits[digit];
            }
        }
        address = addressText;
    }

    size_t used = 0;
    const char* parts[] = {"engine crashed: ", signalName, " at ", address};
    for (const char* part : parts)
    {
        const size_t length = std::strlen(part);
        if (used + length + 1 >= sizeof(reason))
        {
            break;
        }
        std::memcpy(reason + used, part, length);
        used += length;
    }
    reason[used] = '\0';

    // Overwrite the crash file rather than append: the launcher reads it once and
    // deletes it, so a second crash before that read should replace the first.
    if (g_crashPath[0] != '\0')
    {
        const int fd = open(g_crashPath, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
        if (fd >= 0)
        {
            writeAll(fd, reason, used);
            writeAll(fd, "\n", 1);
            close(fd);
        }
    }

    // Remove the session marker: this crash is now the explanation, so a clean
    // exit is not claimed.
    if (g_sessionPath[0] != '\0')
    {
        unlink(g_sessionPath);
    }

    // Chain to the previous handler so the platform still produces its tombstone
    // and logcat backtrace: the message is for the player, the tombstone is for
    // anyone reading the log.
    signal(signalNumber, SIG_DFL);
}

/** Copy a path, refusing anything that cannot fit. */
bool setPath(char* destination, size_t size, const char* source)
{
    if (source == nullptr)
    {
        return false;
    }
    const size_t length = std::strlen(source);
    if (length == 0 || length + 1 > size)
    {
        return false;
    }
    std::memcpy(destination, source, length + 1);
    return true;
}

} // namespace

extern "C" void th06_android_crash_install(const char* saveRoot)
{
    if (saveRoot == nullptr)
    {
        return;
    }

    char crashPath[256];
    char sessionPath[256];
    const int crashLength = std::snprintf(crashPath, sizeof(crashPath), "%s/launch.crash.txt", saveRoot);
    const int sessionLength = std::snprintf(sessionPath, sizeof(sessionPath), "%s/launch.in-progress", saveRoot);
    if (crashLength <= 0 || sessionLength <= 0 || static_cast<size_t>(crashLength) >= sizeof(crashPath) ||
        static_cast<size_t>(sessionLength) >= sizeof(sessionPath))
    {
        return;
    }
    setPath(g_crashPath, sizeof(g_crashPath), crashPath);
    setPath(g_sessionPath, sizeof(g_sessionPath), sessionPath);

    // Every signal the engine can plausibly die on. SIGABRT covers a failed
    // assert in the C++ runtime, which is how a bad std::vector index ends.
    struct sigaction action;
    std::memset(&action, 0, sizeof(action));
    action.sa_sigaction = crashHandler;
    // No SA_ONSTACK: no alternate stack is installed, so asking for one would
    // only be misleading about where the handler runs.
    action.sa_flags = SA_SIGINFO;
    sigemptyset(&action.sa_mask);
    sigaction(SIGSEGV, &action, nullptr);
    sigaction(SIGBUS, &action, nullptr);
    sigaction(SIGILL, &action, nullptr);
    sigaction(SIGFPE, &action, nullptr);
    sigaction(SIGABRT, &action, nullptr);
}

/** Deletes a file if it exists, tolerating anything else. */
void removeIfPresent(const char* path)
{
    if (path != nullptr && path[0] != '\0')
    {
        unlink(path);
    }
}

extern "C" void th06_android_crash_begin_session(const char* message)
{
    // Launching is the strongest evidence that any earlier session is over: if
    // this process is starting, a marker left behind belongs to a session that
    // ended some other way (a crash that found no writable directory, a kill, the
    // player swiping the app away). Clearing the stale note here means the file
    // that the launcher reads on resume always describes the most recent launch
    // rather than an older one.
    removeIfPresent(g_crashPath);
    if (g_sessionPath[0] != '\0')
    {
        const int fd = open(g_sessionPath, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
        if (fd >= 0)
        {
            close(fd);
        }
    }
    // The engine's own reason is already kept by the storage adapter, which is
    // what lastFatalMessage() reads, so nothing is duplicated here.
    (void)message;
}

extern "C" void th06_android_crash_end_session()
{
    if (g_sessionPath[0] != '\0')
    {
        unlink(g_sessionPath);
    }
}

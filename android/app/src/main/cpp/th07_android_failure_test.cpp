// Host test for the TH07 launch-failure recorder.
//
// The recorder decides what the launcher tells a player when TH07 does not
// start, so what it keeps and what it ignores is worth pinning: the engine
// writes Japanese, multi-line, frequently empty messages, and a warning about
// optional music must never be presented as "the game cannot start".
#include <cstdio>
#include <cstring>
#include <string>

extern "C" void th07_android_failure_reset(void);
extern "C" void th07_android_failure_record(const char* message);
extern "C" const char* th07_android_failure(void);

namespace {
int failures = 0;

void check(bool condition, const char* label) {
    std::printf("%s  %s\n", condition ? "PASS" : "FAIL", label);
    if (!condition) ++failures;
}
} // namespace

int main() {
    th07_android_failure_reset();
    check(std::strlen(th07_android_failure()) == 0, "a fresh launch has no failure");

    // The engine's own wording for a missing archive.
    th07_android_failure_record("error : データファイルが存在しません\n");
    check(std::strcmp(th07_android_failure(), "error : データファイルが存在しません") == 0,
          "the first fatal line is kept verbatim");

    // Later messages must not replace the one that stopped startup.
    th07_android_failure_record("error : something else\n");
    check(std::strstr(th07_android_failure(), "データファイル") != nullptr,
          "a later message does not replace the first");

    // A multi-line message keeps its first line only; the rest is engine log.
    th07_android_failure_reset();
    th07_android_failure_record("error : TTF_OpenFont fail : bad font\r\nmore detail\n");
    check(std::strcmp(th07_android_failure(), "error : TTF_OpenFont fail : bad font") == 0,
          "trailing CR and later lines are trimmed");

    // Reset is what makes the record belong to one launch.
    th07_android_failure_reset();
    check(std::strlen(th07_android_failure()) == 0, "reset clears the record for the next launch");

    // Empty and absent messages record nothing, so an activity is never told
    // about a failure with no text to show.
    th07_android_failure_record("");
    check(std::strlen(th07_android_failure()) == 0, "an empty message records nothing");
    th07_android_failure_record(nullptr);
    check(std::strlen(th07_android_failure()) == 0, "a null message records nothing");

    // A very long message must not overflow the fixed buffer.
    th07_android_failure_reset();
    std::string huge(4000, 'x');
    th07_android_failure_record(huge.c_str());
    check(std::strlen(th07_android_failure()) < 512, "a long message is truncated, not overflowed");

    std::printf("\n%s\n", failures == 0 ? "ALL FAILURE-RECORD CHECKS PASS" : "FAILURES PRESENT");
    return failures == 0 ? 0 : 1;
}

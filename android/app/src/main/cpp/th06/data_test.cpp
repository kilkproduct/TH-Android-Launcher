#include "data.hpp"

#include "pbg3_test_fixture.hpp"

#include <cstdio>
#include <fstream>
#include <iostream>
#include <string>
#include <unistd.h>
#include <vector>

namespace {

bool require(bool condition, const char* message) {
    if (!condition) std::cerr << "FAIL: " << message << '\n';
    return condition;
}

class TempArchiveSet {
public:
    explicit TempArchiveSet(const std::string& tag) {
        for (std::size_t i = 0; i < th06::data::kArchiveCount; ++i) {
            paths_[i] = "th06_data_test_" + tag + "_" + std::to_string(getpid()) + "_" +
                        std::to_string(i) + ".pbg3";
        }
    }
    ~TempArchiveSet() {
        for (const std::string& path : paths_) std::remove(path.c_str());
    }
    void write(std::size_t index, const std::vector<std::uint8_t>& bytes) {
        std::ofstream out(paths_[index], std::ios::binary);
        out.write(reinterpret_cast<const char*>(bytes.data()),
                  static_cast<std::streamsize>(bytes.size()));
    }
    const std::array<std::string, th06::data::kArchiveCount>& paths() const { return paths_; }

private:
    std::array<std::string, th06::data::kArchiveCount> paths_{};
};

std::array<std::string, th06::data::kArchiveCount> withReplaced(
    const std::array<std::string, th06::data::kArchiveCount>& paths, std::size_t index,
    const std::string& value) {
    auto copy = paths;
    copy[index] = value;
    return copy;
}

}  // namespace

int main() {
    using th06::data::LoadError;
    using th06::data::LoadResult;
    namespace tf = th06::testfixture;
    bool ok = true;

    // A complete, valid six-archive set loads and reports its contents.
    {
        TempArchiveSet set("valid");
        for (std::size_t i = 0; i < th06::data::kArchiveCount; ++i) {
            const char* extra = i == 4U ? "st01.ecl" : "extra.dat";
            set.write(i, tf::make_archive({{4U, "ver0102.dat"}, {8U, extra}}));
        }
        const LoadResult result = th06::data::load(set.paths());
        ok &= require(result.ok, "complete valid set loads");
        ok &= require(result.error == LoadError::None, "valid set has no error");
        ok &= require(result.data.totalEntries == 12U, "twelve entries across six archives");
        ok &= require(result.data.entriesPerArchive[4] == 2U, "ST entry count reported");
        ok &= require(result.data.stageEntryNames.size() == 2U &&
                          result.data.stageEntryNames[0] == "ver0102.dat" &&
                          result.data.stageEntryNames[1] == "st01.ecl",
                      "ST entry names are exposed for display");
        ok &= require(result.data.fingerprint != 0U, "fingerprint is computed");
    }

    // A missing file fails closed and names the failing role index.
    {
        TempArchiveSet set("missing");
        for (std::size_t i = 0; i < th06::data::kArchiveCount; ++i) set.write(i, tf::make_valid_archive());
        const LoadResult result = th06::data::load(withReplaced(set.paths(), 2, "does_not_exist.pbg3"));
        ok &= require(!result.ok, "missing file rejected");
        ok &= require(result.error == LoadError::MissingFile, "missing file reported as such");
        ok &= require(result.archiveIndex == 2U, "failing role index is reported");
    }

    // A corrupt archive fails closed with its index.
    {
        TempArchiveSet set("corrupt");
        for (std::size_t i = 0; i < th06::data::kArchiveCount; ++i) set.write(i, tf::make_valid_archive());
        std::vector<std::uint8_t> garbage{0x58U, 0x58U, 0x58U, 0x58U, 0x00U, 0x00U, 0x00U, 0x00U};
        set.write(5, garbage);
        const LoadResult result = th06::data::load(set.paths());
        ok &= require(!result.ok, "corrupt archive rejected");
        ok &= require(result.error == LoadError::BadArchive, "corruption reported as bad archive");
        ok &= require(result.archiveIndex == 5U, "corrupt role index is reported");
    }

    // An archive without the required version entry fails closed.
    {
        TempArchiveSet set("noversion");
        for (std::size_t i = 0; i < th06::data::kArchiveCount; ++i) set.write(i, tf::make_valid_archive());
        set.write(0, tf::make_archive({{4U, "someother.dat"}}));
        const LoadResult result = th06::data::load(set.paths());
        ok &= require(!result.ok, "archive without ver0102.dat rejected");
        ok &= require(result.error == LoadError::MissingVersion, "version gap reported");
        ok &= require(result.archiveIndex == 0U, "version gap role index is reported");
    }

    // Different data produces a different fingerprint; identical data does not.
    {
        TempArchiveSet setA("fp_a");
        TempArchiveSet setB("fp_b");
        TempArchiveSet setC("fp_c");
        for (std::size_t i = 0; i < th06::data::kArchiveCount; ++i) {
            setA.write(i, tf::make_archive({{4U, "ver0102.dat"}, {8U, "same.dat"}}));
            setB.write(i, tf::make_archive({{4U, "ver0102.dat"}, {8U, "same.dat"}}));
            setC.write(i, tf::make_archive({{4U, "ver0102.dat"}, {8U, "other.dat"}}));
        }
        const LoadResult a = th06::data::load(setA.paths());
        const LoadResult b = th06::data::load(setB.paths());
        const LoadResult c = th06::data::load(setC.paths());
        ok &= require(a.ok && b.ok && c.ok, "fingerprint comparison sets all load");
        ok &= require(a.data.fingerprint == b.data.fingerprint,
                      "identical data yields an identical fingerprint");
        ok &= require(a.data.fingerprint != c.data.fingerprint,
                      "different data yields a different fingerprint");
    }

    // An empty path list entry fails closed before touching the filesystem.
    {
        TempArchiveSet set("empty_path");
        for (std::size_t i = 0; i < th06::data::kArchiveCount; ++i) set.write(i, tf::make_valid_archive());
        const LoadResult result = th06::data::load(withReplaced(set.paths(), 3, ""));
        ok &= require(!result.ok, "empty path rejected");
        ok &= require(result.error == LoadError::MissingFile, "empty path reported as missing");
        ok &= require(result.archiveIndex == 3U, "empty path role index is reported");
    }

    ok &= require(std::string(th06::data::error_message(LoadError::MissingFile)) != "",
                  "error messages are available");

    if (!ok) {
        std::cerr << "th06 data tests failed\n";
        return 1;
    }
    std::cout << "th06 data tests passed\n";
    return 0;
}

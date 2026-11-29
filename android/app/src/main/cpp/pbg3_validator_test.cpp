#include "pbg3_validator.hpp"
#include "pbg3_test_fixture.hpp"
#include <array>
#include <cstdint>
#include <iostream>
#include <string_view>
#include <vector>

namespace {
namespace tf = th06::testfixture;
bool require(bool condition, const char* message) {
    if (!condition) std::cerr << "FAIL: " << message << '\n';
    return condition;
}
}

int main() {
    bool ok=true;
    const std::array<std::uint8_t,8> empty{};
    ok &= require(!th06::importcheck::has_game_version_archive(empty.data(),empty.size(),"ver0102.dat"),"empty input rejected");
    ok &= require(!th06::importcheck::has_game_version_archive(nullptr,0,"ver0102.dat"),"null input rejected");
    auto valid=tf::make_valid_archive();
    ok &= require(th06::importcheck::has_game_version_archive(valid.data(),valid.size(),"ver0102.dat"),"valid synthetic archive accepted");
    ok &= require(!th06::importcheck::has_game_version_archive(valid.data(),valid.size(),""),"empty version entry rejected");
    valid[0]='X';
    ok &= require(!th06::importcheck::has_game_version_archive(valid.data(),valid.size(),"ver0102.dat"),"bad magic rejected");

    // Entry enumeration for the runtime engine.
    std::vector<th06::importcheck::ArchiveEntry> entries;
    auto twoEntries=tf::make_two_entry_archive();
    ok &= require(th06::importcheck::read_archive_entries(twoEntries.data(), twoEntries.size(), entries),
                  "two-entry archive parses");
    ok &= require(entries.size() == 2U, "both entries are reported");
    ok &= require(entries.size() == 2U && entries[0].name == "ver0102.dat",
                  "entry order and first name preserved");
    ok &= require(entries.size() == 2U && entries[1].name == "stage01.ecl",
                  "second entry name preserved");
    ok &= require(entries.size() == 2U && entries[0].fields[3] == 4U && entries[1].fields[3] == 8U,
                  "raw offset fields are handed to the caller");
    ok &= require(th06::importcheck::has_game_version_archive(twoEntries.data(), twoEntries.size(), "ver0102.dat"),
                  "version lookup still works on multi-entry archives");
    ok &= require(!th06::importcheck::read_archive_entries(twoEntries.data(), 4U, entries),
                  "truncated table rejected");
    ok &= require(!th06::importcheck::read_archive_entries(empty.data(), empty.size(), entries),
                  "empty input rejected by enumeration");
    ok &= require(!th06::importcheck::read_archive_entries(nullptr, 0U, entries),
                  "null input rejected by enumeration");
    auto nonMonotonic=tf::make_non_monotonic_archive();
    ok &= require(!th06::importcheck::read_archive_entries(nonMonotonic.data(), nonMonotonic.size(), entries),
                  "decreasing data offsets rejected");
    // count above the bound fails before any table walk.
    {
        tf::BitWriter writer;
        writer.byte('P'); writer.byte('B'); writer.byte('G'); writer.byte('3');
        writer.varint(100001U); writer.varint(16U);
        writer.pad_to_byte();
        while (writer.bytes().size() < 16U) writer.byte(0U);
        auto tooMany = writer.bytes();
        ok &= require(!th06::importcheck::read_archive_entries(tooMany.data(), tooMany.size(), entries),
                      "entry count above the bound rejected");
    }
    return ok ? 0 : 1;
}

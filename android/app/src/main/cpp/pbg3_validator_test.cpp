#include "pbg3_validator.hpp"
#include <array>
#include <cstdint>
#include <iostream>
#include <string_view>
#include <vector>

namespace {
class BitWriter {
public:
    void bit(bool value) { bits_.push_back(value ? 1U : 0U); }
    void integer(unsigned width, std::uint32_t value) {
        for (unsigned i = width; i > 0U; --i) bit(((value >> (i - 1U)) & 1U) != 0U);
    }
    void varint(std::uint32_t value) {
        unsigned tag=0U, width=8U;
        if (value >= (1U<<8U)) { tag=1U; width=16U; }
        if (value >= (1U<<16U)) { tag=2U; width=24U; }
        if (value >= (1U<<24U)) { tag=3U; width=32U; }
        bit((tag & 2U) != 0U); bit((tag & 1U) != 0U); integer(width,value);
    }
    void byte(std::uint8_t value) { integer(8U,value); }
    void pad_to_byte() { while (bits_.size() % 8U) bit(false); }
    std::vector<std::uint8_t> bytes() const {
        std::vector<std::uint8_t> out((bits_.size()+7U)/8U,0U);
        for (std::size_t i=0;i<bits_.size();++i) if (bits_[i]) out[i/8U] |= static_cast<std::uint8_t>(0x80U>>(i%8U));
        return out;
    }
private:
    std::vector<unsigned> bits_;
};
std::vector<std::uint8_t> make_valid_archive() {
    BitWriter writer;
    writer.byte('P'); writer.byte('B'); writer.byte('G'); writer.byte('3');
    writer.varint(1U); writer.varint(16U);
    writer.pad_to_byte();
    while (writer.bytes().size() < 16U) writer.byte(0U);
    writer.varint(0U); writer.varint(0U); writer.varint(0U); writer.varint(8U); writer.varint(0U);
    for (const char c : std::string_view("ver0102.dat")) writer.byte(static_cast<std::uint8_t>(c));
    writer.byte(0U);
    writer.pad_to_byte();
    return writer.bytes();
}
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
    auto valid=make_valid_archive();
    ok &= require(th06::importcheck::has_game_version_archive(valid.data(),valid.size(),"ver0102.dat"),"valid synthetic archive accepted");
    valid[0]='X';
    ok &= require(!th06::importcheck::has_game_version_archive(valid.data(),valid.size(),"ver0102.dat"),"bad magic rejected");
    return ok ? 0 : 1;
}

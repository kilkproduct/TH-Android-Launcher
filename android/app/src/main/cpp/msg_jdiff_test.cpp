// msg_jdiff_test.cpp — host tests for the THPatch .jdiff dialogue applier.
//
// Builds synthetic message files per thcrap format family and verifies the
// ported patch_msg / patch_end_th06 semantics: slot replacement, extra-line
// insertion, line/opcode deletion, bubble shifting, ending texts, and the
// fail-safe (malformed input leaves the file untouched).

#include "msg_jdiff.hpp"

#include <cmath>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

namespace {

int g_failures = 0;
int g_checks = 0;

void check(bool cond, const char* what) {
    g_checks++;
    if (!cond) {
        g_failures++;
        std::fprintf(stderr, "FAIL: %s\n", what);
    }
}

void put_u16(std::vector<uint8_t>& v, uint16_t x) {
    v.push_back(static_cast<uint8_t>(x));
    v.push_back(static_cast<uint8_t>(x >> 8));
}
void put_u32(std::vector<uint8_t>& v, uint32_t x) {
    v.push_back(static_cast<uint8_t>(x));
    v.push_back(static_cast<uint8_t>(x >> 8));
    v.push_back(static_cast<uint8_t>(x >> 16));
    v.push_back(static_cast<uint8_t>(x >> 24));
}
uint32_t get_u32(const std::vector<uint8_t>& v, std::size_t at) {
    return static_cast<uint32_t>(v[at]) | (static_cast<uint32_t>(v[at + 1]) << 8) |
           (static_cast<uint32_t>(v[at + 2]) << 16) | (static_cast<uint32_t>(v[at + 3]) << 24);
}

void crypt(std::vector<uint8_t>& data, int mode) {
    msg_jdiff::detail::crypt_line(data.data(), data.size(), mode);
}

// One msg command: time u16, type u8, len u8, payload.
void put_cmd(std::vector<uint8_t>& v, uint16_t time, uint8_t type, const std::vector<uint8_t>& payload) {
    put_u16(v, time);
    v.push_back(type);
    v.push_back(static_cast<uint8_t>(payload.size()));
    v.insert(v.end(), payload.begin(), payload.end());
}

// Text payload: plain bytes + NUL, encrypted per format crypt mode.
std::vector<uint8_t> text_payload(const std::string& text, int crypt_mode) {
    std::vector<uint8_t> p(text.begin(), text.end());
    p.push_back(0);
    crypt(p, crypt_mode);
    return p;
}

// Hard-line payload (TH06/08): side u16, linenum u16, text+NUL.
std::vector<uint8_t> hard_payload(uint16_t linenum, const std::string& text, int crypt_mode) {
    std::vector<uint8_t> p;
    put_u16(p, 0);
    put_u16(p, linenum);
    std::vector<uint8_t> t = text_payload(text, crypt_mode);
    p.insert(p.end(), t.begin(), t.end());
    return p;
}

std::string decrypt_text(const std::vector<uint8_t>& payload, int crypt_mode) {
    std::vector<uint8_t> p = payload;
    crypt(p, crypt_mode);
    std::string s(p.begin(), p.end());
    if (!s.empty() && s.back() == '\0') s.pop_back();
    return s;
}

struct ParsedCmd {
    uint16_t time;
    uint8_t type;
    std::vector<uint8_t> data;
};

std::vector<ParsedCmd> parse_cmds(const std::vector<uint8_t>& v, std::size_t header_bytes) {
    std::vector<ParsedCmd> out;
    std::size_t pos = header_bytes;
    while (pos + 4 <= v.size()) {
        uint8_t len = v[pos + 3];
        ParsedCmd c;
        c.time = static_cast<uint16_t>(v[pos] | (v[pos + 1] << 8));
        c.type = v[pos + 2];
        c.data.assign(v.begin() + static_cast<long>(pos) + 4, v.begin() + static_cast<long>(pos) + 4 + len);
        out.push_back(std::move(c));
        pos += 4 + len;
    }
    return out;
}

std::size_t header_bytes_for(const msg_jdiff::MsgFormat& fmt, uint32_t count) {
    return 4 * (static_cast<std::size_t>(fmt.header_size_mul) +
                static_cast<std::size_t>(count) * fmt.entry_offset_mul);
}

// TH11-format file: 2 entries, offsets sparse (mul 2).
// Entry 0: time34 auto-line (op17), time42 auto-line, terminator.
// Entry 1: time30 auto-line, OP_DELETE(25) cmd, terminator.
std::vector<uint8_t> make_th11_msg() {
    const auto& fmt = msg_jdiff::format_th11();
    std::vector<uint8_t> body;
    std::vector<uint32_t> entry_offsets;
    std::size_t hb = header_bytes_for(fmt, 2);
    entry_offsets.push_back(static_cast<uint32_t>(hb));
    put_cmd(body, 34, 17, text_payload("JP line one", 2));
    put_cmd(body, 34, 17, text_payload("JP line two", 2));
    put_cmd(body, 34, 11, {}); // OP_AUTO_END closes the box
    put_cmd(body, 42, 17, text_payload("JP reply", 2));
    put_cmd(body, 42, 11, {});
    put_cmd(body, 0, 0, {});
    entry_offsets.push_back(static_cast<uint32_t>(hb + body.size()));
    put_cmd(body, 30, 17, text_payload("JP entry1", 2));
    put_cmd(body, 99, 25, {1, 2, 3}); // OP_DELETE candidate
    put_cmd(body, 0, 0, {});
    std::vector<uint8_t> v;
    put_u32(v, 2);
    for (int i = 0; i < 0; i++) put_u32(v, 0);
    // header_size_mul==1: offsets at slot 1 and 3 (mul 2), junk at 2 and 4.
    put_u32(v, entry_offsets[0]);
    put_u32(v, 0xDEADBEEF);
    put_u32(v, entry_offsets[1]);
    put_u32(v, 0xCAFEBABE);
    v.insert(v.end(), body.begin(), body.end());
    return v;
}

void test_th11_basic() {
    const auto& fmt = msg_jdiff::format_th11();
    std::vector<uint8_t> base = make_th11_msg();
    const char* diff = R"JSON({
      "0": {
        "34_0": {"lines": ["English one", "English two", "Inserted third"]},
        "42_0": {"lines": ["Reply in English"]}
      },
      "1": {
        "30_0": {"lines": ["Entry one English"]}
      }
    })JSON";
    auto root = msg_jdiff::parse_json(diff);
    check(root.has_value(), "th11 diff parses");
    auto patched = msg_jdiff::apply_msg_diff(base, *root, fmt, 19);
    check(patched.has_value(), "th11 patch applies");
    if (!patched) return;
    std::size_t hb = header_bytes_for(fmt, 2);
    auto cmds = parse_cmds(*patched, hb);
    // Entry0: 2 auto + inserted + auto-end + auto + auto-end + terminator.
    // Entry1: 1 replaced + OP_DELETE dropped + terminator.
    check(cmds.size() == 9, "th11 output command count (insert + delete)");
    if (cmds.size() != 9) return;
    check(decrypt_text(cmds[0].data, 2) == "English one", "th11 line0 replaced");
    check(decrypt_text(cmds[1].data, 2) == "English two", "th11 line1 replaced");
    check(decrypt_text(cmds[2].data, 2) == "Inserted third", "th11 extra line inserted after line1");
    check(cmds[3].type == 11 && cmds[3].time == 34, "th11 auto-end intact");
    check(decrypt_text(cmds[4].data, 2) == "Reply in English", "th11 second box replaced");
    check(cmds[5].type == 11, "th11 second auto-end intact");
    check(cmds[6].time == 0 && cmds[6].type == 0, "th11 entry0 terminator intact");
    check(decrypt_text(cmds[7].data, 2) == "Entry one English", "th11 entry1 replaced");
    check(cmds[8].time == 0 && cmds[8].type == 0, "th11 entry1 terminator intact");
    // Header entry offsets must point at entries' first commands.
    check(get_u32(*patched, 4) == hb, "th11 entry0 offset == header size");
    {
        std::size_t expect1 = hb;
        for (int i = 0; i < 7; i++) expect1 += 4 + cmds[static_cast<std::size_t>(i)].data.size();
        check(get_u32(*patched, 12) == expect1, "th11 entry1 offset points at its first command");
    }
    // Junk header words preserved.
    check(get_u32(*patched, 8) == 0xDEADBEEF, "th11 header junk preserved");
}

void test_th11_invalid_line_drops() {
    const auto& fmt = msg_jdiff::format_th11();
    std::vector<uint8_t> base = make_th11_msg();
    // Only one line for a two-line box: second auto-line has no diff line ->
    // command dropped (thcrap semantics).
    const char* diff = R"JSON({"0": {"34_0": {"lines": ["Only first"]}}})JSON";
    auto root = msg_jdiff::parse_json(diff);
    auto patched = msg_jdiff::apply_msg_diff(base, *root, fmt, 19);
    check(patched.has_value(), "th11 invalid-line patch applies");
    if (!patched) return;
    auto cmds = parse_cmds(*patched, header_bytes_for(fmt, 2));
    // Entry0: "Only first" kept, second line dropped, auto-end kept, 42_0
    // untouched (no diff slot -> original kept), terminator. Entry1 has no
    // diff entry at all, so even its OP_DELETE command is copied verbatim.
    check(cmds.size() == 8, "th11 missing line drops its command");
    if (cmds.size() != 8) return;
    check(decrypt_text(cmds[0].data, 2) == "Only first", "th11 kept first line");
    check(cmds[1].type == 11, "th11 auto-end survives line drop");
    check(decrypt_text(cmds[2].data, 2) == "JP reply", "th11 untouched box keeps original");
    check(cmds[6].type == 25, "th11 entry1 delete-op kept without diff entry");
}

void test_th06_hard_lines() {
    const auto& fmt = msg_jdiff::format_th06();
    std::vector<uint8_t> body;
    put_cmd(body, 10, 3, hard_payload(0, "JP hard 0", 0));
    put_cmd(body, 10, 3, hard_payload(1, "JP hard 1", 0));
    put_cmd(body, 0, 0, {});
    std::vector<uint8_t> v;
    put_u32(v, 1);
    put_u32(v, static_cast<uint32_t>(header_bytes_for(fmt, 1)));
    v.insert(v.end(), body.begin(), body.end());
    const char* diff = R"JSON({"0": {"10_0": ["Hard A", "Hard B", "Hard C inserted"]}})JSON";
    auto root = msg_jdiff::parse_json(diff);
    auto patched = msg_jdiff::apply_msg_diff(v, *root, fmt, 19);
    check(patched.has_value(), "th06 patch applies");
    if (!patched) return;
    auto cmds = parse_cmds(*patched, header_bytes_for(fmt, 1));
    check(cmds.size() == 4, "th06 hard insertion count");
    if (cmds.size() != 4) return;
    auto text_of = [](const ParsedCmd& c) {
        return std::string(c.data.begin() + 4, c.data.end() - 1); // strip prefix + NUL (no crypt)
    };
    auto ln_of = [](const ParsedCmd& c) {
        return static_cast<uint16_t>(c.data[2] | (c.data[3] << 8));
    };
    check(text_of(cmds[0]) == "Hard A" && ln_of(cmds[0]) == 0, "th06 hard line0");
    check(text_of(cmds[1]) == "Hard B" && ln_of(cmds[1]) == 1, "th06 hard line1");
    check(text_of(cmds[2]) == "Hard C inserted" && ln_of(cmds[2]) == 2, "th06 hard inserted line2");
    check(cmds[3].type == 0, "th06 terminator");
}

void test_bubble_shift() {
    const auto& fmt = msg_jdiff::format_th128();
    std::vector<uint8_t> body;
    std::vector<uint8_t> bubble;
    // payload is x=f32 at data[0], y=f32 at data[4]
    // x=620, y=100 as f32
    auto xf = 620.0f;
    uint32_t bits;
    std::memcpy(&bits, &xf, 4);
    put_u32(bubble, bits);
    auto yf = 100.0f;
    std::memcpy(&bits, &yf, 4);
    put_u32(bubble, bits);
    put_cmd(body, 5, 7, {});                                       // OP_SIDE_LEFT
    put_cmd(body, 5, 28, bubble);                                  // OP_BUBBLE_POS
    put_cmd(body, 5, 17, text_payload("A very long English dialogue line here", 2)); // OP_AUTO_LINE
    put_cmd(body, 0, 0, {});
    std::vector<uint8_t> v;
    put_u32(v, 1);
    put_u32(v, static_cast<uint32_t>(header_bytes_for(fmt, 1)));
    put_u32(v, 0);
    v.insert(v.end(), body.begin(), body.end());
    const char* diff = R"JSON({"0": {"5_0": {"lines": ["A very long English dialogue line here"]}}})JSON";
    auto root = msg_jdiff::parse_json(diff);
    auto patched = msg_jdiff::apply_msg_diff(v, *root, fmt, 19);
    check(patched.has_value(), "bubble patch applies");
    if (!patched) return;
    auto cmds = parse_cmds(*patched, header_bytes_for(fmt, 1));
    check(cmds.size() == 4, "bubble cmd count");
    if (cmds.size() != 4) return;
    float x;
    uint32_t xb = get_u32(cmds[1].data, 0);
    std::memcpy(&x, &xb, 4);
    // Line width estimate: 38 chars * 8 = 304 + padding 19 = 323; the bubble
    // at x=620 would end at 943 > 640, so it shifts to 640 - 323 = 317.
    check(std::fabs(x - 317.0f) < 0.5f, "bubble shifted left to fit");
}

void test_end_th06() {
    // Original ending text: text NUL '\n' per line; '@' marker line verbatim.
    const char raw[] = "JP line one\0\nJP line two\0\n@marker\0\nJP after\0\n";
    std::string orig(raw, sizeof(raw) - 1);
    std::vector<uint8_t> base(orig.begin(), orig.end());
    // Line counter: block keyed "0" replaces the first two lines (their two
    // '\n's bump lc to 2), the '@' line bumps lc to 3, so the block after the
    // marker is keyed "3".
    const char* diff = R"JSON({"0": {"lines": ["EN one", "EN two"]}, "3": {"lines": ["EN after"]}})JSON";
    auto root = msg_jdiff::parse_json(diff);
    auto patched = msg_jdiff::apply_end_th06_diff(base, *root);
    check(patched.has_value(), "end_th06 applies");
    if (!patched) return;
    std::string got(patched->begin(), patched->end());
    std::string expected = "EN one";
    expected.push_back('\0');
    expected += "\nEN two";
    expected.push_back('\0');
    expected += "\n@marker";
    expected.push_back('\0');
    expected += "\nEN after";
    expected.push_back('\0');
    expected += "\n";
    check(got == expected, "end_th06 output exact (marker verbatim, lc-keyed blocks)");
}

void test_crypt_vector() {
    // Independently computed util_xor vector from thcrap's formula
    // key_i = 0x77 + i*7 + ((i-1)^2 + (i-1))/2 * 0x10 (size_t wraparound at 0):
    // i=0: 0x77 -> 'A'^0x77 = 0x36; i=1: 0x77+7=0x7E -> 'B'^0x7E = 0x3C;
    // i=2: 0x77+14+16=0x95 -> 0x00^0x95 = 0x95.
    std::vector<uint8_t> data = {'A', 'B', 0};
    msg_jdiff::detail::crypt_line(data.data(), data.size(), 2);
    check(data == std::vector<uint8_t>({0x36, 0x3C, 0x95}), "util_xor known vector");
    std::vector<uint8_t> x = {'A', 'B', 0};
    msg_jdiff::detail::crypt_line(x.data(), x.size(), 1);
    check(x == std::vector<uint8_t>({0x36, 0x35, 0x77}), "xor77 known vector");
}

void test_fail_safety_and_kinds() {
    const auto& fmt = msg_jdiff::format_th11();
    std::vector<uint8_t> base = make_th11_msg();
    auto root = msg_jdiff::parse_json("{}");
    check(root.has_value(), "empty object parses");
    auto patched = msg_jdiff::apply_msg_diff(base, *root, fmt, 19);
    check(patched.has_value() && *patched == base, "empty diff returns identical bytes");

    std::vector<uint8_t> truncated(base.begin(), base.begin() + 20);
    check(!msg_jdiff::apply_msg_diff(truncated, *root, fmt, 19).has_value(),
          "truncated msg refused");

    check(!msg_jdiff::parse_json("{not json").has_value(), "garbage JSON refused");
    check(!msg_jdiff::parse_json("{\"0\": [1,2,}").has_value(), "truncated JSON refused");

    using msg_jdiff::JdiffKind;
    check(msg_jdiff::jdiff_kind_for_basename("s1.msg") == JdiffKind::MsgDialogue, "kind s*.msg dlg");
    check(msg_jdiff::jdiff_kind_for_basename("st01_00a.msg") == JdiffKind::MsgDialogue, "kind st dlg");
    check(msg_jdiff::jdiff_kind_for_basename("e01.msg") == JdiffKind::MsgEnding, "kind e*.msg end");
    check(msg_jdiff::jdiff_kind_for_basename("p3.msg") == JdiffKind::MsgDialogue, "kind p*.msg dlg");
    check(msg_jdiff::jdiff_kind_for_basename("msg0.dat") == JdiffKind::MsgDialogue, "kind msg*.dat dlg");
    check(msg_jdiff::jdiff_kind_for_basename("end1.end") == JdiffKind::EndText, "kind *.end text");
    check(msg_jdiff::jdiff_kind_for_basename("text.anm") == JdiffKind::None, "kind anm none");
    check(msg_jdiff::basename_lower("data\\ST01A.MSG") == "st01a.msg", "basename lower + backslash");

    // apply_jdiff_if_present with no overlay reader hit leaves data untouched.
    std::vector<uint8_t> data = base;
    auto no_reader = [](const std::string&) { return std::optional<std::vector<uint8_t>>{}; };
    check(!msg_jdiff::apply_jdiff_if_present("th11", "st01_00a.msg", data, no_reader),
          "no jdiff -> not applied");
    check(data == base, "no jdiff -> bytes untouched");

    std::string diff_text = "{\"0\":{\"34_0\":{\"lines\":[\"Via reader\"]}}}";
    auto reader = [&](const std::string& rel) -> std::optional<std::vector<uint8_t>> {
        if (rel == "st01_00a.msg.jdiff") {
            return std::vector<uint8_t>(diff_text.begin(), diff_text.end());
        }
        return std::nullopt;
    };
    check(msg_jdiff::apply_jdiff_if_present("th11", "st01_00a.msg", data, reader),
          "reader jdiff applied");
    check(data != base, "reader jdiff changed bytes");
}

} // namespace

int main() {
    test_th11_basic();
    test_th11_invalid_line_drops();
    test_th06_hard_lines();
    test_bubble_shift();
    test_end_th06();
    test_crypt_vector();
    test_fail_safety_and_kinds();
    std::printf("msg_jdiff_test: %d checks, %d failures\n", g_checks, g_failures);
    return g_failures == 0 ? 0 : 1;
}

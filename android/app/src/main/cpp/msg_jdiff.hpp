// msg_jdiff.hpp — THPatch `.jdiff` dialogue applier (launcher-side).
//
// Ports thcrap-tsa's on-the-fly message patcher (thcrap_tsa/src/th06_msg.cpp:
// patch_msg/process_op/box_end and patch_end_th06) so the Android engines can
// apply the JSON dialogue diffs that language packs ship (`*.msg.jdiff`,
// `msg*.dat.jdiff`, `*.end.jdiff`) exactly the way desktop thcrap does:
//
//   * entry/slot keys ("<time>_<index>" or "<time>_<type>_<index>") select
//     replacement lines per dialogue box, in opcode order;
//   * hard-line and auto-line opcodes get their text replaced (re-encrypted
//     with the game's msg crypt), extra diff lines insert new line commands,
//     missing/invalid diff lines drop the command, OP_DELETE drops it too;
//   * OP_BUBBLE_POS boxes are shifted on screen so long lines fit (widths are
//     estimated — thcrap measures with the game font; we approximate glyph
//     advance, which can only ever shift a bubble cosmetically);
//   * TH06/TH07 ending texts (`*.end`) patch line-wise (`patch_end_th06`).
//
// TL notes (TSA inline notes, introducer 0x14) have no renderer in the
// launcher engines, so a noted line keeps only its regular part instead of
// thcrap's pre-rendered index bytes. Lines invalid per thcrap's TSA-ruby
// validation (leading '|' without two commas) are dropped like thcrap drops
// them.
//
// Failure policy: any malformed input (truncated commands, unparseable JSON,
// absurd sizes) makes the apply return std::nullopt and the caller must fall
// back to the untouched base bytes — applying a diff must never corrupt a
// game file. The output command stream is rebuilt, so entry offsets are
// recomputed; the header's non-offset words are preserved verbatim.

#pragma once

#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <functional>
#include <optional>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

namespace msg_jdiff {

// ---------------------------------------------------------------------------
// Minimal JSON DOM (objects, arrays, strings, numbers, bools, null).
// Strings are stored decoded to UTF-8 bytes.
// ---------------------------------------------------------------------------

struct Json {
    enum class Type { Null, Bool, Number, String, Array, Object };
    Type type = Type::Null;
    bool boolean = false;
    double number = 0.0;
    std::string str;
    std::vector<Json> items;                          // Array
    std::vector<std::pair<std::string, Json>> members; // Object

    bool is_object() const { return type == Type::Object; }
    bool is_array() const { return type == Type::Array; }
    bool is_string() const { return type == Type::String; }
    const Json* find(std::string_view key) const {
        if (type != Type::Object) return nullptr;
        for (const auto& kv : members) {
            if (kv.first == key) return &kv.second;
        }
        return nullptr;
    }
    const Json* index(std::size_t i) const {
        if (type != Type::Array || i >= items.size()) return nullptr;
        return &items[i];
    }
    std::size_t size() const {
        return type == Type::Array ? items.size() : 0;
    }
};

namespace detail {

inline void append_utf8(std::string& out, uint32_t cp) {
    if (cp < 0x80) {
        out += static_cast<char>(cp);
    } else if (cp < 0x800) {
        out += static_cast<char>(0xC0 | (cp >> 6));
        out += static_cast<char>(0x80 | (cp & 0x3F));
    } else if (cp < 0x10000) {
        out += static_cast<char>(0xE0 | (cp >> 12));
        out += static_cast<char>(0x80 | ((cp >> 6) & 0x3F));
        out += static_cast<char>(0x80 | (cp & 0x3F));
    } else {
        out += static_cast<char>(0xF0 | (cp >> 18));
        out += static_cast<char>(0x80 | ((cp >> 12) & 0x3F));
        out += static_cast<char>(0x80 | ((cp >> 6) & 0x3F));
        out += static_cast<char>(0x80 | (cp & 0x3F));
    }
}

struct JsonParser {
    std::string_view s;
    std::size_t pos = 0;
    int depth = 0;
    bool ok = true;

    void ws() {
        while (pos < s.size() && (s[pos] == ' ' || s[pos] == '\t' || s[pos] == '\n' || s[pos] == '\r')) pos++;
    }
    bool consume(char c) {
        ws();
        if (pos < s.size() && s[pos] == c) { pos++; return true; }
        return false;
    }
    bool hex4(uint32_t& out) {
        if (pos + 4 > s.size()) return false;
        out = 0;
        for (int i = 0; i < 4; i++) {
            char c = s[pos++];
            out <<= 4;
            if (c >= '0' && c <= '9') out |= static_cast<uint32_t>(c - '0');
            else if (c >= 'a' && c <= 'f') out |= static_cast<uint32_t>(c - 'a' + 10);
            else if (c >= 'A' && c <= 'F') out |= static_cast<uint32_t>(c - 'A' + 10);
            else return false;
        }
        return true;
    }
    bool parse_string(std::string& out) {
        if (pos >= s.size() || s[pos] != '"') return false;
        pos++;
        out.clear();
        while (pos < s.size()) {
            char c = s[pos++];
            if (c == '"') return true;
            if (c == '\\') {
                if (pos >= s.size()) return false;
                char e = s[pos++];
                switch (e) {
                    case '"': out += '"'; break;
                    case '\\': out += '\\'; break;
                    case '/': out += '/'; break;
                    case 'b': out += '\b'; break;
                    case 'f': out += '\f'; break;
                    case 'n': out += '\n'; break;
                    case 'r': out += '\r'; break;
                    case 't': out += '\t'; break;
                    case 'u': {
                        uint32_t cp = 0;
                        if (!hex4(cp)) return false;
                        if (cp >= 0xD800 && cp <= 0xDBFF) {
                            // High surrogate: try to pair with a following low one.
                            std::size_t save = pos;
                            if (pos + 1 < s.size() && s[pos] == '\\' && s[pos + 1] == 'u') {
                                pos += 2;
                                uint32_t lo = 0;
                                if (hex4(lo) && lo >= 0xDC00 && lo <= 0xDFFF) {
                                    cp = 0x10000 + ((cp - 0xD800) << 10) + (lo - 0xDC00);
                                } else {
                                    pos = save;
                                    cp = 0xFFFD;
                                }
                            } else {
                                cp = 0xFFFD;
                            }
                        } else if (cp >= 0xDC00 && cp <= 0xDFFF) {
                            cp = 0xFFFD;
                        }
                        append_utf8(out, cp);
                        break;
                    }
                    default: return false;
                }
            } else if (static_cast<unsigned char>(c) < 0x20) {
                return false; // raw control chars are invalid JSON string content
            } else {
                out += c;
            }
        }
        return false;
    }
    Json value() {
        Json v;
        if (++depth > 100) { ok = false; return v; }
        ws();
        if (pos >= s.size()) { ok = false; depth--; return v; }
        char c = s[pos];
        if (c == '{') {
            pos++;
            v.type = Json::Type::Object;
            ws();
            if (consume('}')) { depth--; return v; }
            for (;;) {
                ws();
                std::string key;
                if (!parse_string(key)) { ok = false; break; }
                if (!consume(':')) { ok = false; break; }
                Json member = value();
                if (!ok) break;
                v.members.emplace_back(std::move(key), std::move(member));
                if (consume(',')) continue;
                if (consume('}')) break;
                ok = false;
                break;
            }
        } else if (c == '[') {
            pos++;
            v.type = Json::Type::Array;
            ws();
            if (consume(']')) { depth--; return v; }
            for (;;) {
                Json element = value();
                if (!ok) break;
                v.items.push_back(std::move(element));
                if (consume(',')) continue;
                if (consume(']')) break;
                ok = false;
                break;
            }
        } else if (c == '"') {
            v.type = Json::Type::String;
            if (!parse_string(v.str)) ok = false;
        } else if (c == 't') {
            if (s.substr(pos, 4) == "true") { pos += 4; v.type = Json::Type::Bool; v.boolean = true; }
            else ok = false;
        } else if (c == 'f') {
            if (s.substr(pos, 5) == "false") { pos += 5; v.type = Json::Type::Bool; v.boolean = false; }
            else ok = false;
        } else if (c == 'n') {
            if (s.substr(pos, 4) == "null") { pos += 4; v.type = Json::Type::Null; }
            else ok = false;
        } else if (c == '-' || (c >= '0' && c <= '9')) {
            std::size_t start = pos;
            if (s[pos] == '-') pos++;
            bool any = false;
            while (pos < s.size() && ((s[pos] >= '0' && s[pos] <= '9') || s[pos] == '.' ||
                   s[pos] == 'e' || s[pos] == 'E' || s[pos] == '+' || s[pos] == '-')) {
                pos++;
                any = true;
            }
            if (!any) { ok = false; depth--; return v; }
            {
                const std::string tok(s.substr(start, pos - start));
                char* end = nullptr;
                const double d = std::strtod(tok.c_str(), &end);
                if (end != tok.c_str() + tok.size()) {
                    ok = false;
                    depth--;
                    return v;
                }
                v.number = d;
            }
            v.type = Json::Type::Number;
        } else {
            ok = false;
        }
        depth--;
        return v;
    }
};

inline uint16_t read_u16(const uint8_t* p) {
    return static_cast<uint16_t>(p[0] | (p[1] << 8));
}
inline uint32_t read_u32(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}
inline void write_u32(uint8_t* p, uint32_t v) {
    p[0] = static_cast<uint8_t>(v);
    p[1] = static_cast<uint8_t>(v >> 8);
    p[2] = static_cast<uint8_t>(v >> 16);
    p[3] = static_cast<uint8_t>(v >> 24);
}
inline void write_f32(uint8_t* p, float f) {
    uint32_t bits = 0;
    static_assert(sizeof(bits) == sizeof(f));
    std::memcpy(&bits, &f, sizeof(bits));
    write_u32(p, bits);
}
inline float read_f32(const uint8_t* p) {
    uint32_t bits = read_u32(p);
    float f = 0.0f;
    std::memcpy(&f, &bits, sizeof(f));
    return f;
}

// Text decryption shared by TH08 (xor 0x77) and TH09+ (util_xor 0x77,7,0x10).
// Encryption is the same operation (xor), applied to line text + NUL.
inline void crypt_line(uint8_t* data, std::size_t len, int mode) {
    if (mode == 1) {
        for (std::size_t i = 0; i < len; i++) data[i] ^= 0x77;
    } else if (mode == 2) {
        for (std::size_t i = 0; i < len; i++) {
            std::size_t ip = (i == 0) ? std::size_t(-1) : i - 1;
            // (i-1)^2 + (i-1) with i=0 wraps exactly like thcrap's size_t math.
            unsigned int key = 0x77u + static_cast<unsigned int>(i * 7u) +
                               static_cast<unsigned int>((ip * ip + ip) / 2u * 0x10u);
            data[i] ^= static_cast<uint8_t>(key);
        }
    }
}

// Conservative dialogue-width estimate for bubble shifting. thcrap measures
// with the game's dialog font; the launcher replacement fonts lay Latin
// glyphs at half of the 16px full-width cell, so ASCII counts 8px and any
// other codepoint 16px. Over-shifting a bubble is cosmetic; under-shifting
// leaves the text spilling, so this errs wide.
inline unsigned int estimate_line_width(std::string_view text) {
    unsigned int width = 0;
    std::size_t i = 0;
    while (i < text.size()) {
        unsigned char c = static_cast<unsigned char>(text[i]);
        if (c < 0x80) {
            width += 8;
            i++;
        } else {
            // Skip the whole UTF-8 sequence (or one stray byte) per codepoint.
            std::size_t extra = (c >= 0xF0) ? 3 : (c >= 0xE0) ? 2 : (c >= 0xC0) ? 1 : 0;
            width += 16;
            i += 1 + extra;
            if (i > text.size()) i = text.size();
        }
    }
    return width;
}

} // namespace detail

inline std::optional<Json> parse_json(std::string_view text) {
    // jdiff files are small JSON documents; refuse absurd inputs outright.
    if (text.size() > 16u * 1024u * 1024u) return std::nullopt;
    detail::JsonParser parser;
    parser.s = text;
    Json v = parser.value();
    if (!parser.ok) return std::nullopt;
    parser.ws();
    if (parser.pos != text.size()) return std::nullopt;
    return v;
}

// ---------------------------------------------------------------------------
// Message formats (mirrors thcrap_tsa's msg_format_t table and
// msg_format_for()). crypt: 0 = none, 1 = xor 0x77, 2 = util_xor.
// ---------------------------------------------------------------------------

enum class OpCmd { Unknown, HardLine, AutoLine, AutoEnd, Delete, SideLeft, SideRight, BubblePos, BubbleShape };

struct OpInfo {
    uint8_t op;
    OpCmd cmd;
    const char* type; // slot-key type suffix ("h1") or nullptr
};

struct MsgFormat {
    uint32_t entry_offset_mul;
    uint32_t header_size_mul; // in uint32 units, offsets start here
    int crypt;
    const OpInfo* ops;
    std::size_t op_count;
};

inline const MsgFormat& format_th06() {
    static const OpInfo ops[] = {{3, OpCmd::HardLine, nullptr}, {8, OpCmd::HardLine, "h1"}};
    static const MsgFormat fmt = {1, 1, 0, ops, 2};
    return fmt;
}
inline const MsgFormat& format_th08() {
    static const OpInfo ops[] = {{3, OpCmd::HardLine, nullptr}, {4, OpCmd::AutoEnd, nullptr},
                                 {15, OpCmd::AutoEnd, nullptr}, {16, OpCmd::AutoLine, nullptr},
                                 {19, OpCmd::AutoLine, nullptr}, {20, OpCmd::AutoLine, nullptr}};
    static const MsgFormat fmt = {1, 1, 1, ops, 6};
    return fmt;
}
inline const MsgFormat& format_th09() {
    static const OpInfo ops[] = {{4, OpCmd::AutoEnd, nullptr}, {15, OpCmd::AutoEnd, nullptr},
                                 {16, OpCmd::AutoLine, nullptr}};
    static const MsgFormat fmt = {2, 1, 2, ops, 3};
    return fmt;
}
inline const MsgFormat& format_th10() {
    static const OpInfo ops[] = {{7, OpCmd::AutoEnd, nullptr}, {8, OpCmd::AutoEnd, nullptr},
                                 {10, OpCmd::AutoEnd, nullptr}, {16, OpCmd::AutoLine, nullptr}};
    static const MsgFormat fmt = {2, 1, 2, ops, 4};
    return fmt;
}
inline const MsgFormat& format_th11() {
    static const OpInfo ops[] = {{7, OpCmd::AutoEnd, nullptr}, {8, OpCmd::AutoEnd, nullptr},
                                 {9, OpCmd::AutoEnd, nullptr}, {11, OpCmd::AutoEnd, nullptr},
                                 {17, OpCmd::AutoLine, nullptr}, {25, OpCmd::Delete, nullptr}};
    static const MsgFormat fmt = {2, 1, 2, ops, 6};
    return fmt;
}
inline const MsgFormat& format_th128() {
    static const OpInfo ops[] = {{7, OpCmd::SideLeft, nullptr}, {8, OpCmd::SideRight, nullptr},
                                 {9, OpCmd::SideLeft, nullptr}, {11, OpCmd::AutoEnd, nullptr},
                                 {17, OpCmd::AutoLine, nullptr}, {25, OpCmd::Delete, nullptr},
                                 {28, OpCmd::BubblePos, nullptr}};
    static const MsgFormat fmt = {2, 1, 2, ops, 7};
    return fmt;
}
inline const MsgFormat& format_th14() {
    static const OpInfo ops[] = {{7, OpCmd::SideLeft, nullptr}, {8, OpCmd::SideRight, nullptr},
                                 {9, OpCmd::SideLeft, nullptr}, {11, OpCmd::AutoEnd, nullptr},
                                 {17, OpCmd::AutoLine, nullptr}, {25, OpCmd::Delete, nullptr},
                                 {28, OpCmd::BubblePos, nullptr}, {32, OpCmd::BubbleShape, nullptr}};
    static const MsgFormat fmt = {2, 1, 2, ops, 8};
    return fmt;
}
inline const MsgFormat& format_th19() {
    static const OpInfo ops[] = {{7, OpCmd::SideLeft, nullptr}, {8, OpCmd::SideRight, nullptr},
                                 {9, OpCmd::SideLeft, nullptr}, {11, OpCmd::AutoEnd, nullptr},
                                 {17, OpCmd::AutoLine, nullptr}, {25, OpCmd::Delete, nullptr},
                                 {28, OpCmd::BubblePos, nullptr}, {32, OpCmd::BubbleShape, nullptr}};
    static const MsgFormat fmt = {2, 0x15, 2, ops, 8};
    return fmt;
}
inline const MsgFormat& format_end_th10() {
    static const OpInfo ops[] = {{3, OpCmd::AutoLine, nullptr}, {5, OpCmd::AutoEnd, nullptr},
                                 {6, OpCmd::AutoEnd, nullptr}, {9, OpCmd::AutoEnd, nullptr}};
    static const MsgFormat fmt = {2, 1, 2, ops, 4};
    return fmt;
}

// Dialogue format for a GPL game id ("th06".."th20"), mirrors msg_format_for().
inline const MsgFormat& dialogue_format_for(const std::string& game_id) {
    if (game_id == "th19") return format_th19();
    if (game_id == "th14" || game_id == "th15" || game_id == "th16" || game_id == "th17" || game_id == "th20") return format_th14();
    if (game_id == "th13") return format_th128();
    if (game_id == "th11" || game_id == "th12") return format_th11();
    if (game_id == "th10") return format_th10();
    if (game_id == "th09") return format_th09();
    if (game_id == "th08") return format_th08();
    return format_th06(); // th06, th07 and anything older share the hard-line format
}

// Bubble box padding used by thcrap's box_end() (TH13: 13, else 19 here;
// TH128's 24 only applies to th12.8, which this launcher does not ship).
inline unsigned int bubble_padding_for(const std::string& game_id) {
    return game_id == "th13" ? 13u : 19u;
}

// ---------------------------------------------------------------------------
// Which thcrap hook (if any) owns </path>.jdiff>, by basename — mirrors the
// registrations in thcrap_tsa's plugin init.
// ---------------------------------------------------------------------------

enum class JdiffKind { None, MsgDialogue, MsgEnding, EndText };

inline JdiffKind jdiff_kind_for_basename(std::string_view base_lower) {
    auto ends = [&](std::string_view suf) {
        return base_lower.size() >= suf.size() &&
               base_lower.compare(base_lower.size() - suf.size(), suf.size(), suf) == 0;
    };
    if (ends(".msg")) {
        if (!base_lower.empty() && base_lower[0] == 'e') return JdiffKind::MsgEnding;
        return JdiffKind::MsgDialogue; // p*.msg, s*.msg, msg*.msg, world*.msg, turtrial.msg
    }
    if (ends(".dat") && base_lower.size() > 3 && base_lower.compare(0, 3, "msg") == 0) {
        return JdiffKind::MsgDialogue; // th06-th08 dialogue lives in msg*.dat entries
    }
    if (ends(".end")) return JdiffKind::EndText;
    return JdiffKind::None;
}

inline std::string basename_lower(std::string_view path) {
    std::size_t slash = path.find_last_of("/\\");
    std::string base = (slash == std::string_view::npos) ? std::string(path)
                                                         : std::string(path.substr(slash + 1));
    for (char& c : base) {
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    }
    return base;
}

// ---------------------------------------------------------------------------
// patch_msg port.
// ---------------------------------------------------------------------------

namespace detail {

struct MsgCmd {
    uint16_t time = 0;
    uint8_t type = 0;
    std::vector<uint8_t> data;
    // Entry this command belongs to (input index); insertions inherit the
    // copied command's tag. Entry offsets are recomputed from tags at
    // serialization, so insertions/deletions cannot skew them.
    int entry = -1;
};

struct PatchState {
    const MsgFormat* fmt = nullptr;
    unsigned int bubble_padding = 19;
    const Json* diff_root = nullptr;
    const Json* diff_entry = nullptr;
    const Json* diff_lines = nullptr;
    int entry = -1;
    int time = -1;
    int ind = -1;
    int side = 0; // -1 left, 0 none, 1 right
    unsigned int line_widths[4] = {0, 0, 0, 0};
    const OpInfo* last_line_op = nullptr;
    long last_line_pos = -1;  // index into out
    long bubble_pos = -1;     // index into out of the BubblePos cmd
    std::size_t cur_line = 0;
    std::vector<MsgCmd> out;
};

inline const OpInfo* op_info_for(const MsgFormat& fmt, uint8_t op) {
    for (std::size_t i = 0; i < fmt.op_count; i++) {
        if (fmt.ops[i].op == op) return &fmt.ops[i];
    }
    return nullptr;
}

// thcrap's TL-note introducer; launcher engines cannot render notes.
inline constexpr char kTlnoteInline = 0x14;
inline constexpr char kTlnoteIndex = 0x12;

// Equivalent of patch_msg_state_t::diff_line_cur(): returns the trimmed line
// bytes for diff_lines[cur_line], or nullopt when the slot has no usable
// line (missing, non-string, or TSA-ruby-invalid).
inline std::optional<std::string> diff_line_cur(PatchState& st, int extra_param_len) {
    const Json* line_json = st.diff_lines ? st.diff_lines->index(st.cur_line) : nullptr;
    if (!line_json || !line_json->is_string()) return std::nullopt;
    std::string line = line_json->str;
    if (!line.empty() && line[0] == '|') {
        // TSA ruby syntax validation: a leading '|' must be followed by two
        // commas, else thcrap rejects the line (the game would crash).
        std::size_t p1 = line.find(',', 1);
        if (p1 == std::string::npos) return std::nullopt;
        if (line.find(',', p1 + 1) == std::string::npos) return std::nullopt;
    }
    // TL note: keep only the regular part (no note renderer on device).
    std::size_t note = line.find(kTlnoteInline);
    if (note != std::string::npos) line.resize(note);
    if (!line.empty() && line[0] == kTlnoteIndex) {
        // Pre-rendered index at line start: skip the introducer + its
        // UTF-8 codepoint, mirroring tlnote_find's i==0 split.
        std::size_t i = 1;
        if (i < line.size()) {
            unsigned char c = static_cast<unsigned char>(line[i]);
            std::size_t extra = (c >= 0xF0) ? 3 : (c >= 0xE0) ? 2 : (c >= 0xC0) ? 1 : 0;
            i += 1 + extra;
            if (i > line.size()) i = line.size();
        }
        line.erase(0, i);
    }
    // Trim to the last full codepoint fitting 0xFF - 1 - extra (plus NUL).
    std::size_t limit = static_cast<std::size_t>(0xFF - 1 - extra_param_len);
    if (line.size() > limit) {
        std::size_t cut = limit;
        while (cut > 0 && (static_cast<unsigned char>(line[cut]) & 0xC0) == 0x80) cut--;
        line.resize(cut);
    }
    return line;
}

// Equivalent of patch_msg_state_t::replace_line() + the two replacers.
// Writes the (encrypted) replacement text into out[pos]; hard lines keep a
// 4-byte prefix (side u16 preserved from the original when present, linenum
// u16 = cur_line).
inline void replace_line(PatchState& st, std::size_t pos, bool hard, const std::string& text) {
    MsgCmd& cmd = st.out[pos];
    // Bubble width bookkeeping happens on plain text, before encryption.
    if (st.bubble_pos >= 0 && !text.empty() && text[0] != '|' && st.cur_line < 4) {
        st.line_widths[st.cur_line] = detail::estimate_line_width(text);
    }
    std::vector<uint8_t> payload(text.begin(), text.end());
    payload.push_back(0);
    if (st.fmt->crypt != 0) crypt_line(payload.data(), payload.size(), st.fmt->crypt);
    if (hard) {
        std::vector<uint8_t> data(4, 0);
        if (cmd.data.size() >= 2) {
            data[0] = cmd.data[0];
            data[1] = cmd.data[1];
        }
        uint16_t linenum = static_cast<uint16_t>(st.cur_line);
        data[2] = static_cast<uint8_t>(linenum);
        data[3] = static_cast<uint8_t>(linenum >> 8);
        data.insert(data.end(), payload.begin(), payload.end());
        cmd.data = std::move(data);
    } else {
        cmd.data = std::move(payload);
    }
    st.last_line_pos = static_cast<long>(pos);
}

inline void box_end(PatchState& st);

inline bool op_auto_end(PatchState& st) {
    if (!st.last_line_op || st.last_line_op->cmd == OpCmd::AutoLine) box_end(st);
    return true;
}

// Equivalent of replace_next_diff_line(). Returns false when the command
// must be dropped from the output.
inline bool replace_next_diff_line(PatchState& st, std::size_t pos, const OpInfo* cur_op, bool hard) {
    if (cur_op && !(st.diff_lines && st.diff_lines->is_array())) {
        st.ind++;
        std::string key = std::to_string(st.time);
        if (cur_op->type) {
            key += '_';
            key += cur_op->type;
        }
        key += '_';
        key += std::to_string(st.ind);
        st.diff_lines = st.diff_entry ? st.diff_entry->find(key) : nullptr;
        if (st.diff_lines && st.diff_lines->is_object()) {
            st.diff_lines = st.diff_lines->find("lines");
        }
    }
    if (st.diff_lines && st.diff_lines->is_array()) {
        auto pl = diff_line_cur(st, hard ? 4 : 0);
        bool valid = pl.has_value();
        if (valid) {
            replace_line(st, pos, hard, *pl);
            st.last_line_op = cur_op;
        }
        st.cur_line++;
        return valid;
    }
    return true; // no diff for this box: keep the original line
}

inline void box_end(PatchState& st) {
    // thcrap returns here without the bubble shift or the state resets when
    // no line was ever replaced; mirror that exactly.
    if (!st.last_line_op) return;
    {
        bool hard = st.last_line_op->cmd == OpCmd::HardLine;
        while (st.diff_lines && st.diff_lines->is_array() && st.cur_line < st.diff_lines->size()) {
            auto pl = diff_line_cur(st, hard ? 4 : 0);
            if (pl) {
                // Insert a copy of the last line command after it, then
                // rewrite its text; the insert becomes the new "last line".
                std::size_t at = static_cast<std::size_t>(st.last_line_pos) + 1;
                MsgCmd copy = st.out[static_cast<std::size_t>(st.last_line_pos)];
                st.out.insert(st.out.begin() + static_cast<long>(at), std::move(copy));
                if (st.bubble_pos >= static_cast<long>(at)) st.bubble_pos++;
                replace_line(st, at, hard, *pl);
            }
            st.cur_line++;
        }
    }
    if (st.bubble_pos >= 0) {
        unsigned int box_len = 0;
        unsigned int largest = 0;
        for (std::size_t i = 0; i < 4; i++) {
            if (st.line_widths[i] > box_len) {
                box_len = st.line_widths[i];
                largest = static_cast<unsigned int>(i);
            }
            st.line_widths[i] = 0;
        }
        (void)largest;
        if (box_len > 512) box_len = 512; // text.anm limit, as in thcrap
        box_len += st.bubble_padding;
        float overhang = 0.0f;
        bool shift = false;
        if (st.side < 0) {
            MsgCmd& bp = st.out[static_cast<std::size_t>(st.bubble_pos)];
            if (bp.data.size() >= 8) {
                float x = read_f32(bp.data.data());
                overhang = (x + static_cast<float>(box_len)) - 640.0f;
                shift = overhang > 0.0f;
                if (shift) write_f32(bp.data.data(), x - overhang);
            }
        } else if (st.side > 0) {
            MsgCmd& bp = st.out[static_cast<std::size_t>(st.bubble_pos)];
            if (bp.data.size() >= 8) {
                float x = read_f32(bp.data.data());
                overhang = x - static_cast<float>(box_len);
                shift = overhang < 0.0f;
                if (shift) write_f32(bp.data.data(), x - overhang);
            }
        }
        (void)shift;
        st.bubble_pos = -1;
    }
    st.cur_line = 0;
    st.diff_lines = nullptr;
}

// Equivalent of process_op(). [pos] is the just-appended output command.
// Returns false when that command must be dropped.
inline bool process_op(const OpInfo* cur_op, PatchState& st, std::size_t pos) {
    switch (cur_op->cmd) {
        case OpCmd::Delete:
            return false;
        case OpCmd::SideLeft: {
            bool ret = op_auto_end(st);
            st.side = -1;
            return ret;
        }
        case OpCmd::SideRight: {
            bool ret = op_auto_end(st);
            st.side = 1;
            return ret;
        }
        case OpCmd::BubbleShape: {
            const MsgCmd& cmd = st.out[pos];
            if (cmd.data.size() >= 4) {
                uint32_t shape = read_u32(cmd.data.data());
                st.side = (shape & 1) ? 1 : -1;
            }
            return op_auto_end(st);
        }
        case OpCmd::BubblePos:
            st.bubble_pos = static_cast<long>(pos);
            return true;
        case OpCmd::AutoLine:
            if (st.last_line_op && st.last_line_op->cmd == OpCmd::HardLine) box_end(st);
            return replace_next_diff_line(st, pos, cur_op, false);
        case OpCmd::HardLine: {
            uint16_t linenum = 0;
            const MsgCmd& cmd = st.out[pos];
            if (cmd.data.size() >= 4) linenum = read_u16(cmd.data.data() + 2);
            if (linenum == 0) {
                box_end(st);
                if (st.last_line_op) {
                    const char* last_type = st.last_line_op->type;
                    const char* cur_type = cur_op->type;
                    bool reset = false;
                    if (!last_type && cur_type) reset = true;
                    else if (last_type && !cur_type) reset = true;
                    else if (last_type && cur_type && std::strcmp(last_type, cur_type) == 0) reset = true;
                    if (reset) st.ind = -1;
                }
            }
            st.cur_line = linenum;
            return replace_next_diff_line(st, pos, cur_op, true);
        }
        case OpCmd::AutoEnd:
            return op_auto_end(st);
        default:
            return true;
    }
}

} // namespace detail

// Applies a message .jdiff to a decrypted (raw file) msg buffer. Returns the
// patched file bytes, or nullopt when the input is malformed (caller keeps
// the original). [game_id] picks bubble padding ("th13" → 13, else 19).
inline std::optional<std::vector<uint8_t>> apply_msg_diff(
        const std::vector<uint8_t>& base, const Json& diff_root,
        const MsgFormat& fmt, unsigned int bubble_padding) {
    using namespace detail;
    if (base.size() < 4) return std::nullopt;
    uint32_t count = read_u32(base.data());
    if (count == 0 || count > 100000) return std::nullopt;
    // Layout (thcrap): count u32 at index 0, entry offsets start at uint32
    // index header_size_mul, stride entry_offset_mul; commands follow.
    std::size_t header_bytes =
        4 * (static_cast<std::size_t>(fmt.header_size_mul) +
             static_cast<std::size_t>(count) * fmt.entry_offset_mul);
    if (header_bytes > base.size()) return std::nullopt;

    // Parse the input command stream.
    std::vector<MsgCmd> cmds;
    std::vector<uint32_t> cmd_offsets;
    std::vector<uint32_t> entry_offsets_in(count, 0);
    for (uint32_t i = 0; i < count; i++) {
        std::size_t slot =
            4 * (static_cast<std::size_t>(fmt.header_size_mul) +
                 static_cast<std::size_t>(i) * fmt.entry_offset_mul);
        entry_offsets_in[i] = read_u32(base.data() + slot);
    }
    std::size_t pos = header_bytes;
    while (pos + 4 <= base.size()) {
        uint16_t time = read_u16(base.data() + pos);
        uint8_t type = base[pos + 2];
        uint8_t len = base[pos + 3];
        if (pos + 4 + len > base.size()) return std::nullopt;
        MsgCmd cmd;
        cmd.time = time;
        cmd.type = type;
        cmd.data.assign(base.begin() + static_cast<long>(pos) + 4,
                        base.begin() + static_cast<long>(pos) + 4 + len);
        cmds.push_back(std::move(cmd));
        cmd_offsets.push_back(static_cast<uint32_t>(pos));
        pos += 4 + len;
    }
    if (pos != base.size()) return std::nullopt; // trailing junk: refuse
    if (cmds.empty()) return std::nullopt;        // header-only: truncated input

    PatchState st;
    st.fmt = &fmt;
    st.bubble_padding = bubble_padding;
    st.diff_root = &diff_root;

    bool entry_new = true;
    for (std::size_t i = 0; i < cmds.size(); i++) {
        const MsgCmd& cmd_in = cmds[i];
        if (cmd_in.time == 0 && cmd_in.type == 0) {
            entry_new = true;
            box_end(st);
        }
        if (entry_new && cmd_in.type != 0) {
            for (uint32_t e = 0; e < count; e++) {
                if (cmd_offsets[i] == entry_offsets_in[e]) {
                    st.entry = static_cast<int>(e);
                    // diff_entry is the per-entry object, keyed by decimal index.
                    st.diff_entry = diff_root.find(std::to_string(e));
                    break;
                }
            }
            entry_new = false;
            st.time = -1;
        }
        if (static_cast<int>(cmd_in.time) != st.time) {
            st.time = cmd_in.time;
            st.ind = -1;
        }
        // Copy the command to the output (tagged with its entry), then let
        // the opcode handler rewrite or drop it.
        MsgCmd copy = cmd_in;
        copy.entry = st.entry;
        st.out.push_back(std::move(copy));
        const OpInfo* cur_op = op_info_for(fmt, cmd_in.type);
        bool advance = true;
        if (cur_op && st.diff_entry && st.diff_entry->is_object()) {
            std::size_t out_pos = st.out.size() - 1;
            advance = process_op(cur_op, st, out_pos);
            if (!advance) {
                // The handled command is still the last output element:
                // process_op's box_end() insertions all land before it.
                st.out.pop_back();
                if (st.last_line_pos >= static_cast<long>(st.out.size()))
                    st.last_line_pos = static_cast<long>(st.out.size()) - 1;
                if (st.bubble_pos >= static_cast<long>(st.out.size())) st.bubble_pos = -1;
            }
        }
        (void)advance;
    }
    box_end(st);

    // Serialize: header (copied, with recomputed entry offsets) + commands.
    std::vector<uint8_t> result(base.begin(), base.begin() + static_cast<long>(header_bytes));
    // Byte offset of the first output command of each entry (by tag).
    std::vector<uint32_t> entry_byte_offset(count, 0);
    std::vector<char> entry_found(count, 0);
    uint32_t cursor = static_cast<uint32_t>(header_bytes);
    for (const MsgCmd& cmd : st.out) {
        if (cmd.entry >= 0 && static_cast<uint32_t>(cmd.entry) < count &&
            !entry_found[static_cast<std::size_t>(cmd.entry)]) {
            entry_found[static_cast<std::size_t>(cmd.entry)] = 1;
            entry_byte_offset[static_cast<std::size_t>(cmd.entry)] = cursor;
        }
        cursor += 4 + static_cast<uint32_t>(cmd.data.size());
        if (cursor < static_cast<uint32_t>(header_bytes) || cursor > 0x7FFFFFFFu) return std::nullopt;
    }
    for (uint32_t e = 0; e < count; e++) {
        if (!entry_found[e]) continue;
        std::size_t slot =
            4 * (static_cast<std::size_t>(fmt.header_size_mul) +
                 static_cast<std::size_t>(e) * fmt.entry_offset_mul);
        write_u32(result.data() + slot, entry_byte_offset[e]);
    }
    for (const MsgCmd& cmd : st.out) {
        result.push_back(static_cast<uint8_t>(cmd.time));
        result.push_back(static_cast<uint8_t>(cmd.time >> 8));
        result.push_back(cmd.type);
        if (cmd.data.size() > 0xFF) return std::nullopt;
        result.push_back(static_cast<uint8_t>(cmd.data.size()));
        result.insert(result.end(), cmd.data.begin(), cmd.data.end());
    }
    return result;
}

// ---------------------------------------------------------------------------
// patch_end_th06 port: TH06/TH07 ending text files.
// The file is a sequence of C-style lines: text lines separated by '@'
// marker lines ("\n@...\n" style boundaries handled exactly like thcrap).
// The diff object is keyed by a running line counter; each value's "lines"
// array replaces the original lines up to the next '@'.
// ---------------------------------------------------------------------------

inline std::optional<std::vector<uint8_t>> apply_end_th06_diff(
        const std::vector<uint8_t>& base, const Json& diff_root) {
    if (base.size() > 8u * 1024u * 1024u) return std::nullopt;
    std::vector<uint8_t> out;
    out.reserve(base.size() + 4096);
    std::size_t lc = 0;
    std::size_t advanced = 0;
    auto at_sign = [&](std::size_t p) -> bool {
        if (p >= base.size()) return false;
        if (base[p] != '@') return false;
        if (p == 0) return true;
        return (base[p - 1] & 0x80) == 0;
    };
    auto find_byte = [&](uint8_t needle, std::size_t from) -> std::size_t {
        for (std::size_t i = from; i < base.size(); i++) {
            if (base[i] == needle) return i;
        }
        return base.size();
    };
    while (advanced < base.size()) {
        if (!at_sign(advanced)) {
            const Json* patched = diff_root.find(std::to_string(lc));
            const Json* lines = patched ? patched->find("lines") : nullptr;
            if (!lines) {
                while (advanced < base.size() && !at_sign(advanced)) {
                    std::size_t line_len = 0;
                    while (advanced + line_len < base.size() && base[advanced + line_len] != 0) line_len++;
                    out.insert(out.end(), base.begin() + static_cast<long>(advanced),
                               base.begin() + static_cast<long>(advanced + line_len));
                    out.push_back(0);
                    out.push_back('\n');
                    std::size_t step = line_len + 2;
                    if (advanced + step > base.size()) step = base.size() - advanced;
                    advanced += step;
                    lc++;
                }
                continue;
            }
            if (lines->is_array()) {
                for (const Json& line : lines->items) {
                    if (!line.is_string()) continue;
                    out.insert(out.end(), line.str.begin(), line.str.end());
                    out.push_back(0);
                    out.push_back('\n');
                    if (out.size() > base.size() * 4 + 65536) return std::nullopt;
                }
            }
            // Skip the original lines up to (not including) the next '@'
            // marker (an '@' whose preceding byte is not a Shift-JIS trail
            // byte), counting the skipped lines' '\n's like thcrap does.
            std::size_t scan = advanced;
            while (scan < base.size()) {
                if (base[scan] == '@' && (scan == 0 || (base[scan - 1] & 0x80) == 0)) break;
                scan++;
            }
            for (std::size_t p = advanced; p < scan; p++) {
                if (base[p] == '\n') lc++;
            }
            advanced = scan;
            if (advanced >= base.size()) break;
        } else {
            std::size_t nl = find_byte('\n', advanced);
            std::size_t next = (nl < base.size()) ? nl + 1 : base.size();
            out.insert(out.end(), base.begin() + static_cast<long>(advanced),
                       base.begin() + static_cast<long>(next));
            advanced = next;
            lc++;
        }
    }
    return out;
}

// ---------------------------------------------------------------------------
// Host-facing convenience: decide by engine-requested path, fetch the jdiff
// through the host's overlay reader, patch [data] in place. Returns true
// when a diff was applied.
//   read_overlay(rel) -> file bytes for an overlay-relative candidate name
//                        (e.g. "st01a.msg.jdiff"), or nullopt when absent.
// The full engine path is tried first, then the basename — the same order
// the hosts probe verbatim overlays.
// ---------------------------------------------------------------------------

using OverlayReader = std::function<std::optional<std::vector<uint8_t>>(const std::string&)>;

inline bool apply_jdiff_if_present(const std::string& game_id, const std::string& engine_path,
                                   std::vector<uint8_t>& data, const OverlayReader& read_overlay) {
    std::string base = basename_lower(engine_path);
    JdiffKind kind = jdiff_kind_for_basename(base);
    if (kind == JdiffKind::None || data.empty()) return false;
    std::optional<std::vector<uint8_t>> jdiff_data;
    jdiff_data = read_overlay(engine_path + ".jdiff");
    if (!jdiff_data) jdiff_data = read_overlay(base + ".jdiff");
    if (!jdiff_data) return false;
    std::string text(jdiff_data->begin(), jdiff_data->end());
    auto root = parse_json(text);
    if (!root || !root->is_object()) return false;
    std::optional<std::vector<uint8_t>> patched;
    if (kind == JdiffKind::EndText) {
        patched = apply_end_th06_diff(data, *root);
    } else {
        const MsgFormat& fmt = (kind == JdiffKind::MsgEnding)
                                   ? format_end_th10()
                                   : dialogue_format_for(game_id);
        patched = apply_msg_diff(data, *root, fmt, bubble_padding_for(game_id));
    }
    if (!patched) return false;
    data = std::move(*patched);
    return true;
}

} // namespace msg_jdiff

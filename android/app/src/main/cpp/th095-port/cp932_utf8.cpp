// CP932 (Windows-31J) -> UTF-8. See cp932_utf8.hpp for why this exists
// (bionic ships no iconv). The double-byte mapping lives in
// cp932_table.inc, generated from the standard CP932 character-set
// mapping: 60 lead bytes (0x81-0x9F, 0xE0-0xFC) x 188 trail bytes
// (0x40-0x7E, 0x80-0xFC), value = Unicode BMP code point, 0 = undefined.

#include "cp932_utf8.hpp"

#include "cp932_table.inc"

namespace {

// Trail byte -> column index, or 0xFFFF when the byte cannot trail.
unsigned TrailIndex(unsigned char t)
{
    if (t >= 0x40 && t <= 0x7E) return t - 0x40;
    if (t >= 0x80 && t <= 0xFC) return static_cast<unsigned>(t - 0x80) + 63;
    return 0xFFFF;
}

// Lead byte -> row index, or -1 when the byte cannot lead.
int LeadIndex(unsigned char l)
{
    if (l >= 0x81 && l <= 0x9F) return l - 0x81;
    if (l >= 0xE0 && l <= 0xFC) return static_cast<int>(l - 0xE0) + 31;
    return -1;
}

void AppendUtf8(std::string &out, unsigned cp)
{
    if (cp < 0x80)
    {
        out.push_back(static_cast<char>(cp));
    }
    else if (cp < 0x800)
    {
        out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    }
    else
    {
        out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    }
}

}  // namespace

std::string Cp932ToUtf8(const char *text, size_t length)
{
    if (text == NULL || length == 0) return std::string();

    std::string out;
    out.reserve(length * 2);
    size_t i = 0;
    while (i < length)
    {
        const unsigned char c = static_cast<unsigned char>(text[i]);
        if (c < 0x80)
        {
            // ASCII.
            out.push_back(static_cast<char>(c));
            ++i;
            continue;
        }
        if (c >= 0xA1 && c <= 0xDF)
        {
            // Single-byte half-width katakana: U+FF61 .. U+FF9F.
            AppendUtf8(out, 0xFF61 + (c - 0xA1));
            ++i;
            continue;
        }
        if (i + 1 >= length)
        {
            // Truncated double-byte sequence: raw fallback, like iconv.
            return std::string(text, length);
        }
        const int lead = LeadIndex(c);
        const unsigned trail = TrailIndex(static_cast<unsigned char>(text[i + 1]));
        if (lead < 0 || trail >= 188)
        {
            return std::string(text, length);
        }
        const unsigned short cp = kCp932Db[lead][trail];
        if (cp == 0)
        {
            // Undefined sequence: raw fallback, like iconv.
            return std::string(text, length);
        }
        AppendUtf8(out, cp);
        i += 2;
    }
    return out;
}

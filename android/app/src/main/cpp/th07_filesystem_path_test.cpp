#include "th07_filesystem_path.hpp"

#include <string_view>

int main() {
    using th07::android_filesystem::archive_entry_name;
    if (archive_entry_name("data\\stage\\stg1.ecl") != "stg1.ecl") return 1;
    if (archive_entry_name("data/stage/stg1.ecl") != "stg1.ecl") return 2;
    if (archive_entry_name("stg1.ecl") != "stg1.ecl") return 3;
    if (archive_entry_name("data\\stage/") != "") return 4;
    if (archive_entry_name("") != std::string_view{}) return 5;
    return 0;
}

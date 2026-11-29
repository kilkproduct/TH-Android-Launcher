# Native TH06 gameplay engine: platform-free simulation + SDL3 host layer.
# Authored in this repository (no upstream engine is vendored): sim.cpp owns
# the danmaku rules, renderer.cpp the presentation, data.cpp re-validates the
# six user-imported PBG3 archives, main.cpp the SDL callback loop.
include(${CMAKE_CURRENT_LIST_DIR}/sdl3_build.cmake)

set(TH06_DIR "${CMAKE_CURRENT_LIST_DIR}/th06")
add_library(th06main SHARED
    "${TH06_DIR}/main.cpp"
    "${TH06_DIR}/renderer.cpp"
    "${TH06_DIR}/sim.cpp"
    "${TH06_DIR}/data.cpp"
    "${CMAKE_CURRENT_LIST_DIR}/pbg3_validator.cpp"
)
target_include_directories(th06main PRIVATE "${CMAKE_CURRENT_LIST_DIR}" "${TH06_DIR}")
target_compile_options(th06main PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion)
target_link_libraries(th06main PRIVATE SDL3::SDL3 SDL3_ttf::SDL3_ttf log android)

foreach(target_name IN ITEMS th06main SDL3-shared SDL3_ttf-shared)
    if(TARGET ${target_name})
        target_link_options(${target_name} PRIVATE -Wl,-z,max-page-size=16384)
    endif()
endforeach()

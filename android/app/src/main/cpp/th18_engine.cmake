# Clean-Room Touhou 18: Unconnected Marketeers Native Android Engine (libth18.so)
#
# Built 100% from original clean-room C++17 code using SDL3, SDL3_ttf, OpenGL ES 3.0,
# and the shared THA1 streaming archive reader (`tha1_archive.cpp`). Zero upstream
# unlicensed code and zero bundled retail assets.

if(ANDROID)
    add_library(th18 SHARED
        ${CMAKE_CURRENT_SOURCE_DIR}/tha1_archive.cpp
        ${CMAKE_CURRENT_SOURCE_DIR}/th18/th18_assets.cpp
        ${CMAKE_CURRENT_SOURCE_DIR}/th18/th18_sim.cpp
        ${CMAKE_CURRENT_SOURCE_DIR}/th18/th18_renderer.cpp
        ${CMAKE_CURRENT_SOURCE_DIR}/th18/th18_android_main.cpp
    )

    target_include_directories(th18 PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}
        ${CMAKE_CURRENT_SOURCE_DIR}/th18
    )

    target_compile_features(th18 PRIVATE cxx_std_17)
    target_compile_options(th18 PRIVATE -Wall -Wextra -Werror)
    target_link_options(th18 PRIVATE -Wl,-z,max-page-size=16384)

    target_link_libraries(th18 PRIVATE
        SDL3::SDL3
        SDL3_ttf::SDL3_ttf
        GLESv3
        android
        log
    )
endif()

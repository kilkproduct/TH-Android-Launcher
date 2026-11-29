cmake_minimum_required(VERSION 3.22)
project(th06_import_validation LANGUAGES CXX)
include(CTest)
add_executable(pbg3_validator_test
    ../android/app/src/main/cpp/pbg3_validator.cpp
    ../android/app/src/main/cpp/pbg3_validator_test.cpp)
target_include_directories(pbg3_validator_test PRIVATE ../android/app/src/main/cpp)
target_compile_features(pbg3_validator_test PRIVATE cxx_std_17)
target_compile_options(pbg3_validator_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG)
add_test(NAME pbg3_validator COMMAND pbg3_validator_test)

add_executable(pbg4_validator_test
    ../android/app/src/main/cpp/pbg4_validator.cpp
    ../android/app/src/main/cpp/pbg4_validator_test.cpp)
target_include_directories(pbg4_validator_test PRIVATE ../android/app/src/main/cpp)
target_compile_features(pbg4_validator_test PRIVATE cxx_std_17)
target_compile_options(pbg4_validator_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG)
add_test(NAME pbg4_validator COMMAND pbg4_validator_test)

add_executable(th07_filesystem_path_test
    ../android/app/src/main/cpp/th07_filesystem_path_test.cpp)
target_include_directories(th07_filesystem_path_test PRIVATE ../android/app/src/main/cpp)
target_compile_features(th07_filesystem_path_test PRIVATE cxx_std_17)
target_compile_options(th07_filesystem_path_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG)
add_test(NAME th07_filesystem_path COMMAND th07_filesystem_path_test)

add_executable(th06_sim_test
    ../android/app/src/main/cpp/th06/sim.cpp
    ../android/app/src/main/cpp/th06/sim_test.cpp)
target_include_directories(th06_sim_test PRIVATE ../android/app/src/main/cpp/th06)
target_compile_features(th06_sim_test PRIVATE cxx_std_17)
target_compile_options(th06_sim_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG)
add_test(NAME th06_sim COMMAND th06_sim_test)

add_executable(th06_data_test
    ../android/app/src/main/cpp/th06/data.cpp
    ../android/app/src/main/cpp/pbg3_validator.cpp
    ../android/app/src/main/cpp/th06/data_test.cpp)
target_include_directories(th06_data_test PRIVATE ../android/app/src/main/cpp ../android/app/src/main/cpp/th06)
target_compile_features(th06_data_test PRIVATE cxx_std_17)
target_compile_options(th06_data_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG)
add_test(NAME th06_data COMMAND th06_data_test)

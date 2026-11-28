cmake_minimum_required(VERSION 3.22)
project(th06_import_validation LANGUAGES CXX)
include(CTest)
add_executable(pbg3_validator_test
    ../android/app/src/main/cpp/pbg3_validator.cpp
    ../android/app/src/main/cpp/pbg3_validator_test.cpp)
target_include_directories(pbg3_validator_test PRIVATE ../android/app/src/main/cpp)
target_compile_features(pbg3_validator_test PRIVATE cxx_std_17)
target_compile_options(pbg3_validator_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion)
add_test(NAME pbg3_validator COMMAND pbg3_validator_test)

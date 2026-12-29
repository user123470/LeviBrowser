cmake_minimum_required(VERSION 3.22)
project(LeviBrowser LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)

include(FetchContent)
# Only headers are needed, so SOURCE_SUBDIR points to a folder without CMakeLists.
FetchContent_Declare(sdk GIT_REPOSITORY https://github.com/LiteLDev/preloader-android.git
                     GIT_TAG main SOURCE_SUBDIR include)
FetchContent_Declare(fmt GIT_REPOSITORY https://github.com/fmtlib/fmt.git
                     GIT_TAG 11.2.0 SOURCE_SUBDIR include)
FetchContent_MakeAvailable(sdk fmt)

# Stub: only records the dependency on libpreloader.so.
# LeviLauncher provides the real symbols at runtime.
file(WRITE ${CMAKE_BINARY_DIR}/stub.cpp "")
add_library(preloader SHARED ${CMAKE_BINARY_DIR}/stub.cpp)
target_link_options(preloader PRIVATE -Wl,-soname,libpreloader.so)

add_library(LeviBrowser SHARED src/mod.cpp)
target_include_directories(LeviBrowser PRIVATE ${sdk_SOURCE_DIR}/include
                           ${fmt_SOURCE_DIR}/include ${CMAKE_BINARY_DIR}/../gen)
target_compile_definitions(LeviBrowser PRIVATE FMT_HEADER_ONLY=1)
target_link_options(LeviBrowser PRIVATE -Wl,--no-as-needed -Wl,-z,max-page-size=16384)
target_link_libraries(LeviBrowser PRIVATE preloader log)

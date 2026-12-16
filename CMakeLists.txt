cmake_minimum_required(VERSION 3.22)
project(PersonalWatchtower LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(json_dir "${CMAKE_CURRENT_BINARY_DIR}/include")
file(MAKE_DIRECTORY "${json_dir}/nlohmann")
file(DOWNLOAD
    "https://raw.githubusercontent.com/nlohmann/json/v3.11.3/single_include/nlohmann/json.hpp"
    "${json_dir}/nlohmann/json.hpp"
    EXPECTED_HASH SHA256=9bea4c8066ef4a1c206b2be5a36302f8926f7fdc6087af5d20b417d0cf103ea6
    TLS_VERIFY ON)
set(sqlite_dir "${CMAKE_CURRENT_BINARY_DIR}/sqlite-amalgamation-3500400")
file(DOWNLOAD
    "https://www.sqlite.org/2025/sqlite-amalgamation-3500400.zip"
    "${CMAKE_CURRENT_BINARY_DIR}/sqlite.zip"
    EXPECTED_HASH SHA256=1d3049dd0f830a025a53105fc79fd2ab9431aea99e137809d064d8ee8356b032
    TLS_VERIFY ON)
file(ARCHIVE_EXTRACT INPUT "${CMAKE_CURRENT_BINARY_DIR}/sqlite.zip" DESTINATION "${CMAKE_CURRENT_BINARY_DIR}")
add_library(cache_sqlite STATIC "${sqlite_dir}/sqlite3.c")
target_include_directories(cache_sqlite PUBLIC "${sqlite_dir}")
target_compile_definitions(cache_sqlite PRIVATE SQLITE_OMIT_LOAD_EXTENSION SQLITE_TEMP_STORE=3)
set_target_properties(cache_sqlite PROPERTIES POSITION_INDEPENDENT_CODE ON C_VISIBILITY_PRESET hidden)
add_library(watchtower_core STATIC core/feed.cpp core/cache.cpp)
target_link_libraries(watchtower_core PRIVATE cache_sqlite)
target_include_directories(watchtower_core PUBLIC core PRIVATE "${json_dir}")
set_target_properties(watchtower_core PROPERTIES POSITION_INDEPENDENT_CODE ON)

if(ANDROID)
    add_library(watchtower SHARED app/src/main/cpp/android.cpp)
    target_link_libraries(watchtower PRIVATE watchtower_core)
else()
    enable_testing()
    add_executable(feed_test tests/feed_test.cpp)
    target_link_libraries(feed_test PRIVATE watchtower_core)
    add_test(NAME feed COMMAND feed_test)
    add_executable(cache_test tests/cache_test.cpp)
    target_include_directories(cache_test PRIVATE "${json_dir}")
    target_link_libraries(cache_test PRIVATE watchtower_core)
    add_test(NAME cache COMMAND cache_test)
endif()

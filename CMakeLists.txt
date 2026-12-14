cmake_minimum_required(VERSION 3.22)
project(PersonalWatchtower LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(json_dir "${CMAKE_CURRENT_BINARY_DIR}/include")
file(MAKE_DIRECTORY "${json_dir}/nlohmann")
file(DOWNLOAD
    "https://raw.githubusercontent.com/nlohmann/json/v3.11.3/single_include/nlohmann/json.hpp"
    "${json_dir}/nlohmann/json.hpp"
    EXPECTED_HASH SHA256=9bea4c8066ef4a1c206b2be5a36302f8926f7fdc6087af5d20b417d0cf103ea6
    TLS_VERIFY ON)
add_library(watchtower_core STATIC core/feed.cpp)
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
endif()

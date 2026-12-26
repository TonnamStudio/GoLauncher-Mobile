cmake_minimum_required(VERSION 3.22.1)
project("golauncher_game_bridge" LANGUAGES CXX)

add_library(
    golauncher_game_bridge
    SHARED
    golauncher_game_bridge.cpp
)

# Android 15+ 16KB memory page alignment + link time optimization
target_link_options(
    golauncher_game_bridge
    PRIVATE
    "-Wl,-z,max-page-size=16384"
)

find_library(log-lib log)
find_library(android-lib android)
find_library(egl-lib EGL)
find_library(gles3-lib GLESv3)
find_library(dl-lib dl)

target_link_libraries(
    golauncher_game_bridge
    ${log-lib}
    ${android-lib}
    ${egl-lib}
    ${gles3-lib}
    ${dl-lib}
)

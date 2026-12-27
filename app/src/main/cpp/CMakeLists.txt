cmake_minimum_required(VERSION 3.22.1)
project("pojavexec" LANGUAGES CXX)

add_library(
    pojavexec
    SHARED
    golauncher_game_bridge.cpp
)

# Android 15+ 16KB memory page alignment + global symbol export for LWJGL3/GLFW dlsym
target_link_options(
    pojavexec
    PRIVATE
    "-Wl,-z,max-page-size=16384"
)

find_library(log-lib log)
find_library(android-lib android)
find_library(egl-lib EGL)
find_library(gles3-lib GLESv3)
find_library(dl-lib dl)

target_link_libraries(
    pojavexec
    ${log-lib}
    ${android-lib}
    ${egl-lib}
    ${gles3-lib}
    ${dl-lib}
)

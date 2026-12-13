cmake_minimum_required(VERSION 3.18)
project(polish_swipe LANGUAGES CXX)
add_library(polish_swipe SHARED hybrid.cpp openswipe/swipe_layout.cpp
    openswipe/swipe_net.cpp openswipe/swipe_beam.cpp)
target_include_directories(polish_swipe PRIVATE openswipe)
target_compile_features(polish_swipe PRIVATE cxx_std_20)
target_compile_options(polish_swipe PRIVATE -O3 -fexceptions)
target_link_options(polish_swipe PRIVATE "-Wl,-z,max-page-size=16384")

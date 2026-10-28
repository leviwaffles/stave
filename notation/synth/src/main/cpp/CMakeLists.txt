cmake_minimum_required(VERSION 3.22.1)
project(stavesynth CXX)

find_package(oboe REQUIRED CONFIG)

add_library(stavesynth SHARED synth.cpp)
target_compile_features(stavesynth PRIVATE cxx_std_17)
# stb_vorbis and TinySoundFont are third-party single-file libraries: keep their warnings quiet.
target_compile_options(stavesynth PRIVATE -O3 -ffast-math -Wno-unused-function -Wno-unused-variable -Wno-unused-but-set-variable)
target_link_libraries(stavesynth oboe::oboe android log)

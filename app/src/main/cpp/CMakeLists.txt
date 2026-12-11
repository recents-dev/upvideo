cmake_minimum_required(VERSION 3.22.1)
project(upvideo)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_FLAGS_DEBUG "-O3")

set(ncnn_DIR ${CMAKE_CURRENT_SOURCE_DIR}/ncnn/${ANDROID_ABI}/lib/cmake/ncnn)
find_package(ncnn REQUIRED)

add_library(upscaler SHARED upscaler.cpp)
target_link_libraries(upscaler ncnn android jnigraphics log)

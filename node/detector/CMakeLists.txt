cmake_minimum_required(VERSION 3.16)
project(iris-detector LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

find_package(ncnn REQUIRED)

add_executable(iris-detector src/main.cpp)
target_link_libraries(iris-detector PRIVATE ncnn)
target_compile_options(iris-detector PRIVATE -O2 -Wall -Wextra -Wpedantic)

if(UNIX AND NOT APPLE)
    target_link_libraries(iris-detector PRIVATE pthread)
endif()

install(TARGETS iris-detector RUNTIME DESTINATION bin)

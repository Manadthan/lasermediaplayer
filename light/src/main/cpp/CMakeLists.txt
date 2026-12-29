# LMP Light (FEAT-030a2) — liblmplight.so : décodeurs intégrés MPEG-2 (lmp_mpeg2.c + JNI) et AC-3 (lmp_ac3.c, FEAT-105) liés à FFmpeg réduit
# (libavcodec.a + libavutil.a de light/ffmpeg/build.sh, statiques PIC). Seule bibliothèque native de Light.
# Android (arm64-v8a) : construit par AGP (externalNativeBuild). Hôte (tests JVM A1 / A2) : tâche :light:hostNative.
cmake_minimum_required(VERSION 3.22)
project(lmplight C)

set(FFMPEG_PREFIX "" CACHE PATH "FFmpeg installé par light/ffmpeg/build.sh")
if(NOT EXISTS "${FFMPEG_PREFIX}/lib/libavcodec.a")
  message(FATAL_ERROR "FFmpeg absent de '${FFMPEG_PREFIX}' (light/ffmpeg/build.sh)")
endif()

set(DVDNAV_PREFIX "" CACHE PATH "libdvdread+libdvdnav installés par light/dvdnav/build.sh")
if(NOT EXISTS "${DVDNAV_PREFIX}/lib/libdvdnav.a")
  message(FATAL_ERROR "libdvdnav absent de '${DVDNAV_PREFIX}' (light/dvdnav/build.sh)")
endif()

add_library(lmplight SHARED lmp_mpeg2.c lmp_jni.c lmp_ac3.c lmp_display.c lmp_dvdnav.c)
set_target_properties(lmplight PROPERTIES C_STANDARD 11 C_VISIBILITY_PRESET hidden)
target_compile_options(lmplight PRIVATE -O2 -Wall -ffunction-sections -fdata-sections)
target_include_directories(lmplight PRIVATE "${FFMPEG_PREFIX}/include" "${DVDNAV_PREFIX}/include")
target_link_libraries(lmplight PRIVATE
  "${FFMPEG_PREFIX}/lib/libavcodec.a" "${FFMPEG_PREFIX}/lib/libavutil.a"
  "${DVDNAV_PREFIX}/lib/libdvdnav.a" "${DVDNAV_PREFIX}/lib/libdvdread.a" m)
# n'exporter que le JNI ; ne garder que ce que les décodeurs et libdvdnav atteignent
target_link_options(lmplight PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,noexecstack -Wl,--no-undefined)

if(ANDROID)
  target_link_libraries(lmplight PRIVATE android EGL)
  target_link_options(lmplight PRIVATE -Wl,-z,max-page-size=16384)
else()
  find_package(JNI REQUIRED)
  target_include_directories(lmplight PRIVATE ${JNI_INCLUDE_DIRS})
  find_package(Threads REQUIRED)
  target_link_libraries(lmplight PRIVATE Threads::Threads)
endif()

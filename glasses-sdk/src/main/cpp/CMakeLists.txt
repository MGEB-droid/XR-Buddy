cmake_minimum_required(VERSION 3.22.1)
project(glasses_native)

# XR Buddy's own UVC capture (camera peek without the VITURE SDK). Always built.
add_library(uvc_capture SHARED uvc_capture.cpp)
target_link_options(uvc_capture PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(uvc_capture android log)

# Optional JNI bridge over VITURE's proprietary libglasses: built only when the library and its
# headers were copied from the VITURE SDK (see docs/BUILDING.md). They are not in the repository.
set(JNILIBS_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}")
set(INCLUDE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/include")
if(EXISTS "${JNILIBS_DIR}/libglasses.so" AND EXISTS "${INCLUDE_DIR}/viture_glasses_provider.h")
    add_library(glasses SHARED IMPORTED)
    set_target_properties(glasses PROPERTIES IMPORTED_LOCATION "${JNILIBS_DIR}/libglasses.so")

    add_library(glasses_bridge SHARED glasses_bridge.cpp)
    target_include_directories(glasses_bridge PRIVATE ${INCLUDE_DIR})
    # 16 KB page size compatibility (required for Android 15+ devices).
    target_link_options(glasses_bridge PRIVATE "-Wl,-z,max-page-size=16384")
    target_link_libraries(glasses_bridge glasses android log)
endif()

cmake_minimum_required(VERSION 3.22.1)

project(weave_bridge C)

add_library(clash SHARED IMPORTED)
set_target_properties(
    clash
    PROPERTIES
    IMPORTED_LOCATION "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libclash.so"
    IMPORTED_NO_SONAME TRUE
)

add_library(bridge SHARED weave_bridge.c)

if(NOT WEAVE_CORE_REVISION)
    message(FATAL_ERROR "WEAVE_CORE_REVISION is not set")
endif()
target_compile_definitions(bridge PRIVATE "CORE_REVISION=\"${WEAVE_CORE_REVISION}\"")

target_compile_options(
    bridge
    PRIVATE
    -O2
    -Wall
    -Wextra
    -Werror
    -fstack-protector-strong
    -D_FORTIFY_SOURCE=2
)

target_link_options(
    bridge
    PRIVATE
    "-Wl,-z,relro"
    "-Wl,-z,now"
    "-Wl,--no-undefined"
)

target_link_libraries(bridge PRIVATE clash log)

if(WEAVE_RUST_SUBSCRIPTION_ARCHIVES)
    set(subscription_archive "${WEAVE_RUST_SUBSCRIPTION_ARCHIVES}/${ANDROID_ABI}/libweave_subscription_envelope.a")
    if(NOT EXISTS "${subscription_archive}")
        message(FATAL_ERROR "Missing experimental Rust archive: ${subscription_archive}")
    endif()
    add_library(weave_subscription_rust STATIC IMPORTED)
    set_target_properties(weave_subscription_rust PROPERTIES IMPORTED_LOCATION "${subscription_archive}")
    target_sources(bridge PRIVATE weave_subscription_jni.c)
    target_link_options(bridge PRIVATE "-Wl,--exclude-libs,libweave_subscription_envelope.a")
    target_link_libraries(bridge PRIVATE weave_subscription_rust dl m)
endif()

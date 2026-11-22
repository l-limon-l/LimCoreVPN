# The files the app runs next to LimCore.exe, in resources/ of the build folder (and of the
# installed app): limcore-core.exe (native/libcore built for Windows), wintun.dll (Xray's TUN)
# and the geo data. Wintun and the geo files are downloaded once and checked by SHA-256.
# On Linux: limcore-core and the geo data (Xray's TUN needs no driver there).

set(LIMCORE_RESOURCES_DIR "${CMAKE_BINARY_DIR}/resources")
set(LIMCORE_REPO "${CMAKE_CURRENT_SOURCE_DIR}/..")
set(LIMCORE_DOWNLOADS "${CMAKE_BINARY_DIR}/downloads")
file(MAKE_DIRECTORY "${LIMCORE_RESOURCES_DIR}" "${LIMCORE_DOWNLOADS}")

# Downloads [url] into [dest] unless a file with [sha256] is already there.
function(limcore_fetch url dest sha256)
    if(EXISTS "${dest}")
        file(SHA256 "${dest}" have)
        if(have STREQUAL sha256)
            return()
        endif()
    endif()
    message(STATUS "Downloading ${url}")
    file(DOWNLOAD "${url}" "${dest}.part" EXPECTED_HASH SHA256=${sha256} TLS_VERIFY ON STATUS status)
    list(GET status 0 code)
    if(NOT code EQUAL 0)
        file(REMOVE "${dest}.part")
        message(FATAL_ERROR "${url}: ${status}")
    endif()
    file(RENAME "${dest}.part" "${dest}")
endfunction()

# Wintun (wintun.net, signed by WireGuard LLC), checked by the DLL's SHA-256. Taken from
# LIMCORE_WINTUN_DLL, else from the hev-socks5-tunnel submodule (it ships the same file), else
# downloaded from wintun.net.
if(WIN32)
set(WINTUN_VERSION 0.14.1)
set(WINTUN_DLL_SHA256 e5da8447dc2c320edc0fc52fa01885c103de8c118481f683643cacc3220dafce)
set(wintun_dll "${LIMCORE_RESOURCES_DIR}/wintun.dll")
set(wintun_ok FALSE)
if(EXISTS "${wintun_dll}")
    file(SHA256 "${wintun_dll}" have)
    if(have STREQUAL WINTUN_DLL_SHA256)
        set(wintun_ok TRUE)
    endif()
endif()
if(NOT wintun_ok)
    set(wintun_submodule "${LIMCORE_REPO}/native/hev-socks5-tunnel/third-part/wintun/bin/wintun.dll")
    if(DEFINED ENV{LIMCORE_WINTUN_DLL})
        file(COPY_FILE "$ENV{LIMCORE_WINTUN_DLL}" "${wintun_dll}")
    elseif(EXISTS "${wintun_submodule}")
        file(COPY_FILE "${wintun_submodule}" "${wintun_dll}")
    else()
        message(STATUS "Downloading wintun-${WINTUN_VERSION}.zip")
        file(DOWNLOAD "https://www.wintun.net/builds/wintun-${WINTUN_VERSION}.zip" "${LIMCORE_DOWNLOADS}/wintun.zip" TLS_VERIFY ON STATUS status)
        list(GET status 0 code)
        if(NOT code EQUAL 0)
            message(FATAL_ERROR "wintun.net: ${status}")
        endif()
        file(ARCHIVE_EXTRACT INPUT "${LIMCORE_DOWNLOADS}/wintun.zip" DESTINATION "${LIMCORE_DOWNLOADS}/wintun" PATTERNS "wintun/bin/amd64/wintun.dll")
        file(COPY_FILE "${LIMCORE_DOWNLOADS}/wintun/wintun/bin/amd64/wintun.dll" "${wintun_dll}")
    endif()
    file(SHA256 "${wintun_dll}" have)
    if(NOT have STREQUAL WINTUN_DLL_SHA256)
        file(REMOVE "${wintun_dll}")
        message(FATAL_ERROR "wintun.dll: checksum mismatch (expected ${WINTUN_DLL_SHA256}, got ${have})")
    endif()
endif()
endif()

# Loyalsoldier geo data; same release and checksums as the Android app (app/build.gradle.kts).
set(GEO_RELEASE 202609280014)
limcore_fetch("https://github.com/Loyalsoldier/v2ray-rules-dat/releases/download/${GEO_RELEASE}/geoip.dat"
    "${LIMCORE_RESOURCES_DIR}/geoip.dat" 3cf2236c19063c1c80803368cca5ff589c5033129fdf9ba154230c689b81fc2a)
limcore_fetch("https://github.com/Loyalsoldier/v2ray-rules-dat/releases/download/${GEO_RELEASE}/geosite.dat"
    "${LIMCORE_RESOURCES_DIR}/geosite.dat" f49b374f424693ea38745aa6175acb6cc303c5ecf7b09980101b21ed8eebfce3)

# byedpi (ciadpi, MIT, github.com/hufrea/byedpi): the core runs it for the "AntiFilter" option
# (native/libcore/cmd/limcore-core/byedpi.go). The project's release build, checked by SHA-256.
set(BYEDPI_VERSION 0.17.3)
set(BYEDPI_FILE_VERSION 17.3)
if(WIN32)
    set(byedpi_archive "byedpi-${BYEDPI_FILE_VERSION}-x86_64-w64.zip")
    set(byedpi_sha256 70d2c94147193cb915f9c6eb5144b8d404dacbcfa90bda2383b6b211afafa456)
    set(byedpi_member ciadpi.exe)
    set(byedpi_exe "${LIMCORE_RESOURCES_DIR}/ciadpi.exe")
else()
    set(byedpi_archive "byedpi-${BYEDPI_FILE_VERSION}-x86_64.tar.gz")
    set(byedpi_sha256 98f73c32eacb571ebd88d790f6376ed9e70f02d44c1fe862472ecea75cd7117d)
    set(byedpi_member ciadpi-x86_64)
    set(byedpi_exe "${LIMCORE_RESOURCES_DIR}/ciadpi")
endif()
limcore_fetch("https://github.com/hufrea/byedpi/releases/download/v${BYEDPI_VERSION}/${byedpi_archive}"
    "${LIMCORE_DOWNLOADS}/${byedpi_archive}" ${byedpi_sha256})
if(NOT EXISTS "${byedpi_exe}" OR "${LIMCORE_DOWNLOADS}/${byedpi_archive}" IS_NEWER_THAN "${byedpi_exe}")
    file(REMOVE_RECURSE "${LIMCORE_DOWNLOADS}/byedpi")
    file(ARCHIVE_EXTRACT INPUT "${LIMCORE_DOWNLOADS}/${byedpi_archive}" DESTINATION "${LIMCORE_DOWNLOADS}/byedpi" PATTERNS "${byedpi_member}")
    file(COPY_FILE "${LIMCORE_DOWNLOADS}/byedpi/${byedpi_member}" "${byedpi_exe}")
    if(NOT WIN32)
        file(CHMOD "${byedpi_exe}" PERMISSIONS OWNER_READ OWNER_WRITE OWNER_EXECUTE GROUP_READ GROUP_EXECUTE WORLD_READ WORLD_EXECUTE)
    endif()
endif()

# go build of native/libcore/cmd/limcore-core; Go >= 1.27 from LIMCORE_GO, PATH or ~/.limcore-tools/go.
if(DEFINED ENV{LIMCORE_GO})
    set(LIMCORE_GO_EXE "$ENV{LIMCORE_GO}")
else()
    find_program(LIMCORE_GO_EXE go HINTS "$ENV{USERPROFILE}/.limcore-tools/go/bin" "$ENV{HOME}/.limcore-tools/go/bin" REQUIRED)
endif()
if(DEFINED ENV{GOTOOLCHAIN})
    set(go_toolchain "$ENV{GOTOOLCHAIN}")
else()
    set(go_toolchain go1.27.1)
endif()
file(GLOB_RECURSE core_sources CONFIGURE_DEPENDS
    "${LIMCORE_REPO}/native/libcore/*.go" "${LIMCORE_REPO}/native/libcore/go.mod" "${LIMCORE_REPO}/native/libcore/go.sum")
list(FILTER core_sources EXCLUDE REGEX "_test\\.go$")
if(WIN32)
    set(LIMCORE_CORE_EXE "${LIMCORE_RESOURCES_DIR}/limcore-core.exe")
    set(core_goos windows)
else()
    set(LIMCORE_CORE_EXE "${LIMCORE_RESOURCES_DIR}/limcore-core")
    set(core_goos linux)
endif()
# Xray with LimCore's patches (native/xray-patch): cmd/xray-patch prepares native/build/xray-core,
# which go.mod's replace points at.
file(GLOB_RECURSE xray_patch_sources CONFIGURE_DEPENDS "${LIMCORE_REPO}/native/xray-patch/*")
add_custom_command(
    OUTPUT "${LIMCORE_CORE_EXE}"
    COMMAND ${CMAKE_COMMAND} -E env GOTOOLCHAIN=${go_toolchain} "${LIMCORE_GO_EXE}" run ./cmd/xray-patch
    COMMAND ${CMAKE_COMMAND} -E env GOOS=${core_goos} GOARCH=amd64 CGO_ENABLED=0 GOTOOLCHAIN=${go_toolchain}
        "${LIMCORE_GO_EXE}" build -trimpath "-ldflags=-s -w -buildid= -checklinkname=0" -o "${LIMCORE_CORE_EXE}" ./cmd/limcore-core
    WORKING_DIRECTORY "${LIMCORE_REPO}/native/libcore"
    DEPENDS ${core_sources} ${xray_patch_sources}
    COMMENT "Building limcore-core (Xray-core via native/libcore)"
    VERBATIM
)
add_custom_target(limcore_core ALL DEPENDS "${LIMCORE_CORE_EXE}")

# Mullvad's split tunnel driver (signed, MPL-2.0/GPL-3.0, third_party/mullvad-split-tunnel): the
# service drives it for "direct for the selected apps" (cmd/limcore-core/splittunnel_windows.go).
if(WIN32)
    set(split_driver "${CMAKE_CURRENT_SOURCE_DIR}/third_party/mullvad-split-tunnel/mullvad-split-tunnel.sys")
    file(SHA256 "${split_driver}" have)
    if(NOT have STREQUAL 10cf25bbcfe51fd663a1fec88a98e9b858f3a579589bb2ec496b66e4fdd1b201)
        message(FATAL_ERROR "mullvad-split-tunnel.sys: checksum mismatch (${have})")
    endif()
    file(COPY_FILE "${split_driver}" "${LIMCORE_RESOURCES_DIR}/mullvad-split-tunnel.sys" ONLY_IF_DIFFERENT)
endif()

# TUN providers besides Xray's own (Happ's tun-type; cmd/limcore-core/tunprovider.go).
# sing-box (GPL-3.0): built from its tagged module with only what a tun in front of Xray needs
# (gVisor for the gvisor/mixed stacks), the release's link flags; go.sum pins the sources.
set(SINGBOX_VERSION 1.14.3)
if(WIN32)
    set(LIMCORE_SINGBOX_EXE "${LIMCORE_RESOURCES_DIR}/sing-box.exe")
    set(singbox_built "${LIMCORE_DOWNLOADS}/singbox-bin/sing-box.exe")
else()
    set(LIMCORE_SINGBOX_EXE "${LIMCORE_RESOURCES_DIR}/sing-box")
    set(singbox_built "${LIMCORE_DOWNLOADS}/singbox-bin/sing-box")
endif()
add_custom_command(
    OUTPUT "${LIMCORE_SINGBOX_EXE}"
    COMMAND ${CMAKE_COMMAND} -E env GOBIN=${LIMCORE_DOWNLOADS}/singbox-bin CGO_ENABLED=0 GOTOOLCHAIN=${go_toolchain}
        "${LIMCORE_GO_EXE}" install -trimpath -tags with_gvisor,badlinkname,tfogo_checklinkname0
        "-ldflags=-X github.com/sagernet/sing-box/constant.Version=${SINGBOX_VERSION} -X runtime.godebugDefault=multipathtcp=0,tlssha1=1 -checklinkname=0 -s -w -buildid="
        github.com/sagernet/sing-box/cmd/sing-box@v${SINGBOX_VERSION}
    COMMAND ${CMAKE_COMMAND} -E copy "${singbox_built}" "${LIMCORE_SINGBOX_EXE}"
    WORKING_DIRECTORY "${LIMCORE_DOWNLOADS}"
    COMMENT "Building sing-box ${SINGBOX_VERSION}"
    VERBATIM
)
add_custom_target(limcore_singbox ALL DEPENDS "${LIMCORE_SINGBOX_EXE}")

# tun2proxy (MIT, github.com/tun2proxy/tun2proxy): the project's release build, checked by SHA-256
# (static musl on Linux, so it runs on any distribution); on Windows it uses the wintun.dll above.
set(TUN2PROXY_VERSION 0.8.4)
if(WIN32)
    set(tun2proxy_archive tun2proxy-x86_64-pc-windows-msvc.zip)
    set(tun2proxy_sha256 c84fbacb444db4205ea91c00c5e261b5b3d8b598866168e54488f3f707691853)
    set(tun2proxy_member tun2proxy-bin.exe)
else()
    set(tun2proxy_archive tun2proxy-x86_64-unknown-linux-musl.zip)
    set(tun2proxy_sha256 34a0fd19390f438da786c14223358d89f3d959ee61acefc35ceb8a693697fbce)
    set(tun2proxy_member tun2proxy-bin)
endif()
set(LIMCORE_TUN2PROXY_EXE "${LIMCORE_RESOURCES_DIR}/${tun2proxy_member}")
limcore_fetch("https://github.com/tun2proxy/tun2proxy/releases/download/v${TUN2PROXY_VERSION}/${tun2proxy_archive}"
    "${LIMCORE_DOWNLOADS}/tun2proxy-${TUN2PROXY_VERSION}.zip" ${tun2proxy_sha256})
if(NOT EXISTS "${LIMCORE_TUN2PROXY_EXE}" OR "${LIMCORE_DOWNLOADS}/tun2proxy-${TUN2PROXY_VERSION}.zip" IS_NEWER_THAN "${LIMCORE_TUN2PROXY_EXE}")
    file(REMOVE_RECURSE "${LIMCORE_DOWNLOADS}/tun2proxy")
    file(ARCHIVE_EXTRACT INPUT "${LIMCORE_DOWNLOADS}/tun2proxy-${TUN2PROXY_VERSION}.zip" DESTINATION "${LIMCORE_DOWNLOADS}/tun2proxy" PATTERNS "${tun2proxy_member}")
    file(COPY_FILE "${LIMCORE_DOWNLOADS}/tun2proxy/${tun2proxy_member}" "${LIMCORE_TUN2PROXY_EXE}")
    if(NOT WIN32)
        file(CHMOD "${LIMCORE_TUN2PROXY_EXE}" PERMISSIONS OWNER_READ OWNER_WRITE OWNER_EXECUTE GROUP_READ GROUP_EXECUTE WORLD_READ WORLD_EXECUTE)
    endif()
endif()

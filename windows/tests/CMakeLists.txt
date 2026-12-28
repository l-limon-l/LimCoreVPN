# Ports of the Kotlin unit tests (shared/src/test), so the C++ logic keeps the same behaviour.
function(limcore_test name)
    qt_add_executable(${name} ${name}.cpp)
    target_link_libraries(${name} PRIVATE limcore_logic Qt6::Test)
    add_test(NAME ${name} COMMAND ${name})
endfunction()

limcore_test(tst_sharelinks)
limcore_test(tst_amneziavpn)
limcore_test(tst_subscriptions)
limcore_test(tst_configbuilder)
limcore_test(tst_routing)
limcore_test(tst_connection)
limcore_test(tst_systemproxy)
limcore_test(tst_watchdog)
limcore_test(tst_sleep)
limcore_test(tst_serviceclient)
limcore_test(tst_portowner)
limcore_test(tst_suberrors)
limcore_test(tst_serverlist)
target_sources(tst_serverlist PRIVATE ../src/app/ServerListModel.h ../src/app/ServerListModel.cpp)
limcore_test(tst_interception)
limcore_test(tst_manualserver)
limcore_test(tst_textmenu)
target_sources(tst_textmenu PRIVATE ../src/ui/TextMenuFilter.h ../src/ui/TextMenuFilter.cpp)
target_link_libraries(tst_textmenu PRIVATE Qt6::Quick)
target_compile_definitions(tst_manualserver PRIVATE LIMCORE_REPO_DIR="${CMAKE_CURRENT_SOURCE_DIR}/../..")
limcore_test(tst_headers)
target_compile_definitions(tst_headers PRIVATE LIMCORE_REPO_DIR="${CMAKE_CURRENT_SOURCE_DIR}/../..")
if(NOT WIN32)
    limcore_test(tst_controlserver)
    target_sources(tst_controlserver PRIVATE
        ../src/app/AppController.h ../src/app/AppController.cpp
        ../src/app/ServerListModel.h ../src/app/ServerListModel.cpp
        ../../linux/src/AppControllerLinux.cpp
        ../../linux/src/ControlServer.h ../../linux/src/ControlServer.cpp)
    target_link_libraries(tst_controlserver PRIVATE Qt6::Quick)
    set_tests_properties(tst_controlserver PROPERTIES ENVIRONMENT "QT_QPA_PLATFORM=offscreen")
endif()
limcore_test(tst_logarchive)
target_link_libraries(tst_logarchive PRIVATE Qt6::CorePrivate)
limcore_test(tst_promo)
limcore_test(tst_updatesources)
limcore_test(tst_telemetry)
target_link_libraries(tst_telemetry PRIVATE Qt6::CorePrivate)
target_compile_definitions(tst_telemetry PRIVATE LIMCORE_SCRUB_CASES="${CMAKE_CURRENT_SOURCE_DIR}/../../tools/telemetry/scrub-cases.json")
limcore_test(tst_qr)
target_compile_definitions(tst_qr PRIVATE LIMCORE_TEST_DATA="${CMAKE_CURRENT_SOURCE_DIR}/data")

# The core client against the real limcore-core.exe (built by the limcore_core target).
limcore_test(tst_coreclient)
add_dependencies(tst_coreclient limcore_core)
set_tests_properties(tst_coreclient PROPERTIES ENVIRONMENT "LIMCORE_CORE_DIR=${LIMCORE_RESOURCES_DIR}")

limcore_test(tst_ui)
target_link_libraries(tst_ui PRIVATE limcore_icons Qt6::Qml)
target_compile_definitions(tst_ui PRIVATE LIMCORE_QML_DIR="${CMAKE_CURRENT_SOURCE_DIR}/../qml")

if(WIN32)
    # Runs only in scratch folders: no UAC, registry changes or real uninstallation.
    add_executable(tst_setup tst_setup.cpp)
    target_compile_definitions(tst_setup PRIVATE UNICODE _UNICODE NOMINMAX)
    target_compile_options(tst_setup PRIVATE /utf-8)
    target_link_libraries(tst_setup PRIVATE cabinet dwmapi shell32 ole32 advapi32 user32 gdi32 gdiplus)
    add_test(NAME tst_setup COMMAND tst_setup)
    set_tests_properties(tst_setup PROPERTIES TIMEOUT 30)
endif()

# The app clicks through its whole interface on a scratch copy of the data (src/app/SelfTest).
# The build scripts leave it out; windows\build.ps1 -SelfTest runs it.
add_test(NAME selftest COMMAND LimCore)
set_tests_properties(selftest PROPERTIES
    ENVIRONMENT "LIMCORE_SELFTEST=${CMAKE_BINARY_DIR}/selftest.txt;LIMCORE_CORE_DIR=${LIMCORE_RESOURCES_DIR}"
    TIMEOUT 1200)

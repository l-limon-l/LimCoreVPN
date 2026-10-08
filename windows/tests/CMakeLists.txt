# Ports of the Kotlin unit tests (shared/src/test), so the C++ logic keeps the same behaviour.
function(limcore_test name)
    qt_add_executable(${name} ${name}.cpp)
    target_link_libraries(${name} PRIVATE limcore_logic Qt6::Test)
    add_test(NAME ${name} COMMAND ${name})
endfunction()

limcore_test(tst_sharelinks)
limcore_test(tst_subscriptions)
limcore_test(tst_configbuilder)
limcore_test(tst_routing)
limcore_test(tst_connection)
limcore_test(tst_promo)

# The core client against the real limcore-core.exe (built by the limcore_core target).
limcore_test(tst_coreclient)
add_dependencies(tst_coreclient limcore_core)
set_tests_properties(tst_coreclient PROPERTIES ENVIRONMENT "LIMCORE_CORE_DIR=${LIMCORE_RESOURCES_DIR}")

limcore_test(tst_ui)
target_link_libraries(tst_ui PRIVATE limcore_icons)

# The app clicks through its whole interface on a scratch copy of the data (src/app/SelfTest).
add_test(NAME selftest COMMAND LimCore)
set_tests_properties(selftest PROPERTIES
    ENVIRONMENT "LIMCORE_SELFTEST=${CMAKE_BINARY_DIR}/selftest.txt;LIMCORE_CORE_DIR=${LIMCORE_RESOURCES_DIR}"
    TIMEOUT 1200)

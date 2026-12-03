# Writes OUT (a header with LIMCORE_BUILD_DATE "yyyy-MM-dd"): the date of the code the app is
# built from, the last commit's (About → «Сборка от», happ-desktop.md C11). Without git (a
# source tarball) it's the day of the build. Run at every build; the file only changes, and the
# source using it only recompiles, when the date does.
execute_process(COMMAND git log -1 --format=%cs
    WORKING_DIRECTORY "${SOURCE_DIR}"
    OUTPUT_VARIABLE date OUTPUT_STRIP_TRAILING_WHITESPACE
    RESULT_VARIABLE result ERROR_QUIET)
if(NOT result EQUAL 0 OR NOT date MATCHES "^[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]$")
    string(TIMESTAMP date "%Y-%m-%d" UTC)
endif()
file(WRITE "${OUT}.tmp" "#pragma once\n#define LIMCORE_BUILD_DATE \"${date}\"\n")
execute_process(COMMAND ${CMAKE_COMMAND} -E copy_if_different "${OUT}.tmp" "${OUT}")
file(REMOVE "${OUT}.tmp")

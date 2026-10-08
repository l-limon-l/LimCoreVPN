#pragma once

// LimCore-Setup.exe is the setup stub (SetupStub.cpp) with the app appended: an LZMS buffer
// (Windows' Compression API, cabinet.dll) of the files, then a Trailer. limcore-pack (Pack.cpp)
// writes it, the stub reads it back. Inside the buffer, file after file:
//   uint16 path length (UTF-16 units), the relative path (backslashes), uint64 size, the bytes.

#include <cstdint>

namespace limcore::payload {

inline constexpr char kMagic[8] = {'L', 'I', 'M', 'C', 'P', 'A', 'K', '1'};

#pragma pack(push, 1)
struct Trailer {
    uint64_t size;  // of the compressed buffer, just before the trailer
    char magic[8];
};
#pragma pack(pop)

}  // namespace limcore::payload

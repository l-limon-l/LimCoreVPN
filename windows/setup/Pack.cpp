// limcore-pack <stub.exe> <folder> <out.exe>: the installer, the stub with [folder] appended
// (Payload.h). Run by package.ps1.

#include "Payload.h"

#include <windows.h>
#include <compressapi.h>

#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <vector>

namespace fs = std::filesystem;
using namespace limcore;

namespace {

std::vector<char> readAll(const fs::path &path)
{
    std::ifstream in(path, std::ios::binary);
    return std::vector<char>(std::istreambuf_iterator<char>(in), {});
}

template <typename T> void put(std::vector<char> &out, const T &value)
{
    const char *p = reinterpret_cast<const char *>(&value);
    out.insert(out.end(), p, p + sizeof(T));
}

}  // namespace

int wmain(int argc, wchar_t **argv)
{
    if (argc != 4) {
        std::fwprintf(stderr, L"usage: limcore-pack <stub.exe> <folder> <out.exe>\n");
        return 2;
    }
    const fs::path stub = argv[1], folder = argv[2], out = argv[3];

    std::vector<char> raw;
    size_t files = 0;
    for (const auto &entry : fs::recursive_directory_iterator(folder)) {
        if (!entry.is_regular_file()) continue;
        std::wstring rel = fs::relative(entry.path(), folder).wstring();
        const std::vector<char> data = readAll(entry.path());
        put<uint16_t>(raw, static_cast<uint16_t>(rel.size()));
        const char *name = reinterpret_cast<const char *>(rel.data());
        raw.insert(raw.end(), name, name + rel.size() * sizeof(wchar_t));
        put<uint64_t>(raw, data.size());
        raw.insert(raw.end(), data.begin(), data.end());
        ++files;
    }

    COMPRESSOR_HANDLE compressor = nullptr;
    if (!CreateCompressor(COMPRESS_ALGORITHM_LZMS, nullptr, &compressor)) {
        std::fwprintf(stderr, L"CreateCompressor failed: %lu\n", GetLastError());
        return 1;
    }
    SIZE_T needed = 0;
    Compress(compressor, raw.data(), raw.size(), nullptr, 0, &needed);
    std::vector<char> packed(needed);
    SIZE_T size = 0;
    if (!Compress(compressor, raw.data(), raw.size(), packed.data(), packed.size(), &size)) {
        std::fwprintf(stderr, L"Compress failed: %lu\n", GetLastError());
        return 1;
    }
    CloseCompressor(compressor);

    std::ofstream o(out, std::ios::binary | std::ios::trunc);
    const std::vector<char> head = readAll(stub);
    o.write(head.data(), head.size());
    o.write(packed.data(), static_cast<std::streamsize>(size));
    payload::Trailer trailer{size, {}};
    std::memcpy(trailer.magic, payload::kMagic, sizeof trailer.magic);
    o.write(reinterpret_cast<const char *>(&trailer), sizeof trailer);
    if (!o) {
        std::fwprintf(stderr, L"can't write %ls\n", out.c_str());
        return 1;
    }
    std::wprintf(L"%zu files, %zu MB -> %zu MB\n", files, raw.size() >> 20, size_t(size) >> 20);
    return 0;
}

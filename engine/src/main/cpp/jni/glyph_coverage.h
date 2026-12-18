#pragma once
#include <array>
#include <cstdint>

// Decile offsets in 1/1000 percentage points, from docs/research/glyph-coverage/pairs.csv.
constexpr auto coverageTable(std::array<int, 11> delta) {
    std::array<uint8_t, 256> table{};
    for (int i = 0; i < 255; ++i) {
        const int bin = i * 10 / 255;
        const int t = i * 10 % 255;
        const int offset = (255 - t) * delta[bin] + t * delta[bin + 1];
        table[i] = i + (offset + 50000) / 100000;
    }
    table[255] = 255;
    return table;
}

constexpr auto sample4 = coverageTable({0, 984, 2916, 4521, 5668, 6620, 7310, 6299, 5485, 8627, 0});
constexpr auto sample7 = coverageTable({0, 7766, 11480, 13662, 14315, 13982, 13589, 11211, 8340, 4431, 0});

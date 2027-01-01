#pragma once

#include <cmath>
#include <cstdint>

// how samples are spread over usb packets, apart from the driver so that it can be tested without android
namespace aurora {
namespace usb {

enum Wire { WirePcm, WireDop, WireRaw };

inline int maxRate(int wire) { return wire == WirePcm ? 768000 : wire == WireDop ? 2822400 : 1411200; }

// the largest packet a stream can need. a dac with its own clock may ask for one percent more
inline int64_t largestPacket(int rate, int packetsPerSecond, bool feedback, int frameBytes) {
    return static_cast<int64_t>(std::ceil(rate * (feedback ? 1.01 : 1.0) / packetsPerSecond)) * frameBytes;
}

// the sizes of the next packets, and their sum. -1 when one of them or the sum is too large
inline int planPackets(double framesPerPacket, double& remainder, int frameBytes, int maxPacket, int maxBytes, int* sizes, int count) {
    int bytes = 0;
    for (int p = 0; p < count; ++p) {
        remainder += framesPerPacket;
        const int frames = static_cast<int>(remainder);
        remainder -= frames;
        const int packet = frames * frameBytes;
        if (packet < 0 || packet > maxPacket || bytes + packet > maxBytes) return -1;
        sizes[p] = packet;
        bytes += packet;
    }
    return bytes;
}

}
}

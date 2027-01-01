#include "usb_packets.h"
#include <cstdio>
#include <string>

using namespace aurora::usb;

namespace {

int failures = 0;

void check(bool ok, const std::string& what) {
    if (ok) return;
    ++failures;
    std::fprintf(stderr, "FAILED: %s\n", what.c_str());
}

const int rates[] = {44100, 48000, 88200, 96000, 176400, 192000, 352800, 384000, 705600, 768000};

// ten seconds of packets carry exactly ten seconds of frames, and none is larger than what was asked of the dac
void everyRateFitsItsPackets() {
    for (const int rate : rates) for (const int frameBytes : {4, 6, 8}) for (const double drift : {1.0, 0.99, 1.01}) {
        const std::string name = std::to_string(rate) + "/" + std::to_string(frameBytes) + "/" + std::to_string(drift);
        const int64_t largest = largestPacket(rate, 8000, drift != 1.0, frameBytes);
        double remainder = 0;
        int64_t bytes = 0;
        int sizes[8];
        for (int i = 0; i < 10000; ++i) {
            const int planned = planPackets(rate * drift / 8000, remainder, frameBytes, static_cast<int>(largest), 24576, sizes, 8);
            check(planned > 0, name + " fits");
            if (planned <= 0) return;
            int sum = 0;
            for (const int size : sizes) { check(size % frameBytes == 0, name + " whole frames"); sum += size; }
            check(sum == planned, name + " adds up");
            bytes += planned;
        }
        const double frames = static_cast<double>(bytes) / frameBytes;
        check(std::fabs(frames - rate * drift * 10) <= 1.5, name + " loses nothing");
    }
}

void theHighestRateNeedsOneTransaction() {
    check(largestPacket(768000, 8000, true, 8) == 776, "768k in 32 bits with feedback");
    check(largestPacket(768000, 8000, false, 8) == 768, "768k in 32 bits");
    check(largestPacket(768000, 8000, true, 6) == 582, "768k in 24 bits");
    check(largestPacket(705600, 8000, true, 8) == 720, "705.6k in 32 bits");
    check(largestPacket(768000, 1000, false, 4) == 3072, "full speed has no room for it");
    check(maxRate(WirePcm) == 768000 && maxRate(WireDop) == 2822400 && maxRate(WireRaw) == 1411200, "limits");
}

void aPacketThatIsTooLargeIsRefused() {
    double remainder = 0;
    int sizes[8];
    check(planPackets(96, remainder, 8, 767, 24576, sizes, 8) == -1, "over the packet");
    remainder = 0;
    check(planPackets(96, remainder, 8, 768, 6143, sizes, 8) == -1, "over the transfer");
    remainder = 0;
    check(planPackets(96, remainder, 8, 768, 6144, sizes, 8) == 6144, "exactly full");
    remainder = 0;
    check(planPackets(0, remainder, 8, 768, 6144, sizes, 8) == 0, "no rate, no bytes");
}

}

int main() {
    everyRateFitsItsPackets();
    theHighestRateNeedsOneTransaction();
    aPacketThatIsTooLargeIsRefused();
    if (!failures) std::puts("usb packets: all good");
    return failures ? 1 : 0;
}

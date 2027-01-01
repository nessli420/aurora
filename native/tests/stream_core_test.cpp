#include "stream_core.h"
#include <cstdio>
#include <string>
#include <vector>

using namespace aurora::stream;

namespace {

int failures = 0;

void check(bool ok, const std::string& what) {
    if (ok) return;
    ++failures;
    std::fprintf(stderr, "FAILED: %s\n", what.c_str());
}

std::vector<uint8_t> bytes(size_t count, uint32_t seed = 1) {
    std::vector<uint8_t> data(count);
    for (auto& value : data) {
        seed = seed * 1664525u + 1013904223u;
        value = static_cast<uint8_t>(seed >> 24);
    }
    return data;
}

size_t put(ByteRing& ring, const std::vector<uint8_t>& data, size_t from, size_t size) {
    return ring.write(size, [&](uint8_t* target, size_t offset, size_t count) { std::memcpy(target, data.data() + from + offset, count); });
}

int16_t shortAt(const std::vector<uint8_t>& data, size_t index) {
    int16_t value;
    std::memcpy(&value, data.data() + index * 2, 2);
    return value;
}

// what a device is handed is byte for byte what was written, in every format and across the ring's end
void deviceGetsTheSameBytes() {
    for (int encoding = 0; encoding < EncodingCount; ++encoding) {
        const size_t frameBytes = sampleBytes(encoding) * 2;
        Feed feed(700, encoding, 2, 48000);
        const auto source = bytes(5000 * frameBytes, 7u + static_cast<uint32_t>(encoding));
        std::vector<uint8_t> heard, buffer(480 * frameBytes);
        size_t written = 0;
        while (heard.size() < source.size()) {
            written += put(feed.ring(), source, written, std::min<size_t>(source.size() - written, 333 * frameBytes));
            const uint32_t content = feed.fill(buffer.data(), 480);
            heard.insert(heard.end(), buffer.begin(), buffer.begin() + static_cast<std::ptrdiff_t>(content * frameBytes));
            for (size_t i = content * frameBytes; i < buffer.size(); ++i) check(buffer[i] == 0, "silence after the content");
        }
        check(heard == source, "encoding " + std::to_string(encoding) + " reaches the device unchanged");
    }
}

void aFullRingTakesOnlyWhatFits() {
    ByteRing ring(10);
    const auto data = bytes(20);
    check(put(ring, data, 0, 20) == 10 && put(ring, data, 10, 5) == 0, "a full ring takes nothing more");
    std::vector<uint8_t> out(4);
    ring.read(out.data(), 4);
    check(put(ring, data, 10, 10) == 4 && ring.readable() == 10, "it takes as much as was read");
    ring.drop();
    check(ring.readable() == 0, "dropping empties it");
}

void silenceBetweenIsNotPlayedContent() {
    Timeline time;
    time.add(100, 0);
    time.add(20, 80);
    time.add(0, 100);
    time.add(50, 0);
    const uint64_t at[][2] = {{60, 60}, {120, 120}, {150, 120}, {300, 120}, {310, 130}, {350, 170}, {900, 170}};
    for (const auto& step : at) {
        time.moveTo(step[0]);
        check(time.played() == step[1], "played at " + std::to_string(step[0]));
        check(time.played() + time.queued() == 170, "the rest is queued at " + std::to_string(step[0]));
    }
    // more gaps than are remembered must not lose any content
    Timeline many;
    for (int i = 0; i < 500; ++i) many.add(10, 10);
    many.moveTo(10000);
    check(many.played() == 5000 && many.queued() == 0, "many gaps");
}

void clocksDoNotRunOver() {
    check(clockFrames(48000ull * 8 * 3600 * 24 * 365, 48000ull * 8, 768000) == 768000ull * 3600 * 24 * 365, "a year at 768 kHz");
    check(clockFrames(5000001, 10000000, 44100) == 22050, "parts of a second");
}

void aPauseFallsAndAResumeRises() {
    const uint32_t ramp = 48000 * 8 / 1000;
    for (const uint32_t buffer : {128u, 480u, 1000u}) {
        Feed feed(4000, S16, 2, 48000);
        std::vector<uint8_t> source(4000 * 4);
        for (size_t i = 0; i < 8000; ++i) {
            const int16_t value = i % 2 ? -20000 : 20000;
            std::memcpy(source.data() + i * 2, &value, 2);
        }
        put(feed.ring(), source, 0, source.size());
        std::vector<uint8_t> out(buffer * 4);
        feed.fill(out.data(), buffer);
        check(shortAt(out, 0) == 20000, "no ramp while it plays");
        const auto before = feed.waiting();
        feed.ramp().fall();
        int last = 20000;
        while (!feed.fallen()) {
            feed.fill(out.data(), buffer);
            for (uint32_t i = 0; i < buffer; ++i) {
                const int value = shortAt(out, i * 2);
                check(value <= last && last - value < 200 && shortAt(out, i * 2 + 1) == -value, "a soft fall, alike on both sides");
                last = value;
            }
        }
        check(last == 0 && before - feed.waiting() == ramp, "what lies behind the fall stays");
        feed.ramp().rise();
        last = 0;
        for (uint32_t done = 0; done < ramp + buffer; done += buffer) {
            feed.fill(out.data(), buffer);
            for (uint32_t i = 0; i < buffer; ++i) {
                const int value = shortAt(out, i * 2);
                check(value >= last && value - last < 200, "a soft rise");
                last = value;
            }
        }
        check(last == 20000 && !feed.ramp().active(), "back at full level");
    }
}

void rampsKeepTheFormat() {
    Ramp ramp;
    ramp.configure(S24In32, 1, 48000);
    std::vector<int32_t> wide(ramp.length(), -(5000000 << 8));
    ramp.fall();
    ramp.apply(reinterpret_cast<uint8_t*>(wide.data()), wide.size());
    for (const int32_t value : wide) check((value & 0xFF) == 0 && value <= 0, "24 bits stay 24 bits");
    std::vector<float> whole(ramp.length() + 100, 1.0f), parts = whole;
    ramp.configure(F32, 1, 48000);
    Ramp other = ramp;
    ramp.rise();
    ramp.apply(reinterpret_cast<uint8_t*>(whole.data()), whole.size());
    other.rise();
    for (size_t at = 0; at < parts.size(); at += 50) {
        const size_t count = std::min<size_t>(50, parts.size() - at);
        Ramp copy = other;
        copy.apply(reinterpret_cast<uint8_t*>(parts.data() + at), count);
        other.skip(count);
    }
    check(parts == whole && !other.active(), "a skipped part counts like one that was applied");
    ramp.configure(S24, 1, 48000);
    std::vector<uint8_t> packed;
    for (uint32_t i = 0; i < ramp.length(); ++i) packed.insert(packed.end(), {0x00, 0x00, 0x80});
    ramp.rise();
    ramp.apply(packed.data(), ramp.length());
    check(packed[0] == 0 && packed[2] == 0 && packed[packed.size() - 1] == 0x80, "packed samples keep their sign");
}

// what a dac sees of dop: the marker on top of every sample, and the 16 bits of each channel below it
struct Dac {
    size_t bytes;
    std::vector<uint32_t> words;
    int marker = -1;

    void hear(const std::vector<uint8_t>& data, size_t frames) {
        for (size_t frame = 0; frame < frames; ++frame) {
            const uint8_t* left = data.data() + frame * 2 * bytes;
            const uint8_t* right = left + bytes;
            const int now = left[bytes - 1];
            check(now == right[bytes - 1] && (now == 0x05 || now == 0xFA), "a marker on both channels");
            check(marker < 0 || now + marker == 0xFF, "the marker changes with every frame");
            if (bytes == 4) check(left[0] == 0 && right[0] == 0, "nothing below 24 bits");
            marker = now;
            words.push_back(static_cast<uint32_t>(left[bytes - 2] << 24 | left[bytes - 3] << 16 | right[bytes - 2] << 8 | right[bytes - 3]));
        }
    }
};

std::vector<uint8_t> dopFrames(const std::vector<uint32_t>& words, size_t bytes) {
    std::vector<uint8_t> data;
    for (const uint32_t word : words) for (int channel = 0; channel < 2; ++channel) {
        const uint32_t part = channel ? word & 0xFFFF : word >> 16;
        if (bytes == 4) data.push_back(0);
        // a wrong marker on purpose, the feed puts the right one there
        data.insert(data.end(), {static_cast<uint8_t>(part), static_cast<uint8_t>(part >> 8), 0x80});
    }
    return data;
}

void dsdKeepsItsBitsAndMarkers() {
    constexpr uint32_t idle = 0x69696969;
    for (const int encoding : {S24, S24In32, S32}) {
        check(Dop::fits(encoding), "room for the bits");
        const size_t size = sampleBytes(encoding);
        Feed feed(2000, encoding, 2, 176400, true);
        std::vector<uint32_t> words;
        for (uint32_t i = 1; i <= 6000; ++i) words.push_back(i * 2654435761u);
        const auto source = dopFrames(words, size);
        std::vector<uint8_t> buffer(441 * 2 * size);
        Dac dac{size, {}};
        std::vector<uint32_t> expected;
        size_t written = 0, played = 0;
        const auto write = [&](size_t frames) {
            check(put(feed.ring(), source, written * 2 * size, frames * 2 * size) == frames * 2 * size, "there is room");
            written += frames;
        };
        const auto play = [&](uint32_t frames) {
            const size_t content = feed.held() ? 0 : std::min<size_t>(frames, written - played);
            check(feed.fill(buffer.data(), frames) == content, "as much as there is");
            dac.hear(buffer, frames);
            for (uint32_t i = 0; i < frames; ++i) expected.push_back(i < content ? words[played + i] : idle);
            played += content;
        };
        write(1000);
        play(441);
        // runs dry at an odd place
        play(440);
        play(440);
        play(441);
        write(333);
        play(441);
        // a pause leaves what is waiting for later
        write(900);
        play(441);
        feed.hold(true);
        for (int i = 0; i < 5; ++i) play(439);
        check(feed.waiting() == written - played, "what waits stays");
        feed.hold(false);
        play(441);
        feed.timeline().moveTo(dac.words.size());
        check(feed.timeline().played() == played && !feed.timeline().queued(), "silence is not counted as played");
        // a jump to another place while the device plays on
        write(500);
        feed.hold(true);
        feed.restart();
        played = written;
        const size_t before = played, jumped = dac.words.size();
        play(441);
        feed.timeline().moveTo(jumped + 100);
        check(feed.timeline().played() == 0, "nothing of the new place yet");
        write(441);
        feed.hold(false);
        play(441);
        feed.timeline().moveTo(jumped + 441 + 41);
        check(feed.timeline().played() == 41 && feed.timeline().queued() == 400, "counted from the new place on");
        check(played - before == 441, "all of it went out");
        check(dac.words == expected, "encoding " + std::to_string(encoding) + " carries the same bits");
    }
    check(!Dop::fits(S16) && !Dop::fits(F32), "no room for a marker");
}

}

int main() {
    deviceGetsTheSameBytes();
    aFullRingTakesOnlyWhatFits();
    silenceBetweenIsNotPlayedContent();
    clocksDoNotRunOver();
    aPauseFallsAndAResumeRises();
    rampsKeepTheFormat();
    dsdKeepsItsBitsAndMarkers();
    if (!failures) std::puts("stream core: all good");
    return failures ? 1 : 0;
}

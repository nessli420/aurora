#include "stream_core.h"
#include <cstdio>
#include <cstdlib>
#include <new>
#include <string>
#include <thread>
#include <vector>

using namespace aurora::stream;
namespace proof = aurora::proof;

namespace {

int failures = 0;
thread_local int allocations = 0;

void check(bool ok, const std::string& what) {
    if (ok) return;
    ++failures;
    std::fprintf(stderr, "FAILED: %s\n", what.c_str());
}

}

void* operator new(size_t size) {
    ++allocations;
    if (void* memory = std::malloc(size ? size : 1)) return memory;
    throw std::bad_alloc();
}
void operator delete(void* memory) noexcept { std::free(memory); }
void operator delete(void* memory, size_t) noexcept { std::free(memory); }

namespace {

using Bytes = std::vector<uint8_t>;

uint64_t number(const uint8_t* data, int bytes) {
    uint64_t value = 0;
    for (int i = bytes; i-- > 0;) value = value << 8 | data[i];
    return value;
}

struct Record {
    int encoding, channels;
    uint32_t flags, frames, epoch, song;
    int64_t frame;
    Bytes samples;
};

std::vector<Record> parse(const Bytes& data) {
    std::vector<Record> records;
    size_t at = 0;
    while (at + proof::Tap::kHeader <= data.size()) {
        const uint8_t* head = data.data() + at;
        const size_t size = static_cast<size_t>(number(head, 4));
        records.push_back({static_cast<int>(number(head + 4, 2)), static_cast<int>(number(head + 6, 2)), static_cast<uint32_t>(number(head + 8, 4)),
                           static_cast<uint32_t>(number(head + 12, 4)), static_cast<uint32_t>(number(head + 16, 4)),
                           static_cast<uint32_t>(number(head + 20, 4)), static_cast<int64_t>(number(head + 24, 8)),
                           Bytes(head + proof::Tap::kHeader, head + proof::Tap::kHeader + size)});
        at += proof::Tap::kHeader + (size + 7) / 8 * 8;
    }
    check(at == data.size(), "only whole records");
    return records;
}

std::vector<Record> drain(proof::Tap& tap) {
    Bytes all, part(proof::Tap::kLargest);
    while (const size_t size = tap.read(part.data(), part.size())) all.insert(all.end(), part.begin(), part.begin() + static_cast<std::ptrdiff_t>(size));
    return parse(all);
}

// every frame tells its index, so a wrong one can't hide
int32_t sampleAt(int64_t frame, int channel) { return static_cast<int32_t>(static_cast<uint32_t>(frame * 2 + channel) * 2654435761u); }

// s32 stereo through a feed, as an output does it
struct Player {
    static constexpr size_t kFrame = 8;
    Feed feed;
    Bytes buffer;
    int64_t written = 0;

    explicit Player(size_t capacity) : feed(capacity, S32, 2, 48000) {}

    size_t write(size_t frames) {
        std::vector<int32_t> data(frames * 2);
        for (size_t i = 0; i < data.size(); ++i) data[i] = sampleAt(written + static_cast<int64_t>(i / 2), static_cast<int>(i % 2));
        const auto* source = reinterpret_cast<const uint8_t*>(data.data());
        const size_t took = feed.ring().write(frames * kFrame, [&](uint8_t* target, size_t offset, size_t count) { std::memcpy(target, source + offset, count); }) / kFrame;
        written += static_cast<int64_t>(took);
        return took;
    }

    uint32_t play(uint32_t frames, bool taken = true) {
        buffer.resize(frames * kFrame);
        const int before = allocations;
        const uint32_t content = feed.fill(buffer.data(), frames);
        feed.handed(taken);
        const bool none = allocations == before;
        check(none, "the audio thread allocates nothing");
        return content;
    }
};

bool intact(const Record& record) {
    if (record.encoding != S32 || record.channels != 2 || record.samples.size() != record.frames * Player::kFrame) return false;
    for (uint32_t i = 0; i < record.frames * 2; ++i) {
        int32_t value;
        std::memcpy(&value, record.samples.data() + i * 4, 4);
        if (value != sampleAt(record.frame + i / 2, static_cast<int>(i % 2))) return false;
    }
    return true;
}

void expect(const std::vector<Record>& records, const std::vector<std::array<int64_t, 3>>& wanted, const std::string& what) {
    bool same = records.size() == wanted.size();
    for (size_t i = 0; same && i < wanted.size(); ++i) same = records[i].frame == wanted[i][0] && records[i].frames == wanted[i][1] && records[i].flags == wanted[i][2];
    check(same, what);
    if (!same) for (const Record& record : records) std::fprintf(stderr, "  %lld +%u flags %u\n", static_cast<long long>(record.frame), record.frames, record.flags);
}

void theSampleBytesStay() {
    const char* wanted =
        "0c00000001000200020000000200000003000000070000000200000001000000"
        "010000ffffffffff7f00008000000000";
    proof::Tap tap(0, proof::S24, 2);
    tap.mark(0, 3, 7);
    const uint8_t samples[] = {1, 0, 0, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0x7F, 0, 0, 0x80};
    // the record before it takes the start
    tap.put(0x0000000100000001, samples, 1);
    tap.commit();
    drain(tap);
    tap.put(0x0000000100000002, samples, 2, proof::LEFT_OUT);
    tap.commit();
    Bytes data(1000);
    data.resize(tap.read(data.data(), data.size()));
    std::string hex;
    for (const uint8_t value : data) {
        char text[3];
        std::snprintf(text, sizeof text, "%02x", value);
        hex += text;
    }
    std::printf("fixed sample: %s\n", hex.c_str());
    check(hex == wanted, "the fixed sample is what the other side reads");
}

void theTapSeesWhatTheDeviceGets() {
    for (int encoding = 0; encoding < EncodingCount; ++encoding) for (const int channels : {1, 2}) {
        const size_t frame = sampleBytes(encoding) * static_cast<size_t>(channels);
        Feed feed(700, encoding, channels, 48000);
        const auto tap = feed.watch(0);
        Bytes source(60000 * frame), buffer(480 * frame), seen;
        uint32_t seed = 5;
        for (auto& value : source) value = static_cast<uint8_t>((seed = seed * 1664525u + 1013904223u) >> 24);
        size_t written = 0, next = 0;
        bool right = true;
        while (next < 60000) {
            written += feed.ring().write(std::min(source.size() - written, 481 * frame), [&](uint8_t* target, size_t offset, size_t count) {
                std::memcpy(target, source.data() + written + offset, count);
            });
            feed.fill(buffer.data(), 480);
            feed.handed(true);
            for (const Record& record : drain(*tap)) {
                right = right && record.encoding == encoding && record.channels == channels && record.frame == static_cast<int64_t>(next);
                right = right && record.flags == (next ? 0u : proof::STARTS) && record.samples.size() == record.frames * frame;
                seen.insert(seen.end(), record.samples.begin(), record.samples.end());
                next += record.frames;
            }
        }
        check(right && seen == source, "encoding " + std::to_string(encoding) + " with " + std::to_string(channels) + " channels across the ends of both rings");
    }
}

void nobodyWatches() {
    Player plain(1000), watched(1000);
    const auto tap = watched.feed.watch(0);
    for (int i = 0; i < 300; ++i) {
        for (Player* player : {&plain, &watched}) {
            player->write(static_cast<size_t>(i * 37 % 500));
            if (i % 50 == 20) player->feed.ramp().fall();
            if (i % 50 == 25) player->feed.ramp().rise();
            if (i % 90 == 80) player->feed.reset();
        }
        check(plain.play(256) == watched.play(256) && plain.buffer == watched.buffer, "watching changes nothing");
        drain(*tap);
    }
    Player late(4000);
    late.write(2000);
    late.play(500);
    const auto second = late.feed.watch(0);
    late.play(500);
    expect(drain(*second), {{500, 500, proof::STARTS}}, "begins in the middle with the right index");
    late.feed.unwatch();
    late.play(500);
    check(drain(*second).empty(), "nothing once nobody watches");
    check(late.feed.watch(0) == second, "one tap for each stream");
    late.play(500);
    expect(drain(*second), {{1500, 500, proof::STARTS}}, "and goes on later");
    Feed dop(1000, S32, 2, 176400, true);
    check(!dop.watch(0), "dop is not compared");
}

void onlyWhatTheDriverTookCounts() {
    Player player(4000);
    const auto tap = player.feed.watch(0);
    player.write(4000);
    player.play(100);
    drain(*tap);
    Bytes buffer(100 * Player::kFrame);
    player.feed.fill(buffer.data(), 100);
    check(drain(*tap).empty(), "nothing before the driver has it");
    player.feed.handed(true);
    expect(drain(*tap), {{100, 100, 0}}, "then the whole block");
    player.play(100, false);
    player.play(100);
    const auto records = drain(*tap);
    expect(records, {{200, 100, proof::LOST}, {300, 100, 0}}, "a refused block is lost");
    check(records.size() == 2 && records[0].samples.empty() && intact(records[1]), "and has no samples");
    player.feed.fill(buffer.data(), 100);
    player.play(100);
    expect(drain(*tap), {{500, 100, 0}}, "a block nobody reported stays away");
}

void rampsAreLeftOut() {
    for (const uint32_t block : {100u, 384u, 1000u}) {
        Player player(20000);
        const auto tap = player.feed.watch(0);
        player.write(20000);
        const int64_t ramp = player.feed.ramp().length();
        player.play(block);
        player.feed.ramp().fall();
        while (!player.feed.fallen()) player.play(block);
        player.play(block);
        player.feed.ramp().rise();
        for (int i = 0; i < 6; ++i) player.play(block);
        int64_t next = 0, left = 0;
        for (const Record& record : drain(*tap)) {
            check(record.frame == next && record.flags == (next ? record.flags & proof::LEFT_OUT : proof::STARTS), "no gap in a pause");
            if (record.flags & proof::LEFT_OUT) left += record.frames;
            else check(intact(record), "outside of a ramp every sample is the same");
            check(!(record.flags & proof::LEFT_OUT) || (record.frame >= block && record.frame + record.frames <= block + 2 * ramp), "only the ramps");
            next += record.frames;
        }
        check(left == 2 * ramp && next == block + ramp + 6 * block, "fall and rise, and the rest behind them");
    }
}

void silenceIsToldWhenSoundFollows() {
    Player player(4000);
    const auto tap = player.feed.watch(0);
    // the first buffer, already too short
    player.write(300);
    player.play(480);
    expect(drain(*tap), {{0, 300, proof::STARTS}}, "nothing is known yet");
    player.write(1000);
    player.play(480);
    player.play(480);
    expect(drain(*tap), {{300, 480, proof::GAP}, {780, 480, 0}}, "the prefill counts");
    player.play(480);
    player.play(480);
    player.play(480);
    expect(drain(*tap), {{1260, 40, 0}}, "the end of a queue is no gap");
    player.write(480);
    player.play(480, false);
    player.write(480);
    player.play(480);
    expect(drain(*tap), {{1300, 480, proof::GAP | proof::LOST}, {1780, 480, 0}}, "several dry blocks are one gap");
    // dry, then somewhere else
    player.play(480);
    player.feed.reset();
    player.write(480);
    player.play(480);
    expect(drain(*tap), {{2260, 480, proof::STARTS}}, "a seek is no gap");
    // a pause, and a real gap soon after it
    player.write(2000);
    player.feed.ramp().fall();
    player.play(480);
    player.play(480);
    player.feed.ramp().rise();
    player.play(480);
    player.play(1480);
    player.write(100);
    player.play(100);
    expect(drain(*tap), {{2740, 384, proof::LEFT_OUT}, {3124, 384, proof::LEFT_OUT}, {3508, 96, 0}, {3604, 1136, 0}, {4740, 100, proof::GAP}}, "a pause does not hide it");
    // silence from before the last look has nothing to do with this one
    player.play(100);
    player.feed.unwatch();
    player.write(200);
    player.play(100);
    player.feed.watch(0);
    player.play(100);
    expect(drain(*tap), {{4940, 100, proof::STARTS}}, "an old gap is forgotten");
}

void aFullRingLosesNoGap() {
    Player player(4000);
    const auto tap = player.feed.watch(0);
    for (int i = 0; i < 100; ++i) {
        player.write(480);
        player.play(480);
    }
    player.play(480);
    player.write(480);
    player.play(480);
    const auto early = drain(*tap);
    int64_t next = 0;
    for (const Record& record : early) {
        check(intact(record) && record.frame == next, "what fitted is whole");
        next += record.frames;
    }
    check(early.size() == (tap->capacity() - proof::Tap::kReserve) / (proof::Tap::kHeader + 480 * Player::kFrame), "filled up to the reserve");
    player.write(480);
    player.play(480);
    expect(drain(*tap), {{101 * 480, 480, proof::GAP}}, "the gap comes with the next record that fits");
    check(!tap->takeBroken(), "left out samples break nothing");
    for (int i = 0; i < 100; ++i) {
        player.write(480);
        player.play(480, i < 40);
    }
    const auto late = drain(*tap);
    check(late.size() > 60 && late.back().flags == proof::LOST && late.back().frame == 201 * 480 && !tap->takeBroken(), "lost blocks use the reserve");
    for (int i = 0; i < 5000; ++i) {
        player.write(1);
        player.play(1, false);
    }
    check(tap->takeBroken() && !tap->takeBroken(), "lost blocks without room are told");
}

void marksHoldFromTheirFrame() {
    Player player(20000);
    const auto tap = player.feed.watch(0);
    player.write(20000);
    tap->mark(0, 1, 1);
    tap->mark(700, 1, 2);
    player.play(1000);
    auto records = drain(*tap);
    expect(records, {{0, 700, proof::STARTS}, {700, 300, 0}}, "a block is parted at the join");
    check(records.size() == 2 && records[0].song == 1 && records[1].song == 2 && records[1].epoch == 1, "each part has its song");
    // the next song was planned, then the delay changed
    tap->mark(5000, 1, 3);
    tap->mark(1500, 2, 2);
    player.play(5000);
    records = drain(*tap);
    expect(records, {{1000, 500, 0}, {1500, 4500, 0}}, "a later mark replaces those behind it");
    check(records.size() == 2 && records[0].epoch == 1 && records[1].epoch == 2 && records[1].song == 2, "with its epoch");
    // a seek before the planned song
    tap->mark(19000, 2, 4);
    player.feed.reset();
    tap->mark(player.written, 3, 2);
    player.write(1000);
    player.play(1000);
    records = drain(*tap);
    expect(records, {{20000, 1000, proof::STARTS}}, "the index goes on after a seek");
    check(records.size() == 1 && records[0].epoch == 3 && records[0].song == 2, "in the new epoch");
    // many seeks in a pause
    for (uint32_t i = 0; i < 100; ++i) {
        player.feed.reset();
        check(tap->mark(player.written, 10 + i, 5), "a seek makes room");
    }
    player.write(10);
    player.play(10);
    records = drain(*tap);
    check(records.size() == 1 && records[0].epoch == 109, "the last seek counts");
    for (uint32_t i = 0; i < 17; ++i) check(tap->mark(player.written + i, 200, i) == (i < 16), "room for 16 marks");
    check(tap->takeBroken(), "a mark that found no room is told");
    // taken back and sent again, as alsa does it
    proof::Tap again(0, proof::S16, 1);
    const uint8_t samples[400] = {};
    again.mark(0, 1, 1);
    again.mark(100, 1, 2);
    again.put(0, samples, 200);
    again.put(50, samples, 100);
    again.put(150, samples, 50);
    again.commit();
    records = drain(again);
    expect(records, {{0, 100, proof::STARTS}, {100, 100, 0}, {50, 50, 0}, {100, 50, 0}, {150, 50, 0}}, "frames go out twice");
    check(records.size() == 5 && records[2].song == 1 && records[3].song == 2, "under the same song as before");
    // a whole device buffer again, from before the join
    proof::Tap large(4 << 20, proof::S32, 2);
    std::vector<int32_t> sound(51000 * 2);
    for (size_t i = 0; i < sound.size(); ++i) sound[i] = sampleAt(static_cast<int64_t>(i / 2), static_cast<int>(i % 2));
    const auto send = [&](int64_t frame, uint32_t frames) {
        large.put(frame, reinterpret_cast<const uint8_t*>(sound.data() + frame * 2), frames);
        large.commit();
    };
    large.mark(0, 1, 1);
    large.mark(50000, 1, 2);
    send(12000, 38400);
    drain(large);
    send(12001, 38400);
    send(50401, 100);
    int64_t next = 12001;
    bool right = true;
    for (const Record& record : drain(large)) {
        right = right && intact(record) && record.frame == next && record.samples.size() + proof::Tap::kHeader <= proof::Tap::kLargest;
        next += record.frames;
        right = right && record.song == (record.frame < 50000 ? 1u : 2u) && (record.frame >= 50000 || next <= 50000);
    }
    check(right, "a large block that goes out again is parted too");
    check(next == 50501, "and what follows it arrives");
}

void largeBlocksAndSmallReaders() {
    Player player(40000);
    auto tap = player.feed.watch(1 << 20);
    check(tap->capacity() == 1 << 20, "as large as asked for");
    player.write(40000);
    player.play(40000);
    Bytes small(100);
    check(tap->read(small.data(), small.size()) == 0, "no half records");
    int64_t next = 0;
    for (const Record& record : drain(*tap)) {
        check(intact(record) && record.frame == next && record.samples.size() + proof::Tap::kHeader <= proof::Tap::kLargest, "parts of a large block");
        next += record.frames;
    }
    check(next == 40000, "all of it");
    std::shared_ptr<proof::Tap> kept;
    {
        Player gone(1000);
        kept = gone.feed.watch(0);
        gone.write(100);
        gone.play(100);
        check(!kept->closed(), "open while the stream lives");
    }
    check(kept->closed() && drain(*kept).size() == 1, "the last records outlive the stream");
}

void twoThreads() {
    constexpr int64_t total = 3000000;
    Player player(3000);
    const auto tap = player.feed.watch(0);
    std::atomic<bool> over{false};
    std::thread writer([&] {
        while (player.written < total) {
            if (!player.write(static_cast<size_t>(std::min<int64_t>(701, total - player.written)))) std::this_thread::yield();
        }
    });
    std::thread device([&] {
        Bytes buffer(1024 * Player::kFrame);
        int64_t played = 0;
        for (uint32_t i = 0; played < total; ++i) {
            const uint32_t content = player.feed.fill(buffer.data(), 1 + i * 89 % 1024);
            player.feed.handed(true);
            played += content;
            if (!content) std::this_thread::yield();
        }
        over = true;
    });
    int64_t next = 0, seen = 0;
    bool right = true;
    for (bool last = false; !last;) {
        last = over;
        for (const Record& record : drain(*tap)) {
            right = right && record.frame >= next && intact(record);
            next = record.frame + record.frames;
            seen += record.frames;
        }
    }
    writer.join();
    device.join();
    check(right && next <= total && seen > total / 100, "whole records in order while all three run");
    std::printf("threads: %lld of %lld frames seen\n", static_cast<long long>(seen), static_cast<long long>(total));
}

}

int main() {
    theSampleBytesStay();
    theTapSeesWhatTheDeviceGets();
    nobodyWatches();
    onlyWhatTheDriverTookCounts();
    rampsAreLeftOut();
    silenceIsToldWhenSoundFollows();
    aFullRingLosesNoGap();
    marksHoldFromTheirFrame();
    largeBlocksAndSmallReaders();
    twoThreads();
    if (!failures) std::puts("proof tap: all good");
    return failures ? 1 : 0;
}

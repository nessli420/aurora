#pragma once
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <memory>
#include "proof_tap.h"

// what the outputs of every system share, free of their headers so that it can be tested without a device
namespace aurora::stream {

enum Encoding { S16 = 0, S24 = 1, S24In32 = 2, S32 = 3, F32 = 4, EncodingCount = 5 };

inline size_t sampleBytes(int encoding) {
    switch (encoding) {
    case S16: return 2;
    case S24: return 3;
    default: return 4;
    }
}

class ByteRing {
public:
    explicit ByteRing(size_t capacity) : data_(new uint8_t[capacity]), capacity_(capacity) {}

    size_t capacity() const { return capacity_; }
    size_t readable() const { return static_cast<size_t>(write_.load(std::memory_order_acquire) - read_.load(std::memory_order_acquire)); }

    // bytes read or dropped since the beginning
    uint64_t position() const { return read_.load(std::memory_order_relaxed); }

    template <class Copy>
    size_t write(size_t size, Copy&& copy) {
        const uint64_t at = write_.load(std::memory_order_relaxed);
        const size_t count = std::min(size, capacity_ - static_cast<size_t>(at - read_.load(std::memory_order_acquire)));
        if (!count) return 0;
        const size_t offset = static_cast<size_t>(at % capacity_), first = std::min(count, capacity_ - offset);
        copy(data_.get() + offset, size_t{0}, first);
        if (count > first) copy(data_.get(), first, count - first);
        write_.store(at + count, std::memory_order_release);
        return count;
    }

    void peek(uint8_t* target, size_t size) const {
        const uint64_t at = read_.load(std::memory_order_relaxed);
        const size_t offset = static_cast<size_t>(at % capacity_), first = std::min(size, capacity_ - offset);
        std::memcpy(target, data_.get() + offset, first);
        if (size > first) std::memcpy(target + first, data_.get(), size - first);
    }

    void skip(size_t size) { read_.store(read_.load(std::memory_order_relaxed) + size, std::memory_order_release); }

    void read(uint8_t* target, size_t size) {
        peek(target, size);
        skip(size);
    }

    void drop() { read_.store(write_.load(std::memory_order_acquire), std::memory_order_release); }

private:
    std::unique_ptr<uint8_t[]> data_;
    size_t capacity_;
    std::atomic<uint64_t> write_{0};
    std::atomic<uint64_t> read_{0};
};

// a short fade of interleaved samples, the same for every channel
class Ramp {
public:
    void configure(int encoding, int channels, int rate) {
        encoding_ = encoding;
        channels_ = static_cast<size_t>(channels);
        bytes_ = sampleBytes(encoding);
        length_ = std::max<uint32_t>(1, static_cast<uint32_t>(rate) * kMilliseconds / 1000);
        stop();
    }

    uint32_t length() const { return length_; }
    bool active() const { return mode_ != Mode::None; }
    bool falling() const { return mode_ == Mode::Fall; }
    // how much of a fall is still to be heard
    uint32_t left() const { return falling() ? length_ - at_ : 0; }
    // how many of the next frames it changes
    uint32_t rest() const { return active() ? length_ - at_ : 0; }

    void rise() { begin(Mode::Rise); }
    void fall() { begin(Mode::Fall); }
    void stop() { begin(Mode::None); }

    void apply(uint8_t* data, size_t frames) {
        if (falling() && !left()) {
            std::memset(data, 0, frames * channels_ * bytes_);
            return;
        }
        for (size_t frame = 0; frame < frames && active(); ++frame) {
            const double x = static_cast<double>(falling() ? length_ - 1 - at_ : at_) / length_;
            const double gain = x * x * (3 - 2 * x);
            for (size_t channel = 0; channel < channels_; ++channel) scale(data + (frame * channels_ + channel) * bytes_, gain);
            if (++at_ < length_) continue;
            if (falling()) {
                // silent from here on
                std::memset(data + (frame + 1) * channels_ * bytes_, 0, (frames - frame - 1) * channels_ * bytes_);
                return;
            }
            stop();
        }
    }

    // moves on as apply does, for samples that went out already
    void skip(size_t frames) {
        if (!active()) return;
        at_ = static_cast<uint32_t>(std::min<size_t>(length_, at_ + frames));
        if (at_ == length_ && !falling()) stop();
    }

private:
    enum class Mode { None, Rise, Fall };
    static constexpr uint32_t kMilliseconds = 8;

    void begin(Mode mode) {
        mode_ = mode;
        at_ = 0;
    }

    void scale(uint8_t* sample, double gain) const {
        if (encoding_ == F32) {
            float value;
            std::memcpy(&value, sample, 4);
            value = static_cast<float>(value * gain);
            std::memcpy(sample, &value, 4);
            return;
        }
        uint32_t raw = 0;
        for (size_t i = 0; i < bytes_; ++i) raw |= static_cast<uint32_t>(sample[i]) << (8 * (4 - bytes_ + i));
        // rounded to the bits the format really has
        const int unused = encoding_ == S16 ? 16 : encoding_ == S32 ? 0 : 8;
        const int64_t value = static_cast<int32_t>(raw) >> unused;
        raw = static_cast<uint32_t>(std::llround(static_cast<double>(value) * gain)) << unused;
        for (size_t i = 0; i < bytes_; ++i) sample[i] = static_cast<uint8_t>(raw >> (8 * (4 - bytes_ + i)));
    }

    int encoding_ = S16;
    size_t channels_ = 2;
    size_t bytes_ = 2;
    uint32_t length_ = 1;
    uint32_t at_ = 0;
    Mode mode_ = Mode::None;
};

// tells how much of the content a device has played when silence was put between it
class Timeline {
public:
    void reset() { *this = Timeline(); }

    // counts from here on, while the device still plays what it was handed before
    void restart() {
        const uint64_t before = total();
        reset();
        base_ = before;
    }

    uint64_t total() const { return base_ + handed_; }

    void add(uint64_t content, uint64_t silence) {
        handed_ += content;
        if (silence) addGap(handed_, silence);
        handed_ += silence;
    }

    // the device stands at this frame of all it was handed
    void moveTo(uint64_t frame) {
        position_ = std::min(frame - std::min(frame, base_), handed_);
        while (count_ && gaps_[head_].start + gaps_[head_].length <= position_) {
            passed_ += gaps_[head_].length;
            head_ = (head_ + 1) % gaps_.size();
            --count_;
        }
    }

    uint64_t played() const {
        const uint64_t partial = count_ && gaps_[head_].start < position_ ? position_ - gaps_[head_].start : 0;
        return position_ - passed_ - partial;
    }

    uint64_t queued() const { return handed_ - silence_ - played(); }

private:
    struct Gap {
        uint64_t start;
        uint64_t length;
    };

    void addGap(uint64_t start, uint64_t length) {
        silence_ += length;
        if (count_) {
            Gap& last = gaps_[(head_ + count_ - 1) % gaps_.size()];
            if (last.start + last.length == start || count_ == gaps_.size()) {
                last.length += length;
                return;
            }
        }
        gaps_[(head_ + count_) % gaps_.size()] = {start, length};
        ++count_;
    }

    std::array<Gap, 64> gaps_{};
    size_t head_ = 0;
    size_t count_ = 0;
    uint64_t base_ = 0;
    uint64_t handed_ = 0;
    uint64_t silence_ = 0;
    uint64_t passed_ = 0;
    uint64_t position_ = 0;
};

// frames that passed on a clock with its own frequency, without running over
inline uint64_t clockFrames(uint64_t position, uint64_t frequency, uint64_t rate) {
    return position / frequency * rate + position % frequency * rate / frequency;
}

// dsd that looks like pcm: under a marker that changes with every frame lie 16 bits of each channel. A dac takes frames
// without the right marker for sound, so they are marked last, whatever was put between them
class Dop {
public:
    static constexpr uint8_t kIdle = 0x69;

    static bool fits(int encoding) { return encoding == S24 || encoding == S24In32 || encoding == S32; }

    void configure(int encoding, int channels) {
        channels_ = static_cast<size_t>(channels);
        bytes_ = sampleBytes(encoding);
    }

    // the silence of dsd, still without markers
    void idle(uint8_t* data, size_t frames) const {
        std::memset(data, kIdle, frames * channels_ * bytes_);
        if (bytes_ == 4) for (size_t i = 0; i < frames * channels_; ++i) data[i * 4] = 0;
    }

    void mark(uint8_t* data, size_t frames) {
        for (size_t frame = 0; frame < frames; ++frame) {
            for (size_t channel = 0; channel < channels_; ++channel) data[(frame * channels_ + channel + 1) * bytes_ - 1] = marker_;
            marker_ ^= 0xFF;
        }
    }

    // moves on as mark does
    void skip(size_t frames) {
        if (frames % 2) marker_ ^= 0xFF;
    }

private:
    size_t channels_ = 2;
    size_t bytes_ = 4;
    uint8_t marker_ = 0x05;
};

// fills a device buffer from the ring, and with silence where the ring has nothing
class Feed {
public:
    Feed(size_t capacityFrames, int encoding, int channels, int rate, bool dop = false)
        : frameBytes_(sampleBytes(encoding) * static_cast<size_t>(channels)), ring_(capacityFrames * frameBytes_), isDop_(dop), encoding_(encoding), channels_(channels) {
        ramp_.configure(encoding, channels, rate);
        dop_.configure(encoding, channels);
    }

    ByteRing& ring() { return ring_; }
    const ByteRing& ring() const { return ring_; }
    Ramp& ramp() { return ramp_; }
    Timeline& timeline() { return timeline_; }
    uint32_t waiting() const { return static_cast<uint32_t>(ring_.readable() / frameBytes_); }
    // a fall ends with its ramp, or before when nothing is left to play
    bool fallen() const { return ramp_.falling() && (!ramp_.left() || !waiting()); }

    // dop has no fades: in a pause the device goes on with dsd silence instead
    void hold(bool on) { held_ = on; }
    bool held() const { return held_; }

    // returns how many frames of content went in; the ones behind a fall stay for later
    uint32_t fill(uint8_t* data, uint32_t frames) {
        if (isDop_) return fillDop(data, frames);
        uint32_t content = std::min(waiting(), frames);
        if (ramp_.falling()) content = std::min(content, ramp_.left());
        proof::Tap* tap = watching_ = proof_.tap();
        const uint32_t ramped = tap ? std::min(ramp_.rest(), content) : 0;
        if (tap) from_ = index();
        if (content) {
            ring_.read(data, content * frameBytes_);
            ramp_.apply(data, content);
        }
        if (content < frames) std::memset(data + content * frameBytes_, 0, (frames - content) * frameBytes_);
        timeline_.add(content, frames - content);
        if (tap) {
            content_ = content;
            tap->cancel();
            tap->put(from_, data, ramped, proof::LEFT_OUT);
            tap->put(from_ + ramped, data + ramped * frameBytes_, content - ramped);
            if (content < frames && !ramp_.falling()) tap->lack(from_ + content);
        }
        return content;
    }

    // tells the check whether the driver took the block of the last fill
    void handed(bool taken) {
        if (!watching_) return;
        if (!taken) {
            watching_->cancel();
            watching_->put(from_, nullptr, content_, proof::LOST);
        }
        watching_->commit();
        watching_ = nullptr;
    }

    // for the bit-perfect check, not from the audio thread; null for dop
    std::shared_ptr<proof::Tap> watch(size_t bytes) { return isDop_ ? nullptr : proof_.open(bytes, encoding_, channels_); }
    void unwatch() { proof_.stop(); }

    void reset() {
        ring_.drop();
        if (proof::Tap* tap = proof_.tap()) tap->jump(index());
        ramp_.stop();
        timeline_.reset();
    }

    // forgets what is waiting while the device plays on
    void restart() {
        ring_.drop();
        timeline_.restart();
    }

private:
    // the frame that is read next, counted over every drop
    int64_t index() const { return static_cast<int64_t>(ring_.position() / frameBytes_); }

    uint32_t fillDop(uint8_t* data, uint32_t frames) {
        const uint32_t content = held_ ? 0 : std::min(waiting(), frames);
        if (content) ring_.read(data, content * frameBytes_);
        dop_.idle(data + content * frameBytes_, frames - content);
        dop_.mark(data, frames);
        timeline_.add(content, frames - content);
        return content;
    }

    size_t frameBytes_;
    ByteRing ring_;
    Dop dop_;
    bool isDop_;
    bool held_ = false;
    Ramp ramp_;
    Timeline timeline_;
    int encoding_;
    int channels_;
    proof::Slot proof_;
    proof::Tap* watching_ = nullptr;
    int64_t from_ = 0;
    uint32_t content_ = 0;
};

}

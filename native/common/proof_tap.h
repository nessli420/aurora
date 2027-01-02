#pragma once
#include <algorithm>
#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <limits>
#include <memory>

// what the bit-perfect check sees of an output; c++11, as the android driver uses it too
namespace aurora { namespace proof {

// the first five are those of stream_core.h
enum Encoding { S16 = 0, S24 = 1, S24In32 = 2, S32 = 3, F32 = 4, S24Low = 5, F64 = 6 };

// gap: silence went out right before this record; starts: nothing is known of what was before it
enum Flag : uint32_t { LOST = 1, LEFT_OUT = 2, GAP = 4, STARTS = 8 };

inline size_t sampleBytes(int encoding) {
    switch (encoding) {
    case S16: return 2;
    case S24: return 3;
    case F64: return 8;
    default: return 4;
    }
}

// a ring of records from the audio thread to the checker, which never waits and leaves out what does not fit
class Tap {
public:
    static constexpr size_t kHeader = 32;
    // no record is larger, so a reader with this much room gets every one
    static constexpr size_t kLargest = 64 * 1024;
    static constexpr size_t kLeast = 2 * kLargest;
    // only for records without samples
    static constexpr size_t kReserve = 4096;

    Tap(size_t capacity, int encoding, int channels)
        : capacity_((std::max(capacity, size_t{kLeast}) + 7) / 8 * 8), data_(new uint8_t[capacity_]), encoding_(encoding), channels_(channels),
          frameBytes_(sampleBytes(encoding) * static_cast<size_t>(channels)) {
        // touched here, so that the audio thread meets no page fault
        std::memset(data_.get(), 0, capacity_);
    }

    size_t capacity() const { return capacity_; }

    // audio thread: forgets a block that was never committed
    void cancel() {
        due_ |= carried_;
        carried_ = 0;
        staged_ = 0;
    }

    // audio thread: notes frames from this index on, without samples if data is null; unseen until the commit
    void put(int64_t frame, const uint8_t* data, uint32_t frames, uint32_t flags = 0) {
        if (!frames) return;
        if (frame > next_) due_ = STARTS;
        if (lacking_ && lackAt_ == frame) due_ |= GAP;
        lacking_ = false;
        while (frames) {
            const uint32_t count = static_cast<uint32_t>(std::min<int64_t>(frames, reach(frame)));
            if (stage(frame, data, count, flags | due_)) {
                carried_ |= due_;
                due_ = 0;
            }
            frame += count;
            frames -= count;
            if (data) data += count * frameBytes_;
        }
        next_ = frame;
    }

    // audio thread: silence went out where this frame was due; only told once it follows
    void lack(int64_t frame) {
        lacking_ = true;
        lackAt_ = frame;
    }

    // audio thread: what was waiting is dropped, and this frame is the next one
    void jump(int64_t frame) {
        cancel();
        reach(frame);
        reached_.store(marked_.load(std::memory_order_acquire), std::memory_order_release);
        lacking_ = false;
        due_ = STARTS;
    }

    // audio thread: the driver took the block
    void commit() {
        if (staged_) write_.store(write_.load(std::memory_order_relaxed) + staged_, std::memory_order_release);
        staged_ = 0;
        carried_ = 0;
    }

    // one other thread: frames from this index on belong to this epoch and song; replaces marks that lie behind it
    bool mark(int64_t frame, uint32_t epoch, uint32_t song) {
        const uint32_t at = marked_.load(std::memory_order_relaxed);
        if (at - reached_.load(std::memory_order_acquire) == marks_.size()) {
            broken_.store(true);
            return false;
        }
        marks_[at % marks_.size()] = {frame, epoch, song};
        marked_.store(at + 1, std::memory_order_release);
        return true;
    }

    // checker: as many whole records as fit
    size_t read(uint8_t* target, size_t size) {
        uint64_t at = read_.load(std::memory_order_relaxed);
        const uint64_t end = write_.load(std::memory_order_acquire);
        size_t done = 0;
        while (at != end) {
            uint32_t payload;
            std::memcpy(&payload, data_.get() + at % capacity_, 4);
            const size_t length = padded(payload);
            if (length > size - done) break;
            const size_t offset = static_cast<size_t>(at % capacity_), first = std::min(length, capacity_ - offset);
            std::memcpy(target + done, data_.get() + offset, first);
            std::memcpy(target + done + first, data_.get(), length - first);
            done += length;
            at += length;
        }
        read_.store(at, std::memory_order_release);
        return done;
    }

    // checker: a mark or a record without samples got lost since the last call, so it has to start over
    bool takeBroken() { return broken_.exchange(false); }

    // the stream is gone; what is in the ring can still be read
    bool closed() const { return closed_.load(std::memory_order_acquire); }
    void close() { closed_.store(true, std::memory_order_release); }

private:
    struct Mark {
        int64_t frame;
        uint32_t epoch;
        uint32_t song;
    };

    static size_t padded(size_t payload) { return kHeader + (payload + 7) / 8 * 8; }

    // takes over the newest mark up to this frame and returns how many frames one record may take
    int64_t reach(int64_t frame) {
        const uint32_t end = marked_.load(std::memory_order_acquire);
        uint32_t from = reached_.load(std::memory_order_relaxed);
        for (uint32_t i = end; i != from; --i) {
            const Mark& mark = marks_[(i - 1) % marks_.size()];
            if (mark.frame > frame) continue;
            before_ = now_;
            now_ = mark;
            reached_.store(from = i, std::memory_order_release);
            break;
        }
        const int64_t most = static_cast<int64_t>((kLargest - kHeader) / frameBytes_);
        // alsa sends frames again that it took back, maybe from before the mark
        if (frame < now_.frame) return std::min(now_.frame - frame, most);
        int64_t next = std::numeric_limits<int64_t>::max();
        for (uint32_t i = from; i != end; ++i) next = std::min(next, marks_[i % marks_.size()].frame);
        return std::min(next - frame, most);
    }

    bool stage(int64_t frame, const uint8_t* data, uint32_t frames, uint32_t flags) {
        const size_t payload = data ? frames * frameBytes_ : 0, length = padded(payload);
        const uint64_t at = write_.load(std::memory_order_relaxed) + staged_;
        const size_t room = capacity_ - static_cast<size_t>(at - read_.load(std::memory_order_acquire));
        if (length + (data ? size_t{kReserve} : 0) > room) {
            if (!data) broken_.store(true);
            return false;
        }
        const Mark& mark = frame < now_.frame ? before_ : now_;
        uint8_t header[kHeader];
        number(header, payload, 4);
        number(header + 4, static_cast<uint64_t>(encoding_), 2);
        number(header + 6, static_cast<uint64_t>(channels_), 2);
        number(header + 8, flags, 4);
        number(header + 12, frames, 4);
        number(header + 16, mark.epoch, 4);
        number(header + 20, mark.song, 4);
        number(header + 24, static_cast<uint64_t>(frame), 8);
        copy(at, header, kHeader);
        if (payload) copy(at + kHeader, data, payload);
        const uint8_t zeros[8] = {};
        copy(at + kHeader + payload, zeros, length - kHeader - payload);
        staged_ += length;
        return true;
    }

    static void number(uint8_t* target, uint64_t value, int bytes) {
        for (int i = 0; i < bytes; ++i) target[i] = static_cast<uint8_t>(value >> (8 * i));
    }

    void copy(uint64_t at, const uint8_t* source, size_t size) {
        const size_t offset = static_cast<size_t>(at % capacity_), first = std::min(size, capacity_ - offset);
        std::memcpy(data_.get() + offset, source, first);
        std::memcpy(data_.get(), source + first, size - first);
    }

    const size_t capacity_;
    const std::unique_ptr<uint8_t[]> data_;
    const int encoding_;
    const int channels_;
    const size_t frameBytes_;
    std::atomic<uint64_t> write_{0};
    std::atomic<uint64_t> read_{0};
    std::array<Mark, 16> marks_{};
    std::atomic<uint32_t> marked_{0};
    std::atomic<uint32_t> reached_{0};
    std::atomic<bool> broken_{false};
    std::atomic<bool> closed_{false};
    Mark now_{0, 0, 0};
    Mark before_{0, 0, 0};
    size_t staged_ = 0;
    int64_t next_ = 0;
    int64_t lackAt_ = 0;
    bool lacking_ = false;
    uint32_t due_ = STARTS;
    uint32_t carried_ = 0;
};

// a stream's place for its one tap, which stays in memory as long as the stream
class Slot {
public:
    ~Slot() {
        if (kept_) kept_->close();
    }

    // not for the audio thread, and one caller at a time; a second call goes on with the same tap
    std::shared_ptr<Tap> open(size_t capacity, int encoding, int channels) {
        if (!kept_) kept_ = std::make_shared<Tap>(capacity, encoding, channels);
        tap_.store(kept_.get(), std::memory_order_release);
        return kept_;
    }

    void stop() { tap_.store(nullptr, std::memory_order_release); }

    // null while nobody watches
    Tap* tap() const { return tap_.load(std::memory_order_acquire); }

private:
    std::shared_ptr<Tap> kept_;
    std::atomic<Tap*> tap_{nullptr};
};

} }

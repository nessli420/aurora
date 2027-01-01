#pragma once
#include <alsa/asoundlib.h>
#include "stream_core.h"
#include <algorithm>
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <cstring>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace aurora::alsa {

using stream::ByteRing;
using stream::EncodingCount;
using stream::S16;
using stream::S24;
using stream::S24In32;
using stream::S32;
using stream::F32;

struct DeviceInfo {
    std::string id;
    std::string card;
    std::string name;
    std::string driver;
    std::string plug;
};

int listDevices(std::vector<DeviceInfo>& devices);
bool chooseFormat(snd_pcm_t* pcm, const snd_pcm_hw_params_t* space, int encoding, int channels, int rate, snd_pcm_format_t& format);
void repack24In32(uint8_t* data, size_t bytes);
int capabilities(const std::string& device, const std::vector<int>& rates, int channels, std::vector<int>& masks);

struct HardwareLevel {
    long minCentiDb = 0;
    long maxCentiDb = 0;
    long centiDb = 0;
    bool muted = false;
    bool canMute = false;
};

int readHardwareVolume(const std::string& device, HardwareLevel& level);
int writeHardwareVolume(const std::string& device, long centiDb, bool mute);

struct StreamStatus {
    int64_t played = 0;
    int64_t buffered = 0;
    int64_t underruns = 0;
    int64_t flags = 0;
    int64_t lastError = 0;
    int64_t latencyUs = 0;
    int64_t positionNanos = 0;
    int64_t bufferFrames = 0;
    int64_t ringFrames = 0;
};

class Stream {
public:
    using Copy = std::function<void(uint8_t* target, size_t offset, size_t count)>;

    static int open(const std::string& device, int rate, int channels, int encoding, int bufferMs, const std::vector<int>& rates,
        bool dop, std::shared_ptr<Stream>& stream);
    ~Stream();
    Stream(const Stream&) = delete;
    Stream& operator=(const Stream&) = delete;

    const std::string& device() const { return device_; }
    const std::vector<int>& capabilities() const { return capabilities_; }
    int write(size_t size, int timeoutMs, const Copy& copy);
    int resume();
    int pause();
    int flush();
    void close();
    StreamStatus status();

private:
    Stream() = default;
    int configure(int rate, int channels, int encoding, int bufferMs);
    void run();
    void pump();
    void pumpDop();
    void idleOut();
    void lookAtDevice();
    int prefillAndStart();
    void transfer(snd_pcm_uframes_t frames);
    bool fadeOut();
    void takeBack(uint64_t frames);
    size_t waiting() const { return static_cast<size_t>(again_) + ring_->readable() / frameBytes_; }
    bool recover(int error);
    void fail(int error);

    std::string device_;
    std::vector<int> capabilities_;
    snd_pcm_t* pcm_ = nullptr;
    int rate_ = 0;
    size_t frameBytes_ = 0;
    bool repack24_ = false;
    bool canPause_ = false;
    snd_pcm_uframes_t bufferFrames_ = 0;
    snd_pcm_uframes_t periodFrames_ = 0;
    std::unique_ptr<ByteRing> ring_;
    std::vector<uint8_t> scratch_;
    // the last frames the device was given; those a pause took back go out again before the ring goes on
    std::vector<uint8_t> sent_;
    uint64_t sentFrames_ = 0;
    uint64_t again_ = 0;
    stream::Ramp ramp_;
    // a stream of dop never stops between its songs: it gets dsd silence while it is held or has nothing to play
    bool isDop_ = false;
    bool held_ = false;
    bool starving_ = false;
    stream::Dop dop_;
    stream::Timeline timeline_;
    std::thread thread_;

    std::mutex lock_;
    std::condition_variable wake_;
    std::mutex spaceLock_;
    std::condition_variable space_;
    bool playing_ = false;
    bool pausedInHardware_ = false;
    bool needStart_ = true;
    uint64_t written_ = 0;
    std::atomic<int64_t> underruns_{0};
    std::atomic<int> lastError_{0};
    std::atomic<bool> invalidated_{false};
    std::atomic<bool> realtimeRefused_{false};
    std::atomic<bool> closing_{false};
};

}

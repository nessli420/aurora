#pragma once
#include <windows.h>
#include <audioclient.h>
#include <mmdeviceapi.h>
#include <wrl/client.h>
#include "stream_core.h"
#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <functional>
#include <future>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace aurora::audio {

using Microsoft::WRL::ComPtr;

struct DeviceInfo {
    std::wstring id;
    std::wstring name;
    int formFactor = 0;
};

using DeviceCallback = std::function<void(int kind, std::wstring id, int64_t value)>;

struct HardwareLevel {
    float minDb = 0;
    float maxDb = 0;
    float stepDb = 0;
    float db = 0;
    bool muted = false;
    bool canMute = false;
};

bool makeFormat(int rate, int channels, int encoding, WAVEFORMATEXTENSIBLE& format);
HRESULT findDevice(const std::wstring& id, IMMDevice** device);
HRESULT listDevices(std::vector<DeviceInfo>& devices);
HRESULT defaultDevice(std::wstring& id);
HRESULT mixFormat(const std::wstring& id, WAVEFORMATEXTENSIBLE& format);
HRESULT probeFormat(const std::wstring& id, bool exclusive, int rate, int channels, int encoding);
bool isRenderEndpoint(IMMDeviceEnumerator* enumerator, const std::wstring& id);
HRESULT watchDevices(DeviceCallback callback, ComPtr<IMMDeviceEnumerator>& enumerator, ComPtr<IMMNotificationClient>& client);
HRESULT readHardwareVolume(const std::wstring& id, HardwareLevel& level);
HRESULT writeHardwareVolume(const std::wstring& id, float db, bool mute);

struct StreamConfig {
    std::wstring deviceId;
    bool exclusive = false;
    int rate = 0;
    int channels = 0;
    int encoding = 0;
    int bufferMs = 0;
    bool dop = false;
};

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

class Stream : public std::enable_shared_from_this<Stream> {
public:
    enum class Command { Resume = 1, Pause, Flush, Close };
    using Copy = std::function<void(uint8_t* target, size_t offset, size_t count)>;

    static HRESULT open(const StreamConfig& config, std::function<void(const std::wstring&)> onInvalidated,
        std::shared_ptr<Stream>& stream);
    ~Stream();
    Stream(const Stream&) = delete;
    Stream& operator=(const Stream&) = delete;

    const std::wstring& deviceId() const { return deviceId_; }
    int write(size_t size, int timeoutMs, const Copy& copy);
    HRESULT command(Command command);
    void close();
    StreamStatus status() const;
    // for the bit-perfect check; null where the samples are mixed or no pcm
    std::shared_ptr<proof::Tap> watch(size_t bytes);
    void unwatch() { feed_->unwatch(); }

private:
    explicit Stream(const StreamConfig& config);
    HRESULT activate();
    HRESULT initialize();
    void run(std::promise<HRESULT>* ready);
    void loop();
    HRESULT execute(Command command);
    HRESULT start();
    bool fill(bool prefill);
    void probe();
    void fail(HRESULT hr);
    void publish();
    void fadeOut();
    void idleOut();
    void refreshLatency();

    StreamConfig config_;
    std::wstring deviceId_;
    WAVEFORMATEXTENSIBLE format_{};
    uint32_t frameBytes_ = 0;
    ComPtr<IMMDevice> device_;
    ComPtr<IAudioClient> client_;
    ComPtr<IAudioRenderClient> render_;
    ComPtr<IAudioClock> clock_;
    uint64_t clockFrequency_ = 0;
    UINT32 bufferFrames_ = 0;
    HANDLE audioEvent_ = nullptr;
    HANDLE commandEvent_ = nullptr;
    HANDLE ackEvent_ = nullptr;
    HANDLE spaceEvent_ = nullptr;
    std::thread thread_;
    std::unique_ptr<stream::Feed> feed_;
    std::function<void(const std::wstring&)> onInvalidated_;

    std::mutex commandMutex_;
    std::atomic<int> pending_{0};
    std::atomic<uint32_t> commandSeq_{0};
    std::atomic<uint32_t> ackSeq_{0};
    std::atomic<HRESULT> commandResult_{S_OK};
    bool finished_ = false;
    std::mutex watchMutex_;

    bool playing_ = false;
    bool prefill_ = true;
    bool starving_ = false;
    uint64_t positionQpc_ = 0;

    std::atomic<uint32_t> sequence_{0};
    std::atomic<uint64_t> played_{0};
    std::atomic<uint64_t> queued_{0};
    std::atomic<uint64_t> qpc_{0};
    std::atomic<int64_t> underruns_{0};
    std::atomic<int64_t> latency_{0};
    std::atomic<int> flags_{0};
    std::atomic<HRESULT> lastError_{S_OK};
    std::atomic<bool> closing_{false};
    std::atomic<bool> invalidated_{false};
};

}

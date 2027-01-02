#include "audio/wasapi.h"
#include <avrt.h>

namespace aurora::audio {
namespace {

constexpr REFERENCE_TIME kSharedBuffer = 500000;
constexpr REFERENCE_TIME kMinimumPeriod = 100000;
constexpr DWORD kCommandTimeout = 5000;
constexpr DWORD kIdleProbe = 1000;
constexpr ULONGLONG kFadeTimeout = 150;

enum Flag : int {
    Playing = 1,
    Invalidated = 8,
    Exclusive = 16,
};

bool isInvalidation(HRESULT hr) {
    return hr == AUDCLNT_E_DEVICE_INVALIDATED || hr == AUDCLNT_E_RESOURCES_INVALIDATED || hr == AUDCLNT_E_SERVICE_NOT_RUNNING;
}

}

Stream::Stream(const StreamConfig& config)
    : config_(config),
      audioEvent_(CreateEventW(nullptr, FALSE, FALSE, nullptr)),
      commandEvent_(CreateEventW(nullptr, FALSE, FALSE, nullptr)),
      ackEvent_(CreateEventW(nullptr, FALSE, FALSE, nullptr)),
      spaceEvent_(CreateEventW(nullptr, FALSE, FALSE, nullptr)) {}

Stream::~Stream() {
    if (thread_.joinable()) thread_.detach();
    for (HANDLE event : {audioEvent_, commandEvent_, ackEvent_, spaceEvent_}) {
        if (event) CloseHandle(event);
    }
}

HRESULT Stream::open(const StreamConfig& config, std::function<void(const std::wstring&)> onInvalidated,
    std::shared_ptr<Stream>& stream) {
    std::shared_ptr<Stream> created(new Stream(config));
    if (!makeFormat(config.rate, config.channels, config.encoding, created->format_)) return E_INVALIDARG;
    if (config.dop && (!config.exclusive || !stream::Dop::fits(config.encoding))) return E_INVALIDARG;
    if (!created->audioEvent_ || !created->commandEvent_ || !created->ackEvent_ || !created->spaceEvent_) {
        return HRESULT_FROM_WIN32(GetLastError());
    }
    created->frameBytes_ = created->format_.Format.nBlockAlign;
    created->onInvalidated_ = std::move(onInvalidated);
    std::promise<HRESULT> ready;
    auto result = ready.get_future();
    created->thread_ = std::thread(&Stream::run, created.get(), &ready);
    const HRESULT hr = result.get();
    if (FAILED(hr)) {
        created->thread_.join();
        return hr;
    }
    stream = std::move(created);
    return S_OK;
}

HRESULT Stream::activate() {
    HRESULT hr = device_->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr, &client_);
    if (FAILED(hr)) return hr;
    ComPtr<IAudioClient2> client2;
    if (SUCCEEDED(client_.As(&client2))) {
        AudioClientProperties properties{};
        properties.cbSize = sizeof(properties);
        properties.eCategory = AudioCategory_Media;
        client2->SetClientProperties(&properties);
    }
    return S_OK;
}

HRESULT Stream::initialize() {
    HRESULT hr = findDevice(config_.deviceId, &device_);
    if (FAILED(hr)) return hr;
    LPWSTR id = nullptr;
    if (SUCCEEDED(device_->GetId(&id))) {
        deviceId_ = id;
        CoTaskMemFree(id);
    }
    if (FAILED(hr = activate())) return hr;
    if (config_.exclusive) {
        REFERENCE_TIME defaultPeriod = 0, minimumPeriod = 0;
        if (FAILED(hr = client_->GetDevicePeriod(&defaultPeriod, &minimumPeriod))) return hr;
        REFERENCE_TIME period = std::max(defaultPeriod, kMinimumPeriod);
        hr = client_->Initialize(AUDCLNT_SHAREMODE_EXCLUSIVE, AUDCLNT_STREAMFLAGS_EVENTCALLBACK, period, period, &format_.Format, nullptr);
        if (hr == AUDCLNT_E_BUFFER_SIZE_NOT_ALIGNED) {
            UINT32 frames = 0;
            if (FAILED(hr = client_->GetBufferSize(&frames))) return hr;
            period = static_cast<REFERENCE_TIME>(10000.0 * 1000 / format_.Format.nSamplesPerSec * frames + 0.5);
            client_.Reset();
            if (FAILED(hr = activate())) return hr;
            hr = client_->Initialize(AUDCLNT_SHAREMODE_EXCLUSIVE, AUDCLNT_STREAMFLAGS_EVENTCALLBACK, period, period, &format_.Format, nullptr);
        }
    } else {
        hr = client_->Initialize(AUDCLNT_SHAREMODE_SHARED,
            AUDCLNT_STREAMFLAGS_EVENTCALLBACK | AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM | AUDCLNT_STREAMFLAGS_SRC_DEFAULT_QUALITY,
            kSharedBuffer, 0, &format_.Format, nullptr);
    }
    if (FAILED(hr)) return hr;
    if (FAILED(hr = client_->SetEventHandle(audioEvent_))) return hr;
    if (FAILED(hr = client_->GetBufferSize(&bufferFrames_))) return hr;
    if (FAILED(hr = client_->GetService(IID_PPV_ARGS(&render_)))) return hr;
    if (FAILED(hr = client_->GetService(IID_PPV_ARGS(&clock_)))) return hr;
    if (FAILED(hr = clock_->GetFrequency(&clockFrequency_))) return hr;
    refreshLatency();
    const uint64_t frames = std::max<uint64_t>(static_cast<uint64_t>(config_.rate) * config_.bufferMs / 1000, 2ull * bufferFrames_);
    try {
        feed_ = std::make_unique<stream::Feed>(static_cast<size_t>(frames), config_.encoding, config_.channels, config_.rate, config_.dop);
    } catch (const std::bad_alloc&) {
        return E_OUTOFMEMORY;
    }
    flags_ = config_.exclusive ? Exclusive : 0;
    return S_OK;
}

void Stream::run(std::promise<HRESULT>* ready) {
    const HRESULT com = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    const HRESULT hr = FAILED(com) ? com : initialize();
    ready->set_value(hr);
    if (SUCCEEDED(hr)) {
        DWORD index = 0;
        const HANDLE task = AvSetMmThreadCharacteristicsW(L"Pro Audio", &index);
        if (task) AvSetMmThreadPriority(task, AVRT_PRIORITY_HIGH);
        loop();
        if (playing_) client_->Stop();
        if (task) AvRevertMmThreadCharacteristics(task);
    }
    clock_.Reset();
    render_.Reset();
    client_.Reset();
    device_.Reset();
    if (SUCCEEDED(com)) CoUninitialize();
}

void Stream::loop() {
    const HANDLE handles[] = {commandEvent_, audioEvent_};
    uint32_t handled = 0;
    for (;;) {
        const DWORD wait = WaitForMultipleObjects(2, handles, FALSE, playing_ ? 200 : kIdleProbe);
        const uint32_t seq = commandSeq_.load(std::memory_order_acquire);
        if (seq != handled) {
            const auto command = static_cast<Command>(pending_.load(std::memory_order_acquire));
            if (config_.dop) {
                if (command == Command::Pause || command == Command::Close) idleOut();
            } else if (command != Command::Resume) {
                fadeOut();
            }
            const HRESULT hr = execute(command);
            if (command != Command::Close) publish();
            handled = seq;
            commandResult_.store(FAILED(hr) && invalidated_ ? AUDCLNT_E_DEVICE_INVALIDATED : hr);
            ackSeq_.store(seq, std::memory_order_release);
            SetEvent(ackEvent_);
            if (command == Command::Close) return;
            continue;
        }
        if (invalidated_) continue;
        if (!playing_) {
            probe();
            continue;
        }
        if (wait == WAIT_OBJECT_0 + 1 || !config_.exclusive) {
            fill(false);
        } else {
            probe();
        }
        if (!invalidated_) publish();
    }
}

HRESULT Stream::execute(Command command) {
    if (command == Command::Close) return S_OK;
    if (invalidated_) return AUDCLNT_E_DEVICE_INVALIDATED;
    switch (command) {
    case Command::Resume:
        return start();
    case Command::Pause:
        if (playing_ && !config_.dop) {
            const HRESULT hr = client_->Stop();
            if (FAILED(hr)) {
                fail(hr);
                return hr;
            }
            playing_ = false;
        }
        return S_OK;
    case Command::Flush: {
        if (config_.dop) {
            feed_->hold(true);
            feed_->restart();
            starving_ = false;
            SetEvent(spaceEvent_);
            return S_OK;
        }
        if (playing_) client_->Stop();
        playing_ = starving_ = false;
        prefill_ = true;
        const HRESULT hr = client_->Reset();
        feed_->reset();
        SetEvent(spaceEvent_);
        if (FAILED(hr)) fail(hr);
        return hr;
    }
    default:
        return E_INVALIDARG;
    }
}

HRESULT Stream::start() {
    feed_->hold(false);
    if (playing_) return S_OK;
    // a song from its first sample stays as it is, only what was paused comes back softly
    if (prefill_) feed_->ramp().stop();
    else feed_->ramp().rise();
    if (prefill_ && !fill(true)) return lastError_.load();
    const HRESULT hr = client_->Start();
    if (FAILED(hr)) {
        fail(hr);
        return hr;
    }
    playing_ = true;
    prefill_ = false;
    starving_ = false;
    refreshLatency();
    return S_OK;
}

void Stream::refreshLatency() {
    REFERENCE_TIME latency = 0, period = 0;
    if (FAILED(client_->GetStreamLatency(&latency)) || !latency) client_->GetDevicePeriod(&period, nullptr);
    latency_.store(std::max(latency, period) / 10);
}

bool Stream::fill(bool prefill) {
    UINT32 frames = bufferFrames_;
    HRESULT hr = S_OK;
    if (!config_.exclusive) {
        UINT32 padding = 0;
        if (FAILED(hr = client_->GetCurrentPadding(&padding))) {
            fail(hr);
            return false;
        }
        frames -= std::min(padding, frames);
    }
    if (!frames) return true;
    BYTE* data = nullptr;
    if (FAILED(hr = render_->GetBuffer(frames, &data))) {
        fail(hr);
        return false;
    }
    const UINT32 content = feed_->fill(data, frames);
    if (content < frames) {
        if (!prefill && !feed_->ramp().falling() && !feed_->held()) {
            if (!starving_) underruns_.fetch_add(1, std::memory_order_relaxed);
            starving_ = true;
        }
    } else {
        starving_ = false;
    }
    hr = render_->ReleaseBuffer(frames, 0);
    feed_->handed(SUCCEEDED(hr));
    if (FAILED(hr)) {
        fail(hr);
        return false;
    }
    if (content) SetEvent(spaceEvent_);
    return true;
}

// the sound that is cut off ends in a short fall; the content behind it stays for a resume
void Stream::fadeOut() {
    if (!playing_ || invalidated_) return;
    feed_->ramp().fall();
    const ULONGLONG deadline = GetTickCount64() + kFadeTimeout;
    for (int periods = 0; !invalidated_ && GetTickCount64() < deadline;) {
        const bool fallen = feed_->fallen();
        if (fallen && !config_.exclusive) {
            UINT32 padding = 0;
            if (FAILED(client_->GetCurrentPadding(&padding)) || !padding) return;
        }
        const bool ready = WaitForSingleObject(audioEvent_, 20) == WAIT_OBJECT_0;
        if (config_.exclusive) {
            // the buffer with the end of the fall plays from the next event on, and is over at the one after it
            if (!ready) continue;
            if (fallen && ++periods == 2) return;
            fill(false);
        } else if (!fallen) {
            fill(false);
        }
    }
}

// a dac that loses the markers would play the bits as noise, so it keeps getting frames of silence, and the bits it has play out
void Stream::idleOut() {
    if (!playing_ || invalidated_) return;
    feed_->hold(true);
    const ULONGLONG deadline = GetTickCount64() + kFadeTimeout;
    for (int periods = 0; periods < 3 && !invalidated_ && GetTickCount64() < deadline;) {
        if (WaitForSingleObject(audioEvent_, 20) != WAIT_OBJECT_0) continue;
        fill(false);
        ++periods;
    }
}

void Stream::probe() {
    UINT32 padding = 0;
    const HRESULT hr = client_->GetCurrentPadding(&padding);
    if (FAILED(hr)) fail(hr);
}

void Stream::fail(HRESULT hr) {
    lastError_.store(hr);
    if (!isInvalidation(hr) || invalidated_.exchange(true)) return;
    playing_ = false;
    flags_.fetch_or(Invalidated);
    flags_.fetch_and(~Playing);
    SetEvent(spaceEvent_);
    if (onInvalidated_) onInvalidated_(deviceId_);
}

void Stream::publish() {
    UINT64 position = 0, qpc = 0;
    if (clockFrequency_ && SUCCEEDED(clock_->GetPosition(&position, &qpc))) {
        feed_->timeline().moveTo(stream::clockFrames(position, clockFrequency_, format_.Format.nSamplesPerSec));
        positionQpc_ = qpc * 100;
    }
    const uint32_t seq = sequence_.load(std::memory_order_relaxed);
    sequence_.store(seq + 1, std::memory_order_relaxed);
    std::atomic_thread_fence(std::memory_order_release);
    played_.store(feed_->timeline().played(), std::memory_order_relaxed);
    queued_.store(feed_->timeline().queued(), std::memory_order_relaxed);
    qpc_.store(positionQpc_, std::memory_order_relaxed);
    sequence_.store(seq + 2, std::memory_order_release);
    int flags = config_.exclusive ? Exclusive : 0;
    if (playing_ && !feed_->held()) flags |= Playing;
    if (invalidated_) flags |= Invalidated;
    flags_.store(flags);
}

int Stream::write(size_t size, int timeoutMs, const Copy& copy) {
    const ULONGLONG deadline = timeoutMs < 0 ? 0 : GetTickCount64() + static_cast<ULONGLONG>(timeoutMs);
    size_t done = 0;
    while (done < size) {
        if (invalidated_) return done ? static_cast<int>(done) : AUDCLNT_E_DEVICE_INVALIDATED;
        if (closing_) return done ? static_cast<int>(done) : E_ABORT;
        const size_t base = done;
        done += feed_->ring().write(size - done, [&](uint8_t* target, size_t offset, size_t count) { copy(target, base + offset, count); });
        if (done == size) break;
        if (done != base) continue;
        DWORD wait = INFINITE;
        if (timeoutMs >= 0) {
            const ULONGLONG now = GetTickCount64();
            if (now >= deadline) break;
            wait = static_cast<DWORD>(deadline - now);
        }
        WaitForSingleObject(spaceEvent_, wait);
    }
    return static_cast<int>(done);
}

HRESULT Stream::command(Command command) {
    std::lock_guard lock(commandMutex_);
    if (finished_) return E_HANDLE;
    pending_.store(static_cast<int>(command), std::memory_order_release);
    const uint32_t seq = commandSeq_.fetch_add(1, std::memory_order_acq_rel) + 1;
    SetEvent(commandEvent_);
    const ULONGLONG deadline = GetTickCount64() + kCommandTimeout;
    while (ackSeq_.load(std::memory_order_acquire) != seq) {
        const ULONGLONG now = GetTickCount64();
        if (now >= deadline || WaitForSingleObject(ackEvent_, static_cast<DWORD>(deadline - now)) == WAIT_TIMEOUT) {
            if (ackSeq_.load(std::memory_order_acquire) == seq) break;
            return HRESULT_FROM_WIN32(ERROR_TIMEOUT);
        }
    }
    if (command == Command::Close) finished_ = true;
    return commandResult_.load();
}

void Stream::close() {
    closing_ = true;
    SetEvent(spaceEvent_);
    const HRESULT hr = command(Command::Close);
    if (!thread_.joinable()) return;
    if (hr != HRESULT_FROM_WIN32(ERROR_TIMEOUT)) {
        thread_.join();
        return;
    }
    // a hung driver keeps the render thread alive, so the stream must outlive it
    new std::shared_ptr<Stream>(shared_from_this());
    thread_.detach();
}

std::shared_ptr<proof::Tap> Stream::watch(size_t bytes) {
    if (!config_.exclusive) return nullptr;
    std::lock_guard lock(watchMutex_);
    try {
        return feed_->watch(bytes);
    } catch (const std::bad_alloc&) {
        return nullptr;
    }
}

StreamStatus Stream::status() const {
    uint64_t played = 0, queued = 0, qpc = 0;
    for (;;) {
        const uint32_t before = sequence_.load(std::memory_order_acquire);
        played = played_.load(std::memory_order_relaxed);
        queued = queued_.load(std::memory_order_relaxed);
        qpc = qpc_.load(std::memory_order_relaxed);
        std::atomic_thread_fence(std::memory_order_acquire);
        if (!(before & 1) && before == sequence_.load(std::memory_order_relaxed)) break;
        YieldProcessor();
    }
    StreamStatus status;
    status.played = static_cast<int64_t>(played);
    status.buffered = static_cast<int64_t>(feed_->ring().readable() / frameBytes_ + queued);
    status.underruns = underruns_.load(std::memory_order_relaxed);
    status.flags = flags_.load();
    status.lastError = lastError_.load();
    status.latencyUs = latency_.load();
    status.positionNanos = static_cast<int64_t>(qpc);
    status.bufferFrames = bufferFrames_;
    status.ringFrames = static_cast<int64_t>(feed_->ring().capacity() / frameBytes_);
    return status;
}

}

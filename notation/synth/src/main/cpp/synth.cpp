// Stave's note player: a SoundFont synth (TinySoundFont, SF3 samples decoded by stb_vorbis)
// played through Oboe. Kotlin sends commands through two lock-free queues: timed ones (with a
// frame to play at, in increasing order) and immediate ones (note preview, stop, mixer moves).
// The audio callback applies each command at its exact frame and renders between them.

#include <jni.h>
#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <android/log.h>
#include <oboe/Oboe.h>

#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <ctime>
#include <memory>
#include <mutex>
#include <thread>
#include <vector>

#include "third_party/stb_vorbis.c"
#define TSF_IMPLEMENTATION
#include "third_party/tsf.h"

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "StaveSynth", __VA_ARGS__)

namespace {

// Command kinds; must match NativeSynth.kt.
enum Kind : uint32_t {
    NOTE_ON = 1, NOTE_OFF = 2, PROGRAM = 3, VOLUME = 4, PAN = 5, CLICK = 6, ALL_OFF = 7, FLUSH = 8,
};

struct Command {
    int64_t frame;   // when (timed queue); ignored for immediate commands
    uint32_t kind;
    int32_t a;       // channel
    int32_t b;       // key / program
    float c;         // velocity 0..1, volume 0..1, pan 0..1, drums flag, accent
};

// Single producer (one Kotlin thread at a time, guarded by a mutex) and single consumer (audio).
class Queue {
public:
    explicit Queue(size_t capacity) : items_(capacity) {}
    bool push(const Command& c) {
        auto tail = tail_.load(std::memory_order_relaxed);
        auto next = (tail + 1) % items_.size();
        if (next == head_.load(std::memory_order_acquire)) return false;  // full
        items_[tail] = c;
        tail_.store(next, std::memory_order_release);
        return true;
    }
    const Command* peek() const {
        auto head = head_.load(std::memory_order_relaxed);
        if (head == tail_.load(std::memory_order_acquire)) return nullptr;
        return &items_[head];
    }
    void pop() { head_.store((head_.load(std::memory_order_relaxed) + 1) % items_.size(), std::memory_order_release); }
    void clear() { while (peek()) pop(); }
private:
    std::vector<Command> items_;
    std::atomic<size_t> head_{0}, tail_{0};
};

// A short tick for the metronome: a decaying sine, higher on the first beat.
struct Click {
    float phase = 0, step = 0, gain = 0, decay = 0;
    int remaining = 0;
    void start(bool accent, int rate) {
        step = 2.0f * float(M_PI) * (accent ? 1760.0f : 1320.0f) / float(rate);
        phase = 0;
        gain = accent ? 0.55f : 0.4f;
        remaining = rate / 30;
        decay = std::pow(0.001f, 1.0f / float(remaining));
    }
    void mix(float* out, int frames) {
        for (int i = 0; i < frames && remaining > 0; i++, remaining--) {
            float s = std::sin(phase) * gain;
            out[2 * i] += s;
            out[2 * i + 1] += s;
            phase += step;
            gain *= decay;
        }
    }
};

/** One instrument's decoded sounds: a General MIDI program, or the drum kit. */
struct Sound {
    int program = 0;
    bool drums = false;
    tsf* f = nullptr;
};

constexpr int MAX_SOUNDS = 32;

class Engine : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    /** [data] is the SoundFont, mapped from the APK; it must outlive the engine ([asset] owns it). */
    Engine(AAsset* asset, const void* data, int size) : asset_(asset), data_(data), size_(size) {
        for (int ch = 0; ch < 16; ch++) { preset_[ch] = 0; drums_[ch] = ch == 9; volume_[ch] = 1.0f; pan_[ch] = 0.5f; }
    }

    ~Engine() {
        close();
        for (int i = 0; i < count_; i++) tsf_close(sounds_[i].f);
        if (asset_) AAsset_close(asset_);
    }

    /**
     * Makes exactly these General MIDI [programs] (and the drum kit) ready to sound. Each
     * instrument is decoded on its own, so adding one leaves the others playing and only decodes
     * the new one; the audio thread picks up the new set between two buffers and never waits.
     */
    bool load(const std::vector<int>& programs, bool drums) {
        std::lock_guard<std::mutex> loading(loadLock_);
        Sound next[MAX_SOUNDS];
        int n = 0;
        bool ok = true;
        auto keep = [&](int program, bool isDrums) {
            if (n >= MAX_SOUNDS) return;
            for (int i = 0; i < count_; i++) {
                if (sounds_[i].drums == isDrums && (isDrums || sounds_[i].program == program)) { next[n++] = sounds_[i]; return; }
            }
            tsf* f = decode(program, isDrums);
            if (f) next[n++] = Sound{program, isDrums, f}; else ok = false;
        };
        for (int p : programs) keep(p, false);
        if (drums) keep(0, true);

        // Swap: the audio thread holds busy_ while it renders, so wait for a gap.
        Sound old[MAX_SOUNDS];
        int oldCount;
        while (busy_.test_and_set(std::memory_order_acquire)) std::this_thread::yield();
        oldCount = count_;
        for (int i = 0; i < count_; i++) old[i] = sounds_[i];
        for (int i = 0; i < n; i++) sounds_[i] = next[i];
        count_ = n;
        busy_.clear(std::memory_order_release);
        // Free the instruments no longer wanted.
        for (int i = 0; i < oldCount; i++) {
            bool kept = false;
            for (int j = 0; j < n; j++) if (next[j].f == old[i].f) kept = true;
            if (!kept) tsf_close(old[i].f);
        }
        return ok;
    }

    bool open() {
        std::lock_guard<std::mutex> lock(streamLock_);
        if (stream_) return true;
        oboe::AudioStreamBuilder b;
        b.setDirection(oboe::Direction::Output)
            ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
            ->setSharingMode(oboe::SharingMode::Exclusive)
            ->setFormat(oboe::AudioFormat::Float)
            ->setChannelCount(oboe::ChannelCount::Stereo)
            ->setUsage(oboe::Usage::Media)
            ->setContentType(oboe::ContentType::Music)
            ->setDataCallback(this)
            ->setErrorCallback(this);
        if (b.openStream(stream_) != oboe::Result::OK) { stream_.reset(); return false; }
        if (stream_->getSampleRate() != rate_) {
            // A device at another rate: the decoded sounds must render at it. Rarely happens.
            while (busy_.test_and_set(std::memory_order_acquire)) std::this_thread::yield();
            rate_ = stream_->getSampleRate();
            for (int i = 0; i < count_; i++) tsf_set_output(sounds_[i].f, TSF_STEREO_INTERLEAVED, rate_, -6.0f);
            busy_.clear(std::memory_order_release);
        }
        stream_->setBufferSizeInFrames(stream_->getFramesPerBurst() * 2);
        return stream_->requestStart() == oboe::Result::OK;
    }

    void close() {
        std::lock_guard<std::mutex> lock(streamLock_);
        if (stream_) { stream_->stop(); stream_->close(); stream_.reset(); }
    }

    /** Offline rendering (no audio stream): the sample rate to render at. */
    void setRate(int rate) {
        while (busy_.test_and_set(std::memory_order_acquire)) std::this_thread::yield();
        rate_ = rate;
        for (int i = 0; i < count_; i++) tsf_set_output(sounds_[i].f, TSF_STEREO_INTERLEAVED, rate_, -6.0f);
        busy_.clear(std::memory_order_release);
    }

    int rate() const { return rate_; }
    int64_t frames() const { return rendered_.load(std::memory_order_acquire); }

    /**
     * Frames between rendering a sample and the listener hearing it. Measured from the device's
     * own timestamps where it can, which include Bluetooth headphones' long delay; otherwise
     * Oboe's estimate.
     */
    int64_t latency() {
        std::lock_guard<std::mutex> lock(streamLock_);
        if (!stream_) return 0;
        auto ts = stream_->getTimestamp(CLOCK_MONOTONIC);
        if (ts) {
            timespec now{};
            clock_gettime(CLOCK_MONOTONIC, &now);
            int64_t nowNs = int64_t(now.tv_sec) * 1000000000LL + now.tv_nsec;
            int64_t presented = ts.value().position + (nowNs - ts.value().timestamp) * rate_ / 1000000000LL;
            int64_t written = stream_->getFramesWritten();
            if (written > 0 && presented > 0 && written >= presented) return written - presented;
        }
        auto ms = stream_->calculateLatencyMillis();
        if (ms) return int64_t(ms.value() * rate_ / 1000.0);
        return stream_->getBufferSizeInFrames();
    }

    bool timed(const Command& c) { std::lock_guard<std::mutex> l(producer_); return timed_.push(c); }
    bool now(const Command& c) { std::lock_guard<std::mutex> l(producer_); return immediate_.push(c); }

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream*, void* audio, int32_t frames) override {
        auto* out = static_cast<float*>(audio);
        std::memset(out, 0, sizeof(float) * 2 * frames);
        int64_t base = rendered_.load(std::memory_order_relaxed);
        // Sounds being swapped: a moment of silence, never a wait. Time still moves on.
        if (busy_.test_and_set(std::memory_order_acquire)) { rendered_.store(base + frames, std::memory_order_release); return oboe::DataCallbackResult::Continue; }
        struct Release { std::atomic_flag& f; ~Release() { f.clear(std::memory_order_release); } } release{busy_};

        while (auto* c = immediate_.peek()) { apply(*c); immediate_.pop(); }

        int done = 0;
        while (done < frames) {
            int until = frames;
            const Command* c = timed_.peek();
            if (c) {
                int64_t at = c->frame - base;
                if (at <= done) { apply(*c); timed_.pop(); continue; }
                if (at < frames) until = int(at);
            }
            render(out + 2 * done, until - done);
            done = until;
        }
        rendered_.store(base + frames, std::memory_order_release);
        return oboe::DataCallbackResult::Continue;
    }

    void onErrorAfterClose(oboe::AudioStream*, oboe::Result error) override {
        // Headphones unplugged or the device changed: open a new stream on the new device.
        LOG("stream closed (%s), reopening", oboe::convertToText(error));
        { std::lock_guard<std::mutex> lock(streamLock_); stream_.reset(); }
        std::thread([this] { open(); }).detach();
    }

private:
    /** Decodes one instrument's sounds, with all sixteen channels made (so the audio thread never allocates). */
    tsf* decode(int program, bool drums) {
        struct Want { int program; bool drums; } want{program, drums};
        tsf_want_user = &want;
        tsf_want_preset = [](int bank, int preset, void* user) -> int {
            auto* w = static_cast<Want*>(user);
            return w->drums ? (bank == 128 && preset == 0) : (bank == 0 && preset == w->program);
        };
        tsf* f = tsf_load_memory(data_, size_);
        tsf_want_preset = nullptr;
        tsf_want_user = nullptr;
        if (!f) return nullptr;
        tsf_set_max_voices(f, 128);
        tsf_set_output(f, TSF_STEREO_INTERLEAVED, rate_, -6.0f);
        for (int ch = 0; ch < 16; ch++) {
            tsf_channel_set_presetnumber(f, ch, program, drums);
            tsf_channel_set_volume(f, ch, volume_[ch]);
            tsf_channel_set_pan(f, ch, pan_[ch]);
        }
        return f;
    }

    /** The instrument channel [ch] plays now, or null if its sounds aren't loaded. */
    tsf* route(int ch) {
        if (ch < 0 || ch >= 16) return nullptr;
        for (int i = 0; i < count_; i++) {
            const Sound& s = sounds_[i];
            if (s.drums == drums_[ch] && (s.drums || s.program == preset_[ch])) return s.f;
        }
        return nullptr;
    }

    void render(float* out, int frames) {
        if (frames <= 0) return;
        for (int i = 0; i < count_; i++) tsf_render_float(sounds_[i].f, out, frames, 1);
        click_.mix(out, frames);
    }

    void apply(const Command& c) {
        switch (c.kind) {
            case NOTE_ON: if (tsf* f = route(c.a)) tsf_channel_note_on(f, c.a, c.b, c.c); break;
            case NOTE_OFF: if (tsf* f = route(c.a)) tsf_channel_note_off(f, c.a, c.b); break;
            case PROGRAM: {
                if (c.a < 0 || c.a >= 16) break;
                bool drums = c.c > 0.5f;
                if (preset_[c.a] == c.b && drums_[c.a] == drums) break;
                if (tsf* old = route(c.a)) tsf_channel_note_off_all(old, c.a);
                preset_[c.a] = c.b;
                drums_[c.a] = drums;
                if (tsf* f = route(c.a)) {
                    tsf_channel_set_volume(f, c.a, volume_[c.a]);
                    tsf_channel_set_pan(f, c.a, pan_[c.a]);
                }
                break;
            }
            case VOLUME:
                if (c.a < 0 || c.a >= 16) break;
                volume_[c.a] = c.c;
                for (int i = 0; i < count_; i++) tsf_channel_set_volume(sounds_[i].f, c.a, c.c);
                break;
            case PAN:
                if (c.a < 0 || c.a >= 16) break;
                pan_[c.a] = c.c;
                for (int i = 0; i < count_; i++) tsf_channel_set_pan(sounds_[i].f, c.a, c.c);
                break;
            case CLICK: click_.start(c.c > 0.5f, rate_); break;
            case ALL_OFF: for (int i = 0; i < count_; i++) tsf_note_off_all(sounds_[i].f); break;
            case FLUSH:
                timed_.clear();
                for (int i = 0; i < count_; i++) for (int ch = 0; ch < 16; ch++) tsf_channel_sounds_off_all(sounds_[i].f, ch);
                click_.remaining = 0;
                break;
            default: break;
        }
    }

    AAsset* asset_;
    const void* data_;
    int size_;
    Sound sounds_[MAX_SOUNDS];
    int count_ = 0;
    std::atomic_flag busy_ = ATOMIC_FLAG_INIT;
    std::mutex loadLock_;
    // Each channel's instrument and mix; the instrument decides which sounds it plays.
    int preset_[16];
    bool drums_[16];
    float volume_[16], pan_[16];
    std::shared_ptr<oboe::AudioStream> stream_;
    std::mutex streamLock_, producer_;
    Queue timed_{1 << 15}, immediate_{1 << 10};
    Click click_;
    std::atomic<int64_t> rendered_{0};
    int rate_ = 48000;
};

Engine* engine(jlong handle) { return reinterpret_cast<Engine*>(handle); }

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_stave_notation_synth_NativeSynth_nativeCreate(JNIEnv* env, jclass, jobject assets, jstring path) {
    AAssetManager* manager = AAssetManager_fromJava(env, assets);
    const char* name = env->GetStringUTFChars(path, nullptr);
    AAsset* asset = AAssetManager_open(manager, name, AASSET_MODE_BUFFER);
    env->ReleaseStringUTFChars(path, name);
    if (!asset) return 0;
    const void* data = AAsset_getBuffer(asset);
    if (!data) { AAsset_close(asset); return 0; }
    // The file stays mapped (it is stored uncompressed in the APK); sounds are decoded on demand.
    return reinterpret_cast<jlong>(new Engine(asset, data, int(AAsset_getLength(asset))));
}

JNIEXPORT jboolean JNICALL
Java_com_stave_notation_synth_NativeSynth_nativeLoad(JNIEnv* env, jclass, jlong h, jintArray programs, jboolean drums) {
    jsize n = env->GetArrayLength(programs);
    std::vector<int> list(n);
    if (n > 0) env->GetIntArrayRegion(programs, 0, n, list.data());
    auto t0 = std::chrono::steady_clock::now();
    bool ok = engine(h)->load(list, drums);
    auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - t0).count();
    LOG("loaded %d instruments%s in %lld ms", int(n), drums ? " and drums" : "", (long long) ms);
    return ok;
}

JNIEXPORT jboolean JNICALL
Java_com_stave_notation_synth_NativeSynth_nativeOpen(JNIEnv*, jclass, jlong h) { return engine(h)->open(); }

JNIEXPORT void JNICALL
Java_com_stave_notation_synth_NativeSynth_nativeClose(JNIEnv*, jclass, jlong h) { engine(h)->close(); }

JNIEXPORT void JNICALL
Java_com_stave_notation_synth_NativeSynth_nativeDestroy(JNIEnv*, jclass, jlong h) { delete engine(h); }

JNIEXPORT jint JNICALL
Java_com_stave_notation_synth_NativeSynth_nativeRate(JNIEnv*, jclass, jlong h) { return engine(h)->rate(); }

JNIEXPORT jlong JNICALL
Java_com_stave_notation_synth_NativeSynth_nativeFrames(JNIEnv*, jclass, jlong h) { return engine(h)->frames(); }

JNIEXPORT void JNICALL
Java_com_stave_notation_synth_NativeSynth_nativeSetRate(JNIEnv*, jclass, jlong h, jint rate) { engine(h)->setRate(rate); }

// Offline: renders [frames] stereo frames into [out] (interleaved), applying queued commands on the way.
JNIEXPORT void JNICALL
Java_com_stave_notation_synth_NativeSynth_nativeRender(JNIEnv* env, jclass, jlong h, jfloatArray out, jint frames) {
    jfloat* buf = env->GetFloatArrayElements(out, nullptr);
    engine(h)->onAudioReady(nullptr, buf, frames);
    env->ReleaseFloatArrayElements(out, buf, 0);
}

JNIEXPORT jlong JNICALL
Java_com_stave_notation_synth_NativeSynth_nativeLatency(JNIEnv*, jclass, jlong h) { return engine(h)->latency(); }

// Commands come in parallel arrays: frames (−1 = now), kinds, a, b, c. Returns how many were queued.
JNIEXPORT jint JNICALL
Java_com_stave_notation_synth_NativeSynth_nativeSend(JNIEnv* env, jclass, jlong h, jlongArray frames, jintArray kinds,
                                                       jintArray as, jintArray bs, jfloatArray cs) {
    jsize n = env->GetArrayLength(kinds);
    jlong* f = env->GetLongArrayElements(frames, nullptr);
    jint* k = env->GetIntArrayElements(kinds, nullptr);
    jint* a = env->GetIntArrayElements(as, nullptr);
    jint* b = env->GetIntArrayElements(bs, nullptr);
    jfloat* c = env->GetFloatArrayElements(cs, nullptr);
    int sent = 0;
    for (jsize i = 0; i < n; i++) {
        Command cmd{f[i], uint32_t(k[i]), a[i], b[i], c[i]};
        if (!(f[i] < 0 ? engine(h)->now(cmd) : engine(h)->timed(cmd))) break;
        sent++;
    }
    env->ReleaseLongArrayElements(frames, f, JNI_ABORT);
    env->ReleaseIntArrayElements(kinds, k, JNI_ABORT);
    env->ReleaseIntArrayElements(as, a, JNI_ABORT);
    env->ReleaseIntArrayElements(bs, b, JNI_ABORT);
    env->ReleaseFloatArrayElements(cs, c, JNI_ABORT);
    return sent;
}

}  // extern "C"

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
#include <cmath>
#include <cstdint>
#include <cstring>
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

class Engine : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    ~Engine() { close(); if (tsf_) tsf_close(tsf_); }

    bool load(const void* data, int size) {
        tsf* f = tsf_load_memory(data, size);
        if (!f) return false;
        tsf_set_max_voices(f, 256);
        // Make all sixteen channels now, so the audio thread never allocates.
        for (int ch = 0; ch < 16; ch++) tsf_channel_set_presetnumber(f, ch, 0, ch == 9);
        tsf_ = f;
        return true;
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
        rate_ = stream_->getSampleRate();
        if (tsf_) tsf_set_output(tsf_, TSF_STEREO_INTERLEAVED, rate_, -6.0f);
        stream_->setBufferSizeInFrames(stream_->getFramesPerBurst() * 2);
        return stream_->requestStart() == oboe::Result::OK;
    }

    void close() {
        std::lock_guard<std::mutex> lock(streamLock_);
        if (stream_) { stream_->stop(); stream_->close(); stream_.reset(); }
    }

    int rate() const { return rate_; }
    int64_t frames() const { return rendered_.load(std::memory_order_acquire); }

    /** Frames between rendering a sample and hearing it, as well as Oboe can tell. */
    int64_t latency() {
        std::lock_guard<std::mutex> lock(streamLock_);
        if (!stream_) return 0;
        auto ms = stream_->calculateLatencyMillis();
        if (ms) return int64_t(ms.value() * rate_ / 1000.0);
        return stream_->getBufferSizeInFrames();
    }

    bool timed(const Command& c) { std::lock_guard<std::mutex> l(producer_); return timed_.push(c); }
    bool now(const Command& c) { std::lock_guard<std::mutex> l(producer_); return immediate_.push(c); }

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream*, void* audio, int32_t frames) override {
        auto* out = static_cast<float*>(audio);
        std::memset(out, 0, sizeof(float) * 2 * frames);
        if (!tsf_) { rendered_ += frames; return oboe::DataCallbackResult::Continue; }

        while (auto* c = immediate_.peek()) { apply(*c); immediate_.pop(); }

        int64_t base = rendered_.load(std::memory_order_relaxed);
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
    void render(float* out, int frames) {
        if (frames <= 0) return;
        tsf_render_float(tsf_, out, frames, 1);
        click_.mix(out, frames);
    }

    void apply(const Command& c) {
        switch (c.kind) {
            case NOTE_ON: tsf_channel_note_on(tsf_, c.a, c.b, c.c); break;
            case NOTE_OFF: tsf_channel_note_off(tsf_, c.a, c.b); break;
            case PROGRAM: tsf_channel_set_presetnumber(tsf_, c.a, c.b, c.c > 0.5f); break;
            case VOLUME: tsf_channel_set_volume(tsf_, c.a, c.c); break;
            case PAN: tsf_channel_set_pan(tsf_, c.a, c.c); break;
            case CLICK: click_.start(c.c > 0.5f, rate_); break;
            case ALL_OFF: tsf_note_off_all(tsf_); break;
            case FLUSH:
                timed_.clear();
                for (int ch = 0; ch < 16; ch++) tsf_channel_sounds_off_all(tsf_, ch);
                click_.remaining = 0;
                break;
            default: break;
        }
    }

    tsf* tsf_ = nullptr;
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
    auto* e = new Engine();
    bool ok = e->load(AAsset_getBuffer(asset), int(AAsset_getLength(asset)));
    AAsset_close(asset);
    if (!ok) { delete e; return 0; }
    return reinterpret_cast<jlong>(e);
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

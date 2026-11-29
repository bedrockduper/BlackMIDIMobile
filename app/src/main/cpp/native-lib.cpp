#include <jni.h>
#include <oboe/Oboe.h>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>

namespace {

constexpr int kMaxVoices = 256;
constexpr float kTwoPi = 6.28318530718f;

struct Voice {
    std::atomic<bool> active{false};
    int channel = 0;
    int pitch = 60;
    float phase = 0.0f;
    float phaseInc = 0.0f;
    float amplitude = 0.0f;
    float env = 0.0f;
    bool releasing = false;
    uint64_t age = 0;
};

class BlackMidiSynth : public oboe::AudioStreamDataCallback {
public:
    bool start() {
        oboe::AudioStreamBuilder builder;
        builder.setDirection(oboe::Direction::Output)
               ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
               ->setSharingMode(oboe::SharingMode::Shared)
               ->setFormat(oboe::AudioFormat::Float)
               ->setChannelCount(oboe::ChannelCount::Mono)
               ->setDataCallback(this);

        oboe::Result result = builder.openStream(mStream);
        if (result != oboe::Result::OK || !mStream) {
            return false;
        }
        mSampleRate = static_cast<float>(mStream->getSampleRate());
        return mStream->requestStart() == oboe::Result::OK;
    }

    void noteOn(int channel, int pitch, int velocity) {
        if (pitch < 0 || pitch > 127 || velocity <= 0) return;
        float freq = 440.0f * std::pow(2.0f, (pitch - 69) / 12.0f);
        float inc = (freq * kTwoPi) / mSampleRate;
        float amp = (static_cast<float>(velocity) / 127.0f) * 0.14f;
        uint64_t now = ++mClock;

        // Find a free voice, or steal the oldest voice (essential for Black MIDI)
        int targetIdx = 0;
        uint64_t oldestAge = UINT64_MAX;
        for (int i = 0; i < kMaxVoices; ++i) {
            if (!mVoices[i].active.load(std::memory_order_acquire)) {
                targetIdx = i;
                break;
            }
            if (mVoices[i].age < oldestAge) {
                oldestAge = mVoices[i].age;
                targetIdx = i;
            }
        }

        Voice& v = mVoices[targetIdx];
        v.active.store(false, std::memory_order_release);
        v.channel = channel;
        v.pitch = pitch;
        v.phase = 0.0f;
        v.phaseInc = inc;
        v.amplitude = amp;
        v.env = 0.02f;
        v.releasing = false;
        v.age = now;
        v.active.store(true, std::memory_order_release);
    }

    void noteOff(int channel, int pitch) {
        for (int i = 0; i < kMaxVoices; ++i) {
            Voice& v = mVoices[i];
            if (v.active.load(std::memory_order_acquire) &&
                v.channel == channel && v.pitch == pitch && !v.releasing) {
                v.releasing = true;
                break;
            }
        }
    }

    void panicAllNotesOff() {
        for (int i = 0; i < kMaxVoices; ++i) {
            mVoices[i].active.store(false, std::memory_order_release);
        }
    }

    oboe::DataCallbackResult onAudioReady(
            oboe::AudioStream* /*stream*/,
            void* audioData,
            int32_t numFrames) override {

        auto* out = static_cast<float*>(audioData);
        for (int32_t f = 0; f < numFrames; ++f) {
            out[f] = 0.0f;
        }

        for (int i = 0; i < kMaxVoices; ++i) {
            Voice& v = mVoices[i];
            if (!v.active.load(std::memory_order_acquire)) continue;

            float phase = v.phase;
            float inc = v.phaseInc;
            float amp = v.amplitude;
            float env = v.env;
            bool rel = v.releasing;

            for (int32_t f = 0; f < numFrames; ++f) {
                if (rel) {
                    env *= 0.9965f; // Fast clean release
                    if (env < 0.001f) {
                        v.active.store(false, std::memory_order_release);
                        break;
                    }
                } else if (env < 1.0f) {
                    env = std::min(1.0f, env + 0.015f); // Anti-click attack
                }

                // Bright piano-like tone: fundamental + subtle 2nd harmonic
                float sample = (std::sin(phase) + 0.25f * std::sin(phase * 2.0f)) * amp * env;
                out[f] += sample;

                phase += inc;
                if (phase >= kTwoPi) phase -= kTwoPi;
            }

            v.phase = phase;
            v.env = env;
        }

        // Soft-clip master output so 256 simultaneous Black MIDI notes never clip harshly
        for (int32_t f = 0; f < numFrames; ++f) {
            out[f] = std::tanh(out[f]);
        }

        return oboe::DataCallbackResult::Continue;
    }

private:
    std::shared_ptr<oboe::AudioStream> mStream;
    std::array<Voice, kMaxVoices> mVoices;
    float mSampleRate = 48000.0f;
    std::atomic<uint64_t> mClock{0};
};

BlackMidiSynth gSynth;

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_bedrock_blackmidi_MainActivity_initAudioEngine(JNIEnv* /*env*/, jobject /*thiz*/) {
    return gSynth.start() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_bedrock_blackmidi_MainActivity_nativeNoteOn(JNIEnv* /*env*/, jobject /*thiz*/, jint channel, jint pitch, jint velocity) {
    gSynth.noteOn(channel, pitch, velocity);
}

JNIEXPORT void JNICALL
Java_com_bedrock_blackmidi_MainActivity_nativeNoteOff(JNIEnv* /*env*/, jobject /*thiz*/, jint channel, jint pitch) {
    gSynth.noteOff(channel, pitch);
}

JNIEXPORT void JNICALL
Java_com_bedrock_blackmidi_MainActivity_nativeAllNotesOff(JNIEnv* /*env*/, jobject /*thiz*/) {
    gSynth.panicAllNotesOff();
}

}

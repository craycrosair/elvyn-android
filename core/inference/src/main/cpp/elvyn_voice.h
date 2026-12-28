#pragma once

#include <atomic>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

// Speaks with Supertonic 3, a small model that turns letters straight into sound, so nothing has to spell out how a
// word is pronounced. It runs on the maths of the chat engine and needs no library of its own (ADR-050).
// Free of JNI and Android calls: tested on the host in core/inference/src/test/cpp. Not thread-safe, except stop().
namespace elvyn {

class VoiceModel {
public:
    VoiceModel();
    ~VoiceModel();
    VoiceModel(const VoiceModel &) = delete;
    VoiceModel &operator=(const VoiceModel &) = delete;

    // Reads a "supertonic-tts" GGUF file. The large tables are kept in eight bits, which halves the memory.
    bool load(const std::string &path, int32_t threads);

    int32_t sample_rate() const;

    struct How {
        std::string voice = "F1";
        std::string language = "en"; // one of the 31 that the model knows, or "na" for any
        float speed = 1.0f;
        int32_t steps = 8;           // more steps sound better and take longer
    };

    // The sound of a text of one or two sentences, one float for each sample, or nothing after stop() or when it
    // cannot be read. The text must be decomposed already (NFKD, see NaturalText.kt).
    std::vector<float> say(const std::string &text, const How &how);

    // Ends a running say() soon, from any thread. The next say() starts afresh after resume().
    void stop() { stopped_.store(true, std::memory_order_relaxed); }
    void resume() { stopped_.store(false, std::memory_order_relaxed); }

private:
    struct Parts;
    std::unique_ptr<Parts> parts_;
    std::atomic<bool> stopped_{false};
};

} // namespace elvyn

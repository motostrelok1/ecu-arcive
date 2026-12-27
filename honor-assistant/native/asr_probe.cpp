#include "giga_edge/lib/runtime/runtime.h"
#include "giga_edge/lib/audio/audio.h"
#include "giga_edge/nodes/registration.h"
#include <any>
#include <chrono>
#include <iostream>
#include <stdexcept>
#include <string>
#include <utility>

using namespace giga_edge;
using namespace std::chrono;

int main(int argc, char** argv) {
    if (argc != 3) {
        std::cerr << "Usage: asr_probe MODEL_DIR AUDIO.wav\n";
        return 1;
    }
    try {
        EnsureNodesRegistered();
        auto audio = LoadWav(argv[2]);
        if (audio.empty()) throw std::runtime_error("Empty audio");
        std::cout << "Audio: " << audio.size() / 16000.0 << " sec\n";
        std::cout << "Loading GigaAM..." << std::endl;
        auto start = steady_clock::now();
        Runtime runtime(argv[1], "config_probe.yaml");
        auto loaded = steady_clock::now();
        runtime.SetInputs({"audio", "need_reset", "is_eou"});
        std::string result;
        runtime.Subscribe<std::string>({}, "text",
            [&](const std::string& text, const std::any&) {
                if (!text.empty()) result = text;
            });
        runtime.Push({}, "need_reset", true, {});
        runtime.Push({}, "is_eou", true, {});
        runtime.Push({}, "audio", std::move(audio), {});
        auto finished = steady_clock::now();
        std::cout << "LOAD_MS: " << duration_cast<milliseconds>(loaded-start).count()
                  << "\nASR_MS: " << duration_cast<milliseconds>(finished-loaded).count()
                  << "\nTEXT: " << result << std::endl;
        return result.empty() ? 2 : 0;
    } catch (const std::exception& e) {
        std::cerr << "ERROR: " << e.what() << "\n";
        return 1;
    }
}

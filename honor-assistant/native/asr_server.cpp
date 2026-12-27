#include "giga_edge/lib/runtime/runtime.h"
#include "giga_edge/lib/audio/audio.h"
#include "giga_edge/nodes/registration.h"
#include <algorithm>
#include <any>
#include <chrono>
#include <iostream>
#include <stdexcept>
#include <string>
#include <utility>

using namespace giga_edge;
using namespace std::chrono;

int main(int argc, char** argv) {
    if (argc != 2) {
        std::cerr << "Usage: asr_server MODEL_DIR\n";
        return 1;
    }
    try {
        EnsureNodesRegistered();
        auto start = steady_clock::now();
        Runtime runtime(argv[1], "config_probe.yaml");
        runtime.SetInputs({"audio", "need_reset", "is_eou"});
        std::string result;
        runtime.Subscribe<std::string>({}, "text",
            [&](const std::string& text, const std::any&) {
                if (!text.empty()) result = text;
            });
        std::cout << "READY_MS: " << duration_cast<milliseconds>(
            steady_clock::now() - start).count() << std::endl;
        std::string path;
        while (std::getline(std::cin, path)) {
            if (path == "QUIT") break;
            if (path.empty()) continue;
            auto audio = LoadWav(path);
            if (audio.empty()) {
                std::cout << "ERROR: Empty audio" << std::endl;
                continue;
            }
            runtime.Reset();
            result.clear();
            auto t = steady_clock::now();
            runtime.Push({}, "need_reset", true, {});
            runtime.Push({}, "is_eou", true, {});
            runtime.Push({}, "audio", std::move(audio), {});
            std::cout << "ASR_MS: " << duration_cast<milliseconds>(
                steady_clock::now() - t).count() << "\n";
            std::replace(result.begin(), result.end(), '\n', ' ');
            std::replace(result.begin(), result.end(), '\r', ' ');
            std::cout << "TEXT: " << result << std::endl;
        }
    } catch (const std::exception& e) {
        std::cerr << "ERROR: " << e.what() << std::endl;
        return 1;
    }
    return 0;
}

// The frontend settings match pymicro-features 2.0.2 (Apache-2.0).
#include "frontend_bridge.h"
#include <new>
#include "tensorflow/lite/experimental/microfrontend/lib/frontend.h"
#include "tensorflow/lite/experimental/microfrontend/lib/frontend_util.h"
extern "C" void* mww_create() {
    FrontendConfig cfg{};
    FrontendFillConfigWithDefaults(&cfg);
    cfg.window.size_ms=30; cfg.window.step_size_ms=10;
    cfg.filterbank.num_channels=40; cfg.filterbank.lower_band_limit=125.0f;
    cfg.filterbank.upper_band_limit=7500.0f;
    cfg.noise_reduction.smoothing_bits=10;
    cfg.noise_reduction.even_smoothing=0.025f;
    cfg.noise_reduction.odd_smoothing=0.06f;
    cfg.noise_reduction.min_signal_remaining=0.05f;
    cfg.pcan_gain_control.enable_pcan=1;
    cfg.pcan_gain_control.strength=0.95f;
    cfg.pcan_gain_control.offset=80.0f;
    cfg.pcan_gain_control.gain_bits=21;
    cfg.log_scale.enable_log=1; cfg.log_scale.scale_shift=6;
    auto* state = new(std::nothrow) FrontendState{};
    if (!state) return nullptr;
    if (!FrontendPopulateState(&cfg,state,16000)) {
        FrontendFreeStateContents(state); delete state; return nullptr;
    }
    return state;
}
extern "C" void mww_destroy(void* handle) {
    auto* state = static_cast<FrontendState*>(handle);
    if(state) { FrontendFreeStateContents(state); delete state; }
}
extern "C" int mww_process(void* handle,const int16_t* pcm,float* features) {
    if(!handle || !pcm || !features) return -1;
    size_t consumed=0;
    auto out=FrontendProcessSamples(static_cast<FrontendState*>(handle),pcm,160,&consumed);
    if(consumed!=160 || (out.size!=0 && out.size!=40)) return -1;
    for(size_t i=0;i<out.size;i++) features[i]=out.values[i]*0.0390625f;
    return static_cast<int>(out.size);
}

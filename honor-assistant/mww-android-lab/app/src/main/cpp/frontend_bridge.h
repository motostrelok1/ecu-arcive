#pragma once
#include <cstdint>
extern "C" {
void* mww_create();
void mww_destroy(void*);
int mww_process(void*, const int16_t*, float*);
}

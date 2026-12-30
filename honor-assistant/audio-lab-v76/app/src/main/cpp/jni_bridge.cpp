#include <jni.h>
#include "frontend_bridge.h"
extern "C" JNIEXPORT jlong JNICALL Java_com_honorassistant_audiolab_NativeFrontend_create(JNIEnv*,jclass) {
    return reinterpret_cast<jlong>(mww_create());
}
extern "C" JNIEXPORT void JNICALL Java_com_honorassistant_audiolab_NativeFrontend_destroy(JNIEnv*,jclass,jlong h) {
    mww_destroy(reinterpret_cast<void*>(h));
}
extern "C" JNIEXPORT jint JNICALL Java_com_honorassistant_audiolab_NativeFrontend_process(JNIEnv* env,jclass,jlong h,jshortArray in,jint offset,jfloatArray out) {
    if(!in || !out || offset<0 || env->GetArrayLength(in)-offset<160 || env->GetArrayLength(out)<40) return -1;
    jshort pcm[160]; float features[40];
    env->GetShortArrayRegion(in,offset,160,pcm);
    if(env->ExceptionCheck()) return -1;
    int n=mww_process(reinterpret_cast<void*>(h),pcm,features);
    if(n==40) env->SetFloatArrayRegion(out,0,40,features);
    return n;
}

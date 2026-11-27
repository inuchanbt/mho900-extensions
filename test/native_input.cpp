#include "../native/usb_pd_input.hpp"

// Test-only JNI caller. Real firmware supplies a scoped native channel buffer directly.
extern "C" JNIEXPORT void JNICALL Java_NativeInput_submit(
        JNIEnv* env, jclass, jobject capture, jint channel, jbyteArray source,
        jint bit_offset, jint samples, jlong first) {
    jsize size = env->GetArrayLength(source);
    jbyte* bytes = env->GetByteArrayElements(source, nullptr);
    if (!bytes) return;
    bool ok = mho984::submit_channel(env, capture, channel, reinterpret_cast<uint8_t*>(bytes),
                                     size, bit_offset, samples, first);
    env->ReleaseByteArrayElements(source, bytes, JNI_ABORT);
    if (!ok && !env->ExceptionCheck()) {
        jclass error = env->FindClass("java/lang/IllegalStateException");
        if (error) env->ThrowNew(error, "JNI direct buffer unavailable");
    }
}

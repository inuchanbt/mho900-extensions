#include "usb_pd_input.hpp"

namespace mho984 {

bool submit_channel(JNIEnv* env, jobject capture, jint digital_channel,
                    const uint8_t* bytes, jlong available_bytes, jint bit_offset,
                    jint sample_count, jlong first_sample) {
    if (env->ExceptionCheck() || env->PushLocalFrame(8) != JNI_OK) return false;
    const jlong required = sample_count > 0
            ? (static_cast<jlong>(sample_count) + bit_offset + 7) / 8 : 0;
    if (!capture || digital_channel < 0 || digital_channel > 15 ||
            bit_offset < 0 || bit_offset > 7 || sample_count < 0 || available_bytes < required ||
            (required && !bytes) || first_sample < 0 || first_sample > INT64_MAX - sample_count) {
        jclass error = env->FindClass("java/lang/IllegalArgumentException");
        if (error) env->ThrowNew(error, "invalid scope capture or channel buffer");
        env->PopLocalFrame(nullptr);
        return false;
    }

    // NewDirectByteBuffer requires an address even for an empty block.
    uint8_t empty = 0;
    void* ptr = required ? const_cast<uint8_t*>(bytes) : &empty;
    jobject buffer = env->NewDirectByteBuffer(ptr, required);
    jclass buffer_type = buffer ? env->GetObjectClass(buffer) : nullptr;
    jmethodID read_only = buffer_type ? env->GetMethodID(buffer_type, "asReadOnlyBuffer",
            "()Ljava/nio/ByteBuffer;") : nullptr;
    jobject view = read_only ? env->CallObjectMethod(buffer, read_only) : nullptr;
    jclass capture_type = view && !env->ExceptionCheck() ? env->GetObjectClass(capture) : nullptr;
    jmethodID accept = capture_type ? env->GetMethodID(capture_type, "acceptChannelBits",
            "(ILjava/nio/ByteBuffer;IIJ)V") : nullptr;
    if (accept) {
        env->CallVoidMethod(capture, accept, digital_channel, view, bit_offset, sample_count,
                            first_sample);
    }
    bool ok = accept && !env->ExceptionCheck();
    env->PopLocalFrame(nullptr);
    return ok;
}

} // namespace mho984

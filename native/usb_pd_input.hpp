#pragma once

#include <jni.h>
#include <stdint.h>

namespace mho984 {

// Call synchronously on the acquisition worker while it owns the valid channel buffer.
// The buffer begins at the byte containing first_sample; bit_offset counts from bit 7.
// On false, check for a pending Java exception before continuing the acquisition.
bool submit_channel(JNIEnv* env, jobject capture, jint digital_channel,
                    const uint8_t* bytes, jlong available_bytes, jint bit_offset,
                    jint sample_count, jlong first_sample);

} // namespace mho984

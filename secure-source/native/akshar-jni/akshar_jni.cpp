// Android JNI bridge for AksharSTT Lite v4 using Cactus Needle 3.
// The upstream C API is process-global and not thread-safe; serialize all calls.
#include <jni.h>
#include <mutex>
#include <string>
#include <vector>
#include "needle.h"

namespace {
std::mutex api_mutex;
std::vector<unsigned char> model_bytes;
constexpr int kMaxSamples = 16000 * 30;
constexpr int kOutputCapacity = 256 * 1024;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_jarvis_personal_AksharEngine_nativeLoad(JNIEnv* env, jclass, jbyteArray bytes) {
    if (!bytes || env->GetArrayLength(bytes) == 0)
        return env->NewStringUTF("Model file is empty");
    const jsize size = env->GetArrayLength(bytes);
    std::vector<unsigned char> model(static_cast<size_t>(size));
    env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<jbyte*>(model.data()));
    if (env->ExceptionCheck()) return nullptr;
    std::lock_guard<std::mutex> lock(api_mutex);
    model_bytes = std::move(model);
    if (needle_load(model_bytes.data(), static_cast<unsigned long long>(model_bytes.size())) < 0) {
        const char* error = needle_last_error();
        return env->NewStringUTF(error ? error : "needle_load failed");
    }
    return nullptr;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_jarvis_personal_AksharEngine_nativeTranscribe(
    JNIEnv* env, jclass, jfloatArray audio, jstring language, jstring keywords) {
    if (!audio) return env->NewStringUTF("{\\"error\\":\\"no audio\\"}");
    const jsize count = env->GetArrayLength(audio);
    if (count <= 0 || count > kMaxSamples)
        return env->NewStringUTF("{\\"error\\":\\"clip length out of range\\"}");
    std::vector<float> pcm(static_cast<size_t>(count));
    env->GetFloatArrayRegion(audio, 0, count, pcm.data());
    if (env->ExceptionCheck()) return nullptr;
    const char* lang = language ? env->GetStringUTFChars(language, nullptr) : nullptr;
    const char* bias = keywords ? env->GetStringUTFChars(keywords, nullptr) : nullptr;
    std::vector<char> output(kOutputCapacity, 0);
    int result;
    std::string errorText;
    {
        std::lock_guard<std::mutex> lock(api_mutex);
        result = needle_transcribe(pcm.data(), count, lang, bias, 0, output.data(),
                                   static_cast<int>(output.size()));
        if (result < 0) {
            const char* error = needle_last_error();
            errorText = error ? error : "needle_transcribe failed";
        }
    }
    if (bias) env->ReleaseStringUTFChars(keywords, bias);
    if (lang) env->ReleaseStringUTFChars(language, lang);
    if (result < 0) {
        std::string json = "{\\"error\\":\\"";
        for (unsigned char c : errorText) {
            if (c == '"' || c == '\\\\') json += '\\\\';
            if (c >= 0x20) json += static_cast<char>(c);
        }
        json += "\\"}";
        return env->NewStringUTF(json.c_str());
    }
    output.back() = 0;
    return env->NewStringUTF(output.data());
}

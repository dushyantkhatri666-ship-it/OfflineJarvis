#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <mutex>
#include <string>
#include <vector>
#include "llama.h"
#define TAG "JarvisLlama"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)
static std::mutex g_mutex;
static llama_model * g_model = nullptr;
static llama_context * g_context = nullptr;
static bool g_backend_ready = false;

extern "C" JNIEXPORT jboolean JNICALL
Java_com_jarvis_personal_LocalAiBrain_nativeLoad(JNIEnv * env, jobject, jstring jpath) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_model && g_context) return JNI_TRUE;
    const char * path = env->GetStringUTFChars(jpath, nullptr);
    if (!path) return JNI_FALSE;
    if (!g_backend_ready) { llama_backend_init(); g_backend_ready = true; }
    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    g_model = llama_model_load_from_file(path, model_params);
    env->ReleaseStringUTFChars(jpath, path);
    if (!g_model) { LOGE("Could not load GGUF model"); return JNI_FALSE; }
    llama_context_params context_params = llama_context_default_params();
    context_params.n_ctx = 512;
    context_params.n_batch = 128;
    context_params.n_ubatch = 128;
    context_params.n_threads = 2;
    context_params.n_threads_batch = 2;
    g_context = llama_init_from_model(g_model, context_params);
    if (!g_context) {
        LOGE("Could not create inference context");
        llama_model_free(g_model);
        g_model = nullptr;
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_jarvis_personal_LocalAiBrain_nativeGenerate(JNIEnv * env, jobject, jstring jprompt, jint max_tokens) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model || !g_context) return env->NewStringUTF("AI मॉडल लोड नहीं है।");
    const char * raw = env->GetStringUTFChars(jprompt, nullptr);
    if (!raw) return env->NewStringUTF("");
    std::string prompt(raw);
    env->ReleaseStringUTFChars(jprompt, raw);
    llama_memory_clear(llama_get_memory(g_context), true);
    const llama_vocab * vocab = llama_model_get_vocab(g_model);
    int32_t needed = llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), nullptr, 0, true, true);
    if (needed >= 0) return env->NewStringUTF("Prompt tokenize नहीं हो पाया।");
    std::vector<llama_token> tokens((size_t) (-needed));
    int32_t count = llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), tokens.data(),
                                   (int32_t) tokens.size(), true, true);
    if (count < 0) return env->NewStringUTF("Prompt बहुत लंबा है।");
    tokens.resize((size_t) count);
    const size_t max_prompt_tokens = 384;
    if (tokens.size() > max_prompt_tokens) tokens.erase(tokens.begin(), tokens.end() - (ptrdiff_t) max_prompt_tokens);
    llama_batch batch = llama_batch_get_one(tokens.data(), (int32_t) tokens.size());
    if (llama_decode(g_context, batch) != 0) return env->NewStringUTF("AI prompt process नहीं कर पाया।");
    llama_sampler_chain_params sampler_params = llama_sampler_chain_default_params();
    llama_sampler * sampler = llama_sampler_chain_init(sampler_params);
    llama_sampler_chain_add(sampler, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(sampler, llama_sampler_init_top_p(0.90f, 1));
    llama_sampler_chain_add(sampler, llama_sampler_init_temp(0.70f));
    llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    std::string output;
    const int limit = std::max(1, std::min((int) max_tokens, 128));
    for (int i = 0; i < limit; ++i) {
        const llama_token token = llama_sampler_sample(sampler, g_context, -1);
        llama_sampler_accept(sampler, token);
        if (llama_vocab_is_eog(vocab, token)) break;
        char piece[512];
        const int32_t piece_size = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (piece_size > 0) output.append(piece, (size_t) piece_size);
        llama_token next_token = token;
        llama_batch next = llama_batch_get_one(&next_token, 1);
        if (llama_decode(g_context, next) != 0) break;
    }
    llama_sampler_free(sampler);
    return env->NewStringUTF(output.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_jarvis_personal_LocalAiBrain_nativeUnload(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_context) { llama_free(g_context); g_context = nullptr; }
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
    if (g_backend_ready) { llama_backend_free(); g_backend_ready = false; }
}

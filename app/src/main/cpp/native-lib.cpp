#include <jni.h>
#include <string>
#include <vector>
#include <mutex>
#include <algorithm>
#include "llama.h"

static llama_model *g_model = nullptr;
static llama_context *g_ctx = nullptr;
static const llama_vocab *g_vocab = nullptr;
static std::mutex g_mutex;

static void unload_locked() {
    if (g_ctx) {
        llama_free(g_ctx);
        g_ctx = nullptr;
    }
    if (g_model) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
    g_vocab = nullptr;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_homelai_app_MainActivity_nativeLoadModel(JNIEnv *env, jobject, jstring jpath) {
    std::lock_guard<std::mutex> guard(g_mutex);
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    std::string model_path(path ? path : "");
    if (path) env->ReleaseStringUTFChars(jpath, path);

    unload_locked();
    llama_backend_init();

    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0; // CPU mode: conservative for phones with 4 GB RAM.
    g_model = llama_model_load_from_file(model_path.c_str(), model_params);
    if (!g_model) {
        return env->NewStringUTF("llama.cpp не смог открыть GGUF. Возможно, модель слишком большая или файл повреждён.");
    }

    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = 1024;
    ctx_params.n_batch = 128;
    ctx_params.n_threads = 2;
    ctx_params.n_threads_batch = 2;
    g_ctx = llama_init_from_model(g_model, ctx_params);
    if (!g_ctx) {
        unload_locked();
        return env->NewStringUTF("Не удалось создать контекст. Попробуй более лёгкую GGUF-модель.");
    }

    g_vocab = llama_model_get_vocab(g_model);
    return env->NewStringUTF("OK:loaded");
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_homelai_app_MainActivity_nativeGenerate(JNIEnv *env, jobject, jstring jprompt, jint requested_tokens) {
    std::lock_guard<std::mutex> guard(g_mutex);
    if (!g_model || !g_ctx || !g_vocab) {
        return env->NewStringUTF("Модель ещё не загружена.");
    }

    const char *raw = env->GetStringUTFChars(jprompt, nullptr);
    std::string user_text(raw ? raw : "");
    if (raw) env->ReleaseStringUTFChars(jprompt, raw);

    // A simple Russian instruction wrapper; later versions can add chat templates/history.
    std::string prompt = "Ты — HomelAI, локальный помощник. Отвечай по-русски, ясно и по делу.\n"
                         "Пользователь: " + user_text + "\nHomelAI:";
    const int32_t max_tokens = std::clamp((int32_t)requested_tokens, 32, 512);
    std::vector<llama_token> tokens(std::max<size_t>(prompt.size() + 16, 256));
    int32_t n_prompt = llama_tokenize(
        g_vocab, prompt.c_str(), (int32_t)prompt.size(),
        tokens.data(), (int32_t)tokens.size(), true, true
    );
    if (n_prompt < 0) {
        tokens.resize((size_t)(-n_prompt));
        n_prompt = llama_tokenize(
            g_vocab, prompt.c_str(), (int32_t)prompt.size(),
            tokens.data(), (int32_t)tokens.size(), true, true
        );
    }
    if (n_prompt <= 0 || n_prompt > (int32_t)tokens.size()) {
        return env->NewStringUTF("Не удалось обработать запрос. Сократи сообщение.");
    }
    tokens.resize((size_t)n_prompt);

    llama_kv_cache_clear(g_ctx);

    llama_batch batch = llama_batch_get_one(tokens.data(), (int32_t)tokens.size());
    if (llama_decode(g_ctx, batch) != 0) {
        return env->NewStringUTF("Не удалось обработать контекст. Попробуй более короткий запрос или меньшую модель.");
    }

    llama_sampler *sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(sampler, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(sampler, llama_sampler_init_top_p(0.90f, 1));
    llama_sampler_chain_add(sampler, llama_sampler_init_temp(0.70f));
    llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    std::string answer;
    char piece[256];
    for (int i = 0; i < max_tokens; ++i) {
        llama_token token = llama_sampler_sample(sampler, g_ctx, -1);
        if (llama_vocab_is_eog(g_vocab, token)) break;
        int n = llama_token_to_piece(g_vocab, token, piece, sizeof(piece), 0, true);
        if (n > 0) answer.append(piece, (size_t)n);

        llama_batch next = llama_batch_get_one(&token, 1);
        if (llama_decode(g_ctx, next) != 0) break;
    }
    llama_sampler_free(sampler);
    if (answer.empty()) answer = "Пустой ответ. Попробуй другую модель или более короткий запрос.";
    return env->NewStringUTF(answer.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_homelai_app_MainActivity_nativeUnloadModel(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> guard(g_mutex);
    unload_locked();
}

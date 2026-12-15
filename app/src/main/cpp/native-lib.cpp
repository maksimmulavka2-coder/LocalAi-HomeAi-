#include <jni.h>
#include <string>
#include <vector>
#include <mutex>
#include <algorithm>
#include <android/log.h>
#include "llama.h"

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "HomelAI", __VA_ARGS__)

static std::mutex g_mutex;
static llama_model *g_model = nullptr;
static std::string g_model_path;

extern "C"
JNIEXPORT jstring JNICALL
Java_com_homelai_NativeLlm_generate(JNIEnv *env, jobject,
                                    jstring jpath, jstring jprompt, jint max_tokens) {
    const char *pathChars = env->GetStringUTFChars(jpath, nullptr);
    const char *promptChars = env->GetStringUTFChars(jprompt, nullptr);
    std::string path(pathChars ? pathChars : "");
    std::string prompt(promptChars ? promptChars : "");
    env->ReleaseStringUTFChars(jpath, pathChars);
    env->ReleaseStringUTFChars(jprompt, promptChars);

    std::lock_guard<std::mutex> lock(g_mutex);
    if (path.empty() || prompt.empty()) return env->NewStringUTF("Нет пути к модели или текста.");
    if (!g_model || g_model_path != path) {
        if (g_model) llama_model_free(g_model);
        llama_model_params mp = llama_model_default_params();
        mp.n_gpu_layers = 0;
        g_model = llama_model_load_from_file(path.c_str(), mp);
        g_model_path = path;
        if (!g_model) return env->NewStringUTF("Не удалось загрузить GGUF. Проверь файл модели.");
    }

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = 2048;
    cp.n_batch = 512;
    llama_context *ctx = llama_init_from_model(g_model, cp);
    if (!ctx) return env->NewStringUTF("Не удалось создать контекст. Возможно, не хватает памяти.");

    const llama_vocab *vocab = llama_model_get_vocab(g_model);
    std::vector<llama_token> tokens(prompt.size() + 16);
    int n = llama_tokenize(vocab, prompt.c_str(), (int)prompt.size(),
                           tokens.data(), (int)tokens.size(), true, true);
    if (n < 0) {
        tokens.resize(-n);
        n = llama_tokenize(vocab, prompt.c_str(), (int)prompt.size(),
                           tokens.data(), (int)tokens.size(), true, true);
    }
    if (n <= 0 || n > 1900) {
        llama_free(ctx);
        return env->NewStringUTF("Запрос слишком длинный для контекста.");
    }
    tokens.resize(n);
    llama_batch batch = llama_batch_get_one(tokens.data(), (int)tokens.size());
    if (llama_decode(ctx, batch) != 0) {
        llama_free(ctx);
        return env->NewStringUTF("Ошибка обработки запроса.");
    }

    llama_sampler *sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(sampler, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(sampler, llama_sampler_init_top_p(0.90f, 1));
    llama_sampler_chain_add(sampler, llama_sampler_init_temp(0.7f));
    llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    std::string output;
    std::vector<char> piece(4096);
    int limit = std::min((int)max_tokens, 256);
    for (int i = 0; i < limit; ++i) {
        llama_token tok = llama_sampler_sample(sampler, ctx, -1);
        if (llama_vocab_is_eog(vocab, tok)) break;
        int len = llama_token_to_piece(vocab, tok, piece.data(), (int)piece.size(), 0, true);
        if (len > 0) output.append(piece.data(), len);
        llama_sampler_accept(sampler, tok);
        llama_token next = tok;
        llama_batch next_batch = llama_batch_get_one(&next, 1);
        if (llama_decode(ctx, next_batch) != 0) break;
    }
    llama_sampler_free(sampler);
    llama_free(ctx);
    if (output.empty()) output = "Пустой ответ. Попробуй ещё раз.";
    return env->NewStringUTF(output.c_str());
}

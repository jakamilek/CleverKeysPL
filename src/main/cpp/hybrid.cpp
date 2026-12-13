#include <jni.h>
#include <memory>
#include <cmath>
#include <string>
#include <vector>
#include "swipekb/swipe_net.hpp"
#include "swipekb/swipe_beam.hpp"

namespace {
using namespace swipekb;
// All calls for a handle are serialized by its owning Kotlin executor.
struct Session {
    SwipeNet net;
    SwipeLexicon lex;
    SwipeBeamSearch beam{lex};
};
std::vector<uint8_t> bytes(JNIEnv* env, jbyteArray src) {
    std::vector<uint8_t> dst(env->GetArrayLength(src));
    env->GetByteArrayRegion(src, 0, dst.size(), reinterpret_cast<jbyte*>(dst.data()));
    return dst;
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_tribixbite_cleverkeys_swipe_OpenSwipeNative_create(
    JNIEnv* env, jobject, jbyteArray weights, jbyteArray dictionary) {
    try {
        auto s = std::make_unique<Session>();
        if (!s->net.loadBytes(bytes(env, weights))) return 0;
        // The alphabet order is invariant across keyboard sizes and rotations.
        std::vector<SwipeKey> alphabet;
        for (char32_t c = 'a'; c <= 'z'; ++c)
            alphabet.push_back({c, float(c - 'a') / 26, 0.5f, 0.02f, 0.5f});
        SwipeLayout layout(std::move(alphabet));
        auto data = bytes(env, dictionary);
        for (size_t i = 0; i < data.size();) {
            if (data.size() - i < 2) return 0;
            const auto freq = data[i++];
            const auto len = data[i++];
            if (!len || len > data.size() - i) return 0;
            s->lex.add(std::string_view(reinterpret_cast<const char*>(data.data()+i), len), freq, layout);
            i += len;
        }
        s->lex.finish();
        if (!s->lex.wordCount()) return 0;
        return reinterpret_cast<jlong>(s.release());
    } catch (...) { return 0; }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_tribixbite_cleverkeys_swipe_OpenSwipeNative_predict(
    JNIEnv* env, jobject, jlong ptr, jfloatArray rects, jfloatArray points, jfloat aspect) {
    try {
        auto* s = reinterpret_cast<Session*>(ptr);
        const int n = env->GetArrayLength(points);
        if (!s || n < 6 || n % 3 || n > 3*8192 || env->GetArrayLength(rects) != 104 ||
            !std::isfinite(aspect) || aspect <= 0) return nullptr;
        float boxes[104];
        env->GetFloatArrayRegion(rects, 0, 104, boxes);
        std::vector<float> raw(n);
        env->GetFloatArrayRegion(points, 0, n, raw.data());
        if (env->ExceptionCheck()) return nullptr;
        for (float v : boxes) if (!std::isfinite(v)) return nullptr;
        for (float v : raw) if (!std::isfinite(v)) return nullptr;
        std::vector<SwipeKey> keys;
        for (int i = 0; i < 104; i += 4)
            keys.push_back({char32_t('a'+i/4), boxes[i], boxes[i+1], boxes[i+2], boxes[i+3]});
        SwipeLayout layout(std::move(keys));
        std::vector<SwipePoint> trace;
        for (int i = 0; i < n; i += 3) trace.push_back({raw[i], raw[i+1], raw[i+2]});
        SwipeInput input;
        std::vector<float> scores;
        if (!s->net.buildInput(trace, layout, aspect, input) || !s->net.forward(input, scores)) return nullptr;
        std::string result;
        for (auto item : s->beam.decode(scores.data(), input.steps, input.keyCount, {}, 3)) {
            if (!result.empty()) result += '\n';
            result += s->lex.text(item.word);
        }
        if (result.empty()) return nullptr;
        auto out = env->NewByteArray(result.size());
        if (out) env->SetByteArrayRegion(out, 0, result.size(), reinterpret_cast<const jbyte*>(result.data()));
        return out;
    } catch (...) { return nullptr; }
}

extern "C" JNIEXPORT void JNICALL
Java_tribixbite_cleverkeys_swipe_OpenSwipeNative_destroy(JNIEnv*, jobject, jlong ptr) {
    delete reinterpret_cast<Session*>(ptr);
}

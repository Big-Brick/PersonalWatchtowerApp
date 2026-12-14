#include <jni.h>
#include "feed.hpp"

namespace {
struct JavaFailure {};
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_ua_bigbrick_watchtower_Client_load(JNIEnv* env, jobject client) {
    auto fetch = env->GetMethodID(env->GetObjectClass(client), "fetch", "(J)[B");
    if (!fetch) return nullptr;
    try {
        auto feed = watchtower::loadFeed([&](std::int64_t cursor) {
            auto bytes = static_cast<jbyteArray>(env->CallObjectMethod(client, fetch, static_cast<jlong>(cursor)));
            if (env->ExceptionCheck() || !bytes) throw JavaFailure{};
            std::string data(env->GetArrayLength(bytes), '\0');
            env->GetByteArrayRegion(bytes, 0, data.size(), reinterpret_cast<jbyte*>(data.data()));
            env->DeleteLocalRef(bytes);
            if (env->ExceptionCheck()) throw JavaFailure{};
            return data;
        });
        auto json = watchtower::serialize(feed);
        auto output = env->NewByteArray(json.size());
        if (output) env->SetByteArrayRegion(output, 0, json.size(), reinterpret_cast<const jbyte*>(json.data()));
        return output;
    } catch (...) {
        if (!env->ExceptionCheck())
            env->ThrowNew(env->FindClass("java/io/IOException"), "Invalid Watchtower response");
        return nullptr;
    }
}

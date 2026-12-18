#include <jni.h>
#include "cache.hpp"
#include <stdexcept>

namespace {
struct JavaFailure {};
jbyteArray bytes(JNIEnv* env, const std::string& s) {
    auto data = env->NewByteArray(s.size());
    if (!data) throw JavaFailure{};
    env->SetByteArrayRegion(data, 0, s.size(), reinterpret_cast<const jbyte*>(s.data()));
    if (env->ExceptionCheck()) throw JavaFailure{};
    return data;
}
std::string read(JNIEnv* env, jbyteArray data) {
    if (env->ExceptionCheck() || !data) throw JavaFailure{};
    std::string s(env->GetArrayLength(data), '\0');
    env->GetByteArrayRegion(data, 0, s.size(), reinterpret_cast<jbyte*>(s.data()));
    env->DeleteLocalRef(data);
    if (env->ExceptionCheck()) throw JavaFailure{};
    return s;
}
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_ua_bigbrick_watchtower_Client_load(JNIEnv* env, jobject client, jbyteArray path,
        jboolean sync, jboolean catalog, jint days, jint checkDays, jlong now) {
    try {
        watchtower::Cache cache(read(env,path));
        cache.pruneChecks(checkDays);
        auto cls = env->GetObjectClass(client);
        if (sync) {
            auto fetch = env->GetMethodID(cls,"fetch","(Ljava/lang/String;)[B");
            if (!fetch) return nullptr;
            auto post = env->GetMethodID(cls,"post","([B)[B");
            if (!post) return nullptr;
            cache.sync([&](const std::string& request, const std::vector<std::string>& keys) {
                std::string url = request;
                for (auto& key : keys) {
                    url += "&key=";
                    for (unsigned char c : key) {
                        const char* hex = "0123456789ABCDEF";
                        url += '%';
                        url += hex[c>>4];
                        url += hex[c&15];
                    }
                }
                auto arg = env->NewStringUTF(url.c_str());
                if (!arg) throw JavaFailure{};
                auto data = static_cast<jbyteArray>(env->CallObjectMethod(client,fetch,arg));
                env->DeleteLocalRef(arg);
                return read(env,data);
            },days,now,[&](const std::string& payload) {
                auto arg = bytes(env,payload);
                auto reply = static_cast<jbyteArray>(env->CallObjectMethod(client,post,arg));
                env->DeleteLocalRef(arg);
                return read(env,reply);
            },checkDays);
        }
        std::function<void(const std::string&)> emit;
        if (catalog) {
            auto accept = env->GetMethodID(cls,"accept","([B)V");
            if (!accept) return nullptr;
            emit = [=](const std::string& data) {
                auto page = bytes(env,data);
                env->CallVoidMethod(client,accept,page);
                env->DeleteLocalRef(page);
                if (env->ExceptionCheck()) throw JavaFailure{};
            };
        }
        auto result = cache.snapshot(emit);
        return result.empty() ? nullptr : bytes(env,result);
    } catch (...) {
        if (!env->ExceptionCheck())
            env->ThrowNew(env->FindClass("java/io/IOException"), "Watchtower cache or sync error");
        return nullptr;
    }
}


extern "C" JNIEXPORT void JNICALL
Java_ua_bigbrick_watchtower_Client_queue(JNIEnv* env, jobject, jbyteArray path, jbyteArray payload) {
    try {
        watchtower::Cache cache(read(env,path));
        cache.enqueue(read(env,payload));
    } catch (...) {
        if (!env->ExceptionCheck())
            env->ThrowNew(env->FindClass("java/io/IOException"), "Cannot save pending change");
    }
}

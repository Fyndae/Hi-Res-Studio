#include "aaudio_hook.h"
#include "native_socket_client.h"
#include "opensles_hook.h"
#include "shadowhook_dyn.h"
#include "virtual_mic_protocol.h"

#include <android/log.h>
#include <jni.h>

#include <cstdint>
#include <cstring>

namespace {
constexpr const char* kLogTag = "HiResMic-XposedNative";

JavaVM* gJvm = nullptr;
jclass gBridgeClass = nullptr;
jmethodID gReadTokenMethod = nullptr;

int hexNibble(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

bool fetchSessionTokenViaJni(uint8_t outToken[32]) {
    if (!gJvm || !gBridgeClass || !gReadTokenMethod) return false;

    JNIEnv* env = nullptr;
    bool attachedHere = false;
    const jint status = gJvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (status == JNI_EDETACHED) {
        if (gJvm->AttachCurrentThread(&env, nullptr) != JNI_OK || !env) {
            return false;
        }
        attachedHere = true;
    } else if (status != JNI_OK || !env) {
        return false;
    }

    bool ok = false;
    auto jHex = static_cast<jstring>(env->CallStaticObjectMethod(gBridgeClass, gReadTokenMethod));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    } else if (jHex != nullptr) {
        const jsize len = env->GetStringUTFLength(jHex);
        if (len == static_cast<jsize>(hiresmic::kSessionTokenBytes * 2u)) {
            const char* chars = env->GetStringUTFChars(jHex, nullptr);
            if (chars) {
                ok = true;
                for (uint32_t i = 0; i < hiresmic::kSessionTokenBytes; ++i) {
                    const int hi = hexNibble(chars[i * 2]);
                    const int lo = hexNibble(chars[i * 2 + 1]);
                    if (hi < 0 || lo < 0) {
                        ok = false;
                        break;
                    }
                    outToken[i] = static_cast<uint8_t>((hi << 4) | lo);
                }
                env->ReleaseStringUTFChars(jHex, chars);
            }
        }
        env->DeleteLocalRef(jHex);
    }

    if (attachedHere) {
        gJvm->DetachCurrentThread();
    }
    return ok;
}
} // namespace

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    gJvm = vm;
    return JNI_VERSION_1_6;
}

JNIEXPORT jint JNICALL
Java_com_hiresmic_xposed_NativeAudioHookBridge_nativeInitHooks(
    JNIEnv* env,
    jclass bridgeClazz,
    jstring jShadowhookPath
) {
    if (!jShadowhookPath) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Null shadowhook path");
        return -100;
    }

    if (!gJvm) {
        env->GetJavaVM(&gJvm);
    }
    if (!gBridgeClass && bridgeClazz) {
        gBridgeClass = static_cast<jclass>(env->NewGlobalRef(bridgeClazz));
        gReadTokenMethod = env->GetStaticMethodID(
            gBridgeClass,
            "readSessionTokenHex",
            "()Ljava/lang/String;"
        );
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            gReadTokenMethod = nullptr;
        }
    }

    const char* pathChars = env->GetStringUTFChars(jShadowhookPath, nullptr);
    const bool loaded = hiresmic::hook::loadShadowHookLibrary(pathChars);
    env->ReleaseStringUTFChars(jShadowhookPath, pathChars);

    if (!loaded) {
        return -101;
    }

    const auto& sh = hiresmic::hook::shadowHookApi();
    const int initErr = sh.init(hiresmic::hook::DYN_SH_MODE_SHARED, false);
    if (initErr != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "shadowhook_init failed: %d", initErr);
        return -initErr;
    }

    auto& client = hiresmic::hook::NativeSocketClient::instance();
    client.setTokenProvider(&fetchSessionTokenViaJni);
    client.ensureStarted();

    int mask = 0;
    if (hiresmic::hook::installAAudioHooks()) {
        mask |= (1 << 0);
    }
    if (hiresmic::hook::installOpenSLESHooks()) {
        mask |= (1 << 1);
    }

    __android_log_print(ANDROID_LOG_INFO, kLogTag, "Native hooks initialized (mask=0x%x)", mask);
    return mask;
}

} // extern "C"

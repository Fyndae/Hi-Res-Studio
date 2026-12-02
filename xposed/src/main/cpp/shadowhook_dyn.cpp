#include "shadowhook_dyn.h"

#include <android/log.h>
#include <dlfcn.h>

namespace hiresmic::hook {

namespace {
constexpr const char* kLogTag = "HiResMic-ShadowHookDyn";
DynShadowHookApi gApi{};
void* gHandle = nullptr;
} // namespace

bool loadShadowHookLibrary(const char* libraryPath) {
    if (gHandle != nullptr && gApi.init != nullptr && gApi.hookSymName != nullptr) {
        return true;
    }
    if (!libraryPath || libraryPath[0] == '\0') {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Empty shadowhook library path");
        return false;
    }

    dlerror();
    void* handle = dlopen(libraryPath, RTLD_NOW | RTLD_LOCAL);
    if (!handle) {
        const char* err = dlerror();
        __android_log_print(
            ANDROID_LOG_ERROR,
            kLogTag,
            "dlopen(%s) failed: %s",
            libraryPath,
            err ? err : "unknown"
        );
        return false;
    }

    DynShadowHookApi api{};
    api.init = reinterpret_cast<DynShadowHookApi::FnInit>(dlsym(handle, "shadowhook_init"));
    api.hookSymName = reinterpret_cast<DynShadowHookApi::FnHookSymName>(dlsym(handle, "shadowhook_hook_sym_name"));
    api.getMode = reinterpret_cast<DynShadowHookApi::FnGetMode>(dlsym(handle, "shadowhook_get_mode"));
    api.getPrevFunc = reinterpret_cast<DynShadowHookApi::FnGetPrevFunc>(dlsym(handle, "shadowhook_get_prev_func"));
    api.popStack = reinterpret_cast<DynShadowHookApi::FnPopStack>(dlsym(handle, "shadowhook_pop_stack"));
    api.getErrno = reinterpret_cast<DynShadowHookApi::FnGetErrno>(dlsym(handle, "shadowhook_get_errno"));
    api.toErrmsg = reinterpret_cast<DynShadowHookApi::FnToErrmsg>(dlsym(handle, "shadowhook_to_errmsg"));

    if (!api.init || !api.hookSymName || !api.getMode || !api.getPrevFunc || !api.popStack) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Missing required shadowhook symbols in %s", libraryPath);
        dlclose(handle);
        return false;
    }

    gHandle = handle;
    gApi = api;
    __android_log_print(ANDROID_LOG_INFO, kLogTag, "Loaded libshadowhook.so dynamically from %s", libraryPath);
    return true;
}

const DynShadowHookApi& shadowHookApi() {
    return gApi;
}

} // namespace hiresmic::hook

#pragma once

#include <stdbool.h>
#include <stdint.h>

namespace hiresmic::hook {

enum DynShadowHookMode : int {
    DYN_SH_MODE_SHARED = 0,
    DYN_SH_MODE_UNIQUE = 1
};

struct DynShadowHookApi {
    using FnInit = int (*)(int mode, bool debuggable);
    using FnHookSymName = void* (*)(const char* lib_name, const char* sym_name, void* new_addr, void** orig_addr);
    using FnGetMode = int (*)();
    using FnGetPrevFunc = void* (*)(void* func);
    using FnPopStack = void (*)(void* return_address);
    using FnGetErrno = int (*)();
    using FnToErrmsg = const char* (*)(int err);

    FnInit init = nullptr;
    FnHookSymName hookSymName = nullptr;
    FnGetMode getMode = nullptr;
    FnGetPrevFunc getPrevFunc = nullptr;
    FnPopStack popStack = nullptr;
    FnGetErrno getErrno = nullptr;
    FnToErrmsg toErrmsg = nullptr;
};

bool loadShadowHookLibrary(const char* libraryPath);
const DynShadowHookApi& shadowHookApi();

class DynShadowHookStackScope {
public:
    explicit DynShadowHookStackScope(void* returnAddress) : returnAddress_(returnAddress) {}
    ~DynShadowHookStackScope() {
        const auto& api = shadowHookApi();
        if (api.getMode && api.popStack && api.getMode() == DYN_SH_MODE_SHARED) {
            api.popStack(returnAddress_);
        }
    }

private:
    void* returnAddress_;
};

} // namespace hiresmic::hook

#define DYN_SH_STACK_SCOPE() \
    ::hiresmic::hook::DynShadowHookStackScope dyn_sh_stack_scope_obj(__builtin_return_address(0))

#define DYN_SH_CALL_PREV(func, ...) \
    ((decltype(&(func)))(::hiresmic::hook::shadowHookApi().getPrevFunc(reinterpret_cast<void*>(func))))(__VA_ARGS__)

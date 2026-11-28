#ifndef TOUHOU_ANDROID_ENGINE_CONTRACT_H
#define TOUHOU_ANDROID_ENGINE_CONTRACT_H

/* Versioned in-process boundary between the Kotlin/Android host and an engine.
 * The host owns SAF, lifecycle notifications and the native surface handle.
 * The selected engine owns its renderer, audio, input translation, timing and
 * gameplay loop; the host does not impose a tick/render loop. This header is a
 * contract only: Phase 1's TH06 engine adapter is not implemented or linked. */
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif

enum { TOUHOU_ENGINE_ABI_V1 = 1 };
typedef void* TouhouEngineHandle;

typedef enum TouhouInputKindV1 {
    TOUHOU_INPUT_POINTER_DOWN = 1,
    TOUHOU_INPUT_POINTER_MOVE = 2,
    TOUHOU_INPUT_POINTER_UP = 3,
    TOUHOU_INPUT_KEY = 4
} TouhouInputKindV1;

typedef struct TouhouInputEventV1 {
    uint32_t struct_size;
    uint32_t kind;
    uint64_t pointer_id;
    float x;
    float y;
    int32_t key_code;
    int32_t pressed;
} TouhouInputEventV1;

typedef struct TouhouHostCallbacksV1 {
    uint32_t struct_size;
    uint32_t abi_version;
    void* host_context;
    void (*log_message)(void* host_context, int32_t priority, const char* message_utf8);
    void (*request_exit)(void* host_context, int32_t reason);
} TouhouHostCallbacksV1;

typedef struct TouhouEngineCreateInfoV1 {
    uint32_t struct_size;
    uint32_t abi_version;
    const char* private_game_root_utf8;
    const TouhouHostCallbacksV1* host;
} TouhouEngineCreateInfoV1;

typedef struct TouhouEngineApiV1 {
    uint32_t struct_size;
    uint32_t abi_version;
    int32_t (*create)(const TouhouEngineCreateInfoV1* info, TouhouEngineHandle* out_handle);
    int32_t (*surface_available)(TouhouEngineHandle handle, void* borrowed_native_window, uint32_t width, uint32_t height);
    void (*surface_lost)(TouhouEngineHandle handle);
    void (*pause)(TouhouEngineHandle handle);
    void (*resume)(TouhouEngineHandle handle);
    int32_t (*input)(TouhouEngineHandle handle, const TouhouInputEventV1* event);
    void (*destroy)(TouhouEngineHandle handle);
} TouhouEngineApiV1;

/* Runtime ABI only; these structures are never serialized to disk/network. */
#if defined(__cplusplus)
static_assert(sizeof(void*) == 8, "Android host contract is arm64-v8a only");
static_assert(sizeof(uint64_t) == 8, "pointer IDs require fixed-width uint64_t");
#else
_Static_assert(sizeof(void*) == 8, "Android host contract is arm64-v8a only");
_Static_assert(sizeof(uint64_t) == 8, "pointer IDs require fixed-width uint64_t");
#endif

#ifdef __cplusplus
}
#endif
#endif

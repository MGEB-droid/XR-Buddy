// JNI bridge between dev.nargarnd.xrbuddy.glasses.GlassesBridge and the VITURE libglasses C API.
// One provider handle at a time (we only ever talk to one pair of glasses).
#include <jni.h>
#include <android/log.h>
#include <pthread.h>
#include <atomic>
#include <mutex>
#include <cstdio>
#include <cstring>

#include "viture_version.h"
#include "viture_glasses_provider.h"
#include "viture_device.h"
#include "viture_protocol_public.h"
#include "viture_camera_provider.h"

#define LOG_TAG "XrBuddyGlasses"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

JavaVM* g_vm = nullptr;
jclass g_bridge_class = nullptr;      // global ref to GlassesBridge
jmethodID g_on_state = nullptr;       // static void onStateChanged(int id, int value)
jmethodID g_on_pose = nullptr;        // static void onPose(float[] data, long timestamp)
jmethodID g_on_raw = nullptr;         // static void onImuRaw(float[] data, long timestamp, long vsync)
jmethodID g_on_log = nullptr;         // static void onSdkLog(int level, String tag, String message)
jmethodID g_on_camera = nullptr;      // static void onCameraFrame(byte[] jpeg, int width, int height, long timestamp)

std::mutex g_mtx;
XRDeviceProviderHandle g_handle = nullptr;

// IMU callbacks keep firing briefly after close_imu(); these gates make close synchronous for Kotlin.
std::atomic<bool> g_pose_enabled{false};
std::atomic<bool> g_raw_enabled{false};

// Pass-through camera: its own handle (a separate USB device), frames gated like the IMU.
std::mutex g_cam_mtx;
XRCameraProviderHandle g_cam = nullptr;
std::atomic<bool> g_cam_enabled{false};

// Deliver a rare callback (state, log) from an SDK thread to Kotlin: attach, call, detach.
struct ScopedEnv {
    JNIEnv* env = nullptr;
    bool attached = false;
    ScopedEnv() {
        if (!g_vm) return;
        if (g_vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_EDETACHED) {
            if (g_vm->AttachCurrentThread(&env, nullptr) == JNI_OK) attached = true;
            else env = nullptr;
        }
    }
    ~ScopedEnv() { if (attached && g_vm) g_vm->DetachCurrentThread(); }
};

// IMU samples arrive at up to 1000 Hz on one SDK thread: attach it once and detach when it exits.
pthread_key_t g_imu_key;
pthread_once_t g_imu_once = PTHREAD_ONCE_INIT;
void imu_thread_exit(void*) { if (g_vm) g_vm->DetachCurrentThread(); }
void imu_key_init() { pthread_key_create(&g_imu_key, imu_thread_exit); }

JNIEnv* imu_env() {
    pthread_once(&g_imu_once, imu_key_init);
    auto* env = static_cast<JNIEnv*>(pthread_getspecific(g_imu_key));
    if (env) return env;
    if (!g_vm) return nullptr;
    if (g_vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK) return env;  // not ours to detach
    if (g_vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return nullptr;
    pthread_setspecific(g_imu_key, env);
    return env;
}

void state_cb(int id, int value) {
    LOGI("state_cb id=%d value=%d", id, value);
    ScopedEnv se;
    if (se.env && g_bridge_class && g_on_state) {
        se.env->CallStaticVoidMethod(g_bridge_class, g_on_state, id, value);
        if (se.env->ExceptionCheck()) se.env->ExceptionClear();
    }
}

void deliver_samples(jmethodID method, const float* data, int count, jlong a, jlong b, bool with_b) {
    JNIEnv* env = imu_env();
    if (!env || !g_bridge_class || !method) return;
    jfloatArray arr = env->NewFloatArray(count);
    if (!arr) { env->ExceptionClear(); return; }
    env->SetFloatArrayRegion(arr, 0, count, data);
    if (with_b) env->CallStaticVoidMethod(g_bridge_class, method, arr, a, b);
    else env->CallStaticVoidMethod(g_bridge_class, method, arr, a);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(arr);
}

void pose_cb(float* data, uint64_t ts) {
    if (!g_pose_enabled.load(std::memory_order_relaxed) || !data) return;
    deliver_samples(g_on_pose, data, 7, static_cast<jlong>(ts), 0, false);
}

void raw_cb(float* data, uint64_t ts, uint64_t vsync) {
    if (!g_raw_enabled.load(std::memory_order_relaxed) || !data) return;
    deliver_samples(g_on_raw, data, 10, static_cast<jlong>(ts), static_cast<jlong>(vsync), true);
}

// One MJPEG frame per call (1920x1080, ~30 fps) on the SDK camera thread; the data is only valid
// during the callback, so it is copied into a Java byte[]. Kotlin drops frames it cannot keep up with.
void camera_cb(const XRCameraFrame* frame, void*) {
    if (!g_cam_enabled.load(std::memory_order_relaxed) || !frame || !frame->data || frame->size == 0) return;
    JNIEnv* env = imu_env();  // attaches this thread once, detaches when it exits
    if (!env || !g_bridge_class || !g_on_camera) return;
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(frame->size));
    if (!arr) { env->ExceptionClear(); return; }
    env->SetByteArrayRegion(arr, 0, static_cast<jsize>(frame->size), reinterpret_cast<const jbyte*>(frame->data));
    env->CallStaticVoidMethod(g_bridge_class, g_on_camera, arr, static_cast<jint>(frame->width),
                              static_cast<jint>(frame->height), static_cast<jlong>(frame->timestamp));
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(arr);
}

// libglasses log hook (the library still writes to logcat itself; this only feeds the in-app log).
// May fire while g_mtx is held by the calling thread: never lock here.
void log_hook(int level, const char* tag, const char* message) {
    ScopedEnv se;
    if (!se.env || !g_bridge_class || !g_on_log) return;
    jstring jtag = se.env->NewStringUTF(tag ? tag : "libglasses");
    jstring jmsg = se.env->NewStringUTF(message ? message : "");
    if (jtag && jmsg) se.env->CallStaticVoidMethod(g_bridge_class, g_on_log, level, jtag, jmsg);
    if (se.env->ExceptionCheck()) se.env->ExceptionClear();
    if (jtag) se.env->DeleteLocalRef(jtag);
    if (jmsg) se.env->DeleteLocalRef(jmsg);
}

inline int with_handle(int (*fn)(XRDeviceProviderHandle)) {
    std::lock_guard<std::mutex> lk(g_mtx);
    if (!g_handle) return VITURE_GLASSES_ERROR_INVALID_PARAM;
    return fn(g_handle);
}

}  // namespace

extern "C" {

JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
    g_vm = vm;
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass local = env->FindClass("dev/nargarnd/xrbuddy/glasses/GlassesBridge");
    if (!local) return JNI_ERR;
    g_bridge_class = static_cast<jclass>(env->NewGlobalRef(local));
    g_on_state = env->GetStaticMethodID(g_bridge_class, "onStateChanged", "(II)V");
    g_on_pose = env->GetStaticMethodID(g_bridge_class, "onPose", "([FJ)V");
    g_on_raw = env->GetStaticMethodID(g_bridge_class, "onImuRaw", "([FJJ)V");
    g_on_log = env->GetStaticMethodID(g_bridge_class, "onSdkLog", "(ILjava/lang/String;Ljava/lang/String;)V");
    g_on_camera = env->GetStaticMethodID(g_bridge_class, "onCameraFrame", "([BIIJ)V");
    if (!g_on_state || !g_on_pose || !g_on_raw || !g_on_log) { env->ExceptionClear(); }
    return JNI_VERSION_1_6;
}

#define BRIDGE(ret, name) JNIEXPORT ret JNICALL Java_dev_nargarnd_xrbuddy_glasses_GlassesBridge_##name

BRIDGE(jstring, sdkVersion)(JNIEnv* env, jobject) {
    const char* v = GetVersionString();
    return env->NewStringUTF(v ? v : "");
}

BRIDGE(jboolean, isProductIdValid)(JNIEnv*, jobject, jint pid) {
    return xr_device_provider_is_product_id_valid(pid) ? JNI_TRUE : JNI_FALSE;
}

BRIDGE(jboolean, supportsNativeDof)(JNIEnv*, jobject, jint pid) {
    return xr_device_provider_is_product_support_native_dof(pid) ? JNI_TRUE : JNI_FALSE;
}

BRIDGE(jboolean, supportsImuFrequency)(JNIEnv*, jobject, jint pid, jint mode, jint freq) {
    return xr_device_provider_is_product_support_imu_frequency(pid, mode, freq) ? JNI_TRUE : JNI_FALSE;
}

BRIDGE(jstring, marketName)(JNIEnv* env, jobject, jint pid) {
    char name[64] = {0};
    int len = sizeof(name);
    if (xr_device_provider_get_market_name(pid, name, &len) != VITURE_GLASSES_SUCCESS) return env->NewStringUTF("");
    return env->NewStringUTF(name);
}

BRIDGE(void, installLogHook)(JNIEnv*, jobject) { xr_device_provider_set_log_hook(log_hook); }
BRIDGE(void, setLogLevel)(JNIEnv*, jobject, jint level) { xr_device_provider_set_log_level(level); }

// ---- pass-through camera ----------------------------------------------------

BRIDGE(jboolean, isCamera)(JNIEnv*, jobject, jint vid, jint pid) {
    return xr_camera_provider_is_valid_camera(vid, pid) ? JNI_TRUE : JNI_FALSE;
}

// Opens the camera on an already opened USB device and starts streaming. Returns an SDK result code.
BRIDGE(jint, cameraStart)(JNIEnv*, jobject, jint vid, jint pid, jint fd) {
    std::lock_guard<std::mutex> lk(g_cam_mtx);
    if (g_cam) { g_cam_enabled = false; xr_camera_provider_destroy(g_cam); g_cam = nullptr; }
    g_cam = xr_camera_provider_create(vid, pid, fd);
    if (!g_cam) { LOGE("camera create failed vid=0x%04x pid=0x%04x fd=%d", vid, pid, fd); return VITURE_GLASSES_ERROR_USB_UNAVAILABLE; }
    g_cam_enabled = true;
    int rc = xr_camera_provider_start(g_cam, camera_cb, nullptr);
    if (rc != VITURE_GLASSES_SUCCESS) {
        g_cam_enabled = false;
        xr_camera_provider_destroy(g_cam);
        g_cam = nullptr;
    }
    LOGI("camera start vid=0x%04x pid=0x%04x fd=%d -> %d", vid, pid, fd, rc);
    return rc;
}

BRIDGE(void, cameraStop)(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lk(g_cam_mtx);
    g_cam_enabled = false;
    if (!g_cam) return;
    xr_camera_provider_stop(g_cam);
    xr_camera_provider_destroy(g_cam);
    g_cam = nullptr;
    LOGI("camera stopped");
}

// ---- lifecycle -------------------------------------------------------------

BRIDGE(jboolean, create)(JNIEnv*, jobject, jint pid, jint fd) {
    std::lock_guard<std::mutex> lk(g_mtx);
    if (g_handle) { xr_device_provider_destroy(g_handle); g_handle = nullptr; }
    g_handle = xr_device_provider_create(pid, fd);
    if (!g_handle) { LOGE("create failed pid=0x%04x fd=%d", pid, fd); return JNI_FALSE; }
    LOGI("create ok pid=0x%04x fd=%d", pid, fd);
    return JNI_TRUE;
}

BRIDGE(jint, deviceType)(JNIEnv*, jobject) { return with_handle(xr_device_provider_get_device_type); }

BRIDGE(jint, initialize)(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lk(g_mtx);
    if (!g_handle) return VITURE_GLASSES_ERROR_INVALID_PARAM;
    return xr_device_provider_initialize(g_handle, nullptr, nullptr);
}

BRIDGE(jint, start)(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lk(g_mtx);
    if (!g_handle) return VITURE_GLASSES_ERROR_INVALID_PARAM;
    int r = xr_device_provider_start(g_handle);
    if (r == VITURE_GLASSES_SUCCESS) xr_device_provider_register_state_callback(g_handle, state_cb);
    return r;
}

BRIDGE(jint, stop)(JNIEnv*, jobject) {
    g_pose_enabled = false;
    g_raw_enabled = false;
    return with_handle(xr_device_provider_stop);
}
BRIDGE(jint, shutdown)(JNIEnv*, jobject) { return with_handle(xr_device_provider_shutdown); }

BRIDGE(void, destroy)(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lk(g_mtx);
    g_pose_enabled = false;
    g_raw_enabled = false;
    if (g_handle) { xr_device_provider_destroy(g_handle); g_handle = nullptr; }
}

// ---- device info / basic controls ------------------------------------------

BRIDGE(jstring, glassesVersion)(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lk(g_mtx);
    if (!g_handle) return env->NewStringUTF("");
    char buf[128] = {0};
    int len = sizeof(buf) - 1;
    if (xr_device_provider_get_glasses_version(g_handle, buf, &len) != VITURE_GLASSES_SUCCESS) return env->NewStringUTF("");
    buf[len < (int)sizeof(buf) ? len : (int)sizeof(buf) - 1] = 0;
    return env->NewStringUTF(buf);
}

BRIDGE(jstring, snHash)(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lk(g_mtx);
    if (!g_handle) return env->NewStringUTF("");
    uint8_t hash[32] = {0};
    if (xr_device_provider_get_sn_hash(g_handle, hash) != VITURE_GLASSES_SUCCESS) return env->NewStringUTF("");
    char hex[65] = {0};
    for (int i = 0; i < 32; ++i) snprintf(hex + 2 * i, 3, "%02x", hash[i]);
    return env->NewStringUTF(hex);
}

BRIDGE(jint, getBrightness)(JNIEnv*, jobject) { return with_handle(xr_device_provider_get_brightness_level); }
BRIDGE(jint, getVolume)(JNIEnv*, jobject) { return with_handle(xr_device_provider_get_volume_level); }
BRIDGE(jint, getDutyCycle)(JNIEnv*, jobject) { return with_handle(xr_device_provider_get_duty_cycle); }

BRIDGE(jint, setBrightness)(JNIEnv*, jobject, jint level) {
    std::lock_guard<std::mutex> lk(g_mtx);
    return g_handle ? xr_device_provider_set_brightness_level(g_handle, level) : VITURE_GLASSES_ERROR_INVALID_PARAM;
}

BRIDGE(jint, setVolume)(JNIEnv*, jobject, jint level) {
    std::lock_guard<std::mutex> lk(g_mtx);
    return g_handle ? xr_device_provider_set_volume_level(g_handle, level) : VITURE_GLASSES_ERROR_INVALID_PARAM;
}

BRIDGE(jint, setDutyCycle)(JNIEnv*, jobject, jint duty) {
    std::lock_guard<std::mutex> lk(g_mtx);
    return g_handle ? xr_device_provider_set_duty_cycle(g_handle, duty) : VITURE_GLASSES_ERROR_INVALID_PARAM;
}

BRIDGE(jfloat, getFilm)(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lk(g_mtx);
    if (!g_handle) return -1.0f;
    float v = 0.0f;
    return xr_device_provider_get_film_mode(g_handle, &v) == VITURE_GLASSES_SUCCESS ? v : -1.0f;
}

BRIDGE(jint, setFilm)(JNIEnv*, jobject, jfloat voltage) {
    std::lock_guard<std::mutex> lk(g_mtx);
    return g_handle ? xr_device_provider_set_film_mode(g_handle, voltage) : VITURE_GLASSES_ERROR_INVALID_PARAM;
}

BRIDGE(jint, getWearStatus)(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lk(g_mtx);
    if (!g_handle) return VITURE_GLASSES_ERROR_INVALID_PARAM;
    uint8_t w = 0;
    int r = xr_device_provider_get_wear_status(g_handle, &w);
    return r == VITURE_GLASSES_SUCCESS ? (int)w : r;
}

// ---- native DoF (Beast) ----------------------------------------------------

BRIDGE(jint, nativeGetMode)(JNIEnv*, jobject) { return with_handle(xr_device_provider_native_get_mode); }
BRIDGE(jint, nativeGetDof)(JNIEnv*, jobject) { return with_handle(xr_device_provider_native_get_dof); }
BRIDGE(jint, nativeGetDisplayMode)(JNIEnv*, jobject) { return with_handle(xr_device_provider_native_get_display_mode); }
BRIDGE(jint, nativeGetDisplaySize)(JNIEnv*, jobject) { return with_handle(xr_device_provider_native_get_display_size); }
BRIDGE(jint, nativeGetDisplayDistance)(JNIEnv*, jobject) { return with_handle(xr_device_provider_native_get_display_distance); }
BRIDGE(jint, nativeGetSideMode)(JNIEnv*, jobject) { return with_handle(xr_device_provider_native_get_side_mode); }
BRIDGE(jint, nativeRecenter)(JNIEnv*, jobject) { return with_handle(xr_device_provider_native_recenter_dof); }

#define NATIVE_SETTER(name, fn) \
    BRIDGE(jint, name)(JNIEnv*, jobject, jint v) { \
        std::lock_guard<std::mutex> lk(g_mtx); \
        return g_handle ? fn(g_handle, v) : VITURE_GLASSES_ERROR_INVALID_PARAM; \
    }

NATIVE_SETTER(nativeSetMode, xr_device_provider_native_set_mode)
NATIVE_SETTER(nativeSetDof, xr_device_provider_native_set_dof)
NATIVE_SETTER(nativeSetDisplayMode, xr_device_provider_native_set_display_mode)
NATIVE_SETTER(nativeSetDisplaySize, xr_device_provider_native_set_display_size)
NATIVE_SETTER(nativeSetDisplayDistance, xr_device_provider_native_set_display_distance)
NATIVE_SETTER(nativeSetSideMode, xr_device_provider_native_set_side_mode)
BRIDGE(jint, getDisplayMode)(JNIEnv*, jobject) { return with_handle(xr_device_provider_get_display_mode); }

// ---- host-side IMU -----------------------------------------------------------
// Raw and pose are exclusive. The callbacks are registered once per open; delivery is gated by the
// atomics so a close takes effect immediately even if the SDK still calls for a moment.

BRIDGE(jint, openPoseStream)(JNIEnv*, jobject, jint frequency) {
    std::lock_guard<std::mutex> lk(g_mtx);
    if (!g_handle) return VITURE_GLASSES_ERROR_INVALID_PARAM;
    xr_device_provider_register_imu_pose_callback(g_handle, pose_cb);
    g_pose_enabled = true;
    int r = xr_device_provider_open_imu(g_handle, VITURE_IMU_MODE_POSE, (uint8_t)frequency);
    if (r != VITURE_GLASSES_SUCCESS) g_pose_enabled = false;
    LOGI("open_imu(pose, %d) -> %d", frequency, r);
    return r;
}

BRIDGE(jint, closePoseStream)(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lk(g_mtx);
    g_pose_enabled = false;
    if (!g_handle) return VITURE_GLASSES_ERROR_INVALID_PARAM;
    return xr_device_provider_close_imu(g_handle, VITURE_IMU_MODE_POSE);
}

BRIDGE(jint, openRawStream)(JNIEnv*, jobject, jint frequency) {
    std::lock_guard<std::mutex> lk(g_mtx);
    if (!g_handle) return VITURE_GLASSES_ERROR_INVALID_PARAM;
    xr_device_provider_register_imu_raw_callback(g_handle, raw_cb);
    g_raw_enabled = true;
    int r = xr_device_provider_open_imu(g_handle, VITURE_IMU_MODE_RAW, (uint8_t)frequency);
    if (r != VITURE_GLASSES_SUCCESS) g_raw_enabled = false;
    LOGI("open_imu(raw, %d) -> %d", frequency, r);
    return r;
}

BRIDGE(jint, closeRawStream)(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lk(g_mtx);
    g_raw_enabled = false;
    if (!g_handle) return VITURE_GLASSES_ERROR_INVALID_PARAM;
    return xr_device_provider_close_imu(g_handle, VITURE_IMU_MODE_RAW);
}

}  // extern "C"

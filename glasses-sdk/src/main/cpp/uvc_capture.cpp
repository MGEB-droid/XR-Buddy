// Isochronous UVC capture over usbfs on a file descriptor from Android's UsbDeviceConnection.
// The stream is negotiated in Kotlin (UvcCapture); this only moves packets: it keeps a ring of
// iso URBs in flight, strips the UVC payload headers and hands each complete frame (an MJPEG
// image) to UvcCapture.onNativeFrame. No third-party or proprietary code.
#include <jni.h>
#include <android/log.h>
#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>
#include <poll.h>
#include <errno.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <atomic>
#include <vector>

#define TAG "XrBuddyUvc"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

JavaVM* g_vm = nullptr;
jclass g_class = nullptr;
jmethodID g_onFrame = nullptr;

struct Capture {
    int fd = -1;
    unsigned char endpoint = 0;
    int packetSize = 0;
    int packetsPerUrb = 0;
    std::vector<usbdevfs_urb*> urbs;
    std::atomic<bool> running{false};
    pthread_t thread{};
    std::vector<unsigned char> frame;
    int lastFid = -1;
    bool frameError = false;
    long frames = 0, dropped = 0;
};

usbdevfs_urb* newUrb(Capture* c) {
    size_t size = sizeof(usbdevfs_urb) + sizeof(usbdevfs_iso_packet_desc) * c->packetsPerUrb;
    auto* u = static_cast<usbdevfs_urb*>(calloc(1, size));
    u->type = USBDEVFS_URB_TYPE_ISO;
    u->endpoint = c->endpoint;
    u->flags = USBDEVFS_URB_ISO_ASAP;
    u->buffer_length = c->packetSize * c->packetsPerUrb;
    u->buffer = malloc(u->buffer_length);
    u->number_of_packets = c->packetsPerUrb;
    u->usercontext = c;
    return u;
}

bool submit(Capture* c, usbdevfs_urb* u) {
    u->status = 0;
    u->actual_length = 0;
    u->error_count = 0;
    for (int i = 0; i < c->packetsPerUrb; i++) {
        u->iso_frame_desc[i].length = c->packetSize;
        u->iso_frame_desc[i].actual_length = 0;
        u->iso_frame_desc[i].status = 0;
    }
    if (ioctl(c->fd, USBDEVFS_SUBMITURB, u) < 0) {
        LOGE("submit failed: %s", strerror(errno));
        return false;
    }
    return true;
}

void deliver(JNIEnv* env, Capture* c, jlong handle) {
    bool jpeg = c->frame.size() > 4 && c->frame[0] == 0xFF && c->frame[1] == 0xD8;
    if (jpeg && !c->frameError) {
        jbyteArray arr = env->NewByteArray((jsize) c->frame.size());
        env->SetByteArrayRegion(arr, 0, (jsize) c->frame.size(), reinterpret_cast<const jbyte*>(c->frame.data()));
        env->CallStaticVoidMethod(g_class, g_onFrame, handle, arr);
        env->DeleteLocalRef(arr);
        c->frames++;
    } else if (!c->frame.empty()) {
        c->dropped++;
    }
    c->frame.clear();
    c->frameError = false;
}

void onPacket(JNIEnv* env, Capture* c, jlong handle, const unsigned char* d, int len) {
    if (len < 2) return;
    int hlen = d[0];
    if (hlen < 2 || hlen > len) return;
    int info = d[1];
    int fid = info & 0x01;
    bool eof = info & 0x02;
    if (info & 0x40) c->frameError = true;
    // A new frame id without an end-of-frame: the previous frame ended (or was cut short).
    if (c->lastFid >= 0 && fid != c->lastFid && !c->frame.empty()) deliver(env, c, handle);
    c->lastFid = fid;
    if (len > hlen) c->frame.insert(c->frame.end(), d + hlen, d + len);
    if (eof) deliver(env, c, handle);
}

void* loop(void* arg) {
    auto* c = static_cast<Capture*>(arg);
    auto handle = reinterpret_cast<jlong>(c);
    JNIEnv* env = nullptr;
    g_vm->AttachCurrentThread(&env, nullptr);
    c->frame.reserve(1 << 20);
    for (auto* u : c->urbs) if (!submit(c, u)) c->running = false;
    while (c->running) {
        pollfd p{c->fd, POLLOUT, 0};
        if (poll(&p, 1, 100) <= 0) continue;
        while (c->running) {
            usbdevfs_urb* u = nullptr;
            if (ioctl(c->fd, USBDEVFS_REAPURBNDELAY, &u) < 0) {
                if (errno != EAGAIN) { LOGE("reap failed: %s", strerror(errno)); c->running = false; }
                break;
            }
            if (u->status == 0) {
                auto* base = static_cast<unsigned char*>(u->buffer);
                for (int i = 0; i < u->number_of_packets; i++) {
                    auto& pk = u->iso_frame_desc[i];
                    if (pk.status == 0 && pk.actual_length > 0)
                        onPacket(env, c, handle, base + i * c->packetSize, (int) pk.actual_length);
                }
            } else if (u->status != -ENOENT && u->status != -ECONNRESET) {
                LOGE("urb status %d", u->status);
                if (u->status == -ENODEV || u->status == -ESHUTDOWN) { c->running = false; break; }
            }
            if (c->running && !submit(c, u)) c->running = false;
        }
    }
    // Cancel everything still in flight and collect it before the buffers are freed.
    for (auto* u : c->urbs) ioctl(c->fd, USBDEVFS_DISCARDURB, u);
    for (size_t left = c->urbs.size(), tries = 0; left > 0 && tries < 50; tries++) {
        usbdevfs_urb* u = nullptr;
        if (ioctl(c->fd, USBDEVFS_REAPURBNDELAY, &u) == 0) { left--; continue; }
        pollfd p{c->fd, POLLOUT, 0};
        poll(&p, 1, 20);
    }
    LOGI("capture stopped: %ld frames, %ld dropped", c->frames, c->dropped);
    g_vm->DetachCurrentThread();
    return nullptr;
}

}  // namespace

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
    g_vm = vm;
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass cls = env->FindClass("dev/nargarnd/xrbuddy/glasses/UvcCapture");
    if (!cls) return JNI_ERR;
    g_class = static_cast<jclass>(env->NewGlobalRef(cls));
    g_onFrame = env->GetStaticMethodID(g_class, "onNativeFrame", "(J[B)V");
    return g_onFrame ? JNI_VERSION_1_6 : JNI_ERR;
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_nargarnd_xrbuddy_glasses_UvcCapture_nativeStart(JNIEnv*, jclass, jint fd, jint endpoint,
                                                        jint packetSize, jint packetsPerUrb, jint urbCount) {
    auto* c = new Capture();
    c->fd = fd;
    c->endpoint = (unsigned char) endpoint;
    c->packetSize = packetSize;
    c->packetsPerUrb = packetsPerUrb;
    for (int i = 0; i < urbCount; i++) c->urbs.push_back(newUrb(c));
    c->running = true;
    if (pthread_create(&c->thread, nullptr, loop, c) != 0) {
        c->running = false;
        for (auto* u : c->urbs) { free(u->buffer); free(u); }
        delete c;
        return 0;
    }
    LOGI("capture started: ep 0x%02x, %d x %d-byte packets x %d urbs", endpoint, packetsPerUrb, packetSize, urbCount);
    return reinterpret_cast<jlong>(c);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_nargarnd_xrbuddy_glasses_UvcCapture_nativeStop(JNIEnv*, jclass, jlong handle) {
    auto* c = reinterpret_cast<Capture*>(handle);
    if (!c) return;
    c->running = false;
    pthread_join(c->thread, nullptr);
    for (auto* u : c->urbs) { free(u->buffer); free(u); }
    delete c;
}

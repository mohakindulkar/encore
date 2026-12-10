// Encore's USB audio driver.
//
// Talks to a USB Audio Class 1/2 DAC directly through usbfs (the file descriptor Android's
// UsbDeviceConnection gives us), the same way UAPP and HiBy Music do: the kernel's audio driver is
// detached, and isochronous packets go out straight from our ring buffer. Android's mixer, resampler
// and volume never see the samples.
//
// One reaper thread keeps NURB data transfers in flight. Each completed transfer is refilled from the
// ring and resubmitted. Packet sizes follow the DAC's feedback endpoint (asynchronous DACs) so the
// host sends exactly as many frames as the DAC's own clock consumes.

#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>
#include <sys/resource.h>
#include <unistd.h>
#include <pthread.h>
#include <errno.h>
#include <string.h>
#include <stdlib.h>
#include <stdint.h>
#include <android/log.h>

#define TAG "EncoreUsb"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

#ifndef USBDEVFS_GET_SPEED
#define USBDEVFS_GET_SPEED _IO('U', 31)
#endif

#define NURB 10
#define NFB 3
#define MAXPKT 128

typedef struct {
    struct usbdevfs_urb *urb;
    uint8_t *buf;
    int frames;   // ring frames carried (silence padding not counted)
    uint32_t gen; // flush generation the frames belong to
    int fb;
    int inflight;
} Xfer;

typedef struct {
    int fd;
    int ep, fbEp;
    int maxPacket, fbMaxPacket;
    int pkts;          // packets per data transfer
    int frameBytes;
    uint32_t nominal;  // Q16.16 frames per packet
    volatile uint32_t freq;
    int shift, shiftKnown;
    uint64_t acc;

    uint8_t *ring;
    size_t cap, rd, count;
    pthread_mutex_t mu;
    int paused;
    uint32_t gen;
    int64_t played;

    volatile int running;
    volatile int error;
    int inflight;
    pthread_t thread;
    int threadStarted;
    Xfer x[NURB + NFB];
    int nx;
} Stream;

static Xfer *xfer_new(Xfer *x, int packets, int bufBytes) {
    size_t sz = sizeof(struct usbdevfs_urb) + packets * sizeof(struct usbdevfs_iso_packet_desc);
    x->urb = calloc(1, sz);
    x->buf = calloc(1, bufBytes > 0 ? bufBytes : 1);
    return (x->urb && x->buf) ? x : NULL;
}

static void fill(Stream *s, Xfer *x) {
    struct usbdevfs_urb *u = x->urb;
    int off = 0, frames = 0;
    int maxBytes = s->maxPacket - s->maxPacket % s->frameBytes;
    pthread_mutex_lock(&s->mu);
    uint32_t f = s->freq;
    for (int p = 0; p < s->pkts; p++) {
        s->acc += f;
        int n = (int) (s->acc >> 16);
        s->acc -= (uint64_t) n << 16;
        int bytes = n * s->frameBytes;
        if (bytes > maxBytes) bytes = maxBytes;
        int got = 0;
        if (!s->paused && s->count > 0) {
            size_t avail = s->count;
            got = (size_t) bytes < avail ? bytes : (int) avail;
            int first = (int) (s->cap - s->rd);
            if (first > got) first = got;
            memcpy(x->buf + off, s->ring + s->rd, first);
            if (got > first) memcpy(x->buf + off + first, s->ring, got - first);
            s->rd = (s->rd + got) % s->cap;
            s->count -= got;
        }
        if (got < bytes) memset(x->buf + off + got, 0, bytes - got);
        frames += got / s->frameBytes;
        u->iso_frame_desc[p].length = bytes;
        u->iso_frame_desc[p].actual_length = 0;
        u->iso_frame_desc[p].status = 0;
        off += bytes;
    }
    x->frames = frames;
    x->gen = s->gen;
    pthread_mutex_unlock(&s->mu);
    memset(u, 0, sizeof(*u));
    u->type = USBDEVFS_URB_TYPE_ISO;
    u->endpoint = (unsigned char) s->ep;
    u->flags = USBDEVFS_URB_ISO_ASAP;
    u->buffer = x->buf;
    u->buffer_length = off;
    u->number_of_packets = s->pkts;
    u->usercontext = x;
}

static void prep_fb(Stream *s, Xfer *x) {
    struct usbdevfs_urb *u = x->urb;
    memset(u, 0, sizeof(*u));
    u->type = USBDEVFS_URB_TYPE_ISO;
    u->endpoint = (unsigned char) s->fbEp;
    u->flags = USBDEVFS_URB_ISO_ASAP;
    u->buffer = x->buf;
    u->buffer_length = s->fbMaxPacket;
    u->number_of_packets = 1;
    u->iso_frame_desc[0].length = s->fbMaxPacket;
    u->iso_frame_desc[0].actual_length = 0;
    u->iso_frame_desc[0].status = 0;
    u->usercontext = x;
}

// Feedback is "frames per (micro)frame" in 10.14 (full speed, 3 bytes) or 16.16 (high speed,
// 4 bytes), and DACs disagree about units. Like Linux, find the shift that lands it near the nominal
// rate once, then trust it.
static void parse_fb(Stream *s, Xfer *x) {
    int len = x->urb->iso_frame_desc[0].actual_length;
    if (len < 3 || x->urb->iso_frame_desc[0].status != 0) return;
    uint8_t *b = x->buf;
    uint32_t raw = b[0] | (b[1] << 8) | (b[2] << 16) | (len >= 4 ? ((uint32_t) b[3] << 24) : 0);
    if (raw == 0) return;
    if (!s->shiftKnown) {
        int best = 0;
        uint64_t bestDiff = UINT64_MAX;
        for (int sh = -8; sh <= 8; sh++) {
            uint64_t v = sh >= 0 ? ((uint64_t) raw << sh) : ((uint64_t) raw >> -sh);
            uint64_t d = v > s->nominal ? v - s->nominal : s->nominal - v;
            if (d < bestDiff) { bestDiff = d; best = sh; }
        }
        if (bestDiff > s->nominal / 8) return;
        s->shift = best;
        s->shiftKnown = 1;
        LOGI("feedback: raw=%u len=%d shift=%d nominal=%u", raw, len, best, s->nominal);
    }
    uint64_t v = s->shift >= 0 ? ((uint64_t) raw << s->shift) : ((uint64_t) raw >> -s->shift);
    uint32_t lo = s->nominal - s->nominal / 16, hi = s->nominal + s->nominal / 16;
    if (v < lo || v > hi) return;
    s->freq = (uint32_t) v;
}

static void discard_all(Stream *s) {
    for (int i = 0; i < s->nx; i++) {
        if (s->x[i].inflight) ioctl(s->fd, USBDEVFS_DISCARDURB, s->x[i].urb);
    }
}

static int submit(Stream *s, Xfer *x) {
    if (ioctl(s->fd, USBDEVFS_SUBMITURB, x->urb) == 0) {
        x->inflight = 1;
        s->inflight++;
        return 0;
    }
    return -errno;
}

static void *run(void *arg) {
    Stream *s = arg;
    setpriority(PRIO_PROCESS, 0, -19); // like THREAD_PRIORITY_URGENT_AUDIO; ignored if not allowed
    for (int i = 0; i < s->nx && s->running; i++) {
        Xfer *x = &s->x[i];
        if (x->fb) prep_fb(s, x); else fill(s, x);
        int r = submit(s, x);
        if (r < 0) {
            LOGW("submit failed at start: %d", r);
            s->error = -r;
            s->running = 0;
            discard_all(s);
        }
    }
    while (s->inflight > 0) {
        struct usbdevfs_urb *u = NULL;
        if (ioctl(s->fd, USBDEVFS_REAPURB, &u) < 0) {
            if (errno == EINTR) continue;
            LOGW("reap failed: %d", errno);
            if (s->running) s->error = errno;
            s->running = 0;
            break;
        }
        Xfer *x = u->usercontext;
        x->inflight = 0;
        s->inflight--;
        if (x->fb) {
            if (u->status == 0) parse_fb(s, x);
        } else {
            pthread_mutex_lock(&s->mu);
            if (x->gen == s->gen) s->played += x->frames;
            pthread_mutex_unlock(&s->mu);
        }
        if (!s->running) continue;
        if (u->status == -ENODEV || u->status == -ESHUTDOWN || u->status == -EPROTO) {
            LOGW("transfer status %d: stopping", u->status);
            s->error = -u->status;
            s->running = 0;
            discard_all(s);
            continue;
        }
        if (x->fb) prep_fb(s, x); else fill(s, x);
        int r = submit(s, x);
        if (r < 0) {
            LOGW("resubmit failed: %d", r);
            s->error = -r;
            s->running = 0;
            discard_all(s);
        }
    }
    return NULL;
}

static void stream_free(Stream *s) {
    for (int i = 0; i < s->nx; i++) { free(s->x[i].urb); free(s->x[i].buf); }
    free(s->ring);
    pthread_mutex_destroy(&s->mu);
    free(s);
}

// ---- JNI ----

JNIEXPORT jint JNICALL
Java_app_encore_audio_UsbNative_claim(JNIEnv *env, jclass cls, jint fd, jint iface) {
    struct usbdevfs_disconnect_claim dc;
    memset(&dc, 0, sizeof(dc));
    dc.interface = (unsigned int) iface;
    dc.flags = 0;
    if (ioctl(fd, USBDEVFS_DISCONNECT_CLAIM, &dc) == 0) return 0;
    // Older kernels: detach the driver, then claim.
    struct usbdevfs_ioctl cmd = {.ifno = iface, .ioctl_code = USBDEVFS_DISCONNECT, .data = NULL};
    ioctl(fd, USBDEVFS_IOCTL, &cmd);
    unsigned int i = (unsigned int) iface;
    if (ioctl(fd, USBDEVFS_CLAIMINTERFACE, &i) == 0) return 0;
    return -errno;
}

JNIEXPORT void JNICALL
Java_app_encore_audio_UsbNative_release(JNIEnv *env, jclass cls, jint fd, jint iface) {
    unsigned int i = (unsigned int) iface;
    ioctl(fd, USBDEVFS_RELEASEINTERFACE, &i);
    // Hand the interface back to the kernel's audio driver so Android can use the DAC again.
    struct usbdevfs_ioctl cmd = {.ifno = iface, .ioctl_code = USBDEVFS_CONNECT, .data = NULL};
    ioctl(fd, USBDEVFS_IOCTL, &cmd);
}

JNIEXPORT jint JNICALL
Java_app_encore_audio_UsbNative_setAlt(JNIEnv *env, jclass cls, jint fd, jint iface, jint alt) {
    struct usbdevfs_setinterface si = {.interface = (unsigned int) iface, .altsetting = (unsigned int) alt};
    return ioctl(fd, USBDEVFS_SETINTERFACE, &si) == 0 ? 0 : -errno;
}

JNIEXPORT jint JNICALL
Java_app_encore_audio_UsbNative_speed(JNIEnv *env, jclass cls, jint fd) {
    int r = ioctl(fd, USBDEVFS_GET_SPEED);
    return r < 0 ? -errno : r;
}

JNIEXPORT jlong JNICALL
Java_app_encore_audio_UsbNative_start(JNIEnv *env, jclass cls, jint fd, jint ep, jint maxPacket,
                                      jint packetsPerSec, jint rate, jint frameBytes,
                                      jint fbEp, jint fbMaxPacket, jint ringBytes) {
    Stream *s = calloc(1, sizeof(Stream));
    if (!s) return 0;
    pthread_mutex_init(&s->mu, NULL);
    s->fd = fd;
    s->ep = ep;
    s->maxPacket = maxPacket;
    s->frameBytes = frameBytes;
    s->fbEp = fbEp;
    s->fbMaxPacket = fbMaxPacket < 3 ? 4 : fbMaxPacket;
    s->nominal = (uint32_t) (((uint64_t) rate << 16) / (uint64_t) packetsPerSec);
    s->freq = s->nominal;
    // ~5 ms per transfer, 10 in flight.
    int pkts = packetsPerSec / 200;
    if (pkts < 1) pkts = 1;
    if (pkts > MAXPKT) pkts = MAXPKT;
    s->pkts = pkts;
    s->cap = (size_t) (ringBytes - ringBytes % frameBytes);
    s->ring = malloc(s->cap);
    if (!s->ring) { stream_free(s); return 0; }

    int n = 0;
    for (int i = 0; i < NURB; i++, n++) {
        if (!xfer_new(&s->x[n], pkts, pkts * maxPacket)) { s->nx = n + 1; stream_free(s); return 0; }
    }
    if (fbEp > 0) {
        for (int i = 0; i < NFB; i++, n++) {
            if (!xfer_new(&s->x[n], 1, s->fbMaxPacket)) { s->nx = n + 1; stream_free(s); return 0; }
            s->x[n].fb = 1;
        }
    }
    s->nx = n;
    s->paused = 1;
    s->running = 1;
    if (pthread_create(&s->thread, NULL, run, s) != 0) { stream_free(s); return 0; }
    s->threadStarted = 1;
    LOGI("stream: ep=%02x max=%d pps=%d rate=%d fb=%02x pkts=%d", ep, maxPacket, packetsPerSec, rate, fbEp, pkts);
    return (jlong) (intptr_t) s;
}

JNIEXPORT jint JNICALL
Java_app_encore_audio_UsbNative_write(JNIEnv *env, jclass cls, jlong h, jobject buf, jint off, jint len) {
    Stream *s = (Stream *) (intptr_t) h;
    if (!s) return -1;
    if (s->error || !s->running) return -1;
    uint8_t *src = (*env)->GetDirectBufferAddress(env, buf);
    if (!src) return -1;
    pthread_mutex_lock(&s->mu);
    size_t free_ = s->cap - s->count;
    size_t n = (size_t) len < free_ ? (size_t) len : free_;
    n -= n % s->frameBytes;
    size_t wr = (s->rd + s->count) % s->cap;
    size_t first = s->cap - wr;
    if (first > n) first = n;
    memcpy(s->ring + wr, src + off, first);
    if (n > first) memcpy(s->ring, src + off + first, n - first);
    s->count += n;
    pthread_mutex_unlock(&s->mu);
    return (jint) n;
}

JNIEXPORT void JNICALL
Java_app_encore_audio_UsbNative_pause(JNIEnv *env, jclass cls, jlong h, jboolean p) {
    Stream *s = (Stream *) (intptr_t) h;
    if (!s) return;
    pthread_mutex_lock(&s->mu);
    s->paused = p ? 1 : 0;
    pthread_mutex_unlock(&s->mu);
}

JNIEXPORT void JNICALL
Java_app_encore_audio_UsbNative_flush(JNIEnv *env, jclass cls, jlong h) {
    Stream *s = (Stream *) (intptr_t) h;
    if (!s) return;
    pthread_mutex_lock(&s->mu);
    s->rd = 0;
    s->count = 0;
    s->played = 0;
    s->gen++;
    pthread_mutex_unlock(&s->mu);
}

JNIEXPORT jlong JNICALL
Java_app_encore_audio_UsbNative_played(JNIEnv *env, jclass cls, jlong h) {
    Stream *s = (Stream *) (intptr_t) h;
    if (!s) return 0;
    pthread_mutex_lock(&s->mu);
    int64_t p = s->played;
    pthread_mutex_unlock(&s->mu);
    return p;
}

JNIEXPORT jint JNICALL
Java_app_encore_audio_UsbNative_error(JNIEnv *env, jclass cls, jlong h) {
    Stream *s = (Stream *) (intptr_t) h;
    return s ? s->error : 0;
}

/** Current feedback-adjusted rate in frames per second, times 1000 (for the signal path display). */
JNIEXPORT jlong JNICALL
Java_app_encore_audio_UsbNative_feedbackMilliHz(JNIEnv *env, jclass cls, jlong h, jint packetsPerSec) {
    Stream *s = (Stream *) (intptr_t) h;
    if (!s || !s->shiftKnown) return 0;
    return (jlong) (((uint64_t) s->freq * (uint64_t) packetsPerSec * 1000) >> 16);
}

JNIEXPORT void JNICALL
Java_app_encore_audio_UsbNative_stop(JNIEnv *env, jclass cls, jlong h) {
    Stream *s = (Stream *) (intptr_t) h;
    if (!s) return;
    s->running = 0;
    discard_all(s);
    if (s->threadStarted) pthread_join(s->thread, NULL);
    stream_free(s);
}

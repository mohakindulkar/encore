// Host test for usbaudio.c: a fake usbfs "kernel" completes the driver's isochronous transfers,
// records every byte sent to the "DAC", and answers the feedback endpoint. Checks that the audio
// arrives intact and in order, packet sizes follow the feedback rate, and pause, flush, unplug and
// stop behave.
//
//   ./run_usb_sim.sh
#define _GNU_SOURCE
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#include <errno.h>
#include <pthread.h>
#include <unistd.h>
#include <stdarg.h>
#include <linux/usbdevice_fs.h>

static int mock_ioctl(int fd, unsigned long req, ...);
#define ioctl mock_ioctl
#include "../../main/cpp/usbaudio.c"
#undef ioctl

// ---- fake kernel ----
#define QN 64
static struct usbdevfs_urb *q[QN];
static int qn = 0;
static pthread_mutex_t km = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t kc = PTHREAD_COND_INITIALIZER;
static uint8_t *cap; static size_t capLen = 0, capMax = 0;
static long packets = 0, framesSent = 0;
static uint32_t fbRaw = 0; static int fbLen = 4;
static int failAfter = -1; static long completions = 0;
static int frameBytesG = 8;

static int mock_ioctl(int fd, unsigned long req, ...) {
    va_list ap; va_start(ap, req); void *arg = va_arg(ap, void *); va_end(ap);
    if (req == USBDEVFS_SUBMITURB) {
        pthread_mutex_lock(&km);
        if (qn >= QN) { pthread_mutex_unlock(&km); errno = ENOMEM; return -1; }
        struct usbdevfs_urb *u = arg; u->status = 0;
        q[qn++] = u;
        pthread_cond_signal(&kc);
        pthread_mutex_unlock(&km);
        return 0;
    }
    if (req == USBDEVFS_DISCARDURB) {
        pthread_mutex_lock(&km);
        for (int i = 0; i < qn; i++) if (q[i] == arg) { q[i]->status = -ENOENT; pthread_cond_signal(&kc); pthread_mutex_unlock(&km); return 0; }
        pthread_mutex_unlock(&km);
        errno = EINVAL; return -1;
    }
    if (req == USBDEVFS_REAPURB) {
        pthread_mutex_lock(&km);
        while (qn == 0) pthread_cond_wait(&kc, &km);
        struct usbdevfs_urb *u = q[0];
        memmove(q, q + 1, (qn - 1) * sizeof(q[0])); qn--;
        pthread_mutex_unlock(&km);
        if (u->status == 0) usleep(u->endpoint & 0x80 ? 50 : 300); // "bus time"
        completions++;
        if (failAfter >= 0 && completions > failAfter && u->status == 0) u->status = -ENODEV;
        if (u->status == 0) {
            if (u->endpoint & 0x80) {
                memcpy(u->buffer, &fbRaw, fbLen < u->buffer_length ? fbLen : u->buffer_length);
                u->iso_frame_desc[0].actual_length = fbLen;
                u->iso_frame_desc[0].status = 0;
            } else {
                size_t off = 0;
                for (int p = 0; p < u->number_of_packets; p++) {
                    int l = u->iso_frame_desc[p].length;
                    if (l % frameBytesG) { fprintf(stderr, "FAIL: packet not whole frames (%d)\n", l); exit(1); }
                    if (capLen + l <= capMax) { memcpy(cap + capLen, (uint8_t *) u->buffer + off, l); capLen += l; }
                    off += l; packets++; framesSent += l / frameBytesG;
                    u->iso_frame_desc[p].actual_length = l;
                }
                if ((int) off != u->buffer_length) { fprintf(stderr, "FAIL: buffer_length mismatch\n"); exit(1); }
            }
        }
        *(struct usbdevfs_urb **) arg = u;
        return 0;
    }
    errno = ENOTTY; return -1;
}

// ---- fake JNIEnv (only GetDirectBufferAddress is used) ----
static void *gdba(JNIEnv *env, jobject buf) { return (void *) buf; }
static struct JNINativeInterface_ fns;
static JNIEnv envObj; static JNIEnv *env = &envObj;

static int fails = 0;
#define CHECK(c, ...) do { if (!(c)) { fprintf(stderr, "FAIL: " __VA_ARGS__); fprintf(stderr, "\n"); fails++; } else { printf("ok: " __VA_ARGS__); printf("\n"); } } while (0)

static void reset_kernel(void) { capLen = 0; packets = 0; framesSent = 0; completions = 0; failAfter = -1; }

int main(void) {
    setvbuf(stdout, NULL, _IOLBF, 0);
    memset(&fns, 0, sizeof(fns)); fns.GetDirectBufferAddress = gdba; envObj = &fns;
    capMax = 64 << 20; cap = malloc(capMax);

    // High-speed UAC2 DAC, 44.1 kHz, 2ch x 4-byte slots, async with feedback reporting 44.1005 kHz.
    const int rate = 44100, pps = 8000, fb = 8;
    double fbHz = 44100.5;
    fbRaw = (uint32_t) (fbHz / pps * 65536.0); fbLen = 4;
    jlong h = Java_app_encore_audio_UsbNative_start(env, NULL, 3, 0x01, 72, pps, rate, fb, 0x81, 4, rate * fb * 2 / 5);
    CHECK(h != 0, "stream started");

    // Write 3 s of numbered frames (never zero), unpause, wait until heard.
    const int total = rate * 3;
    int32_t *pcm = malloc((size_t) total * fb);
    for (int i = 0; i < total; i++) { pcm[i * 2] = i + 1; pcm[i * 2 + 1] = -(i + 1); }
    Java_app_encore_audio_UsbNative_pause(env, NULL, h, 0);
    size_t off = 0, bytes = (size_t) total * fb;
    while (off < bytes) {
        int k = Java_app_encore_audio_UsbNative_write(env, NULL, h, (jobject) pcm, (jint) off, (jint) (bytes - off > 7777 ? 7777 : bytes - off));
        if (k < 0) { CHECK(0, "write failed"); break; }
        if (k == 0) usleep(2000);
        off += k;
    }
    for (int w = 0; w < 400 && Java_app_encore_audio_UsbNative_played(env, NULL, h) < total; w++) usleep(10000);
    jlong played = Java_app_encore_audio_UsbNative_played(env, NULL, h);
    CHECK(played == total, "played counts every frame (%lld of %d)", (long long) played, total);

    // Audio arrived in order, untouched (silence frames only before/after).
    long next = 1, bad = 0, silent = 0;
    for (size_t p = 0; p + fb <= capLen; p += fb) {
        int32_t l, r; memcpy(&l, cap + p, 4); memcpy(&r, cap + p + 4, 4);
        if (l == 0 && r == 0) { silent++; continue; }
        if (l != next || r != -next) bad++;
        next++;
    }
    CHECK(bad == 0 && next - 1 == total, "all %d frames bit-exact and in order (bad=%ld, silent=%ld)", total, bad, silent);

    // Packet sizes follow the feedback.
    double fpp = (double) framesSent / packets;
    CHECK(fpp > fbHz / pps - 0.01 && fpp < fbHz / pps + 0.01, "frames per packet %.4f follows feedback %.4f", fpp, fbHz / pps);

    // Pause: silence goes out, nothing from the ring.
    Java_app_encore_audio_UsbNative_pause(env, NULL, h, 1);
    Java_app_encore_audio_UsbNative_write(env, NULL, h, (jobject) pcm, 0, 8000);
    jlong before = Java_app_encore_audio_UsbNative_played(env, NULL, h);
    usleep(100000);
    CHECK(Java_app_encore_audio_UsbNative_played(env, NULL, h) == before, "paused stream doesn't consume");

    // Flush: counters reset, buffered data dropped.
    Java_app_encore_audio_UsbNative_flush(env, NULL, h);
    Java_app_encore_audio_UsbNative_pause(env, NULL, h, 0);
    usleep(100000);
    CHECK(Java_app_encore_audio_UsbNative_played(env, NULL, h) == 0, "flush drops buffered audio and resets position");

    // Unplug: transfers fail with ENODEV → error, writes refused.
    failAfter = completions + 5;
    usleep(100000);
    CHECK(Java_app_encore_audio_UsbNative_error(env, NULL, h) == ENODEV, "unplug reported (error=%d)", Java_app_encore_audio_UsbNative_error(env, NULL, h));
    CHECK(Java_app_encore_audio_UsbNative_write(env, NULL, h, (jobject) pcm, 0, 800) < 0, "writes refused after unplug");
    Java_app_encore_audio_UsbNative_stop(env, NULL, h);
    CHECK(1, "stop after unplug returns");

    // Full-speed UAC1 DAC: 3-byte 10.14 feedback, 1 packet/ms, 16-bit stereo, stop while running.
    reset_kernel(); frameBytesG = 4;
    fbHz = 47999.0; fbRaw = (uint32_t) (fbHz / 1000.0 * 16384.0); fbLen = 3;
    h = Java_app_encore_audio_UsbNative_start(env, NULL, 3, 0x02, 200, 1000, 48000, 4, 0x82, 3, 48000 * 4 / 2);
    Java_app_encore_audio_UsbNative_pause(env, NULL, h, 0);
    int16_t *p16 = calloc(48000 * 2, 2);
    for (int i = 0; i < 48000; i++) { p16[i * 2] = (int16_t) (i % 30000 + 1); p16[i * 2 + 1] = 7; }
    off = 0; bytes = 48000 * 4;
    while (off < bytes) { int k = Java_app_encore_audio_UsbNative_write(env, NULL, h, (jobject) p16, (jint) off, (jint) (bytes - off)); if (k <= 0) usleep(2000); else off += k; }
    for (int w = 0; w < 400 && Java_app_encore_audio_UsbNative_played(env, NULL, h) < 48000; w++) usleep(10000);
    fpp = (double) framesSent / packets;
    CHECK(Java_app_encore_audio_UsbNative_played(env, NULL, h) == 48000, "UAC1: played all 48000 frames");
    CHECK(fpp > 47.98 && fpp < 48.0, "UAC1: 10.14 feedback understood (%.3f frames/packet)", fpp);
    Java_app_encore_audio_UsbNative_stop(env, NULL, h);
    CHECK(1, "stop while streaming returns");

    // No feedback endpoint (adaptive DAC): nominal rate exactly.
    reset_kernel(); frameBytesG = 6;
    h = Java_app_encore_audio_UsbNative_start(env, NULL, 3, 0x01, 600, 8000, 96000, 6, 0, 0, 96000 * 6 / 2);
    Java_app_encore_audio_UsbNative_pause(env, NULL, h, 0);
    usleep(200000);
    fpp = (double) framesSent / packets;
    CHECK(fpp > 11.999 && fpp < 12.001, "adaptive: nominal 12 frames/packet at 96 kHz (%.4f)", fpp);
    Java_app_encore_audio_UsbNative_stop(env, NULL, h);

    free(pcm); free(p16); free(cap);
    printf(fails ? "\n%d FAILED\n" : "\nALL PASSED\n", fails);
    return fails ? 1 : 0;
}

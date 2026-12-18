/* SPDX-License-Identifier: MIT */
/* Secondary scanout on the DRM file already opened by the game's renderer. */
#include <jni.h>
#include <asm/unistd.h>
#include <drm/drm.h>
#include <fcntl.h>
#include <stdint.h>
#include <sys/mman.h>

#define MAX_OBJECTS 64
#define WIDTH 256
#define HEIGHT 192

static long sys(long nr, long a, long b, long c, long d, long e, long f)
{
    register long x0 __asm__("x0") = a;
    register long x1 __asm__("x1") = b;
    register long x2 __asm__("x2") = c;
    register long x3 __asm__("x3") = d;
    register long x4 __asm__("x4") = e;
    register long x5 __asm__("x5") = f;
    register long x8 __asm__("x8") = nr;
    __asm__ volatile ("svc 0" : "+r"(x0) : "r"(x1), "r"(x2), "r"(x3), "r"(x4),
                      "r"(x5), "r"(x8) : "memory", "cc");
    return x0;
}

static int ioctl_drm(int fd, unsigned long op, void *data)
{
    return (int)sys(__NR_ioctl, fd, op, (long)data, 0, 0, 0);
}

struct buffer {
    struct drm_mode_create_dumb dumb;
    uint32_t fb;
    uint32_t *pixels;
};
static struct {
    struct buffer back;
    struct drm_mode_crtc output;
    int active;
    int fd;
    struct drm_mode_crtc saved;
    struct drm_mode_create_dumb dumb;
    uint32_t connector, restore_connector, fb;
    uint32_t *pixels;
    int rotation;
    unsigned src_w, src_h;
    int src_flip;
    unsigned x_index[2048], y_index[2048];
} screen = {.fd = -1};

void *memset(void *dst, int value, unsigned long size)
{
    unsigned char *p = dst;
    for (unsigned long i = 0; i < size; ++i)
        p[i] = (unsigned char)value;
    return dst;
}

void *memcpy(void *dst, const void *src, unsigned long size)
{
    unsigned char *p = dst;
    const unsigned char *q = src;
    for (unsigned long i = 0; i < size; ++i)
        p[i] = q[i];
    return dst;
}

static int encoder(int fd, uint32_t id, struct drm_mode_get_encoder *enc)
{
    *enc = (struct drm_mode_get_encoder){.encoder_id = id};
    return id && ioctl_drm(fd, DRM_IOCTL_MODE_GETENCODER, enc) == 0;
}

static int connector(int fd, uint32_t id, struct drm_mode_get_connector *con)
{
    *con = (struct drm_mode_get_connector){.connector_id = id};
    return ioctl_drm(fd, DRM_IOCTL_MODE_GETCONNECTOR, con) == 0;
}

static int select_screen(int fd, int type, int index, struct drm_mode_crtc *crtc)
{
    struct drm_mode_card_res res = {0};
    uint32_t connectors[MAX_OBJECTS], crtcs[MAX_OBJECTS];
    if (ioctl_drm(fd, DRM_IOCTL_MODE_GETRESOURCES, &res) ||
        res.count_connectors != 2 || !res.count_crtcs || res.count_crtcs > 32)
        return 0;
    res.connector_id_ptr = (uintptr_t)connectors;
    res.crtc_id_ptr = (uintptr_t)crtcs;
    res.count_fbs = res.count_encoders = 0;
    uint32_t count = res.count_crtcs;
    if (ioctl_drm(fd, DRM_IOCTL_MODE_GETRESOURCES, &res) ||
        res.count_connectors != 2 || res.count_crtcs > count)
        return 0;

    uint32_t used = 0;
    struct drm_mode_get_connector target;
    uint32_t target_id = 0;
    for (unsigned i = 0; i < res.count_connectors; ++i) {
        struct drm_mode_get_connector con;
        struct drm_mode_get_encoder enc;
        if (!connector(fd, connectors[i], &con) || con.connection != 1)
            return 0;
        if (con.connector_type == (uint32_t)type && con.connector_type_id == (uint32_t)index) {
            target = con;
            target_id = con.connector_id;
        } else {
            if (!encoder(fd, con.encoder_id, &enc) || !enc.crtc_id)
                return 0; /* wait until the game has established the primary scanout */
            used = enc.crtc_id;
        }
    }
    if (!target_id || !used || !target.count_modes || target.count_modes > MAX_OBJECTS ||
        !target.count_encoders || target.count_encoders > MAX_OBJECTS)
        return 0;

    struct drm_mode_modeinfo modes[MAX_OBJECTS];
    uint32_t encoders[MAX_OBJECTS];
    unsigned mode_count = target.count_modes, enc_count = target.count_encoders;
    target.modes_ptr = (uintptr_t)modes;
    target.encoders_ptr = (uintptr_t)encoders;
    target.count_props = 0;
    if (ioctl_drm(fd, DRM_IOCTL_MODE_GETCONNECTOR, &target) ||
        target.connection != 1 || !target.count_modes || target.count_modes > mode_count ||
        target.count_encoders > enc_count)
        return 0;

    struct drm_mode_get_encoder current;
    uint32_t active = encoder(fd, target.encoder_id, &current) ? current.crtc_id : 0;
    if (active == used)
        return 0;
    uint32_t allowed = 0;
    for (unsigned i = 0; i < target.count_encoders; ++i) {
        struct drm_mode_get_encoder enc;
        if (encoder(fd, encoders[i], &enc))
            allowed |= enc.possible_crtcs;
    }
    for (unsigned i = 0; i < res.count_crtcs; ++i) {
        if (crtcs[i] == used || (active && crtcs[i] != active) ||
            !(allowed & (UINT32_C(1) << i)))
            continue;
        *crtc = (struct drm_mode_crtc){.crtc_id = crtcs[i]};
        if (ioctl_drm(fd, DRM_IOCTL_MODE_GETCRTC, crtc) || (!active && crtc->mode_valid))
            continue;

        screen.saved = *crtc;
        screen.restore_connector = active && crtc->mode_valid ? target_id : 0;
        if (!crtc->mode_valid) {
            unsigned preferred = 0;
            for (unsigned n = 0; n < target.count_modes; ++n) {
                if (modes[n].type & DRM_MODE_TYPE_PREFERRED) {
                    preferred = n;
                    break;
                }
            }
            crtc->mode = modes[preferred];
        }
        crtc->mode_valid = 1;
        crtc->count_connectors = 1;
        crtc->set_connectors_ptr = (uintptr_t)&screen.connector;
        screen.connector = target_id;
        return 1;
    }
    return 0;
}

static void free_buffer(struct buffer b)
{
    if (b.fb) ioctl_drm(screen.fd, DRM_IOCTL_MODE_RMFB, &b.fb);
    if (b.pixels) sys(__NR_munmap, (long)b.pixels, b.dumb.size, 0, 0, 0, 0);
    if (b.dumb.handle) {
        struct drm_mode_destroy_dumb destroy = {.handle = b.dumb.handle};
        ioctl_drm(screen.fd, DRM_IOCTL_MODE_DESTROY_DUMB, &destroy);
    }
}

static void swap_buffers(void)
{
    struct buffer old = {screen.dumb, screen.fb, screen.pixels};
    screen.dumb = screen.back.dumb;
    screen.fb = screen.back.fb;
    screen.pixels = screen.back.pixels;
    screen.back = old;
}

static void release_screen(void)
{
    if (screen.fd < 0) return;
    struct drm_mode_crtc now = {.crtc_id = screen.saved.crtc_id};
    if (screen.active && !ioctl_drm(screen.fd, DRM_IOCTL_MODE_GETCRTC, &now) && now.fb_id == screen.fb) {
        screen.saved.count_connectors = screen.restore_connector ? 1 : 0;
        screen.saved.set_connectors_ptr = (uintptr_t)&screen.restore_connector;
        ioctl_drm(screen.fd, DRM_IOCTL_MODE_SETCRTC, &screen.saved);
    }
    free_buffer(screen.back);
    free_buffer((struct buffer){screen.dumb, screen.fb, screen.pixels});
    sys(__NR_close, screen.fd, 0, 0, 0, 0, 0);
    screen.active = 0;
    screen.fd = -1;
    screen.back = (struct buffer){0};
    screen.fb = 0;
    screen.pixels = 0;
    screen.dumb = (struct drm_mode_create_dumb){0};
}

static void update_scale(unsigned src_w, unsigned src_h, int flip_y)
{
    if (screen.src_w == src_w && screen.src_h == src_h && screen.src_flip == flip_y)
        return;
    screen.src_w = src_w;
    screen.src_h = src_h;
    screen.src_flip = flip_y;
    int transposed = screen.rotation == 90 || screen.rotation == 270;
    unsigned sx = transposed ? src_h : src_w;
    unsigned sy = transposed ? src_w : src_h;
    for (unsigned x = 0; x < screen.dumb.width; ++x) {
        unsigned idx = x * sx / screen.dumb.width;
        idx = screen.rotation == 90 || screen.rotation == 180 ? sx - 1 - idx : idx;
        if (transposed && flip_y)
            idx = src_h - 1 - idx;
        screen.x_index[x] = idx;
    }
    for (unsigned y = 0; y < screen.dumb.height; ++y) {
        unsigned idx = y * sy / screen.dumb.height;
        idx = screen.rotation == 180 || screen.rotation == 270 ? sy - 1 - idx : idx;
        if (!transposed && flip_y)
            idx = src_h - 1 - idx;
        screen.y_index[y] = idx;
    }
}

static inline uint32_t swap_rb(uint32_t p)
{
    return 0xff000000u | ((p & 0x000000ffu) << 16) | (p & 0x0000ff00u) | ((p >> 16) & 0x000000ffu);
}

static int allocate_buffer(int fd, struct drm_mode_crtc crtc, struct buffer *b)
{
    b->dumb = (struct drm_mode_create_dumb){
        .width = crtc.mode.hdisplay, .height = crtc.mode.vdisplay, .bpp = 32
    };
    if (b->dumb.width > 2048 || b->dumb.height > 2048 ||
        ioctl_drm(fd, DRM_IOCTL_MODE_CREATE_DUMB, &b->dumb))
        return 0;
    struct drm_mode_fb_cmd fb = {
        .width = b->dumb.width, .height = b->dumb.height,
        .pitch = b->dumb.pitch, .bpp = 32, .depth = 24, .handle = b->dumb.handle
    };
    if (ioctl_drm(fd, DRM_IOCTL_MODE_ADDFB, &fb))
        return 0;
    b->fb = fb.fb_id;
    struct drm_mode_map_dumb map = {.handle = b->dumb.handle};
    if (ioctl_drm(fd, DRM_IOCTL_MODE_MAP_DUMB, &map))
        return 0;
    long address = sys(__NR_mmap, 0, b->dumb.size, PROT_READ | PROT_WRITE,
                       MAP_SHARED, fd, map.offset);
    if (address < 0)
        return 0;
    b->pixels = (void *)address;
    return 1;
}

static int start_scanout(int fd, int type, int index, int rotation)
{
    struct drm_mode_crtc crtc;
    if (!select_screen(fd, type, index, &crtc)) {
        sys(__NR_close, fd, 0, 0, 0, 0, 0);
        return 0;
    }
    screen.fd = fd;
    screen.rotation = rotation;
    screen.src_w = 0;
    screen.src_h = 0;
    screen.src_flip = -1;
    screen.output = crtc;
    screen.output.x = screen.output.y = 0;
    if (!allocate_buffer(fd, crtc, &screen.back)) goto fail;
    swap_buffers();
    if (!allocate_buffer(fd, crtc, &screen.back)) goto fail;
    return 1;
fail:
    release_screen();
    return 0;
}

struct entry {
    uint64_t ino;
    int64_t offset;
    unsigned short length;
    unsigned char type;
    char name[];
};

JNIEXPORT jboolean JNICALL Java_rgds_controls_LowerPanel_open(
    JNIEnv *env, jclass cls, jint type, jint index, jint rotation)
{
    (void)env;
    (void)cls;
    long dir = sys(__NR_openat, AT_FDCWD, (long)"/proc/self/fd", O_DIRECTORY | O_CLOEXEC, 0, 0, 0);
    if (dir < 0)
        return JNI_FALSE;
    _Alignas(8) char entries[2048];
    long size;
    while ((size = sys(__NR_getdents64, dir, (long)entries, sizeof(entries), 0, 0, 0)) > 0) {
        for (long offset = 0; offset < size;) {
            struct entry *e = (void *)(entries + offset);
            offset += e->length;
            int candidate = 0;
            char *name = e->name;
            while (*name >= '0' && *name <= '9' && candidate < 1000000)
                candidate = candidate * 10 + *name++ - '0';
            if (*name || name == e->name)
                continue;
            const char prefix[] = "/dev/dri/card";
            char target[40];
            long length = sys(__NR_readlinkat, dir, (long)e->name, (long)target, sizeof(target), 0, 0);
            if (length < (long)sizeof(prefix))
                continue;
            unsigned n = 0;
            while (prefix[n] && target[n] == prefix[n])
                ++n;
            if (prefix[n])
                continue;
            int fd = (int)sys(__NR_fcntl, candidate, F_DUPFD_CLOEXEC, 3, 0, 0, 0);
            if (fd >= 0 && start_scanout(fd, type, index, rotation)) {
                sys(__NR_close, dir, 0, 0, 0, 0, 0);
                return JNI_TRUE;
            }
        }
    }
    sys(__NR_close, dir, 0, 0, 0, 0, 0);
    return JNI_FALSE;
}

static jboolean present_buffer(JNIEnv *env, jintArray image, unsigned src_w, unsigned src_h,
                               int flip_y, int do_swap_rb)
{
    if (screen.fd < 0 || !src_w || !src_h || src_w > 2048 || src_h > 2048)
        return JNI_FALSE;
    if ((unsigned)(*env)->GetArrayLength(env, image) < src_w * src_h)
        return JNI_FALSE;
    struct drm_mode_crtc now = {.crtc_id = screen.saved.crtc_id};
    if (ioctl_drm(screen.fd, DRM_IOCTL_MODE_GETCRTC, &now) || now.fb_id != (screen.active ? screen.fb : screen.saved.fb_id))
        return JNI_FALSE;
    update_scale(src_w, src_h, flip_y ? 1 : 0);
    const jint *source = (*env)->GetPrimitiveArrayCritical(env, image, 0);
    if (!source)
        return JNI_FALSE;
    int transposed = screen.rotation == 90 || screen.rotation == 270;
    unsigned width = screen.dumb.width;
    unsigned height = screen.dumb.height;
    uint32_t line[2048];
    unsigned prev_y = ~0u;
    for (unsigned y = 0; y < height; ++y) {
        uint32_t *row = (void *)((char *)screen.back.pixels + y * screen.back.dumb.pitch);
        unsigned index = screen.y_index[y];
        if (index != prev_y) {
            prev_y = index;
            if (transposed) {
                if (do_swap_rb) {
                    for (unsigned x = 0; x < width; ++x)
                        line[x] = swap_rb((uint32_t)source[screen.x_index[x] * src_w + index]);
                } else {
                    for (unsigned x = 0; x < width; ++x)
                        line[x] = (uint32_t)source[screen.x_index[x] * src_w + index];
                }
            } else {
                const jint *scan = source + index * src_w;
                if (do_swap_rb) {
                    for (unsigned x = 0; x < width; ++x)
                        line[x] = swap_rb((uint32_t)scan[screen.x_index[x]]);
                } else {
                    for (unsigned x = 0; x < width; ++x)
                        line[x] = (uint32_t)scan[screen.x_index[x]];
                }
            }
        }
        for (unsigned x = 0; x < width; ++x) row[x] = line[x];
    }
    (*env)->ReleasePrimitiveArrayCritical(env, image, (void *)source, JNI_ABORT);
    __asm__ volatile ("dsb sy" ::: "memory");
    if (((volatile uint32_t *)screen.back.pixels)[(height-1)*(screen.back.dumb.pitch/4)+width-1] != line[width-1])
        return JNI_FALSE;
    struct drm_clip_rect clip = {.x1 = 0, .y1 = 0, .x2 = (unsigned short)width, .y2 = (unsigned short)height};
    struct drm_mode_fb_dirty_cmd dirty = {.fb_id = screen.back.fb, .num_clips = 1, .clips_ptr = (uintptr_t)&clip};
    ioctl_drm(screen.fd, DRM_IOCTL_MODE_DIRTYFB, &dirty);
    // Commit only a fully populated buffer. SETCRTC waits for the previous scanout.
    screen.output.fb_id = screen.back.fb;
    if (ioctl_drm(screen.fd, DRM_IOCTL_MODE_SETCRTC, &screen.output)) return JNI_FALSE;
    swap_buffers();
    screen.active = 1;
    if (ioctl_drm(screen.fd, DRM_IOCTL_MODE_GETCRTC, &now) || !now.mode_valid || now.fb_id != screen.fb)
        return JNI_FALSE;
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL Java_rgds_controls_LowerPanel_present(
    JNIEnv *env, jclass cls, jintArray image)
{
    (void)cls;
    return present_buffer(env, image, WIDTH, HEIGHT, 0, 0);
}

JNIEXPORT jboolean JNICALL Java_rgds_controls_LowerPanel_presentScaled(
    JNIEnv *env, jclass cls, jintArray image, jint src_w, jint src_h,
    jboolean flip_y, jboolean do_swap_rb)
{
    (void)cls;
    return present_buffer(env, image, (unsigned)src_w, (unsigned)src_h,
                          flip_y == JNI_TRUE, do_swap_rb == JNI_TRUE);
}

JNIEXPORT void JNICALL Java_rgds_controls_LowerPanel_close(
    JNIEnv *env, jclass cls)
{
    (void)env;
    (void)cls;
    release_screen();
}

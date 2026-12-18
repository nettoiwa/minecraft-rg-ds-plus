/* SPDX-License-Identifier: MIT */
/* Lightweight DRM KMS loading splash for Minecraft 1.7.10 on Anbernic RG DS Plus.
 * Draws a Minecraft-styled "Загрузка... XX%" screen with progress bar before
 * LWJGL/SDL2 takes DRM master, then releases DRM cleanly before Display.create().
 */
#define _GNU_SOURCE
#include <drm/drm.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <time.h>
#include <unistd.h>

#define MAX_OBJECTS 64
#define LOG_BUF_SIZE 65536

#include "mc_font.h"

static int text_width(const char *s, int scale)
{
    int w = 0;
    for (const unsigned char *p = (const unsigned char *)s; *p; ++p) {
        int idx = (*p >= 32 && *p < 128) ? (*p - 32) : 0;
        w += MC_WIDTH[idx] * scale;
    }
    return w;
}

struct fb_buf {
    struct drm_mode_create_dumb dumb;
    uint32_t fb;
    uint32_t *pixels;
};

static struct {
    int fd;
    uint32_t connector;
    struct drm_mode_crtc crtc;
    struct drm_mode_crtc saved;
    struct fb_buf front, back;
    unsigned w, h;
} disp = { .fd = -1 };

static volatile sig_atomic_t stop_flag = 0;

static void on_signal(int sig)
{
    (void)sig;
    stop_flag = 1;
}

static void free_fb(struct fb_buf *b)
{
    if (b->fb) ioctl(disp.fd, DRM_IOCTL_MODE_RMFB, &b->fb);
    if (b->pixels) munmap(b->pixels, b->dumb.size);
    if (b->dumb.handle) {
        struct drm_mode_destroy_dumb d = { .handle = b->dumb.handle };
        ioctl(disp.fd, DRM_IOCTL_MODE_DESTROY_DUMB, &d);
    }
    memset(b, 0, sizeof(*b));
}

static int alloc_fb(struct fb_buf *b, unsigned w, unsigned h)
{
    b->dumb.width = w;
    b->dumb.height = h;
    b->dumb.bpp = 32;
    if (ioctl(disp.fd, DRM_IOCTL_MODE_CREATE_DUMB, &b->dumb) != 0)
        return 0;
    struct drm_mode_fb_cmd cmd = {
        .width = w, .height = h, .pitch = b->dumb.pitch,
        .bpp = 32, .depth = 24, .handle = b->dumb.handle
    };
    if (ioctl(disp.fd, DRM_IOCTL_MODE_ADDFB, &cmd) != 0)
        return 0;
    b->fb = cmd.fb_id;
    struct drm_mode_map_dumb map = { .handle = b->dumb.handle };
    if (ioctl(disp.fd, DRM_IOCTL_MODE_MAP_DUMB, &map) != 0)
        return 0;
    void *p = mmap(NULL, b->dumb.size, PROT_READ | PROT_WRITE, MAP_SHARED, disp.fd, map.offset);
    if (p == MAP_FAILED)
        return 0;
    b->pixels = (uint32_t *)p;
    return 1;
}

static void close_drm(void)
{
    if (disp.fd < 0) return;
    free_fb(&disp.back);
    free_fb(&disp.front);
    ioctl(disp.fd, DRM_IOCTL_DROP_MASTER, 0);
    close(disp.fd);
    disp.fd = -1;
}

static int open_drm(void)
{
    const char *paths[] = { "/dev/dri/card0", "/dev/dri/card1" };
    for (int pi = 0; pi < 2; ++pi) {
        int fd = open(paths[pi], O_RDWR | O_CLOEXEC);
        if (fd < 0) continue;

        struct drm_mode_card_res res = {0};
        uint32_t conns[MAX_OBJECTS], crtcs[MAX_OBJECTS];
        if (ioctl(fd, DRM_IOCTL_MODE_GETRESOURCES, &res) != 0 ||
            !res.count_connectors || res.count_connectors > MAX_OBJECTS ||
            !res.count_crtcs || res.count_crtcs > MAX_OBJECTS) {
            close(fd);
            continue;
        }
        res.connector_id_ptr = (uintptr_t)conns;
        res.crtc_id_ptr = (uintptr_t)crtcs;
        res.count_fbs = res.count_encoders = 0;
        if (ioctl(fd, DRM_IOCTL_MODE_GETRESOURCES, &res) != 0) {
            close(fd);
            continue;
        }

        /* Prefer DSI-2 (top panel on RG DS Plus), fallback to first connected output. */
        struct drm_mode_get_connector chosen = {0};
        int found = 0;
        for (int pass = 0; pass < 2 && !found; ++pass) {
            for (unsigned i = 0; i < res.count_connectors; ++i) {
                struct drm_mode_get_connector con = { .connector_id = conns[i] };
                if (ioctl(fd, DRM_IOCTL_MODE_GETCONNECTOR, &con) != 0 || con.connection != 1 || !con.count_modes)
                    continue;
                if (pass == 0 && !(con.connector_type == 16 && con.connector_type_id == 2))
                    continue;
                chosen = con;
                found = 1;
                break;
            }
        }
        if (!found || chosen.count_modes > MAX_OBJECTS || chosen.count_encoders > MAX_OBJECTS) {
            close(fd);
            continue;
        }

        struct drm_mode_modeinfo modes[MAX_OBJECTS];
        uint32_t encoders[MAX_OBJECTS];
        chosen.modes_ptr = (uintptr_t)modes;
        chosen.encoders_ptr = (uintptr_t)encoders;
        chosen.count_props = 0;
        if (ioctl(fd, DRM_IOCTL_MODE_GETCONNECTOR, &chosen) != 0 || !chosen.count_modes) {
            close(fd);
            continue;
        }

        uint32_t crtc_id = 0;
        if (chosen.encoder_id) {
            struct drm_mode_get_encoder enc = { .encoder_id = chosen.encoder_id };
            if (ioctl(fd, DRM_IOCTL_MODE_GETENCODER, &enc) == 0 && enc.crtc_id)
                crtc_id = enc.crtc_id;
        }
        if (!crtc_id) {
            uint32_t allowed = 0;
            for (unsigned i = 0; i < chosen.count_encoders; ++i) {
                struct drm_mode_get_encoder enc = { .encoder_id = encoders[i] };
                if (ioctl(fd, DRM_IOCTL_MODE_GETENCODER, &enc) == 0)
                    allowed |= enc.possible_crtcs;
            }
            for (unsigned i = 0; i < res.count_crtcs; ++i) {
                if (allowed & (1u << i)) {
                    crtc_id = crtcs[i];
                    break;
                }
            }
        }
        if (!crtc_id) {
            close(fd);
            continue;
        }

        unsigned pref = 0;
        for (unsigned i = 0; i < chosen.count_modes; ++i) {
            if (modes[i].type & DRM_MODE_TYPE_PREFERRED) {
                pref = i;
                break;
            }
        }

        disp.fd = fd;
        disp.connector = chosen.connector_id;
        disp.w = modes[pref].hdisplay;
        disp.h = modes[pref].vdisplay;
        disp.crtc = (struct drm_mode_crtc){
            .crtc_id = crtc_id,
            .mode = modes[pref],
            .mode_valid = 1,
            .count_connectors = 1,
            .set_connectors_ptr = (uintptr_t)&disp.connector
        };

        if (!alloc_fb(&disp.front, disp.w, disp.h) || !alloc_fb(&disp.back, disp.w, disp.h)) {
            close_drm();
            continue;
        }
        return 1;
    }
    return 0;
}

static void fill_rect(uint32_t *buf, unsigned pitch4, int x, int y, int w, int h, uint32_t color)
{
    int x0 = x < 0 ? 0 : x;
    int y0 = y < 0 ? 0 : y;
    int x1 = x + w > (int)disp.w ? (int)disp.w : x + w;
    int y1 = y + h > (int)disp.h ? (int)disp.h : y + h;
    for (int py = y0; py < y1; ++py) {
        uint32_t *row = buf + (unsigned)py * pitch4;
        for (int px = x0; px < x1; ++px)
            row[px] = color;
    }
}

static void draw_text_at(uint32_t *buf, unsigned pitch4, int x, int cy, int scale,
                         uint32_t color, uint32_t shadow, const char *text)
{
    for (const unsigned char *p = (const unsigned char *)text; *p; ++p) {
        int idx = (*p >= 32 && *p < 128) ? (*p - 32) : 0;
        const uint8_t *rows = MC_FONT[idx];
        for (int r = 0; r < 8; ++r) {
            uint8_t bits = rows[r];
            for (int c = 0; c < 8; ++c) {
                if (bits & (0x80u >> c)) {
                    fill_rect(buf, pitch4, x + (c + 1) * scale, cy + (r + 1) * scale, scale, scale, shadow);
                    fill_rect(buf, pitch4, x + c * scale, cy + r * scale, scale, scale, color);
                }
            }
        }
        x += MC_WIDTH[idx] * scale;
    }
}

static void draw_text_centered(uint32_t *buf, unsigned pitch4, int cy, int scale,
                               uint32_t color, uint32_t shadow, const char *text)
{
    int tw = text_width(text, scale);
    draw_text_at(buf, pitch4, ((int)disp.w - tw) / 2, cy, scale, color, shadow, text);
}

/* Authentic 16x16 Minecraft options_background.png (dirt) with GuiScreen 64/255 dark tint. */
static const uint32_t DIRT_TILE[16][16] = {
    { 0xFF2E2117, 0xFF261B13, 0xFF261B13, 0xFF1E150F, 0xFF1E150F, 0xFF2E2117, 0xFF261B13, 0xFF261B13, 0xFF1E150F, 0xFF1E150F, 0xFF160F0A, 0xFF1E150F, 0xFF1E150F, 0xFF2E2117, 0xFF1E150F, 0xFF2E2117 },
    { 0xFF1E150F, 0xFF261B13, 0xFF160F0A, 0xFF1E150F, 0xFF1E150F, 0xFF261B13, 0xFF222222, 0xFF160F0A, 0xFF1E150F, 0xFF2E2117, 0xFF261B13, 0xFF1E150F, 0xFF1E150F, 0xFF261B13, 0xFF160F0A, 0xFF160F0A },
    { 0xFF2E2117, 0xFF1E150F, 0xFF1E150F, 0xFF160F0A, 0xFF2E2117, 0xFF1E150F, 0xFF1E150F, 0xFF1E150F, 0xFF2E2117, 0xFF1E150F, 0xFF1E150F, 0xFF1E150F, 0xFF160F0A, 0xFF160F0A, 0xFF2E2117, 0xFF1E150F },
    { 0xFF261B13, 0xFF1B1B1B, 0xFF2E2117, 0xFF1E150F, 0xFF261B13, 0xFF160F0A, 0xFF1E150F, 0xFF2E2117, 0xFF261B13, 0xFF261B13, 0xFF1E150F, 0xFF261B13, 0xFF1E150F, 0xFF2E2117, 0xFF261B13, 0xFF1E150F },
    { 0xFF261B13, 0xFF1E150F, 0xFF261B13, 0xFF2E2117, 0xFF160F0A, 0xFF261B13, 0xFF1E150F, 0xFF1E150F, 0xFF261B13, 0xFF160F0A, 0xFF1E150F, 0xFF1B1B1B, 0xFF1E150F, 0xFF261B13, 0xFF160F0A, 0xFF1E150F },
    { 0xFF1E150F, 0xFF160F0A, 0xFF261B13, 0xFF261B13, 0xFF1E150F, 0xFF261B13, 0xFF160F0A, 0xFF160F0A, 0xFF160F0A, 0xFF1E150F, 0xFF1E150F, 0xFF160F0A, 0xFF1E150F, 0xFF1E150F, 0xFF1E150F, 0xFF2E2117 },
    { 0xFF2E2117, 0xFF160F0A, 0xFF1E150F, 0xFF1E150F, 0xFF222222, 0xFF1E150F, 0xFF1E150F, 0xFF2E2117, 0xFF2E2117, 0xFF1E150F, 0xFF2E2117, 0xFF2E2117, 0xFF1E150F, 0xFF261B13, 0xFF1E150F, 0xFF261B13 },
    { 0xFF2E2117, 0xFF1E150F, 0xFF2E2117, 0xFF2E2117, 0xFF261B13, 0xFF261B13, 0xFF1E150F, 0xFF1E150F, 0xFF261B13, 0xFF160F0A, 0xFF261B13, 0xFF261B13, 0xFF1E150F, 0xFF1E150F, 0xFF261B13, 0xFF261B13 },
    { 0xFF261B13, 0xFF1E150F, 0xFF1E150F, 0xFF261B13, 0xFF1E150F, 0xFF261B13, 0xFF1E150F, 0xFF160F0A, 0xFF1E150F, 0xFF261B13, 0xFF261B13, 0xFF1E150F, 0xFF1E150F, 0xFF1E150F, 0xFF160F0A, 0xFF1E150F },
    { 0xFF261B13, 0xFF261B13, 0xFF160F0A, 0xFF1E150F, 0xFF1E150F, 0xFF160F0A, 0xFF160F0A, 0xFF1E150F, 0xFF1E150F, 0xFF1E150F, 0xFF1E150F, 0xFF1E150F, 0xFF2E2117, 0xFF2E2117, 0xFF1E150F, 0xFF261B13 },
    { 0xFF261B13, 0xFF261B13, 0xFF1E150F, 0xFF2E2117, 0xFF2E2117, 0xFF1E150F, 0xFF2E2117, 0xFF261B13, 0xFF160F0A, 0xFF2E2117, 0xFF2E2117, 0xFF1E150F, 0xFF261B13, 0xFF261B13, 0xFF222222, 0xFF1E150F },
    { 0xFF261B13, 0xFF1E150F, 0xFF1E150F, 0xFF261B13, 0xFF261B13, 0xFF2E2117, 0xFF1E150F, 0xFF261B13, 0xFF1B1B1B, 0xFF261B13, 0xFF261B13, 0xFF1E150F, 0xFF160F0A, 0xFF261B13, 0xFF1E150F, 0xFF160F0A },
    { 0xFF1E150F, 0xFF160F0A, 0xFF261B13, 0xFF1E150F, 0xFF261B13, 0xFF261B13, 0xFF2E2117, 0xFF1E150F, 0xFF1E150F, 0xFF1E150F, 0xFF1E150F, 0xFF1E150F, 0xFF1E150F, 0xFF1E150F, 0xFF2E2117, 0xFF2E2117 },
    { 0xFF1E150F, 0xFF261B13, 0xFF1E150F, 0xFF1E150F, 0xFF1D1611, 0xFF1E150F, 0xFF261B13, 0xFF261B13, 0xFF1E150F, 0xFF160F0A, 0xFF2E2117, 0xFF160F0A, 0xFF1E150F, 0xFF2E2117, 0xFF261B13, 0xFF261B13 },
    { 0xFF261B13, 0xFF1E150F, 0xFF160F0A, 0xFF2E2117, 0xFF1E150F, 0xFF160F0A, 0xFF1E150F, 0xFF160F0A, 0xFF1E150F, 0xFF1E150F, 0xFF1E150F, 0xFF160F0A, 0xFF1E150F, 0xFF1E150F, 0xFF261B13, 0xFF261B13 },
    { 0xFF261B13, 0xFF1E150F, 0xFF2E2117, 0xFF261B13, 0xFF261B13, 0xFF1E150F, 0xFF222222, 0xFF261B13, 0xFF261B13, 0xFF261B13, 0xFF1E150F, 0xFF1E150F, 0xFF261B13, 0xFF261B13, 0xFF1E150F, 0xFF160F0A },
};

static inline uint32_t dirt_pixel(unsigned tx, unsigned ty)
{
    return DIRT_TILE[ty & 15u][tx & 15u];
}

static void render_frame(int pct, const char *stage)
{
    uint32_t *buf = disp.back.pixels;
    unsigned pitch4 = disp.back.dumb.pitch / 4;

    /* Tiled 4x dark Minecraft dirt background */
    for (unsigned y = 0; y < disp.h; ++y) {
        uint32_t *row = buf + y * pitch4;
        unsigned ty = (y >> 2) & 15u;
        for (unsigned x = 0; x < disp.w; ++x)
            row[x] = dirt_pixel((x >> 2) & 15u, ty);
    }

    int cx = (int)disp.w / 2;
    int cy = (int)disp.h / 2;

    /* Clean minimal Minecraft loading screen: stage text (scale 4) + flat green progress bar */
    if (stage && *stage)
        draw_text_centered(buf, pitch4, cy - 22, 4, 0xFFFFFFFF, 0xFF3F3F3F, stage);

    /* Flat classic green progress bar (12px tall, 52px below text) */
    int bar_w = (int)disp.w * 52 / 100;
    int bar_h = 12;
    int bar_x = cx - bar_w / 2;
    int bar_y = cy + 30;
    fill_rect(buf, pitch4, bar_x, bar_y, bar_w, bar_h, 0xFF808080);
    int fill_w = bar_w * pct / 100;
    if (fill_w > 0)
        fill_rect(buf, pitch4, bar_x, bar_y, fill_w, bar_h, 0xFF80FF80);

    /* Version watermark in bottom-right corner */
    const char *ver = "1.7.10 Forge";
    int vw = text_width(ver, 3);
    draw_text_at(buf, pitch4, (int)disp.w - vw - 16, (int)disp.h - 24 - 14, 3,
                 0xFFBFBFBF, 0xFF2A2A2A, ver);

    __asm__ volatile ("dsb sy" ::: "memory");
    struct drm_clip_rect clip = { 0, 0, (unsigned short)disp.w, (unsigned short)disp.h };
    struct drm_mode_fb_dirty_cmd dirty = {
        .fb_id = disp.back.fb, .num_clips = 1, .clips_ptr = (uintptr_t)&clip
    };
    ioctl(disp.fd, DRM_IOCTL_MODE_DIRTYFB, &dirty);

    disp.crtc.fb_id = disp.back.fb;
    ioctl(disp.fd, DRM_IOCTL_MODE_SETCRTC, &disp.crtc);

    struct fb_buf tmp = disp.front;
    disp.front = disp.back;
    disp.back = tmp;
}

static int inspect_log(const char *path, int *target_pct, const char **stage)
{
    int fd = open(path, O_RDONLY);
    if (fd < 0) return 0;
    static char buf[LOG_BUF_SIZE];
    off_t sz = lseek(fd, 0, SEEK_END);
    off_t start = sz > (off_t)(LOG_BUF_SIZE - 1) ? sz - (off_t)(LOG_BUF_SIZE - 1) : 0;
    lseek(fd, start, SEEK_SET);
    ssize_t n = read(fd, buf, LOG_BUF_SIZE - 1);
    close(fd);
    if (n <= 0) return 0;
    buf[n] = '\0';

    /* Exit immediately before SDL2/LWJGL calls Display.create() and takes DRM master! */
    if (strstr(buf, "Setting user:") || strstr(buf, "LIBGL: Initialising gl4es") ||
        strstr(buf, "LWJGL Version:") || strstr(buf, "Minecraft Westonpack exit status:")) {
        return 1;
    }

    if (strstr(buf, "transformMinecraftServer") || strstr(buf, "transformMinecraft")) {
        *target_pct = 90;
        *stage = "Preparing graphics..";
    } else if (strstr(buf, "RGDS Startup") || strstr(buf, "Found valid fingerprint")) {
        *target_pct = 72;
        *stage = "Initializing mods..";
    } else if (strstr(buf, "Loading tweak class") || strstr(buf, "Calling tweak class")) {
        *target_pct = 42;
        *stage = "Loading Forge..";
    } else if (strstr(buf, "RGDS Controls: launching Forge") || strstr(buf, "Running your command")) {
        *target_pct = 20;
        *stage = "Starting Java..";
    }
    return 0;
}

int main(int argc, char **argv)
{
    const char *log_path = argc > 1 ? argv[1] : NULL;
    pid_t parent_pid = argc > 2 ? (pid_t)atoi(argv[2]) : 0;
    int test_ms = argc > 3 ? atoi(argv[3]) : 0;

    signal(SIGTERM, on_signal);
    signal(SIGINT, on_signal);

    if (!open_drm())
        return 1;

    int pct = 5;
    int target = 15;
    const char *stage = "Starting..";
    render_frame(pct, stage);

    if (test_ms > 0) {
        usleep((useconds_t)test_ms * 1000u);
        close_drm();
        return 0;
    }

    int ticks = 0;
    int last_drawn_pct = pct;
    const char *last_stage = stage;

    while (!stop_flag && ticks < 1800) { /* max 90 seconds safety timeout */
        usleep(50000); /* 50 ms */
        ++ticks;

        if (parent_pid > 1 && kill(parent_pid, 0) != 0 && errno == ESRCH)
            break;

        if (log_path && inspect_log(log_path, &target, &stage)) {
            render_frame(95, "Launching..");
            usleep(120000);
            break;
        }

        if (pct < target && (ticks % 4) == 0) {
            ++pct;
        } else if (pct < 90 && (ticks % 16) == 0) {
            ++pct;
        }

        if (pct != last_drawn_pct || stage != last_stage) {
            render_frame(pct, stage);
            last_drawn_pct = pct;
            last_stage = stage;
        }
    }

    close_drm();
    return 0;
}

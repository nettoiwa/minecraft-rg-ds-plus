/* SPDX-License-Identifier: MIT */
/* Static Linux AArch64 evdev/uinput bridge. No userspace runtime is required. */
#include <asm/unistd.h>
#include <fcntl.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include "motion.h"

#define DEVICE "Goodix Capacitive TouchScreen"
#define SLOTS 64
#define BITS(n) (((n) + 8) / 8)

/* Clang can lower aggregate operations to these routines even in freestanding code. */
void *memset(void *dest, int value, unsigned long size)
{
    unsigned char *out = dest;
    for (unsigned long i = 0; i < size; ++i)
        out[i] = (unsigned char)value;
    return dest;
}

void *memcpy(void *dest, const void *source, unsigned long size)
{
    unsigned char *out = dest;
    const unsigned char *in = source;
    for (unsigned long i = 0; i < size; ++i)
        out[i] = in[i];
    return dest;
}

struct directory_entry {
    uint64_t ino;
    int64_t offset;
    unsigned short length;
    unsigned char type;
    char name[];
};

struct poll_entry { int fd; short events, revents; };

static long call(long number, long a, long b, long c, long d)
{
    register long x0 __asm__("x0") = a;
    register long x1 __asm__("x1") = b;
    register long x2 __asm__("x2") = c;
    register long x3 __asm__("x3") = d;
    register long x8 __asm__("x8") = number;
    __asm__ volatile("svc 0" : "+r"(x0) : "r"(x1), "r"(x2), "r"(x3), "r"(x8) : "memory", "cc");
    return x0;
}

static long control(int fd, unsigned long request, long arg)
{
    return call(__NR_ioctl, fd, request, arg, 0);
}

static void close_fd(int fd)
{
    call(__NR_close, fd, 0, 0, 0);
}

static int open_at(int dir, const char *path, int flags)
{
    return (int)call(__NR_openat, dir, (long)path, flags | O_CLOEXEC, 0);
}

static int equal(const char *a, const char *b)
{
    while (*a && *a == *b) {
        ++a;
        ++b;
    }
    return *a == *b;
}

static void log_message(const char *message)
{
    unsigned length = 0;
    while (message[length])
        ++length;
    call(__NR_write, 2, (long)message, length, 0);
}

static int has(const unsigned char *bits, unsigned code)
{
    return bits[code / 8] & (1u << (code % 8));
}

static int number(const char *text, int bound)
{
    int sign = 1, value = 0;
    if (*text == '-') {
        sign = -1;
        ++text;
    }
    if (!*text)
        return bound + 1;
    for (; *text; ++text) {
        if (*text < '0' || *text > '9')
            return bound + 1;
        if (value > bound / 10)
            return bound + 1;
        value = value * 10 + (*text - '0');
        if (value > bound)
            return bound + 1;
    }
    return sign * value;
}

struct sensor { int fd, multi, slots, range_x, range_y, min_x, min_y; };

static int probe(int fd, struct sensor *sensor)
{
    char name[256] = {0};
    unsigned char axes[BITS(ABS_MAX)] = {0};
    unsigned char keys[BITS(KEY_MAX)] = {0};
    struct input_absinfo x, y, slots;

    if (control(fd, EVIOCGNAME(sizeof(name) - 1), (long)name) < 0 ||
        !equal(name, DEVICE) ||
        control(fd, EVIOCGBIT(EV_ABS, sizeof(axes)), (long)axes) < 0)
        return 0;

    int multi = has(axes, ABS_MT_SLOT) && has(axes, ABS_MT_TRACKING_ID) &&
                has(axes, ABS_MT_POSITION_X) && has(axes, ABS_MT_POSITION_Y);
    if (multi) {
        if (control(fd, EVIOCGABS(ABS_MT_SLOT), (long)&slots) < 0 ||
            slots.minimum != 0 || slots.maximum < 0 || slots.maximum >= SLOTS)
            return 0;
    } else if (!has(axes, ABS_X) || !has(axes, ABS_Y) ||
               control(fd, EVIOCGBIT(EV_KEY, sizeof(keys)), (long)keys) < 0 ||
               !has(keys, BTN_TOUCH)) {
        return 0;
    }

    if (control(fd, EVIOCGABS(multi ? ABS_MT_POSITION_X : ABS_X), (long)&x) < 0 ||
        control(fd, EVIOCGABS(multi ? ABS_MT_POSITION_Y : ABS_Y), (long)&y) < 0)
        return 0;
    int64_t width = (int64_t)x.maximum - x.minimum;
    int64_t height = (int64_t)y.maximum - y.minimum;
    if (width <= 0 || height <= 0 || width > 1000000 || height > 1000000)
        return 0;
    *sensor = (struct sensor){fd, multi, multi ? slots.maximum + 1 : 1, (int)width, (int)height, x.minimum, y.minimum};
    return 1;
}

static int find_sensor(struct sensor *sensor)
{
    int dir = open_at(AT_FDCWD, "/dev/input", O_RDONLY | O_DIRECTORY);
    if (dir < 0)
        return 0;
    int found = 0;
    _Alignas(8) char buffer[2048];
    long size;
    while ((size = call(__NR_getdents64, dir, (long)buffer, sizeof(buffer), 0)) > 0) {
        for (long offset = 0; offset < size;) {
            struct directory_entry *entry = (void *)(buffer + offset);
            offset += entry->length;
            const char *name = entry->name;
            if (name[0] != 'e' || name[1] != 'v' || name[2] != 'e' ||
                name[3] != 'n' || name[4] != 't')
                continue;
            int fd = open_at(dir, name, O_RDONLY | O_NONBLOCK);
            if (fd < 0)
                continue;
            if (probe(fd, sensor)) {
                if (found) {
                    close_fd(fd);
                    close_fd(sensor->fd);
                    close_fd(dir);
                    log_message("rgds-touch: more than one matching Goodix device\n");
                    return 0;
                }
                found = 1;
            } else {
                close_fd(fd);
            }
        }
    }
    close_fd(dir);
    return found;
}

static int make_mouse(void)
{
    int fd = open_at(AT_FDCWD, "/dev/uinput", O_WRONLY);
    if (fd < 0)
        fd = open_at(AT_FDCWD, "/dev/input/uinput", O_WRONLY);
    if (fd < 0)
        return -1;

    /* BTN_LEFT only identifies this device as a mouse to udev/libinput. */
    struct uinput_setup setup = {.id = {BUS_VIRTUAL, 0x1209, 0x1001, 1},
                                .name = "Minecraft RG DS Plus Touch Mouse"};
    if (control(fd, UI_SET_EVBIT, EV_KEY) < 0 ||
        control(fd, UI_SET_KEYBIT, BTN_LEFT) < 0 ||
        control(fd, UI_SET_EVBIT, EV_REL) < 0 ||
        control(fd, UI_SET_RELBIT, REL_X) < 0 ||
        control(fd, UI_SET_RELBIT, REL_Y) < 0 ||
        control(fd, UI_DEV_SETUP, (long)&setup) < 0 ||
        control(fd, UI_DEV_CREATE, 0) < 0) {
        close_fd(fd);
        return -1;
    }
    return fd;
}

struct coordinates { int x[SLOTS + 1], y[SLOTS + 1]; };

static int resync(const struct sensor *sensor, struct motion *motion, struct coordinates *coords)
{
    *motion = (struct motion){0};
    if (sensor->multi) {
        int32_t ids[SLOTS + 1] = {ABS_MT_TRACKING_ID};
        struct input_absinfo slot;
        unsigned long query = EVIOCGMTSLOTS((sensor->slots + 1) * sizeof(ids[0]));
        coords->x[0] = ABS_MT_POSITION_X;
        coords->y[0] = ABS_MT_POSITION_Y;
        if (control(sensor->fd, query, (long)ids) < 0 ||
            control(sensor->fd, query, (long)coords->x) < 0 ||
            control(sensor->fd, query, (long)coords->y) < 0 ||
            control(sensor->fd, EVIOCGABS(ABS_MT_SLOT), (long)&slot) < 0 ||
            (unsigned)slot.value >= (unsigned)sensor->slots)
            return 0;
        motion->slot = (unsigned)slot.value;
        for (int i = 0; i < sensor->slots; ++i) {
            if (ids[i + 1] >= 0)
                motion->active |= UINT64_C(1) << i;
        }
    } else {
        unsigned char keys[BITS(KEY_MAX)] = {0};
        struct input_absinfo x, y;
        if (control(sensor->fd, EVIOCGKEY(sizeof(keys)), (long)keys) < 0 ||
            control(sensor->fd, EVIOCGABS(ABS_X), (long)&x) < 0 ||
            control(sensor->fd, EVIOCGABS(ABS_Y), (long)&y) < 0)
            return 0;
        coords->x[1] = x.value;
        coords->y[1] = y.value;
        motion->active = !!has(keys, BTN_TOUCH);
    }
    motion->blocked = motion->active != 0;
    return 1;
}

static void update_contact(struct motion *motion, struct coordinates *coords, const struct input_event *event, int multi)
{
    if (multi && event->type == EV_ABS) {
        switch (event->code) {
        case ABS_MT_SLOT: motion->slot = (unsigned)event->value; break;
        case ABS_MT_TRACKING_ID: contact(motion, event->value >= 0); break;
        case ABS_MT_POSITION_X: coords->x[motion->slot + 1] = event->value; break;
        case ABS_MT_POSITION_Y: coords->y[motion->slot + 1] = event->value; break;
        }
    } else if (!multi && event->type == EV_KEY && event->code == BTN_TOUCH && event->value != 2) {
        contact(motion, event->value != 0);
    } else if (!multi && event->type == EV_ABS) {
        if (event->code == ABS_X)
            coords->x[1] = event->value;
        else if (event->code == ABS_Y)
            coords->y[1] = event->value;
    }
}

static int emit(int mouse, struct delta delta)
{
    if (mouse < 0) {
        int32_t packet[] = {delta.x, delta.y};
        return (!delta.x && !delta.y) ||
               call(__NR_write, 1, (long)packet, sizeof(packet), 0) == sizeof(packet);
    }
    struct input_event events[3] = {0};
    unsigned count = 0;
    if (delta.x)
        events[count++] = (struct input_event){.type = EV_REL, .code = REL_X, .value = delta.x};
    if (delta.y)
        events[count++] = (struct input_event){.type = EV_REL, .code = REL_Y, .value = delta.y};
    if (!count)
        return 1;
    ++count; /* EV_SYN/SYN_REPORT */
    long size = count * sizeof(events[0]);
    return call(__NR_write, mouse, (long)events, size, 0) == size;
}

static int normalize(int value, int min, int range, int gain)
{
    int64_t result = ((int64_t)value - min) * 65535 / range;
    if (result < 0) result = 0;
    if (result > 65535) result = 65535;
    return (int)(gain > 0 ? result : 65535 - result);
}

static int emit_panel(const struct sensor *sensor, const struct motion *motion,
                      struct delta delta, int gx, int gy, int swap, int status)
{
    int x = normalize(motion->x, sensor->min_x, sensor->range_x, swap ? gy : gx);
    int y = normalize(motion->y, sensor->min_y, sensor->range_y, swap ? gx : gy);
    int32_t packet[] = {delta.x, delta.y, swap ? y : x, swap ? x : y, status};
    return call(__NR_write, 1, (long)packet, sizeof(packet), 0) == sizeof(packet);
}

static int bridge(const struct sensor *sensor, int mouse, int owner, int gx, int gy, int swap)
{
    struct motion motion;
    struct coordinates coords;
    if (!resync(sensor, &motion, &coords))
        return 1;

    struct poll_entry poll = {sensor->fd, 1, 0};
    int dropped = 0;
    log_message(mouse < 0 ? "rgds-touch: Goodix grabbed, streaming to Java\n" :
                            "rgds-touch: Goodix grabbed and relative mouse ready\n");
    while (call(__NR_kill, owner, 0, 0, 0) == 0) {
        long timeout[2] = {0, 250000000};
        long ready = call(__NR_ppoll, (long)&poll, 1, (long)timeout, 0);
        if (!ready || ready == -4)
            continue;
        if (ready < 0 || poll.revents != 1)
            return 1;
        struct input_event events[32];
        long bytes = call(__NR_read, sensor->fd, (long)events, sizeof(events), 0);
        if (bytes == -4 || bytes == -11)
            continue;
        if (bytes <= 0 || bytes % sizeof(events[0]))
            return 1;
        for (unsigned i = 0; i < (unsigned)bytes / sizeof(events[0]); ++i) {
            const struct input_event *event = &events[i];
            if (event->type == EV_SYN && event->code == SYN_DROPPED) {
                dropped = 1;
            } else if (event->type == EV_SYN && event->code == SYN_REPORT) {
                if (dropped) {
                    if (!resync(sensor, &motion, &coords))
                        return 1;
                    if (mouse == -2 && !emit_panel(sensor, &motion, (struct delta){0, 0}, gx, gy, swap, 2))
                        return 1;
                    dropped = 0;
                    /* Queued frames may predate the state returned by ioctl. */
                    break;
                }
                if (motion.active && !motion.blocked) {
                    unsigned event_slot = motion.slot;
                    motion.slot = (unsigned)__builtin_ctzll(motion.active);
                    position(&motion, HAVE_X, coords.x[motion.slot + 1]);
                    position(&motion, HAVE_Y, coords.y[motion.slot + 1]);
                    motion.slot = event_slot;
                }
                struct delta delta = frame(&motion, sensor->range_x, sensor->range_y, gx, gy, swap);
                if (mouse == -2) {
                    int status = motion.blocked ? 2 : motion.active ? 1 : 0;
                    if (!emit_panel(sensor, &motion, delta, gx, gy, swap, status))
                        return 1;
                } else if (!emit(mouse, delta)) {
                    return 1;
                }
            } else if (!dropped) {
                if (sensor->multi && event->type == EV_ABS && event->code == ABS_MT_SLOT &&
                    (unsigned)event->value >= (unsigned)sensor->slots)
                    return 1;
                update_contact(&motion, &coords, event, sensor->multi);
            }
        }
    }
    return 0;
}

__attribute__((used)) static void start(long *stack)
{
    int status = 1;
    char **args = (void *)(stack + 1);
    int panel = *stack == 6 && equal(args[5], "panel");
    int stream = panel || (*stack == 6 && equal(args[5], "stream"));
    if (*stack != 5 && !stream) {
        log_message("Usage: rgds-touch launcher-pid gain-x-percent gain-y-percent swap-axes [stream|panel]\n");
        goto exit;
    }
    int owner = number(args[1], 4194304);
    int gx = number(args[2], 400), gy = number(args[3], 400);
    int swap = number(args[4], 1);
    if (owner <= 1 || owner > 4194304 || !gx || gx > 400 || !gy || gy > 400 || swap < 0 || swap > 1) {
        log_message("rgds-touch: invalid owner, gain (-400..400, excluding zero), or swap (0/1)\n");
        goto exit;
    }
    struct sensor sensor;
    if (!find_sensor(&sensor)) {
        log_message("rgds-touch: supported Goodix touchscreen unavailable\n");
        goto exit;
    }
    int mouse = panel ? -2 : stream ? -1 : make_mouse();
    if (!stream && mouse < 0) {
        log_message("rgds-touch: failed to create uinput mouse\n");
        close_fd(sensor.fd);
        goto exit;
    }
    if (control(sensor.fd, EVIOCGRAB, 1) < 0) {
        log_message("rgds-touch: Goodix is busy or cannot be grabbed\n");
    } else {
        status = bridge(&sensor, mouse, owner, gx, gy, swap);
        control(sensor.fd, EVIOCGRAB, 0);
        log_message(status ? "rgds-touch: I/O failed, releasing devices\n" :
                             "rgds-touch: launcher exited, releasing devices\n");
    }
    if (mouse >= 0) {
        control(mouse, UI_DEV_DESTROY, 0);
        close_fd(mouse);
    }
    close_fd(sensor.fd);
exit:
    call(__NR_exit, status, 0, 0, 0);
    __builtin_unreachable();
}

__attribute__((naked, noreturn)) void _start(void)
{
    __asm__("mov x0, sp\n b start");
}

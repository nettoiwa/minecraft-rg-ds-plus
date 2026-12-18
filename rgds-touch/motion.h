#ifndef RGDS_MOTION_H
#define RGDS_MOTION_H

/* SPDX-License-Identifier: MIT */
#include <stdint.h>

enum { HAVE_X = 1, HAVE_Y = 2 };

struct motion {
    uint64_t active;
    unsigned slot, have, anchored, blocked;
    int x, y, last_x, last_y, rest_x, rest_y;
};

struct delta { int x, y; };

static void reset_anchor(struct motion *m)
{
    m->have = m->anchored = 0;
    m->rest_x = m->rest_y = 0;
}

static void contact(struct motion *m, int down)
{
    uint64_t bit = UINT64_C(1) << m->slot;
    if (down) {
        if (m->active)
            m->blocked = 1;
        m->active |= bit;
        reset_anchor(m);
    } else {
        m->active &= ~bit;
        if (!m->active) {
            m->blocked = 0;
            reset_anchor(m);
        }
    }
}

static void position(struct motion *m, unsigned axis, int value)
{
    if (!(m->active & (UINT64_C(1) << m->slot)) || m->blocked)
        return;
    if (axis == HAVE_X)
        m->x = value;
    else
        m->y = value;
    m->have |= axis;
}

static int scaled(int now, int previous, int range, int pixels, int gain, int *rest)
{
    /* Normalize to the screen dimensions. Carry subpixel motion across frames. */
    int64_t numerator = ((int64_t)now - previous) * pixels * gain + *rest;
    int64_t denominator = (int64_t)range * 100;
    *rest = (int)(numerator % denominator);
    return (int)(numerator / denominator);
}

static struct delta frame(struct motion *m, int range_x, int range_y,
                          int gain_x, int gain_y, int swap)
{
    struct delta out = {0, 0};
    if (!m->active || m->blocked || m->have != (HAVE_X | HAVE_Y))
        return out;

    if (m->anchored) {
        if (swap) {
            out.x = scaled(m->y, m->last_y, range_y, 1024, gain_x, &m->rest_x);
            out.y = scaled(m->x, m->last_x, range_x, 768, gain_y, &m->rest_y);
        } else {
            out.x = scaled(m->x, m->last_x, range_x, 1024, gain_x, &m->rest_x);
            out.y = scaled(m->y, m->last_y, range_y, 768, gain_y, &m->rest_y);
        }
    }
    m->anchored = 1;
    m->last_x = m->x;
    m->last_y = m->y;
    return out;
}
#endif

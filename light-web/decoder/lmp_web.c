/* FEAT-070 — accès au décodeur intégré de LMP Light (light/src/main/cpp/lmp_mpeg2.c, inchangé) depuis JavaScript.
 * Un seul décodeur ; les instants (90 kHz) passent en double, exacts jusqu'à 2^53. */
#include <emscripten.h>
#include <stdlib.h>
#include "lmp_mpeg2.h"

static LmpMpeg2 *dec;
static uint8_t *in, *out;
static int in_cap, out_cap;

EMSCRIPTEN_KEEPALIVE int web_open(void) {
    char err[128];
    if (!dec) dec = lmp_mpeg2_open(1, 0, 0, err, sizeof err);
    return dec != 0;
}

/* Zone où écrire le prochain paquet. */
EMSCRIPTEN_KEEPALIVE uint8_t *web_input(int size) {
    if (size > in_cap) {
        uint8_t *p = realloc(in, (size_t) size);
        if (!p) return 0;
        in = p; in_cap = size;
    }
    return in;
}

EMSCRIPTEN_KEEPALIVE int web_decode(int size, double pts) { return lmp_mpeg2_decode(dec, in, size, (int64_t) pts); }
EMSCRIPTEN_KEEPALIVE int web_drain(void) { return lmp_mpeg2_drain(dec); }
EMSCRIPTEN_KEEPALIVE void web_flush(void) { lmp_mpeg2_flush(dec); }
EMSCRIPTEN_KEEPALIVE int web_width(void) { return lmp_mpeg2_info(dec)->width; }
EMSCRIPTEN_KEEPALIVE int web_height(void) { return lmp_mpeg2_info(dec)->height; }
EMSCRIPTEN_KEEPALIVE double web_pts(void) { return (double) lmp_mpeg2_info(dec)->pts; }
/* FEAT-071 — trame à garder (= DeinterlaceRule de light-core) : 0 image progressive, 1 trame haute, 2 trame basse. */
EMSCRIPTEN_KEEPALIVE int web_field(void) {
    const LmpFrameInfo *i = lmp_mpeg2_info(dec);
    return !i->interlaced ? 0 : i->top_field_first ? 1 : 2;
}
EMSCRIPTEN_KEEPALIVE int web_bt709(void) { return lmp_mpeg2_info(dec)->bt709; }

/* Image prête : plans Y, U, V contigus sans remplissage ; 0 en cas d'échec. */
EMSCRIPTEN_KEEPALIVE uint8_t *web_image(void) {
    const LmpFrameInfo *i = lmp_mpeg2_info(dec);
    int c = (i->width + 1) / 2, size = i->width * i->height + 2 * c * ((i->height + 1) / 2);
    if (size > out_cap) {
        uint8_t *p = realloc(out, (size_t) size);
        if (!p) return 0;
        out = p; out_cap = size;
    }
    return lmp_mpeg2_copy(dec, out, size, i->width, c) == 0 ? out : 0;
}

EMSCRIPTEN_KEEPALIVE double web_errors(void) {
    LmpStats s;
    lmp_mpeg2_stats(dec, &s);
    return (double) s.errors;
}

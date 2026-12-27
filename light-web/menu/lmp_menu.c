/* FEAT-088 — menus des DVD : même libdvdnav et même emploi que light/src/main/cpp/lmp_dvdnav.c (Light).
 * libdvdnav lit de façon bloquante ; une page ne le peut pas. Ce qui est déjà en mémoire est copié tout de suite ; sinon Asyncify
 * suspend l'appel en cours pendant que Drive répond. Un seul appel à la fois : [Module.read] et l'appelant (core/menu.ts) s'en chargent. */
#include <emscripten.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/uio.h>
#include <dvdnav/dvdnav.h>
#include <dvdnav/dvdnav_events.h>

/* Octets copiés, ou -2 : pas encore en mémoire. */
EM_JS(int, lmp_have, (double pos, uint8_t *dst, int len), { return Module.have(pos, dst, len); });
/* Attend Drive ; octets copiés, -1 : panne (gardée côté page). */
EM_ASYNC_JS(int, lmp_wait, (double pos, uint8_t *dst, int len), { return await Module.wait(pos, dst, len); });

extern int lmp_looped;                                          /* mis par vm.c : voir build.sh */
static dvdnav_t *nav;
static uint64_t at;
static char last_error[256];
static uint8_t block[DVD_VIDEO_LB_LEN];
static uint32_t clut[16];
/* 0 : taille, 1 : durée de l'image fixe ou n° de bouton, 2 : dans un titre, 3 : titre, 4 : chapitre, 5 : bouton courant, 6 : palette connue */
static int32_t meta[7];
static int32_t rects[36 * 5];

static int on_seek(void *p, uint64_t pos) { (void) p; at = pos; return 0; }
static int on_read(void *p, void *dst, int len) {
    int n;
    (void) p;
    if (len <= 0) return 0;
    n = lmp_have((double) at, dst, len);
    if (n == -2) n = lmp_wait((double) at, dst, len);
    if (n > 0) at += (uint64_t) n;
    return n;
}
static int on_readv(void *p, void *v, int blocks) {
    struct iovec *iov = v;
    int total = 0;
    for (int i = 0; i < blocks; i++) {
        int n = on_read(p, iov[i].iov_base, (int) iov[i].iov_len);
        if (n < 0) return total > 0 ? total : -1;
        total += n;
        if (n < (int) iov[i].iov_len) break;
    }
    return total;
}
static void on_log(void *p, dvdnav_logger_level_t level, const char *fmt, va_list args) {
    (void) p;
    if (level != DVDNAV_LOGGER_LEVEL_DEBUG) vsnprintf(last_error, sizeof last_error, fmt, args);
}
static dvdnav_stream_cb stream = { on_seek, on_read, on_readv };
static dvdnav_logger_cb logger = { on_log };

EMSCRIPTEN_KEEPALIVE uint8_t *menu_block(void) { return block; }
EMSCRIPTEN_KEEPALIVE int32_t *menu_meta(void) { return meta; }
EMSCRIPTEN_KEEPALIVE uint32_t *menu_clut(void) { return clut; }
EMSCRIPTEN_KEEPALIVE int32_t *menu_rects(void) { return rects; }
EMSCRIPTEN_KEEPALIVE const char *menu_error(void) { return last_error; }

/* Plus de 500 commandes de suite sans rien à montrer. */
EMSCRIPTEN_KEEPALIVE int menu_looped(void) { return lmp_looped; }

EMSCRIPTEN_KEEPALIVE void menu_close(void) { if (nav) dvdnav_close(nav); nav = NULL; }

EMSCRIPTEN_KEEPALIVE int menu_open(void) {
    menu_close();
    last_error[0] = 0; at = 0; lmp_looped = 0;
    memset(meta, 0, sizeof meta);
    if (dvdnav_open_stream2(&nav, &nav /* non nul : exigé par libdvdnav */, &logger, &stream) != DVDNAV_STATUS_OK || !nav) { nav = NULL; return 0; }
    dvdnav_set_readahead_flag(nav, 0);
    dvdnav_set_PGC_positioning_flag(nav, 1);
    return 1;
}

/* Événement suivant (dvdnav_events.h), -1 : erreur. */
EMSCRIPTEN_KEEPALIVE int menu_next(void) {
    int event = -1, len = 0;
    int32_t title = 0, part = 0;
    if (!nav || lmp_looped || dvdnav_get_next_block(nav, block, &event, &len) == DVDNAV_STATUS_ERR) return -1;
    meta[1] = 0;
    if (event == DVDNAV_STILL_FRAME) meta[1] = ((dvdnav_still_event_t *) block)->length;
    else if (event == DVDNAV_HIGHLIGHT) meta[1] = meta[5] = ((dvdnav_highlight_event_t *) block)->buttonN;
    else if (event == DVDNAV_SPU_CLUT_CHANGE && len >= 64) { memcpy(clut, block, 64); meta[6] = 1; }
    else if (event == DVDNAV_WAIT) dvdnav_wait_skip(nav);
    meta[0] = len;
    meta[2] = dvdnav_is_domain_vts(nav) ? 1 : 0;
    meta[3] = meta[4] = 0;
    if (dvdnav_current_title_info(nav, &title, &part) == DVDNAV_STATUS_OK) { meta[3] = title; meta[4] = part; }
    return event;
}

/* Boutons du menu en cours, dans menu_rects() : n°, x1, y1, x2, y2. */
EMSCRIPTEN_KEEPALIVE int menu_buttons(void) {
    pci_t *pci = nav ? dvdnav_get_current_nav_pci(nav) : NULL;
    int n;
    if (!pci || pci->hli.hl_gi.hli_ss == 0) return 0;
    n = pci->hli.hl_gi.btn_ns > 36 ? 36 : pci->hli.hl_gi.btn_ns;
    for (int i = 0; i < n; i++) {
        const btni_t *b = &pci->hli.btnit[i];
        int32_t *r = rects + i * 5;
        r[0] = i + 1; r[1] = b->x_start; r[2] = b->y_start; r[3] = b->x_end; r[4] = b->y_end;
    }
    return n;
}
EMSCRIPTEN_KEEPALIVE int menu_activate(int button) {
    pci_t *pci = nav ? dvdnav_get_current_nav_pci(nav) : NULL;
    return pci && dvdnav_button_select_and_activate(nav, pci, button) == DVDNAV_STATUS_OK;
}
EMSCRIPTEN_KEEPALIVE int menu_touch(int x, int y) {
    pci_t *pci = nav ? dvdnav_get_current_nav_pci(nav) : NULL;
    return pci && dvdnav_mouse_activate(nav, pci, x, y) == DVDNAV_STATUS_OK;
}
/* Menu racine du titre, sinon celui du disque. */
EMSCRIPTEN_KEEPALIVE int menu_root(void) {
    return nav && (dvdnav_menu_call(nav, DVD_MENU_Root) == DVDNAV_STATUS_OK || dvdnav_menu_call(nav, DVD_MENU_Title) == DVDNAV_STATUS_OK);
}
EMSCRIPTEN_KEEPALIVE void menu_still_skip(void) { if (nav) dvdnav_still_skip(nav); }

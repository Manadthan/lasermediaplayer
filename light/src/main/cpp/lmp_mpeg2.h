/*
 * LMP Light (FEAT-030a2) — décodeur intégré MPEG-2 vidéo : cœur C autour de FFmpeg (libavcodec, décodeur
 * mpeg2video seul). Sans JNI ni Android : le même code est compilé pour l'APK (arm64-v8a) et pour l'hôte (tests JVM
 * A1 / A2).
 *
 * Un paquet = une image MPEG-2 (unité d'accès du démuxeur de light-core, en-têtes de séquence / GOP compris), dans
 * l'ordre de décodage, avec son PTS. FFmpeg rend les images dans l'ordre d'affichage, chacune avec le PTS de son
 * propre paquet. Les images corrompues ou perdues ne sont jamais rendues : elles sont comptées (S3).
 */
#ifndef LMP_MPEG2_H
#define LMP_MPEG2_H

#include <stdint.h>

typedef struct LmpMpeg2 LmpMpeg2;

/* Image rendue (valable jusqu'au prochain appel de décodage, drain, flush ou close). */
typedef struct {
    int width, height;
    int64_t pts;
    int key;            /* image I */
    int interlaced;     /* image entrelacée (non progressive) */
    int top_field_first;
    int repeat_pict;    /* champs répétés (RFF) */
    int bt709;          /* matrice de couleurs BT.709 annoncée (sinon BT.601) */
    /* FEAT-045 S3 — image PRÉCÉDENTE (ordre d'affichage) : blocs dont la trame basse ressemble plus à la trame haute de la
     * même image (inside) ou à celle de cette image-ci (across), blocs détaillés ; detailed = -1 : pas de comparaison. */
    int inside, across, detailed;
    /* FEAT-064 — même image précédente : blocs détaillés qui changent jusqu'à celle-ci, dont ceux qui votent inside, et ceux où
     * ses deux trames font un peigne. */
    int moving, moving_inside, combed;
    int64_t vote_ns;    /* durée de la comparaison */
} LmpFrameInfo;

typedef struct {
    int64_t packets;    /* paquets reçus */
    int64_t frames;     /* images rendues */
    int64_t errors;     /* images sautées : paquet refusé, image corrompue (masquage d'erreur) ou perdue */
} LmpStats;

/* Ouvre un décodeur ; threads > 1 : décodage par tranches. extradata (en-tête de séquence) facultatif.
 * NULL en cas d'échec, cause dans err. */
LmpMpeg2 *lmp_mpeg2_open(int threads, const uint8_t *extradata, int extrasize, char *err, int errlen);

/* Décode un paquet. 1 : une image est prête (lmp_mpeg2_info / lmp_mpeg2_copy), 0 : aucune. Jamais d'erreur fatale. */
int lmp_mpeg2_decode(LmpMpeg2 *m, const uint8_t *data, int size, int64_t pts);

/* Fin du flux : rend les images retenues par le réordonnancement, une par appel (1), puis 0. */
int lmp_mpeg2_drain(LmpMpeg2 *m);

const LmpFrameInfo *lmp_mpeg2_info(const LmpMpeg2 *m);

/* Copie l'image prête en plans Y, U, V contigus (pas des lignes : ystride, uvstride ; U et V : (h + 1) / 2 lignes).
 * 0 si copiée, -1 sinon. */
int lmp_mpeg2_copy(const LmpMpeg2 *m, uint8_t *dst, int64_t capacity, int ystride, int uvstride);

/* FEAT-100 S1 — quantificateur de chaque macrobloc (16 × 16 points) de l'image prête, ligne par ligne : 1 (fin) à 112 (grossier).
 * dst : (largeur + 15) / 16 × (hauteur + 15) / 16 octets. 0 si copié, -1 si absent (rien n'est écrit). */
int lmp_mpeg2_quant(const LmpMpeg2 *m, uint8_t *dst, int64_t capacity);

/* FEAT-065 — largeur des contours de l'image prête (amplitude sur 8 points / pente maximale), en dixièmes de pixel, ajoutée aux
 * tableaux : contours vus de haut en bas (vertical), puis de gauche à droite. Une colonne et une ligne sur seize. Durée en ns, -1 sans image. */
#define LMP_EDGE_BUCKETS 60
int64_t lmp_mpeg2_edges(const LmpMpeg2 *m, int *vertical, int *horizontal);

/* Après un saut : oublie les images en cours (le flux reprend à un en-tête de séquence). */
void lmp_mpeg2_flush(LmpMpeg2 *m);

void lmp_mpeg2_stats(const LmpMpeg2 *m, LmpStats *out);
void lmp_mpeg2_close(LmpMpeg2 *m);

/* Décodeurs ouverts (contrôle de fuite des tests A2). */
int lmp_mpeg2_open_count(void);

/* Version (« 9.1 »), ligne configure, licence (« LGPL version 2.1 or later ») et décodeurs présents (« mpeg2video »). */
const char *lmp_mpeg2_version(void);
const char *lmp_mpeg2_configuration(void);
const char *lmp_mpeg2_license(void);
int lmp_mpeg2_decoders(char *buf, int len);

#endif

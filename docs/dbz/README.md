# Branche DBZ de Laser Media Player

`dbz/main` = Laser Media Player (amont : https://github.com/liblaser/LaserMediaPlayer) + intégration
d'une piste audio FLAC externe synchronisée pour les DVD Dragon Ball Z Pony Canyon.

| Branche | Contenu | Règle |
|---|---|---|
| `master` | miroir exact de `liblaser/LaserMediaPlayer` | aucun commit propre ; mise à jour en fast-forward |
| `dbz/main` | `master` + travail DBZ | intégration des releases amont par **merge** |

- Version amont intégrée : [`UPSTREAM_VERSION`](../../UPSTREAM_VERSION).
- Modifications du code amont (`app/`, `external/`, build) : [`SOCLE-PATCHES.md`](SOCLE-PATCHES.md) — à tenir à jour à chaque commit qui en touche.
- Le code DBZ vit dans des modules séparés pour limiter les conflits :
  - `dbz-sync/` (M1) : Kotlin pur — `SyncPolicy` (FlacSync V2.1) et modèles du catalogue, copiés **à l'identique**
    de dbz-dvd-player v4.0.2, avec leurs tests (`./gradlew :dbz-sync:test`, sans SDK Android). Ne pas modifier
    `SyncPolicy.kt` sans décision explicite : le laboratoire vérifie son empreinte.
  - `dbz/` (M2) : partie Android — `FlacSyncEngine` (façade Media3 de `FlacSyncCore`), catalogue SAF, préférences,
    presets vidéo, et (M3) `session/DbzPlaybackController` : logique DBZ d'une lecture (épisode, piste, son du DVD
    coupé pendant un épisode avec FLAC, offsets), portée de `DvdPlayerController` v4.0.2.
- Branchement (M3) : interface générique `app/src/main/.../ext/PlaybackExtension.kt` (une lecture observée, sans
  rien de DBZ — proposable à l'amont) ; chaque flavor fournit `playbackExtensions()` : `stock` aucune, `dbz` la
  session DBZ (`app/src/dbz/.../ext/Extensions.kt`, avec des contrôles minimaux : dossier FLAC, piste, décalage ±50 ms).

## État des commits DBZ
```
git log --oneline master..dbz/main                 # commits DBZ
git diff --stat master dbz/main -- app/ external/  # fichiers du socle modifiés
```

## CI
| Workflow | Rôle |
|---|---|
| `dbz-libvlc-aar.yml` | AAR libVLC + liblaser (arm64, x86_64) depuis les sous-modules épinglés ; release `libvlc-aar-<vlc7>-<libvlcjni7>-<liblaser7>` (+ `bdj-jars.zip`) ; ne reconstruit pas une release existante |
| `dbz-android-ci.yml` | tests unitaires + APK debug avec l'AAR correspondant (repli temporaire : AAR arm64 de dbz-dvd-player) |

## Intégrer une release amont
1. `git fetch upstream && git checkout master && git merge --ff-only upstream/master && git push origin master`
2. `git checkout -b dbz/upstream-<version> dbz/main && git merge <tag-ou-commit-amont>` ; résoudre (activer `git config rerere.enabled true`).
3. Mettre à jour `UPSTREAM_VERSION` (commit, version, sous-modules ; `LIBLASER_COMMIT` si l'amont exige un liblaser plus récent).
4. Pousser : si les sous-modules ont changé, `dbz-libvlc-aar.yml` construit la nouvelle release AAR (1-3 h).
5. Valider avec le laboratoire (`./lab.sh test all`, puis campagne sur appareil), fusionner dans `dbz/main`,
   compléter `SOCLE-PATCHES.md` si besoin.

Aucun média (ISO, FLAC) ni journal d'appareil dans ce dépôt public.

## Lire une image ISO sans lecteur (M4, flavor `dbz`)
Depuis l'app Fichiers : « Ouvrir avec » Laser Media Player DBZ. Ou par adb (fichier dans le dossier de l'app, lisible
sans permission) :
```
adb push DBZ_Vol18.iso /sdcard/Android/data/io.github.manadthan.dbzlaser.debug/files/
adb shell am start -a android.intent.action.VIEW -t application/x-iso9660-image \
  -d file:///sdcard/Android/data/io.github.manadthan.dbzlaser.debug/files/DBZ_Vol18.iso
```
L'image est lue avec ses menus (dvdnav, `dvd:///proc/self/fd/<fd>`) ; le nom du fichier sert de titre du disque
(la session DBZ y reconnaît « DBZ » et le n° de volume).

## Panneau DBZ et sous-titres (M5, flavor `dbz`)
Dans le lecteur, pendant un épisode (commandes affichées), le bouton **« DBZ · VF »** (« DBZ · JP TV », « DBZ · DVD JP », « … · ST ») ouvre le panneau, qui reste ouvert jusqu'à sa fermeture : piste audio
(DVD original / VF / JP TV), décalage audio (±10/±50 ms), **sous-titres**, décalage des sous-titres (±100/±500 ms),
dossier DBZ, télémétrie de synchro. Les réglages DBZ restent dans ce panneau (pas dans les options de LMP).

**Sous-titres externes** : fichiers `.srt`, `.ass`, `.ssa` ou `.vtt` rangés dans le dossier DBZ (avec les FLAC,
sous-dossiers sur 2 niveaux), reconnus au **numéro d'épisode** dans le nom (`DBZ_103_FR.srt`,
`DBZ 103 - Fuji (vostfr).ass`) ; langue lue dans le chemin (fr/vostfr, en, ja). Indépendants de la piste audio :
utilisables avec le son du DVD, la VF ou la piste JP TV. La langue choisie est reprise aux épisodes suivants ; le
décalage est mémorisé par disque, épisode et fichier. Masqués dans les menus du DVD. Un fichier minuté pour
l'épisode seul convient aux titres-épisodes (3..8) ; en « Play All », le début de l'épisode dans le titre (catalogue)
est ajouté au décalage.

## Vidéo (M6, flavor `dbz`)
Panneau DBZ › Vidéo : par défaut **« Comme Laser Media Player »** — aucune option transmise, image identique à LMP
(décodage selon ses options, désentrelacement automatique de libVLC). Au choix : **désentrelacement** (aucun, yadif,
yadif 2×, IVTC) et **décodage MPEG-2 logiciel** (le réglage de dbz-dvd-player v4.0.2 était yadif + logiciel). Transmis à libVLC à l'ouverture du disque (`mediaOptions`) :
un changement s'applique à la **lecture suivante** (cette libvlcjni n'a pas de réglage à chaud). Le filtre de
désentrelacement de libVLC ne s'applique pas aux images décodées par MediaCodec (opaques) : il faut le MPEG-2
logiciel. Le codec logiciel est ajouté à ceux des options de LMP (Options › Lecture), pas substitué. La vitesse du
lecteur reste le réglage de LMP. Le préréglage d'image (couleurs, netteté, overscan, CRT) concerne le shader GL (M7).

## Shader d'image GL (M7, flavor `dbz`)
Panneau DBZ › Vidéo › « Shader d'image GL » : **désactivé par défaut** — la surface vidéo de Laser Media Player n'est
alors pas touchée (image identique à LMP). Activé, pour la **lecture suivante** : l'image passe par
`GlVideoFilterView` + `dbz_enhance.frag` de v4.0.2 (couleur Dragon Box, netteté CAS, deband, overscan, scanlines CRT),
le **MPEG-2 logiciel est imposé** (libVLC dessine alors lui-même dans la surface GL, surbrillances des menus et
sous-titres compris) ; le **préréglage** change à chaud ; dans les menus, réglage sûr (sans overscan ni scanlines,
pour que les touches tombent juste). Le recadrage « plein écran » de LMP ne s'applique pas à cette sortie (image 4:3
centrée). Shaders validés hors ligne (glslang, GLSL ES 3.00).

## Dossier DBZ dans les options (flavor `dbz`)
Options › **Dragon Ball Z** (onglet dédié en paysage/TV, entre « Affiches » et « À propos » ; en portrait, section avant « À propos ») : réglages vidéo (désentrelacement — défaut « Comme Laser Media Player » —, MPEG-2
logiciel, shader d'image GL, préréglage d'image), « Dossier des FLAC et sous-titres » (sélecteur de dossier Android ; choisir un
sous-dossier, Android refuse la racine du stockage et de Download) et « Piste audio préférée » (VF, JP TV, DVD
original). Pris en compte à la prochaine lecture. Le bouton « Dossier DBZ » du lecteur reste disponible.

Depuis le déplacement des réglages vidéo dans les options : le panneau DBZ du lecteur ne garde que le **préréglage
d'image quand le shader est actif** (appliqué immédiatement).

## Diagnostic (flavor `dbz`)
- Le bouton DBZ s'affiche dès qu'un DVD DBZ est reconnu (hors menus), « DBZ · ? » si l'épisode n'est pas identifié ;
  le panneau › Diagnostic indique le label du disque, le volume, le titre libVLC → titre DVD, l'épisode, le dossier,
  les FLAC et sous-titres trouvés et la dernière erreur.
- Journal `Android/data/io.github.manadthan.dbzlaser.debug/files/dbz.log` (à côté de `sync.log`) ; résumé de la
  dernière lecture dans Options › Dragon Ball Z.
- Version : Options › À propos affiche `0.2.1-dbz-<commit>-debug`.

## Épisodes reconnus
- Title 3..8 : un épisode par titre (catalogue, sinon disposition Pony Canyon : Vol. N, Title t → épisode 6(N−1)+t−2).
- **Title 1 « Play All »** : les 6 épisodes enchaînés, 5 chapitres chacun (OP, A, B, ED, aperçu ; 32 chapitres
  sur le Vol. 18). L'épisode est déduit du chapitre (épisode k = chapitres 5k..5k+4) et son début dans le titre sert
  de `titleStartMs` (synchro FLAC et sous-titres) ; mêmes pistes et décalages que l'épisode seul du catalogue.
  Constat RP6 (ISO, menus) : le menu japonais peut lancer un épisode **dans Play All**.
- Title 2 « Marathon » (sans OP/ED) : non pris en charge (le FLAC contient l'OP et l'ED) — bouton « DBZ · ? ».

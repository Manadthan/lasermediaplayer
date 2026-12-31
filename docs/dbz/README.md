# Branche DBZ de Laser Media Player — édition « Laser Media Player Plus »

Le flavor `plus` s'appelle **Laser Media Player Plus** dans le lanceur (M8, demande utilisateur du 2026-12-02) ; ses
boutons et options s'appellent **Avancé** (anciennement « Advanced ») (plus « DBZ » ni « Dragon Ball Z » dans l'interface). Depuis FEAT-010 (2026-12-06),
le code porte des noms génériques : flavor `plus`, modules `:plus`, `:plus-sync`, `:plus-stream`, package
`io.github.manadthan.lmpplus` (voir § Noms génériques). Les identifiants persistés ne changent pas (`applicationId`
`io.github.manadthan.dbzlaser`, préférences `dbz_*`, `dbz.log`) : préférences et dossier choisi sont conservés. Chaque APK est numéroté : [`VERSIONING.md`](VERSIONING.md).

`dbz/main` = Laser Media Player (amont : https://github.com/liblaser/LaserMediaPlayer) + intégration
d'une piste audio FLAC externe synchronisée pour les DVD Dragon Ball Z Pony Canyon.

| Branche | Contenu | Règle |
|---|---|---|
| `master` | miroir exact de `liblaser/LaserMediaPlayer` | aucun commit propre ; mise à jour en fast-forward |
| `dbz/main` | `master` + travail DBZ | intégration des releases amont par **merge** |

- Version amont intégrée : [`UPSTREAM_VERSION`](../../UPSTREAM_VERSION).
- Modifications du code amont (`app/`, `external/`, build) : [`SOCLE-PATCHES.md`](SOCLE-PATCHES.md) — à tenir à jour à chaque commit qui en touche.
- Le code DBZ vit dans des modules séparés pour limiter les conflits :
  - `plus-stream/` (FEAT-004) : Kotlin pur — index d'un ISO de DVD-Video local ou distant (S3, Google Drive) lu par
    plages : UDF / ISO 9660, IFO (titres, chapitres), identité `DVDDiscID` (= `DiscInfo.discId`), état CSS, JSON
    versionné, préremplissage du cache de clés libdvdcss (supprime le balayage CSS d'un ISO déchiffré lu en flux).
    Tests : `./gradlew :plus-stream:test` (image synthétique ; `-Pplus.stream.iso=<ISO>` ajoute le test sur un vrai
    ISO). Outil : `./gradlew :plus-stream:installDist` puis `plus-stream/build/install/plus-stream/bin/plus-stream <ISO|URL>`.
    FEAT-005 : `LocalIsoServer` (HTTP sur 127.0.0.1) présente l'ISO distant à VLC à travers `CachedSource` — blocs de
    1 Mio, plages bornées vers la source (≤ 4 à la fois), cache mémoire 32 Mo + disque 2 Go (LRU, dossier par identité
    d'index), lecture anticipée séquentielle (une requête à la fois, fenêtre bornée d'après la latence mesurée de la
    source : 2 Mio en Wi-Fi, ~5 Mio sur Drive, ≤ 8 Mio ; chaque bloc servi dès son arrivée), plages du menu
    d'abord (`DvdIndex.menuCritical`), reste de la tête en arrière-plan bloc par bloc, erreur en 15 s si la source se
    tait. Outil : `plus-stream serve <ISO|URL> --index … --cache …`. **Côté VLC** (FEAT-006) : ouvrir l'URL locale avec
    l'option `:prefetch-buffer-size=256` (Kio) — le serveur fait la lecture anticipée ; avec le tampon par défaut
    (16 Mio), le filtre `prefetch` de VLC lit loin devant et retarde les sauts de dvdnav (ouvertures à 2,7 s au lieu de
    1,5 s sur Drive simulé).
    FEAT-005b : après la tête, les débuts de chapitres (`DvdIndex.chapterBlocks`, 1 bloc par début, ≤ 32 Mo) sont
    préchargés en fond (sur une source à latence élevée comme Drive : jusqu'à 3 requêtes en parallèle, ≤ 4 au total ;
    à débit limité comme la 4G : une seule, quand l'avance de lecture est pleine, et préemptée par toute lecture
    attendue par VLC). Un bloc en cours de réception est servi par morceaux de 64 Kio ; un saut au milieu d'un bloc
    absent part de sa position (le début du bloc vient ensuite) ; un saut de chapitre annule la lecture anticipée
    devenue inutile. `LocalIsoServer.close()` ferme la source : files vidées, requêtes en cours coupées (fin de
    lecture). Banc : `serve --close-on-stdin`.
    FEAT-006a1 : source **compatible S3** (S3, Backblaze B2) sans SDK — `SigV4` (en-tête et URL présignée, vérifiée
    sur les exemples AWS), `S3Client` (test, ListObjectsV2 paginé, erreurs typées identifiants / bucket / réseau /
    autre, jaquette `<nom>.jpg|.jpeg|.png` et index `<nom>.idx` posés à côté de l'ISO, jaquette en cache par ETag),
    `CloudOpener` (index local, sinon celui du bucket, sinon indexation ; invalidé si taille ou ETag changent ; cache
    par blocs ; clés libdvdcss préremplies ; serveur local) → `CloudPlayback` (URL, options VLC, étiquette et
    `discId`). Compatible Android 6 (`Completion` au lieu de `CompletableFuture`, pas de `readNBytes`). Côté Plus :
    `app/src/plus/.../ext/CloudImage.kt` en fait une `PlaybackRequest` (image = URL `http://127.0.0.1`, lue telle
    quelle par `PlayerController`) et ferme le serveur avec le lecteur. Outil : `plus-stream cloud list|serve`
    (source par variables `LMP_S3_*`, clé secrète jamais en argument ni affichée).     FEAT-006a2 (écrans) : logique hors Compose dans `plus-stream/.../library/` — `CloudLibrary` (écran, focus et
    message de chaque état : Source, grille de jaquettes, erreurs, attente > 1 s, annulation, ISO chiffré, retour du
    lecteur), `SourceForm` (champs, 1er champ vide, région déduite), `SourceStore` (source chiffrée au repos) ;
    `LinkWatch` : réseau perdu pendant la lecture → le serveur local réessaie 30 s, sinon la lecture s'arrête ;
    `Cancellation` (Retour pendant l'ouverture). Côté Plus : `ext/CloudLibraryUi.kt` (bouton « Bibliothèque cloud » de l'en-tête depuis FEAT-012,
    écrans plein écran), `ext/CloudLibraryHost.kt` (S3, Android Keystore AES-GCM,
    une bibliothèque par processus), `ext/CloudImage.kt` (reprise par `discId`, bandeau « Connexion perdue »).
    FEAT-060 (copie d'un CD audio vers Google Drive) : package `cd/` — `CdToc` (READ TOC → pistes audio, identifiant
    MusicBrainz), `FlacWriter` (encodeur FLAC sans perte en Kotlin pur), `CdCopy` (`CD/<Artiste> - <Album>/`, une piste à la
    fois, `album.json` en dernier, reprise par piste) ; chaque fichier envoyé porte la propriété Drive `lmpCd` : un fichier
    sans elle (illustration posée par l'utilisateur) n'est jamais remplacé ni effacé. `CdFiles.isInCd` : les fichiers des CD
    ne sont jamais des médias de DVD, dans Plus comme dans Light. Lecture des secteurs : `NativeCd` (`plusdisc.c`).
    FEAT-067 : dans un album de plusieurs disques (parution MusicBrainz), le dossier finit par ` (Disque 2)` et `album.json` porte en plus
    `discNumber`, `discCount`, `discTitle` (facultatifs, `format` reste 1) ; rien n'est ajouté si le numéro n'est pas connu.
    Réglage « Dossier de copie des CD audio » (`UserPrefsStore.cdFolder`) : dossier « CD » ou celui qui le contient ; vide : bibliothèque.
  - `plus-sync/` (M1) : Kotlin pur — `SyncPolicy` (FlacSync V2.1) et modèles du catalogue, copiés **à l'identique**
    de dbz-dvd-player v4.0.2, avec leurs tests (`./gradlew :plus-sync:test`, sans SDK Android). Ne pas modifier
    `SyncPolicy.kt` sans décision explicite : le laboratoire vérifie son empreinte.
  - `dbz/` (M2) : partie Android — `FlacSyncEngine` (façade Media3 de `FlacSyncCore`), catalogue SAF, préférences,
    presets vidéo, et (M3) `session/PlusPlaybackController` : logique DBZ d'une lecture (épisode, piste, son du DVD
    coupé pendant un épisode avec FLAC, offsets), portée de `DvdPlayerController` v4.0.2.
- Branchement (M3) : interface générique `app/src/main/.../ext/PlaybackExtension.kt` (une lecture observée, sans
  rien de DBZ — proposable à l'amont) ; chaque flavor fournit `playbackExtensions()` : `stock` aucune, `plus` la
  session DBZ (`app/src/plus/.../ext/Extensions.kt`, avec des contrôles minimaux : dossier FLAC, piste, décalage ±50 ms).

## LMP Light (FEAT-030a, 2026-12-19)
Seconde appli du même arbre (décision 12 du labo) : lecture des ISO de DVD **depuis Google Drive**, vidéo MPEG-2
décodée par MediaCodec (Media3), **sans libVLC ni FlacSync** ; cible Galaxy Tab S3 (Android 9). LMP Plus reste l'appli
du lecteur USB et de la copie DVD → ISO. Aucun fichier amont touché hors de la ligne `include` de `settings.gradle.kts`.
- `light-core/` : Kotlin pur (Animal Sniffer API 28) — `LightDisc` (UDF / IFO / PGC / cellules, épisodes Pony Canyon
  de `plus-sync`), `EpisodeTimeline` (cellules recalées par leurs packs NAV), `VobDemuxer` + `Mpeg2EsParser` (PES vidéo
  `0xE0`, PTS par GOP d'après `temporal_reference`, drapeaux progressif / TFF / RFF), `DecoderRule` (matériel ou
  logiciel d'après le nom), `LightStatsWindow` (lignes `Lecture bilan`), `DriveBrowser` (dossiers Drive).
  Tests : `./gradlew :light-core:test` ; `-Plight.iso=<ISO Vol. 18> -Plight.cells=<tools/dvd_cells.py --json>` ajoute
  A1 / A2 sur l'ISO de référence.
- `light/` : appli `io.github.manadthan.lmplight` (`.debug` en debug), minSdk 28, vues Android simples ; connexion
  Google par navigateur (`GoogleOAuth`, ID client « appli de bureau », secrets chiffrés par le Keystore) ;
  `EpisodeDataSource` (plages HTTP sur les seules cellules de l'épisode ; flux à blocs depuis FEAT-030c) + `EpisodeExtractor` (Media3) ; journal
  `light.log`, écran « Décodeurs », export `info.txt` + `light.log`. Numérotation : `0.1.0-light.<n>-<commit>`, `n` =
  celui de Plus pour le même commit. APK : `LMPLight-<version>.apk` (release R8 ≈ 1 Mo).
- Accueil par série (FEAT-047) : `light-core/LightSeries.kt` range les ISO (choix de l'utilisateur, sous-dossier Drive, volume
  DBZ ou coffret des films `MovieBox.kt`, nom sans « SEASON / DISC / VOL n », préfixe numéroté, « Autres DVD »), nomme les
  disques et calcule « Reprendre » ; `light/LightHome.kt` affiche rangées, grille et recherche (RecyclerView). Choix gardés
  dans les préférences : `series_name|`, `series_disc|<identifiant Drive>`, `series_naming|` ; historique local
  `last_played|<isoKey>` et `played_at|<isoKey>`, non synchronisés.
  Image (FEAT-044) : filtres sur les pixels exacts du DVD, recadrage (SMPTE + overscan) dans la seule passe écran
  (`RenderGeometry`) ; primaires EBU en 576 lignes, SMPTE-C sinon ; journal `Rendu bilan` (temps GPU par passe, images
  remplacées ; repli si > 2 % des images dépassent 33,3 ms, GPU compris, images redessinées exclues) et `Affichage bilan` (régularité estimée).
  DVD entrelacés (FEAT-045) : `FieldChooser` garde, 9 images à l'avance, la trame qui rend le mouvement régulier ; `FieldHistory`
  dit si l'image d'avant est comparable (saut, coupe, progressif : non). `yuv_motion.frag` fait une carte de mouvement par blocs de
  8 × 8, puis `yuv_render.frag` compilé avec `#define HISTORY` affiche les deux trames dans les zones fixes et reconstruit les zones
  mobiles depuis une seule. Shader ou texture refusé : une seule trame partout. Journal : `Trame bilan`, `Peigne bilan`.
  Grain (FEAT-046), `Anime 90s` : `grain_temporal.frag` mélange l'image à la précédente déjà débruitée là où rien
  ne bouge, avant les autres filtres ; deux textures `RGB10_A2`. `GrainHistory` (light-core) décide : départ, mélange, image
  redessinée. Shader ou texture refusé : sans débruitage temporel. Journal : `Grain bilan`.
  Images entrelacées (FEAT-064) : même passe après le désentrelacement, puis lissage large des aplats : `anime90s_source.frag` compilé avec `#define WIDE`
  (13 lectures par point ; un point suit le chemin « aplat » ou le chemin « contour », jamais les deux).
- **Piqué vertical** (FEAT-065, `Anime 90s`) : `SoftEdges` (light-core) compare la largeur des contours dans les deux sens, mesurée par le décodeur
  (`lmp_mpeg2_edges`). Disque mou en hauteur seulement (Dragon Ball Kai) : `anime90s_source.frag` compilé avec `#define VERTICAL`, force progressive,
  bornée aux lignes voisines. Jamais sur une image désentrelacée, ni sur un générique déjà net (largeur verticale sous 2,4 px). Journal : `Piqué bilan`.
- **Image suivante** (FEAT-099) : une image est dessinée dès que la suivante est décodée (`NextImage`, light-core), au plus tard à l'heure
  d'avant. Variante `NEXT` de `yuv_motion.frag`, `yuv_render.frag` (l'autre trame est prise du côté où la trame gardée ne change pas, refusée si
  elle fait une dent de peigne) et `grain_temporal.frag` (grain réduit dès la 1re image d'un dessin). Sans suivante (coupe, pause, saut,
  fin) : rendu d'avant. Une image entière (« même dessin ») isolée est décidée zone par zone, une suite le reste (`FieldChooser.sameRun`). La page
  web chronomètre ce chemin à la préparation et s'en passe au-delà de 20 ms (`affordsNext`). Journal : `Peigne bilan … avec_suivante= détail_complet=`.
- **Compression** (FEAT-100, `Anime 90s`, images entières) : `lmp_mpeg2_quant` donne le quantificateur de chaque macrobloc, porté par
  `supplementalData` du tampon (page web : à la suite des plans) jusqu'à `uQuant` d'`anime90s_source.frag` : bloc fin épargné, bloc grossier plus nettoyé.
  Tramage de la passe 2×, budget de repli de 40 ms en 576 lignes, `glInvalidateFramebuffer` avant chaque passe entière.
- **Grain « Fort »** (FEAT-101, `Anime 90s`, appli Android ; réglage, fort au départ) : `anime90s_source.frag` compilé avec `#define WIDE` + `STRONG` : bords de blocs
  effacés d'abord, puis lissage des aplats sur deux anneaux ; mélange dans le temps 0,68 au lieu de 0,60. Trop lent : grain normal, puis `Léger`. Page web : inchangée.
- **Anime4K dans l'appli** (FEAT-102) : profil après `Anime 90s`, pour appareils plus puissants que la Tab S3. `Anime4kNets` (light-core) décrit les réseaux, `Anime4kChain` les
  dessine ; shaders de Plus et de la page web copiés au build (`anime4kAssets`), licence MIT dans `assets/licenses/`. Un programme préparé par image, derrière `Anime 90s`.
  Moyen → allégé → `Anime 90s` si l'appareil ne suit pas, niveau gardé ; « Complet » reste, même trop lent.
- **Repli automatique** (FEAT-103, appli Android) : un temps de calcul long ne suffit plus, car le GPU ralentit de lui-même quand il a le temps ; il faut aussi que des images manquent
  (plus de 2 % remplacées ou plus de 5 % d'intervalles irréguliers, hors préparation du filtre et curseur « Avant / Après »). Réglage « Repli automatique : Non » : le filtre choisi reste toujours.
- **Film / série** (FEAT-106, appli Android) : filtre pour prises de vue réelles, entre `Léger` et `Anime 90s`. Débruitage dans le temps (0,60), `film_sharpen.frag` à la définition du
  DVD (netteté atténuée sur le grain, bornée aux voisins ± 5/255, primaires NTSC ou PAL), `fsr_easu.frag` de Plus copié au build (AMD FSR 1.0, licence MIT dans `assets/licenses/`), puis
  netteté de `light.frag`. Aucun lissage : il efface la peau. Couleurs du disque. Trop lent ou refusé : allégé (sans FSR, netteté du DVD plus forte), puis `Léger`. Compilé au premier usage.
- **Film / série dans la page web** (FEAT-108, `light-web/` seul) : même chaîne, mêmes shaders et mêmes réglages (`FILM` de `src/core/image.ts` = `FilmFilterParams`). Complet → allégé → `Léger` ; l'ordre des
  replis est écrit (`BELOW`), il ne suit plus celui du menu. Shaders préparés avant la lecture, comme ceux des autres filtres.
- **Anime4K dans la page web** (FEAT-098, `light-web/` seul) : filtre proposé après `Anime 90s`, dont il reprend le débruitage, le nettoyage et les couleurs.
  Trois niveaux : moyen au départ (Restore + ×2, taille M, shaders de Plus), allégé (Restore M seul) puis `Anime 90s` si l'appareil ne suit pas ; complet
  (taille VL, `light-web/shaders/`) gardé même trop lent. Niveau au choix dans « Filtre ». Préparé un programme par image affichée, derrière le filtre d'avant ; le niveau qui a tenu est gardé par appareil.
- **Images entières** (FEAT-064, tous profils) : des disques sont marqués entrelacés alors que leurs deux trames viennent du même instant. `WholeFrames`
  (light-core) le reconnaît d'après la comparaison de trames du décodeur (`lmp_mpeg2.c`) : 25 images en mouvement sans peigne pour commencer, une seule
  image douteuse pour arrêter (5 en 25 images après 10 s de preuves), jamais une image douteuse ou pas encore comparée. Journal : `entières=N` à la fin de `Trame bilan`.
  Affichage calé (FEAT-045b) : `VsyncScheduler` (light-core) vise le rafraîchissement le plus proche de l'heure du son ; le
  lecteur remet l'image ≈ 75 ms avant, `LightVideoView` la programme (`eglPresentationTimeANDROID`). `Affichage bilan` relit
  l'heure réelle d'affichage (`lmp_display.c`, `EGL_ANDROID_get_frame_timestamps`) et compte les images mal placées.
- Dos de la boîte (FEAT-051) : image `<nom de l'ISO>-back.jpg|.jpeg|.png` (ou `<discId>-back`, `<étiquette>-back`) dans le dossier
  des ISO, 15 Mo au plus. `light-core/BackCover.kt` (recherche dans la liste déjà lue, `ZoomGeometry`), `light/BackCoverViews.kt`
  (vignette sur la page du DVD, plein écran) ; téléchargé avec le disque hors-ligne, jamais pris pour la jaquette avant.
  Image du disque (FEAT-053) : mêmes règles avec `-disk` (ou `-disc`), sous le dos en paysage, à côté en portrait.
- **Coffrets (FEAT-066, Light)** : `light-core/BoxSets.kt` réunit en une case les disques d'une même saison ou d'un même coffret (`BoxShelf`,
  jaquettes comparées par le MD5 de la liste Drive, aucune requête) et les CD d'un même album (`CdShelf`, numéro lu dans `album.json`
  — `discNumber`, `discTitle`, FEAT-067 — sinon à la fin du nom du dossier, ou d'abord là s'il a été renommé, FEAT-104). Jamais d'office : volumes DBZ, « Autres DVD ». Choix de
  l'utilisateur dans `BoxStore` (`box_disc|…`, `box_cd|…`). Page d'un coffret de DVD dans `LightHome`, de CD dans `CdAlbumView`.
- **CD audio (FEAT-061, Light)** : `light-core/CdLibrary.kt` trouve les CD copiés par Plus (`CD/<Artiste> - <Album>/album.json`) dans la
  liste déjà lue, leurs images (`front` sinon `cover.jpg`, `back`, `disc` ou `disk`), la file de lecture, la reprise et les nouveaux
  essais ; `album.json` gardés dans `cache/cd/`. `light/CdMusic.kt` : un lecteur Media3 par processus, toutes les pistes dans une seule
  liste, 2 min d'avance ; `CdService.kt` : service de premier plan, notification et session média d'Android (sans `media3-session`) ;
  `CdViews.kt` : page de l'album. Un épisode ou un menu DVD arrête la musique.
  Réglage `LightSettings.cdFolder` (« CD » ou le dossier qui le contient) : les CD ne sont alors cherchés que là. Tests : `CdLibraryTest`, `CdFlacTest`.
  Dossier renommé sur Drive (FEAT-104) : son nom devient le titre et donne le numéro de disque ; il est comparé à celui de la copie
  (`CdNames.folder`). Seul un numéro ajouté ou changé : le titre d'`album.json` reste. Même règle dans la page web (`light-web/src/core/cd.ts`).
- Coffret des films (FEAT-047) : `light-core/MovieBox.kt` nomme aussi les titres DVD sur la page du disque, dans le lecteur et dans
  « Reprendre ». Les films sont les premiers titres, seuls à dépasser 35 min ; sinon les titres gardent « Titre n ».
- **Nom des épisodes des autres DVD (FEAT-107, Light et page web)** : `DiscTitles` (`light-core`) et `src/core/titles.ts` (`light-web`) lisent
  la même table, `light-core/src/main/resources/io/github/manadthan/lmplight/core/disc-titles.json` : 59 disques, clé = `discId` (deux disques différents
  peuvent porter la même étiquette). `titles` : n° de titre → nom ; `order` : ordre des épisodes s'il n'est pas celui du DVD ;
  `episodes` et `starts` : chapitre où commence chaque épisode d'un titre qui contient tout le volume (Saint Seiya). Un disque ou un titre
  absent garde « Titre n ». La clé de reprise reste le n° de titre. Tests : `DiscTitlesTest`, `titles.test.ts`, `pagetitles.test.ts`.
- **Attentes inutiles (FEAT-054, Light)** : `AddressScout` (`light-core`) sonde IPv6 et IPv4 avant la première connexion à Google ;
  si IPv6 est muet, les connexions passent par un relais local limité aux serveurs Google (tunnel, chiffrement de bout en bout).
  Branché par `HttpRoute` (`plus-stream`), sans effet dans Plus. `LogWriter` écrit `light.log` sur un fil à part.
- **VF FLAC des films (FEAT-056, Light)** : `FilmTracks` (`light-core`) cherche la piste par disque et n° de titre dans un catalogue
  `generic` du dossier des FLAC, jamais par nom ; un fichier « Movie nn » n'est proposé à aucun épisode. La VF et les pistes du DVD
  sont proposées ensemble ; le choix du DVD est gardé dans la reprise du film (`dvd:<flux>`), pas dans la préférence des épisodes.
  Image sans VF (début du film, palier qui recule de plus de 300 ms) : `FlacTimeMap(silences = true)` ajoute un silence à l'horloge et
  `SilenceExtractor` insère des trames FLAC de silence (`FlacSilence`) ; `SilenceEdges` adoucit les bords (5 ms). Épisodes inchangés.
  Tests avec les vrais fichiers : `LMP_FILM_CATALOGS`, `LMP_FILM_DISCS`, `LMP_FILM_FLAC`.
- **Dossier des sous-titres (FEAT-057, Light)** : réglage `LightSettings.subtitleFolder` ; défini, les SRT/VTT ne sont cherchés que là
  (et dans ses sous-dossiers) ; absent, dans le dossier des FLAC comme avant. Catalogues : toujours dans le dossier des FLAC.
  Dossier illisible : message sur la page du disque, lecture et FLAC inchangés.
- **Dossiers de Drive (FEAT-087)** : `<série>/<coffret>/x.iso`, comptés après le dernier dossier de rangement (`DVD`, `ISO`…). Le 2e dossier fait le
  coffret et lui donne son nom (`DiscSlot.folder`, clé `f:<nom>`), sans condition d'image ni de nom ; numéros propres à chaque coffret. Un seul
  niveau : règles de FEAT-066. Même règle dans `light-web/src/core/library.ts` ; cas communs : `light-web/test/library/niveaux.txt`.
- **Vues de l'accueil (FEAT-109, Light)** : `light-core/HomeShelf.kt` (Kotlin pur) range toute la bibliothèque en cases (coffret, disque seul, CD) et
  répond à la recherche (titre, artiste, titre ou numéro d'épisode, film), aux filtres (DVD / CD ; en cours / non vus / téléchargés) et aux tris (nom,
  dernier lu, ajout récent). `LightHome` l'affiche en « Grille » ou en « Liste » ; « Rangées » est l'accueil par série de FEAT-047. L'en-tête reste à
  l'écran. Vue et tri gardés dans `home_view` et `home_sort` (Grille, Nom au départ) ; recherche et filtres ne sont pas gardés.
  Date d'ajout et identifiant de disque (`createdTime`, propriété `discId`) viennent de la même requête Drive que la liste, et de son cache.
  Sans rang choisi, les coffrets d'un dossier suivent le numéro porté par leurs disques (`…_S3_D1` → 3) si chacun en a un seul ; même règle dans
  `light-web/src/core/library.ts`, cas communs : `light-web/test/library/numeros.txt`.
- **Vues de l'accueil dans la page web (FEAT-110, `light-web/` seul)** : `src/core/home.ts` porte `HomeShelf.kt`, qui fait foi ; égalité vérifiée par `test/home.test.ts` contre l'export
  `WebReferenceTest.exportHome` (cas communs : `light-web/test/home/cas.txt`). Toute règle de case, de tri ou de recherche se change des deux côtés. Date d'ajout et `discId` lus dans la même demande
  à Drive. Le point de reprise d'un CD (`lmp.cd-resume`) porte la date de l'écoute, comme `CdResumeStore`.
- Dragon Ball GT (FEAT-052) : `light-core/GtBox.kt` reconnaît les disques 1 à 12 (`DBGT_01`, « Dragon Ball GT 02 ») par l'étiquette ou
  le nom de l'ISO ; épisodes 1 à 64 sur les disques 1 à 11 si la disposition est celle attendue, sinon DVD quelconque. Fichiers
  associés : `DBGT_005_FR.srt|.flac` ou `DBGT_01_T07_FR.srt`, jamais mélangés à ceux de DBZ. **La progression d'un disque GT
  garde le n° de titre DVD comme clé** (`EpisodeRef.episode`), le n° d'épisode montré est `EpisodeRef.number`.
- **Dragon Box US (FEAT-062)** : `light-core/UsBox.kt` reconnaît les 42 disques Funimation (`DRAGON_BOX_S1_D1`) par l'étiquette ou le nom de
  l'ISO. Leurre = titre de plus d'une heure dont des cellules se répètent ou reculent ; les épisodes sont découpés (5 chapitres chacun) dans
  le titre complet qui a le plus de chapitres, sans les cellules courtes d'avant le générique (`EpisodeRef.skipCells`). Disposition
  inattendue : liste de titres sans les leurres. FLAC proposé seulement si un catalogue de ce `disc_id` le règle. **Clé de progression :
  1000 + n° d'épisode**. Son du DVD : japonais au départ, choix gardé d'un épisode à l'autre. Test réel : `us/DRAGON_BOX_S1_D1.entetes.iso`.

### Android TV et télécommande (FEAT-068, 2026-12-25)
Même APK que la tablette ; tout dépend de `Tv.on` (`UI_MODE_TYPE_TELEVISION`), faux sur tablette, où rien ne change.
- Règles en Kotlin pur, `light-core/TvRemote.kt` : `TvPlayerKeys` (touches du lecteur selon l'état des commandes), `TvFocusRule`
  (élément qui reçoit le focus à l'arrivée et au retour, voisin haut / bas dans l'accueil).
- `light/TvFocus.kt` : contour du focus, focus placé après chaque écran refait. Un nouvel écran n'a rien à faire ; `Tv.mark(vue, clé)`
  désigne son contenu principal et le retrouve au retour. `LightHome.nextRow` : haut / bas entre rangées (RecyclerView seul perd le focus).
- Lecteur : `MainActivity.playerKey`. Verrouillage et gestes masqués ; appui long = OK maintenu.
- Vidéo : décodeur intégré même si l'appareil a un décodeur MPEG-2 (sinon ni désentrelacement ni profils).
- Son : `onNoSound` prévient si l'appareil ne sait lire aucune piste (MPEG : décodeur de l'appareil ; AC-3 : ci-dessous). DVD quelconque : piste française d'abord.
- Bannière vectorielle `drawable/banner.xml` (pas de PNG dans Light, `LightThemeResourcesTest`).

### Décodeur AC-3 intégré (FEAT-105, 2026-12-29)
La Retroid Pocket 6 n'a aucun décodeur `audio/ac3` MediaCodec : le son des DVD arrêtait la lecture (`ERROR_CODE_DECODER_INIT_FAILED`).
MediaCodec garde la priorité ; sinon `Ac3AudioRenderer` (Media3 `DecoderAudioRenderer`, après `MediaCodecAudioRenderer` dans `LightRenderersFactory`).
- `Ac3Framer` (light-core) : trames entières et datées, car les paquets du DVD les coupent n'importe où. `lmp_ac3.c` : une trame → 1 536 instants
  stéréo 16 bits, 5.1 réduit avec les niveaux du disque, silence si elle est illisible (la durée du son ne change jamais).
- Menus DVD : `MenuAc3Audio` passe au même décodeur quand MediaCodec échoue.
- `EpisodePlayer.selectDvdAudio` n'impose jamais à Media3 une piste illisible ; une piste choisie est toujours imposée, la première aussi.
- Journal : `Son décodeur=…`, `Son du menu décodeur=…` ; ligne `son AC-3 : …` dans `info.txt`. Essais : `Ac3Test`, `Ac3DecoderTest`.

### Décodeur MPEG-2 intégré (FEAT-030a2, 2026-12-19)
La Galaxy Tab S3 n'a aucun décodeur `video/mpeg2` MediaCodec. Light choisit (`VideoDecoderRule`, light-core) : MediaCodec
s'il existe (chemin de FEAT-030a), sinon le **décodeur intégré**, sinon le message « Décodeur intégré indisponible (cause) ».
- `light/ffmpeg/build.sh` : FFmpeg **9.1** depuis l'archive officielle épinglée par SHA-256, configuré
  `--disable-everything --enable-decoder=mpeg2video --enable-decoder=ac3` (sans programmes, réseau, avformat, swscale ; ni GPL ni nonfree),
  statique PIC, pour `android-arm64` (NDK 29.0.14206865) et l'hôte ; cache hors Git `$LMP_FFMPEG_CACHE`
  (défaut `~/.cache/lmplight-ffmpeg`, mis en cache par la CI). Appelé par Gradle (tâches `ffmpegAndroid`, `ffmpegHost`).
- `light/src/main/cpp/` : `lmp_mpeg2.c` (cœur C, sans JNI) + `lmp_jni.c` → **`liblmplight.so`**, seule bibliothèque
  native de Light (arm64-v8a), n'exporte que le JNI. Même code compilé pour l'hôte (`:light:hostNative`) : tests JVM
  `Mpeg2ReferenceTest` (A1 : 1re minute de l'ép. 103 = `ffmpeg -f framemd5`, avec `-Plight.iso`) et
  `Mpeg2RobustnessTest` (A2 : image tronquée, GOP ouvert après un saut, 10 000 paquets aléatoires, fuites).
- `light/.../mpeg2/` : `Mpeg2Decoder` (`SimpleDecoder`, 2 threads par tranches), `Mpeg2VideoRenderer`
  (`DecoderVideoRenderer`), rendu `VideoDecoderGLSurfaceView` (YUV → RVB en GL) ; images abîmées sautées et comptées.
- Journal : `Lecture décodeur=…`, et chaque `Lecture bilan` ajoute `décodeur=`, `décodage_med=` / `décodage_p95=`
  (temps de décodage par image de la fenêtre) et `erreurs_décodage=`.
- **Licence** : FFmpeg 9.1, LGPL 2.1 or later — sources : <https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz>
  (SHA-256 `1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433`). L'APK contient le texte de la licence et
  l'origine des sources (`assets/licenses/`) ; l'écran « Décodeurs » et `info.txt` le rappellent. FFmpeg est lié dans
  une bibliothèque dynamique dont tout le code (glue JNI, script de build) est public ici : elle peut être reconstruite
  avec un FFmpeg modifié.

### Son FLAC maître (FEAT-030b)
Light lit la **VF ou la JP TV** en FLAC, calée sur l'image, **sans FlacSync** (ni PLL, ni changement de vitesse, ni recalage) :
- **Une seule chaîne** ExoPlayer : `MergingMediaSource(vidéo, FLAC)` ; l'horloge est le rendu audio du FLAC
  (`MediaCodecAudioRenderer`, `audio/flac`) ; le FLAC est coupé à la fin de la vidéo (`ClippingMediaSource`), plus court
  il laisse la vidéo finir en silence. Ordonnancement dynamique de media3 désactivé (piège APK 209-222 de Plus).
- **Catalogue appliqué à l'image, jamais au son** : `FlacTimeMap` (light-core) = `round(t × rate_factor) +
  effectiveOffsetMs(t)` (formule de `SyncPolicy.computeTargetFlacMs`, sans dépendre du moteur) ; `EpisodeExtractor`
  horodate chaque image à cet instant FLAC. Aux paliers (`segment_offsets`) : palier qui avance → l'image précédente reste
  affichée Δ de plus ; palier qui recule → `FrameScheduler` marque les images qui précéderaient la dernière affichée
  (`FrameSkips`) : décodées (références) mais pas présentées (`LightVideoRenderer` / `Mpeg2Decoder`).
- **FLAC par plages** : `DriveFileDataSource` (`alt=media` + `Range` ; flux à blocs + cache disque depuis FEAT-030c), extracteur FLAC de Media3 (recherche par
  `SEEKTABLE`) ; une seule piste décodée à la fois ; changement de piste = chaîne reconstruite à la même position.
- **Pistes** : `EpisodeTracks` — catalogue (`*.catalog.json` du dossier Drive + `default_catalog.json` de Plus copié au
  build, `CatalogMerger`), puis fichiers `DBZ_<ép>_*` du dossier (décalage 0) ; fusion `TrackRules.mergeTracks`
  (plus-sync, déplacée de `CatalogRepository` qui la délègue). Préférence globale = dernier choix, sinon
  `default_track_preference`. Aucun FLAC → « Pas de piste FLAC pour l'épisode N dans <dossier> ».
- **Navigation** : barre au toucher (pause, ±10 s, chapitres Pony Canyon avec la règle des 3 s, curseur, « Piste ») ;
  `EpisodeChapters` / `Jumps` (light-core). **Reprise** : `ResumeStore`, clé `DVD_VIDEO|<discId>` (= Plus, FEAT-020),
  enregistrée toutes les 10 s et à la sortie, effacée dès l'aperçu, rien sous 10 s.
- **Journal** : `Piste …`, `Synchro bilan … écart_med= écart_p95= écart_max= signé_med= images= piste= palier=` toutes
  les ~25 s (écart = horodatage de l'image − horloge audio à l'affichage, `SyncProbe`), `Saut <type> … terminé en N ms`.
- Tests JVM : `FlacMediaTest` (A1 : instant FLAC de chaque image = `computeTargetFlacMs` ± 1 ms, titre et Play All, après
  un saut ; A6 : chapitres / sauts), `FlacChainTest` (A2 : horodatages de l'extracteur réel ; A3 : FLAC servi par un faux
  Drive à plages), avec `-Plight.iso` et `-Plight.flac` ; `EpisodeTracksTest`, `ResumeStoreTest`, `FlacTimeMapTest`.

### Flux optimisé (FEAT-030c)
Les octets passent **directement de Drive à Media3** (pas de serveur HTTP local), par blocs de 128 Kio, sur les **plages
exactes** de l'épisode (secteurs des cellules) et du FLAC de la piste ; aucune requête pour un bloc en mémoire ou en route.
- `light-core` : `FluxPolicy` (défauts Q1-Q6 : lecteur prêt à 2 s, départ de l'image et du son à 6 s (FEAT-048), mise en mémoire sous 2 s / reprise à 10 s, avance visée
  50 s, borne mémoire 96 Mo = 80 Mo de blocs + 16 Mo de tampon Media3, cache disque FLAC 300 Mo LRU, nouveaux essais
  1 s / 2 s / 4 s, réseau perdu après 30 s) ; `FluxEngine` (décisions sans fil ni horloge : bloc urgent d'abord, puis le
  flux le moins en avance, puis le reste du FLAC ; éviction derrière au-delà de 15 s, puis devant au-delà de la cible) ;
  `FluxRunner` (2 requêtes d'anticipation + 1 urgente, lecture bloquante, `DriveRangeFetcher` : 401 → jeton renouvelé
  une fois ; 401 après renouvellement / 403 `downloadQuotaExceeded` → message ; 5xx / délai → nouvel essai ;
  `EpisodeRangeFetcher` : plage virtuelle → plages de l'ISO) ; `FlacDiskCache` / `DiskStorage` (seul écrit sur disque) ;
  `BufferGate` (le lecteur entier s'arrête et repart : image et son ensemble) ; `ThroughputMeter` (débit des 5 dernières
  secondes de réception). Avance = tampon de Media3 (dernier échantillon chargé, `Loaded`) + contigu en mémoire après sa
  position de lecture.
- `light` : `FluxDataSource` (remplace `EpisodeDataSource`), `FlacDataSource` sur le flux FLAC, `DefaultLoadControl`
  10-15 s / 16 Mo / 2 s / 10 s ; « Mise en mémoire… n % », « Réseau perdu » + Réessayer / Retour, « Reconnexion à
  Google nécessaire » + « Se reconnecter », message de quota.
- Journal : `Réseau démarrage 1re image en N ms lus_avant= requêtes= débit=`, `Réseau bilan 25 s débit= avance_vidéo=
  avance_flac= reçus= requêtes= nouveaux_essais= mises_en_mémoire= (ms) mémoire= cache_flac=`, `Réseau mise en mémoire` /
  `Réseau reprise …`, `Réseau bilan total`.
- Tests : `FluxTest` (light-core : Q1-Q6, porte, débit, cache disque LRU, moteur, coupures 10 s / 60 s, 503) ;
  `FluxMediaTest` (:light, `-Plight.iso -Plight.flac`) : faux Drive (vrai ISO + vrai FLAC, 20 Mbit/s, RTT 80 ms, pannes
  401 / 403 / 503 / délai) avec le vrai `FluxRunner` et les vrais extracteurs (A1, A6), et simulateur à horloge simulée
  (vrai `FluxEngine`, vraie `BufferGate`, modèle du chargement de Media3 ; A1-A6 sur l'épisode complet).

### Bibliothèque et confort (FEAT-030d)
- **Bibliothèque** (accueil) : grille des volumes du dossier des ISO (3 colonnes en paysage, 2 en portrait), triée par
  numéro de volume ; volume d'après le disque déjà ouvert sur l'appareil (étiquette, `discId`), sinon le nom de l'ISO
  (« DBZ » / « Dragon Ball » + numéro) — aucune lecture d'ISO pour la grille ; non reconnus à la fin, grisés, raison au
  toucher et « Ouvrir quand même ». Jaquettes : ordre de Plus (`CloudLibrary.chooseCover` : image à côté de l'ISO, au nom
  de l'ISO, à l'étiquette / `discId`) par `CloudMediaCache.findCover` (FEAT-014), réduites à la taille d'affichage
  (RGB 565, LRU 12 Mo) ; liste des ISO gardée en mémoire du processus.
- **Épisodes** : « Épisode N », « Reprise m:ss » ou « Vu » (aperçu atteint), « VF · JP · ST FR EN JA ». Fichiers du
  dossier des FLAC par `CloudMediaCache.listMedia` : liste relue si elle a plus de 60 s (SRT déposé appli ouverte),
  catalogues gardés sur disque (ETag).
- **Sous-titres** : `DBZ_<ép>_FR|EN|JA.srt` (ou `.vtt`) dans le dossier des FLAC ou un sous-dossier (`SUBTITLE/`),
  `SubtitleNames` (plus-sync) ; parseur `SrtParser` (light-core : UTF-8 / UTF-16 avec BOM / Windows-1252, répliques
  illisibles ignorées et comptées au journal) ; rendu maison (texte blanc à contour, bas de l'image 4:3, 3 tailles), sans
  `media3-ui`. Les temps SRT sont sur l'axe vidéo : la réplique est cherchée à `EpisodePlayer.positionMs` = horloge FLAC
  convertie par `FlacTimeMap.toVideoMs` (la conversion des images) ; prochain changement programmé à l'instant exact.
  Choix FR / EN / JA / Aucun dans la barre ; le dernier choix devient la préférence.
- **Enchaînement** : fin de l'épisode → carte « Épisode N dans 5 s » (« Annuler », « Lire maintenant ») → suivant du
  volume au début, même piste, mêmes sous-titres ; fin du volume / réglage « non » → liste.
- **Réglages** : piste préférée, sous-titres par défaut, taille, enchaînement, dossiers des ISO et des FLAC (défaut :
  le même), déconnexion Google, export des journaux, Décodeurs, version.
- **Retour Tab S3 (APK 269), 4 corrections** : (1) connexions Google / Drive en **4 s + 1 nouvel essai**
  (`HttpConnect`, paramètres optionnels `connectTimeoutMs` / `connectAttempts` de `GoogleOAuth.refreshAccessToken`,
  `DriveClient`, `HttpByteSource` — défauts = Plus) au lieu de 15 s (jeton renouvelé en 15,7 s : 1re adresse
  injoignable) ; (2) contenu du dossier lu **une fois, en parallèle** (`DriveTree`, 4 requêtes, avancement « n dossiers
  parcourus »), gardé en mémoire et sur disque (`CachedListing`) : bibliothèque affichée tout de suite avec la dernière
  liste connue, relue en arrière-plan après 60 s ; jaquettes d'après cette liste (`CloudMediaCache.matchCover`) ; (3)
  la même liste sert les FLAC / sous-titres / catalogues : plus relue à chaque ISO (9,8-16,4 s pour 735 FLAC), relue en
  arrière-plan après 60 s, liste des épisodes refaite si elle a changé ; (4) décodeur intégré : `Mpeg2VideoRenderer`
  voit l'horloge retardée de 20 ms (`RELEASE_COMPENSATION_US`) — `DecoderVideoRenderer` rendait les images ≈ 24 ms trop
  tôt (pas d'heure d'affichage programmée) ; chemin MediaCodec, catalogue et FlacSync inchangés ; ligne
  `Lecture décodeur=… compensation_rendu=20 ms`. Tests : `DriveListingTest` (1re connexion muette → jeton en ≤ 5 s ;
  parcours parallèle = `DriveClient.listIsos` / `listFiles` ; cache : non relu à la 2e ouverture, disque au redémarrage,
  relu après 60 s, erreur → ancienne liste).
- Tests JVM (`light-core`) : `LibraryTest` (A1), `EpisodeRowsTest` (A2), `SubtitlesTest` (A3, `-Plight.subtitles=<dossier>`
  pour des SRT réels), `NextEpisodeTest` (A4), `LightSettingsTest` (A5). Journal : `Bibliothèque : …`, `Sous-titres ép. N
  XX : n répliques`, `Sous-titres choisis : …`, `Fin de l'épisode N → …`.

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

## Lire une image ISO sans lecteur (M4, flavor `plus`)
Depuis l'app Fichiers : « Ouvrir avec » Laser Media Player Plus. Ou par adb (fichier dans le dossier de l'app, lisible
sans permission) :
```
adb push DBZ_Vol18.iso /sdcard/Android/data/io.github.manadthan.dbzlaser.debug/files/
adb shell am start -a android.intent.action.VIEW -t application/x-iso9660-image \
  -d file:///sdcard/Android/data/io.github.manadthan.dbzlaser.debug/files/DBZ_Vol18.iso
```
L'image est lue avec ses menus (dvdnav, `dvd:///proc/self/fd/<fd>`) ; le nom du fichier sert de titre du disque
(la session DBZ y reconnaît « DBZ » et le n° de volume).

## Panneau Avancé et sous-titres (M5, M8, flavor `plus`)
Dans le lecteur, pendant un épisode (commandes affichées), le bouton **« Avancé · VF »** (« Avancé · JP TV », « Avancé · DVD JP », « … · ST » ; « Avancé · dossier » tant que le dossier n'est pas choisi) ouvre le panneau, qui reste ouvert jusqu'à sa fermeture : piste audio
(DVD original / VF / JP TV), décalage audio (±10/±50 ms), **sous-titres**, décalage des sous-titres (±100/±500 ms),
dossier DBZ, télémétrie de synchro. Les réglages DBZ restent dans ce panneau (pas dans les options de LMP).

**Sous-titres externes** : fichiers `.srt`, `.ass`, `.ssa` ou `.vtt` rangés dans le dossier DBZ (avec les FLAC,
sous-dossiers sur 2 niveaux), reconnus au **numéro d'épisode** dans le nom (`DBZ_103_FR.srt`,
`DBZ 103 - Fuji (vostfr).ass`) ; langue lue dans le chemin (fr/vostfr, en, ja). Indépendants de la piste audio :
utilisables avec le son du DVD, la VF ou la piste JP TV. La langue choisie est reprise aux épisodes suivants ; le
décalage est mémorisé par disque, épisode et fichier. Masqués dans les menus du DVD. Un fichier minuté pour
l'épisode seul convient aux titres-épisodes (3..8) ; en « Play All », le début de l'épisode dans le titre (catalogue)
est ajouté au décalage.

## Vidéo (M6, flavor `plus`)
Panneau DBZ › Vidéo : par défaut **« Comme Laser Media Player »** — aucune option transmise, image identique à LMP
(décodage selon ses options, désentrelacement automatique de libVLC). Au choix : **désentrelacement** (aucun, yadif,
yadif 2×, IVTC) et **décodage MPEG-2 logiciel** (le réglage de dbz-dvd-player v4.0.2 était yadif + logiciel). Transmis à libVLC à l'ouverture du disque (`mediaOptions`) :
un changement s'applique à la **lecture suivante** (cette libvlcjni n'a pas de réglage à chaud). Le filtre de
désentrelacement de libVLC ne s'applique pas aux images décodées par MediaCodec (opaques) : il faut le MPEG-2
logiciel. Le codec logiciel est ajouté à ceux des options de LMP (Options › Lecture), pas substitué. La vitesse du
lecteur reste le réglage de LMP. Le préréglage d'image (couleurs, netteté, overscan, CRT) concerne le shader GL (M7).

## Shader d'image GL (M7, flavor `plus`)
Panneau DBZ › Vidéo › « Shader d'image GL » : **désactivé par défaut** — la surface vidéo de Laser Media Player n'est
alors pas touchée (image identique à LMP). Activé, pour la **lecture suivante** : l'image passe par
`GlVideoFilterView` + `enhance.frag` de v4.0.2 (couleur Dragon Box, netteté CAS, deband, overscan, scanlines CRT),
le **MPEG-2 logiciel est imposé** (libVLC dessine alors lui-même dans la surface GL, surbrillances des menus et
sous-titres compris) ; le **préréglage** change à chaud ; dans les menus, réglage sûr (sans overscan ni scanlines,
pour que les touches tombent juste). Le recadrage « plein écran » de LMP ne s'applique pas à cette sortie (image 4:3
centrée). Shaders validés hors ligne (glslang, GLSL ES 3.00).

Profil **« Anime 90s Léger »** (FEAT-029, 2026-12-16) : pour les GPU modestes (Galaxy Tab S3, Adreno 530), l'image est
rendue en **une seule passe** (`light.frag` : texture de libVLC → écran, sans FBO), comme Puriste, avec netteté légère
de la luminance (5 lectures de texture, bornée : pas de halo), point noir, gamma, saturation, gamut SMPTE-C → sRGB,
overscan (matrice de texture) et dithering calculé. Pas de LUT 3D, deband, deblock, netteté chroma, CRT ni Anime4K.
Interrupteurs : « Netteté légère », « Couleur », « Gamut », « Overscan » ; tout coupé = Puriste. Mesure sur l'appareil :
ligne `Rendu bilan profil=ANIME_90S_LIGHT … gpu=… (direct …)`.

## Dossier DBZ dans les options (flavor `plus`)
Options › **Avancé** (onglet dédié en paysage/TV, entre « Affiches » et « À propos » ; en portrait, section avant « À propos ») : réglages vidéo (désentrelacement — défaut « Comme Laser Media Player » —, MPEG-2
logiciel, shader d'image GL, préréglage d'image), « Dossier des FLAC et sous-titres » (sélecteur de dossier Android ; choisir un
sous-dossier, Android refuse la racine du stockage et de Download) et « Piste audio préférée » (VF, JP TV, DVD
original). Pris en compte à la prochaine lecture. Le bouton « Dossier DBZ » du lecteur reste disponible.
Depuis FEAT-024 (2026-12-12), Avancé n'affiche qu'une ligne par catégorie — **Audio et sous-titres**, **Vidéo**,
**Bibliothèque et cloud**, **Stockage et hors-ligne**, **Application**, **Débogage** — avec un résumé ; une catégorie
ouverte (« Avancé › Vidéo ») n'affiche que ses réglages, Retour (ou « ‹ Avancé ») revient à la liste, focus sur la
catégorie quittée. Table des réglages par catégorie : `app/src/plus/.../ext/AdvancedCategories.kt` (aucun fichier amont).

Depuis le déplacement des réglages vidéo dans les options : le panneau DBZ du lecteur ne garde que le **préréglage
d'image quand le shader est actif** (appliqué immédiatement).

## Diagnostic (flavor `plus`)
- Le bouton Avancé s'affiche dès qu'un DVD DBZ est reconnu (hors menus), « Avancé · ? » si l'épisode n'est pas identifié ;
  le panneau › Diagnostic indique le label du disque, le volume, le titre libVLC → titre DVD, l'épisode, le dossier,
  les FLAC et sous-titres trouvés et la dernière erreur.
- Journal `Android/data/io.github.manadthan.dbzlaser.debug/files/dbz.log` (à côté de `sync.log`) ; résumé de la
  dernière lecture dans Options › Avancé.
- Version : Options › À propos affiche `0.2.1-dbz-<commit>-debug`.

## Épisodes reconnus
- Title 3..8 : un épisode par titre (catalogue, sinon disposition Pony Canyon : Vol. N, Title t → épisode 6(N−1)+t−2).
- **Title 1 « Play All »** : les 6 épisodes enchaînés, 5 chapitres chacun (OP, A, B, ED, aperçu ; 32 chapitres
  sur le Vol. 18). L'épisode est déduit du chapitre (épisode k = chapitres 5k..5k+4) et son début dans le titre sert
  de `titleStartMs` (synchro FLAC et sous-titres) ; mêmes pistes et décalages que l'épisode seul du catalogue.
  Constat RP6 (ISO, menus) : le menu japonais peut lancer un épisode **dans Play All**.
- Title 2 « Marathon » (sans OP/ED) : non pris en charge (le FLAC contient l'OP et l'ED) — bouton « Avancé · ? ».

## M8 — adaptations RP6 / 4:3, nom et icône (flavor `plus`)
- Nom **Laser Media Player Plus** (`app/src/plus/res/values/strings.xml`) ; debug : « Laser Media Player Plus (debug) »
  (`app/src/plusDebug/`, le type de build l'emporterait sur le flavor). Icône : celle de LMP + pastille « + »
  (adaptative, Android 8+ ; avant Android 8, les PNG de LMP), bannière TV idem.
- Pas de proposition de mise à jour vers les releases de Laser Media Player (`UPDATE_CHECK = false` dans le flavor).
- Panneau Avancé : lignes au style des feuilles de LMP (focus = ligne pleine, visible à la manette), focus initial
  sur la piste choisie, boutons de décalage focalisables, « Fermer » en haut ; **deux colonnes** défilant séparément
  quand l'écran est large et en paysage (RP6 16:9, tablette 4:3 en paysage : piste/sous-titres | préréglage, dossier,
  synchro, diagnostic), une seule en portrait ; hauteur limitée à l'écran.

## Filtre de la position vidéo (synchro FLAC, 2026-12-02)
`plus-sync/.../audio/VideoClockFilter.kt` (Kotlin pur, 5 tests), appliqué par `PlusPlaybackController.onTime` **avant**
le moteur FlacSync V2.1 (inchangé : `SyncPolicy`, `FlacSyncCore`, garde T0). Il ignore les positions TimeChanged figées
ou aberrantes (lecteur USB) et ne transmet que l'écart le moins retardé parmi les 9 derniers ; un vrai saut est accepté
après 4 valeurs cohérentes ; remise à zéro sur seek, pause / reprise, menu. Simulateur (labo, `./lab.sh sim-experiments`,
modèle calibré sur la campagne RP6 n°1) : 11,9 → 1,5 changements de vitesse/min, drift réel moyen 219 → 33 ms ; le
labo vérifie que ce fichier = la variante évaluée. Options › Avancé › « Filtre de la position vidéo » (activé par
défaut, lecture suivante) ; le panneau affiche les positions ignorées ; `dbz.log` : `filtreHorloge=` à l'ouverture et
bilan à la fermeture.

## Journaux et export (2026-12-02)
`dbz/.../storage/DiagnosticLogs.kt` : `dbz.log` (512 Ko) et `sync.log` (2 Mo) ne sont plus vidés mais tournent en `.1` ;
une ligne `<elapsedRealtime> SESSION version=… disque=… filtreHorloge=…` marque chaque lecture dans `sync.log` (ignorée
par le moteur et par logparse ; le labo s'en sert pour analyser chaque lecture séparément). **Exporter les journaux**
(Options › Avancé, et panneau › Diagnostic) : zip `LMPPlus-journaux-<version>-<date>.zip` (journaux, `.1`, `info.txt` :
version, appareil, réglages, dernière lecture), copié dans Téléchargements/LaserMediaPlayerPlus (Android 10+) puis
partagé (FileProvider `<applicationId>.dbzlogs`, déclaré dans le module `:plus` : absent du flavor `stock`).
Analyse : `./lab.sh rp6-report <zip>` dans le labo.
Trace des positions vidéo (APK 94+) : `sync.log` reçoit `<elapsedRealtime> VS v=<position libVLC> o=<position transmise
au moteur>` seulement aux ruptures de la position brute (écart ≥ 40 ms à la progression attendue : saut, fin de gel,
recul ; avec l'échantillon précédent) et une fois par seconde, avec ou sans filtre. Les APK 89-93 écrivaient `VT` à
chaque TimeChanged (≈ 450 lignes/s : `sync.log` ne couvrait que ≈ 2,5 min). Résumée par `rp6-report`.

Pistes FLAC : le nom du catalogue est cherché d'abord ; s'il manque, le fichier du même type trouvé par n° d'épisode est
utilisé (décalage du catalogue). Classement : « R2J », « jp », « broadcast »… = JP TV (même si « Team Mirolo », l'équipe
de synchro, figure aussi dans le nom), puis « FR »/« VF »/« dragon box » = VF.

## Noms génériques (FEAT-010, 2026-12-06)
Les fonctions de Plus valent pour tout DVD : le code ne porte plus « dbz » (1re étape, noms seulement, aucun
changement de comportement).

| Avant | Depuis FEAT-010 |
|---|---|
| modules `:dbz`, `:dbz-stream`, `:dbz-sync` | `:plus`, `:plus-stream`, `:plus-sync` |
| package `io.github.manadthan.dbzdvd` | `io.github.manadthan.lmpplus` |
| flavor `dbz` (`app/src/dbz`, `assembleDbzDebug`, `apk/dbz/debug`) | `plus` (`app/src/plus`, `assemblePlusDebug`, `apk/plus/debug`) |
| `DbzPlaybackController`, `DbzSessionState`, `DbzAudioOption` | `PlusPlaybackController`, `PlusSessionState`, `AudioOption` |
| `DbzDiscMatch`, `DbzFolder`, `DbzLog`, `DbzLogs` | `CatalogDiscMatch`, `MediaFolder`, `SessionLog`, `DiagnosticLogs` |
| `DbzVideoRenderer`, `DbzGlOutput`, `DbzExtension`, `DbzSession`, `DbzPanel`, `DbzControls`, `DbzOptionsSection` | `FilterVideoRenderer`, `GlFilterOutput`, `PlusExtension`, `PlusSession`, `PlusPanel`, `PlusControls`, `PlusOptionsSection` |
| CLI `dbz-stream`, `DBZ_S3_*`, `DBZ_STREAM_DEBUG`, `-Pdbz.stream.*` | `plus-stream`, `LMP_S3_*`, `LMP_STREAM_DEBUG`, `-Pplus.stream.*` |
| tags logcat `DbzDvd/*`, shader `dbz_enhance.frag` | `LmpPlus/*`, `enhance.frag` |

**Gardés** (persistés ou lus de l'extérieur) : `applicationId` `io.github.manadthan.dbzlaser`, préférences
`dbz_dvd_prefs`, `dbz_diag`, `dbz_subtitles`, `dbz_video`, fichiers `dbz.log` / `sync.log`, autorité FileProvider
`.dbzlogs`, format d'index `dbz-dvd-index`, branche `dbz/main`, `docs/dbz/`, `external/dbz-patches/`, noms des
workflows. **Restent propres à DBZ** (étapes suivantes) : catalogue Pony Canyon, reconnaissance `DBZ_LABEL`.
`SyncPolicy.kt` / `FlacSyncCore.kt` : package, dossier et tag de log seulement (décision du PE ; garde du labo mise à jour).

## Bouton Bibliothèque de l'en-tête (FEAT-012, 2026-12-06)
La bibliothèque cloud s'ouvre par un bouton rond (icône nuage) de l'en-tête de l'accueil, entre Rafraîchir et Options,
lecteur branché ou non ; Retour ramène l'accueil avec le focus sur ce bouton. L'entrée de FEAT-006a2 sous « Ouvrir une
image ISO » est retirée, et avec elle le paramètre `StateMessage(more)` ajouté au socle (`Components.kt` revenu à son
état amont). Point d'extension : `HeaderExtras(onPlay, buttonSize)` (`ext/CloudLibraryUi.kt` ; stock : rien).
## Moteur de copie d'un DVD en ISO déchiffré (FEAT-007a, 2026-12-06)
`plus-stream` copie un DVD chiffré CSS en flux d'ISO **déchiffré**, avec son index FEAT-004 : `DiscCopier` lit le
disque à travers `DecryptingSource` (VOB déchiffrés par ensemble de VOB avec les clés de `TitleKeys`, relues dans le
cache libdvdcss), mémoire bornée (blocs de 1 Mio), secteurs illisibles (3 essais, zéros, rapport, arrêt au-delà de
1 %), annulation, SHA-256 du flux. `CssDescrambler` est le port en Kotlin de `dvdcss_unscramble` (libdvdcss 1.6, GPL v2
ou ultérieure). Banc : `plus-stream copy <image brute> --keys <dossier de clés> --out <ISO>`. Écrans et envoi :
FEAT-007b ci-dessous. Aucun fichier amont touché.

## Copier un disque dans la bibliothèque cloud (FEAT-007b, 2026-12-06)
« Copier ce disque dans la bibliothèque » (sous le titre d'un DVD-Video à l'accueil, quand une source cloud est
enregistrée) et « Copier le disque du lecteur » (en-tête de la bibliothèque) envoient l'ISO **déchiffré** du disque et
son index `.idx` dans la source : la bibliothèque l'ouvre ensuite sans indexer ni chercher de clés.
- **Clé d'écriture** : 2e clé (lecture + écriture) facultative sur l'écran Source, testée à l'enregistrement, chiffrée
  avec la source (Keystore) ; la clé de lecture reste celle de la lecture.
- **Lecteur** : bibliothèque native `plusdisc` de `:plus` (NDK 29.0.14206865, CMake 3.22.1 ; arm64-v8a, x86_64) qui
  trouve par `dlsym` dans le `libvlc.so` de l'AAR `laser_*` et le libdvdcss du fork : `dvdcss_open_stream2` ouvre une
  session CSS sur le jeton liblaser du lecteur, les secteurs arrivent déchiffrés (`DriveDisc`). Pendant la copie le
  lecteur est réservé comme pour une lecture (`DriveRepository.startPlayback`/`endPlayback` : tiroir verrouillé).
- **Envoi** : `CloudCopy` — envoi multipart S3 en parties de 64 Mio (une seule en mémoire), état de reprise par
  `discId` dans le stockage privé ; relancer la copie du même disque propose « Reprendre la copie » (parties déjà reçues
  relues par `ListParts`). Annulation, clé CSS introuvable, trop de secteurs illisibles : envoi abandonné, rien de
  visible. Disque déjà présent (même `discId`) : « Ne rien faire » / « Recopier ». Nom : `<étiquette>.iso`, suffixé de
  `_<discId8>` si un autre disque l'occupe.
- Logique des écrans : `DiscCopyFlow` (`plus-stream`, testée sur JVM) ; écrans : `DiscCopyUi.kt` (flavor `plus`).
- Banc : `plus-stream cloud upload <image brute> --keys <clés> --state <dossier> [--stop-after-mb N]` (source dans
  `LMP_S3_*`). Aucun fichier amont touché ; la CI installe NDK et CMake.

- **Disque abîmé (FEAT-059, 2026-12-23)** : au-delà de 1 % illisible, la copie s'arrête et demande « Continuer malgré
  tout » ou « Arrêter la copie ». Continuer lève la limite et n'essaie plus chaque secteur qu'une fois. Annuler et Mettre
  en pause agissent aussi au milieu d'une zone illisible. La copie pendant la lecture (FEAT-015) ne pose pas la question :
  elle échoue comme avant. `ReadTrouble` donne la ligne de journal ; étapes, échecs et codes du lecteur vont dans `dbz.log`
  (`[Copy]`, `[BgCopy]`) : `-2` = erreur de lecture (support **ou** USB, liblaser ne les distingue pas ici), `-1` =
  libdvdcss, `court` = lecture trop courte ; la durée aide à trancher (échecs lents : support ; immédiats : lecteur).
- **Coupure réseau (FEAT-063, 2026-12-24)** : une fois la copie lancée (DVD vers S3 ou Google Drive, copie pendant la
  lecture, CD audio), `NetworkRetry` attend et refait l'envoi après 2, 4, 8… puis 30 s, pendant 15 min au plus ; ensuite,
  « Reprendre la copie » comme avant. Réessayés : réseau, jeton Google non renouvelable hors ligne, HTTP 408/500/502/503/504.
  Jamais : autorisation, quota, espace plein. Google Drive peut n'avoir reçu qu'une partie d'un bloc : `DriveChunkSender`
  lui demande où il en est et n'envoie que la suite. Annuler et Mettre en pause agissent pendant l'attente ; S3 et CD :
  annulé hors ligne, l'état est gardé pour pouvoir effacer l'envoi plus tard. Chaque coupure est dans `dbz.log`.

## Google Drive dans la bibliothèque cloud (FEAT-006b, 2026-12-06)
- **Source** : onglet « Google Drive » de l'écran Source, à côté de « S3 / Backblaze B2 ». Connexion par le compte Google
  de l'appareil (Play services, `AuthorizationClient`, portée `drive.readonly`) ; dossier = lien, identifiant ou chemin
  depuis « Mon Drive » (vide : tout « Mon Drive », au plus 500 dossiers sur 8 niveaux). Seul le dossier est enregistré ;
  le jeton d'accès (1 h) reste en mémoire, renouvelé sans interface, jamais journalisé ni mis dans une URL.
- **Moteur** (`plus-stream`) : `DriveClient` (Drive API v3, liste paginée et récursive, `alt=media` par plages avec
  `Authorization: Bearer`, 401 → jeton renouvelé et requête refaite) ; `RemoteStore` commun à `S3Client` et
  `DriveClient`, lu par `CloudOpener` (index, cache, serveur local inchangés).
- **Deux sources** : la grille réunit S3 et Drive. Un même DVD (même `discId` s'il est déjà indexé des deux côtés, sinon
  même taille et même titre aux espaces/tirets/majuscules près) = **une jaquette** ; à son lancement, l'appli **demande
  la source** (focus sur la dernière choisie, S3 d'abord). Sous chaque jaquette : « S3 », « Drive » ou « S3 + Drive ».
- **Erreurs** : accès Google expiré ou retiré → « Reconnecte ton compte Google » + « Se reconnecter » (l'autre source
  reste affichée) ; quota Drive → message distinct du réseau ; dossier introuvable sur l'écran Source.
- **Prérequis Google Cloud** (une fois, par le propriétaire du compte) : projet Google Cloud → activer « Google Drive
  API » → écran de consentement OAuth en mode **test**, avec son compte comme utilisateur test et la portée
  `.../auth/drive.readonly` → identifiants → **ID client OAuth « Android »** avec le nom de paquet de l'APK
  (`io.github.manadthan.dbzlaser.debug` pour les APK debug) et l'empreinte **SHA-1** de sa clé de signature
  (`keytool -list -v -keystore <keystore>`). Sans ce client, la connexion échoue avec le code 10, affiché à l'écran.
  En mode test, Google peut redemander la connexion au bout de 7 jours.
- Build : dépendance `com.google.android.gms:play-services-auth` dans `plus/build.gradle.kts` (flavor `plus` seulement).

## Compatibilité Android 6 contrôlée (usine, 2026-12-06)
`minSdk` 23 : aucun test JVM ne voit un appel d'API plus récent (FEAT-006a1 : `CompletableFuture`, `readNBytes`).
- `:plus-sync:animalsnifferMain`, `:plus-stream:animalsnifferMain` : bytecode principal comparé à la signature Android
  API 23 (`com.toasttab.android:gummy-bears-api-23`) ;
- `:plus:lintDebug` : lint Android, règle `NewApi` seule, en erreur.
Lancés par la CI du fork et par `./lab.sh test all`. Première passe : `ByteArrayOutputStream.toString(Charset)` (API 33)
dans le serveur local (`LocalIsoServer`, plantage à chaque requête sur Android 6 à 12) et ponts Kotlin d'une sous-classe
de `LinkedHashMap` (`CachedSource`) corrigés.

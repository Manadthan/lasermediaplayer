#!/usr/bin/env bash
# DBZ T3 — scénario sur émulateur (lancé par .github/workflows/dbz-emulator.yml dans android-emulator-runner).
# Laser Media Player Plus + médias synthétiques (make-test-dvd.sh) : ouverture de l'ISO (menus -> Title 3 =
# épisode 103), choix du dossier par le sélecteur Android, bouton et panneau Avancé, piste VF, sous-titres,
# focus à la manette, paysage / portrait / 4:3, arrière-plan, Options › Avancé. Captures et journaux dans $OUT.
# Usage : run-tests.sh <apk> <dossier des médias synthétiques> <dossier de sortie>
set -uo pipefail
APK="$1"; MEDIA="$2"; OUT="$3"
HERE="$(cd "$(dirname "$0")" && pwd)"
PKG="io.github.manadthan.dbzlaser.debug"
ACT="io.github.pierrebog.lasermediaplayer.MainActivity"
FILES="/sdcard/Android/data/$PKG/files"
mkdir -p "$OUT/screens" "$OUT/ui"
n=0; failures=0
: > "$OUT/checks.tsv"

# Fenêtre « … isn't responding » du système (lanceur lent sur émulateur) : on attend (« Wait »).
# et bulle « Viewing full screen » (mode immersif du lecteur) : « Got it ».
dismiss() {
  python3 "$HERE/ui.py" has "isn't responding|ne répond pas" 1 >/dev/null 2>&1 && python3 "$HERE/ui.py" tap '^Wait$|^Attendre$' 3 >/dev/null 2>&1
  python3 "$HERE/ui.py" tap '^Got it$|^J.ai compris$' 1 >/dev/null 2>&1; true; }
shot() { dismiss; n=$((n + 1)); local f; f="$(printf '%02d' "$n")-$1"
         adb exec-out screencap -p > "$OUT/screens/$f.png"; python3 "$HERE/ui.py" dump "$OUT/ui/$f.xml" >/dev/null 2>&1 || true; }
check() {  # <nom> <0|1> <détail>
  printf '%s\t%s\t%s\n' "$1" "$([ "$2" = 0 ] && echo ok || echo ÉCHEC)" "$3" >> "$OUT/checks.tsv"
  [ "$2" = 0 ] || failures=$((failures + 1)); echo "[$([ "$2" = 0 ] && echo ok || echo KO)] $1 : $3"; }
ui() { python3 "$HERE/ui.py" "$@"; }
reveal() { dismiss; adb shell input keyevent KEYCODE_DPAD_UP; sleep 1; }   # commandes du lecteur (sans effet si déjà là)
wide() { adb exec-out screencap -p | python3 -c 'import sys,struct; d=sys.stdin.buffer.read(24); w,h=struct.unpack(">II",d[16:24]); sys.exit(0 if w>h else 1)'; }
rotate() {  # <0|1> : 0 = portrait, 1 = paysage ; vérifié sur la capture, trois essais
  local i
  for i in 1 2 3; do
    adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation "$1"
    adb shell wm user-rotation lock "$1" >/dev/null 2>&1; sleep 3; dismiss
    if [ "$1" = 1 ]; then wide && return 0; else wide || return 0; fi
    adb emu rotate >/dev/null 2>&1; sleep 3; dismiss
    if [ "$1" = 1 ]; then wide && return 0; else wide || return 0; fi
  done
  return 1; }
# Défilement vers le bas à <1> % de la largeur, selon l'orientation (70 par défaut : Options en paysage a ses onglets à gauche).
scroll_down() {
  local s; s="$(adb exec-out screencap -p | python3 -c 'import sys,struct; d=sys.stdin.buffer.read(24); w,h=struct.unpack(">II",d[16:24]); x=w*int(sys.argv[1])//100; print(x,h*7//10,x,h*3//10,300)' "${1:-70}")"
  adb shell input swipe $s; sleep 1; }
landscape() { rotate 1 || echo "  (rotation paysage non obtenue)"; }
portrait()  { rotate 0 || echo "  (rotation portrait non obtenue)"; }
play_iso() { adb shell am start -n "$PKG/$ACT" -a android.intent.action.VIEW -t application/x-iso9660-image -d "file://$FILES/DBZ_Vol18.iso" >/dev/null; }
# Les commandes du lecteur se masquent après 4 s de lecture, plus vite qu'une analyse de l'écran : on relève la
# position du bouton vidéo EN PAUSE (commandes fixes), on reprend, puis on touche ce point juste après les avoir
# fait apparaître. Position mémorisée par orientation / taille d'écran.
declare -A BTN
pause_toggle() { adb shell input keyevent KEYCODE_MEDIA_PLAY_PAUSE; sleep 1; }
screen_key() { adb shell wm size | tail -1 | tr -dc '0-9x'; wide && echo L || echo P; }
open_panel() {
  local k; k="$(screen_key | tr -d '\n')"
  if [ -z "${BTN[$k]:-}" ]; then
    pause_toggle; reveal
    BTN[$k]="$(python3 "$HERE/ui.py" locate '^Avancé · (?!dossier)' 6)" || BTN[$k]=""
    pause_toggle
  fi
  [ -n "${BTN[$k]}" ] || return 1
  for _ in 1 2 3; do
    adb shell input keyevent KEYCODE_DPAD_UP; adb shell input tap ${BTN[$k]}; sleep 2
    ui has 'Avancé — épisode' 4 && return 0
  done
  return 1; }
# Fermer le panneau par « retour » SEULEMENT s'il est ouvert (sinon « retour » quitterait le lecteur).
close_panel() { ui has 'Avancé — épisode' 2 >/dev/null && { adb shell input keyevent KEYCODE_BACK; sleep 1; }; true; }

# Émulateur fraîchement démarré : laisser le système se stabiliser, masquer les dialogues d'erreur/ANR
adb wait-for-device; until [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ]; do sleep 2; done
adb shell settings put global hide_error_dialogs 1; adb shell settings put secure anr_show_background 0
adb shell settings put secure immersive_mode_confirmations confirmed
sleep 30; dismiss; adb shell input keyevent KEYCODE_HOME; sleep 5; dismiss
adb logcat -c
adb shell settings put global window_animation_scale 0; adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb install -r -g "$APK" >/dev/null; check install $? "$(basename "$APK")"
adb shell mkdir -p "$FILES" /sdcard/Download/DBZ
adb push "$MEDIA/DBZ_Vol18.iso" "$FILES/" >/dev/null && adb push "$MEDIA/DBZ/." /sdcard/Download/DBZ/ >/dev/null
check media-push $? "ISO dans $FILES, FLAC et .srt dans Download/DBZ"

# 1. Ouverture de l'ISO (comme « Ouvrir avec » / M4) : menu 5 s puis Title 3
landscape
play_iso
sleep 3; landscape; wide; check paysage $? "lecteur en paysage"; shot menu-dvd
sleep 12; shot lecture-titre3

# 2. Dossier : bouton « Avancé · dossier » -> sélecteur Android -> Download/DBZ -> Utiliser ce dossier -> Autoriser
folder=1
pause_toggle
for _ in 1 2 3 4 5; do reveal; ui tap '^Avancé · dossier|Choisir le dossier' 4 && { folder=0; break; }; done
check bouton-advanced-dossier $folder "bouton affiché tant qu'aucun dossier n'est choisi"
if [ $folder = 0 ]; then
  sleep 3; shot selecteur
  # Le sélecteur s'ouvre selon l'orientation dans Téléchargements ou à la racine du stockage (« Download » plus bas).
  scroll_tap() { local i; for i in 1 2 3 4 5 6; do ui tap "$1" 3 && return 0; scroll_down; done; return 1; }
  if ! ui has '^DBZ$' 4; then
    scroll_tap '^Download$|^Downloads$|^Téléchargements$' || { ui tap 'Show roots|Afficher les racines' 5; sleep 1; ui tap '^Downloads?$|^Téléchargements$' 5; }
    sleep 2
  fi
  scroll_tap '^DBZ$'; sleep 2; shot selecteur-dbz
  ui tap '^USE THIS FOLDER$|^UTILISER CE DOSSIER$' 10; sleep 2
  ui tap '^ALLOW$|^Allow$|^AUTORISER$|^Autoriser$' 10; folder=$?
  check dossier-choisi $folder "Download/DBZ autorisé"
  sleep 3
fi
pause_toggle; sleep 3

# 3. Bouton et panneau Avancé (paysage), piste VF, sous-titres
open_panel; check panneau-ouvert $? "bouton « Avancé · … » puis panneau"
sleep 2; shot panneau-paysage
ui has 'Avancé — épisode 103' 5; check episode-103 $? "épisode identifié (Vol. 18, Title 3)"
ui tap 'Français \(VF FLAC\)' 5; sleep 3
ui has 'drift .* ms' 10; check synchro-flac-active $? "télémétrie de synchro affichée (VF FLAC active)"
st=1   # sous la piste audio, dans la colonne de gauche : défilement
for _ in 1 2 3; do ui tap 'DBZ_103_fr' 3 && { st=0; break; }; scroll_down 30; done
check sous-titres-choisis $st "fichier .srt de l'épisode"
sleep 3; shot panneau-vf-st

# 4. Manette : le focus doit être visible et parcourir le panneau
for k in DOWN DOWN DOWN; do adb shell input keyevent "KEYCODE_DPAD_$k"; sleep 0.5; done; shot focus-manette-bas
adb shell input keyevent KEYCODE_DPAD_RIGHT; sleep 0.5; shot focus-manette-droite
if ui has 'Avancé — épisode' 2 >/dev/null; then
  adb shell input keyevent KEYCODE_BACK; sleep 2
  ui has 'Avancé — épisode' 2 >/dev/null; [ $? = 1 ]; check panneau-ferme-retour $? "touche retour ferme le panneau"
else check panneau-ferme-retour 1 "panneau non ouvert"; fi
sleep 2; shot lecture-vf-st
reveal; shot commandes-paysage

# 5. Portrait
portrait; open_panel; sleep 2; shot panneau-portrait; close_panel; shot lecture-portrait
landscape

# 6. Arrière-plan / premier plan (correctif amont de l'image)
adb shell input keyevent KEYCODE_HOME; sleep 4
adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 6; shot retour-premier-plan
open_panel; check panneau-apres-arriere-plan $? "session Avancé toujours là"; sleep 1; shot panneau-apres-arriere-plan
close_panel

# 7. Options › Avancé (retour à l'accueil de l'app)
adb shell input keyevent KEYCODE_BACK; sleep 3; shot accueil
# Paysage : onglet « Avancé » ; portrait : section « Avancé » plus bas dans la liste (défilement)
opt=1
if ui tap '^Settings$|^Options$|^Paramètres$' 8; then
  sleep 2
  for _ in 1 2 3 4 5 6; do ui has '^Avancé$|^AVANCÉ$|Filtre de la position vidéo' 2 >/dev/null && { opt=0; break; }
    scroll_down; done
  ui tap '^Avancé$' 2 >/dev/null
fi
check options-advanced $opt "Options › Avancé (onglet ou section)"
sleep 2; shot options-advanced
# Exporter les journaux : bouton en bas de l'onglet (défilement), feuille de partage, zip dans Téléchargements
exp=1
for _ in 1 2 3 4 5 6; do ui tap '^Débogage$' 3 && break; scroll_down; done; sleep 1   # FEAT-024 : rangé par catégories
for _ in 1 2 3 4 5 6; do ui tap '^Exporter les journaux$' 3 && { exp=0; break; }; scroll_down; done
sleep 4; shot export-partage
adb shell ls /sdcard/Download/LaserMediaPlayerPlus/ 2>/dev/null | grep -q 'LMPPlus-journaux-.*\.zip' ; z=$?
[ $exp = 0 ] && [ $z = 0 ]; check export-journaux $? "zip dans Download/LaserMediaPlayerPlus + feuille de partage"
adb pull /sdcard/Download/LaserMediaPlayerPlus "$OUT/export" >/dev/null 2>&1
adb shell input keyevent KEYCODE_BACK; sleep 1
adb shell input keyevent KEYCODE_BACK; sleep 1; adb shell input keyevent KEYCODE_BACK; sleep 1

# 8. Tablette 4:3 (2048x1536, 320 dpi) : le changement de taille recrée l'activité -> relancer l'ISO
adb shell wm size 1536x2048; adb shell wm density 320; sleep 3
landscape; play_iso; sleep 15
open_panel; check panneau-4-3 $? "panneau en 4:3"; sleep 2; shot panneau-4-3-paysage; close_panel
portrait; open_panel; sleep 2; shot panneau-4-3-portrait; close_panel
adb shell wm size reset; adb shell wm density reset

# Journaux
adb shell pidof "$PKG" >/dev/null; check app-vivante $? "processus présent en fin de scénario"
adb logcat -d > "$OUT/logcat.txt"
# (uiautomator plante parfois lui-même : seules les exceptions du processus de l'app comptent)
! grep -A2 "FATAL EXCEPTION" "$OUT/logcat.txt" | grep -q "Process: $PKG"; check aucun-plantage $? "pas de FATAL EXCEPTION dans l'app"
adb pull "$FILES/dbz.log" "$OUT/" >/dev/null 2>&1; adb pull "$FILES/sync.log" "$OUT/" >/dev/null 2>&1
grep -q "103" "$OUT/dbz.log" 2>/dev/null; check dbz-log-episode $? "dbz.log mentionne l'épisode 103"
adb shell dumpsys package "$PKG" | grep -m1 versionName > "$OUT/version.txt"
{ echo "## T3 émulateur — $(cat "$OUT/version.txt" | tr -d ' ')"; echo; echo "| Contrôle | Résultat | Détail |"; echo "|---|---|---|"
  sed 's/\t/ | /g; s/^/| /; s/$/ |/' "$OUT/checks.tsv"; echo; echo "Échecs : $failures"; } > "$OUT/summary.md"
cat "$OUT/summary.md"
[ "$failures" = 0 ]

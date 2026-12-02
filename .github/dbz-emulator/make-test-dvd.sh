#!/usr/bin/env bash
# DBZ — médias SYNTHÉTIQUES pour les tests sur émulateur (T3) : aucun contenu réel, rien de versionné.
# Image DVD-Video à la disposition Pony Canyon (Title 1 = Play All, 2 = Marathon, 3 = épisode) avec un menu
# (5 s, puis saut au Title 3), FLAC et sous-titres de l'épisode correspondant (Vol. 18 -> épisode 103).
# Usage : make-test-dvd.sh <dossier de sortie> [durée de l'épisode en s, défaut 60]
# Sortie : DBZ_Vol18.iso, DBZ/DBZ_103_FR_dragon_box_synced_Team_Mirolo.flac, DBZ/DBZ_103_fr.srt
set -euo pipefail
out="$(mkdir -p "$1" && cd "$1" && pwd)"; ep="${2:-60}"
w="$(mktemp -d)"; trap 'rm -rf "$w"' EXIT
cd "$w"
mpg() {  # <fichier> <durée s> <motif testsrc> <fréquence audio>
  ffmpeg -loglevel error -y -f lavfi -i "$3=size=720x480:rate=30000/1001" -f lavfi -i "sine=frequency=$4:sample_rate=48000" \
    -t "$2" -target ntsc-dvd -aspect 4:3 -b:v 1500k -maxrate 3000k -b:a 192k "$1"
}
mpg menu.mpg 5 smptebars 330
mpg t1.mpg 12 testsrc 550
mpg t2.mpg 8 testsrc 660
mpg t3.mpg "$ep" testsrc2 880   # son du DVD : 880 Hz ; la VF de test : 440 Hz
chapters="$(seq 0 10 $((ep - 1)) | awk '{printf "%s%d:%02d", (NR>1?",":""), int($1/60), $1%60}')"
cat > dvd.xml <<XML
<dvdauthor dest="dvd" jumppad="1">
  <vmgm><menus><pgc entry="title"><vob file="menu.mpg"/><post>jump title 3;</post></pgc></menus></vmgm>
  <titleset><titles>
    <pgc><vob file="t1.mpg" chapters="0,0:04,0:08"/><post>call vmgm menu;</post></pgc>
    <pgc><vob file="t2.mpg"/><post>call vmgm menu;</post></pgc>
    <pgc><vob file="t3.mpg" chapters="$chapters"/><post>call vmgm menu;</post></pgc>
  </titles></titleset>
</dvdauthor>
XML
VIDEO_FORMAT=NTSC dvdauthor -x dvd.xml >/dev/null 2>&1
genisoimage -quiet -dvd-video -udf -V DBZ_VOL_18 -o "$out/DBZ_Vol18.iso" dvd
mkdir -p "$out/DBZ"
ffmpeg -loglevel error -y -f lavfi -i "sine=frequency=440:sample_rate=48000" -t "$ep" -ac 2 \
  "$out/DBZ/DBZ_103_FR_dragon_box_synced_Team_Mirolo.flac"
{ for i in $(seq 0 10 $((ep - 1))); do
    n=$((i / 10 + 1)); printf '%d\n00:%02d:%02d,000 --> 00:%02d:%02d,500\nSous-titre de test n°%d (t = %d s)\n\n' \
      "$n" $((i / 60)) $((i % 60)) $((i / 60)) $(((i + 4) % 60)) "$n" "$i"
  done; } > "$out/DBZ/DBZ_103_fr.srt"
ls -l "$out" "$out/DBZ"

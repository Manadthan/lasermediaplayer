#!/usr/bin/env python3
"""DBZ T3 — touche un élément de l'écran (émulateur) d'après son texte ou sa description (uiautomator dump).
Usage : ui.py tap|has|locate <regex> [délai max s] | ui.py dump <fichier.xml>   (locate : affiche « x y »)
Code de sortie 0 = trouvé (et touché pour « tap »), 1 = introuvable dans le délai."""
import re, subprocess, sys, time, xml.etree.ElementTree as ET

def dump():
    for _ in range(3):
        out = subprocess.run(["adb", "exec-out", "uiautomator", "dump", "/dev/tty"], capture_output=True, text=True).stdout
        i, j = out.find("<?xml"), out.rfind(">")
        if i >= 0:
            try:
                return ET.fromstring(out[i:j + 1])
            except ET.ParseError:
                pass
        time.sleep(1)
    return None

def box(n):
    b = re.findall(r"-?\d+", n.get("bounds", ""))
    return tuple(map(int, b)) if len(b) == 4 else None

def find(pattern):
    root = dump()
    if root is None:
        return None
    rx = re.compile(pattern, re.I)
    # Sélecteur de dossier d'Android : « USE THIS FOLDER » (button1) recouvre le bas de la liste, que uiautomator
    # rapporte quand même. Un élément dessous n'est pas touchable : ignoré, l'appelant fait défiler.
    footers = [(n, box(n)) for n in root.iter("node") if n.get("resource-id") == "android:id/button1" and box(n)]
    for n in root.iter("node"):
        label = (n.get("text") or "") + " | " + (n.get("content-desc") or "")
        if rx.search(n.get("text") or "") or rx.search(n.get("content-desc") or ""):
            b = box(n)
            if b and b[2] > b[0] and b[3] > b[1]:
                x, y = (b[0] + b[2]) // 2, (b[1] + b[3]) // 2
                if not any(f is not n and x1 <= x <= x2 and y1 <= y <= y2 for f, (x1, y1, x2, y2) in footers):
                    return x, y, label
    return None

def main():
    cmd, arg = sys.argv[1], sys.argv[2]
    if cmd == "dump":
        root = dump()
        open(arg, "wb").write(ET.tostring(root) if root is not None else b"")
        return 0
    deadline = time.time() + float(sys.argv[3] if len(sys.argv) > 3 else 15)
    while time.time() < deadline:
        hit = find(arg)
        if hit:
            x, y, label = hit
            if cmd == "tap":
                subprocess.run(["adb", "shell", "input", "tap", str(x), str(y)])
            if cmd == "locate":
                print(f"{x} {y}")
                return 0
            print(f"{cmd} « {arg} » -> {label.strip(' |')} ({x},{y})")
            return 0
        time.sleep(1)
    print(f"{cmd} « {arg} » : introuvable")
    return 1

sys.exit(main())

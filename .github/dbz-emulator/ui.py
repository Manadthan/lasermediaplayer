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

def find(pattern):
    root = dump()
    if root is None:
        return None
    rx = re.compile(pattern, re.I)
    for n in root.iter("node"):
        label = (n.get("text") or "") + " | " + (n.get("content-desc") or "")
        if rx.search(n.get("text") or "") or rx.search(n.get("content-desc") or ""):
            b = re.findall(r"\d+", n.get("bounds", ""))
            if len(b) == 4:
                x1, y1, x2, y2 = map(int, b)
                if x2 > x1 and y2 > y1:
                    return (x1 + x2) // 2, (y1 + y2) // 2, label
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

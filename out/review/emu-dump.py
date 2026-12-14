import re, subprocess, sys, os
ADB = os.path.expandvars(r"$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe")
serial = os.environ.get("ANDROID_SERIAL", "")
dev = ["-s", serial] if serial else []
pat = sys.argv[1] if len(sys.argv) > 1 else ""
subprocess.run([ADB, *dev, "shell", "uiautomator", "dump", "/data/local/tmp/ui.xml"],
               env={**os.environ, "MSYS2_ARG_CONV_EXCL": "*"},
               capture_output=True)
out = "C:/Users/garvd/AppData/Local/Temp/dw-redesign/ui-cur.xml"
subprocess.run([ADB, *dev, "pull", "/data/local/tmp/ui.xml", out],
               env={**os.environ, "MSYS2_ARG_CONV_EXCL": "*"}, capture_output=True)
try:
    s = open(out, encoding="utf-8", errors="replace").read()
except Exception as e:
    print("DUMP_FAIL", e); sys.exit(1)
for m in re.finditer(r'(?:text|content-desc)="([^"]+)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', s):
    t = m.group(1)
    if pat and pat.lower() not in t.lower():
        continue
    x = (int(m.group(2)) + int(m.group(4))) // 2
    y = (int(m.group(3)) + int(m.group(5))) // 2
    print(repr(t[:90]), x, y)

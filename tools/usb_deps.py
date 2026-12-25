"""Use only CH34x and its dependencies from the pinned MIT-licensed source."""
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / "out/usbserial"
COMMIT = "e1018ab31c118b7d2e15fc7c2e9c5b19f33eb1f1"
PACKAGE = "com/hoho/android/usbserial"
FILES = "Ch34xSerialDriver CommonUsbSerialPort UsbSerialDriver UsbSerialPort UsbId SerialTimeoutException"


def stage(work):
    if not CACHE.exists():
        subprocess.run(["git","clone","--depth=1","--branch","v3.9.0",
                        "https://github.com/mik3y/usb-serial-for-android.git",CACHE],check=True)
    def read(name):
        return subprocess.check_output(["git","-C",CACHE,"show",COMMIT+":"+name])
    (work/"assets/usb-serial-LICENSE.txt").write_bytes(read("LICENSE.txt"))
    for name in ["driver/"+f for f in FILES.split()]+["util/MonotonicClock"]:
        path=PACKAGE+"/"+name+".java"
        text=read("usbSerialForAndroid/src/main/java/"+path).decode()
        text="\n".join(line for line in text.splitlines()
                       if not line.strip().startswith(("import androidx.annotation.IntDef;", "@IntDef(",
                                                       "import com.hoho.android.usbserial.BuildConfig;")))
        target=work/"src"/path
        target.parent.mkdir(parents=True,exist_ok=True)
        target.write_text(text.replace("BuildConfig.DEBUG","false"),encoding="utf8")


if __name__=="__main__":
    stage(Path(sys.argv[1]))

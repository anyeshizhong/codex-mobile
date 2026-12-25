"""Stage a pinned Termux terminal for the lightweight Windows Android build."""
from pathlib import Path
import re
import subprocess
import sys
from zipfile import ZipFile

TAG = "v0.119.0-beta.3"
REVISION = "e634d8f981f48b6b89202cf0e04533f0889e03b3"
REPO = "https://github.com/termux/termux-app"
LIB = "lib/arm64-v8a/libtermux.so"
CACHE = Path(__file__).resolve().parents[1] / "out" / "term64"


def dependencies():
    CACHE.mkdir(parents=True, exist_ok=True)
    src = CACHE / "upstream"
    if not src.exists():
        subprocess.run(["git", "clone", "--depth=1", "--branch", TAG, REPO + ".git", src], check=True)
    head = subprocess.check_output(["git", "-C", src, "rev-parse", "HEAD"], text=True).strip()
    if head != REVISION:
        raise ValueError("Unexpected Termux checkout revision")
    return src


def stage(work):
    src = dependencies()
    archive = work / "termux-source.zip"
    subprocess.run(["git", "-C", src, "archive", "--format=zip", "-o", archive,
                    REVISION, "terminal-emulator/src/main", "terminal-view/src/main", "LICENSE.md"], check=True)
    with ZipFile(archive) as sources:
        for entry in sources.namelist():
            if entry.startswith("terminal-view/src/main/res/") and not entry.endswith("/"):
                target = work / "res" / entry.split("/res/", 1)[1]
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(sources.read(entry))
            elif entry.endswith(".java"):
                target = work / "src" / entry.split("/java/", 1)[1]
                target.parent.mkdir(parents=True, exist_ok=True)
                # Our javac build doesn't use AndroidX. Only compile-time annotations
                # are removed, and the oldest supported phone already runs API 26.
                text = sources.read(entry).decode("utf-8")
                text = re.sub(r"import androidx\.annotation\.(NonNull|Nullable|RequiresApi);", "", text)
                text = re.sub(r"@(Nullable|NonNull)\b|@RequiresApi\([^)]*\)", "", text)
                target.write_text(text, encoding="utf-8")
        (work / "termux.c").write_bytes(sources.read("terminal-emulator/src/main/jni/termux.c"))
        (work / "assets").mkdir()
        (work / "assets" / "termux-LICENSE.md").write_bytes(sources.read("LICENSE.md"))


if __name__ == "__main__":
    stage(Path(sys.argv[1]).resolve())

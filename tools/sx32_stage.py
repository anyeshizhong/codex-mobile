"""Offline staging for the K40 SX32Test card. No serial or ADB access."""
import base64
import hashlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TABLE_SHA = "148b959cbff1c38aa8e1d5c0ba9d612c54997b945e56a63f41223eef650653a1"
CHUNK = 6144  # 8192 ASCII bytes after base64


def stage(build, dest):
    table = (build / "SX32Test.ino.partitions.bin").read_bytes()
    image = (build / "SX32Test.ino.bin").read_bytes()
    if len(table) != 3072 or hashlib.sha256(table).hexdigest() != TABLE_SHA:
        raise ValueError("Expected the reviewed Arduino default 4 MiB layout")
    if not (64 < len(image) <= 0x100000 - len(table)
            and image[0] == 0xe9 and image[12:14] == bytes(2) and image[23] == 1
            and image[32:36] == bytes.fromhex("3254cdab") and b"SX32-OK %lu" in image
            and hashlib.sha256(image[:-32]).digest() == image[-32:]):
        raise ValueError("Invalid SX32Test image")
    bundle = table + image
    dest.mkdir(parents=True, exist_ok=False)
    for index, start in enumerate(range(0, len(bundle), CHUNK)):
        (dest / f"part{index:03}.txt").write_bytes(base64.b64encode(bundle[start:start+CHUNK]))
    chunks = sorted(dest.glob("part*.txt"))
    if b"".join(base64.b64decode(x.read_bytes(), validate=True) for x in chunks) != bundle:
        raise ValueError("Chunk verification failed")
    print("chunks", len(chunks), "bundle", len(bundle), hashlib.sha256(bundle).hexdigest())
    print("app", len(image), hashlib.sha256(image).hexdigest(), hashlib.md5(image).hexdigest())


if __name__ == "__main__":
    stage(ROOT / "out/sx32-build", ROOT / "out/SX32Test")

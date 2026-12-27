"""Prepare a bounded classic ESP32 app update. Never opens a device."""
import argparse
import base64
import hashlib
import json
from pathlib import Path
import sys
import uuid

_ROOT = str(Path(__file__).resolve().parents[2])
if _ROOT not in sys.path:
    sys.path.insert(0, _ROOT)

from pc.bridge import exchange


def prepare(partitions, application):
    with Path(partitions).open("rb") as stream:
        table = stream.read(4097)
    if not 3072 <= len(table) <= 4096 or table[3072:].strip(b"\xff") or table[:2] != b"\xaa\x50":
        raise ValueError("需要原始 ESP32 partitions.bin（3072 字节或尾部填充 FF）")
    with Path(application).open("rb") as stream:
        image = stream.read(exchange.LIMIT - 3072 + 1)
    if len(image) > exchange.LIMIT - 3072:
        raise ValueError("应用与分区表合计超过 1 MiB")
    if (len(image) <= 64 or image[0] != 0xe9 or image[12:14] != bytes(2)
            or image[32:36] != bytes.fromhex("3254cdab") or image[23] != 1
            or hashlib.sha256(image[:-32]).digest() != image[-32:]):
        raise ValueError("需要经典 ESP32 单独的应用镜像，含 SHA-256")
    package = table[:3072] + image
    digest = hashlib.sha256(package).hexdigest()
    name = f"esp32-{digest}.sxf"
    req = dict(id=str(uuid.uuid4()), name=name)
    existing = exchange.handle(dict(req, op="get"), True)
    if existing.get("sha256") != digest:
        result = exchange.handle(dict(req, op="put", data=base64.b64encode(package).decode(),
                                      sha256=digest), True)
        if "error" in result:
            raise ValueError(result["error"])
    return dict(op="espCheck", name=name, size=len(image), sha256=digest)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("partitions")
    parser.add_argument("application")
    args = parser.parse_args()
    try:
        print(json.dumps(prepare(args.partitions, args.application)))
    except (OSError, ValueError) as error:
        parser.error(str(error))

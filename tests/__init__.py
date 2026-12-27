"""Select the APK pair for packaging tests without copying the project."""
import os
from pathlib import Path


def apk_paths():
    root = Path(__file__).resolve().parents[1]
    variant = os.getenv("SUIXING_TEST_APKS", "release")
    if variant == "release":
        return root / "Suixing121.apk", root / "Suixing121-portable.apk"
    if variant != "diagnostic":
        raise ValueError("SUIXING_TEST_APKS must be release or diagnostic")
    pair = (root / "out/Suixing121-esp-diag.apk", root / "out/Suixing121-esp-diag-portable.apk")
    for path in pair:
        if not path.is_file():
            raise FileNotFoundError(path)
    return pair

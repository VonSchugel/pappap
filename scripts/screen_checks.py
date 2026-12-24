"""Check Android screenshot transfers before promoting or publishing them."""

import argparse
import base64
import io
import sys
from pathlib import Path

from PIL import Image


GROUPS = {
    "tabs": ("today", "schedule", "brief", "journal"),
    "writing": ("focus", "dark-large"),
    "weather": ("rain", "forecast"),
    "research": ("week", "reference", "lookup"),
}
EXPECTED = {name for names in GROUPS.values() for name in names} | {
    "story-reader", "section-picker"
}


def checked_screen(path):
    data = path.read_bytes()
    # Pillow can load a last scanline even if adb dropped the final chunk.
    if not data.endswith(b"\x00\x00\x00\x00IEND\xaeB\x60\x82"):
        raise ValueError("missing PNG end marker or trailing non-image output")
    with Image.open(io.BytesIO(data), formats=["PNG"]) as image:
        image.verify()  # Validate chunk checksums, then reopen to decode pixels.
    with Image.open(io.BytesIO(data), formats=["PNG"]) as image:
        image.load()
        if image.is_animated:
            raise ValueError("expected a single screenshot")
        rgba = image.convert("RGBA")
        rgb = Image.new("RGB", image.size, "white")
        rgb.paste(rgba, mask=rgba.getchannel("A"))
        if all(low == high for low, high in rgb.getextrema()):
            raise ValueError("blank screenshot")
        return rgb


def emit_proof(label, screens):
    size = (sum(s.width for s in screens), max(s.height for s in screens))
    canvas = Image.new("RGB", size, "white")
    offset = 0
    for screen in screens:
        canvas.paste(screen, (offset, 0))
        offset += screen.width
    data = io.BytesIO()
    canvas.save(data, format="JPEG", quality=72, optimize=True)
    encoded = base64.b64encode(data.getvalue()).decode("ascii")
    for i in range(0, len(encoded), 512):
        print(f"UI_PROOF_{label} {encoded[i:i + 512]}")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["validate", "complete", "review"])
    parser.add_argument("path", type=Path)
    args = parser.parse_args(argv)
    errors = []
    thumbnails = {}
    if args.command == "validate":
        paths = [args.path]
    else:
        paths = [args.path / f"{name}.png" for name in sorted(EXPECTED)]
        for path in sorted(args.path.glob("*.png*")):
            if path not in paths:
                errors.append(f"{path}: unexpected or unfinished capture")
    for path in paths:
        try:
            screen = checked_screen(path)
            if args.command == "review":
                screen.thumbnail((290, 690))
                thumbnails[path.stem] = screen
        except (OSError, SyntaxError, ValueError, Image.DecompressionBombError) as exc:
            errors.append(f"{path}: {exc}")
    for error in errors:
        print(error, file=sys.stderr)
    if args.command == "review":
        for label, names in GROUPS.items():
            if all(name in thumbnails for name in names):
                emit_proof(label, [thumbnails[name] for name in names])
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
"""Convert bundled WOFF2 subsets into Android-loadable TTF assets."""
from pathlib import Path
from fontTools.ttLib import TTFont

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app" / "src" / "main" / "assets" / "fonts"
TARGET = ROOT / "app" / "src" / "main" / "assets" / "native-fonts"

def main() -> None:
    sources = sorted(SOURCE.glob("*-500-normal.woff2"))
    expected = {
        f"{family}-{script}-500-normal.woff2"
        for family in ("caveat", "comfortaa", "jetbrains-mono", "nunito", "unbounded")
        for script in ("latin", "cyrillic")
    }
    present = {source.name for source in sources}
    missing = sorted(expected - present)
    if missing:
        raise SystemExit(f"Missing bundled font subsets: {', '.join(missing)}")
    TARGET.mkdir(parents=True, exist_ok=True)
    converted = 0
    for source in sources:
        font = TTFont(source)
        font.flavor = None
        output = TARGET / f"{source.stem}.ttf"
        font.save(output)
        converted += 1
        print(f"Converted {source.name} -> {output.name}")
    print(f"Converted {converted} font subsets into {TARGET}")

if __name__ == "__main__":
    main()

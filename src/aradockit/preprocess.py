"""Pure-Pillow receipt preprocessing utilities (zero OpenCV/NumPy dependencies)."""

from __future__ import annotations

import io
from pathlib import Path
from typing import Literal

from PIL import Image, ImageChops, ImageOps

ImageInput = str | Path | Image.Image | bytes
OutputFormat = Literal["JPEG", "PNG", "WEBP"]

_TRIM_TOLERANCE = 18
_TRIM_PADDING = 8


def _open_pil_image(image: ImageInput) -> Image.Image:
    """Decode supported image inputs into a Pillow Image."""
    if isinstance(image, Image.Image):
        return image.copy()
    if isinstance(image, bytes):
        with Image.open(io.BytesIO(image)) as opened:
            return opened.copy()
    if isinstance(image, (str, Path)):
        path = Path(image)
        if not path.is_file():
            raise FileNotFoundError(f"Image file not found: {path}")
        with Image.open(path) as opened:
            return opened.copy()
    raise TypeError(
        f"Unsupported image input type: {type(image).__name__}. "
        "Expected str, Path, PIL.Image.Image, or bytes."
    )


def _trim_whitespace_margins(img: Image.Image) -> Image.Image:
    """Gently trim uniform outer whitespace margins without cropping content."""
    bg = Image.new("RGB", img.size, (255, 255, 255))
    diff = ImageChops.difference(img, bg).convert("L")
    mask = diff.point(lambda px: 255 if px > _TRIM_TOLERANCE else 0)
    bbox = mask.getbbox()
    if bbox is None:
        return img

    left = max(0, bbox[0] - _TRIM_PADDING)
    top = max(0, bbox[1] - _TRIM_PADDING)
    right = min(img.width, bbox[2] + _TRIM_PADDING)
    bottom = min(img.height, bbox[3] + _TRIM_PADDING)

    # Guard against degenerate/empty crops.
    if right - left < max(16, img.width // 4) or bottom - top < max(16, img.height // 4):
        return img
    return img.crop((left, top, right, bottom))


def preprocess_image(
    image: ImageInput,
    *,
    auto_orient: bool = True,
    trim_margins: bool = True,
    enhance_contrast: bool = True,
    max_side: int = 1536,
    output_format: OutputFormat = "JPEG",
    quality: int = 92,
) -> bytes:
    """Preprocess a receipt/document image for offline VLM extraction.

    Steps:
      1. Optional EXIF transpose for rotated smartphone captures.
      2. Safe RGB conversion + gentle whitespace margin trim.
      3. Optional gentle ``autocontrast(cutoff=1)`` for faded thermal receipts.
      4. Aspect-preserving LANCZOS downscale ONLY when ``max(width, height) > max_side``.
    """
    if max_side < 64:
        raise ValueError(f"max_side must be >= 64, got {max_side}.")

    img = _open_pil_image(image)
    if auto_orient:
        img = ImageOps.exif_transpose(img)

    img = img.convert("RGB")

    if trim_margins:
        img = _trim_whitespace_margins(img)

    if enhance_contrast:
        img = ImageOps.autocontrast(img, cutoff=1)

    width, height = img.size
    longest = max(width, height)
    if longest > max_side:
        scale = max_side / float(longest)
        new_size = (max(1, round(width * scale)), max(1, round(height * scale)))
        img = img.resize(new_size, Image.Resampling.LANCZOS)

    buf = io.BytesIO()
    save_kwargs: dict[str, object] = {}
    fmt = output_format.upper()
    if fmt in ("JPEG", "WEBP"):
        save_kwargs["quality"] = quality
    img.save(buf, format=fmt, **save_kwargs)
    return buf.getvalue()

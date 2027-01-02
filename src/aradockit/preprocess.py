"""Pure-Pillow receipt preprocessing utilities (zero OpenCV/NumPy dependencies)."""

from __future__ import annotations

import io
from contextlib import closing
from pathlib import Path
from typing import Literal

from PIL import Image, ImageChops, ImageOps

ImageInput = str | Path | Image.Image | bytes
OutputFormat = Literal["JPEG", "PNG", "WEBP"]

_TRIM_TOLERANCE = 18
_TRIM_PADDING = 8
_MAX_INPUT_PIXELS = 24_000_000
_MAX_INPUT_SIDE = 16_384


def _admit_dimensions(size: tuple[int, int]) -> None:
    width, height = size
    if (
        width <= 0
        or height <= 0
        or max(width, height) > _MAX_INPUT_SIDE
        or width * height > _MAX_INPUT_PIXELS
    ):
        raise ValueError(
            f"Image dimensions {width}x{height} exceed preprocessing input limits "
            f"(positive dimensions, {_MAX_INPUT_PIXELS:,} pixels, "
            f"{_MAX_INPUT_SIDE:,} pixels per side). Resize the source image first."
        )


def _copy_admitted(image: Image.Image) -> Image.Image:
    # Pillow normally opens images lazily. Check the identified dimensions
    # before copy(), which loads the original full-resolution pixels.
    _admit_dimensions(image.size)
    copied = image.copy()
    if copied is image:
        raise ValueError("Image copy must be independently owned.")
    try:
        # Some decoders may revise identified dimensions during loading.
        _admit_dimensions(copied.size)
    except ValueError:
        copied.close()
        raise
    return copied


def _open_pil_image(image: ImageInput) -> Image.Image:
    """Decode supported, dimension-admitted inputs into an owned Pillow Image."""
    if isinstance(image, Image.Image):
        return _copy_admitted(image)
    if isinstance(image, bytes):
        with io.BytesIO(image) as source, closing(Image.open(source)) as opened:
            return _copy_admitted(opened)
    if isinstance(image, (str, Path)):
        path = Path(image)
        if not path.is_file():
            raise FileNotFoundError(f"Image file not found: {path}")
        with closing(Image.open(path)) as opened:
            return _copy_admitted(opened)
    raise TypeError(
        f"Unsupported image input type: {type(image).__name__}. "
        "Expected str, Path, PIL.Image.Image, or bytes."
    )


def _trim_whitespace_margins(img: Image.Image) -> Image.Image:
    """Gently trim uniform outer whitespace margins without cropping content."""
    # Each temporary owns its pixels. Release it as soon as its successor
    # exists, rather than keeping all full-resolution images until return.
    with closing(Image.new("RGB", img.size, (255, 255, 255))) as bg:
        color_diff = ImageChops.difference(img, bg)
    with closing(color_diff):
        diff = color_diff.convert("L")
    with closing(diff):
        mask = diff.point(lambda px: 255 if px > _TRIM_TOLERANCE else 0)
    with closing(mask):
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


def _replace_owned(previous: Image.Image, replacement: Image.Image) -> Image.Image:
    # Some transformations can retain their input (e.g. no margin crop).
    if previous is not replacement:
        previous.close()
    return replacement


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

    Input is limited to 24,000,000 pixels and 16,384 pixels per side before
    copying/processing identified dimensions. Larger images raise ValueError;
    resize the source explicitly if needed. This bounds full-resolution
    processing, not compressed input bytes or allocations inside image open.

    Steps:
      1. Optional EXIF transpose for rotated smartphone captures.
      2. Safe RGB conversion + gentle whitespace margin trim.
      3. Optional gentle ``autocontrast(cutoff=1)`` for faded thermal receipts.
      4. Aspect-preserving LANCZOS downscale ONLY when ``max(width, height) > max_side``.
    """
    if max_side < 64:
        raise ValueError(f"max_side must be >= 64, got {max_side}.")

    img = _open_pil_image(image)
    try:
        if auto_orient:
            img = _replace_owned(img, ImageOps.exif_transpose(img))

        img = _replace_owned(img, img.convert("RGB"))

        if trim_margins:
            img = _replace_owned(img, _trim_whitespace_margins(img))

        if enhance_contrast:
            img = _replace_owned(img, ImageOps.autocontrast(img, cutoff=1))

        width, height = img.size
        longest = max(width, height)
        if longest > max_side:
            scale = max_side / float(longest)
            new_size = (max(1, round(width * scale)), max(1, round(height * scale)))
            img = _replace_owned(img, img.resize(new_size, Image.Resampling.LANCZOS))

        save_kwargs: dict[str, object] = {}
        fmt = output_format.upper()
        if fmt in ("JPEG", "WEBP"):
            save_kwargs["quality"] = quality
        with io.BytesIO() as buf:
            img.save(buf, format=fmt, **save_kwargs)
            return buf.getvalue()
    finally:
        img.close()

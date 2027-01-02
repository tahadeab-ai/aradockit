"""Offline unit tests for pure-Pillow receipt preprocessing."""

from __future__ import annotations

import io
from pathlib import Path

import pytest
from PIL import Image, ImageChops, ImageDraw, ImageFile, ImageOps

import aradockit.preprocess as preprocessing
from aradockit import extract
from aradockit.backends.base import BackendResponse
from aradockit.preprocess import preprocess_image


def _image_size(data: bytes) -> tuple[int, int]:
    with Image.open(io.BytesIO(data)) as img:
        return img.size


def test_exif_orientation_transpose() -> None:
    img = Image.new("RGB", (200, 100), color=(255, 255, 255))
    exif = Image.Exif()
    exif[274] = 6  # Rotate 90 CW (so transposed size becomes 100x200)
    buf = io.BytesIO()
    img.save(buf, format="JPEG", exif=exif.tobytes())

    out = preprocess_image(buf.getvalue(), trim_margins=False, enhance_contrast=False)
    assert _image_size(out) == (100, 200)


def test_tall_thermal_receipt_downscales_preserving_aspect_ratio() -> None:
    img = Image.new("RGB", (800, 3200), color=(255, 255, 255))
    draw = ImageDraw.Draw(img)
    draw.rectangle((40, 40, 760, 3160), outline=(20, 20, 20), width=6)

    out = preprocess_image(img, max_side=1536, trim_margins=False)
    w, h = _image_size(out)
    assert h == 1536
    assert abs((w / h) - (800 / 3200)) < 0.01


def test_small_image_is_never_upscaled() -> None:
    img = Image.new("RGB", (320, 240), color=(240, 240, 240))
    out = preprocess_image(img, max_side=1536, trim_margins=False)
    assert _image_size(out) == (320, 240)


def test_extract_with_preprocess_enabled_and_disabled(tmp_path: Path) -> None:
    img_path = tmp_path / "receipt.png"
    img = Image.new("RGB", (400, 600), color=(255, 255, 255))
    img.save(img_path, format="PNG")

    res_on = extract(img_path, backend="mock", preprocess=True)
    res_off = extract(img_path, backend="mock", preprocess=False)
    assert res_on.schema_valid is True
    assert res_off.schema_valid is True
    assert res_on.abstain is False

@pytest.mark.parametrize(
    ("size", "accepted"),
    [
        ((6000, 4000), True),
        ((4000, 6000), True),
        ((16_384, 1), True),
        ((6001, 4000), False),
        ((16_385, 1), False),
        ((0, 1), False),
        ((1, 0), False),
    ],
)
def test_input_dimension_boundaries_without_large_allocations(
    size: tuple[int, int], accepted: bool
) -> None:
    if accepted:
        preprocessing._admit_dimensions(size)
    else:
        with pytest.raises(ValueError, match="Resize the source image first"):
            preprocessing._admit_dimensions(size)


@pytest.mark.parametrize("source_kind", ["path", "bytes", "pillow"])
def test_input_limit_rejects_before_full_pixel_load_or_copy(
    source_kind: str, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    # A small real, lazy PNG and a reduced test limit prove the admission
    # ordering without ever allocating or decoding a huge image.
    caller = Image.new("RGB", (17, 17), color=(12, 34, 56))
    path = tmp_path / "synthetic.png"
    caller.save(path)
    source = {"path": path, "bytes": path.read_bytes(), "pillow": caller}[source_kind]

    def unexpected(*args, **kwargs):
        pytest.fail("Oversize input reached pixel load or copy")

    with monkeypatch.context() as patch:
        patch.setattr(preprocessing, "_MAX_INPUT_PIXELS", 256)
        patch.setattr(Image.Image, "copy", unexpected)
        patch.setattr(ImageFile.ImageFile, "load", unexpected)
        with pytest.raises(ValueError, match=r"17x17.*preprocessing input limits.*256"):
            preprocess_image(source)
    assert caller.getpixel((0, 0)) == (12, 34, 56)
    caller.close()


def test_normal_trim_contrast_and_resize_preserve_legacy_pixels() -> None:
    image = Image.new("RGB", (128, 96), color="white")
    draw = ImageDraw.Draw(image)
    draw.rectangle((24, 20, 103, 75), fill=(180, 140, 100))
    draw.rectangle((36, 32, 90, 62), fill=(40, 55, 70))
    original = image.tobytes()
    # The normal rectangle's exact bounding box plus the original 8px
    # padding gives (16,12,112,84). Preserve contrast-before-resize order.
    crop = image.crop((16, 12, 112, 84))
    contrasted = ImageOps.autocontrast(crop, cutoff=1)
    expected = contrasted.resize((64, 48), Image.Resampling.LANCZOS)
    try:
        encoded = preprocess_image(image, max_side=64, output_format="PNG")
        with Image.open(io.BytesIO(encoded)) as result:
            assert result.size == expected.size
            assert result.mode == expected.mode
            assert result.tobytes() == expected.tobytes()
        assert image.tobytes() == original
    finally:
        expected.close()
        contrasted.close()
        crop.close()
        image.close()


@pytest.mark.parametrize("fail_at", ["none", "contrast", "save"])
def test_preprocessing_closes_owned_images_but_never_caller(
    fail_at: str, monkeypatch: pytest.MonkeyPatch
) -> None:
    caller = Image.new("RGB", (32, 32), color=(5, 6, 7))
    owned: list[Image.Image] = []
    closed: list[Image.Image] = []
    original_open = preprocessing._open_pil_image
    original_convert = Image.Image.convert
    original_close = Image.Image.close

    def capture_open(source):
        result = original_open(source)
        owned.append(result)
        return result

    def capture_convert(image, *args, **kwargs):
        result = original_convert(image, *args, **kwargs)
        if image is owned[0]:
            owned.append(result)
        return result

    def capture_close(image):
        closed.append(image)
        original_close(image)

    def same(image):
        # Simulate a transformation retaining its input. It must still be
        # live during this operation, and must not be closed twice later.
        assert image.getpixel((0, 0)) == (5, 6, 7)
        return image

    def contrast(image, *, cutoff):
        assert cutoff == 1
        if fail_at == "contrast":
            raise RuntimeError("synthetic contrast failure")
        return same(image)

    def fail_save(*args, **kwargs):
        raise RuntimeError("synthetic save failure")

    try:
        with monkeypatch.context() as patch:
            patch.setattr(preprocessing, "_open_pil_image", capture_open)
            patch.setattr(Image.Image, "convert", capture_convert)
            patch.setattr(Image.Image, "close", capture_close)
            patch.setattr(ImageOps, "exif_transpose", same)
            patch.setattr(preprocessing, "_trim_whitespace_margins", same)
            patch.setattr(ImageOps, "autocontrast", contrast)
            if fail_at == "save":
                patch.setattr(Image.Image, "save", fail_save)
            if fail_at == "none":
                result = preprocess_image(caller, output_format="PNG")
                assert _image_size(result) == (32, 32)
            else:
                with pytest.raises(RuntimeError, match=f"synthetic {fail_at} failure"):
                    preprocess_image(caller, output_format="PNG")
        assert len(owned) == 2 and owned[0] is not owned[1]
        assert all(sum(item is image for item in closed) == 1 for image in owned)
        assert all(item is not caller for item in closed)
        assert caller.getpixel((0, 0)) == (5, 6, 7)
    finally:
        caller.close()


def test_margin_temporaries_are_closed_even_if_bbox_fails(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    image = Image.new("RGB", (32, 32), color="white")
    temporaries: list[Image.Image] = []
    closed: list[Image.Image] = []
    original_new = Image.new
    original_difference = ImageChops.difference
    original_convert = Image.Image.convert
    original_point = Image.Image.point
    original_close = Image.Image.close

    def capture_new(*args, **kwargs):
        result = original_new(*args, **kwargs)
        temporaries.append(result)
        return result

    def capture_difference(*args, **kwargs):
        result = original_difference(*args, **kwargs)
        temporaries.append(result)
        return result

    def capture_convert(value, *args, **kwargs):
        result = original_convert(value, *args, **kwargs)
        if len(temporaries) == 2 and value is temporaries[1]:
            temporaries.append(result)
        return result

    def capture_point(value, *args, **kwargs):
        result = original_point(value, *args, **kwargs)
        if len(temporaries) == 3 and value is temporaries[2]:
            temporaries.append(result)
        return result

    def capture_close(value):
        closed.append(value)
        original_close(value)

    def fail_bbox(value, *args, **kwargs):
        assert value is temporaries[-1]
        raise RuntimeError("synthetic bbox failure")

    try:
        with monkeypatch.context() as patch:
            patch.setattr(Image, "new", capture_new)
            patch.setattr(ImageChops, "difference", capture_difference)
            patch.setattr(Image.Image, "convert", capture_convert)
            patch.setattr(Image.Image, "point", capture_point)
            patch.setattr(Image.Image, "close", capture_close)
            patch.setattr(Image.Image, "getbbox", fail_bbox)
            with pytest.raises(RuntimeError, match="synthetic bbox failure"):
                preprocessing._trim_whitespace_margins(image)
        assert len(temporaries) == 4
        assert all(sum(item is value for item in closed) == 1 for value in temporaries)
        assert all(item is not image for item in closed)
        assert image.getpixel((0, 0)) == (255, 255, 255)
    finally:
        image.close()


def test_copy_dimension_reproof_closes_rejected_owned_result(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    caller = Image.new("RGB", (8, 8), color="white")
    replacement = Image.new("RGB", (17, 17), color="white")
    try:
        with monkeypatch.context() as patch:
            patch.setattr(preprocessing, "_MAX_INPUT_PIXELS", 256)
            patch.setattr(caller, "copy", lambda: replacement)
            with pytest.raises(ValueError, match=r"17x17.*preprocessing input limits"):
                preprocess_image(caller)
        with pytest.raises(ValueError):
            replacement.getpixel((0, 0))
        assert caller.getpixel((0, 0)) == (255, 255, 255)
    finally:
        replacement.close()
        caller.close()


def test_extract_limit_blocks_backend_but_explicit_raw_bytes_bypass_is_unchanged(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    caller = Image.new("RGB", (17, 17), color="white")
    try:
        with io.BytesIO() as buffer:
            caller.save(buffer, format="PNG")
            source = buffer.getvalue()
    finally:
        caller.close()

    seen: list[bytes] = []

    class RecordingBackend:
        name = "recording"

        def infer(self, image_bytes: bytes, prompt: str) -> BackendResponse:
            seen.append(image_bytes)
            return BackendResponse(raw_text="{}", backend=self.name)

    monkeypatch.setattr(preprocessing, "_MAX_INPUT_PIXELS", 256)
    backend = RecordingBackend()
    with pytest.raises(ValueError, match=r"17x17.*preprocessing input limits"):
        extract(source, backend=backend)
    assert seen == []
    extract(source, backend=backend, preprocess=False)
    assert seen == [source]

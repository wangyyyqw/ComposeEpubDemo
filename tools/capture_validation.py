"""发布采集证据前校验实际 EPUB、布局和每页 PNG。"""

from hashlib import sha256
import math
from pathlib import Path
import struct
import zlib

from compare_layout import read_layout, require


def png_dimensions(path):
    data = path.read_bytes()
    require(data[:8] == b"\x89PNG\r\n\x1a\n", f"{path} 不是 PNG")
    offset, dimensions, image_data = 8, None, False
    while offset < len(data):
        require(offset + 12 <= len(data), f"{path} PNG 块头截断")
        length, kind = struct.unpack_from(">I4s", data, offset)
        end = offset + 8 + length
        require(end + 4 <= len(data), f"{path} PNG {kind!r} 块截断")
        payload = data[offset + 8:end]
        require(zlib.crc32(data[offset + 4:end]) == struct.unpack_from(">I", data, end)[0],
                f"{path} PNG {kind!r} 校验失败")
        if dimensions is None:
            require(kind == b"IHDR" and length == 13, f"{path} PNG 缺少首个 IHDR")
            dimensions = struct.unpack_from(">II", payload)
            require(all(dimensions), f"{path} PNG 尺寸无效")
        elif kind == b"IHDR":
            raise ValueError(f"{path} PNG 重复 IHDR")
        image_data |= kind == b"IDAT" and length > 0
        offset = end + 4
        if kind == b"IEND":
            require(length == 0 and image_data and offset == len(data), f"{path} PNG 结束块或图像数据无效")
            return dimensions
    raise ValueError(f"{path} PNG 缺少结束块")


def page_pngs(layout):
    for chapter in layout["chapters"]:
        for page in chapter["pages"]:
            name = f"s{chapter['index']:03d}-p{page['index']:03d}.png"
            require(page["png"] == name, f"PNG 文件名须为 {name}，实际 {page['png']!r}")
            yield name


def validate_capture(directory, epub, complete_spine=True):
    directory = Path(directory)
    layout = read_layout(directory / "layout.json", details=False)
    require(layout["input"]["sha256"] == sha256(Path(epub).read_bytes()).hexdigest(), "采集的 EPUB SHA-256 与输入不符")
    if complete_spine:
        book = layout.get("book")
        require(isinstance(book, dict) and type(book.get("spineCount")) is int and book["spineCount"] > 0,
                "book.spineCount 须为正整数")
        require([chapter["index"] for chapter in layout["chapters"]] == list(range(book["spineCount"])),
                "采集的章节下标与完整 spine 不符")
    config = layout["config"]
    require("baseLineHeight" in config, "采集缺少实际基础行高 baseLineHeight")
    for field in ("pageWidth", "pageHeight", "dpr"):
        require(type(config[field]) in (int, float) and math.isfinite(config[field]) and config[field] > 0,
                f"config.{field} 须为正有限数值")
    expected = tuple(math.floor(config[field] * config["dpr"] + 0.5) for field in ("pageWidth", "pageHeight"))
    try:
        for name in page_pngs(layout):
            actual = png_dimensions(directory / name)
            require(actual == expected, f"{name} PNG 尺寸为 {actual}，配置要求 {expected}")
    except (KeyError, OSError, struct.error) as exc:
        raise ValueError(f"采集页面不完整：{exc}") from exc
    return layout

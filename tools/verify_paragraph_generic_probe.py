#!/usr/bin/env python3
"""独立复算真实段落 PNG 指纹及逐候选对照；不修改原字体探针验收。"""

import argparse
from hashlib import sha256
import json
from pathlib import Path
import struct
import zlib


CANDIDATES = ("é", "ñ", "ø", "æ", "ß", "Ω", "Ж", "€", "−", "∑")
GENERICS = ("serif", "sans-serif")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def decode_argb_png(data):
    """解码 Android Bitmap 的非交错 RGB/RGBA8 PNG；复算与 getPixels 相同的 ARGB。"""
    require(data[:8] == b"\x89PNG\r\n\x1a\n", "不是 PNG")
    offset, dimensions, compressed, ended = 8, None, bytearray(), False
    while offset < len(data):
        require(offset + 12 <= len(data), "PNG 块头截断")
        length, kind = struct.unpack_from(">I4s", data, offset)
        end = offset + 8 + length
        require(end + 4 <= len(data), "PNG 块截断")
        payload = data[offset + 8:end]
        require(zlib.crc32(data[offset + 4:end]) == struct.unpack_from(">I", data, end)[0], "PNG CRC 错误")
        if dimensions is None:
            require(kind == b"IHDR" and length == 13, "PNG 缺少 IHDR")
            width, height, depth, color, compression, filtering, interlace = struct.unpack(">IIBBBBB", payload)
            require((width, height) == (256, 128), "诊断 PNG 尺寸不符")
            require(depth == 8 and color in (2, 6) and (compression, filtering, interlace) == (0, 0, 0),
                    "仅支持非交错 RGB/RGBA8 PNG")
            dimensions = width, height
        elif kind == b"IHDR":
            raise ValueError("重复 PNG IHDR")
        if kind == b"IDAT":
            compressed.extend(payload)
        offset = end + 4
        if kind == b"IEND":
            require(length == 0 and offset == len(data), "PNG 结束块无效")
            ended = True
            break
    require(ended and compressed, "PNG 不完整")
    bpp = 4 if color == 6 else 3
    width, height = dimensions
    stride = width * bpp
    raw = zlib.decompress(compressed)
    require(len(raw) == height * (stride + 1), "PNG 解压尺寸不符")
    previous, argb, ink, edge = bytearray(stride), bytearray(), 0, 0
    for y in range(height):
        method = raw[y * (stride + 1)]
        require(method in range(5), "PNG 过滤器不支持")
        row = bytearray(raw[y * (stride + 1) + 1:(y + 1) * (stride + 1)])
        for index in range(stride):
            left = row[index - bpp] if index >= bpp else 0
            above = previous[index]
            upper_left = previous[index - bpp] if index >= bpp else 0
            prediction = 0
            if method == 1:
                prediction = left
            elif method == 2:
                prediction = above
            elif method == 3:
                prediction = (left + above) // 2
            elif method == 4:
                estimate = left + above - upper_left
                distances = (abs(estimate - left), abs(estimate - above), abs(estimate - upper_left))
                prediction = (left, above, upper_left)[distances.index(min(distances))]
            row[index] = (row[index] + prediction) & 255
        for x in range(width):
            start = x * bpp
            red, green, blue = row[start:start + 3]
            alpha = row[start + 3] if bpp == 4 else 255
            argb.extend((alpha, red, green, blue))
            if (alpha, red, green, blue) != (255, 255, 255, 255):
                ink += 1
                edge += int(x in (0, width - 1) or y in (0, height - 1))
        previous = row
    return dict(width=width, height=height,
                argbSha256=sha256(struct.pack(">II", width, height) + argb).hexdigest(),
                inkPixels=ink, edgeInkPixels=edge)


def verify_pixels(directory, pixels, expected_name):
    require(pixels["png"] == expected_name, "诊断 PNG 路径与矩阵不符")
    data = (directory / expected_name).read_bytes()
    require(sha256(data).hexdigest() == pixels["pngSha256"], "诊断 PNG 文件 SHA 不符")
    actual = decode_argb_png(data)
    require(all(actual[field] == pixels[field] for field in actual), "诊断像素指纹或墨迹统计不符")
    return actual


def verify_probe(probe, directory):
    require(probe["status"] == "recorded" and probe["deviceExecution"] == "recorded", "无完整设备诊断记录")
    require(probe["diagnosticOnly"] is True and probe["replacesProductionAcceptance"] is False,
            "不得替代原字体验收")
    require(probe["glyphVerdict"] == "unsupported", "未截获实际 glyph，不得宣称字形通过")
    require(probe["localeChangedByProbe"] is False, "不得通过更改语言制造匹配")
    require(probe["candidateText"] == list(CANDIDATES) and probe["primaryText"] == "甲", "原候选或主族样本被更改")
    require(probe["releaseCheck"]["status"] == "passed" and probe["releaseCheck"]["fixtureDeleted"] is True
            and probe["releaseCheck"]["remainingFiles"] == [], "诊断资源释放失败")
    rows = probe["records"]
    expected = [(generic, weight, style, text) for weight in (400, 523, 700)
                for style in ("normal", "italic") for generic in GENERICS for text in (*CANDIDATES, "甲")]
    require(probe["sampleCount"] == len(rows) == len(expected), "诊断矩阵缺项")
    observed = {}
    for index, (row, key) in enumerate(zip(rows, expected)):
        require(row["index"] == index and tuple(row[field] for field in
                ("generic", "requestedWeight", "requestedStyle", "text")) == key, "诊断矩阵重复或顺序错误")
        require(row["role"] == ("primary" if key[-1] == "甲" else "tail"), "主族与尾族分类错误")
        q, g = row["production"], row["independentGeneric"]
        require(row["sameParametersExceptFamily"] is True and q["comparableInput"] == g["comparableInput"],
                "真实 TLR 参数存在字体族之外的差异")
        for label, path in (("q", q), ("g", g)):
            require(path["input"]["text"] == key[-1] and path["input"]["density"] == 1
                    and path["input"]["fontScale"] == 1 and path["geometry"]["lineCount"] == 1,
                    "非单候选真实段落或密度不符")
            require(path["input"]["style"]["fontWeight"] == key[1]
                    and path["input"]["style"]["fontStyle"].lower() == key[2], "实际 TLR 请求字重或样式不符")
            pixels = verify_pixels(directory, path["pixels"], f"paragraph-generic-probe/{label}-{index}.png")
            path = dict(path, verifiedPixels=pixels)
            observed[key, label] = path
    comparisons = []
    for generic, weight, style, text in expected:
        q = observed[(generic, weight, style, text), "q"]
        g = observed[(generic, weight, style, text), "g"]
        serif = observed[("serif", weight, style, text), "g"]
        sans = observed[("sans-serif", weight, style, text), "g"]
        usable = all(path["verifiedPixels"]["inkPixels"] > 0 and path["verifiedPixels"]["edgeInkPixels"] == 0
                     for path in (q, g, serif, sans))
        distinct = serif["verifiedPixels"]["argbSha256"] != sans["verifiedPixels"]["argbSha256"]
        pixel_equal = q["verifiedPixels"]["argbSha256"] == g["verifiedPixels"]["argbSha256"]
        role = "primary" if text == "甲" else "tail"
        status = "inconclusive" if not usable or role == "tail" and not distinct else "match" if pixel_equal else "different"
        comparisons.append(dict(generic=generic, requestedWeight=weight, requestedStyle=style, text=text,
                                role=role, status=status, independentGenericsDistinguishable=distinct,
                                samePixels=pixel_equal, sameGeometry=q["geometry"] == g["geometry"]))
    return dict(status="recorded", diagnosticOnly=True, glyphVerdict="unsupported", sampleCount=len(rows),
                tail={status: sum(row["role"] == "tail" and row["status"] == status for row in comparisons)
                      for status in ("match", "different", "inconclusive")},
                primaryPixels={status: sum(row["role"] == "primary" and row["status"] == status for row in comparisons)
                               for status in ("match", "different", "inconclusive")}, comparisons=comparisons)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="已完整回拉 layout.json 与诊断子目录的采集目录")
    args = parser.parse_args()
    layout = json.loads((args.directory / "layout.json").read_text())
    probe = layout["engine"]["productionParagraphGenericProbe"]
    print(json.dumps(verify_probe(probe, args.directory), ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()

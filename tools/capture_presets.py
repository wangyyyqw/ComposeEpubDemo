"""Flutter 和 Compose 共用的正文区尺寸与阅读字号。"""

# 正文区宽、高和阅读覆盖字号。整页在四边各加 16 CSS px。
PRESETS = {
    "snapshot": (358, 812, 18),
    "default": (320, 480, 16),
    "portrait": (360, 600, 18),
    "landscape": (600, 360, 22),
}

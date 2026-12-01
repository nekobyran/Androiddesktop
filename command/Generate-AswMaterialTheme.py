#!/usr/bin/env python3
"""Generate the compact ASW Material 3 Wine visual style.

The output is a PE resource-only DLL (a Wine v3 .msstyles file) with two
colour variants.  All bitmaps are generated from a few rounded primitives and
compiled into the DLL as RT_BITMAP resources, so the repository does not need
Wine's ~900 upstream theme images or a Windows resource compiler.

Resource layout and class/part/state names follow Wine 9.0's
dlls/light.msstyles/light.rc and dlls/uxtheme/stylemap.c.

Run from the project root:
    python command/Generate-AswMaterialTheme.py
"""

from __future__ import annotations

import io
import struct
from pathlib import Path

from PIL import Image, ImageDraw


ROOT = Path(__file__).resolve().parents[1]
OUTPUT = ROOT / "app/src/main/assets/asw/AswMaterial.msstyles"


LIGHT = {
    "background": (254, 247, 255),
    "surface": (254, 247, 255),
    "surface_lowest": (255, 255, 255),
    "surface_low": (247, 242, 250),
    "surface_container": (243, 237, 247),
    "surface_high": (236, 230, 240),
    "surface_highest": (230, 224, 233),
    "primary": (103, 80, 164),
    "on_primary": (255, 255, 255),
    "primary_container": (234, 221, 255),
    "on_primary_container": (33, 0, 93),
    "secondary_container": (232, 222, 248),
    "on_secondary_container": (29, 25, 43),
    "tertiary_container": (255, 216, 228),
    "on_tertiary_container": (49, 17, 29),
    "outline": (121, 116, 126),
    "outline_variant": (202, 196, 208),
    "on_surface": (29, 27, 32),
    "on_surface_variant": (73, 69, 79),
    "error": (179, 38, 30),
    "on_error": (255, 255, 255),
    "title": (243, 237, 247),
    "highlight": (103, 80, 164),
    "highlight_text": (255, 255, 255),
    "button_face": (236, 230, 240),
    "disabled": (121, 116, 126),
    "tab_page": (255, 255, 255),
    "tab_item": (243, 237, 247),
    "tab_item_hot": (236, 230, 240),
    "tab_item_disabled": (222, 216, 228),
    "tab_selected": (103, 80, 164),
    "tab_text": (29, 27, 32),
    "tab_text_selected": (255, 255, 255),
}

DARK = {
    "background": (20, 18, 24),
    "surface": (20, 18, 24),
    "surface_lowest": (15, 13, 19),
    "surface_low": (29, 27, 32),
    "surface_container": (33, 31, 38),
    "surface_high": (43, 41, 48),
    "surface_highest": (54, 52, 59),
    "primary": (208, 188, 255),
    "on_primary": (56, 30, 114),
    "primary_container": (79, 55, 139),
    "on_primary_container": (234, 221, 255),
    "secondary_container": (74, 68, 88),
    "on_secondary_container": (232, 222, 248),
    "tertiary_container": (99, 59, 72),
    "on_tertiary_container": (255, 216, 228),
    "outline": (147, 143, 153),
    "outline_variant": (73, 69, 79),
    "on_surface": (230, 225, 229),
    "on_surface_variant": (202, 196, 208),
    "error": (242, 184, 181),
    "on_error": (96, 20, 16),
    "title": (33, 31, 38),
    "highlight": (208, 188, 255),
    "highlight_text": (56, 30, 114),
    "button_face": (43, 41, 48),
    "disabled": (147, 143, 153),
    "tab_page": (254, 247, 255),
    "tab_item": (236, 230, 240),
    "tab_item_hot": (243, 237, 247),
    "tab_item_disabled": (214, 208, 222),
    "tab_selected": (79, 55, 139),
    "tab_text": (29, 27, 32),
    "tab_text_selected": (234, 221, 255),
}


def blend(a: tuple[int, int, int], b: tuple[int, int, int], amount: float) -> tuple[int, int, int]:
    return tuple(round(x + (y - x) * amount) for x, y in zip(a, b))


def rgba(color: tuple[int, int, int], alpha: int = 255) -> tuple[int, int, int, int]:
    return (*color, alpha)


def rgb_line(color: tuple[int, int, int]) -> str:
    return f"{color[0]} {color[1]} {color[2]}"


class Canvas:
    """Draw at 4x and downsample so small Wine bitmaps still look round."""

    def __init__(self, width: int, height: int) -> None:
        self.size = (width, height)
        self.image = Image.new("RGBA", (width * 4, height * 4), (0, 0, 0, 0))
        self.draw = ImageDraw.Draw(self.image)

    def rounded(
        self,
        box: tuple[int, int, int, int],
        radius: int,
        fill: tuple[int, int, int, int] | None = None,
        outline: tuple[int, int, int, int] | None = None,
        width: int = 0,
    ) -> None:
        self.draw.rounded_rectangle(
            tuple(v * 4 for v in box),
            radius=radius * 4,
            fill=fill,
            outline=outline,
            width=width * 4,
        )

    def ellipse(
        self,
        box: tuple[int, int, int, int],
        fill: tuple[int, int, int, int] | None = None,
        outline: tuple[int, int, int, int] | None = None,
        width: int = 0,
    ) -> None:
        self.draw.ellipse(
            tuple(v * 4 for v in box),
            fill=fill,
            outline=outline,
            width=width * 4,
        )

    def polygon(self, points: list[tuple[int, int]], fill: tuple[int, int, int, int]) -> None:
        self.draw.polygon([(x * 4, y * 4) for x, y in points], fill=fill)

    def line(self, points: list[tuple[int, int]], fill: tuple[int, int, int, int], width: int = 1) -> None:
        self.draw.line([(x * 4, y * 4) for x, y in points], fill=fill, width=width * 4)

    def image_bytes(self) -> Image.Image:
        return self.image.resize(self.size, Image.Resampling.LANCZOS)


def bmp_payload(image: Image.Image) -> bytes:
    data = io.BytesIO()
    image.save(data, "BMP")
    return data.getvalue()[14:]  # RT_BITMAP is a DIB, not a .bmp file.


def strip(images: list[Image.Image]) -> bytes:
    width = images[0].width
    height = images[0].height
    sheet = Image.new("RGBA", (width, height * len(images)), (0, 0, 0, 0))
    for index, image in enumerate(images):
        sheet.paste(image, (0, index * height))
    return bmp_payload(sheet)


def button_rows(p: dict[str, tuple[int, int, int]]) -> list[Image.Image]:
    fills = [
        p["secondary_container"],
        blend(p["secondary_container"], p["primary"], 0.22),
        p["primary_container"],
        p["surface_high"],
        p["primary"],
        p["primary"],
    ]
    outlines = [p["outline"], p["primary"], p["primary"], p["outline_variant"], p["primary"], p["primary"]]
    widths = [1, 1, 1, 1, 0, 0]
    result = []
    for fill, outline, border in zip(fills, outlines, widths):
        canvas = Canvas(40, 40)
        canvas.rounded((1, 1, 38, 38), 11, rgba(fill), rgba(outline), border)
        result.append(canvas.image_bytes())
    return result


def edit_rows(p: dict[str, tuple[int, int, int]]) -> list[Image.Image]:
    specs = [
        (p["surface_lowest"], p["outline"], 1),
        (p["surface_low"], p["on_surface_variant"], 1),
        (p["surface_low"], p["primary"], 2),
        (p["surface_container"], p["outline_variant"], 1),
        (p["surface_lowest"], p["primary"], 2),
        (p["surface_container"], p["outline_variant"], 1),
        (p["surface_lowest"], p["outline_variant"], 1),
        (p["surface_lowest"], p["outline"], 1),
    ]
    result = []
    for fill, outline, border in specs:
        canvas = Canvas(40, 40)
        canvas.rounded((1, 1, 38, 38), 8, rgba(fill), rgba(outline), border)
        result.append(canvas.image_bytes())
    return result


def combo_button_rows(p: dict[str, tuple[int, int, int]]) -> list[Image.Image]:
    specs = [
        (p["surface_lowest"], p["outline"], p["on_surface_variant"]),
        (p["surface_low"], p["primary"], p["on_surface"]),
        (p["primary_container"], p["primary"], p["on_primary_container"]),
        (p["surface_container"], p["outline_variant"], p["disabled"]),
    ]
    result = []
    for fill, outline, arrow in specs:
        canvas = Canvas(40, 40)
        canvas.rounded((1, 1, 38, 38), 8, rgba(fill), rgba(outline), 1)
        canvas.polygon([(26, 17), (34, 17), (30, 23)], rgba(arrow))
        result.append(canvas.image_bytes())
    return result


def groupbox_row(p: dict[str, tuple[int, int, int]]) -> list[Image.Image]:
    canvas = Canvas(40, 40)
    canvas.rounded((1, 1, 38, 38), 10, None, rgba(p["outline_variant"]), 1)
    return [canvas.image_bytes()]


def checkbox_rows(p: dict[str, tuple[int, int, int]]) -> list[Image.Image]:
    rows = []
    variants = [
        (p["surface_lowest"], p["outline"], False, False),
        (p["surface_high"], p["primary"], False, False),
        (p["surface_highest"], p["primary"], False, False),
        (p["surface_container"], p["outline_variant"], False, False),
        (p["primary"], p["primary"], True, False),
        (p["primary_container"], p["primary"], True, False),
        (p["primary_container"], p["primary"], True, False),
        (p["surface_high"], p["outline"], True, False),
        (p["primary"], p["primary"], False, True),
        (p["primary_container"], p["primary"], False, True),
        (p["primary_container"], p["primary"], False, True),
        (p["surface_high"], p["outline"], False, True),
    ]
    for fill, outline, checked, mixed in variants:
        canvas = Canvas(18, 18)
        canvas.rounded((1, 1, 16, 16), 4, rgba(fill), rgba(outline), 1)
        mark = rgba(p["on_primary"] if fill in (p["primary"], p["primary_container"]) else p["on_surface"])
        if checked:
            canvas.line([(4, 9), (7, 12), (14, 5)], mark, 2)
        if mixed:
            canvas.line([(5, 9), (12, 9)], mark, 2)
        rows.append(canvas.image_bytes())
    return rows


def radio_rows(p: dict[str, tuple[int, int, int]]) -> list[Image.Image]:
    specs = [
        (p["surface_lowest"], p["outline"], False),
        (p["surface_high"], p["primary"], False),
        (p["surface_highest"], p["primary"], False),
        (p["surface_container"], p["outline_variant"], False),
        (p["surface_lowest"], p["primary"], True),
        (p["surface_high"], p["primary"], True),
        (p["surface_highest"], p["primary"], True),
        (p["surface_container"], p["outline_variant"], True),
    ]
    rows = []
    for fill, outline, checked in specs:
        canvas = Canvas(18, 18)
        canvas.ellipse((1, 1, 16, 16), rgba(fill), rgba(outline), 1)
        if checked:
            dot = p["primary"] if fill != p["surface_container"] else p["outline"]
            canvas.ellipse((5, 5, 12, 12), rgba(dot))
        rows.append(canvas.image_bytes())
    return rows


def menu_bar_rows(p: dict[str, tuple[int, int, int]]) -> list[Image.Image]:
    specs = [
        (None, None, 0),
        (p["primary_container"], p["primary"], 1),
        (p["primary_container"], p["primary"], 1),
        (None, None, 0),
        (p["surface_high"], p["outline_variant"], 1),
        (p["surface_high"], p["outline_variant"], 1),
    ]
    rows = []
    for fill, outline, border in specs:
        canvas = Canvas(40, 30)
        if fill is not None:
            canvas.rounded((1, 2, 38, 27), 8, rgba(fill), rgba(outline), border)
        rows.append(canvas.image_bytes())
    return rows


def popup_item_rows(p: dict[str, tuple[int, int, int]]) -> list[Image.Image]:
    specs = [
        (None, None, 0),
        (p["primary_container"], p["primary"], 1),
        (None, None, 0),
        (p["surface_high"], p["outline_variant"], 1),
    ]
    rows = []
    for fill, outline, border in specs:
        canvas = Canvas(40, 28)
        if fill is not None:
            canvas.rounded((1, 2, 38, 25), 6, rgba(fill), rgba(outline), border)
        rows.append(canvas.image_bytes())
    return rows


def popup_background_rows(p: dict[str, tuple[int, int, int]]) -> list[Image.Image]:
    canvas = Canvas(40, 40)
    canvas.rounded((1, 1, 38, 38), 12, rgba(p["surface_container"]), rgba(p["outline_variant"]), 1)
    return [canvas.image_bytes()]


def menu_check_rows(p: dict[str, tuple[int, int, int]]) -> list[Image.Image]:
    rows = []
    for color, sign in [
        (p["on_surface"], "check"),
        (p["disabled"], "check"),
        (p["on_surface"], "dot"),
        (p["disabled"], "dot"),
    ]:
        canvas = Canvas(16, 16)
        if sign == "check":
            canvas.line([(3, 8), (6, 11), (13, 4)], rgba(color), 2)
        else:
            canvas.ellipse((5, 5, 10, 10), rgba(color))
        rows.append(canvas.image_bytes())
    return rows


def submenu_rows(p: dict[str, tuple[int, int, int]]) -> list[Image.Image]:
    rows = []
    for color in (p["on_surface"], p["disabled"]):
        canvas = Canvas(10, 10)
        canvas.polygon([(3, 2), (3, 8), (7, 5)], rgba(color))
        rows.append(canvas.image_bytes())
    return rows


def tab_rows(p: dict[str, tuple[int, int, int]]) -> list[Image.Image]:
    specs = [
        (p["tab_item"], p["outline"], 1),
        (p["tab_item_hot"], p["primary"], 1),
        (p["tab_selected"], p["tab_selected"], 0),
        (p["tab_item_disabled"], p["outline_variant"], 1),
        (p["tab_item"], p["primary"], 2),
    ]
    rows = []
    for fill, outline, border in specs:
        canvas = Canvas(40, 38)
        canvas.rounded((1, 1, 38, 37), 12, rgba(fill), rgba(outline), border)
        rows.append(canvas.image_bytes())
    return rows


def tooltip_rows(p: dict[str, tuple[int, int, int]]) -> list[Image.Image]:
    canvas = Canvas(40, 40)
    canvas.rounded((1, 1, 38, 38), 8, rgba(p["surface_highest"]), rgba(p["outline"]), 1)
    return [canvas.image_bytes()]


def progress_bar_rows(p: dict[str, tuple[int, int, int]], fill: bool) -> list[Image.Image]:
    canvas = Canvas(40, 40)
    canvas.rounded(
        (1, 1, 38, 38),
        8,
        rgba(p["primary"] if fill else p["surface_high"]),
        None if fill else rgba(p["outline_variant"]),
        0 if fill else 1,
    )
    return [canvas.image_bytes()]


def scroll_thumb_rows(p: dict[str, tuple[int, int, int]], vertical: bool) -> list[Image.Image]:
    colors = [p["outline"], p["primary"], p["primary_container"], p["outline_variant"], p["primary"]]
    rows = []
    for color in colors:
        canvas = Canvas(16, 32) if vertical else Canvas(32, 16)
        box = (1, 1, 14, 30) if vertical else (1, 1, 30, 14)
        canvas.rounded(box, 7, rgba(color), None, 0)
        rows.append(canvas.image_bytes())
    return rows


def trackbar_thumb_rows(p: dict[str, tuple[int, int, int]]) -> list[Image.Image]:
    colors = [p["primary"], blend(p["primary"], p["on_primary"], 0.18), p["primary_container"], p["outline_variant"], p["primary"]]
    rows = []
    for color in colors:
        canvas = Canvas(20, 20)
        canvas.ellipse((2, 2, 17, 17), rgba(color))
        rows.append(canvas.image_bytes())
    return rows


def scroll_arrow_rows(p: dict[str, tuple[int, int, int]]) -> list[Image.Image]:
    # ScrollBar.ArrowBtn state order: up/down/left/right, then the same four
    # hover states, each with normal/hot/pressed/disabled.
    rows = []
    for direction in ("up", "down", "left", "right"):
        for state in range(4):
            fill = [p["surface_container"], p["primary_container"], p["surface_highest"], p["surface_container"]][state]
            color = [p["on_surface_variant"], p["on_primary_container"], p["on_primary_container"], p["disabled"]][state]
            canvas = Canvas(16, 16)
            canvas.rounded((0, 0, 15, 15), 3, rgba(fill), None, 0)
            if direction == "up":
                canvas.polygon([(8, 4), (4, 10), (12, 10)], rgba(color))
            elif direction == "down":
                canvas.polygon([(8, 12), (4, 6), (12, 6)], rgba(color))
            elif direction == "left":
                canvas.polygon([(4, 8), (10, 4), (10, 12)], rgba(color))
            else:
                canvas.polygon([(12, 8), (6, 4), (6, 12)], rgba(color))
            rows.append(canvas.image_bytes())
    for direction in ("up", "down", "left", "right"):
        fill = p["primary_container"]
        color = p["on_primary_container"]
        canvas = Canvas(16, 16)
        canvas.rounded((0, 0, 15, 15), 3, rgba(fill), None, 0)
        if direction == "up":
            canvas.polygon([(8, 4), (4, 10), (12, 10)], rgba(color))
        elif direction == "down":
            canvas.polygon([(8, 12), (4, 6), (12, 6)], rgba(color))
        elif direction == "left":
            canvas.polygon([(4, 8), (10, 4), (10, 12)], rgba(color))
        else:
            canvas.polygon([(12, 8), (6, 4), (6, 12)], rgba(color))
        rows.append(canvas.image_bytes())
    return rows


def status_rows(p: dict[str, tuple[int, int, int]]) -> list[Image.Image]:
    canvas = Canvas(40, 40)
    canvas.draw.rectangle((0, 0, 160, 160), fill=rgba(p["surface_container"]))
    return [canvas.image_bytes()]


def build_images(prefix: str, p: dict[str, tuple[int, int, int]]) -> dict[str, bytes]:
    prefix = prefix.upper()
    return {
        f"{prefix}_BUTTON_BMP": strip(button_rows(p)),
        f"{prefix}_EDIT_BMP": strip(edit_rows(p)),
        f"{prefix}_COMBO_BORDER_BMP": strip(edit_rows(p)[1:3] + [edit_rows(p)[4], edit_rows(p)[3]]),
        f"{prefix}_COMBO_BUTTON_BMP": strip(combo_button_rows(p)),
        f"{prefix}_GROUPBOX_BMP": strip(groupbox_row(p)),
        f"{prefix}_CHECKBOX_BMP": strip(checkbox_rows(p)),
        f"{prefix}_RADIO_BMP": strip(radio_rows(p)),
        f"{prefix}_MENU_BAR_BMP": strip(menu_bar_rows(p)),
        f"{prefix}_MENU_ITEM_BMP": strip(popup_item_rows(p)),
        f"{prefix}_MENU_POPUP_BMP": strip(popup_background_rows(p)),
        f"{prefix}_MENU_CHECK_BMP": strip(menu_check_rows(p)),
        f"{prefix}_SUBMENU_BMP": strip(submenu_rows(p)),
        f"{prefix}_TAB_BMP": strip(tab_rows(p)),
        f"{prefix}_TOOLTIP_BMP": strip(tooltip_rows(p)),
        f"{prefix}_PROGRESS_BAR_BMP": strip(progress_bar_rows(p, False)),
        f"{prefix}_PROGRESS_FILL_BMP": strip(progress_bar_rows(p, True)),
        f"{prefix}_THUMB_V_BMP": strip(scroll_thumb_rows(p, True)),
        f"{prefix}_THUMB_H_BMP": strip(scroll_thumb_rows(p, False)),
        f"{prefix}_TRACKBAR_THUMB_BMP": strip(trackbar_thumb_rows(p)),
        f"{prefix}_SCROLL_ARROW_BMP": strip(scroll_arrow_rows(p)),
        f"{prefix}_STATUS_BMP": strip(status_rows(p)),
    }


def theme_ini(p: dict[str, tuple[int, int, int]], prefix: str) -> str:
    c = lambda name: rgb_line(p[name])
    image = lambda name: f"{prefix.upper()}_{name.upper()}.bmp"
    lines = [
        "[Globals]",
        f"EdgeLightColor = {c('surface_lowest')}",
        f"EdgeHighLightColor = {c('surface_lowest')}",
        f"EdgeShadowColor = {c('outline_variant')}",
        f"EdgeDkShadowColor = {c('outline')}",
        f"EdgeFillColor = {c('surface')}",
        "Font = DejaVu Sans, 9",
        "",
        "[SysMetrics]",
        "ScrollbarWidth = 12",
        "ScrollbarHeight = 12",
        f"Scrollbar = {c('surface_container')}",
        f"Background = {c('background')}",
        f"ActiveCaption = {c('title')}",
        f"InactiveCaption = {c('surface_container')}",
        f"Menu = {c('surface_container')}",
        f"Window = {c('surface_lowest')}",
        f"WindowFrame = {c('outline')}",
        f"MenuText = {c('on_surface')}",
        f"WindowText = {c('on_surface')}",
        f"CaptionText = {c('on_surface')}",
        f"ActiveBorder = {c('surface_container')}",
        f"InactiveBorder = {c('surface_container')}",
        f"AppWorkSpace = {c('surface_container')}",
        f"Highlight = {c('highlight')}",
        f"HighlightText = {c('highlight_text')}",
        f"BtnFace = {c('button_face')}",
        f"BtnShadow = {c('outline_variant')}",
        f"GrayText = {c('disabled')}",
        f"BtnText = {c('on_surface')}",
        f"InactiveCaptionText = {c('on_surface_variant')}",
        f"BtnHighlight = {c('surface_lowest')}",
        f"DkShadow3d = {c('outline')}",
        f"Light3d = {c('surface_high')}",
        f"InfoText = {c('on_surface')}",
        f"InfoBk = {c('surface_high')}",
        f"ButtonAlternateFace = {c('surface_container')}",
        f"HotTracking = {c('primary')}",
        f"GradientActiveCaption = {c('title')}",
        f"GradientInactiveCaption = {c('surface_container')}",
        f"MenuHilight = {c('primary_container')}",
        f"MenuBar = {c('surface_container')}",
        "CaptionFont = DejaVu Sans, 9, bold",
        "CaptionBarHeight = 28",
        "SmallCaptionFont = DejaVu Sans, 8, bold",
        "SMCaptionBarHeight = 20",
        "SMCaptionBarWidth = 20",
        "MenuFont = DejaVu Sans, 9",
        "StatusFont = DejaVu Sans, 8",
        "MsgBoxFont = DejaVu Sans, 9",
        "IconTitleFont = DejaVu Sans, 8",
        "FlatMenus = true",
        "",
        "; Button",
        "[Button]",
        "Font = DejaVu Sans, 9",
        f"TextColor = {c('on_surface')}",
        "",
        "[Button.Pushbutton]",
        "BgType = ImageFile",
        f"ImageFile = {image('button')}",
        "ImageCount = 6",
        "ImageLayout = Vertical",
        "SizingType = Stretch",
        "SizingMargins = 11, 11, 11, 11",
        "ContentMargins = 12, 12, 5, 5",
        "Transparent = True",
        f"TextColor = {c('on_secondary_container')}",
        "",
        f"[Button.Pushbutton(Hot)]\nTextColor = {c('on_secondary_container')}",
        f"[Button.Pushbutton(Pressed)]\nTextColor = {c('on_primary_container')}",
        f"[Button.Pushbutton(Disabled)]\nTextColor = {c('disabled')}",
        f"[Button.Pushbutton(Defaulted)]\nTextColor = {c('on_primary')}",
        f"[Button.Pushbutton(Defaulted_Animating)]\nTextColor = {c('on_primary')}",
        "",
        "[Button.Checkbox]",
        "BgType = ImageFile",
        f"ImageFile = {image('checkbox')}",
        "ImageCount = 12",
        "ImageLayout = Vertical",
        "SizingType = TrueSize",
        "Transparent = True",
        "SizingMargins = 0, 0, 0, 0",
        "ContentMargins = 5, 0, 0, 0",
        f"TextColor = {c('on_surface')}",
        "",
        f"[Button.Checkbox(UncheckedDisabled)]\nTextColor = {c('disabled')}",
        f"[Button.Checkbox(CheckedDisabled)]\nTextColor = {c('disabled')}",
        f"[Button.Checkbox(MixedDisabled)]\nTextColor = {c('disabled')}",
        "",
        "[Button.Radiobutton]",
        "BgType = ImageFile",
        f"ImageFile = {image('radio')}",
        "ImageCount = 8",
        "ImageLayout = Vertical",
        "SizingType = TrueSize",
        "Transparent = True",
        "SizingMargins = 0, 0, 0, 0",
        "ContentMargins = 5, 0, 0, 0",
        f"TextColor = {c('on_surface')}",
        "",
        f"[Button.Radiobutton(UncheckedDisabled)]\nTextColor = {c('disabled')}",
        f"[Button.Radiobutton(CheckedDisabled)]\nTextColor = {c('disabled')}",
        "",
        "[Button.Groupbox]",
        "BgType = ImageFile",
        f"ImageFile = {image('groupbox')}",
        "ImageCount = 1",
        "SizingType = Stretch",
        "SizingMargins = 12, 12, 12, 12",
        "Transparent = True",
        "BorderOnly = True",
        f"TextColor = {c('on_surface')}",
        "",
        "; Text input",
        "[Edit]",
        "BgType = BorderFill",
        "BorderSize = 1",
        f"FillColor = {c('surface_lowest')}",
        f"BorderColor = {c('outline')}",
        f"TextColor = {c('on_surface')}",
        "Font = DejaVu Sans, 9",
        "ContentMargins = 8, 8, 5, 5",
        "",
        "[Edit.EditText]",
        "BgType = ImageFile",
        f"ImageFile = {image('edit')}",
        "ImageCount = 8",
        "ImageLayout = Vertical",
        "SizingType = Stretch",
        "SizingMargins = 9, 9, 9, 9",
        "ContentMargins = 10, 10, 5, 5",
        "Transparent = True",
        f"TextColor = {c('on_surface')}",
        "",
        f"[Edit.EditText(Disabled)]\nTextColor = {c('disabled')}",
        f"[Edit.EditText(ReadOnly)]\nTextColor = {c('on_surface_variant')}",
        f"[Edit.EditText(CueBanner)]\nTextColor = {c('on_surface_variant')}",
        "",
        "[ComboBox]",
        "BgType = BorderFill",
        "BorderSize = 0",
        f"FillColor = {c('surface_lowest')}",
        f"TextColor = {c('on_surface')}",
        "Font = DejaVu Sans, 9",
        "",
        "[ComboBox.Border]",
        "BgType = ImageFile",
        f"ImageFile = {image('combo_border')}",
        "ImageCount = 4",
        "ImageLayout = Vertical",
        "SizingType = Stretch",
        "SizingMargins = 9, 9, 9, 9",
        "ContentMargins = 8, 8, 4, 4",
        "Transparent = True",
        "",
        "[ComboBox.ReadOnly]",
        "BgType = BorderFill",
        "BorderSize = 0",
        f"FillColor = {c('surface_container')}",
        f"TextColor = {c('on_surface_variant')}",
        "",
        "[ComboBox.DropDownButton]",
        "BgType = ImageFile",
        f"ImageFile = {image('combo_button')}",
        "ImageCount = 4",
        "ImageLayout = Vertical",
        "SizingType = Stretch",
        "SizingMargins = 8, 8, 8, 20",
        "ContentMargins = 0, 0, 0, 0",
        "Transparent = True",
        "",
        "[ComboBox.DropDownButtonRight]",
        "BgType = ImageFile",
        f"ImageFile = {image('combo_button')}",
        "ImageCount = 4",
        "ImageLayout = Vertical",
        "SizingType = Stretch",
        "SizingMargins = 8, 8, 8, 20",
        "Transparent = True",
        "",
        "[ComboBox.DropDownButtonLeft]",
        "BgType = ImageFile",
        f"ImageFile = {image('combo_button')}",
        "ImageCount = 4",
        "ImageLayout = Vertical",
        "SizingType = Stretch",
        "SizingMargins = 8, 8, 8, 20",
        "Transparent = True",
        "",
        f"[ComboBox.DropDownItem(Normal)]\nFillColor = {c('surface_container')}\nTextColor = {c('on_surface')}",
        f"[ComboBox.DropDownItem(HighLighted)]\nFillColor = {c('primary_container')}\nTextColor = {c('on_primary_container')}",
        f"[ComboBox.CueBanner]\nTextColor = {c('on_surface_variant')}",
        "",
        "; Tables and lists",
        "[Header]",
        "BgType = BorderFill",
        "BorderSize = 0",
        f"FillColor = {c('surface_container')}",
        f"TextColor = {c('on_surface_variant')}",
        "Font = DejaVu Sans, 8",
        "ContentMargins = 9, 9, 1, 2",
        "",
        "[Header.HeaderItem]",
        "BgType = BorderFill",
        "BorderSize = 0",
        f"FillColor = {c('surface_container')}",
        f"TextColor = {c('on_surface_variant')}",
        "ContentMargins = 9, 9, 1, 2",
        "",
        f"[Header.HeaderItem(Hot)]\nFillColor = {c('surface_high')}",
        f"[Header.HeaderItem(Pressed)]\nFillColor = {c('primary_container')}\nTextColor = {c('on_primary_container')}",
        "",
        "[ListView.ListItem]",
        "BgType = BorderFill",
        "BorderSize = 0",
        f"FillColor = {c('surface_lowest')}",
        f"TextColor = {c('on_surface')}",
        "ContentMargins = 6, 6, 3, 3",
        "",
        f"[ListView.ListItem(Hot)]\nFillColor = {c('surface_high')}",
        f"[ListView.ListItem(Selected)]\nFillColor = {c('primary_container')}\nTextColor = {c('on_primary_container')}",
        f"[ListView.ListItem(SelectedNotFocus)]\nFillColor = {c('surface_highest')}\nTextColor = {c('on_surface')}",
        f"[ListView.ListItem(HotSelected)]\nFillColor = {c('primary_container')}\nTextColor = {c('on_primary_container')}",
        f"[ListView.ListItem(Disabled)]\nTextColor = {c('disabled')}",
        "",
        "[TreeView.TreeItem]",
        "BgType = BorderFill",
        "BorderSize = 0",
        f"FillColor = {c('surface_lowest')}",
        f"TextColor = {c('on_surface')}",
        "",
        f"[TreeView.TreeItem(Hot)]\nFillColor = {c('surface_high')}",
        f"[TreeView.TreeItem(Selected)]\nFillColor = {c('primary_container')}\nTextColor = {c('on_primary_container')}",
        "",
        "; Menus",
        "[Menu.BarBackground]",
        "BgType = BorderFill",
        "BorderSize = 0",
        f"FillColor = {c('surface_container')}",
        "",
        "[Menu.BarItem]",
        "BgType = ImageFile",
        f"ImageFile = {image('menu_bar')}",
        "ImageCount = 6",
        "ImageLayout = Vertical",
        "SizingType = Stretch",
        "SizingMargins = 8, 8, 8, 8",
        "ContentMargins = 8, 8, 4, 4",
        "Transparent = True",
        f"TextColor = {c('on_surface')}",
        "",
        f"[Menu.BarItem(Hot)]\nTextColor = {c('on_primary_container')}",
        f"[Menu.BarItem(Pushed)]\nTextColor = {c('on_primary_container')}",
        f"[Menu.BarItem(Disabled)]\nTextColor = {c('disabled')}",
        "",
        "[Menu.PopupBackground]",
        "BgType = ImageFile",
        f"ImageFile = {image('menu_popup')}",
        "ImageCount = 1",
        "SizingType = Stretch",
        "SizingMargins = 12, 12, 12, 12",
        "Transparent = True",
        "",
        "[Menu.PopupBorders]\nBgType = None",
        f"[Menu.PopupGutter]\nBgType = BorderFill\nBorderSize = 0\nFillColor = {c('surface_container')}",
        "",
        "[Menu.PopupItem]",
        "BgType = ImageFile",
        f"ImageFile = {image('menu_item')}",
        "ImageCount = 4",
        "ImageLayout = Vertical",
        "SizingType = Stretch",
        "SizingMargins = 7, 7, 7, 7",
        "ContentMargins = 9, 12, 4, 4",
        "Transparent = True",
        f"TextColor = {c('on_surface')}",
        "",
        f"[Menu.PopupItem(Hot)]\nTextColor = {c('on_primary_container')}",
        f"[Menu.PopupItem(Disabled)]\nTextColor = {c('disabled')}",
        f"[Menu.PopupItem(DisabledHot)]\nTextColor = {c('disabled')}",
        "",
        "[Menu.PopupCheck]",
        "BgType = ImageFile",
        f"ImageFile = {image('menu_check')}",
        "ImageCount = 4",
        "ImageLayout = Vertical",
        "SizingType = TrueSize",
        "ContentMargins = 6, 6, 0, 0",
        "Transparent = True",
        "",
        f"[Menu.PopupCheckBackground]\nBgType = BorderFill\nBorderSize = 0\nFillColor = {c('surface_container')}",
        "",
        "[Menu.PopupSubmenu]",
        "BgType = ImageFile",
        f"ImageFile = {image('submenu')}",
        "ImageCount = 2",
        "ImageLayout = Vertical",
        "SizingType = TrueSize",
        "ContentMargins = 2, 7, 3, 3",
        "Transparent = True",
        "",
        f"[Menu.PopupSeparator]\nBgType = BorderFill\nBorderSize = 0\nFillColor = {c('outline_variant')}",
        "",
        "; Progress, scrollbars and sliders",
        "[Progress.Bar]",
        "BgType = ImageFile",
        f"ImageFile = {image('progress_bar')}",
        "ImageCount = 1",
        "SizingType = Stretch",
        "SizingMargins = 8, 8, 8, 8",
        "MinSize = 10, 10",
        "",
        "[Progress.BarVert]",
        "BgType = ImageFile",
        f"ImageFile = {image('progress_bar')}",
        "ImageCount = 1",
        "SizingType = Stretch",
        "SizingMargins = 8, 8, 8, 8",
        "MinSize = 10, 10",
        "",
        "[Progress.Chunk]",
        "BgType = ImageFile",
        f"ImageFile = {image('progress_fill')}",
        "ImageCount = 1",
        "SizingType = Stretch",
        "SizingMargins = 8, 8, 8, 8",
        "",
        "[Progress.ChunkVert]",
        "BgType = ImageFile",
        f"ImageFile = {image('progress_fill')}",
        "ImageCount = 1",
        "SizingType = Stretch",
        "SizingMargins = 8, 8, 8, 8",
        "",
        f"[Progress.Fill]\nBgType = BorderFill\nBorderSize = 0\nFillColor = {c('primary')}",
        f"[Progress.FillVert]\nBgType = BorderFill\nBorderSize = 0\nFillColor = {c('primary')}",
        f"[Progress.Fill(Error)]\nFillColor = {c('error')}",
        f"[Progress.Fill(Paused)]\nFillColor = {c('outline')}",
        f"[Progress.TransparentBar]\nFillColor = {c('surface_high')}",
        "",
        "[ScrollBar]",
        "BgType = BorderFill",
        "BorderSize = 0",
        f"FillColor = {c('surface_container')}",
        "",
        "[ScrollBar.ArrowBtn]",
        "BgType = ImageFile",
        f"ImageFile = {image('scroll_arrow')}",
        "ImageCount = 20",
        "ImageLayout = Vertical",
        "SizingType = TrueSize",
        "Transparent = True",
        "SizingMargins = 0, 0, 0, 0",
        "",
        "[ScrollBar.ThumbBtnVert]",
        "BgType = ImageFile",
        f"ImageFile = {image('thumb_v')}",
        "ImageCount = 5",
        "ImageLayout = Vertical",
        "SizingType = Stretch",
        "SizingMargins = 8, 8, 8, 8",
        "ContentMargins = 0, 0, 0, 0",
        "",
        "[ScrollBar.ThumbBtnHorz]",
        "BgType = ImageFile",
        f"ImageFile = {image('thumb_h')}",
        "ImageCount = 5",
        "ImageLayout = Vertical",
        "SizingType = Stretch",
        "SizingMargins = 8, 8, 8, 8",
        "ContentMargins = 0, 0, 0, 0",
        "",
        f"[ScrollBar.LowerTrackVert]\nBgType = BorderFill\nBorderSize = 0\nFillColor = {c('surface_container')}",
        f"[ScrollBar.UpperTrackVert]\nBgType = BorderFill\nBorderSize = 0\nFillColor = {c('surface_container')}",
        f"[ScrollBar.LowerTrackHorz]\nBgType = BorderFill\nBorderSize = 0\nFillColor = {c('surface_container')}",
        f"[ScrollBar.UpperTrackHorz]\nBgType = BorderFill\nBorderSize = 0\nFillColor = {c('surface_container')}",
        "",
        "[TrackBar.Track]",
        "BgType = BorderFill",
        "BorderSize = 0",
        f"FillColor = {c('outline_variant')}",
        "",
        "[TrackBar.Thumb]",
        "BgType = ImageFile",
        f"ImageFile = {image('trackbar_thumb')}",
        "ImageCount = 5",
        "ImageLayout = Vertical",
        "SizingType = TrueSize",
        "Transparent = True",
        "",
        "; Tabs, toolbars and status",
        "[Tab]",
        "BgType = ImageFile",
        f"ImageFile = {image('tab')}",
        "ImageCount = 5",
        "ImageLayout = Vertical",
        "SizingType = Stretch",
        "SizingMargins = 11, 11, 11, 11",
        "ContentMargins = 4, 4, 1, 1",
        "Transparent = True",
        f"TextColor = {c('tab_text')}",
        "",
        "[Tab.Pane]",
        "BgType = BorderFill",
        "BorderSize = 0",
        f"FillColor = {c('tab_page')}",
        "",
        "[Tab.Body]",
        "BgType = BorderFill",
        "BorderSize = 0",
        f"FillColor = {c('tab_page')}",
        "",
        "[Tab.TabItem]",
        "BgType = ImageFile",
        f"ImageFile = {image('tab')}",
        "ImageCount = 5",
        "ImageLayout = Vertical",
        "SizingType = Stretch",
        "SizingMargins = 11, 11, 11, 11",
        "ContentMargins = 4, 4, 1, 1",
        "Transparent = True",
        f"TextColor = {c('tab_text')}",
        "",
        f"[Tab.TabItem(Hot)]\nTextColor = {c('tab_text')}",
        f"[Tab.TabItem(Selected)]\nTextColor = {c('tab_text_selected')}",
        f"[Tab.TabItem(Disabled)]\nTextColor = {c('tab_text')}",
        f"[Tab.TabItem(Focused)]\nTextColor = {c('tab_text')}",
        "",
        "[Tab.TopTabItem]",
        "BgType = ImageFile",
        f"ImageFile = {image('tab')}",
        "ImageCount = 5",
        "ImageLayout = Vertical",
        "SizingType = Stretch",
        "SizingMargins = 11, 11, 11, 11",
        "ContentMargins = 4, 4, 1, 1",
        "Transparent = True",
        f"TextColor = {c('tab_text')}",
        "",
        f"[Tab.TopTabItem(Hot)]\nTextColor = {c('tab_text')}",
        f"[Tab.TopTabItem(Selected)]\nTextColor = {c('tab_text_selected')}",
        f"[Tab.TopTabItem(Disabled)]\nTextColor = {c('tab_text')}",
        f"[Tab.TopTabItem(Focused)]\nTextColor = {c('tab_text')}",
        "",
        "[Toolbar]",
        "BgType = BorderFill",
        "BorderSize = 0",
        f"FillColor = {c('surface_container')}",
        "",
        "[Toolbar.Button]",
        "BgType = ImageFile",
        f"ImageFile = {image('button')}",
        "ImageCount = 6",
        "ImageLayout = Vertical",
        "SizingType = Stretch",
        "SizingMargins = 11, 11, 11, 11",
        "ContentMargins = 6, 6, 4, 4",
        "Transparent = True",
        f"TextColor = {c('on_secondary_container')}",
        "",
        f"[Toolbar.Button(Hot)]\nTextColor = {c('on_secondary_container')}",
        f"[Toolbar.Button(Pressed)]\nTextColor = {c('on_primary_container')}",
        f"[Toolbar.Button(Disabled)]\nTextColor = {c('disabled')}",
        "",
        "[Status]",
        "BgType = BorderFill",
        "BorderSize = 0",
        f"FillColor = {c('surface_container')}",
        f"TextColor = {c('on_surface')}",
        "Font = DejaVu Sans, 8",
        "ContentMargins = 8, 8, 3, 3",
        "",
        "[Status.Pane]",
        "BgType = ImageFile",
        f"ImageFile = {image('status')}",
        "ImageCount = 1",
        "SizingType = Tile",
        "Transparent = False",
        f"TextColor = {c('on_surface_variant')}",
        "Font = DejaVu Sans, 8",
        "ContentMargins = 8, 8, 3, 3",
        "",
        "[Status.GripperPane]\nBgType = None",
        "",
        "[Tooltip.Standard]",
        "BgType = ImageFile",
        f"ImageFile = {image('tooltip')}",
        "ImageCount = 1",
        "SizingType = Stretch",
        "SizingMargins = 8, 8, 8, 8",
        "ContentMargins = 9, 9, 6, 6",
        "Transparent = True",
        f"TextColor = {c('on_surface')}",
        "Font = DejaVu Sans, 8",
        "",
        f"[Tooltip.StandardTitle]\nTextColor = {c('on_surface')}\nFont = DejaVu Sans, 9, bold",
        "",
        "; Task dialogs and rebar",
        f"[TaskDialog.PrimaryPanel]\nBgType = BorderFill\nBorderSize = 0\nFillColor = {c('surface')}\nContentMargins = 12, 12, 12, 12",
        f"[TaskDialog.MainInstructionPane]\nTextColor = {c('on_surface')}\nFont = DejaVu Sans, 12, bold",
        f"[TaskDialog.ContentPane]\nTextColor = {c('on_surface_variant')}\nFont = DejaVu Sans, 9",
        f"[TaskDialog.FootnotePane]\nBgType = BorderFill\nBorderSize = 0\nFillColor = {c('surface_container')}",
        f"[TaskDialog.FootnoteArea]\nFillColor = {c('surface_container')}",
        "",
        "[Rebar]",
        "BgType = BorderFill",
        "BorderSize = 0",
        f"FillColor = {c('surface_container')}",
        "",
    ]
    return "\r\n".join(lines) + "\r\n"


def align(value: int, boundary: int) -> int:
    return (value + boundary - 1) // boundary * boundary


def build_resources(
    light_ini: str,
    dark_ini: str,
    light_images: dict[str, bytes],
    dark_images: dict[str, bytes],
) -> list[tuple[str | int, str | int, bytes]]:
    resources: list[tuple[str | int, str | int, bytes]] = [
        ("PACKTHEM_VERSION", 1, struct.pack("<H", 3)),
        ("COLORNAMES", 1, "AswLight\0AswDark\0\0".encode("utf-16le")),
        ("SIZENAMES", 1, "NormalSize\0\0".encode("utf-16le")),
        ("FILERESNAMES", 1, "ASW_LIGHT_INI\0ASW_DARK_INI\0\0".encode("utf-16le")),
        ("TEXTFILE", "themes_ini", "[documentation]\r\nDisplayName = ASW Material 3\r\nToolTip = Material 3 visual style for Wine applications\r\n".encode("utf-16le")),
        ("TEXTFILE", "THEMES_INI", "[documentation]\r\nDisplayName = ASW Material 3\r\nToolTip = Material 3 visual style for Wine applications\r\n".encode("utf-16le")),
        ("TEXTFILE", "ASW_LIGHT_INI", light_ini.encode("utf-16le")),
        ("TEXTFILE", "ASW_DARK_INI", dark_ini.encode("utf-16le")),
    ]
    for name, data in light_images.items():
        resources.append((2, name, data))
    for name, data in dark_images.items():
        resources.append((2, name, data))
    return resources


def build_pe(resources: list[tuple[str | int, str | int, bytes]]) -> bytes:
    types: dict[str | int, dict[str | int, bytes]] = {}
    for type_name, res_name, data in resources:
        types.setdefault(type_name, {})[res_name] = data

    def sort_key(value: str | int) -> tuple[int, str | int]:
        return (0, value) if isinstance(value, str) else (1, value)

    sorted_types = sorted(types, key=sort_key)
    string_offsets: dict[str, int] = {}
    offset = 0

    root_offset = offset
    offset += 16 + 8 * len(sorted_types)
    type_offsets: dict[str | int, int] = {}
    for type_name in sorted_types:
        type_offsets[type_name] = offset
        offset += 16 + 8 * len(types[type_name])

    language_offsets: dict[tuple[str | int, str | int], int] = {}
    for type_name in sorted_types:
        for res_name in types[type_name]:
            language_offsets[(type_name, res_name)] = offset
            offset += 16 + 8

    def add_string(value: str) -> int:
        nonlocal offset
        if value not in string_offsets:
            string_offsets[value] = offset
            offset += 2 + len(value) * 2
        return string_offsets[value]

    for type_name in sorted_types:
        if isinstance(type_name, str):
            add_string(type_name)
        for res_name in types[type_name]:
            if isinstance(res_name, str):
                add_string(res_name)

    data_entry_offsets: dict[tuple[str | int, str | int], int] = {}
    for type_name in sorted_types:
        for res_name in types[type_name]:
            data_entry_offsets[(type_name, res_name)] = offset
            offset += 16

    blob_offsets: dict[tuple[str | int, str | int], int] = {}
    offset = align(offset, 8)
    for type_name in sorted_types:
        for res_name, data in types[type_name].items():
            blob_offsets[(type_name, res_name)] = offset
            offset += len(data)
            offset = align(offset, 8)

    section_size = align(offset, 0x200)
    image_size = 0x1000 + section_size
    raw_ptr = 0x200
    section = bytearray(section_size)

    def write_directory(dir_offset: int, entries: list[tuple[str | int, int]]) -> None:
        named = sorted((name, target) for name, target in entries if isinstance(name, str))
        numeric = sorted((name, target) for name, target in entries if isinstance(name, int))
        struct.pack_into("<IIHHHH", section, dir_offset, 0, 0, 0, 0, len(named), len(numeric))
        cursor = dir_offset + 16
        for name, target in named + numeric:
            if isinstance(name, str):
                name_field = 0x80000000 | string_offsets[name]
            else:
                name_field = name
            struct.pack_into("<II", section, cursor, name_field, target)
            cursor += 8

    root_entries = [(type_name, 0x80000000 | type_offsets[type_name]) for type_name in sorted_types]
    write_directory(root_offset, root_entries)

    for type_name in sorted_types:
        entries = []
        for res_name in types[type_name]:
            entries.append((res_name, 0x80000000 | language_offsets[(type_name, res_name)]))
        write_directory(type_offsets[type_name], entries)
        for res_name in types[type_name]:
            lang_offset = language_offsets[(type_name, res_name)]
            struct.pack_into(
                "<IIHHHH",
                section,
                lang_offset,
                0,
                0,
                0,
                0,
                0,
                1,
            )
            struct.pack_into("<II", section, lang_offset + 16, 0x0409, data_entry_offsets[(type_name, res_name)])

    for value, string_offset in string_offsets.items():
        encoded = value.encode("utf-16le")
        struct.pack_into("<H", section, string_offset, len(value))
        section[string_offset + 2 : string_offset + 2 + len(encoded)] = encoded

    for key, data_entry_offset in data_entry_offsets.items():
        data = types[key[0]][key[1]]
        struct.pack_into(
            "<IIII",
            section,
            data_entry_offset,
            0x1000 + blob_offsets[key],
            len(data),
            0,
            0,
        )

    for key, blob_offset in blob_offsets.items():
        data = types[key[0]][key[1]]
        section[blob_offset : blob_offset + len(data)] = data

    dos = bytearray(0x80)
    dos[0:2] = b"MZ"
    struct.pack_into("<I", dos, 0x3C, 0x80)

    coff = struct.pack(
        "<4sHHIIIHH",
        b"PE\0\0",
        0x8664,
        1,
        0,
        0,
        0,
        0xF0,
        0x2022,
    )
    optional = bytearray(0xF0)
    struct.pack_into("<H", optional, 0, 0x20B)
    optional[2:4] = bytes((0, 0))
    struct.pack_into("<I", optional, 16, 0)
    struct.pack_into("<I", optional, 20, 0)
    struct.pack_into("<I", optional, 8, section_size)
    struct.pack_into("<Q", optional, 24, 0x180000000)
    struct.pack_into("<II", optional, 32, 0x1000, 0x200)
    struct.pack_into("<HHHHH", optional, 40, 6, 0, 0, 0, 6)
    struct.pack_into("<I", optional, 56, image_size)
    struct.pack_into("<I", optional, 60, 0x200)
    struct.pack_into("<H", optional, 68, 2)
    struct.pack_into("<H", optional, 70, 0x160)
    struct.pack_into("<QQQQ", optional, 72, 0x100000, 0x1000, 0x100000, 0x1000)
    struct.pack_into("<II", optional, 108, 0, 16)
    struct.pack_into("<I", optional, 108, 16)  # NumberOfRvaAndSizes
    struct.pack_into("<II", optional, 128, 0x1000, section_size)  # resource directory

    section_header = struct.pack(
        "<8sIIIIIIHHI",
        b".rsrc\0\0\0",
        len(section),
        0x1000,
        section_size,
        raw_ptr,
        0,
        0,
        0,
        0,
        0x40000040,
    )
    header = bytes(dos) + coff + bytes(optional) + section_header
    return header.ljust(raw_ptr, b"\0") + bytes(section)


def main() -> None:
    light_ini = theme_ini(LIGHT, "asw_light")
    dark_ini = theme_ini(DARK, "asw_dark")
    light_images = build_images("asw_light", LIGHT)
    dark_images = build_images("asw_dark", DARK)
    resources = build_resources(light_ini, dark_ini, light_images, dark_images)
    pe = build_pe(resources)
    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    OUTPUT.write_bytes(pe)
    print(f"wrote {OUTPUT} ({len(pe)} bytes, {len(resources)} resources)")


if __name__ == "__main__":
    main()

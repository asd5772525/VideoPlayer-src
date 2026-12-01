#!/usr/bin/env python3
"""v1.5 应用名称 / 图标（编译时）。

CI（.github/workflows/build.yml「应用外观」步骤）在编译前运行：
    python3 scripts/branding.py ci --repo . --out app/branding-res
它会：
  1. 读 config.json 的 appName，校验（1–20 个字，不能有换行 / < > " \\ ` $ & ' ，不能以 @ ? 开头），
     留空 = 默认「GH影视」；不合法 → 报错退出（::error::）。
  2. 读 config.json 的 appIcon（仓库内相对路径，例如 branding/icon.png；留空 = 默认图标）。
     设置了 → 文件必须存在、是真图片（PNG / JPG）、至少 512×512，然后生成各密度的启动器图标
     （含自适应图标前景，留出安全区）到 --out；留空 → 用 App 内置的默认图标（不生成任何文件）。
  3. 把 app_name / custom_icon / brand_res 写到 $GITHUB_OUTPUT（本地运行时打印到标准输出）。
Gradle 读 -PappName 与 -Pvp.brandingRes=<目录>，把该目录作为 debug / release 的资源目录，覆盖默认图标。

其它子命令：
    label  [--config config.json]                     只打印最终名称（不合法时退出码 2）
    icon   --src 图片 --out 目录                       只生成图标资源
    default --out-res app/src/main/res --docs docs/brand   用内置的 GH 字标重画默认 PNG（开发用）

只依赖 Pillow（ubuntu runner 上 `python3 -m pip install pillow`）。
"""
from __future__ import annotations

import argparse
import json
import os
import re
import sys

DEFAULT_NAME = "GH影视"
MAX_NAME = 20
FORBIDDEN = set('<>"\\`$&\'')
MIN_ICON = 512

# 密度：(目录后缀, 传统图标 48dp 的像素, 自适应前景 108dp 的像素)
DENSITIES = [("mdpi", 48, 108), ("hdpi", 72, 162), ("xhdpi", 96, 216), ("xxhdpi", 144, 324), ("xxxhdpi", 192, 432)]

# 品牌色
INK = (11, 11, 12)
INK_TOP = (28, 28, 31)
AMBER = (232, 176, 75)
# 字标几何（108dp 画布，以中心缩放）与笔画粗细；与 drawable/ic_launcher_fg.xml 保持一致
MARK_SCALE = 0.86
MARK_STROKE = 4.4


class BrandError(Exception):
    pass


# ---------------------------------------------------------------- 名称

def validate_name(raw):
    """合法返回 None，否则返回原因（与 App 的 Branding.validateName 一致）"""
    if raw is None:
        return "名称为空"
    if not isinstance(raw, str):
        return "名称必须是文字"
    s = raw.strip()
    if not s:
        return "名称为空"
    if len(s) > MAX_NAME:  # Python 的 len 按码点计数，与 Kotlin codePointCount 一致
        return f"名称最多 {MAX_NAME} 个字，现在 {len(s)} 个"
    if any(ord(ch) < 0x20 or 0x7F <= ord(ch) <= 0x9F or ch in "\u2028\u2029" for ch in s):
        return "名称不能包含换行或控制字符"
    if any(ch in FORBIDDEN for ch in s):
        return "名称不能包含 < > \" \\ ` $ & '"
    if s[0] in "@?":
        return "名称不能以 @ 或 ? 开头"
    return None


def resolve_label(gradle_prop, config_name):
    """-PappName > config.json appName > 默认；不合法的值返回默认（调用方另行报错）"""
    for v in (gradle_prop, config_name):
        t = (v or "").strip() if isinstance(v, str) or v is None else str(v)
        if not t:
            continue
        return t if validate_name(t) is None else DEFAULT_NAME
    return DEFAULT_NAME


def read_config(path):
    if not os.path.isfile(path):
        return {}
    try:
        with open(path, encoding="utf-8") as f:
            data = json.load(f)
    except (OSError, ValueError) as e:
        raise BrandError(f"config.json 不是有效的 JSON：{e}")
    return data if isinstance(data, dict) else {}


def label_from_config(cfg):
    raw = cfg.get("appName", "")
    if raw is None or (isinstance(raw, str) and not raw.strip()):
        return DEFAULT_NAME
    err = validate_name(raw)
    if err:
        raise BrandError(f"config.json 的 appName 不合法：{err}")
    return raw.strip()


def icon_rel_path(cfg):
    """config.json 的 appIcon：None = 默认图标；否则返回校验过的仓库内相对路径"""
    raw = cfg.get("appIcon", "")
    if raw is None or raw == "":
        return None
    if not isinstance(raw, str):
        raise BrandError("config.json 的 appIcon 必须是仓库内的路径，例如 branding/icon.png")
    s = raw.strip()
    if not s:
        return None
    if s.startswith("/") or ".." in s or "://" in s or "\\" in s or not re.fullmatch(r"[A-Za-z0-9._/-]+\.(png|jpg|jpeg)", s, re.I):
        raise BrandError(f"config.json 的 appIcon 不合法：{s}（只能是仓库内的 png / jpg 路径，例如 branding/icon.png）")
    return s


# ---------------------------------------------------------------- 图像

def _pil():
    try:
        from PIL import Image, ImageDraw  # noqa: F401
    except ImportError:  # pragma: no cover
        raise BrandError("需要 Pillow：python3 -m pip install pillow")
    from PIL import Image, ImageDraw
    return Image, ImageDraw


def load_icon(path):
    Image, _ = _pil()
    try:
        im = Image.open(path)
        im.verify()  # 先校验文件结构
        im = Image.open(path)
        im.load()
    except Exception as e:  # noqa: BLE001
        raise BrandError(f"{path} 不是有效的图片：{e}")
    if im.format not in ("PNG", "JPEG"):
        raise BrandError(f"{path} 只支持 PNG / JPG（现在是 {im.format}）")
    w, h = im.size
    if min(w, h) < MIN_ICON:
        raise BrandError(f"{path} 太小：{w}×{h}，至少 {MIN_ICON}×{MIN_ICON}")
    im = im.convert("RGBA")
    if w != h:  # 居中裁成正方形（后台上传时已经裁好，这里兜底）
        s = min(w, h)
        im = im.crop(((w - s) // 2, (h - s) // 2, (w - s) // 2 + s, (h - s) // 2 + s))
    return im


def _has_transparency(im):
    a = im.getchannel("A")
    w, h = im.size
    border = [a.getpixel((x, 0)) for x in range(0, w, max(1, w // 64))]
    border += [a.getpixel((x, h - 1)) for x in range(0, w, max(1, w // 64))]
    border += [a.getpixel((0, y)) for y in range(0, h, max(1, h // 64))]
    border += [a.getpixel((w - 1, y)) for y in range(0, h, max(1, h // 64))]
    return min(border) < 250


def _edge_color(im):
    w, h = im.size
    px = []
    step = max(1, w // 64)
    for x in range(0, w, step):
        px.append(im.getpixel((x, 0)))
        px.append(im.getpixel((x, h - 1)))
    for y in range(0, h, step):
        px.append(im.getpixel((0, y)))
        px.append(im.getpixel((w - 1, y)))
    n = len(px)
    return tuple(int(sum(p[i] for p in px) / n) for i in range(3))


def _rounded_mask(size, radius_ratio):
    Image, ImageDraw = _pil()
    s = 4
    m = Image.new("L", (size * s, size * s), 0)
    ImageDraw.Draw(m).rounded_rectangle((0, 0, size * s - 1, size * s - 1), radius=int(size * s * radius_ratio), fill=255)
    return m.resize((size, size), Image.LANCZOS)


def _circle_mask(size):
    Image, ImageDraw = _pil()
    s = 4
    m = Image.new("L", (size * s, size * s), 0)
    ImageDraw.Draw(m).ellipse((0, 0, size * s - 1, size * s - 1), fill=255)
    return m.resize((size, size), Image.LANCZOS)


def _compose_full(im, size, transparent, bg):
    """整块可见区域（72dp 对应的正方形）：照片铺满；带透明的 logo 放在 66dp 安全区里、底色衬底"""
    Image, _ = _pil()
    out = Image.new("RGBA", (size, size), bg + (255,))
    if transparent:
        inner = int(round(size * 60 / 72))
        logo = im.resize((inner, inner), Image.LANCZOS)
        out.alpha_composite(logo, ((size - inner) // 2, (size - inner) // 2))
    else:
        out.alpha_composite(im.resize((size, size), Image.LANCZOS))
    return out


def generate_icon_res(src, out_dir):
    """生成覆盖默认图标的资源目录（Gradle：-Pvp.brandingRes=out_dir）。返回生成的文件列表（相对 out_dir）"""
    Image, _ = _pil()
    im = load_icon(src)
    transparent = _has_transparency(im)
    bg = INK if transparent else _edge_color(im)
    files = []

    def save(img, rel):
        p = os.path.join(out_dir, rel)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        img.save(p, "PNG", optimize=True)
        files.append(rel)

    for dens, legacy, fg in DENSITIES:
        # 自适应图标前景（108dp 画布）：照片占 76dp（略大于可见的 72dp，避免边缘露底）；logo 占 60dp（安全区 66dp 内）
        canvas = Image.new("RGBA", (fg, fg), (0, 0, 0, 0))
        inner = int(round(fg * (60 if transparent else 76) / 108))
        canvas.alpha_composite(im.resize((inner, inner), Image.LANCZOS), ((fg - inner) // 2, (fg - inner) // 2))
        save(canvas, f"mipmap-{dens}/ic_launcher_foreground.png")
        # 传统图标（Android 7.x）：圆角方形 + 圆形
        full = _compose_full(im, legacy, transparent, bg)
        sq = full.copy()
        sq.putalpha(_rounded_mask(legacy, 0.22))
        save(sq, f"mipmap-{dens}/ic_launcher.png")
        rd = full.copy()
        rd.putalpha(_circle_mask(legacy))
        save(rd, f"mipmap-{dens}/ic_launcher_round.png")

    hexbg = "#FF%02X%02X%02X" % bg
    xml = {
        "values/ic_launcher_custom.xml":
            '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n'
            f'    <color name="ic_launcher_custom_bg">{hexbg}</color>\n</resources>\n',
        "mipmap-anydpi-v26/ic_launcher.xml":
            '<?xml version="1.0" encoding="utf-8"?>\n'
            '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
            '    <background android:drawable="@color/ic_launcher_custom_bg" />\n'
            '    <foreground android:drawable="@mipmap/ic_launcher_foreground" />\n'
            '</adaptive-icon>\n',
        # 启动画面图标跟着自定义图标走
        "drawable/ic_splash.xml":
            '<?xml version="1.0" encoding="utf-8"?>\n'
            '<inset xmlns:android="http://schemas.android.com/apk/res/android" android:drawable="@mipmap/ic_launcher_foreground" />\n',
    }
    xml["mipmap-anydpi-v26/ic_launcher_round.xml"] = xml["mipmap-anydpi-v26/ic_launcher.xml"]
    for rel, text in xml.items():
        p = os.path.join(out_dir, rel)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        with open(p, "w", encoding="utf-8") as f:
            f.write(text)
        files.append(rel)
    return sorted(files)


# ---------------------------------------------------------------- 默认图标（GH 字标）

def draw_mark(size, mono=False, bg=True, crop_visible=False):
    """按 app/src/main/res/drawable/ic_launcher_fg.xml 的同一组几何画 GH 字标。
    size：输出边长；crop_visible=True 时只画可见区域（108dp 画布中间的 72dp），用于商店图标。"""
    Image, ImageDraw = _pil()
    ss = 8
    S = size * ss
    view0, view = (18.0, 72.0) if crop_visible else (0.0, 108.0)
    k = S / view

    def P(x, y):
        return ((x - view0) * k, (y - view0) * k)

    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    if bg:
        # 竖向渐变：#1C1C1F → #0B0B0C
        for y in range(S):
            t = y / max(1, S - 1)
            c = tuple(int(INK_TOP[i] + (INK[i] - INK_TOP[i]) * t) for i in range(3))
            d.line([(0, y), (S, y)], fill=c + (255,))
    col = (255, 255, 255, 255) if mono else AMBER + (255,)
    w = MARK_STROKE * k
    r = w / 2
    import math

    def T(x, y):
        return P(54 + (x - 54) * MARK_SCALE, 54 + (y - 54) * MARK_SCALE)

    def dot(x, y):
        cx, cy = T(x, y)
        d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=col)

    def line(x1, y1, x2, y2):
        d.line([T(x1, y1), T(x2, y2)], fill=col, width=int(round(w)))
        dot(x1, y1)
        dot(x2, y2)

    # G：圆心 (42,54) 半径 12，从 0°（右）顺时针经过下、左、上到 315°（右上），两端圆头
    cx, cy = T(42, 54)
    R = 12 * MARK_SCALE * k
    d.arc((cx - R - r, cy - R - r, cx + R + r, cy + R + r), start=0, end=315, fill=col, width=int(round(w)))
    dot(42 + 12 * math.cos(math.radians(315)), 54 + 12 * math.sin(math.radians(315)))
    dot(54, 54)
    # 横笔：G 的内横 + 连到 H 的横（GH 连写）
    line(46, 54, 78, 54)
    # H 的两竖
    line(64, 42, 64, 66)
    line(78, 42, 78, 66)
    return img.resize((size, size), Image.LANCZOS)


def generate_default(out_res, docs):
    Image, _ = _pil()
    written = []
    for dens, legacy, _fg in DENSITIES:
        full = draw_mark(legacy, crop_visible=True)
        sq = full.copy()
        sq.putalpha(_rounded_mask(legacy, 0.22))
        rd = full.copy()
        rd.putalpha(_circle_mask(legacy))
        for img, name in ((sq, "ic_launcher.png"), (rd, "ic_launcher_round.png")):
            p = os.path.join(out_res, f"mipmap-{dens}", name)
            os.makedirs(os.path.dirname(p), exist_ok=True)
            img.save(p, "PNG", optimize=True)
            written.append(p)
    if docs:
        os.makedirs(docs, exist_ok=True)
        for n in (512, 1024):
            p = os.path.join(docs, f"icon-{n}.png")
            draw_mark(n, crop_visible=True).convert("RGB").save(p, "PNG", optimize=True)
            written.append(p)
        p = os.path.join(docs, "icon-round-192.png")
        rd = draw_mark(192, crop_visible=True)
        rd.putalpha(_circle_mask(192))
        rd.save(p, "PNG", optimize=True)
        written.append(p)
        p = os.path.join(docs, "icon-monochrome-432.png")
        draw_mark(432, mono=True, bg=False).save(p, "PNG", optimize=True)
        written.append(p)
    return written


# ---------------------------------------------------------------- 命令行

def _emit(outputs):
    gh = os.environ.get("GITHUB_OUTPUT")
    lines = [f"{k}={v}" for k, v in outputs.items()]
    if gh:
        with open(gh, "a", encoding="utf-8") as f:
            f.write("\n".join(lines) + "\n")
    for ln in lines:
        print(ln)


def cmd_ci(args):
    repo = args.repo
    cfg = read_config(os.path.join(repo, "config.json"))
    name = label_from_config(cfg)
    rel = icon_rel_path(cfg)
    out = args.out
    if os.path.isdir(out):  # 不留上一次的结果
        import shutil
        shutil.rmtree(out)
    custom = False
    if rel is None:
        print("使用默认图标", file=sys.stderr)
    else:
        src = os.path.join(repo, rel)
        if not os.path.isfile(src):
            raise BrandError(f"config.json 的 appIcon 指向 {rel}，但仓库里没有这个文件（请在后台重新上传，或点「恢复默认图标」）")
        files = generate_icon_res(src, out)
        custom = True
        print(f"自定义图标：{rel} → {out}（{len(files)} 个文件）", file=sys.stderr)
    _emit({"app_name": name, "custom_icon": "true" if custom else "false", "brand_res": out if custom else ""})
    return 0


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("ci")
    p.add_argument("--repo", default=".")
    p.add_argument("--out", default="app/branding-res")
    p = sub.add_parser("label")
    p.add_argument("--config", default="config.json")
    p = sub.add_parser("icon")
    p.add_argument("--src", required=True)
    p.add_argument("--out", required=True)
    p = sub.add_parser("default")
    p.add_argument("--out-res", default="app/src/main/res")
    p.add_argument("--docs", default="docs/brand")
    p = sub.add_parser("validate-name")
    p.add_argument("name")
    args = ap.parse_args(argv)
    try:
        if args.cmd == "ci":
            return cmd_ci(args)
        if args.cmd == "label":
            print(label_from_config(read_config(args.config)))
            return 0
        if args.cmd == "icon":
            for f in generate_icon_res(args.src, args.out):
                print(f)
            return 0
        if args.cmd == "default":
            for f in generate_default(args.out_res, args.docs):
                print(f)
            return 0
        if args.cmd == "validate-name":
            err = validate_name(args.name)
            print(err or "ok")
            return 0 if err is None else 2
    except BrandError as e:
        print(f"::error::{e}")
        return 2
    return 1


if __name__ == "__main__":
    sys.exit(main())

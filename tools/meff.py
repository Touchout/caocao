"""E5/Meff.e5（策略等效果動畫）與 8bpp 原始圖 → PNG／JSON。格式見 docs/formats.md「Meff.e5」。

用法：python3 tools/meff.py <遊戲目錄> [out 目錄，預設 out/fx]

輸出：
  meff/NNN_frames.png   每個動畫依「播放順序」排成一列（套用每格的位移與透明度，疊在灰底上）
  meff/NNN_images.png   圖庫（group 0 原圖，去背成透明）
  meff.json             各動畫的寬高、格時間、音效、逐格資料
  strategies.json       策略編號 → 名稱、類別、主效果 Meff、召喚動畫 Mcall
  mcall/NN_images.png   （加 --mcall 時）E5/McallNN.e5 的圖庫
  units/atk_NNNN.png …  （加 --units 時）Unit_atk／mov／spc 原始 8bpp 項目轉 PNG
"""
import io
import json
import os
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import ls12  # noqa: E402
from PIL import Image  # noqa: E402

SECTIONS = [(0x1000, 0x400, 0x84e00), (0x86000, 0x85200, 0x4800), (0x8b000, 0x89a00, 0x6800),
            (0xbe000, 0x90200, 0xf600),
            (0xce000, 0x9f800, 0x64000)]
PALETTE_VA = 0x4cb1c0      # 0x40e770：8bpp 原始圖的調色盤（256 個 dword，位元組序 B,G,R,0）
KEY = (0xf7, 0x00, 0xff)   # 透明色（0x40690c 比對 0xF700FF）
KEY_TOLERANCE = 12         # 0x4033dc：接近透明色的像素換成透明色（Meff 傳 0xc；容差算法是推測）


def va_to_file(va):
    for start, raw, size in SECTIONS:
        if 0x400000 + start <= va < 0x400000 + start + size:
            return va - 0x400000 - start + raw
    raise ValueError(hex(va))


def load_palette(exe_path):
    with open(exe_path, "rb") as f:
        exe = f.read()
    off = va_to_file(PALETTE_VA)
    pal = []
    for i in range(256):
        b, g, r, _ = exe[off + 4 * i:off + 4 * i + 4]
        pal.append((r, g, b))
    return pal


def indexed_image(data, w, h, pal):
    img = Image.new("RGBA", (w, h))
    px = []
    for v in data[:w * h]:
        r, g, b = pal[v]
        key = max(abs(r - KEY[0]), abs(g - KEY[1]), abs(b - KEY[2])) <= KEY_TOLERANCE
        px.append((0, 0, 0, 0) if key else (r, g, b, 255))
    img.putdata(px)
    return img


def parse(data):
    n, na, nb, nc = data[:4]
    ms, w, h = struct.unpack_from("<III", data, 4)
    sound = data[16]
    records = []
    for k in range(n):
        r = data[20 + 20 * k:40 + 20 * k]
        dx, dy = struct.unpack_from("<ii", r, 8)
        records.append({"image": r[0], "image2": r[1], "bgWeight": r[2], "level": r[3],
                        "alpha": min(100, r[3] * 6 + 4), "flag4": r[4], "dx": dx, "dy": dy, "event": r[16]})
    pos = 20 + 20 * n
    groups = []
    for count in (na, nb, nc):
        g = []
        for _ in range(count):
            g.append(data[pos:pos + w * h])
            pos += w * h
        groups.append(g)
    assert pos == len(data), (pos, len(data))
    return {"frames": n, "groups": [na, nb, nc], "frameMs": ms, "width": w, "height": h,
            "sound": sound, "records": records}, groups


def blend(bg, fg, alpha, dx, dy):
    """0x415a64：out = (bg*(100-a) + fg*a) / 100，透明色的像素不畫。"""
    out = bg.copy()
    mask = fg.getchannel("A").point(lambda v: v * alpha // 100)
    out.paste(fg, (dx, dy), mask)
    return out


def export_meff(game, out):
    pal = load_palette(os.path.join(game, "Ekd5.exe"))
    dst = os.path.join(out, "meff")
    os.makedirs(dst, exist_ok=True)
    meta = []
    for i, _, _, _, data in ls12.read_archive(os.path.join(game, "E5", "Meff.e5")):
        info, groups = parse(data)
        w, h = info["width"], info["height"]
        images = [indexed_image(d, w, h, pal) for d in groups[0]]
        sheet = Image.new("RGBA", (w * len(images), h))
        for k, im in enumerate(images):
            sheet.paste(im, (k * w, 0))
        sheet.save(os.path.join(dst, f"{i:03d}_images.png"))
        cell = max(w, h) + 32
        cell_w, cell_h = max(cell, w + 16), h + 48
        strip = Image.new("RGBA", (cell_w * info["frames"], cell_h), (96, 128, 96, 255))
        for k, r in enumerate(info["records"]):
            if r["image"] >= len(images):
                continue
            tile = Image.new("RGBA", (cell_w, cell_h), (96, 128, 96, 255) if k % 2 else (112, 144, 112, 255))
            x = cell_w // 2 - w // 2 + r["dx"]
            y = cell_h // 2 - h // 2 + r["dy"]
            strip.paste(blend(tile, images[r["image"]], r["alpha"], x, y), (k * cell_w, 0))
        strip.save(os.path.join(dst, f"{i:03d}_frames.png"))
        info["id"] = i
        meta.append(info)
    with open(os.path.join(out, "meff.json"), "w") as f:
        json.dump(meta, f, ensure_ascii=False, indent=1)
    print(f"Meff：{len(meta)} 個動畫 → {dst}")


def export_strategies(game, out):
    """策略表：名稱 = Data.e5 第 5 項每 97 bytes 一筆；類別 0x4d1570、主效果 0x4d1960、0x4d19f0（>99 → Mcall）。"""
    with open(os.path.join(game, "Ekd5.exe"), "rb") as f:
        exe = f.read()
    table = lambda va: exe[va_to_file(va):va_to_file(va) + 144]
    cls, main_fx, flag = table(0x4d1570), table(0x4d1960), table(0x4d19f0)
    names = ls12.read_archive(os.path.join(game, "Data.e5"))[5][4]
    rows = []
    for i in range(144):
        rows.append({"id": i, "name": names[97 * i:97 * i + 11].split(b"\0")[0].decode("gbk", "replace"),
                     "class": cls[i], "meff": None if main_fx[i] == 255 or flag[i] == 255 else main_fx[i],
                     "mcall": flag[i] % 100 if 99 < flag[i] != 255 else None})
    with open(os.path.join(out, "strategies.json"), "w") as f:
        json.dump(rows, f, ensure_ascii=False, indent=1)
    print(f"策略表 → {os.path.join(out, 'strategies.json')}")


def export_mcall(game, out):
    """McallNN.e5：檔頭與逐格資料跟 Meff 相同（不是 LS 封包）；圖是 8bpp 連續圖、BMP 或 PNG 直條。"""
    pal = load_palette(os.path.join(game, "Ekd5.exe"))
    dst = os.path.join(out, "mcall")
    os.makedirs(dst, exist_ok=True)
    for i in range(23):
        with open(os.path.join(game, "E5", f"Mcall{i:02d}.e5"), "rb") as f:
            data = f.read()
        n = data[0]
        w, h = struct.unpack_from("<II", data, 8)
        body = data[20 + 20 * n:]
        if body[:2] == b"BM" or body[:4] == b"\x89PNG":
            img = Image.open(io.BytesIO(body)).convert("RGBA")
            img.putdata([(0, 0, 0, 0) if p[0] > 230 and p[1] < 20 and p[2] > 230 else p for p in img.getdata()])
        else:
            img = indexed_image(body, w, len(body) // w, pal)
        count = img.height // h
        sheet = Image.new("RGBA", (w * min(count, 10), h * ((count + 9) // 10)))
        for k in range(count):
            sheet.paste(img.crop((0, k * h, w, (k + 1) * h)), (k % 10 * w, k // 10 * h))
        sheet.save(os.path.join(dst, f"{i:02d}_images.png"))
    print(f"Mcall → {dst}")


def export_units(game, out):
    pal = load_palette(os.path.join(game, "Ekd5.exe"))
    dst = os.path.join(out, "units")
    os.makedirs(dst, exist_ok=True)
    for name, size in (("Unit_atk", 64), ("Unit_mov", 48), ("Unit_spc", 48)):
        count = 0
        for i, _, _, _, data in ls12.read_archive(os.path.join(game, name + ".e5")):
            if data[:2] == b"BM":
                continue
            indexed_image(data, size, len(data) // size, pal).save(os.path.join(dst, f"{name}_{i:04d}.png"))
            count += 1
        print(f"{name}：{count} 個 8bpp 項目")


def main(argv):
    units, mcall = "--units" in argv, "--mcall" in argv
    argv = [a for a in argv if a not in ("--units", "--mcall")]
    if len(argv) < 2:
        print(__doc__)
        return 1
    game, out = argv[1], argv[2] if len(argv) > 2 else "out/fx"
    export_meff(game, out)
    export_strategies(game, out)
    if mcall:
        export_mcall(game, out)
    if units:
        export_units(game, out)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))

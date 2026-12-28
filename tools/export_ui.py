"""匯出原版介面素材到 out/ui/（docs/formats.md「介面素材」）。

用法：python3 tools/export_ui.py <遊戲目錄> [out/ui]
需要：pefile、pillow；總覽圖的中文標註用系統的 Noto CJK（沒有就用內建字型）。

輸出：
  exe/       Ekd5.exe、Cmdicon.dll 的點陣圖與游標（PE resource）
  uselect/   E5/U_select.e5 全部項目；parts/ 是照原版切好的小圖
  logo/      E5/Logo.e5 的介面項目（標題、鷹、GAME OVER、底紋…）
  range/     Tr / Effarea / Hitarea 範圍圖示
  dialogs.json  exe 的對話框版面（控制項位置單位是 dialog unit，不是像素）
  overview.png  總覽圖
洋紅色（R>200、G<60、B>200）一律轉成透明。
"""
import io
import json
import os
import struct
import sys

import pefile
from PIL import Image, ImageDraw, ImageFont

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import ls12  # noqa: E402

# U_select 項目：名稱（畫它的函式 VA）
USELECT = {
    0: "出陣格子A(45EADE)", 1: "出陣格子B", 2: "出陣格子C",
    3: "出陣背景上", 4: "出陣背景下",
    5: "天氣圖0(40A52E)", 6: "天氣圖1", 7: "天氣圖2", 8: "天氣圖3",
    9: "對話框-頭像在左(42D3F5)", 10: "對話框-頭像在右",
    11: "標題按鈕(404C84)", 12: "藍數字1-20(41E929)", 13: "紅數字1-20", 14: "色條(用途未確認)",
    15: "單位血條框(43EC55)", 16: "戰場地物(40BDAB)", 17: "HP/MP等圖示(41E007)",
    18: "單位狀態?×(43ECB0)", 19: "火盆動畫(推測)", 20: "小火焰(推測)", 21: "藍數字0-9(呼叫點未找到)",
    22: "三頭像訊息列(42D0A9)", 23: "路線箭頭(427653)", 24: "能力升降箭頭(43E782)",
    25: "劍1(呼叫點未找到)", 26: "劍2", 27: "劍3", 28: "劍4", 29: "劍5",
    30: "指令選單圖示(40B655)", 31: "地形圖示(46C63A)",
}
# 切片：項目 → (寬, 高, 說明)
SLICES = {11: (176, 44), 15: (48, 5), 16: (48, 48), 17: (24, 24), 18: (16, 16), 19: (48, 48),
          20: (48, 48), 21: (12, 12), 23: (48, 48), 24: (12, 12), 30: (16, 16), 31: (48, 48)}
LOGO = {0: "標題畫面(42BD6C)", 1: "紅鷹", 2: "綠鷹", 3: "藍鷹", 4: "片頭插畫(4317AB)",
        5: "石雕底圖(用途未確認)", 6: "KOEI片頭", 7: "GAME OVER(42C09E)",
        8: "視窗底紋0(40ABDC)", 9: "視窗底紋1", 10: "視窗底紋2", 11: "視窗底紋3", 12: "第三波片頭"}
EXE_BMP = {106: "舊版工具列", 302: "視窗工具列(476070)", 341: "營帳-賣出(419602)", 342: "營帳-買進",
           343: "營帳-裝備(倉庫)", 344: "營帳-出兵", 350: "紅方小鷹(475E11)", 351: "藍方小鷹"}
CAMP_IDS = (341, 342, 343, 344)


def keyed(im):
    im = im.convert("RGBA")
    px = [(r, g, b, 0 if r > 200 and g < 60 and b > 200 else a) for r, g, b, a in zip(*[iter(im.tobytes())] * 4)]
    im.putdata(px)
    return im


def resources(path):
    pe = pefile.PE(path)
    out = {}
    for t in pe.DIRECTORY_ENTRY_RESOURCE.entries:
        for n in t.directory.entries:
            d = n.directory.entries[0].data.struct
            key = str(n.name) if n.name else n.id
            out.setdefault(t.id, {})[key] = pe.get_data(d.OffsetToData, d.Size)
    return out


def dib(raw):
    hsize, = struct.unpack_from("<I", raw)
    bpp, = struct.unpack_from("<H", raw, 14)
    used = struct.unpack_from("<I", raw, 32)[0] or (1 << bpp if bpp <= 8 else 0)
    head = b"BM" + struct.pack("<IHHI", 14 + len(raw), 0, 0, 14 + hsize + used * 4)
    return Image.open(io.BytesIO(head + raw))


def cursor(raw):
    """RT_CURSOR：u16 熱點 x、y，後面是高度加倍的 DIB（XOR + AND 遮罩），原版都是 1bpp。"""
    hx, hy = struct.unpack_from("<HH", raw)
    body = raw[4:]
    hsize, w, h2, _, bpp = struct.unpack_from("<IiiHH", body)
    h = h2 // 2
    assert bpp == 1
    stride = (w + 31) // 32 * 4
    xor = body[hsize + 8:]
    mask = xor[stride * h:]
    im = Image.new("RGBA", (w, h))
    for y in range(h):
        row = (h - 1 - y) * stride
        for x in range(w):
            bit = 0x80 >> (x & 7)
            c = 255 if xor[row + x // 8] & bit else 0
            a = 0 if mask[row + x // 8] & bit and not c else 255
            im.putpixel((x, y), (c, c, c, a))
    return im, (hx, hy)


def parse_dialog(b):
    def sz_or_ord(p):
        if struct.unpack_from("<H", b, p)[0] == 0xFFFF:
            return "#%d" % struct.unpack_from("<H", b, p + 2)[0], p + 4
        q = p
        while b[q:q + 2] != b"\0\0":
            q += 2
        return b[p:q].decode("utf-16le"), q + 2
    ex = b[:4] == b"\x01\x00\xff\xff"
    if ex:
        _, _, _, _, style, n, x, y, cx, cy = struct.unpack_from("<HHIIIHhhhh", b)
        p = 26
    else:
        style, _, n, x, y, cx, cy = struct.unpack_from("<IIHhhhh", b)
        p = 18
    _, p = sz_or_ord(p)
    _, p = sz_or_ord(p)
    title, p = sz_or_ord(p)
    if style & 0x40:
        p += 6 if ex else 2
        _, p = sz_or_ord(p)
    items = []
    for _ in range(n):
        p = (p + 3) & ~3
        if ex:
            _, _, st, ix, iy, w, h, iid = struct.unpack_from("<IIIhhhhI", b, p)
            p += 24
        else:
            st, _, ix, iy, w, h, iid = struct.unpack_from("<IIhhhhH", b, p)
            p += 18
        cls, p = sz_or_ord(p)
        text, p = sz_or_ord(p)
        p += 2 + struct.unpack_from("<H", b, p)[0]
        items.append({"id": iid & 0xFFFF, "class": cls, "text": text, "rect": [ix, iy, w, h],
                      "style": "0x%08X" % st})
    return {"title": title, "rect": [x, y, cx, cy], "items": items}


def font(size):
    for p in ("/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
              "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc"):
        if os.path.exists(p):
            return ImageFont.truetype(p, size)
    return ImageFont.load_default()


def overview(groups, path):
    W, pad, f, hf = 1600, 10, font(12), font(18)
    canvas = Image.new("RGBA", (W, 6000), (58, 62, 70, 255))
    d = ImageDraw.Draw(canvas)
    y = pad
    for title, items in groups:
        d.text((pad, y), title, fill=(255, 220, 120), font=hf)
        y += 28
        x, rowh = pad, 0
        for name, im in items:
            s = min(1.0, 250 / im.width, 190 / im.height)
            if max(im.size) <= 32:
                s = 2.0
            im = im.resize((max(1, round(im.width * s)), max(1, round(im.height * s))),
                           Image.NEAREST if s >= 1 else Image.LANCZOS)
            cell = max(im.width, int(d.textlength(name, font=f)))
            if x + cell > W - pad:
                x, y, rowh = pad, y + rowh + 8, 0
            d.text((x, y), name, fill=(235, 235, 235), font=f)
            canvas.alpha_composite(im, (x, y + 16))
            x += cell + 14
            rowh = max(rowh, im.height + 16)
        y += rowh + 16
    canvas.crop((0, 0, W, y)).convert("RGB").save(path)


def main(argv):
    if len(argv) < 2:
        print(__doc__)
        return 1
    game = argv[1]
    out = argv[2] if len(argv) > 2 else os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "out", "ui")
    for sub in ("exe", "uselect/parts", "logo", "range"):
        os.makedirs(os.path.join(out, sub), exist_ok=True)
    groups = []

    def save(sub, name, im):
        im.save(os.path.join(out, sub, name + ".png"))
        return im

    ekd = resources(os.path.join(game, "Ekd5.exe"))
    icons = resources(os.path.join(game, "Cmdicon.dll"))
    exe_items, duel_items = [], []
    for rid, raw in sorted(ekd[2].items()):
        im = keyed(dib(raw))
        if rid in CAMP_IDS:
            im = dib(raw).convert("RGBA")
        exe_items.append((f"{rid} {EXE_BMP.get(rid, '')}", save("exe", f"bmp_{rid}", im)))
    for rid, raw in sorted(icons[2].items()):
        duel_items.append((str(rid), save("exe", f"cmdicon_{rid}", keyed(dib(raw)))))
    cursors, hotspots = [], {}
    for rid, raw in sorted(ekd[1].items()):
        im, hot = cursor(raw)
        hotspots[rid] = hot
        cursors.append((f"cursor {rid}", save("exe", f"cursor_{rid}", im)))
    with open(os.path.join(out, "exe", "cursors.json"), "w") as fp:
        json.dump(hotspots, fp)
    dialogs = {str(k): parse_dialog(v) for k, v in ekd[5].items()}
    with open(os.path.join(out, "dialogs.json"), "w", encoding="utf-8") as fp:
        json.dump(dialogs, fp, ensure_ascii=False, indent=1)

    usel, parts = [], []
    for i, _, _, _, data in ls12.read_archive(os.path.join(game, "E5", "U_select.e5")):
        im = keyed(Image.open(io.BytesIO(data)))
        usel.append((f"{i} {USELECT.get(i, '')}", save("uselect", f"{i:02d}", im)))
        if i in SLICES:
            w, h = SLICES[i]
            for k in range(im.height // h):
                piece = save("uselect/parts", f"{i:02d}_{k:02d}", im.crop((0, k * h, w, (k + 1) * h)))
                if i in (17, 30) or (i == 11 and k in (0, 1, 2, 3)):
                    parts.append((f"{i}_{k}", piece))

    logo = []
    for i, _, _, _, data in ls12.read_archive(os.path.join(game, "E5", "Logo.e5")):
        if i in LOGO:
            im = Image.open(io.BytesIO(data))
            im = keyed(im) if i in (1, 2, 3) else im.convert("RGBA")
            logo.append((f"{i} {LOGO[i]}", save("logo", f"{i:02d}", im)))

    ranges = []
    for name in ("Tr", "Effarea", "Hitarea"):
        for i, _, _, _, data in ls12.read_archive(os.path.join(game, "E5", name + ".e5")):
            try:
                im = Image.open(io.BytesIO(data)).convert("RGBA")
            except OSError:
                continue
            ranges.append((f"{name} {i}", save("range", f"{name}_{i:02d}", im)))

    groups = [("Ekd5.exe 點陣圖（PE resource）", exe_items),
              ("Ekd5.exe 游標", cursors),
              ("E5/U_select.e5", usel),
              ("U_select 切片範例：標題按鈕、HP/MP 圖示、指令選單圖示", parts),
              ("E5/Logo.e5", logo),
              ("Cmdicon.dll（單挑／舌戰指令）", duel_items),
              ("攻擊／策略範圍圖示（Tr、Effarea、Hitarea）", ranges)]
    overview(groups, os.path.join(out, "overview.png"))
    print(f"完成：{out}（對話框 {len(dialogs)} 個、overview.png）")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))

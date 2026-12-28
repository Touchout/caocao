"""產生改字用的字形遮罩（engine/app/src/main/assets/ui/*.png，灰階 = 覆蓋率）。

原版介面圖上的字有簡體、也有原版功能名稱，App 要用正體字照原圖樣式重畫。遮罩只含我們自己用開源字型畫的字，
不含任何原版素材；顏色、陰影、底圖合成在執行時做（engine/core/.../ui/Relabel.kt）。

字型（Ubuntu 套件）與授權：
  文鼎 PL 明體／楷體 UMing TW、UKai TW（fonts-arphic-uming、fonts-arphic-ukai，Arphic Public License）
  Noto Sans CJK TC Black（fonts-noto-cjk-extra，SIL OFL 1.1）

用法：python3 tools/make_ui_glyphs.py
"""
import os

from PIL import Image, ImageChops, ImageDraw, ImageFont

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "engine", "app", "src", "main", "assets", "ui")
UMING = ("/usr/share/fonts/truetype/arphic/uming.ttc", "UMing TW")
UKAI = ("/usr/share/fonts/truetype/arphic/ukai.ttc", "UKai TW")
BLACK = ("/usr/share/fonts/opentype/noto/NotoSansCJK-Black.ttc", "Sans CJK TC")


def font(spec, size):
    path, name = spec
    for i in range(16):
        f = ImageFont.truetype(path, size, index=i)
        if f.getname()[0].endswith(name):
            return f
    raise SystemExit(f"找不到字型 {name}")


def camp(text):
    """營帳鈕 48×48：原版是 16px 點陣宋體、水平加粗一點，兩個字在 (8,16)、(24,16)。"""
    f = font(UMING, 16)
    m = Image.new("1", (48, 48), 0)
    d = ImageDraw.Draw(m)
    for i, c in enumerate(text):
        d.text((8 + 16 * i, 16), c, font=f, fill=1)
    bold = m.convert("L")
    return ImageChops.lighter(bold, ImageChops.offset(bold, 1, 0))


def title(text):
    """標題鈕 176×44：原版是楷書，字寬約 18、字距 3，置中在 (88, 22)。"""
    f = font(UKAI, 20)
    gap = 3
    widths = [f.getlength(c) for c in text]
    m = Image.new("L", (176, 44), 0)
    d = ImageDraw.Draw(m)
    x = 88 - (sum(widths) + gap * (len(text) - 1)) / 2
    for c, w in zip(text, widths):
        d.text((x + w / 2, 22), c, font=f, fill=255, anchor="mm", stroke_width=0)
        x += w + gap
    # 加粗並提高覆蓋率，細筆畫在深底上才亮得起來
    bold = ImageChops.lighter(m, ImageChops.offset(m, 1, 0))
    bold = ImageChops.lighter(bold, ImageChops.offset(bold, 0, 1).point(lambda v: v // 2))
    return bold.point(lambda v: min(255, v * 3 // 2))


def logo(char, w, h):
    """標題大字：超黑體拉滿原字的框（2 倍解析度）。"""
    f = font(BLACK, 300)
    box = f.getbbox(char)
    m = Image.new("L", (box[2] - box[0], box[3] - box[1]), 0)
    ImageDraw.Draw(m).text((-box[0], -box[1]), char, font=f, fill=255)
    return m.resize((w * 2, h * 2), Image.LANCZOS)


def main():
    os.makedirs(OUT, exist_ok=True)
    jobs = {
        "camp_sortie": camp("出陣"), "camp_equip": camp("裝備"), "camp_buy": camp("買進"),
        "camp_sell": camp("賣出"), "camp_save": camp("存檔"),
        "title_new": title("新遊戲"), "title_load": title("讀取進度"),
        "title_stage": title("關卡測試"), "title_import": title("匯入資料"),
        # 尺寸 = 原字在 640×400 標題圖上的框（Relabel.LOGO_BOXES）
        "logo_guo": logo("國", 90, 94), "logo_zhuan": logo("傳", 98, 102),
    }
    for name, im in jobs.items():
        im.save(os.path.join(OUT, name + ".png"))
    print(f"完成：{len(jobs)} 張 → {os.path.relpath(OUT)}")


if __name__ == "__main__":
    main()

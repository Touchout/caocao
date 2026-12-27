"""城內場景合成（docs/script.md「城內場景」）：用遊戲資料畫出背景 + 人物，檢查座標投影與圖片編號。
用法：python3 tools/re/city_scene.py <遊戲目錄> <城內地圖 n> <輸出 png> <R形象,x,y,朝向[,影格]>...
背景 = Mmap.e5[n + 40]；人物 = Pmapobj.e5[2R]（朝向 2、1 鏡射）／[2R+1]（朝向 0、3 鏡射），每張 48×1280 = 20 格 48×64。
"""
import io
import os
import sys

from PIL import Image

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import ls12  # noqa: E402


def main(argv):
    game, n, out = argv[1], int(argv[2]), argv[3]
    bg_entries = ls12.read_archive(os.path.join(game, "E5", "Mmap.e5"))
    sprites = ls12.read_archive(os.path.join(game, "Pmapobj.e5"))
    bg = Image.open(io.BytesIO(bg_entries[n + 40][4])).convert("RGBA")
    actors = [[int(v) for v in a.split(",")] for a in argv[4:]]
    for r, x, y, d, *frame in sorted(actors, key=lambda a: a[1] + a[2]):
        entry, mirror = ((2 * r + 1, False), (2 * r, True), (2 * r, False), (2 * r + 1, True))[d]
        f = frame[0] if frame else 0
        s = Image.open(io.BytesIO(sprites[entry][4])).convert("RGBA").crop((0, 64 * f, 48, 64 * f + 64))
        if mirror:
            s = s.transpose(Image.FLIP_LEFT_RIGHT)
        data = s.load()
        for j in range(64):
            for i in range(48):
                if data[i, j][:3] == (247, 0, 255):
                    data[i, j] = (0, 0, 0, 0)
        bg.alpha_composite(s, (8 * (x - y) + 312, 4 * (x + y) - 216))
    bg.save(out)


if __name__ == "__main__":
    main(sys.argv)

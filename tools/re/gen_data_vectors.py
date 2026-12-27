"""方法 1：改資料的劇本指令（0x72 MOD 函式庫、0x3D、0x3A、0x39、0x52、戰場上的 0x3B）比對資料。

在模擬器跑原版 S_000 scene 0（含開戰初始化），之後在同一份記憶體上連續執行合成的指令（0x72 的字串取自
全部 R、S 劇本，另加自編的邊界情況），記錄每條指令改到的比對區域。引擎（DataOpTest）照同樣步驟重播。

用法：python3 tools/re/gen_data_vectors.py <遊戲目錄> [輸出檔，預設 out/data_vectors.json]
"""
import glob
import json
import os
import random
import re
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import trace_original as t  # noqa: E402
from eexemu import SCRIPT  # noqa: E402

MODE = 0x4AC63C
STRING_AT = 10

REGIONS = [
    (0x502000, 0x4000), (0x506000, 0x780), (t.FLAGS, 0x2000),
    (t.HEAP + 0x100000, 1024 * 0x48), (0x4A7B20, 250 * 0x30), (0x492F90 + 0x2044, 250 * 16),
    (0x4B0770, 0x2BC), (0x493AF0, 0x160), (0x501800, 0x300), (0x501BD0, 8), (0x500AD4, 2),
    (0x4B0758, 0x18), (0x5076C0, 0x140), (0x507800, 0x6C0), (0x507EC0, 0x540), (0x508400, 0x600),
    (0x50E000, 0x1000), (0x50F000, 0x1000), (0x510CF0, 0x310), (0x511000, 0x1000), (0x512000, 0x1000),
    (0x512DC0, 0x800),
]
# 畫面函式（位址, 參數個數）：不執行
STUBS = [(0x40BCD2, 1), (0x40196F, 3), (0x401E5D, 2), (0x45503F, 2), (0x44A88A, 0), (0x454F10, 2),
         (0x41A1C6, 2), (0x46D0B7, 1), (0x423971, 1), (0x4158DC, 0), (0x43FE2C, 0), (0x43FCC9, 0),
         (0x4419B6, 1), (0x479A01, 1), (0x45778F, 4), (0x40C00F, 0), (0x44B5A8, 4)]


def script_strings(game):
    """R、S 劇本裡出現過的 (函式編號, 字串)。"""
    out = []
    seen = set()
    for path in sorted(glob.glob(os.path.join(game, "RS", "[RS]_*.eex"))):
        data = open(path, "rb").read()
        for m in re.finditer(rb"\x72\x00\x04\x00(.)\x00\x00\x00\x05\x00([^\x00]*)\x00", data, re.S):
            key = (m.group(1)[0], m.group(2))
            if key not in seen:
                seen.add(key)
                out.append(key)
    return out


def ins72(func, text):
    return struct.pack("<HHIH", 0x72, 4, func, 5) + text + b"\0"


def ins(op, *params):
    out = struct.pack("<H", op)
    for ty, v in params:
        out += struct.pack("<HI", ty, v & 0xFFFFFFFF) if ty == 4 else struct.pack("<HH", ty, v & 0xFFFF)
    return out


def main(argv):
    game = argv[1]
    out = argv[2] if len(argv) > 2 else os.path.join(os.path.dirname(__file__), "../../out/data_vectors.json")
    rnd = random.Random(72)
    d = t.Driver(os.path.join(game, "Ekd5.exe"), os.path.join(game, "RS", "S_000.eex"))
    d.run_scene(0)
    o, mu = d.orig, d.orig.mu
    for addr, pops in STUBS:
        o._stub(addr, pops, lambda a: None)

    chars = lambda: struct.unpack("<I", mu.mem_read(t.CHARS_PTR, 4))[0]
    units = [u for u in range(250) if struct.unpack("<I", mu.mem_read(t.UNITS + 0x30 * u, 4))[0] != 0xFFFF]
    ids = [struct.unpack("<I", mu.mem_read(t.UNITS + 0x30 * u, 4))[0] for u in units]
    army = [c for c in range(0x7F) if mu.mem_read(chars() + 0x48 * c + 0x2A, 1)[0] != 0xFF]

    cases = []   # (op, mode, 指令 bytes, 事前寫入 [(位址, bytes)])

    def add(op, code, mode=3, setup=()):
        cases.append((op, mode, code, list(setup)))

    var = lambda n, v: (0x502000 + 4 * n, struct.pack("<i", v))

    for func, text in script_strings(game):
        if func in (12, 34):
            continue     # 畫面
        add(0x72, ins72(func, text), 3, [var(4054, rnd.choice([0, 1, 2, 500])), var(260, rnd.choice(units)),
                                          var(0, rnd.randrange(3))])

    s = lambda x: x.encode("gbk") if isinstance(x, str) else x
    for n in range(400):
        c = rnd.choice([0, 1, 2, 3, rnd.randrange(1024)])
        kind = rnd.randrange(12)
        if kind == 0:
            add(0x72, ins72(36, s(f"{rnd.randrange(8)},{rnd.choice([0, 1, 2, -1, 5])},{c}\n")))
        elif kind == 1:
            add(0x72, ins72(4, s(f"{rnd.randrange(90)},{rnd.randrange(4)},{c}\n")))
        elif kind == 2:
            add(0x72, ins72(35, s(f"{rnd.randrange(3)},{rnd.randrange(4)},{rnd.randrange(3)},{rnd.randrange(8)}\n")))
        elif kind == 3:
            add(0x72, ins72(24, s(f"{rnd.randrange(2)},{rnd.randrange(8)},{rnd.randrange(200)}\n")))
        elif kind == 4:
            add(0x72, ins72(5, s(f"{rnd.randrange(20)}\n{rnd.randrange(7)}\n{rnd.randrange(300)}\n{rnd.randrange(200)}\n")))
        elif kind == 5:
            add(0x72, ins72(6, s(f"{rnd.randrange(90)}\n{rnd.randrange(8)}\n{rnd.randrange(300)}\n{rnd.randrange(300)}\n")))
        elif kind == 6:
            picks = "\n".join(str(rnd.choice(ids + [c, 1500])) for _ in range(rnd.randrange(1, 6)))
            add(0x72, ins72(1, s(f"{rnd.choice([-666, -30, 0, 25, 9000])}\n{rnd.choice([1, 10, 200])}\n0\n{picks}\n")))
        elif kind == 7:
            cells = []
            for _ in range(rnd.randrange(1, 8)):
                u = rnd.choice(units)
                x, y = mu.mem_read(t.UNITS + 0x30 * u + 6, 2)
                cells.append(f"{x},{y}" if rnd.random() < 0.8 else f"{rnd.randrange(20)},{rnd.randrange(20)}")
            add(0x72, ins72(2, s(f"{rnd.choice([-200, 50])}\n7\n0\n{rnd.randrange(7)}\n" + "|".join(cells) + "|\n")))
        elif kind == 8:
            add(0x72, ins72(17, s(f"{rnd.randrange(20)},{rnd.randrange(20)}|{rnd.randrange(20)},{rnd.randrange(20)}\n"
                                  f"{rnd.randrange(10)},{rnd.randrange(10)}|{rnd.randrange(10, 30)},{rnd.randrange(10, 30)}\n")))
        elif kind == 9:
            add(0x72, ins72(21, s(f"{rnd.randrange(2)},*260,{rnd.randrange(2)}\n")), 3, [var(260, rnd.choice(units))])
        elif kind == 10:
            add(0x72, ins72(rnd.choice([26, 8]), s(f"{rnd.randrange(300)}\n戰場名稱{n}\n")))
        else:
            add(0x72, ins72(0, s(rnd.choice(["測試名", "阿斗123", "一二三四五六七八", "曹操", "夏侯惇"]))), 3,
                [var(4054, rnd.choice([0, 1, 33, 1023, 1024]))])

    # 0x0A（清旗標／局部變數／0x512DC0 表的整理）與 0x24（CD 音軌），夾在表裡有資料的時候
    for n in range(40):
        for _ in range(rnd.randrange(0, 4)):
            add(0x72, ins72(35, s(f"{rnd.randrange(3)},{rnd.choice([0, 98, 99, 100, 200])},{rnd.randrange(3)},{rnd.randrange(8)}\n")))
        add(0x0A, ins(0x0A))
        add(0x24, ins(0x24, (0x09, rnd.choice([0, 1, 20, 0xFF, 252, 253, 300]))))
    # 0x3D：(道具, 等級, 0, 武將)；倉庫事先放滿一部分
    for n in range(400):
        item = rnd.choice([rnd.randrange(0, 0x68), rnd.randrange(0xA0, 0xB8), rnd.randrange(0x68, 0x100), 0xFFFF])
        level = rnd.choice([0xFFFF, 0, 1, 3, 9, 10, 12])
        add(0x3D, ins(0x3D, (0x17, item), (0x49, level), (0x26, 0), (0x02, rnd.choice(ids))),
            rnd.choice([1, 3]), [var(4025, rnd.randrange(0, 0x68))])
    # 0x59 战利品
    for n in range(80):
        ps = [(4, rnd.choice([0, 1000, 999999]))]
        for _ in range(3):
            ps += [(0x17, rnd.choice([0xFFFF, rnd.randrange(0, 0x68), rnd.randrange(0xA0, 0xB8), rnd.randrange(0x68, 0x100)])),
                   (0x49, rnd.choice([0xFFFF, 0, 1, 3, 9]))]
        ps.append((0x26, 0))
        add(0x59, ins(0x59, *ps))
    # 0x3A
    for n in range(200):
        add(0x3A, ins(0x3A, (0x28, rnd.randrange(3)), (0x34, rnd.randrange(3)),
                      (4, rnd.choice([0, 1, 40, 100, 101, 5000, 999999, 2000000]))), rnd.choice([1, 3]))
    # 0x39
    for n in range(80):
        c = rnd.choice(army + ids)
        add(0x39, ins(0x39, (0x02, c), (4, rnd.choice([1, 2, 5, 20]))), rnd.choice([1, 3, 3]))
    # 0x52（城內路徑）
    for n in range(80):
        add(0x52, ins(0x52, (0x02, rnd.choice(army + ids)), (0x03, rnd.randrange(80))), 1, [var(4081, rnd.randrange(2))])
    # 0x3B 在戰場上（改陣營），放最後（會搬動單位）
    for n in range(60):
        add(0x3B, ins(0x3B, (0x02, rnd.choice(ids)), (0x0E, rnd.choice([0, 0, 1, 2, 0xFFFF])), (0x3E, 0)), 3)

    offset = len(d.data) + 0x200
    result = []
    for k, (op, mode, code, setup) in enumerate(cases):
        for a, b in setup:
            mu.mem_write(a, b)
        mu.mem_write(MODE, bytes([mode]))
        mu.mem_write(SCRIPT + offset, code + b"\0" * 1024)
        before = [bytes(mu.mem_read(a, n)) for a, n in REGIONS]
        _, _, ok = o.exec_op(op, offset)
        if not ok:
            raise RuntimeError(f"第 {k} 筆 op {op:#x} {code!r} 沒有跑完 {o.stall}")
        writes = []
        for (base, n), b in zip(REGIONS, before):
            after = bytes(mu.mem_read(base, n))
            if after != b:
                writes += [[base + i, after[i]] for i in range(n) if after[i] != b[i]]
        result.append({"op": op, "mode": mode, "code": code.hex(), "setup": [[a, b.hex()] for a, b in setup],
                       "writes": writes})
    json.dump({"regions": REGIONS, "ops": result}, open(out, "w"))
    print(out, len(result), "筆，有寫入的", sum(1 for r in result if r["writes"]))


if __name__ == "__main__":
    main(sys.argv)

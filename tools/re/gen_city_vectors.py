"""方法 1：城內場景的指令（0x27、0x06、0x08、0x28、0x2F、0x30、0x31、0x33、0x34、0x1D）與點人時的轉向（0x427F6F）。

模擬器跑原版處理函式：先依序執行 R_000、R_001 裡全部的這些指令（不管分支），再跑合成的隨機指令，每條記錄改到的
位置（城內物件表 0x49CF68、[0x49CEE4]、背景 [0x4AC63C]、按鈕與出陣上限…）。引擎（CityVectorTest）照同樣步驟重播。
0x32 武将移动 的終點在走路迴圈裡才寫，不比。

用法：python3 tools/re/gen_city_vectors.py <遊戲目錄> [輸出檔，預設 out/city_vectors.json]
"""
import json
import os
import random
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import trace_original as t  # noqa: E402
from eexemu import SCRIPT  # noqa: E402

OPS = {0x06, 0x08, 0x1D, 0x27, 0x28, 0x2F, 0x30, 0x31, 0x33, 0x34}
TABLE = 0x49CF68
# 物件表只比存檔會帶的欄位（SaveFile.TABLE_FIELDS）
FIELDS = [(0, 16), (0x16, 8), (0x28, 2), (0x2C, 6), (0x38, 4), (0x3C, 2)]
REGIONS = [(0x49CEE4, 2), (0x4AC63C, 2), (0x4B0780, 1), (0x501FFF, 1), (0x4B09DB, 0x59), (0x4AE4C0, 4)]
# 畫面函式（位址, 參數個數）
STUBS = [(0x426A4A, 1), (0x40B6BA, 1), (0x426D42, 0), (0x411600, 0), (0x41C39D, 0), (0x419959, 1),
         (0x420660, 0), (0x429CAB, 0), (0x40DFF9, 0), (0x481107, 0)]
FACE = 0x427F6F


def regions():
    out = list(REGIONS)
    for i in range(128):
        out += [(TABLE + 0x40 * i + a, n) for a, n in FIELDS]
    return out


def walk(d, start, end, out):
    """區塊裡的全部指令（所有分支）。"""
    pc = start
    while pc < end:
        op = d.u16(pc)
        if op == 0:
            if pc + 2 >= end:
                return
            n = d.u16(pc + 2)
            walk(d, pc + 4, pc + 4 + n, out)
            pc += 4 + n
        elif op == 1:
            after = d.instr_len(pc + 2)
            n = d.u16(after)
            walk(d, after + 2, after + 2 + n, out)
            pc = after + 2 + n
        else:
            nxt = d.instr_len(pc)
            if op in OPS:
                out.append(d.data[pc:nxt])
            pc = nxt


def ins(op, *params):
    out = struct.pack("<H", op)
    for ty, v in params:
        out += struct.pack("<HI", ty, v & 0xFFFFFFFF) if ty == 4 else struct.pack("<HH", ty, v & 0xFFFF)
    return out


def main(argv):
    game = argv[1]
    out = argv[2] if len(argv) > 2 else os.path.join(os.path.dirname(__file__), "../../out/city_vectors.json")
    rnd = random.Random(30)
    d = t.Driver(os.path.join(game, "Ekd5.exe"), os.path.join(game, "RS", "R_000.eex"))
    o, mu = d.orig, d.orig.mu
    for addr, pops in STUBS:
        o._stub(addr, pops, lambda a: None)

    real = []
    for name in ("R_000", "R_001"):
        d.data = open(os.path.join(game, "RS", name + ".eex"), "rb").read()
        for s in range(len([1 for _ in iter_scenes(d.data)])):
            for a, b in d.sections(s):
                walk(d, a, b, real)

    cases = [("ins", code.hex()) for code in real]
    who = [0, 1, 2, 5, 6, 10, 11, 12, 157, 500, 1023]
    act = lambda: rnd.choice([0, 1, 5, 17, 18, 19, 200, 0xFFFF])
    w = lambda: rnd.choice(who)
    for n in range(1500):
        k = rnd.randrange(16)
        if k < 6:
            c = ins(0x30, (0x02, w()), (4, rnd.randrange(100)), (4, rnd.randrange(100)), (0x2B, rnd.randrange(8)),
                    (0x0D, act()))
        elif k < 8:
            c = ins(0x31, (0x2C, rnd.randrange(3)), (0x02, w()), (4, 0), (4, 0), (4, 0), (4, 0), (0x03, 0))
        elif k < 10:
            c = ins(0x33, (0x02, w()), (0x0D, act()), (0x2B, rnd.choice([0, 1, 2, 3, 0xFFFF])))
        elif k < 11:
            c = ins(0x34, (0x02, w()), (0x0D, act()))
        elif k == 11:
            c = ins(0x2F) if rnd.random() < 0.4 else ins(0x1D)
        elif k == 12:
            c = ins(0x27, (0x2D, rnd.choice([0, 1, 2])), (0x0C, rnd.choice([0xFFFF, 0, 20, 45, 114])),
                    (0x1A, rnd.choice([0, 1])), (0x1C, rnd.choice([0xFFFF, 0, 5, 30, 55])), (0x15, rnd.choice([0xFFFF, 0, 3])))
        elif k == 13:
            c = ins(0x08, (0x2E, rnd.randrange(2)))
        elif k == 14:
            c = ins(0x28, (0x36, rnd.randrange(2)))
        else:
            c = ins(0x06, (0x2E, rnd.randrange(2)), (4, rnd.choice([0, 1, 8, 15])),
                    *[(0x38, rnd.choice([0xFFFF, 1, 2, 5])) for _ in range(5)],
                    *[(0x39, rnd.choice([0xFFFF, 6, 10])) for _ in range(5)])
        cases.append(("ins", c.hex()))
        if rnd.random() < 0.15:
            cases.append(("face", None))

    result, offset = [], 0x100
    regs = regions()
    snap = lambda: [bytes(mu.mem_read(a, n)) for a, n in regs]
    for k, (kind, code) in enumerate(cases):
        before = snap()
        rec = {"kind": kind}
        if kind == "ins":
            raw = bytes.fromhex(code)
            rec["code"] = code
            mu.mem_write(SCRIPT + offset, raw + b"\0" * 64)
            op = struct.unpack_from("<H", raw)[0]
            _, _, ok = o.exec_op(op, offset)
            if not ok:
                raise RuntimeError(f"第 {k} 筆 {code} 沒有跑完 {o.stall}")
        else:
            used = [i for i in range(128) if struct.unpack("<H", mu.mem_read(TABLE + 0x40 * i + 0x28, 2))[0] & 0x8000]
            if len(used) < 1:
                continue
            a, b = rnd.choice(used), rnd.choice(used)
            rec["main"], rec["clicked"] = a, b
            rec["old"] = o.call(FACE, TABLE + 0x40 * a, TABLE + 0x40 * b) & 0xFFFF
        writes = []
        for (base, n), x in zip(regs, before):
            y = bytes(mu.mem_read(base, n))
            if x != y:
                writes += [[base + i, y[i]] for i in range(n) if x[i] != y[i]]
        rec["writes"] = writes
        result.append(rec)
    json.dump({"regions": regs, "ops": result}, open(out, "w"))
    print(out, len(result), "筆（劇本原文", len(real), "條）")


def iter_scenes(data):
    first = struct.unpack_from("<I", data, 0x0A)[0]
    return range(0x0A, first, 4)


if __name__ == "__main__":
    main(sys.argv)

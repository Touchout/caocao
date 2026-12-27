"""方法 1：出陣 0x418597（來源 1 = 營帳出陣按鈕、0 = 0x4A）。隨機的我軍、強制／排除名單、人數上限，模擬器跑原版函式，
出陣選擇畫面 0x45E6B3 由這裡代打（記下傳給畫面的名單、強制人數、上限，回傳「強制的 + 指定的候選」）。

用法：python3 tools/re/gen_sortie_vectors.py <遊戲目錄> [輸出檔，預設 out/sortie_vectors.json] [組數]
"""
import json
import os
import random
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import trace_original as t  # noqa: E402
from unicorn.x86_const import UC_X86_REG_EAX, UC_X86_REG_EIP, UC_X86_REG_ESP  # noqa: E402

FORCED, EXCLUDED, MAX = 0x4B09DC, 0x4B0A04, 0x4B09DB
FORCED_POS, EXCLUDED_POS = 0x4B0A2C, 0x4B0A30
ROSTER = 0x48B350
screen = {}


def on_sortie(self, mu, addr, size, user):
    esp = mu.reg_read(UC_X86_REG_ESP)
    ret, lst, forced, maximum = struct.unpack("<IIII", mu.mem_read(esp, 16))
    base = struct.unpack("<I", mu.mem_read(t.CHARS_PTR, 4))[0]
    ids = []
    while True:
        p = struct.unpack("<I", mu.mem_read(lst + 4 * len(ids), 4))[0]
        if not p:
            break
        ids.append((p - base) // 0x48)
    picks = [i for i in screen["picks"] if i < len(ids) - forced]
    picks = picks[:max(0, min(maximum, len(ids)) - forced)]
    result = ids[:forced] + [ids[forced + i] for i in picks]
    screen.update(list=ids, forced=forced, max=maximum, chosen=[ids[forced + i] for i in picks])
    out = t.HEAP + 0x380000
    mu.mem_write(out, b"".join(struct.pack("<I", base + 0x48 * c) for c in result) + b"\0" * 4)
    mu.reg_write(UC_X86_REG_EAX, out)
    mu.reg_write(UC_X86_REG_ESP, esp + 4 + 12)
    mu.reg_write(UC_X86_REG_EIP, ret)


def main(argv):
    game = argv[1]
    out = argv[2] if len(argv) > 2 else os.path.join(os.path.dirname(__file__), "../../out/sortie_vectors.json")
    n = int(argv[3]) if len(argv) > 3 else 600
    t.Original._on_sortie = on_sortie
    d = t.Driver(os.path.join(game, "Ekd5.exe"), os.path.join(game, "RS", "R_000.eex"))
    o, mu = d.orig, d.orig.mu
    rnd = random.Random(418597)
    chars = struct.unpack("<I", mu.mem_read(t.CHARS_PTR, 4))[0]
    base_flags = bytes(mu.mem_read(chars + 0x2A, 1))
    pool = [0, 1, 2, 5, 6, 10, 11, 12, 33, 100, 157, 500, 833, 1023]
    cases = []
    for k in range(n):
        army = {c: rnd.random() < 0.6 for c in pool}
        army[0] = rnd.random() < 0.95
        for c in range(1024):
            mu.mem_write(chars + 0x48 * c + 0x2A, b"\x00" if army.get(c) else b"\xff")

        def ring(p_ff, p_zero):
            r = []
            for _ in range(20):
                x = rnd.random()
                r.append(0xFFFF if x < p_ff else 0 if x < p_ff + p_zero else rnd.choice(pool))
            return r

        forced = ring(0.75, 0.05) if rnd.random() < 0.8 else [0xFFFF] * 20
        excluded = ring(0.8, 0.03) if rnd.random() < 0.6 else [0xFFFF] * 20
        source = 1 if rnd.random() < 0.75 else 0
        maximum = 1 if source == 0 else rnd.randrange(1, 16)
        positions = (rnd.choice([0, 5, 10]), rnd.choice([0, 0, 5]))
        mu.mem_write(FORCED, struct.pack("<20H", *forced))
        mu.mem_write(EXCLUDED, struct.pack("<20H", *excluded))
        mu.mem_write(FORCED_POS, struct.pack("<II", *positions))
        mu.mem_write(MAX, bytes([maximum]))
        mu.mem_write(ROSTER, b"\xaa" * 42)
        screen.clear()
        screen["picks"] = rnd.sample(range(14), rnd.randrange(0, 12))
        o.method_call = None
        mu.reg_write(__import__("unicorn").x86_const.UC_X86_REG_ECX, t.VM)
        o.call(0x418597, source)
        roster = []
        for i in range(21):
            v = struct.unpack("<H", mu.mem_read(ROSTER + 2 * i, 2))[0]
            if v == 0xFFFF:
                break
            roster.append(v)
        cases.append({
            "army": [c for c, a in army.items() if a], "forced": forced, "excluded": excluded, "positions": positions,
            "source": source, "max": maximum, "picks": screen.get("chosen", []),
            "screen": {"list": screen["list"], "forced": screen["forced"], "max": screen["max"]} if "list" in screen else None,
            "after": {"max": mu.mem_read(MAX, 1)[0], "roster": roster,
                      "forced": list(struct.unpack("<20H", mu.mem_read(FORCED, 40))),
                      "excluded": list(struct.unpack("<20H", mu.mem_read(EXCLUDED, 40))),
                      "positions": list(struct.unpack("<II", mu.mem_read(FORCED_POS, 8)))},
        })
    json.dump({"cases": cases}, open(out, "w"))
    print(out, len(cases), "筆，開畫面", sum(1 for c in cases if c["screen"]))


if __name__ == "__main__":
    main(sys.argv)

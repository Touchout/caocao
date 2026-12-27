"""方法 1：策略的執行（原版 0x41C0E8(策略)，ecx = 施放單位；目標 [0x4B2C28]）跟引擎比對的資料。

每關先在模擬器跑 scene 0（含開戰初始化）。每一組隨機改單位與武將資料（同 gen_ai_vectors.py 的 randomize），
挑一個施放方和一個目標（依策略對象是敵或我），把目標搬到施放方附近，[0x4B2C28] = 目標，策略從施放方可用的策略（0x442A26）挑，
命中擲骰的狀態（累積表、序列表、計數器）與亂數隨機，MP 補滿，然後執行 0x41C0E8（畫面函式換成記錄）。
記下執行後的單位表、武將資料、佔位表與幾個全域區塊，以及所有寫入過的位址區段（找出還沒比對的狀態）。

用法：python3 tools/re/gen_attack_vectors.py <遊戲目錄> [輸出檔，預設 out/strategy_vectors.json] [每關組數] [關卡,…]
"""
import json
import os
import random
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import trace_original as t  # noqa: E402
from gen_ai_vectors import randomize, ROLL_STATE  # noqa: E402
from gen_range_vectors import call  # noqa: E402
from unicorn import UC_HOOK_CODE, UC_HOOK_MEM_WRITE  # noqa: E402
from unicorn.x86_const import UC_X86_REG_EAX, UC_X86_REG_EBP, UC_X86_REG_EIP, UC_X86_REG_ESP  # noqa: E402

CAST = 0x41C0E8
STRATEGY_LIST = 0x442A26
SEED = 0x48ECD4
# 只是畫面的函式：(位址, 彈掉的參數個數, 名稱)
STUBS = [(0x441488, 3, "show")]
# 比對的全域區塊：(位址, 長度)
REGIONS = [(0x4B077C, 4), (0x508000, 0xC00), (0x501B00, 0x100), (0x501AD8, 0x28), (0x4927F0, 0x620), (0x497AF8, 0x620),
           (0x4930C8, 0x400), (0x501BF5, 2), (0x500E49, 0x80), (0x500E9A, 0x10), (0x500C40, 0x10), (0x501BF9, 1)]
STAGES = [0, 2, 8, 14, 22, 40, 70, 99, 118]


def main(argv):
    game = argv[1]
    out = argv[2] if len(argv) > 2 else os.path.join(os.path.dirname(__file__), "../../out/strategy_vectors.json")
    per = int(argv[3]) if len(argv) > 3 else 30
    stages = [int(x) for x in argv[4].split(",")] if len(argv) > 4 else STAGES
    rnd = random.Random(41128)
    result = []
    for stage in stages:
        d = t.Driver(os.path.join(game, "Ekd5.exe"), os.path.join(game, "RS", "S_%03d.eex" % stage), [0])
        d.run_scene(0)
        mu = d.orig.mu
        w, h = mu.mem_read(0x4B422C, 2)
        buf = struct.unpack("<I", mu.mem_read(0x48B140 + 0xC, 4))[0]
        grid = buf + 0xC80
        chars = struct.unpack("<I", mu.mem_read(t.CHARS_PTR, 4))[0]
        base_units = bytes(mu.mem_read(t.UNITS, 250 * 0x30))
        base_grid = bytes(mu.mem_read(grid, 0x640))
        base_chars = bytes(mu.mem_read(chars, 1024 * 0x48))
        base_regions = {a: bytes(mu.mem_read(a, n)) for a, n in REGIONS}
        # 每組前還原整個資料區與戰場緩衝區，避免上一組的狀態漏到下一組
        image = bytes(mu.mem_read(0x48B000, 0x532000 - 0x48B000))
        scratch = struct.unpack("<I", mu.mem_read(0x48B0E0 + 0xC, 4))[0]
        bufs = [(buf, bytes(mu.mem_read(buf, 0x2000))), (scratch, bytes(mu.mem_read(scratch, 0x1900)))]
        onmap = [s for s in range(250) if base_units[s * 0x30 + 0x0C] == 2 and struct.unpack_from("<H", base_units, s * 0x30)[0] != 0xFFFF]
        sides = {s: (0 if s < 60 and base_units[s * 0x30 + 5] < 2 else 1) for s in onmap}
        if len(set(sides.values())) < 2:
            print(f"S_{stage:03d}：沒有兩方的單位，略過", file=sys.stderr)
            continue
        classes = sorted({base_chars[(struct.unpack_from("<H", base_units, s * 0x30)[0] & 0xFFF) * 0x48 + 0x2B] for s in onmap})
        groups = []
        for g in range(per):
            units = bytearray(base_units)
            occ = bytearray(base_grid)
            cdata = bytearray(base_chars)
            mine = [s for s in onmap if base_units[s * 0x30 + 5] == 0]
            a = rnd.choice(mine) if mine and rnd.random() < 0.4 else rnd.choice(onmap)
            changed = randomize(rnd, units, occ, cdata, onmap, classes, w, h, a)
            # 可用的策略（模式 2 要 MP 夠：先補滿 MP）
            struct.pack_into("<I", units, a * 0x30 + 0x14, 999)
            mu.mem_write(t.UNITS, bytes(units))
            mu.mem_write(chars, bytes(cdata))
            mu.mem_write(0x4AC808, b"\xff" * 0x90)
            call(mu, STRATEGY_LIST, 0, t.UNITS + a * 0x30, 2, 0x4AC808)
            sl = bytes(mu.mem_read(0x4AC808, 0x90))
            sl = list(sl[:sl.index(0xFF)]) if 0xFF in sl else []
            strat = rnd.choice(sl) if sl and rnd.random() < 0.85 else rnd.randrange(0x30)
            rec = 0x4A3E77 + 0x61 * strat
            side_t = mu.mem_read(rec + 0xB, 1)[0]
            pool = [s for s in onmap if (sides[s] == sides[a]) == (side_t != 0)]
            if not pool:
                pool = onmap
            b = rnd.choice(pool)
            # 目標搬到攻擊方旁邊（八方向之一；30% 放兩格外）
            ax, ay = units[a * 0x30 + 6], units[a * 0x30 + 7]
            far = rnd.random() < 0.3
            offs = [(dx, dy) for dx in (-2, -1, 0, 1, 2) for dy in (-2, -1, 0, 1, 2)
                    if (dx, dy) != (0, 0) and (max(abs(dx), abs(dy)) == 2) == far]
            for dx, dy in rnd.sample(offs, len(offs)):
                x, y = ax + dx, ay + dy
                if 0 <= x < w and 0 <= y < h and occ[y * w + x] == 0xFF:
                    bu = b * 0x30
                    occ[units[bu + 7] * w + units[bu + 6]] = 0xFF
                    units[bu + 6], units[bu + 7] = x, y
                    occ[y * w + x] = b
                    break
            for s in {a, b}:   # 確保活著、還沒行動
                u = s * 0x30
                if struct.unpack_from("<I", units, u + 0x10)[0] == 0:
                    struct.pack_into("<I", units, u + 0x10, rnd.randrange(1, 300))
                units[u + 0x0D] &= ~0x86 & 0xFF
            # 我方攻擊方一半把經驗設在快升級的地方，等級偶爾放在轉職前（19、39）
            ca = (struct.unpack_from("<H", units, a * 0x30)[0] & 0xFFF) * 0x48
            if units[a * 0x30 + 5] == 0 and rnd.random() < 0.5:
                cdata[ca + 0x2D] = rnd.randrange(85, 100)
                if rnd.random() < 0.3:
                    cdata[ca + 0x2C] = rnd.choice([19, 39])
                changed.add(ca // 0x48)
                mu.mem_write(chars, bytes(cdata))
            if units[a * 0x30 + 0x0E] in (4, 7):   # 電腦方施放
                units[a * 0x30 + 0x0E] = rnd.choice([0, 1, 2, 3])
            seed = rnd.randrange(1 << 32)
            rolls = {}
            for addr, size in ROLL_STATE:
                if addr == 0x4930C8:
                    rolls[addr] = bytes(rnd.randrange(100) for _ in range(size))
                elif addr == 0x508998:
                    rolls[addr] = bytes(rnd.randrange(1, 101) for _ in range(size))
                elif addr == 0x501BF5:
                    rolls[addr] = bytes(rnd.randrange(0x34) for _ in range(size))
                else:
                    rolls[addr] = bytes(mu.mem_read(addr, size))
            plen = rnd.randrange(0, 6)
            # 狀態寫入模擬器
            mu.mem_write(0x48B000, image)
            for addr, data in bufs:
                mu.mem_write(addr, data)
            for addr, data in base_regions.items():
                mu.mem_write(addr, data)
            mu.mem_write(t.UNITS, bytes(units))
            mu.mem_write(grid, bytes(occ))
            mu.mem_write(chars, bytes(cdata))
            for addr, data in rolls.items():
                mu.mem_write(addr, data)
            mu.mem_write(SEED, struct.pack("<I", seed))
            mu.mem_write(0x4B2C28, bytes([b]))
            mu.mem_write(0x500C48, bytes([plen]))
            before = {a_: bytes(mu.mem_read(a_, n)) for a_, n in REGIONS}
            calls, writes, hooks = [], set(), []

            def stub(addr, pops, name):
                def hook(mu_, a_, size, user):
                    esp = mu_.reg_read(UC_X86_REG_ESP)
                    words = struct.unpack("<4I", mu_.mem_read(esp, 16))
                    calls.append([name] + list(words[1:1 + pops]))
                    mu_.reg_write(UC_X86_REG_EAX, 0)
                    mu_.reg_write(UC_X86_REG_ESP, esp + 4 + 4 * pops)
                    mu_.reg_write(UC_X86_REG_EIP, words[0])
                hooks.append(mu.hook_add(UC_HOOK_CODE, hook, begin=addr, end=addr))

            def on_write(mu_, access, addr, size, value, user):
                if addr < 0x30000000:   # 不記堆疊
                    writes.add(addr & ~0xF)
            for addr, pops, name in STUBS:
                stub(addr, pops, name)
            hooks.append(mu.hook_add(UC_HOOK_MEM_WRITE, on_write))
            dbg = None
            if os.environ.get("DEBUG") == f"{stage}:{g}":
                def seedw(mu, acc, addr, size, value, user):
                    ebp = mu.reg_read(UC_X86_REG_EBP); chain = []
                    for _ in range(8):
                        try:
                            nebp, ret = struct.unpack('<II', mu.mem_read(ebp, 8)); chain.append(hex(ret)); ebp = nebp
                        except Exception:
                            break
                    print('亂數 eip %x' % mu.reg_read(UC_X86_REG_EIP), chain, file=sys.stderr)
                dbg = mu.hook_add(UC_HOOK_MEM_WRITE, seedw, begin=SEED, end=SEED)
            r = call(mu, CAST, t.UNITS + a * 0x30, strat, count=500_000_000)
            if dbg is not None:
                mu.hook_del(dbg)
            for hk in hooks:
                mu.hook_del(hk)
            after = {a_: bytes(mu.mem_read(a_, n)) for a_, n in REGIONS}
            groups.append({
                "attacker": a, "target": b, "strategy": strat, "seed": seed, "plen": plen, "ok": r is not None, "calls": calls,
                "units": units.hex(), "occupant": occ.hex(),
                "chars": {str(ch): cdata[ch * 0x48:ch * 0x48 + 0x48].hex() for ch in changed},
                "rolls": {str(k): v.hex() for k, v in rolls.items()},
                "regions": {str(a_): before[a_].hex() for a_ in before},
                "after": {
                    "units": bytes(mu.mem_read(t.UNITS, 250 * 0x30)).hex(),
                    "occupant": bytes(mu.mem_read(grid, w * h)).hex(),
                    "chars": bytes(mu.mem_read(chars, 1024 * 0x48)).hex(),
                    "regions": {str(a_): after[a_].hex() for a_ in after},
                    "seed": struct.unpack("<I", mu.mem_read(SEED, 4))[0],
                },
                "writes": sorted(writes),
            })
        result.append({"stage": stage, "chars": base_chars.hex(), "groups": groups})
        print(f"S_{stage:03d}：{per} 組，沒跑完 {sum(1 for x in groups if not x['ok'])}", file=sys.stderr)
    with open(out, "w") as f:
        json.dump(result, f)
    print(out)


if __name__ == "__main__":
    main(sys.argv)

"""用 Unicorn 執行原版的戰鬥演出函式，把畫面呼叫換成紀錄，列出播放順序與等待 tick（1 tick = 50 ms）。

用法：python3 tools/re/trace_anim.py <遊戲目錄>
驗證 docs/battle.md「戰鬥演出（v0.8 研究）」的時間表：物理攻擊 0x404388、撤退 0x4419b6、策略效果 0x401e5d。
只換掉畫面／聲音／讀圖函式；時間、順序、幀偏移都是原版程式跑出來的。
"""
import os
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from capstone import CS_ARCH_X86, CS_MODE_32, Cs  # noqa: E402
from eexemu import EexEmu, RET_MAGIC, STACK  # noqa: E402
from unicorn import UC_HOOK_CODE  # noqa: E402
from unicorn.x86_const import (UC_X86_REG_EAX, UC_X86_REG_EBP, UC_X86_REG_ECX,  # noqa: E402
                               UC_X86_REG_EDX, UC_X86_REG_EIP, UC_X86_REG_ESP)
import ls12  # noqa: E402

UNITS = 0x4A7B20
BATTLE = 0x4927F0
# 緩衝區物件（0x4015b1／0x401655／0x40155f 傳 eax = 偏移）換成固定位址，log 時看得出是哪一塊
BUFFERS = {0x4015B1: ("atk", 0x70000000), 0x401655: ("mov", 0x71000000), 0x40155F: ("tmp", 0x72000000)}


class Anim:
    def __init__(self, exe):
        self.emu = EexEmu(exe)
        self.mu = self.emu.mu
        self.cs = Cs(CS_ARCH_X86, CS_MODE_32)
        for _, base in BUFFERS.values():
            self.mu.mem_map(base, 0x200000)
        self.log = []
        self.clock = 0
        self.hooks = []

    def rd(self, a, n=4):
        return int.from_bytes(self.mu.mem_read(a, n), "little")

    def wr(self, a, v, n=4):
        self.mu.mem_write(a, (v & (1 << 8 * n) - 1).to_bytes(n, "little"))

    def pops(self, va):
        """函式的 stdcall 參數位元組數：往下找第一個 ret。"""
        for ins in self.cs.disasm(bytes(self.mu.mem_read(va, 0x1000)), va):
            if ins.mnemonic == "ret":
                return int(ins.op_str, 16) if ins.op_str else 0
        return 0

    def stub(self, va, handler=None, pop=None):
        pop = self.pops(va) if pop is None else pop

        def hook(mu, addr, size, user):
            esp = mu.reg_read(UC_X86_REG_ESP)
            args = [self.rd(esp + 4 + 4 * i) for i in range(8)]
            result = handler(args) if handler else None
            if result is not None:
                if isinstance(result, tuple):
                    mu.reg_write(UC_X86_REG_EAX, result[0])
                    mu.reg_write(UC_X86_REG_EDX, result[1])
                else:
                    mu.reg_write(UC_X86_REG_EAX, result)
            mu.reg_write(UC_X86_REG_ESP, esp + 4 + pop)
            mu.reg_write(UC_X86_REG_EIP, self.rd(esp))
        self.hooks.append(self.mu.hook_add(UC_HOOK_CODE, hook, begin=va, end=va))

    def note(self, text):
        self.log.append((self.clock, text))

    def wait(self, args):
        self.clock += args[0]

    def buf(self, ptr):
        for name, base in BUFFERS.values():
            if base <= ptr < base + 0x200000:
                return f"{name}+{ptr - base:#x}"
        return f"{ptr:#x}"

    def call(self, va, ecx=0, args=()):
        esp = STACK + 0x80000
        for v in reversed(args):
            esp -= 4
            self.wr(esp, v)
        esp -= 4
        self.wr(esp, RET_MAGIC)
        self.mu.reg_write(UC_X86_REG_ESP, esp)
        self.mu.reg_write(UC_X86_REG_EBP, esp)
        self.mu.reg_write(UC_X86_REG_ECX, ecx)
        self.mu.emu_start(va, RET_MAGIC, count=3_000_000)

    def common(self):
        def buffer(name, base):
            def h(args):
                return base + self.mu.reg_read(UC_X86_REG_EAX)
            return h
        for va, (name, base) in BUFFERS.items():
            self.stub(va, buffer(name, base), pop=0)
        for va in (0x41E5DB, 0x403C54, 0x403007, 0x406991, 0x4036F9, 0x435829, 0x451913, 0x47E239, 0x47E09B):
            self.stub(va)
        self.stub(0x41E5F6, lambda a: self.note("present"))
        self.stub(0x42C075, lambda a: (0, 0))
        self.stub(0x423971, self.wait)
        self.stub(0x46D0B7, lambda a: self.note(f"sound SE{a[0]:02d}" if a[0] < 100 else f"sound SE_M_{a[0] - 100:02d}"))
        self.stub(0x43EAE4, lambda a: self.note(f"draw unit{a[2] & 0xff} normal"))
        self.stub(0x407263, lambda a: 100)
        self.stub(0x44FB73, lambda a: self.note(
            f"number unit{a[0] & 0xff} value={struct.unpack('<i', struct.pack('<I', a[1]))[0]} "
            f"color={a[2] & 0xff:#x} shadow={a[3] & 0xff:#x}"))
        # 0x451347(x, y, w, h, 翻轉來源格, 圖)
        self.stub(0x451347, lambda a: self.note(
            f"draw {a[2]}x{a[3]} {self.buf(a[5])} unit{a[4] & 0xff} at ({s(a[0])},{s(a[1])})"))
        self.stub(0x40690C, lambda a: self.note(f"tint alpha={a[2]} color={a[3]:#08x} {self.buf(a[1])}"))


def s(v):
    return v - (1 << 32) if v >= 1 << 31 else v


def unit(anim, slot, x, y, hp, face, side=0):
    base = UNITS + slot * 0x30
    anim.mu.mem_write(base, b"\0" * 0x30)
    anim.wr(base + 4, slot, 1)
    anim.wr(base + 5, side, 1)
    anim.wr(base + 6, x, 1)
    anim.wr(base + 7, y, 1)
    anim.wr(base + 0x0F, face, 1)
    anim.wr(base + 0x10, hp)


def physical(exe, damage, crit, ranged=0, kind=0, face=0):
    """0x404388：一次打擊。攻方格 0 在 (5,5)、守方格 1 在 (5,4)（守方朝南 face=2）。"""
    a = Anim(exe)
    a.common()
    a.stub(0x403D19, lambda x: (a.wr(0x500E7C, kind, 1), kind)[1], pop=0)
    a.stub(0x43FFF4, lambda x: ranged, pop=0)
    unit(a, 0, 5, 5, 100, face)
    unit(a, 1, 5, 4, 100, 2, side=2)
    a.mu.mem_write(BATTLE, b"\0" * 0x620)
    a.wr(BATTLE + 0, 0, 1)
    a.wr(BATTLE + 1, 1, 1)
    a.wr(BATTLE + 8, 0x4A0000)
    a.wr(BATTLE + 0xC, UNITS)
    a.wr(BATTLE + 0x10, 0xFF01, 2)
    a.wr(BATTLE + 0x84, damage)
    a.wr(BATTLE + 0x604, crit)
    a.call(0x404388, ecx=BATTLE)
    return a


def retreat(exe, mode):
    """0x4419b6(模式)：0 閃爍、1 下沉、2 主將。"""
    a = Anim(exe)
    a.common()
    a.stub(0x4169F4, lambda x: (240, 296), pop=0)
    a.stub(0x41ED7D, pop=0)
    a.stub(0x401D33, lambda x: a.note(f"load Unit_spc frame {x[1]}") or x[0])
    a.stub(0x4193B0, lambda x: a.note("draw unit"))
    a.stub(0x41BD67, lambda x: a.note("hide unit"))
    a.stub(0x43FCC9)
    a.stub(0x40159C, lambda x: 0x72010000, pop=0)
    a.stub(0x401C61, lambda x: a.note("fade out"))
    unit(a, 0, 5, 5, 0, 2)
    a.call(0x4419B6, ecx=UNITS, args=(mode,))
    return a


def meff(exe, game, item):
    """0x401e5d：播放 Meff 一項（不含目標反應）。格資料由真的檔頭提供。"""
    data = ls12.read_archive(os.path.join(game, "E5", "Meff.e5"))[item][4]
    a = Anim(exe)
    a.common()
    obj = 0x73000000
    a.mu.mem_map(obj, 0x100000)
    n = data[0]
    a.mu.mem_write(obj, data[:0x14])
    a.wr(obj + 4, struct.unpack_from("<I", data, 4)[0] // 50, 2)   # 0x40bd59：毫秒換成 tick
    frames = obj + 0x2000
    a.mu.mem_write(frames, data[0x14:0x14 + 0x14 * n])
    for k in range(n):
        a.wr(obj + 0x14 + 4 * k, frames + 0x14 * k)
    a.wr(obj + 0xFD0, obj + 0x8000)
    a.wr(obj + 0x2A4, 1, 1)
    a.stub(0x40178B)
    a.stub(0x40189B)
    a.stub(0x40208B, lambda x: 0)
    a.stub(0x402396, lambda x: a.note(f"frame {x[0]} image={a.mu.mem_read(frames + 0x14 * x[0], 1)[0]}"))
    a.stub(0x42C632, a.wait)
    a.stub(0x42C4E5)
    a.stub(0x42C56B, lambda x: 0)
    a.stub(0x42BF1A, lambda x: a.note(f"sound SE_M_{a.rd(obj + 0x10, 1):02d}"))
    a.stub(0x421AB6, lambda x: a.note("HIT：目標反應＋數字"))
    a.stub(0x474652)
    api = 0x74000000                      # call [SendMessageA]：換成直接回傳
    a.mu.mem_map(api, 0x1000)
    a.mu.mem_write(api, b"\xc2\x10\x00")
    a.wr(0x4862F4, api)
    a.call(0x401E5D, ecx=obj, args=(0x497AF8, 1))
    return a


def show(title, a):
    print(f"== {title}（共 {a.clock} tick = {a.clock * 50} ms）")
    for t, text in a.log:
        if text != "present":
            print(f"  t={t:3d}  {text}")


def main(argv):
    if len(argv) < 2:
        print(__doc__)
        return 1
    game = argv[1]
    exe = os.path.join(game, "Ekd5.exe")
    show("物理攻擊：命中", physical(exe, damage=30, crit=0))
    show("物理攻擊：暴擊", physical(exe, damage=60, crit=1))
    show("物理攻擊：格擋（傷害 0）", physical(exe, damage=0, crit=0))
    show("撤退：一般", retreat(exe, 0))
    show("撤退：劇本 0x31（下沉）", retreat(exe, 1))
    show("撤退：主將", retreat(exe, 2))
    show("Meff 0（灼熱）", meff(exe, game, 0))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))

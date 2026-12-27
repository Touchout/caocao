"""存檔的標準答案：在模擬器裡執行原版的存檔 0x40531A 與讀檔 0x41888D（docs/formats.md「SV.E5S」）。

檔案 API 的包裝函式（0x418F5C 開檔、0x41923C 寫、0x419184／0x419102 讀…）改成讀寫 Python 的緩衝區；畫面函式不執行。
兩種狀態：city = 原版主迴圈從新遊戲跑到 S_000 載入前（story_trace.py），battle = S_000 scene 0 跑完（含開戰初始化）。
輸出 <目錄>/：{city,battle}.sav、存檔當時的記憶體 {..}_mem.bin、讀檔前 pre_mem.bin、原版讀檔後 {..}_loaded.bin。
記憶體檔 = 連續的 (u32 位址, u32 長度, 內容)；位址 0 = 戰場佔位表（原版緩衝區 0x48B140 + 0xC80）。

用法：python3 tools/re/gen_save_vectors.py <遊戲目錄> [輸出目錄，預設 out/save_vectors]
"""
import os
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import story_trace  # noqa: E402
import trace_original as t  # noqa: E402
from unicorn import UC_HOOK_CODE  # noqa: E402
from unicorn.x86_const import UC_X86_REG_EAX, UC_X86_REG_EIP, UC_X86_REG_ESP  # noqa: E402

SAVE, LOAD = 0x40531A, 0x41888D
SCRATCH_PTR = 0x496F60          # 存讀檔用的暫存緩衝區指標
SCRATCH = t.HEAP + 0x390000
OCC_BUFFER = 0x48B140

# (位址, 長度)：存讀檔碰到的區域
REGIONS = [
    (0x49CF68, 0x2000),             # 128 × 0x40
    (0x49F1CC, 0x20),               # 標題 1
    (0x4A7B20, 250 * 0x30),         # 戰場單位表
    (0x4AC63C, 4),                  # 遊戲模式
    (0x4B0758, 0x18 + 0x2BC),       # 標題 2、遊戲狀態
    (0x4B3D08, 0x510),              # 戰場物件
    (0x492F90, 0x4200),             # 劇本 VM 物件
    (0x501000, 0x30000),
    (t.HEAP + 0x100000, 1024 * 0x48),
]


class Files:
    """攔截檔案包裝函式。同一時間只開一個檔（原版存讀檔就是這樣）。"""

    def __init__(self, emu, game):
        self.data = bytearray()
        self.pos = 0
        self.settings = open(os.path.join(game, "SV", "SV.E5S"), "rb").read()
        for addr, pops, fn in [
            (0x418F5C, 2, lambda mu, a: self._open()),
            (0x41923C, 2, self._write),
            (0x419102, 2, self._read),
            (0x419184, 3, self._read_at),
            (0x4192C5, 0, lambda mu, a: 1),
            (0x41A280, 1, lambda mu, a: self.settings[a[0]]),     # 系統檔 SV.E5S 的一個 byte
            (0x42B81B, 0, lambda mu, a: 0),                       # 訊息迴圈／進度畫面
            (0x40DDE5, 2, lambda mu, a: 0),
            (0x4189C0, 0, lambda mu, a: 0),                       # 音樂
            (0x47650F, 1, lambda mu, a: 0),
        ]:
            emu.mu.hook_add(UC_HOOK_CODE, self._stub(pops, fn), begin=addr, end=addr)
        emu.mu.mem_write(SCRATCH_PTR, struct.pack("<I", SCRATCH))

    def _stub(self, pops, fn):
        def hook(mu, addr, size, user):
            esp = mu.reg_read(UC_X86_REG_ESP)
            words = struct.unpack("<4I", mu.mem_read(esp, 16))
            mu.reg_write(UC_X86_REG_EAX, fn(mu, words[1:]))
            mu.reg_write(UC_X86_REG_ESP, esp + 4 + 4 * pops)
            mu.reg_write(UC_X86_REG_EIP, words[0])
        return hook

    def _open(self):
        self.pos = 0
        return 1

    def _write(self, mu, a):
        buf, n = a[0], a[1]
        self.data[self.pos:self.pos + n] = bytes(mu.mem_read(buf, n))
        self.pos += n
        return n

    def _read(self, mu, a):
        buf, n = a[0], a[1]
        d = bytes(self.data[self.pos:self.pos + n])
        mu.mem_write(buf, d) if d else None
        self.pos += len(d)
        return len(d)

    def _read_at(self, mu, a):
        self.pos = a[0]
        return self._read(mu, a[1:3])


def occupancy_address(mu):
    return struct.unpack("<I", mu.mem_read(OCC_BUFFER + 8, 4))[0] + 0xC80


def dump(emu, path):
    mu = emu.mu
    out = bytearray()
    for a, n in REGIONS:
        out += struct.pack("<II", a, n) + bytes(mu.mem_read(a, n))
    out += struct.pack("<II", 0, 0x640) + bytes(mu.mem_read(occupancy_address(mu), 0x640))
    open(path, "wb").write(out)


def states(game):
    exe = os.path.join(game, "Ekd5.exe")
    story = story_trace.Story(game, [int(x) - 1 for x in "2,1,2,2,1,1,1,1,1,1,1".split(",")])
    if not story.run(1):
        raise SystemExit("劇情沒有走到 S_000")
    yield "city", story.e
    d = t.Driver(exe, os.path.join(game, "RS", "S_000.eex"))
    d.run_scene(0)
    yield "battle", d.orig


def main(argv):
    game = argv[1]
    out = argv[2] if len(argv) > 2 else "out/save_vectors"
    os.makedirs(out, exist_ok=True)
    exe = os.path.join(game, "Ekd5.exe")
    fresh = None
    for name, emu in states(game):
        files = Files(emu, game)
        dump(emu, os.path.join(out, name + "_mem.bin"))
        emu.call(SAVE, 0)
        open(os.path.join(out, name + ".sav"), "wb").write(files.data)
        print(name, len(files.data), "bytes，計數", struct.unpack_from("<H", files.data, 0x30038)[0])

        # 全新的遊戲狀態讀這個檔
        e = t.Original(exe, open(os.path.join(game, "RS", "R_000.eex"), "rb").read())
        e.init_statics()
        f2 = Files(e, game)
        # trace_original 開新遊戲時跳過系統檔 0x4241A3；這裡檔案 API 有攔截，讓原版自己讀
        stub = e._stub
        e._stub = lambda addr, *a, **k: None if addr == getattr(t, "SYSTEM_FILE_SETTINGS", 0x4241A3) else stub(addr, *a, **k)
        e.init_game_data(os.path.join(game, "Data.e5"))
        f2.data = bytearray(files.data)
        if fresh is None:
            fresh = True
            dump(e, os.path.join(out, "pre_mem.bin"))
        if not e.call(LOAD, 0) & 0xFF:
            raise SystemExit("原版讀檔失敗")
        dump(e, os.path.join(out, name + "_loaded.bin"))


if __name__ == "__main__":
    main(sys.argv)

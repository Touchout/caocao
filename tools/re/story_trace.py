"""劇情串接的標準答案：用原版自己的主迴圈函式 0x4180C1 跑城內劇本（區塊流程、scene 結束、0x11 全是原版的），
在每次要載入下一個劇本（0x417EEA）時記下關卡計數、變數、旗標、武將資料等，給引擎的 StoryTest 比對。

載入劇本：攔截 0x417EEA，改成呼叫原版 0x40FE3D(檔案內容)；之後 0x41811F 自己呼叫 0x40FFD0 等。
畫面函式（對話框、選擇框、背景、城內人物…）攔截掉不執行。選擇框依 ANSWERS 回答（從 0 起的選項），用完一律選第一個。

用法：python3 tools/re/story_trace.py <遊戲目錄> [輸出，預設 out/story_vectors.json] [停在哪個計數，預設 1（S_000）] [選擇，逗號分隔]
"""
import json
import os
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import trace_original as t  # noqa: E402
from eexemu import STACK  # noqa: E402
from unicorn import UC_HOOK_CODE, UcError  # noqa: E402
from unicorn.x86_const import UC_X86_REG_EAX, UC_X86_REG_ECX, UC_X86_REG_EIP, UC_X86_REG_ESP  # noqa: E402

LOAD_SCRIPT = 0x417EEA
VM_LOAD = 0x40FE3D
STAGE = 0x4B0776
BUFFER = 0x50000000
MOD_CALL = 0x47D8C8     # 0x72 信息传送 的 call [eax*4+0x47D8DF]（MOD 函式庫，引擎還沒移植，兩邊都不執行）

# 比對的區域（名稱, 位址, 長度）。StoryTest 照名稱、位址逐 byte 比。
REGIONS = [
    ("整數變數", 0x502000, 0x4000),
    ("指標變數", 0x506000, 0x780),
    ("旗標", t.FLAGS, 0x2000),
    ("武將資料", t.HEAP + 0x100000, 1024 * 0x48),
    ("頭像表、R 形象表", 0x50F000, 0x1000),
    ("入隊名單", 0x501800, 1 + 6 * 0x67),
    ("倉庫", 0x4B0783, 600),
    ("出陣名單與上限", 0x4B09DB, 0x59),
]


class Story:
    def __init__(self, game, answers):
        self.game = game
        exe = os.path.join(game, "Ekd5.exe")
        e = self.e = t.Original(exe, open(os.path.join(game, "RS", "R_000.eex"), "rb").read())
        e.init_statics()
        e.init_game_data(os.path.join(game, "Data.e5"))
        e.answers = list(answers)
        mu = e.mu
        mu.mem_map(BUFFER, 0x100000)
        e._stub(0x417D9A, 3, lambda a: None)          # 0x18 事件名稱畫在標題列上
        e._stub(0x4144EF, 4, lambda a: None)          # 0x3D 获得物品（城內）：引擎還沒移植，兩邊都不做
        e._stub(0x402EDB, 6, lambda a: None)          # 畫面清除
        mu.hook_add(UC_HOOK_CODE, self._skip_mod, begin=MOD_CALL, end=MOD_CALL)
        mu.hook_add(UC_HOOK_CODE, self._load, begin=LOAD_SCRIPT, end=LOAD_SCRIPT)
        self.loads = []

    def counter(self):
        return struct.unpack("<H", self.e.mu.mem_read(STAGE, 2))[0]

    def name(self, c):
        return "%s_%03d" % ("S" if c % 2 else "R", c // 2)

    def snapshot(self):
        c = self.counter()
        return {"counter": c, "name": self.name(c), "choices": list(self.e.chosen),
                "regions": {n: bytes(self.e.mu.mem_read(a, size)).hex() for n, a, size in REGIONS}}

    def _skip_mod(self, mu, addr, size, user):
        """0x72 的函式庫呼叫不執行（參數照樣讀完）：丟掉已經 push 的字串指標。"""
        mu.reg_write(UC_X86_REG_ESP, mu.reg_read(UC_X86_REG_ESP) + 4)
        mu.reg_write(UC_X86_REG_EIP, MOD_CALL + 7)

    def _load(self, mu, addr, size, user):
        """0x417EEA → 原版 0x40FE3D(buf, size)（ecx = VM），返回位址不變。"""
        self.loads.append(self.snapshot())
        data = open(os.path.join(self.game, "RS", self.name(self.counter()) + ".eex"), "rb").read()
        mu.mem_write(BUFFER, data)
        mu.mem_write(t.VM + 0x20, struct.pack("<I", 0))  # 不要 free 舊緩衝區
        esp = mu.reg_read(UC_X86_REG_ESP)
        ret = bytes(mu.mem_read(esp, 4))
        mu.mem_write(esp - 8, ret + struct.pack("<II", BUFFER, len(data)))
        mu.reg_write(UC_X86_REG_ESP, esp - 8)
        mu.reg_write(UC_X86_REG_ECX, t.VM)
        mu.reg_write(UC_X86_REG_EIP, VM_LOAD)

    def method(self, va, *args):
        self.e.mu.reg_write(UC_X86_REG_ECX, t.VM)
        return self.e.call(va, *args)

    def run(self, stop, limit=20000):
        # 開新遊戲：載入計數 0 的劇本，VM 歸零
        self.method(LOAD_SCRIPT)
        self.method(0x40FFD0)
        for i in range(limit):
            if self.counter() == stop and len(self.loads) > 1:
                return True
            try:
                self.method(0x4180C1)
            except (UcError, RuntimeError) as ex:
                print("出錯", ex, self.e.call_stack(), file=sys.stderr)
                return False
        print("沒有走到，計數", self.counter(), "scene", struct.unpack("<I", self.e.mu.mem_read(t.VM + 4, 4))[0], file=sys.stderr)
        return False


def main(argv):
    game = argv[1]
    out = argv[2] if len(argv) > 2 else "out/story_vectors.json"
    stop = int(argv[3]) if len(argv) > 3 else 1
    answers = [int(x) - 1 for x in argv[4].split(",")] if len(argv) > 4 and argv[4] else []
    s = Story(game, answers)
    ok = s.run(stop)
    for ev, a in zip([x for x in s.e.events if "options" in x], s.e.chosen):
        print("  選擇:", ev["options"].replace("\n", " / "), "→", a, file=sys.stderr)
    print("載入順序:", [x["name"] for x in s.loads], "完成" if ok else "沒完成", file=sys.stderr)
    os.makedirs(os.path.dirname(out) or ".", exist_ok=True)
    json.dump({"loads": s.loads, "regions": [[n, a, size] for n, a, size in REGIONS]}, open(out, "w"))


if __name__ == "__main__":
    main(sys.argv)

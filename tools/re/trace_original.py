"""原版劇本執行軌跡（docs/methodology.md 方法 2）。

用 Unicorn 執行原版 Ekd5.exe 的劇本指令處理函式，記錄每條指令造成的「邏輯事件」：
  display  呼叫 0x42D5B0（彈出訊息／對話框）的文字
  guide    寫進歷史情報緩衝區（0x509000 起，長度在 0x508994）的條目
  var      整數變數（0x502000 起）、指標變數（0x506000 起）的變化
  flag     旗標（VM 物件 0x492F90 + 0x38 起的位元陣列）的變化
  test     條件指令的結果

跟 tools/re/eexemu.py 不同：這裡用**真實的** VM 物件位址，記憶體狀態跨指令保留，跟原版一樣一路執行下去。
區塊流程（section 條件、opcode 0/1、else）由這裡的 Python 驅動，規則同引擎 ScriptVM（docs/script.md）；
原版負責區塊流程的上層迴圈還沒找到，這是目前的已知限制。

用法：python3 tools/re/trace_original.py <Ekd5.exe> <S_nnn.eex> <scene> [輸出.jsonl] [出陣武將，逗號分隔，預設 0]
出陣（出戰名單）是玩家輸入，兩邊要給一樣的（引擎 :desktop:trace 的第 4 個參數）。
選擇題一律答 1（是／第一個選項），跟引擎端的軌跡輸出一致。
"""
import json
import os
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from eexemu import RET_MAGIC, SCRIPT, STACK, EexEmu  # noqa: E402
from unicorn import UC_HOOK_CODE, UcError  # noqa: E402
from unicorn.x86_const import UC_X86_REG_EAX, UC_X86_REG_EBP, UC_X86_REG_ECX, UC_X86_REG_EIP, UC_X86_REG_ESP  # noqa: E402

VM = 0x492F90
FLAGS = VM + 0x38
INT_VARS = 0x502000
PTR_VARS = 0x506000
GUIDE = 0x509000
GUIDE_LEN = 0x508994
DISPLAY = 0x42D5B0          # 顯示訊息／對話框（stdcall，3 個參數：文字, 說話者, 樣式）
BATTLE_TALK = 0x45965D      # 戰場上的對話（stdcall，2 個參數：文字, 說話者）；0x14 在戰場模式且說話者確定時用這個
MESSAGE = 0x42F699          # 訊息視窗（cdecl：種類, 文字）；0x69 旁白用種類 2
CHOICE_MENU = 0x42DE7D      # 選擇框（stdcall，3 個參數：選項, 說話者, ?），回傳選到第幾個（從 0 起）
VICTORY = 0x44BE80          # 顯示勝利條件（thiscall ecx = 0x4B3D08，1 個參數：文字）
SORTIE_MENU = 0x45E6B3      # 出陣選擇畫面（stdcall，3 個參數），回傳選好的武將資料指標陣列（0 結尾）
ROSTER = 0x48B350           # 我軍出戰名單（u16 × 最多 20，0xFFFF 結尾）
BATTLE_LOOP = 0x44B328      # 0x5A 战场操作开始：進入戰場主迴圈（玩家操作），模擬器裡不執行
LOAD_ENTRY = 0x41B533       # 讀 Data.e5 某一項到緩衝區（stdcall：檔名, 項目, 目的位址），成功回傳 1
LOAD_STAR = 0x451313        # 讀 Star.e5（6.6 的道具 104 起）
LOAD_ALL_DATA = 0x41B639    # 載入全部 Data.e5（武將、道具、兵種、地形、第 2 項、策略）
STATE_RESET = 0x42BAF8      # 標題畫面載完資料後清遊戲狀態區塊（thiscall ecx = 0x4B0770：倉庫填 FF、出陣名單…）
STATE_BLOCK = 0x4B0770
SYSTEM_FILE_SETTINGS = 0x4241A3  # 上面的函式裡從系統檔 SV.E5S 讀設定（模擬器沒有檔案，跳過）
CHARS_PTR = 0x4CEA00        # 武將執行期資料陣列的指標（1024 × 0x48）
ITEMS2_PTR = 0x4CEA04       # Data.e5 第 2 項載入後的陣列指標（127 × 0x28）
LOAD_BUF_PTR = 0x496F60     # 讀檔用的緩衝區指標
UNITS = 0x4A7B20            # 戰場單位表（250 × 0x30，[0] = 武將編號，空格 0xFFFF）
UNIT_SIZE = 0x30
UNIT_SLOTS = 250
TEMP_BUF = 0x48B100         # 暫存緩衝區物件（BUF_OBJS 的第 4 個）
BATTLE_INIT = 0x44D2CA      # 開戰初始化（thiscall ecx = 戰場物件 0x4B3D08）：載地圖、從配置表建戰場單位
BATTLE_OBJ = 0x4B3D08
GAME_MODE = 0x4AC63C        # 遊戲狀態（byte）：1 城內劇本、3 戰場…（0x27 背景显示 經 0x428346 設定）
LOAD_HEXZ_RET = 0x44C217    # 0x44C1C2 載入地圖時呼叫讀檔 0x41FC89 的返回位址
READ_ENTRY = 0x41FC89       # 讀 LS12 封包某一項（thiscall ecx = 檔案物件；stdcall：項目, 目的）
# 開戰初始化裡的畫面函式：不執行，直接回傳 0（位址, stdcall 彈掉的 bytes）
SCREEN_STUBS = [
    (0x4789D6, 0x14),   # 讀圖檔並解碼（單位圖、介面圖）
    (0x40E770, 0x10),   # 圖片解碼（調色盤轉換）
    (0x402EDB, 0x18),   # 畫面清除
    (0x45218F, 0x10),   # 畫地圖格
    (0x420BAE, 0x00),   # 開執行緒載入地圖 JPG（MAP\M%03d.Jpg）
    (0x4318E5, 0x0C),   # 讀圖檔並解碼（0x40BCD2 的圖片載入）
    (0x40690C, 0x18),   # 逐像素混色（撤退淡出等效果）
    (0x41381B, 0x00),   # 地圖 JPG 解碼成畫面（0x407D08 載入地圖之後）
]
ALLOC_BUFFERS = 0x42B88B    # 配置 9 個緩衝區物件（0x48B0C0 起，見 init_buffers）
VM_VTABLE = 0x486610        # 劇本 VM 的虛擬函式表
VM_RESULT_SIZES = 0x4865F0  # 劇本 VM 結果欄位的大小表（8 格）
HEAP = 0x40000000           # 模擬器裡自己配置的區域（取代原版 new 出來的陣列）
TABLE_VA = 0x410A38         # 指令跳轉表，索引 = opcode − 2

# 參數表（引擎用的同一份）
SIG_PATH = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "engine", "core", "src", "main",
                        "resources", "ccz", "eex", "signatures.txt")
TESTS = {0x04, 0x05, 0x07, 0x13, 0x25, 0x26, 0x2D, 0x2E, 0x36, 0x37, 0x3C, 0x3F, 0x40, 0x41, 0x42, 0x43,
         0x54, 0x5E, 0x6E, 0x73, 0x79, 0x7B}


def load_signatures():
    sigs = {}
    for line in open(SIG_PATH, encoding="utf-8"):
        if line.startswith("#") or not line.strip():
            continue
        k, v = line.split(":", 1)
        v = v.strip()
        sigs[int(k, 16)] = None if v == "VAR" else [int(t, 16) for t in v.split()] if v else []
    return sigs


class Original(EexEmu):
    def __init__(self, exe, script, budget=None):
        # 每條指令的預算；0x32 走 AI 執行器時可能要很多（環境變數 TRACE_BUDGET 可調）
        budget = budget or int(os.environ.get("TRACE_BUDGET", 200_000_000))
        super().__init__(exe, budget=budget)
        self.data = script
        self.reads = []  # eexemu 的讀參數 hook 會寫這裡（看的是假 VM，這裡不用）
        self.load_script(script)
        self.events = []
        self.mu.hook_add(UC_HOOK_CODE, self._on_display, begin=DISPLAY, end=DISPLAY)
        self.mu.hook_add(UC_HOOK_CODE, self._on_battle_talk, begin=BATTLE_TALK, end=BATTLE_TALK)
        self._stub(MESSAGE, 0, lambda a: {"display": self.cstr(a[1]), "kind": a[0]})
        # 選擇框依 answers（從 0 起）回答，用完一律選第一個（引擎軌跡也答 1）；chosen 記下答過的（從 1 起）
        self.answers, self.chosen = [], []
        self.pick_no = False
        self._stub(CHOICE_MENU, 3, lambda a: {"choice": a[1], "options": self.cstr(a[0], 200)}, ret=self._choose)
        self._stub(VICTORY, 1, lambda a: {"display": self.cstr(a[0]), "victory": True})
        self._stub(BATTLE_LOOP, 1, lambda a: {"battle_start": True})
        self.sortie = [0]
        self.mu.hook_add(UC_HOOK_CODE, self._on_sortie, begin=SORTIE_MENU, end=SORTIE_MENU)

    def _choose(self):
        if self.answers:
            a = self.answers.pop(0)
        else:
            # 劇情串接（story_trace）：R_001 戰後的「進入夢幻關卡／外傳／不用」選不用，跟 StoryTest 一樣
            lines = self.events[-1]["options"].split("\n") if self.pick_no else []
            a = next((i for i, x in enumerate(lines) if "不用" in x), 0)
        self.chosen.append(a + 1)
        return a

    def init_game_data(self, data_e5_path):
        """照原版開新遊戲時的方式載入 Data.e5：陣列放在 HEAP，攔截讀檔函式直接給資料，再執行原版的載入函式。"""
        import ls12_reader
        self.data_entries = ls12_reader.entries(data_e5_path)
        mu = self.mu
        mu.mem_map(HEAP, 0x400000)
        buf, chars, items2 = HEAP, HEAP + 0x100000, HEAP + 0x200000
        mu.mem_write(LOAD_BUF_PTR, struct.pack("<I", buf))
        mu.mem_write(CHARS_PTR, struct.pack("<I", chars))
        mu.mem_write(ITEMS2_PTR, struct.pack("<I", items2))
        self.init_buffers()
        self.init_vm()
        self.mu.hook_add(UC_HOOK_CODE, self._on_load_entry, begin=LOAD_ENTRY, end=LOAD_ENTRY)
        self.star = open(os.path.join(os.path.dirname(data_e5_path), "Star.e5"), "rb").read()
        self.mu.hook_add(UC_HOOK_CODE, self._on_load_star, begin=LOAD_STAR, end=LOAD_STAR)
        ok = self.call(LOAD_ALL_DATA)
        self._stub(SYSTEM_FILE_SETTINGS, 0, lambda a: None)
        mu.reg_write(UC_X86_REG_ECX, STATE_BLOCK)
        self.call(STATE_RESET)
        return ok

    def init_battle_hooks(self, hexzmap_path):
        """開戰初始化需要的攔截：地圖檔 Hexzmap.e5 直接給內容、畫面函式不執行。"""
        import ls12_reader
        self.hexz = ls12_reader.entries(hexzmap_path)
        self.mu.hook_add(UC_HOOK_CODE, self._on_read_entry, begin=READ_ENTRY, end=READ_ENTRY)
        for addr, pops in SCREEN_STUBS:
            self._stub(addr, pops // 4, lambda a: None)

    def _on_read_entry(self, mu, addr, size, user):
        esp = mu.reg_read(UC_X86_REG_ESP)
        ret, index, dest = struct.unpack("<III", mu.mem_read(esp, 12))
        if ret != LOAD_HEXZ_RET:
            raise RuntimeError(f"讀檔 0x41FC89 從 {ret:#x} 呼叫，還沒有攔截")
        mu.mem_write(dest, self.hexz[index])
        mu.reg_write(UC_X86_REG_ESP, esp + 12)
        mu.reg_write(UC_X86_REG_EIP, ret)

    def battle_init(self):
        """原版進入戰場狀態時的初始化 0x44D2CA（0x44F058 → 新戰場）。"""
        mu = self.mu
        esp = STACK + 0x80000 - 4
        mu.mem_write(esp, struct.pack("<I", RET_MAGIC))
        mu.reg_write(UC_X86_REG_ESP, esp)
        mu.reg_write(UC_X86_REG_EBP, esp + 0x100)
        mu.reg_write(UC_X86_REG_ECX, BATTLE_OBJ)
        try:
            mu.emu_start(BATTLE_INIT, RET_MAGIC, count=50_000_000)
        except UcError as e:
            raise RuntimeError(f"開戰初始化出錯 {e}，呼叫鏈 {self.call_stack()}") from e
        if mu.reg_read(UC_X86_REG_EIP) != RET_MAGIC:
            raise RuntimeError(f"開戰初始化沒有跑完，呼叫鏈 {self.call_stack()}")

    def init_vm(self):
        """劇本 VM 物件 0x492F90 的虛擬函式表（0x486610）和結果欄位（VM+0x18 個數、+0x1C 指標陣列；原版載入劇本時
        0x417E84 → 0x40FD4C 用 new 配置，大小表 0x4865F0 = 4,4,8,0xC,4,4,4,0）。欄位 5 = 勝利、6 = 敗北（0x42/0x43）。
        模擬器沒跑建構函式和 new，放在 HEAP + 0x3F0000，內容 0。"""
        mu = self.mu
        mu.mem_write(VM, struct.pack("<I", VM_VTABLE))
        table = HEAP + 0x3F0000
        sizes = struct.unpack("<8I", mu.mem_read(VM_RESULT_SIZES, 32))
        ptrs = [table + 0x100 + 0x10 * i for i in range(len(sizes))]
        mu.mem_write(table, struct.pack("<8I", *ptrs) + b"\0" * 0x180)
        mu.mem_write(VM + 0x18, struct.pack("<II", len(sizes), table))
        self.vm_results = ptrs

    def init_buffers(self):
        """原版啟動時配置 9 個緩衝區物件（0x42B88B：0x48B0C0 + 0x10·i，大小表 0x42B908，GlobalAlloc）。
        物件：[0] 型別 1 = 記憶體、+4 大小、+8 / +0xC 起點；0x47FA40(偏移) 回傳 起點 + min(偏移, 大小)。
        例：0x48B100 暫存（0x40159C），0x48B140 戰場（地形 +0x640、佔位 +0xC80，0x40167E／0x401669）。
        開戰（0x44D2CA）會整組釋放再重新配置。"""
        self.call(ALLOC_BUFFERS)

    def _on_load_star(self, mu, addr, size, user):
        # 0x451313：用 Windows 檔案 API 把 Star.e5 開頭最多 0x27D8 bytes 讀到 ecx（道具 104 起）。模擬器沒有檔案 API，直接給
        dest = mu.reg_read(UC_X86_REG_ECX)
        mu.mem_write(dest, self.star[:0x27D8])
        esp = mu.reg_read(UC_X86_REG_ESP)
        ret = struct.unpack("<I", mu.mem_read(esp, 4))[0]
        mu.reg_write(UC_X86_REG_ESP, esp + 4)
        mu.reg_write(UC_X86_REG_EIP, ret)

    def init_statics(self):
        """程式啟動時的靜態建構：戰場單位表 250 格的 [0] = 0xFFFF（0x408E69 → 建構函式 0x4012AF）。"""
        for slot in range(UNIT_SLOTS):
            self.mu.mem_write(UNITS + UNIT_SIZE * slot, struct.pack("<I", 0xFFFF))

    def _on_load_entry(self, mu, addr, size, user):
        esp = mu.reg_read(UC_X86_REG_ESP)
        ret, name, index, dest = struct.unpack("<IIII", mu.mem_read(esp, 16))
        data = self.data_entries[index]
        mu.mem_write(dest, data)
        mu.reg_write(UC_X86_REG_EAX, 1)
        mu.reg_write(UC_X86_REG_ESP, esp + 4 + 12)
        mu.reg_write(UC_X86_REG_EIP, ret)

    def call(self, va, *args, count=50_000_000):
        """呼叫原版函式（cdecl／stdcall 都可以；回傳 eax）。"""
        mu = self.mu
        esp = STACK + 0x80000
        for a in reversed(args):
            esp -= 4
            mu.mem_write(esp, struct.pack("<I", a))
        esp -= 4
        mu.mem_write(esp, struct.pack("<I", RET_MAGIC))
        mu.reg_write(UC_X86_REG_ESP, esp)
        mu.reg_write(UC_X86_REG_EBP, esp + 0x100)
        mu.emu_start(va, RET_MAGIC, count=count)
        if mu.reg_read(UC_X86_REG_EIP) != RET_MAGIC:
            raise RuntimeError(f"{va:#x} 沒有跑完，停在 {mu.reg_read(UC_X86_REG_EIP):#x}")
        return mu.reg_read(UC_X86_REG_EAX)

    def character(self, n):
        """武將 n 的執行期資料（0x48 bytes）。"""
        base = struct.unpack("<I", self.mu.mem_read(CHARS_PTR, 4))[0]
        return bytes(self.mu.mem_read(base + 0x48 * n, 0x48))

    def _on_display(self, mu, addr, size, user):
        esp = mu.reg_read(UC_X86_REG_ESP)
        ret, text, a2, a3 = struct.unpack("<IIII", mu.mem_read(esp, 16))
        self.events.append({"display": self.cstr(text), "arg2": a2 if a2 < 0x80000000 else a2 - (1 << 32), "style": a3})
        mu.reg_write(UC_X86_REG_EAX, 0)
        mu.reg_write(UC_X86_REG_ESP, esp + 4 + 12)
        mu.reg_write(UC_X86_REG_EIP, ret)

    def set_roster(self, chars):
        """出陣是玩家輸入：出陣選擇畫面一律回傳這些武將，名單也先寫好（沒有 0x4A 的關卡沿用上一場名單）。"""
        self.sortie = list(chars)
        data = b"".join(struct.pack("<H", c) for c in self.sortie) + b"\xff\xff"
        self.mu.mem_write(ROSTER, data)

    def _on_sortie(self, mu, addr, size, user):
        esp = mu.reg_read(UC_X86_REG_ESP)
        ret = struct.unpack("<I", mu.mem_read(esp, 4))[0]
        base = struct.unpack("<I", mu.mem_read(CHARS_PTR, 4))[0]
        lst = HEAP + 0x380000
        mu.mem_write(lst, b"".join(struct.pack("<I", base + 0x48 * c) for c in self.sortie) + b"\0" * 4)
        self.events.append({"sortie": self.sortie})
        mu.reg_write(UC_X86_REG_EAX, lst)
        mu.reg_write(UC_X86_REG_ESP, esp + 4 + 12)
        mu.reg_write(UC_X86_REG_EIP, ret)

    def _stub(self, addr, pops, record, ret=0):
        """攔截函式：記錄 record(參數) 回傳的事件，不執行原函式，直接回傳 ret（pops = stdcall 要彈掉的參數個數）。"""
        def hook(mu, a, size, user):
            esp = mu.reg_read(UC_X86_REG_ESP)
            words = struct.unpack("<5I", mu.mem_read(esp, 20))
            ev = record(words[1:])
            if ev is not None:
                self.events.append(ev)
            mu.reg_write(UC_X86_REG_EAX, ret() if callable(ret) else ret)
            mu.reg_write(UC_X86_REG_ESP, esp + 4 + 4 * pops)
            mu.reg_write(UC_X86_REG_EIP, words[0])
        self.mu.hook_add(UC_HOOK_CODE, hook, begin=addr, end=addr)

    def _on_battle_talk(self, mu, addr, size, user):
        esp = mu.reg_read(UC_X86_REG_ESP)
        ret, text, speaker = struct.unpack("<III", mu.mem_read(esp, 12))
        self.events.append({"display": self.cstr(text), "arg2": speaker, "battle": True})
        mu.reg_write(UC_X86_REG_EAX, 0)
        mu.reg_write(UC_X86_REG_ESP, esp + 4 + 8)
        mu.reg_write(UC_X86_REG_EIP, ret)

    def cstr(self, addr, limit=4096):
        b = bytes(self.mu.mem_read(addr, limit))
        return b[:b.index(0)].decode("gbk", "replace") if 0 in b else b.decode("gbk", "replace")

    def snap(self):
        mu = self.mu
        return {
            "int": bytes(mu.mem_read(INT_VARS, 0x4000)),
            "ptr": bytes(mu.mem_read(PTR_VARS, 0x1000)),
            "flag": bytes(mu.mem_read(FLAGS, 0x2000)),
            "glen": struct.unpack("<I", mu.mem_read(GUIDE_LEN, 4))[0],
            "mem": [bytes(mu.mem_read(a, n)) for a, n in MEM_REGIONS],
        }

    def exec_op(self, op, pos):
        """在真實 VM 物件上執行一條指令（記憶體不還原）。回傳 (下一個位置, 回傳值, 完成與否)。"""
        mu = self.mu
        mu.mem_write(VM + 0xC, struct.pack("<I", SCRIPT + pos + 2))
        mu.mem_write(VM + 0x2E, bytes([op]))
        handler = struct.unpack("<I", mu.mem_read(TABLE_VA + 4 * (op - 2), 4))[0]
        esp = STACK + 0x80000
        esp -= 4
        mu.mem_write(esp, struct.pack("<I", VM))
        esp -= 4
        mu.mem_write(esp, struct.pack("<I", RET_MAGIC))
        mu.reg_write(UC_X86_REG_ESP, esp)
        mu.reg_write(UC_X86_REG_EBP, esp + 0x100)
        mu.reg_write(UC_X86_REG_ECX, VM)
        ok = False
        try:
            mu.emu_start(handler, RET_MAGIC, count=self.budget)
            ok = mu.reg_read(UC_X86_REG_EIP) == RET_MAGIC
        except UcError:
            pass
        end = struct.unpack("<I", mu.mem_read(VM + 0xC, 4))[0] - SCRIPT
        self.stall = None if ok else self.call_stack()
        return end, mu.reg_read(UC_X86_REG_EAX), ok

    def call_stack(self):
        """沒跑完時的位置：目前 eip 和堆疊上看起來像返回位址的值（call 的下一條），給除錯用。"""
        mu = self.mu
        esp = mu.reg_read(UC_X86_REG_ESP)
        out = [f"{mu.reg_read(UC_X86_REG_EIP):#x}"]
        for v in struct.unpack("<256I", mu.mem_read(esp, 1024)):
            if 0x401000 <= v < 0x486000 and mu.mem_read(v - 5, 1)[0] == 0xE8:
                out.append(f"{v - 5:#x}")
        return out[:12]


# 逐 byte 比對的記憶體區域（引擎 Trace.kt 用同一份清單）
MEM_REGIONS = [
    (0x492F90 + 0x2044, 250 * 16),   # 出場配置表
    (0x500AD4, 2),                   # 0x46/0x47 執行次數
    (ROSTER, 42),                    # 出戰名單
    (HEAP + 0x100000, 1024 * 0x48),  # 武將資料
    (0x4A7B20, 250 * 0x30),          # 戰場單位表
    (0x508400, 0x66 * 14),           # 能力修正紀錄
    (0x50F000, 0x1000),              # 頭像表、R 形象表
]


def diff(before, after):
    out = []
    for (base, n), b, a in zip(MEM_REGIONS, before["mem"], after["mem"]):
        for i in range(n):
            if b[i] != a[i]:
                out.append({"mem": base + i, "value": a[i]})
    for i in range(0, len(before["int"]), 4):
        if before["int"][i:i + 4] != after["int"][i:i + 4]:
            out.append({"var": i // 4, "value": struct.unpack_from("<I", after["int"], i)[0]})
    for i in range(0, len(before["ptr"]), 4):
        if before["ptr"][i:i + 4] != after["ptr"][i:i + 4]:
            out.append({"ptr": i // 4, "value": struct.unpack_from("<I", after["ptr"], i)[0]})
    for i in range(len(before["flag"])):
        x = before["flag"][i] ^ after["flag"][i]
        for bit in range(8):
            if x & (0x80 >> bit):
                out.append({"flag": i * 8 + bit, "value": (after["flag"][i] >> (7 - bit)) & 1})
    return out


class Driver:
    """區塊流程（同 ScriptVM），逐條呼叫原版處理函式。"""

    def __init__(self, exe, script_path, roster=(0,)):
        self.data = open(script_path, "rb").read()
        self.orig = Original(exe, self.data)
        self.orig.init_statics()
        self.orig.init_game_data(os.path.join(os.path.dirname(exe), "Data.e5"))
        self.orig.set_roster(roster)
        self.orig.init_battle_hooks(os.path.join(os.path.dirname(exe), "Hexzmap.e5"))
        self.sigs = load_signatures()
        self.trace = []

    def u16(self, p):
        return struct.unpack_from("<H", self.data, p)[0]

    def instr_len(self, pos):
        """指令長度（用參數表解碼；0x05 依數量）。"""
        op = self.u16(pos)
        p = pos + 2

        def read(t):
            nonlocal p
            tt = self.u16(p)
            if tt != t:
                raise ValueError(f"{pos:#x} op {op:#x} 參數型別 {tt:#x} != {t:#x}")
            if t == 4:
                p += 6
            elif t == 5:
                z = self.data.index(b"\0", p + 2)
                p = z + 1
            else:
                p += 4
            return struct.unpack_from("<H", self.data, p - 2)[0] if t not in (4, 5) else None

        if op == 0x05:
            for _ in range(2):
                n = self.u16(p + 2)
                read(0x35)
                p += 2 * n
        else:
            for t in self.sigs[op]:
                read(t)
        return p

    def sections(self, scene):
        first = struct.unpack_from("<I", self.data, 0x0A)[0]
        offsets = [struct.unpack_from("<I", self.data, q)[0] for q in range(0x0A, first, 4)]
        off = offsets[scene]
        p = off + 2
        out = []
        for _ in range(self.u16(off)):
            n = self.u16(p)
            out.append((p + 2, p + 2 + n))
            p += 2 + n
        return out

    def run_instr(self, pos):
        op = self.u16(pos)
        before = self.orig.snap()
        self.orig.events = []
        mode = self.orig.mu.mem_read(GAME_MODE, 1)[0]
        end, ret, ok = self.orig.exec_op(op, pos)
        battle = op == 0x27 and mode != 3 and self.orig.mu.mem_read(GAME_MODE, 1)[0] == 3
        if battle:
            # 原版：0x27 設定戰場狀態後劇本暫停，主迴圈 0x42C228 進入戰場 0x44F058 → 0x44D2CA，之後才繼續執行劇本
            self.orig.battle_init()
        after = self.orig.snap()
        rec = {"pos": pos, "op": op, "ret": ret & 0xFFFFFFFF, "ok": ok}
        if not ok:
            rec["stall"] = self.orig.stall
        if battle:
            rec["battle_init"] = True
        if self.orig.events:
            rec["display"] = self.orig.events
        changes = diff(before, after)
        if after["glen"] != before["glen"]:
            raw = bytes(self.orig.mu.mem_read(GUIDE + before["glen"], after["glen"] - before["glen"]))
            rec["guide"] = {"mode": raw[1] if len(raw) > 1 else None, "text": raw[2:].split(b"\0")[0].decode("gbk", "replace")}
        if changes:
            rec["writes"] = changes
        self.trace.append(rec)
        expect = self.instr_len(pos)
        if op != 0x76 and ok and end != expect:
            rec["warn"] = f"結束位置 {end:#x} != {expect:#x}"
        return rec, (end if op == 0x76 else expect)

    def run_scene(self, scene, limit=200000):
        for start, end in self.sections(scene):
            self.run_block(start, end, limit)

    def run_block(self, start, end, limit):
        stack = [[start, end, True, True]]   # [起點, 結束, cond, lastSub]
        pc = start
        while stack and len(self.trace) < limit:
            top = stack[-1]
            if pc >= top[1]:
                stack.pop()
                continue
            op = self.u16(pc)
            if op == 0:
                if pc + 2 >= top[1]:
                    pc += 2
                    stack.pop()
                    continue
                n = self.u16(pc + 2)
                body = pc + 4
                if top[2]:
                    stack.append([body, body + n, True, True])
                    pc = body
                else:
                    pc = body + n
                top[2] = True
            elif op == 1:
                head = pc + 2
                hop = self.u16(head)
                after = self.instr_len(head)
                if hop == 0x03:
                    c = not top[3]
                elif hop in TESTS:
                    rec, _ = self.run_instr(head)
                    c = rec["ret"] & 0xFF != 0
                else:
                    self.run_instr(head)
                    c = True
                top[3] = c
                n = self.u16(after)
                body = after + 2
                if c:
                    stack.append([body, body + n, True, True])
                    pc = body
                else:
                    pc = body + n
            else:
                rec, nxt = self.run_instr(pc)
                if op in TESTS:
                    top[2] = top[2] and (rec["ret"] & 0xFF != 0)
                if op == 0x0C:
                    return
                if op == 0x0D:
                    stack.clear()
                    return
                pc = nxt


def main(argv):
    exe, script, scene = argv[1], argv[2], int(argv[3])
    out = argv[4] if len(argv) > 4 else None
    roster = [int(x) for x in argv[5].split(",")] if len(argv) > 5 else [0]
    d = Driver(exe, script, roster)
    d.run_scene(scene)
    lines = [json.dumps(r, ensure_ascii=False) for r in d.trace]
    if out:
        with open(out, "w", encoding="utf-8") as f:
            f.write("\n".join(lines) + "\n")
    else:
        print("\n".join(lines))
    print(f"{len(d.trace)} 條指令", file=sys.stderr)


if __name__ == "__main__":
    sys.exit(main(sys.argv))

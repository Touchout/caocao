"""劇本切換行為的實測（docs/script.md「劇情流程」）：用原版 0x40FE3D 載入合成劇本，呼叫 0x4180C1，
看劇本跑完、0x11 剧本跳转、0x0D 结束Scene 後的 scene 與關卡計數 word [0x4B0776]。
用法：python3 tools/re/story_flow.py [遊戲目錄，預設 game/ccz66]
"""
import os
import struct
import sys
ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
GAME = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, 'game', 'ccz66')
from trace_original import *
from unicorn.x86_const import *
exe = os.path.join(GAME, 'Ekd5.exe')
real=open(os.path.join(GAME, 'RS', 'R_007.eex'), 'rb').read()
def script(scenes):
    hdr=real[:10]
    n=len(scenes); off=10+4*n; offs=[]; blobs=b''
    for secs in scenes:
        offs.append(off+len(blobs))
        b=struct.pack('<H',len(secs))
        for body in secs:
            s=struct.pack('<HH',2,5)+b'\0'+struct.pack('<HH',0,len(body)+2)+body+struct.pack('<H',0)
            b+=struct.pack('<H',len(s))+s
        blobs+=b
    return hdr+b''.join(struct.pack('<I',o) for o in offs)+blobs
def op(o,*p): return struct.pack('<H',o)+b''.join(struct.pack('<HH',t,v) for t,v in p)
def run(name,scenes,stage=0):
    d=script(scenes) if isinstance(scenes,list) else scenes
    e=Original(exe,d); e.init_game_data(os.path.join(GAME, 'Data.e5')); mu=e.mu
    mu.mem_write(0x4B0776,struct.pack('<H',stage))
    log=[]
    def load(mu,a,s,u):
        log.append(struct.unpack('<H',mu.mem_read(0x4B0776,2))[0])
        mu.mem_write(VM+0x28,b"\x01\0\0\0")
        esp=mu.reg_read(UC_X86_REG_ESP); ret=struct.unpack('<I',mu.mem_read(esp,4))[0]
        mu.reg_write(UC_X86_REG_EAX,1); mu.reg_write(UC_X86_REG_ESP,esp+4); mu.reg_write(UC_X86_REG_EIP,ret)
    mu.hook_add(UC_HOOK_CODE,load,begin=0x417EEA,end=0x417EEA)
    # 0x40FE3D(buf,size): VM load
    def thiscall(va,ecx,*args):
        mu.reg_write(UC_X86_REG_ECX,ecx)
        return e.call(va,*args)
    mu.mem_write(VM,struct.pack('<I',VM_VTABLE))
    r=thiscall(0x40FE3D,VM,SCRIPT,len(d)); thiscall(0x40FFD0,VM)
    mu.mem_write(VM+0x28,struct.pack('<I',1))
    def st(): 
        return (struct.unpack("<I",mu.mem_read(VM+4,4))[0], struct.unpack("<H",mu.mem_read(0x4B0776,2))[0], "flag7", mu.mem_read(VM+0x38,1)[0]&1)
    print(name,'load',r,'scenes start',st())
    for i in range(8):
        try: ret=thiscall(0x4180C1,VM)
        except Exception as ex: print(' err',ex,e.call_stack()); break
        print(' run',i,'ret',ret,'(scene,stage)',st(),'vm+28',mu.mem_read(VM+0x28,1)[0],'loads',log)
        if log: break
jmp=op(0x11,(0x37,5))
run('jump5 single section',[[jmp]])
run('jump5 two sections',[[jmp,b'']])
run('no jump, one scene',[[b'']])
run('no jump, two scenes',[[b''],[b'']])
run('0x0D then',[[op(0x0D)],[b'']])
run('jump5 in scene0 of two',[[jmp],[b'']])
print('--- nested')
blk=jmp+struct.pack('<H',0)
sub=op(1)+struct.pack('<HH',2,5)+b'\0'+struct.pack('<H',len(blk))+blk
flag = struct.pack('<HHHHHH', 0x0B, 4, 7, 0, 0x27, 1)  # 变量赋值：旗標 7 = 1
run('nested jump, later instr sets flag 7, two scenes',[[sub+flag],[b'']])
nb=op(0x0A)+struct.pack('<H',0)
sub2=op(1)+struct.pack('<HH',2,5)+b'\0'+struct.pack('<H',len(nb))+nb
run('control: no jump, flag set',[[sub2+flag],[b'']])

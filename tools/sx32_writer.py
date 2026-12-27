"""Assemble the SX32Test one-shot writer in memory. No delivery, device access or implicit write."""
from pathlib import Path

PREFLIGHT = Path(__file__).resolve().parents[1] / "apps/esp32-preflight.html"
NOTICE = """<p>仅限已通过预检的同一块板。将覆盖 app0 的 A 程序，范围 0x10000 至 0x4FFFF。中断可能无法启动。保持供电，不要切后台。</p>
<label>确认写入 SX32Test，请输入 SX32 <input id="confirm" autocomplete="off" maxlength="4"></label>
<button id="go">重新预检并烧录一次</button>"""
WRITE = r"""
async function program(){
 ok(r.checked&&r.sha===pin&&image.length===259744,'未通过预检')
 check()
 const count=Math.ceil(image.length/1024)
 // Configure the ROM's volatile flash geometry only after the full same-session check.
 await cmd(11,words(0,0x400000,0x10000,4096,256,0xffff))
 check()
 r.started=true
 status('擦除 app0 · 请勿拔线')
 await cmd(2,words(image.length,count,1024,0x10000),30000)
 for(let i=0;i<count;i++){
  const b=new Uint8Array(1040).fill(255)
  b.set(words(1024,i,0,0))
  b.set(image.subarray(i*1024,i*1024+1024),16)
  const xor=b.subarray(16).reduce((a,v)=>a^v,239)
  await cmd(3,b,5000,xor)
  r.blocks=i+1
  r.bytes=Math.min(image.length,r.blocks*1024)
  status('已应答 '+r.blocks+'/'+count+' · '+Math.floor(100*r.bytes/image.length)+'%')
 }
 r.written=true;note('✓ 已写入 '+r.bytes+' B')
 status('ROM 校验中')
 r.newMD5=await md5(65536,image.length)
 ok(r.newMD5==='14978407b16585b9baf7e59d491967f7','新程序 MD5 不符')
 r.newExtent=await md5(65536,0x40000)
 ok(r.newExtent==='93a1775ccb39841ecd3a0fb90e8ffbc0','新应用扇区尾部校验失败')
 r.verified=true;note('✓ 新程序及扇区尾部 ROM 校验通过')
 status('复位，检查新程序')
 await line(false,true);await wait(120);check();rx=[]
 await line(false,false)
 for(let i=0;i<50;i++){
  await wait(100);check()
  const t=text(rx)
  r.spi=t.includes('SPI_FAST_FLASH_BOOT')
  ok((t.match(/rst:0x/g)||[]).length<=1&&!/brownout|panic|Guru Meditation/i.test(t),'启动异常')
  const m=t.match(/(?:^|\n)SX32-OK (\d+)\r?\nSX32-OK (\d+)\r?\n/)
  if(r.spi&&m&&Number(m[2])===Number(m[1])+1){
   r.marker=m[0].trim();r.running=true;note(r.marker);return
  }
 }
 throw Error('未看到连续 SX32-OK 计数')
}
"""


def build():
    html = PREFLIGHT.read_text("utf8").strip()
    edits = [
        ("ESP32 烧录预检 · JS-4.1", "ESP32 单次应用更新 · JS-5"),
        ("ESP32-JS-4.1", "ESP32-JS-5"),
        ('id="state">只读预检 · JS-4.1', 'id="state">仅写 app0'),
        (html[html.index("<p>"):html.index('<pre id="log">')].strip(), NOTICE),
        ("go.onclick=async()=>{", WRITE + """
go.onclick=async()=>{
 if($('confirm').value!=='SX32'){status('请先输入 SX32');return}
 $('confirm').value='';$('confirm').disabled=true"""),
        ("started:false,error:", "started:false,written:false,verified:false,running:false,blocks:0,error:"),
        ("  await inspect()", "  await inspect()\n  await program()"),
        ("r.checked&&!r.error&&r.spi&&r.tailA>=2","r.running&&r.verified&&r.written&&!r.error"),
        ("status(r.pass?'预检通过 · 未擦写':'预检未通过')",
         "status(r.pass?'新程序已运行':r.running?'已运行，检查串口':r.verified?'已校验，启动未确认':r.written?'已写入，校验失败':r.started?'写入中断':'预检未通过')"),
        ("if(!r.pass)note(r.error||'未确认 A 程序恢复')","if(!r.pass)note(r.error+' · 已停止，请回传，勿重试')"),
        ("go.disabled=false;send.disabled=typeof", "go.textContent='本次操作已结束';send.disabled=typeof"),
        ("finally{send.disabled=go.disabled=false}", "finally{send.disabled=false}"),
    ]
    for src, dst in edits:
        if html.count(src) != 1:
            raise ValueError("Changed preflight template: " + src[:40])
        html = html.replace(src, dst)
    return html

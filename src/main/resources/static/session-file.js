'use strict';
(()=>{
 const input=document.getElementById('sessionJson'),state=document.getElementById('sessionState');
 const tools=document.createElement('div');tools.className='session-file-tools';
 tools.innerHTML='<button type="button" id="importSessionFile">导入 TXT / DOCX</button><input id="sessionFile" type="file" accept=".txt,.docx" hidden><span>文件仅在本机读取，最大 2 MB</span>';
 input.before(tools);
 const confirmation=document.createElement('div');confirmation.className='recharge-confirmation';confirmation.hidden=true;
 const message=document.createElement('p');message.className='recharge-confirmation-text';
 const copy=document.createElement('button');copy.type='button';copy.className='copy-account';copy.textContent='复制充值信息';
 message.hidden=true;confirmation.append(message,copy);state.after(confirmation);
 const targetPlan=document.createElement('span');targetPlan.className='target-plan';
 const infoRow=document.createElement('div');infoRow.className='recharge-info-row';state.before(infoRow);infoRow.append(state,targetPlan);
 const style=document.createElement('style');style.textContent='.recharge-confirmation{margin:10px 0}.recharge-info-row{margin-top:16px;line-height:1.9;overflow-wrap:anywhere;color:#17233a;font-size:14px}.target-plan{color:#17233a;font-size:14px}#sessionState{display:inline;margin:0;color:#17233a}#sessionState.session-error{color:#bd3545}#sessionState .verified-email,#sessionState .plan-free,#sessionState .plan-plus,.target-plan .target-plan-value{color:#00865d;font-weight:600}.recharge-confirmation-text{margin:0 0 12px;color:#263247;font-size:14px;font-weight:600;line-height:1.8;overflow-wrap:anywhere}.recharge-confirmation .copy-account{margin:0}';document.head.append(style);
 const note=document.createElement('p');note.className='file-import-note';note.setAttribute('role','status');tools.after(note);
 const picker=document.getElementById('sessionFile');let generation=0;
 const cardSuccess=document.getElementById('cardSuccess');let copyFeedbackTimer;
 function rechargeMessage(){
  const email=state.querySelector('.verified-email')?.textContent.trim();
  const product=cardSuccess.querySelector('b')?.textContent.trim();
  if(cardSuccess.hidden||!email||!email.includes('@')||!product)return '';
  return '账号 '+email+' 开通 '+product+'，请核对。';
 }
 function sync(){
  const text=rechargeMessage();
  if(message.dataset.copyText!==text){
   clearTimeout(copyFeedbackTimer);copy.textContent='复制充值信息';message.dataset.copyText=text;
   const product=cardSuccess.querySelector('b')?.textContent.trim();
   targetPlan.replaceChildren();
   if(text){const value=document.createElement('span');value.className='target-plan-value';value.textContent=product;targetPlan.append(document.createTextNode('　·　开通：'),value);}
  }
  confirmation.hidden=!text;
 }
 new MutationObserver(sync).observe(state,{childList:true,subtree:true,characterData:true});
 new MutationObserver(sync).observe(cardSuccess,{childList:true,subtree:true,characterData:true,attributes:true,attributeFilter:['hidden']});sync();
 copy.addEventListener('click',async()=>{
  const text=rechargeMessage();if(!text)return;
  try{await navigator.clipboard.writeText(text);if(rechargeMessage()!==text)return;copy.textContent='充值信息已复制';clearTimeout(copyFeedbackTimer);copyFeedbackTimer=setTimeout(()=>copy.textContent='复制充值信息',1800);}
  catch(e){window.prompt('请手动复制充值信息',text);}
 });
 document.getElementById('importSessionFile').addEventListener('click',()=>picker.click());
 input.addEventListener('input',()=>{generation++;note.textContent='';});
 async function inflate(data,limit){if(!globalThis.DecompressionStream)throw Error('当前浏览器不支持 DOCX，请另存为 TXT 后导入');const reader=new Blob([data]).stream().pipeThrough(new DecompressionStream('deflate-raw')).getReader();const chunks=[];let size=0;try{for(;;){const {done,value}=await reader.read();if(done)break;size+=value.length;if(size>limit)throw Error('文档内容过大');chunks.push(value);}}finally{await reader.cancel();}const result=new Uint8Array(size);let at=0;for(const c of chunks){result.set(c,at);at+=c.length;}return result;}
 async function docx(buffer){const bytes=new Uint8Array(buffer),v=new DataView(buffer);let end=-1;for(let i=bytes.length-22;i>=Math.max(0,bytes.length-65557);i--){if(v.getUint32(i,true)===0x06054b50){end=i;break;}}if(end<0)throw Error('DOCX 文件损坏或格式不支持');let pos=v.getUint32(end+16,true);const count=v.getUint16(end+10,true);if(count>5000)throw Error('文档过于复杂');for(let i=0;i<count;i++){if(pos+46>bytes.length||v.getUint32(pos,true)!==0x02014b50)throw Error('DOCX 目录损坏');const len=v.getUint16(pos+28,true),extra=v.getUint16(pos+30,true),comment=v.getUint16(pos+32,true);const name=new TextDecoder().decode(bytes.subarray(pos+46,pos+46+len));if(name==='word/document.xml'){const flags=v.getUint16(pos+8,true),method=v.getUint16(pos+10,true),packed=v.getUint32(pos+20,true),unpacked=v.getUint32(pos+24,true),local=v.getUint32(pos+42,true);if(flags&1)throw Error('不支持加密 DOCX');if(unpacked>2097152||local+30>bytes.length)throw Error('文档内容过大或损坏');if(v.getUint32(local,true)!==0x04034b50)throw Error('DOCX 文件损坏');const start=local+30+v.getUint16(local+26,true)+v.getUint16(local+28,true);if(start+packed>bytes.length)throw Error('DOCX 内容损坏');let content=bytes.subarray(start,start+packed);if(method===8)content=await inflate(content,2097152);else if(method!==0)throw Error('DOCX 压缩格式不支持');const xml=new DOMParser().parseFromString(new TextDecoder().decode(content),'application/xml');if(xml.querySelector('parsererror'))throw Error('Word 文档解析失败');return Array.from(xml.getElementsByTagNameNS('*','p')).map(p=>Array.from(p.getElementsByTagNameNS('*','t')).map(t=>t.textContent).join('')).join('\n');}pos+=46+len+extra+comment;}throw Error('未找到 Word 正文');}
 function extract(text){text=text.replace(/^\uFEFF/,'').trim();const found=[];function add(raw){try{const obj=JSON.parse(raw);if(obj&&typeof obj==='object'&&!Array.isArray(obj)){const email=obj.user?.email||obj.email||obj.account?.email;if(typeof email==='string'&&email.includes('@'))found.push({email,json:JSON.stringify(obj)});}}catch(e){}}
 try{JSON.parse(text);add(text);}catch(e){let start=-1,depth=0,quoted=false,escaped=false;for(let i=0;i<text.length;i++){const c=text[i];if(start<0){if(c==='{'){start=i;depth=1;quoted=false;escaped=false;}continue;}if(quoted){if(escaped)escaped=false;else if(c==='\\')escaped=true;else if(c==='"')quoted=false;}else if(c==='"')quoted=true;else if(c==='{')depth++;else if(c==='}'&&--depth===0){add(text.slice(start,i+1));start=-1;}}}
 const unique=[...new Map(found.map(x=>[x.json,x])).values()];if(!unique.length)throw Error('Session格式有误，请粘贴完整的Session');return unique;}
 const choices=document.createElement('select');choices.hidden=true;choices.setAttribute('aria-label','选择要导入的充值账户');tools.after(choices);let candidates=[];
 function apply(item){if(new TextEncoder().encode(item.json).length>131072)throw Error('Session 超过 128 KB，请检查文件');input.value=item.json;input.dispatchEvent(new Event('input',{bubbles:true}));note.textContent='Session 已导入，请核对下方充值账户，勾选确认后点击「确认兑换」。';}
 choices.addEventListener('change',()=>{if(choices.value==='')return;try{apply(candidates[Number(choices.value)]);}catch(e){note.textContent=e.message;}});
 picker.addEventListener('change',async()=>{const file=picker.files[0];picker.value='';if(!file)return;const current=++generation;choices.hidden=true;candidates=[];note.textContent='正在本机读取文件…';try{if(file.size>2097152)throw Error('文件超过 2 MB');let text;if(/\.txt$/i.test(file.name)){const buf=await file.arrayBuffer();const bytes=new Uint8Array(buf);text=new TextDecoder(bytes[0]===255&&bytes[1]===254?'utf-16le':bytes[0]===254&&bytes[1]===255?'utf-16be':'utf-8',{fatal:true}).decode(buf);}else if(/\.docx$/i.test(file.name))text=await docx(await file.arrayBuffer());else throw Error('仅支持 TXT 和 DOCX；旧版 DOC 请转换后导入');if(current!==generation)return;candidates=extract(text);if(candidates.length===1)apply(candidates[0]);else{const placeholder=new Option('检测到多个 Session，请选择账户','');choices.replaceChildren(placeholder,...candidates.map((x,i)=>new Option(x.email+'（'+(i+1)+'）',String(i))));choices.hidden=false;note.textContent='请选择需要充值的账户，不会自动提交。';}}catch(e){if(current===generation)note.textContent=e.message||'文件读取失败，请使用 UTF-8 TXT 或 DOCX';}});
})();

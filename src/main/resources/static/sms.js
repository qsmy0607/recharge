'use strict';
const $=id=>document.getElementById(id);
let quote,current,timer,busy=false,options;
let directory;
const directoryFields = {service:'services',country:'countries'};
const labels={USED:'额度已用完',OCCUPIED:'已有进行中的订单',PURCHASE_UNKNOWN:'购号待核对',WAITING:'等待短信',RECEIVED:'已收到验证码',FINISHED:'已完成',REJECTED:'购号失败',CANCELLED:'已取消',EXPIRED:'已到期'};
async function api(path,body){const response=await fetch('/api/sms/'+path,{method:body===undefined?'GET':'POST',headers:{'Content-Type':'application/json'},body:body===undefined?undefined:JSON.stringify(body),cache:'no-store'});const data=await response.json();if(!data.ok)throw Error(data.error||'操作失败，请稍后重试');return data.data;}
function formatTime(value){if(!value)return '—';const date=new Date(typeof value==='string'&&!/[zZ]|[+-]\d\d:\d\d$/.test(value)?value.replace(' ','T')+'Z':value);return Number.isNaN(date.getTime())?'—':date.toLocaleString('zh-CN',{timeZone:'Asia/Shanghai',hour12:false});}
function formatOrderTime(value){
 if(!value)return '—';
 const date=new Date(value);
 if(Number.isNaN(date.getTime()))return '—';
 const parts=new Intl.DateTimeFormat('zh-CN',{
  timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit',
  hour:'2-digit',minute:'2-digit',hourCycle:'h23'
 }).formatToParts(date);
 const fields=Object.fromEntries(parts.map(({type,value})=>[type,value]));
 return `${fields.year}/${fields.month}/${fields.day} ${fields.hour}:${fields.minute}`;
}
function setBusy(value){busy=value;document.querySelectorAll('button').forEach(button=>button.disabled=value||button.dataset.disabled==='true');}
function resetQuote(){quote=null;$('offer').textContent='';$('buy').dataset.disabled='true';$('buy').disabled=true;$('stock').textContent='';}
let reactivationQuote;
function render(order){
 if(current?.orderId!==order.orderId||order.state!=='FINISHED'){
  reactivationQuote=null;
  $('reactivationForm').hidden=true;
 }
 current=order;clearTimeout(timer);
 const balance=order.balance;
 $('eligibility').hidden=true;
 $('occupiedPanel').hidden=order.state!=='OCCUPIED';
 $('purchase').hidden=!balance?.enabled||balance.remaining<1||balance.reserved>0;
 $('orderPanel').hidden=!order.orderId;
 $('reactivate').hidden=order.state!=='FINISHED'||!balance?.enabled||balance.remaining<1;
 $('status').textContent=['AVAILABLE','OCCUPIED','WAITING'].includes(order.state)?'':labels[order.state]||order.state;
 if(!order.orderId)return;
 $('created').textContent=formatOrderTime(order.createdAt);
 const country=choiceName('countries',order.country);
 const flag={187:'🇺🇸',83:'🇯🇵'}[order.country];
 $('orderCountry').textContent=flag?`${flag} ${country}`:country;
 $('orderService').textContent=choiceName('services',order.service);
 $('phone').textContent=formattedPhone(order);$('code').textContent=order.code||'没有 OTP';$('price').textContent=order.price==null?'—':'$'+order.price;
 $('orderState').textContent=['RECEIVED','FINISHED'].includes(order.state)?'成功':labels[order.state]||order.state;
 $('orderState').dataset.state=order.state;
 $('expires').textContent=formatTime(order.expiresAt);$('orderId').textContent=order.orderId||'—';
 const number=phoneDetails(order);
 $('copyPhone').dataset.disabled=String(!number.local);
 $('copyPhone').title=order.phone&&!number.local?'无法确认区号，请手动复制号码':'复制本地号码';
 $('copyCode').dataset.disabled=String(!order.code);
 updateCancelCountdown();
 $('finish').dataset.disabled=String(order.state!=='RECEIVED');
 setBusy(false);if(order.state==='WAITING')timer=setTimeout(refresh,5500);
}
async function refresh(){try{render(await api('order'));}catch(error){$('status').textContent=error.message;timer=setTimeout(refresh,10000);}}
async function loadCatalog(){
 const status=$('catalogStatus');
 status.textContent='正在加载服务和国家…';
 $('retryCatalog').hidden=true;
 $('quote').dataset.disabled='true';
 $('quote').disabled=true;
 try{
  const catalog=await api('catalog');
  if(!catalog?.services?.length||!catalog?.countries?.length)throw Error('目录没有返回完整选项');
  directory=catalog;
 }catch(error){
  status.textContent='目录加载失败。'+error.message;
  $('retryCatalog').hidden=false;
  return;
 }
 for(const [field,preferred] of [['service',options.service],['country',String(options.country)]]){
  const choices=directory[directoryFields[field]];
  const selected=choices.find(item=>item.id===preferred);
  $(field).value=selected?.name??'';
  $(field).dataset.selectedId=selected?.id??'';
 }
 status.textContent='';
 updateSelection();
}
function choiceName(group,id){
 return directory?.[group]?.find(item=>item.id===String(id))?.name ?? '—';
}
function selectedChoice(field){
 const choices=directory?.[directoryFields[field]]??[];
 const input=$(field);
 const value=input.value.trim().toLowerCase();
 const matches=choices.filter(item=>item.name.toLowerCase()===value);
 return matches.find(item=>item.id===input.dataset.selectedId)??(matches.length===1?matches[0]:undefined);
}
function updateSelection(){
 resetQuote();
 const service=selectedChoice('service');
 $('serviceName').textContent=service?.name??'';
 $('quote').dataset.disabled=String(!service||!selectedChoice('country'));
 $('quote').disabled=busy||$('quote').dataset.disabled==='true';
}
function updateCancelCountdown(){
 const waiting=current?.state==='WAITING';
 const created=Date.parse(current?.createdAt);
 const seconds=waiting&&Number.isFinite(created)?Math.max(0,Math.ceil((created+120000-Date.now())/1000)):0;
 $('cancelCountdown').hidden=!waiting;
 $('cancelCountdown').textContent=seconds?'可取消倒计时 '+Math.floor(seconds/60)+':'+String(seconds%60).padStart(2,'0'):'已可取消';
 $('cancel').dataset.disabled=String(!waiting||seconds>0);
 $('cancel').disabled=busy||!waiting||seconds>0;
}
function phoneDetails(order){
 return order?.phoneFormat??{display:order?.phone||'—',local:null};
}
function formattedPhone(order){
 return phoneDetails(order).display;
}
async function verify(event){event.preventDefault();setBusy(true);try{options=await api('verify',{email:$('email').value});await refresh();await loadCatalog();}catch(error){$('status').textContent=error.message;$('eligibility').hidden=false;}finally{setBusy(false);}}
async function quoteNow(){
 const service=selectedChoice('service');
 const country=selectedChoice('country');
 if(busy||!service||!country)return;
 setBusy(true);resetQuote();
 try{
  const params=new URLSearchParams({service:service.id,country:country.id});
  const result=await api('quote?'+params);
  if(selectedChoice('service')!==service||selectedChoice('country')!==country)return;
  quote=result;
  $('stock').textContent=quote.stock.toLocaleString('zh-CN')+' 个';
  $('offer').textContent='剩余 '+(current?.balance?.remaining??0)+' 次'+(quote.price==null?' · 暂无报价':' · 最低报价 $'+quote.price+' · 更新于 '+formatTime(quote.quotedAt)+'（北京时间）');
  $('buy').dataset.disabled=String(quote.price==null||!quote.stock||quote.price>quote.maxPrice);$('buy').disabled=$('buy').dataset.disabled==='true';
 }catch(error){$('status').textContent=error.message;}finally{setBusy(false);}
}
$('verify').onsubmit=verify;
$('retryCatalog').onclick=loadCatalog;
for(const field of Object.keys(directoryFields)){
 const input=$(field), list=$(field+'Options'), picker=input.parentElement;
 let active=-1;
 function close(){
  list.hidden=true;
  input.setAttribute('aria-expanded','false');
  input.removeAttribute('aria-activedescendant');
 }
 function open(query=''){
  const choices=directory?.[directoryFields[field]]??[];
  const search=query.trim().toLowerCase();
  const matches=choices.filter(({name})=>name.toLowerCase().includes(search));
  active=-1;
  input.removeAttribute('aria-activedescendant');
  const rows=matches.map((item,index)=>{
   const row=document.createElement('li');
   row.id=field+'Option'+index;
   row.setAttribute('role','option');
   row.textContent=item.name;
   row.onclick=()=>{
    input.value=item.name;
    input.dataset.selectedId=item.id;
    input.focus();
    updateSelection();
    close();
   };
   return row;
  });
  list.replaceChildren(...rows);
  if(!matches.length){
   const message=document.createElement('li');
   message.textContent=choices.length?'没有匹配的选项':'目录暂无可用选项';
   list.append(message);
  }
  list.hidden=false;
  input.setAttribute('aria-expanded','true');
 }
 input.onclick=()=>{if(list.hidden)open();};
 input.oninput=()=>{delete input.dataset.selectedId;updateSelection();open(input.value);};
 $(field+'Toggle').onclick=()=>{input.focus();if(list.hidden)open();else close();};
 list.onmousedown=event=>event.preventDefault();
 picker.onfocusout=event=>{if(!picker.contains(event.relatedTarget))close();};
 document.addEventListener('click',event=>{if(!picker.contains(event.target))close();});
 input.onkeydown=event=>{
  if(event.key==='Escape'){close();return;}
  if(event.key==='Enter'&&!list.hidden&&active>=0){
   event.preventDefault();
   list.children[active].click();
   return;
  }
  if(event.key!=='ArrowDown'&&event.key!=='ArrowUp')return;
  event.preventDefault();
  if(list.hidden)open();
  const rows=[...list.querySelectorAll('[role="option"]')];
  if(!rows.length)return;
  active=event.key==='ArrowDown'?Math.min(active+1,rows.length-1):active<0?rows.length-1:Math.max(active-1,0);
  rows.forEach((row,index)=>row.setAttribute('aria-selected',String(index===active)));
  input.setAttribute('aria-activedescendant',rows[active].id);
  rows[active].scrollIntoView({block:'nearest'});
 };
}
$('quote').onclick=quoteNow;
$('buy').onclick=async()=>{if(!quote)return;setBusy(true);try{render(await api('order',{service:quote.service,country:quote.country,maxPrice:quote.price}));}catch(error){$('status').textContent=error.message;}finally{setBusy(false);}};
$('refresh').onclick=refresh;
$('refreshOccupied').onclick=async()=>{
 if(busy)return;
 setBusy(true);
 $('occupiedFeedback').textContent='正在核对订单…';
 try{
  const order=await api('order');
  render(order);
  if(order.state==='OCCUPIED'){
   $('occupiedFeedback').textContent='订单仍占用次数。原浏览器无法打开时，请联系管理员核对这笔订单。';
  }else if(order.state==='AVAILABLE'){
   $('status').textContent='占用已解除，可以继续取号。';
  }
 }catch(error){
  $('occupiedFeedback').textContent=error.message;
 }finally{setBusy(false);}
};
$('changeEmail').onclick=()=>{
 clearTimeout(timer);
 current=null;
 $('occupiedPanel').hidden=true;
 $('occupiedFeedback').textContent='';
 $('status').textContent='';
 $('eligibility').hidden=false;
 $('email').focus();
};
$('reactivate').onclick=async()=>{
 if(busy)return;
 const orderId=current.orderId;
 setBusy(true);
 $('reactivationForm').hidden=true;
 try{
  const choices=await api('reactivate/options?'+new URLSearchParams({orderId}));
  if(current.orderId!==orderId)return;
  if(!choices.length){
   $('status').textContent='原号码暂无符合本站限价的恢复选项。';
   return;
  }
  reactivationQuote={orderId,choices};
  $('reactivationOption').replaceChildren(...choices.map(({duration,price},index)=>
   new Option(duration+' 小时 · $'+price,String(index))));
  $('reactivationForm').hidden=false;
 }catch(error){$('status').textContent=error.message;}
 finally{setBusy(false);}
};
$('reactivationForm').onsubmit=async event=>{
 event.preventDefault();
 if(busy||!reactivationQuote)return;
 const {orderId,choices}=reactivationQuote;
 const choice=choices[Number($('reactivationOption').value)];
 if(!choice)return;
 setBusy(true);
 $('reactivationForm').hidden=true;
 try{render(await api('reactivate',{orderId,...choice}));}
 catch(error){$('status').textContent=error.message;}
 finally{setBusy(false);}
};
$('finish').onclick=async()=>{if(busy)return;setBusy(true);try{render(await api('finish',{}));}catch(error){$('status').textContent=error.message;}finally{setBusy(false);}};
$('cancel').onclick=async()=>{setBusy(true);try{render(await api('cancel',{}));}catch(error){$('status').textContent=error.message;}finally{setBusy(false);}};
$('copyPhone').onclick=()=>{
 const {local}=phoneDetails(current);
 if(local)navigator.clipboard.writeText(local);
};
$('copyCode').onclick=()=>navigator.clipboard.writeText(current.code);
setInterval(updateCancelCountdown,1000);
api('options').then(async value=>{options=value;await refresh();await loadCatalog();}).catch(()=>{});

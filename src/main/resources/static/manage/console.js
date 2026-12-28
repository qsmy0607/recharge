'use strict';
const $=id=>document.getElementById(id);let csrf='';
const listPages={platform:1,inventory:1,orders:1,shop:1};const listSizes={platform:10,inventory:10,orders:10,shop:10};const listRequests={platform:0,inventory:0,orders:0,shop:0};
const names={RESERVED:'校验中',AWAITING_CONFIRMATION:'待确认',UPDATE_REQUIRED:'需换卡',SUCCESS:'充值成功',MANUAL_REVIEW:'待人工核验',SUBMIT_UNKNOWN:'结果待核验',PENDING_SUBMIT:'待提交',SUBMITTED:'已受理',PROCESSING:'充值中',FAILED:'失败'};
async function api(path,body,signal){const r=await fetch('/api/console/'+path,{method:body===undefined?'GET':'POST',headers:{'Content-Type':'application/json','X-CSRF-Token':csrf},body:body===undefined?undefined:JSON.stringify(body),credentials:'same-origin',cache:'no-store',signal});const d=await r.json();if(r.status===401)show(false);if(!r.ok||!d.ok)throw Error(d.error||'请求失败');return d.data;}
const channelNotesByProvider=new Map();
function show(ok){if(!ok){gatewayPanel(false);clearContactDraft();listRequests.inventory++;$('upSummary')?.replaceChildren();$('inventory').replaceChildren();$('stockDetail')?.close();$('upFilters')?.reset();if($('upFilters'))for(const s of $('upFilters').querySelectorAll('select'))s.value='ALL';$('exchangeDialog')?.close();channelNotesByProvider.clear();$('pendingCards')?.remove();$('stats').replaceChildren();}$('authLoading').hidden=true;$('login').hidden=ok;$('dashboard').hidden=!ok;$('logout').hidden=!ok;document.title=ok?'运营工作台 · 自助充值':'管理员登录 · 自助充值';}
function formatDenomination(value) {
 const amount = Number(value);
 if (![20, 100, 200, 500].includes(amount)) return '未设置';
 return (amount === 20 ? 'Plus' : 'Pro') + '·' + amount + '$';
}
function planBadge(value) {
 const amount = Number(value);
 const badge = document.createElement('span');
 badge.className = 'plan-badge';
 badge.dataset.amount = [20, 100, 200, 500].includes(amount) ? String(amount) : 'unset';
 badge.textContent = formatDenomination(value);
 return badge;
}
let inventoryBatchMode = null;
let inventoryBatchPending = false;
function table(target,headers,rows){
 const t=document.createElement('table'),thead=document.createElement('thead'),head=document.createElement('tr'),tbody=document.createElement('tbody');
 for(const h of headers){const cell=document.createElement('th');cell.textContent=h;head.append(cell);}if(target==='inventory'){const th=document.createElement('th');th.className='inventory-choice';th.hidden=!inventoryBatchMode;const all=document.createElement('input');all.type='checkbox';all.className='inventory-select-all';all.setAttribute('aria-label','全选库存');all.addEventListener('change',()=>{document.querySelectorAll('.inventory-select').forEach(c=>c.checked=all.checked);});th.append(all);head.prepend(th);}thead.append(head);t.append(thead);
 for(const row of rows){const tr=document.createElement('tr');if(target==='inventory'){const td=document.createElement('td');td.className='inventory-choice';td.hidden=!inventoryBatchMode;const check=document.createElement('input');check.type='checkbox';check.className='inventory-select';check.value=row[5];check.setAttribute('aria-label','选择库存 '+row[5]);td.append(check);tr.append(td);}for(let i=0;i<(headers.length);i++){const td=document.createElement('td');if(target==='orders'&&i===1){const badge=document.createElement('span');badge.className='status-badge'+(row[i]==='充值成功'?' success':'');badge.textContent=row[i]??'—';td.append(badge);}else if(headers[i]==='套餐'){td.append(planBadge(row[i]));}else{td.textContent=row[i]??'—';}
 if(target==='inventory'&&i===1&&row[4]){
 const code=document.createElement('span');code.className='upstream-mapped-code';code.textContent=row[i];code.title='已生成平台卡；不代表上游卡已充值';
 const badge=document.createElement('span');badge.className='upstream-mapped-label';badge.textContent='已生成平台卡';td.replaceChildren(code);
 }
 if(target==='inventory'&&i===1){const del=document.createElement('button');del.className='copy-card delete-card';del.textContent='删除';del.addEventListener('click',()=>removeInventory([Number(row[5])]));td.append(del);const type=document.createElement('button');type.className='copy-card';type.textContent='设置额度';type.addEventListener('click',async()=>{const raw=prompt('输入额度：20、100、200 或 500');if(raw===null)return;type.disabled=true;try{await api('inventory-denomination',{id:Number(row[5]),value:Number(raw)});tr.cells[1].replaceChildren(planBadge(raw));notify('额度设置成功');}catch(e){notify('设置失败：'+e.message,true);}finally{type.disabled=false;}});td.append(type);}
 if((target==='orders'&&i===2)||(target==='inventory'&&i===1)){
  const button=document.createElement('button');button.type='button';button.className='copy-card copy-card-icon';button.title='复制上游卡';button.innerHTML='<svg xmlns="http://www.w3.org/2000/svg" width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="9" y="9" width="13" height="13" rx="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/></svg>';
  button.addEventListener('click',async()=>{button.disabled=true;try{
   const data=await api('card-copy',{kind:target==='orders'?'order':'inventory',id:String(target==='inventory'?row[5]:row[0])});
   await navigator.clipboard.writeText(data.cardCode);button.title='已复制';setTimeout(()=>{button.title='复制上游卡';},1800);
  }catch(e){$('message').textContent='复制失败：'+e.message;}finally{button.disabled=false;}});td.append(button);
 }tr.append(td);}tbody.append(tr);}t.append(tbody);
 if(!rows.length){const empty=document.createElement('div');empty.className='empty-state';empty.textContent=target==='orders'?'此状态下暂无订单':'还没有上游卡，添加后将在这里显示';$(target).replaceChildren(t,empty);}else{$(target).replaceChildren(t);}
}
const adminTimeFormatter = new Intl.DateTimeFormat('sv-SE', {
  timeZone: 'Asia/Shanghai',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hourCycle: 'h23'
});
function formatAdminTime(value) {
  if (typeof value !== 'string' || !value.trim()) return '\u2014';
  let timestamp = value.trim().replace(' ', 'T');
  if (/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?$/.test(timestamp)) {
    timestamp += 'Z';
  }
  const time = new Date(timestamp);
  return Number.isFinite(time.getTime()) ? adminTimeFormatter.format(time) : '\u2014';
}
async function loadPlatformStock(){
 const host=$('platformStock');
 try{const plans=await api('platform-stock');host.replaceChildren();
  for(const plan of plans){
   const card=document.createElement('article');card.className='plan-stock-card';
   const heading=document.createElement('h3');heading.append(planBadge(plan.usdValue));card.append(heading);
   const metrics=document.createElement('dl');
   for(const [label,key] of [['现有总量','total'],['已用','used'],['剩余可售','remaining']]){
    const group=document.createElement('div');group.dataset.metric=key;const title=document.createElement('dt');title.textContent=label;
    const value=document.createElement('dd');value.textContent=String(plan[key]);if(key==='remaining'&&Number(plan[key])===0)value.className='stock-zero';group.append(title,value);metrics.append(group);
   }
   card.append(metrics);
   if(Number(plan.remaining)===0){const warning=document.createElement('p');warning.className='stock-warning';warning.dataset.level='empty';warning.textContent='缺货';card.append(warning);}
   host.append(card);
  }
 }catch(e){host.textContent='库存加载失败，请刷新重试';throw e;}
}
function updatePager(kind,data){
 listPages[kind]=data.page;const totalPages=Math.max(1,Math.ceil(data.total/data.pageSize));
 $(kind+'PageInfo').textContent='共 '+data.total+' 条 · 第 '+data.page+' / '+totalPages+' 页';
 $(kind+'Previous').disabled=data.page<=1;$(kind+'Next').disabled=data.page>=totalPages;
}
function historyTime(value,missing){return value?formatAdminTime(value):missing;}
let rechargeDetailsOpenedAt=-Infinity;
function showRechargeDetails(order){
 const dialog=$('rechargeDetailDialog');
 if(dialog.open)return;
 dialog.querySelector('dl').replaceChildren();
 for(const [label,value] of [['充值订单',order.order_no],['充值账号',order.account||'历史邮箱未记录'],['套餐',formatDenomination(order.usd_value)],['充值状态',names[order.status]||order.status],['平台卡',order.platform_masked||'未确认'],['关联依据',order.mapping_note],['支付订单',order.sale_order_no||'未关联在线支付订单'],['上游渠道',order.channel],['上游卡',order.upstream_masked||'未关联'],['提交时间',historyTime(order.submitted_at,'历史未记录或尚未提交')],['成功时间',historyTime(order.succeeded_at,order.status==='SUCCESS'?'历史未记录':'尚未成功')],['更新时间',historyTime(order.updated_at,'未记录')]]){
  const dt=document.createElement('dt');dt.textContent=label;const dd=document.createElement('dd');dd.textContent=value||'—';if(label==='上游卡' && order.order_no && order.upstream_masked){
   const wrap=document.createElement('span');wrap.className='card-copy-inline';
   const copy=document.createElement('button');copy.type='button';copy.className='copy-card copy-card-icon';
   copy.title='复制上游卡';copy.setAttribute('aria-label',copy.title);copy.innerHTML='<svg xmlns="http://www.w3.org/2000/svg" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="9" y="9" width="13" height="13" rx="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/></svg>';
   const feedback=document.createElement('small');feedback.setAttribute('role','status');
   copy.onclick=async()=>{
    copy.disabled=true;
    try{
     const result=await api('card-copy',{kind:'order',id:String(order.order_no)});
     if(!dialog.open || !copy.isConnected)return;
     if(!result.cardCode)throw Error('未获取卡密');
     await navigator.clipboard.writeText(result.cardCode);feedback.textContent='已复制';
    }catch(e){feedback.textContent='复制失败，请检查剪贴板权限';}
    finally{copy.disabled=false;}
   };
   wrap.append(value,copy,feedback);dd.replaceChildren(wrap);
  }
  dialog.querySelector('dl').append(dt,dd);
 }
 rechargeDetailsOpenedAt=performance.now();
 addKamiReconciliationNotice(order,dialog);
 dialog.showModal();
}
function addKamiReconciliationNotice(order,dialog){
 dialog.querySelector('.kami-manual-reconciliation-notice')?.remove();
 const eligible=String(order.channel||'').toLowerCase()==='kami'
  &&['FAILED','MANUAL_REVIEW','SUBMIT_UNKNOWN'].includes(order.status);
 if(!eligible)return;
 const section=document.createElement('section');section.className='kami-manual-reconciliation-notice';
 const title=document.createElement('h3');title.textContent='Kami 结果自动核对中';
 const hint=document.createElement('p');hint.textContent='系统会定时查询这张上游卡的最新 Kami 订单。确认订单成功且充值账号匹配后，会自动更新充值记录和平台卡状态。';
 section.append(title,hint);
 dialog.querySelector('dl').after(section);
}
function formatRechargeAccount(value){
 if(typeof value!=='string'||value.length<=28)return value;
 const at=value.indexOf('@');
 if(at>0&&at<value.length-1){
  const local=value.slice(0,at),domain=value.slice(at+1);
  if(domain.length<=16){
   const keep=Math.min(8,Math.max(4,24-domain.length-5));
   const head=Math.ceil(keep/2),tail=Math.floor(keep/2);
   if(local.length>head+tail+2)return local.slice(0,head)+'****'+local.slice(-tail)+'@'+domain;
  }
  const parts=domain.split('.');
  const shortDomain=parts.length>2&&parts.slice(-2).join('.').length<=14?'…'+parts.slice(-2).join('.'):(domain.length>14?'…'+domain.slice(-12):domain);
  return local.slice(0,Math.min(8,local.length))+'****@'+shortDomain;
 }
 return value.slice(0,8)+'****'+value.slice(-10);
}
async function loadOrders(){
 const request=++listRequests.orders;const params=new URLSearchParams({page:listPages.orders,pageSize:listSizes.orders,status:$('status').value,email:$('orderEmail').value.trim(),query:$('orderQuery').value.trim(),from:$('orderFrom').value,to:$('orderTo').value,timeField:$('orderTimeField').value});if($('orderPlan').value)params.set('usdValue',$('orderPlan').value);
 const data=await api('recharge-history?'+params);if(request!==listRequests.orders)return;
 const result=document.createElement('table'),head=document.createElement('tr');
 for(const label of ['充值订单','状态','充值账号','套餐','平台卡','成功时间','操作']){const th=document.createElement('th');th.textContent=label;head.append(th);}result.append(head);
 for(const order of data.items){const tr=document.createElement('tr');
  for(const [index,value] of [order.order_no,names[order.status]||order.status,order.account||'历史邮箱未记录',order.usd_value,order.platform_masked||order.mapping_note,historyTime(order.succeeded_at,order.status==='SUCCESS'?'历史未记录':'—')].entries()){
   const td=document.createElement('td');if(index===3)td.append(planBadge(value));else td.textContent=value;
   if(index===1){const badge=document.createElement('span');badge.className='status-badge'+(order.status==='SUCCESS'?' success':'');badge.textContent=value;td.replaceChildren(badge);}
   if(index===2 && order.account){
    const wrap=document.createElement('span');wrap.className='card-copy-inline';
    const display=formatRechargeAccount(value);
    const account=document.createElement('span');account.textContent=display;if(display!==value)account.title=value;
    const copy=document.createElement('button');copy.type='button';copy.className='copy-card copy-card-icon';
    copy.title='复制充值账号';copy.setAttribute('aria-label','复制此记录的充值账号');
    copy.innerHTML='<svg xmlns="http://www.w3.org/2000/svg" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="9" y="9" width="13" height="13" rx="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/></svg>';
    copy.addEventListener('click',async()=>{
     copy.disabled=true;
     try{await navigator.clipboard.writeText(order.account);copy.title='已复制';notify('充值账号已复制');}
     catch(e){notify('复制失败，请检查浏览器剪贴板权限',true);}
     finally{setTimeout(()=>{copy.disabled=false;copy.title='复制充值账号';},1800);}
    });
    wrap.append(account,copy);td.replaceChildren(wrap);
   }
   if(index===4){td.title=order.mapping_note;if(order.platform_id){const wrap=document.createElement('span');wrap.className='card-copy-inline';const code=document.createElement('span');code.textContent=value;const copy=document.createElement('button');copy.type='button';copy.className='copy-card copy-card-icon';copy.title='复制平台卡';copy.innerHTML='<svg xmlns="http://www.w3.org/2000/svg" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="9" y="9" width="13" height="13" rx="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/></svg>';copy.setAttribute('aria-label','复制此记录关联的平台卡');copy.addEventListener('click',()=>platformAction(order.platform_id,'COPY',copy));wrap.append(code,copy);td.replaceChildren(wrap);}}
   tr.append(td);
  }
  const actions=document.createElement('td');const detail=document.createElement('button');detail.type='button';detail.className='copy-card';detail.textContent='详情';detail.addEventListener('click',()=>showRechargeDetails(order));actions.append(detail);tr.append(actions);result.append(tr);
 }
 $('orders').replaceChildren(result);if(!data.items.length){const empty=document.createElement('p');empty.className='empty-state';empty.textContent='没有符合条件的充值记录';$('orders').append(empty);}updatePager('orders',data);
}
let cardView='platform';
const upstreamLabels={FREE:'未兑换',BOUND:'已绑定 · 未兑换',PROCESSING:'充值中',SITE:'本站 · 已兑换',UPSTREAM:'上游 · 已兑换',REDEEMED:'已兑换',EXPIRED:'已过期',INVALID:'已失效',UNVERIFIED_USE:'上游已使用 · 待核验',FAILED:'充值失败',REVIEW:'待核验'};
const upstreamProviders={kami:'Kami',charles:'Charles',easysub:'EasySub',liuli:'liuli',xiaoxin:'Xiaoxin'};
const providerTitle=key=>channelNotesByProvider.get(key)||upstreamProviders[key]||key;
function stockNode(tag,text,cls){
 const n=document.createElement(tag);if(text!=null)n.textContent=text;if(cls)n.className=cls;return n;
}
function stockButton(label,run,cls='secondary'){
 const b=stockNode('button',label,cls);b.type='button';
 b.addEventListener('click',async()=>{b.disabled=true;try{await run(b);}catch(e){notify(e.message,true);}finally{b.disabled=false;}});
 return b;
}
function renderCardView(visible){
 const upstream=cardView==='inventory';
 $('cardTabs').hidden=!visible;
 $('platformCards').closest('section').hidden=!visible||upstream;

 $('stockSection').hidden=!visible||!upstream;
 $('addSection').closest('.inventory-layout').hidden=!visible||!upstream;

 for(const b of $('cardTabs').children)b.setAttribute('aria-pressed',String(b.dataset.view===cardView));
}
function setupStock(){
 const tabs=stockNode('nav');tabs.id='cardTabs';tabs.setAttribute('aria-label','卡密类型');
 for(const [key,label] of [['platform','平台卡'],['inventory','上游卡']]){
  const b=stockButton(label,async()=>{cardView=key;setInventoryBatchMode(null);renderCardView(true);await refreshCardManagement();});
  b.dataset.view=key;tabs.append(b);
 }
 const stock=$('stockSection');
 stock.before(tabs);
 stock.querySelector('.panel-heading p').textContent='包含历史归档 · 入库时间按北京时间显示';
 stockActions.append(stockButton('刷新列表',()=>loadInventory()),stockButton('添加上游卡',()=>{$('addSection').scrollIntoView({block:'start'});$('cards').focus({preventScroll:true});},'primary'));
 const summary=stockNode('div',null,'up-summary');summary.id='upSummary';
 const filters=stockNode('form',null,'platform-filters up-filters');filters.id='upFilters';
 function select(key,label,values){
  const wrap=stockNode('label',label),field=stockNode('select');field.name=key;
  for(const [k,v] of Object.entries(values))field.append(new Option(v,k,k==='ALL',k==='ALL'));
  field.value='ALL';wrap.append(field);filters.append(wrap);
 }
 select('usd','套餐',{ALL:'全部套餐',20:'Plus · $20',100:'Pro · $100',200:'Pro · $200',500:'Pro · $500'});
 select('provider','渠道',{ALL:'全部渠道',...upstreamProviders});
 select('state','状态',{ALL:'全部状态',UNUSED:'未兑换',USED:'已兑换',ISSUES:'异常'});
 select('issue','异常类型',{ALL:'全部类型',EXPIRED:'已过期',INVALID:'已失效 / 作废',UNVERIFIED_USE:'上游已使用',FAILED:'充值失败',REVIEW:'待核验'});
 select('archive','归档状态',{ALL:'全部记录',CURRENT:'未归档',HISTORY:'已归档'});
 for(const [key,label] of [['start','入库起始'],['end','入库截止'],['query','上游卡密']]){
  const wrap=stockNode('label',label),input=stockNode('input');input.name=key;input.type=key==='query'?'search':'date';
  if(key==='query'){input.placeholder='完整卡密或末 4 位';input.maxLength=64;input.autocomplete='off';}
  wrap.append(input);filters.append(wrap);
 }
 const submit=stockNode('button','查询','primary');submit.type='submit';
 const reload=()=>{listPages.inventory=1;return loadInventory().catch(e=>notify(e.message,true));};
 filters.append(submit,stockButton('重置',()=>{filters.reset();for(const s of filters.querySelectorAll('select'))s.value='ALL';return reload();}));
 filters.addEventListener('submit',e=>{e.preventDefault();reload();});
 filters.addEventListener('change',e=>{
  if(e.target.name==='query')return;
  if(e.target.name==='issue'&&e.target.value!=='ALL')filters.elements.state.value='ISSUES';
  if(e.target.name==='state'&&e.target.value!=='ISSUES')filters.elements.issue.value='ALL';
  reload();
 });
 $('inventory').before(summary,filters);
}
let autoIssueRefresh;
async function loadInventory(){ 
 clearTimeout(autoIssueRefresh);
 const request=++listRequests.inventory,form=$('upFilters');
 const params=Object.fromEntries(new FormData(form));
 params.usd=params.usd==='ALL'?null:Number(params.usd);
 params.start=params.start||null;params.end=params.end||null;
 const data=await api('upstream/list',{...params,page:listPages.inventory,pageSize:listSizes.inventory});
 if(request!==listRequests.inventory)return;
 setInventoryBatchMode(null);
 const summary=$('upSummary');summary.replaceChildren();
 for(const [key,title] of [['ALL','全部上游卡'],['UNUSED','未兑换'],['USED','已兑换'],['ISSUES','异常']]){
  const b=stockButton('',()=>{form.elements.state.value=key;if(key!=='ISSUES')form.elements.issue.value='ALL';listPages.inventory=1;return loadInventory();},'up-count');
  b.dataset.kind=key;b.setAttribute('aria-pressed',String(params.state===key));
  b.append(stockNode('span',title),stockNode('strong',data.counts[key]));summary.append(b);
 }
 const table=stockNode('table'),head=table.createTHead().insertRow();
 for(const name of ['','套餐','上游卡密','渠道','入库时间','状态','操作'])head.append(stockNode('th',name));
 head.firstChild.className='inventory-choice';head.firstChild.hidden=true;
 const body=table.createTBody();
 for(const row of data.items){
  const tr=body.insertRow(),choice=tr.insertCell();choice.className='inventory-choice';choice.hidden=true;
  const free=!row.archived_at&&row.detail==='FREE';
  if(free){const box=stockNode('input');box.type='checkbox';box.className='inventory-select';box.value=row.id;box.setAttribute('aria-label','选择 '+row.masked);choice.append(box);}
  tr.insertCell().append(planBadge(row.usd_value));tr.insertCell().append(stockNode('code',row.masked));
  tr.insertCell().textContent=providerTitle(row.provider);
  tr.insertCell().textContent=formatAdminTime(row.created_at);
  const auto=free&&!row.platform_id&&['charles','kami','easysub','liuli'].includes(row.provider);
  const state=tr.insertCell(),badge=stockNode('span',auto?'未兑换 · 待自动发卡':upstreamLabels[row.detail]||'待核验','up-badge');
  badge.dataset.kind=row.detail==='UPSTREAM'?'REDEEMED':row.detail;state.append(badge);
  if(row.archived_at)state.append(stockNode('span','已归档','up-archived'));
  const actions=tr.insertCell();
  actions.append(stockButton('复制',async()=>{const result=await api('card-copy',{kind:'inventory',id:String(row.id)});await navigator.clipboard.writeText(result.cardCode);notify('已复制上游卡密');},'copy-card'),
   stockButton('详情',()=>openStock(row.id),'copy-card'),stockButton('核验',()=>checkStock(row.id),'copy-card'));
  if(free){
   actions.append(stockButton(auto?'立即核验发卡':'发卡',async()=>{if(!confirm('核验并生成一张新平台卡？'))return;
    await api('platform-cards',{id:row.id,action:'ISSUE',reason:'上游库存手动发卡'});notify('已生成平台卡');await loadInventory();},'copy-card'),
    stockButton('归档',()=>removeInventory([row.id]),'copy-card delete-card'));
  }
 }
 $('inventory').replaceChildren(table);
 if(!data.items.length)$('inventory').append(stockNode('p','没有符合条件的上游卡','empty-state'));
 updatePager('inventory',data);
 if(data.items.some(row=>row.detail==='FREE'&&!row.archived_at&&!row.platform_id&&['kami','charles','easysub','liuli'].includes(row.provider))){
  const submitted=JSON.stringify(Array.from(new FormData(form)));
  const refresh=()=>{
   if($('dashboard').hidden||$('stockSection').hidden||request!==listRequests.inventory)return;
   if(document.hidden||inventoryBatchMode||inventoryBatchPending||$('stockDetail')||JSON.stringify(Array.from(new FormData(form)))!==submitted){
    autoIssueRefresh=setTimeout(refresh,30000);return;
   }
   loadInventory().catch(e=>notify(e.message,true));
  };
  autoIssueRefresh=setTimeout(refresh,30000);
 }
}
async function checkStock(id){
 const result=await api('upstream/'+id+'/check',{});
 await loadInventory();notify(result.message);
 return result.message;
}
async function openStock(id){
 const data=await api('upstream/'+id);
 if($('dashboard').hidden)return;
 const dialog=stockNode('dialog',null,'up-dialog');dialog.id='stockDetail';
 dialog.setAttribute('aria-label','上游卡详情');
 dialog.addEventListener('close',()=>dialog.remove(),{once:true});
 const close=stockButton('关闭',()=>dialog.close());
 const header=stockNode('header');header.append(stockNode('h2','上游卡详情'),close);dialog.append(header);
 const dt=v=>v?formatAdminTime(v):'—';
 const states={ACTIVE:'有效',DISABLED:'禁用',REVOKED:'已注销',REDEEMED:'已兑换'};
 function section(title,entries){
  dialog.append(stockNode('h3',title));const dl=stockNode('dl');
  for(const [name,value] of entries)dl.append(stockNode('dt',name),stockNode('dd',value||'—'));
  dialog.append(dl);
 }
 section('库存 #'+id,[['上游卡密',data.masked],['套餐',formatDenomination(data.usd_value)],['渠道',providerTitle(data.provider)],['状态',upstreamLabels[data.detail]],['入库时间',dt(data.created_at)],['归档时间',dt(data.archived_at)],['归档原因',data.archive_reason]]);
 section('最近关联',[['平台卡',data.platform_id?'#'+data.platform_id+' · '+data.platform_masked+' · '+(states[data.platform_state]||data.platform_state):null],['充值账号',data.account],['完成时间',dt(data.completed_at)],['上游订单',data.upstream_no],['异常发现',dt(data.discovered_at)],['异常核验',dt(data.checked_at)]]);
 const labels={ISSUE:'生成',REVOKE:'注销',ENABLE:'启用',DISABLE:'禁用',MARK_MANUAL_ISSUE:'手动发放',CLEAR_MANUAL_ISSUE:'撤销发放',FIFO_SWAP:'换绑',FIFO_REPLACE:'异常补位'};
 if(data.history.length)section('关联平台卡操作（最近 30 条）',data.history.map(e=>[dt(e.created_at),e.masked+' · '+(labels[e.action]||e.action)]));
 const note=stockNode('p');note.setAttribute('role','status');
 dialog.append(note,stockButton('重新核验',async()=>{try{note.textContent='核验中…';const msg=await checkStock(id);if(dialog.open){dialog.close();dialog.remove();await openStock(id);const n=$('stockDetail')?.querySelector('[role=status]');if(n)n.textContent=msg;}}catch(e){note.textContent=e.message;}},'primary'));
 document.body.append(dialog);dialog.showModal();
}
const pendingCategories={SOLD:'已售未兑换',ISSUED:'手动发放未兑换',ISSUES:'上游异常'};
const issueNames={UPSTREAM_SUCCESS:'上游已兑换 · 暂停销售',EXPIRED:'已过期',INVALID:'已失效',UNVERIFIED_USE:'上游已使用 · 待核实',TEMPORARY:'暂时无法核验'};
function canExchange(row){
 return row.state==='ACTIVE' && !row.redemption_status && !!(row.sale_order_no || manuallyIssued(row));
}
function exchangeButton(row){
 const button=document.createElement('button');button.type='button';button.className='copy-card';
 button.textContent='换卡';
 button.onclick=async()=>{
  if($('exchangeDialog'))return;
  const modal=document.createElement('dialog');modal.id='exchangeDialog';
  modal.setAttribute('aria-labelledby','exchangeTitle');
  modal.innerHTML=`<h2 id="exchangeTitle">更换上游卡</h2><dl></dl><p role="status">正在核验待售库存…</p>
   <label hidden><input type="checkbox"> 已核实该用户尚未完成充值</label>
   <div><button class="secondary" type="button">取消</button><button class="primary" type="button" disabled>确认换卡</button></div>`;
  const [cancel,ok]=modal.querySelectorAll('button'),box=modal.querySelector('input'),note=modal.querySelector('p');
  function line(label,value){
   const dt=document.createElement('dt'),dd=document.createElement('dd');
   dt.textContent=label;dd.textContent=value;modal.querySelector('dl').append(dt,dd);
  }
  line('套餐',formatDenomination(row.usd_value));line('平台卡',row.masked);line('原上游卡',row.upstream_masked);
  const base={id:row.id,inventoryId:row.inventory_id};
  cancel.onclick=()=>modal.close();modal.onclose=()=>modal.remove();
  document.body.append(modal);modal.showModal();
  try{
   const target=await api('exchange-card',{...base,spareId:0,confirmed:false});
   if(!modal.open)return;
   line('原卡状态',issueNames[target.issue]||'正常可用');
   line('新上游卡',target.masked);line('新卡入库时间',formatAdminTime(target.created_at));
   note.textContent=target.issue?'原卡将绑定至待售平台卡并暂停销售。原平台卡密不变。':'将与待售平台卡交换上游卡，原平台卡密不变。';
   box.parentElement.hidden=false;box.onchange=()=>ok.disabled=!box.checked;
   ok.onclick=async()=>{
    if(!box.checked||ok.disabled)return;
    ok.disabled=cancel.disabled=box.disabled=true;modal.oncancel=e=>e.preventDefault();
    note.textContent='正在复核库存并换卡…';
    try{
     await api('exchange-card',{...base,spareId:target.iid,issue:target.issue,confirmed:true});
     modal.close();$('pendingCards')?.remove();notify('换卡成功，平台卡密保持不变');await load();
    }catch(e){note.textContent=e.message+'。请刷新后核对绑定。';cancel.disabled=false;modal.oncancel=null;}
   };
  }catch(e){note.textContent=e.message;}
 };
 return button;
}
const pendingPage=(status,page,size)=>api('platform-cards-page?status='+status+'&page='+page+'&pageSize='+size);
function setPendingCount(status,total){
 const id='pending-'+status;
 if(!total){$(id)?.remove();return;}
 let item=$(id);
 if(!item){
  item=document.createElement('div');item.id=id;item.className='recharge-success-count pending-count';
  const label=document.createElement('span');label.className='recharge-success-label';label.textContent=pendingCategories[status];
  const button=document.createElement('button');button.type='button';button.setAttribute('aria-haspopup','dialog');
  button.onclick=()=>openPendingCards(status);
  item.append(label,button);$('stats').append(item);
 }
 item.lastChild.textContent=total;
 item.lastChild.setAttribute('aria-label','查看'+pendingCategories[status]+'，共'+total+'张');
}
let pendingLoad=0;
async function refreshPendingCounts(){
 const request=++pendingLoad;
 const groups=Object.keys(pendingCategories);
 const pages=await Promise.all(groups.map(status=>pendingPage(status,1,1)));
 if(request!==pendingLoad || $('dashboard').hidden)return;
 groups.forEach((status,i)=>setPendingCount(status,pages[i].total));
}
function openPendingCards(status){
 const trigger=$('pending-'+status).lastChild;
 $('pendingCards')?.remove();
 const dialog=document.createElement('div');
 dialog.id='pendingCards';dialog.className='upstream-drawer';
 dialog.setAttribute('popover','auto');dialog.setAttribute('role','dialog');
 dialog.setAttribute('aria-labelledby','pendingTitle');
 dialog.innerHTML=`<div class="upstream-drawer-panel">
 <header><h2 id="pendingTitle"></h2><button type="button" class="upstream-drawer-close" aria-label="关闭抽屉">×</button></header>
 <div class="pending-body"></div><p class="upstream-drawer-status" role="status"></p>
 <div class="pending-pages"><button type="button" title="刷新当前绑定">刷新</button><span></span><button type="button">上一页</button><button type="button">下一页</button></div></div>`;
 document.body.append(dialog);
 const title=dialog.querySelector('h2'),body=dialog.querySelector('.pending-body'),note=dialog.querySelector('p');
 const [close,refresh,prev,next]=dialog.querySelectorAll('button');
 const pager=dialog.querySelector('.pending-pages span');
 title.textContent=pendingCategories[status];
 let page=1;
 close.onclick=()=>dialog.hidePopover();
 dialog.ontoggle=e=>{if(e.newState==='closed')dialog.remove();};
 const anchor=trigger.getBoundingClientRect();
 function position(){
  const width=dialog.offsetWidth,height=dialog.offsetHeight;
  dialog.style.left=Math.max(8,Math.min(anchor.left,document.documentElement.clientWidth-width-8))+'px';
  const below=anchor.bottom+8,above=anchor.top-height-8;
  dialog.style.top=Math.max(8,below+height<=innerHeight-8?below:above>=8?above:innerHeight-height-8)+'px';
 }
 function cardCell(row,upstream){
  const cell=document.createElement('div');
  const label=document.createElement('span');label.textContent=upstream?'上游卡':'平台卡';cell.append(label);
  const id=upstream?row.inventory_id:row.id;
  const value=upstream?row.upstream_masked:row.masked;
  if(!id||!value){cell.append('—');return cell;}
  const wrap=document.createElement('span');wrap.className='card-copy-inline';
  const copy=document.createElement('button');copy.type='button';copy.className='copy-card copy-card-icon';
  copy.title=upstream?'复制上游卡':'复制平台卡';
  copy.setAttribute('aria-label',copy.title);copy.innerHTML='<svg xmlns="http://www.w3.org/2000/svg" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="9" y="9" width="13" height="13" rx="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/></svg>';
  copy.onclick=async()=>{
   copy.disabled=true;
   try{
    const data=upstream?await api('card-copy',{kind:'inventory',id:String(id)}):await api('platform-cards',{id,action:'COPY',reason:'复制平台卡'});
    if(!dialog.matches(':popover-open'))return;
    const code=upstream?data.cardCode:data.result;
    if(!code)throw Error('未获取到卡密');
    await navigator.clipboard.writeText(code);
    note.textContent=upstream?'上游卡已复制':'平台卡已复制';
   }catch(e){note.textContent='复制失败：'+e.message;}
   finally{copy.disabled=false;}
  };
  wrap.append(value,copy);cell.append(wrap);return cell;
 }
 async function render(n){
  refresh.disabled=prev.disabled=next.disabled=true;
  note.textContent='正在加载…';body.replaceChildren();pager.textContent='';
  try{
   const data=await pendingPage(status,n,30);
   if(!dialog.matches(':popover-open'))return;
   setPendingCount(status,data.total);
   page=data.page;
   title.textContent=pendingCategories[status]+'（'+data.total+'）';
   for(const row of data.items){
    const item=document.createElement('div');item.className='pending-item';
    const added=document.createElement('div');
    added.append('入库时间',document.createElement('span'));
    added.lastChild.textContent=formatAdminTime(row.upstream_created_at);
    item.append(planBadge(row.usd_value),cardCell(row,false),cardCell(row,true),added);
    if(row.issue_kind){
     const info=document.createElement('div');info.className='issue-label';
     info.textContent=issueNames[row.issue_kind]+' · '+(row.sale_order_no?'在线售出':manuallyIssued(row)?'手动发放':'暂停销售');
     item.append(info);
     for(const [label,value] of [['发现时间',formatAdminTime(row.discovered_at)],['上游订单',row.issue_order_no],['充值账号',row.issue_account]]){
      if(!value)continue;
      const field=document.createElement('div');field.append(label,document.createElement('span'));field.lastChild.textContent=value;item.append(field);
     }
     if(canExchange(row))item.append(exchangeButton(row));
    }
    body.append(item);
   }
   body.scrollTop=0;
   const pages=Math.ceil(data.total/data.pageSize);
   pager.textContent=pages>1?'第 '+page+' / '+pages+' 页':'';
   prev.hidden=next.hidden=pages<=1;
   prev.disabled=page<=1;next.disabled=page>=pages;
   note.textContent=data.total?'':'暂无待兑换的平台卡';
  }catch(e){note.textContent='加载失败：'+e.message;}
  finally{refresh.disabled=false;position();}
 }
 refresh.onclick=()=>render(page);prev.onclick=()=>render(page-1);next.onclick=()=>render(page+1);
 prev.hidden=next.hidden=true;dialog.showPopover();position();render(1);
}
async function load(){try{await loadPlatformStock();await loadShopOrders();await loadAudit();await loadChannelNotes();await loadPlatform();if(!$("stockSection").hidden)await loadInventory();const stats=await api('stats');$('stats').replaceChildren();for(const [k,v]of Object.entries(stats)){if(k!=='SUCCESS')continue;const d=document.createElement('div');d.className='recharge-success-count';const label=document.createElement('div');label.className='recharge-success-label';label.textContent=names[k]||k;const value=document.createElement('div');value.className='recharge-success-value';value.textContent=v;d.append(label,value);$('stats').append(d);}await Promise.all([refreshPendingCounts(),loadOrders()]);}catch(e){$('message').textContent=e.message;}}
$('loginForm').addEventListener('submit',async e=>{e.preventDefault();$('loginButton').disabled=true;try{const data=await api('login',{username:$('username').value.trim(),password:$('password').value,remember:$('remember').checked});$('password').value='';csrf=data.csrf;show(true);$('message').textContent='';await load();}catch(e){$('message').textContent=e.message;}finally{$('loginButton').disabled=false;}});
$('logout').addEventListener('click',async()=>{try{await api('logout',{});csrf='';show(false);$('cards').value='';$('orders').replaceChildren();$('inventory').replaceChildren();}catch(e){$('message').textContent=e.message;}});
$('refresh').addEventListener('click',async()=>{$('refresh').disabled=true;await load();$('refresh').disabled=false;});
$('liuliCheck').addEventListener('submit',async e=>{
 e.preventDefault();
 const button=e.currentTarget.querySelector('button'),out=$('liuliResult'),input=$('liuliKey');
 button.disabled=true;
 out.textContent='正在查询 liuli…';
 const cardKey=input.value.trim();
 input.value='';
 try{
  const d=await api('liuli/verify',{cardKey});
  out.textContent=[d.valid?'验卡通过':'验卡未通过',d.status,d.plan,d.live?'上游充值已开放':'上游充值未开放'].filter(Boolean).join(' · ');
 }catch(error){out.textContent=error.message;}
 finally{button.disabled=false;}
});
$('importForm').addEventListener('submit',async e=>{e.preventDefault();$('add').disabled=true;$('importResult').textContent='正在导入并自动生成平台卡，请稍候…';try{const d=await api('inventory',{cards:$('cards').value,provider:$('importProvider').value,usdValue:Number($('usdValue').value)});$('cards').value='';$('importResult').textContent='新增 '+d.added+' 张，重复 '+d.duplicates+' 张；自动生成平台卡 '+d.generated+' 张，已有映射跳过 '+d.skipped+' 张，未生成 '+d.failed+' 张。'+(d.failed?'系统会自动复核从未发卡的正常库存，核验通过后自动生成，无需重复导入。':'');for(const item of d.failures||[]){const line=document.createElement('span');line.style.display='block';line.textContent='上游库存 #'+item.inventoryId+'：'+item.message;$('importResult').append(line);}await load();}catch(e){$('message').textContent=e.message;}finally{$('add').disabled=false;}});
if($('importProvider')&&$('usdValue')){
 $('importProvider').addEventListener('change',()=>{
  $('usdValue').value=$('importProvider').value==='kami'?'100':'20';
 });
}
for(const opt of $('status').options){const value=opt.value;opt.value=value;opt.textContent=names[value]||value;}
api('session').then(d=>{csrf=d.csrf;show(true);load();}).catch(()=>show(false));

$('togglePassword').addEventListener('click',()=>{const show=$('password').type==='password';$('password').type=show?'text':'password';$('togglePassword').textContent=show?'隐藏':'显示';$('togglePassword').setAttribute('aria-label',show?'隐藏密码':'显示密码');});
function switchAdminView(view){
 const heading=document.getElementById('overview'),stats=document.getElementById('stats'),orders=document.getElementById('orderSection');
 const add=document.getElementById('addSection'),stock=document.getElementById('stockSection'),audit=document.getElementById('auditSection');
 const layout=add.closest('.inventory-layout');
 const mapping=document.getElementById('platformCards').closest('section');

 const container=stock.parentElement;
 container.insertBefore(mapping,stock);container.insertBefore($('cardTabs'),mapping);container.insertBefore(layout,stock.nextSibling);
 if(view==='overview'&&!$('dashboard').hidden)refreshPendingCounts().catch(e=>notify(e.message,true));
 heading.hidden=view!=='overview';stats.hidden=view!=='overview';$('platformStockSection').hidden=view!=='overview';
 orders.hidden=!(view==='overview'||view==='orderSection');
 const paymentOrders=document.getElementById('shopOrdersSection');if(paymentOrders)paymentOrders.hidden=view!=='overview';
 renderCardView(view==='cardManagement');
 $('smsOrdersSection').hidden=view!=='smsOrdersSection';
 $('settingsSection').hidden=view!=='settingsSection';
 if(view==='settingsSection') $('liveQr').src='/api/contact/wechat';
 if(audit)audit.hidden=view!=='auditSection';
 gatewayPanel(view==='gatewaySection');opsPanel(view==='opsSection');
 const labels={opsSection:'服务器管理',gatewaySection:'网关管理',settingsSection:'设置',smsOrdersSection:'Codex 手机号接码',overview:'运营概况',cardManagement:'卡密管理',orderSection:'充值记录',stockSection:'上游卡',mappingSection:'平台卡',addSection:'添加上游卡',auditSection:'操作记录'};
 document.querySelector('.breadcrumb').textContent='/ '+(labels[view]||'工作台');
 document.querySelectorAll('[data-section]').forEach(b=>b.classList.toggle('selected',b.dataset.section===view));
 window.scrollTo({top:0,behavior:'instant'});
 if($('dashboard').hidden)return;
 if(view==='overview')refreshOverviewData();
 if(view==='cardManagement')refreshCardManagement();
 if(view==='orderSection')loadOrders().catch(e=>notify(e.message,true));
 if(view==='auditSection')loadAudit().catch(e=>notify(e.message,true));
 if(view==='smsOrdersSection')loadSmsOrders().catch(e=>notify(e.message,true));
 if(view==='settingsSection')refreshShopSection();
}

async function refreshPageData(loaders){
 const results=await Promise.allSettled(loaders.map(load=>load()));
 const errors=results.filter(result=>result.status==='rejected').map(result=>result.reason.message);
 if(errors.length)notify(errors.join(' '),true);
}

function refreshOverviewData(){
 return refreshPageData([
  loadPlatformStock,
  loadOrders,
  loadShopOrders,
  async()=>{
   const stats=await api('stats');
   const success=Number(stats.SUCCESS)||0;
   const row=document.createElement('div');row.className='recharge-success-count';
   const label=document.createElement('div');label.className='recharge-success-label';label.textContent=names.SUCCESS||'充值成功';
   const value=document.createElement('div');value.className='recharge-success-value';value.textContent=success;
   row.append(label,value);$('stats').replaceChildren(row);
  }
 ]);
}

function refreshCardManagement(){
 return refreshPageData(cardView==='inventory'?[async()=>{await loadChannelNotes();await loadInventory();}]:[loadPlatform,loadChannelNotes]);
}

function refreshShopSection(){
 return refreshPageData([loadShopSettings,loadShopOrders,loadPlatformCopyTemplate,loadChannelNotes]);
}



const smsAdmin=createSmsAdmin(api);
$('auditSection').before(smsAdmin.element);
async function loadSmsOrders(){await smsAdmin.load();}
for(const button of document.querySelectorAll('[data-section]'))button.addEventListener('click',()=>switchAdminView(button.dataset.section));


let platformBusy=false;
let noticeTimer=null;
function notify(message,error=false){const box=$('message');clearTimeout(noticeTimer);box.textContent=message;box.classList.toggle('notice-error',error);}
const noticeBox=$('message');
new MutationObserver(()=>{
 clearTimeout(noticeTimer);
 const message=noticeBox.textContent.trim();
 if(message&&!/^(正在|处理中)/.test(message)){
  noticeTimer=setTimeout(()=>{noticeBox.textContent='';noticeBox.classList.remove('notice-error');},2000);
 }
}).observe(noticeBox,{childList:true,characterData:true,subtree:true});
function choosePlatformRevoke(){
 return new Promise(resolve=>{
  const dialog=document.createElement('dialog');dialog.className='recharge-detail-dialog';dialog.setAttribute('aria-label','注销平台卡');
  const form=document.createElement('form'),heading=document.createElement('h2');heading.textContent='注销平台卡';
  const typeLabel=document.createElement('label');typeLabel.textContent='注销原因';const type=document.createElement('select');type.setAttribute('aria-label','注销原因');for(const [text,value] of [['用户取消','USER_CANCEL'],['测试购买','TEST_PURCHASE'],['其他','OTHER']])type.append(new Option(text,value));typeLabel.append(type);
  const noteLabel=document.createElement('label');noteLabel.textContent='补充说明（选填）';const note=document.createElement('textarea');note.maxLength=180;note.rows=3;note.setAttribute('aria-label','注销补充说明');noteLabel.append(note);
  const hint=document.createElement('p');hint.className='revoke-dialog-hint';hint.textContent='注销后平台卡永久失效。本操作不退款，不会重新上架；支付及充值记录保留。未使用的正常上游卡将解除绑定，可核验后重新发卡。确认过期或失效且无上游订单的卡将自动归档。';
  const submit=document.createElement('button');submit.type='submit';submit.className='primary';submit.textContent='确认注销';const cancel=document.createElement('button');cancel.type='button';cancel.className='secondary';cancel.textContent='取消';
  let done=false;function finish(value){if(done)return;done=true;dialog.close();dialog.remove();resolve(value);}
  cancel.addEventListener('click',()=>finish(null));dialog.addEventListener('cancel',event=>{event.preventDefault();finish(null);});dialog.addEventListener('close',()=>finish(null));
  form.addEventListener('submit',event=>{event.preventDefault();const category=type.options[type.selectedIndex].textContent;finish({type:type.value,reason:category+(note.value.trim()?'：'+note.value.trim():'')});});
  form.className='platform-revoke-form';form.append(heading,typeLabel,noteLabel,hint,cancel,submit);dialog.append(form);document.body.append(dialog);dialog.showModal();
 });
}
async function platformAction(id,action,triggerBtn,saleCopy=false){
 if(action!=='COPY'&&platformBusy)return;
 const labels={FIFO_SWAP:'先进先出换绑',MARK_MANUAL_ISSUE:'手动发放',CLEAR_MANUAL_ISSUE:'撤销手动发放',COPY:'复制',ISSUE:'生成平台卡',REISSUE:'重新发卡',DISABLE:'禁用',ENABLE:'启用',VOID_TEST:'测试订单作废并注销',REVOKE:'注销'};
 const label=labels[action]||action;
 if(action==='VOID_TEST'&&!confirm('仅用于测试购买：确认作废该测试订单并永久注销平台卡？此操作不会退款，也不会重新销售。系统会核验未产生充值订单且上游卡仍未使用。'))return;
 if(action==='CLEAR_MANUAL_ISSUE'&&!confirm('确认撤销手动发放？请确认用户尚未领取此卡，回到库存后可能再次售出。'))return;
 let reason='管理员后台操作：'+label;let revokeType;
 if(action==='REVOKE'){const choice=await choosePlatformRevoke();if(!choice)return;reason=choice.reason;revokeType=choice.type;}
 if(action==='COPY'){
  if(triggerBtn)triggerBtn.disabled=true;
  try {
   const data = await api('platform-cards', {id:Number(id), action:saleCopy?'COPY_FOR_SALE':action, reason});
   try {
    await navigator.clipboard.writeText(data.result);
   } catch {
    throw new Error('请检查浏览器的剪贴板权限后重试');
   }
   notify('已复制');
  } catch (error) {
   notify('复制失败：' + error.message, true);
  }
  finally{if(triggerBtn)triggerBtn.disabled=false;}
  return;
 }
 platformBusy=true;const actionButtons=document.querySelectorAll('#platformCards button:not(:disabled),#inventory button:not(:disabled)');actionButtons.forEach(b=>b.disabled=true);notify('正在'+label+'，请稍候…');
 try{const data=await api('platform-cards',{id:Number(id),action,reason,revokeType});
 if(['ISSUE','REISSUE'].includes(action)){
  try{await navigator.clipboard.writeText(data.result);notify(label+'成功，完整平台卡已复制');}
  catch(e){prompt('操作成功，请手动复制平台卡',data.result);notify(label+'成功；浏览器不支持自动复制，请手动复制');}
 }else{notify(action==='REVOKE'&&data.result==='ARCHIVED'?'注销成功，上游卡已自动归档':label+'成功');}
 try{await load();}catch(e){notify(label+'已成功，但刷新失败，请点击刷新映射',true);}
 }catch(e){notify(label+'失败：'+e.message,true);}
 finally{platformBusy=false;actionButtons.forEach(b=>b.disabled=false);}
}
function manuallyIssued(row) {
 return row.manually_issued === true || Number(row.manually_issued) === 1;
}
function platformCardStatus(row) {
 const source = row.sale_order_no ? '在线售出' : manuallyIssued(row) ? '手动发放' : '';
 let label, tone;
 if (row.state === 'REVOKED') { label='已注销';tone='muted'; }
 else if (row.redemption_source === 'UPSTREAM') { label='上游已使用 · 待核实';tone='upstream'; }
 else if (row.redemption_source === 'UNKNOWN') { label='已兑换 · 待核对';tone='muted'; }

 else if (row.redemption_status === 'SUCCESS') { label='已兑换';tone='success'; }
 else if (row.state === 'DISABLED') { label='已禁用';tone='muted'; }

 else if (row.redemption_status === 'FAILED') { label='充值失败';tone='error'; }
 else if (['MANUAL_REVIEW','SUBMIT_UNKNOWN','UPDATE_REQUIRED'].includes(row.redemption_status)) { label='待核验';tone='warning'; }
 else if (['RESERVED','PENDING_SUBMIT','SUBMITTED','PROCESSING','AWAITING_CONFIRMATION'].includes(row.redemption_status)) { label='充值中';tone='progress'; }
 else if (row.redemption_status) { label='待核验';tone='warning'; }
 else if (row.state !== 'ACTIVE') { label='待核验';tone='warning'; }
 else if (row.sale_order_no) { label='已售出 · 待兑换';tone='issued'; }
 else if (manuallyIssued(row)) { label='已发放 · 待兑换';tone='issued'; }
 else if(row.issue_kind){label='暂停销售';tone='warning';}
 else { label='待售';tone='available'; }
 return {label,tone,source};
}
function platformStatusBadge(row) {
 const status=platformCardStatus(row),container=document.createElement('div');container.className='platform-card-status';
 const badge=document.createElement('span');badge.className='platform-state-badge';badge.dataset.tone=status.tone;badge.textContent=status.label;
 if(row.redemption_status)badge.title='充值状态：'+(names[row.redemption_status]||row.redemption_status);
 container.append(badge);
 if(row.redemption_order_no){
  const details=document.createElement('details');
  const summary=document.createElement('summary');summary.textContent='充值详情';details.append(summary);
  const format=value=>value?new Date(value).toLocaleString('zh-CN',{timeZone:'Asia/Shanghai',hour12:false}):'—';
  for(const [label,value] of [['上游订单号',row.redemption_order_no],['下单时间',format(row.redemption_ordered_at)],['完成时间',format(row.redemption_completed_at)]]){
   const line=document.createElement('div');line.textContent=label+' '+value;details.append(line);
  }
  container.append(details);
 }
 if(status.source){const source=document.createElement('span');source.className='platform-source-tag';source.dataset.source=row.sale_order_no?'online':'manual';source.textContent=status.source;container.append(source);}
 return container;
}
function showUpstreamCard(row, trigger){
 const drawer=document.createElement('div');
 drawer.setAttribute('popover','auto');
 drawer.setAttribute('role','dialog');
 drawer.className='upstream-drawer';
 drawer.setAttribute('aria-labelledby','upstreamDrawerTitle');
 const header=document.createElement('header');
 const title=document.createElement('h2');
 title.id='upstreamDrawerTitle';
 title.textContent='上游卡';
 const close=document.createElement('button');
 close.type='button';
 close.className='upstream-drawer-close';
 close.textContent='×';
 close.setAttribute('aria-label','关闭抽屉');
 close.addEventListener('click',()=>drawer.hidePopover());
 header.append(title,close);

 const card=document.createElement('div');
 card.className='upstream-drawer-card';
 const label=document.createElement('p');
 label.textContent='上游卡密';
 const code=document.createElement('code');
 code.textContent=row.upstream_masked;
 if(row.redemption_status==='SUCCESS')code.className='redeemed-upstream-code';
 const copy=document.createElement('button');
 copy.type='button';
 copy.className='primary';
 copy.textContent='复制上游卡';
 const status=document.createElement('p');
 status.className='upstream-drawer-status';
 status.setAttribute('role','status');
 copy.addEventListener('click',async()=>{
  copy.disabled=true;
  status.textContent='';
  try{
   const data=await api('card-copy',{kind:'inventory',id:String(row.inventory_id)});
   await navigator.clipboard.writeText(data.cardCode);
   status.textContent='上游卡已复制';
  }catch(e){status.textContent='复制失败：'+e.message;}
  finally{copy.disabled=false;}
 });
 card.append(label,code,copy);
 const providerLabels={easysub:'EasySub',liuli:'liuli',charles:'Charles',kami:'Kami',xiaoxin:'小新'};
 const provider=document.createElement('p');
 provider.className='upstream-drawer-provider';
 const providerKey=String(row.upstream_provider||'').trim().toLowerCase();
 const defaultProviderName=Object.hasOwn(providerLabels,providerKey)?providerLabels[providerKey]:row.upstream_provider;
 provider.textContent='上游渠道 '+(channelNotesByProvider.get(providerKey)||defaultProviderName||'未知');
 const panel=document.createElement('div');
 panel.className='upstream-drawer-panel';
 const addedAt=document.createElement('p');
 addedAt.className='upstream-drawer-added';
 addedAt.textContent='入库时间 '+formatAdminTime(row.upstream_created_at);
 panel.append(header,card,provider,addedAt,status);
 drawer.append(panel);
 drawer.addEventListener('toggle',event=>{if(event.newState==='closed')drawer.remove();});
 document.body.append(drawer);
 drawer.showPopover();
 const anchor=trigger.getBoundingClientRect();
 const {width,height}=drawer.getBoundingClientRect();
 const gap=8;
 const left=Math.max(gap,Math.min(anchor.left,document.documentElement.clientWidth-width-gap));
 const above=anchor.top-height-gap;
 const below=anchor.bottom+gap;
 const top=above>=gap?above:Math.max(gap,Math.min(below,document.documentElement.clientHeight-height-gap));
 drawer.style.left=left+'px';
 drawer.style.top=top+'px';
}
async function loadPlatform(){const request=++listRequests.platform;const params=new URLSearchParams({page:listPages.platform,pageSize:listSizes.platform,status:$('platformStateFilter').value,source:$('platformSourceFilter').value,query:$('platformSearch').value.trim()});if($('platformPlanFilter').value)params.set('usdValue',$('platformPlanFilter').value);const data=await api('platform-cards-page?'+params);if(request!==listRequests.platform)return;const rows=data.items;const table=document.createElement('table');const head=document.createElement('tr');for(const name of ['套餐','平台卡','平台卡状态','操作']){const th=document.createElement('th');th.textContent=name;head.append(th);}table.append(head);for(const row of rows){const tr=document.createElement('tr');for(const [column,value] of [row.usd_value,row.masked,null].entries()){const td=document.createElement('td');td.textContent=value;
 if (column === 0) {
  td.replaceChildren(planBadge(value));
 }
 if(column===1){
 const cardCode=document.createElement('span');
 cardCode.textContent=value;
 if(row.redemption_status==='SUCCESS')cardCode.className='redeemed-platform-code';
 else if(row.sale_order_no||manuallyIssued(row))cardCode.className='upstream-mapped-code';
 td.replaceChildren(cardCode);
 const copy=document.createElement('button');copy.type='button';copy.className='copy-card copy-card-icon';copy.title='复制给用户（带模板）';copy.setAttribute('aria-label',copy.title);copy.innerHTML='<svg xmlns="http://www.w3.org/2000/svg" width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="9" y="9" width="13" height="13" rx="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/></svg>';copy.addEventListener('click',()=>platformAction(row.id,'COPY',copy,true));
 const copyForSelf=document.createElement('button');
 copyForSelf.type='button';
 copyForSelf.className='copy-card copy-card-self';
 copyForSelf.textContent='自用';
 copyForSelf.title='自用：仅复制卡密';
 copyForSelf.setAttribute('aria-label',copyForSelf.title);
 copyForSelf.addEventListener('click',()=>platformAction(row.id,'COPY',copyForSelf));
 if(row.issue_kind){copy.disabled=true;copy.title='上游卡异常，暂停发放';}
 td.append(copy,copyForSelf);
 if(row.inventory_id!=null&&row.upstream_masked){
  const toggle=document.createElement('button');
  toggle.type='button';
  toggle.className='copy-card';
  toggle.textContent='查看上游卡';
  toggle.setAttribute('aria-haspopup','dialog');
  toggle.addEventListener('click',()=>showUpstreamCard(row,toggle));
  td.append(toggle);
 }
 }
 if (column === 2) {
  td.replaceChildren(platformStatusBadge(row));
  if(row.issue_kind){
   const issue=document.createElement('div');issue.className='issue-label';
   issue.textContent=issueNames[row.issue_kind];td.append(issue);
  }
 }
 tr.append(td);}const actions=document.createElement('td');
 if (!row.sale_order_no && row.state !== 'REVOKED') {
  const marked=manuallyIssued(row);
  if((!row.issue_kind||marked)&&row.state!=='REDEEMED'&&(!marked || row.redemption_status==null)){const button=document.createElement('button');button.type='button';button.className='copy-card';button.textContent=marked?'撤销发放':'手动发放';button.addEventListener('click',()=>platformAction(row.id,marked?'CLEAR_MANUAL_ISSUE':'MARK_MANUAL_ISSUE'));actions.append(button);}
 }
 if(canExchange(row))actions.append(exchangeButton(row));
 const options=row.state==='REDEEMED'?[]:row.state==='REVOKED'?[['REISSUE','重新发卡']]:[[row.state==='ACTIVE'?'DISABLE':'ENABLE',row.state==='ACTIVE'?'禁用':'启用'],['REVOKE','注销']];for(const [action,label]of options){if(action==='DISABLE'&&row.redemption_status==='SUCCESS')continue;if(action==='REVOKE'&&row.redemption_status==='SUCCESS')continue;const button=document.createElement('button');button.className='copy-card';button.textContent=label;if(action==='REISSUE'&&row.issue_kind){button.disabled=true;button.title='上游卡异常，不能重新发卡';}if(action==='REISSUE'&&row.redemption_status!=null){button.disabled=true;button.title='有历史充值记录，暂不能重新发卡';}if(action==='REVOKE'&&row.redemption_status!=null&&row.redemption_status!=='FAILED'){button.disabled=true;button.title='充值中或结果待核验，暂不能注销';}button.addEventListener('click',()=>platformAction(row.id,action));actions.append(button);}tr.append(actions);table.append(tr);}$('platformCards').replaceChildren(table);if(!rows.length){const empty=document.createElement('p');empty.className='empty-state';empty.textContent='没有符合条件的平台卡';$('platformCards').append(empty);}updatePager('platform',data);}
$('refreshPlatform').addEventListener('click',()=>loadPlatform().catch(e=>$('message').textContent=e.message));

const copyTemplateForm=$('platformCopyTemplateForm');
const copyTemplateInput=$('platformCopyTemplate');
const copyTemplateSave=$('platformCopyTemplateSave');
const copyTemplateReset=$('platformCopyTemplateReset');
const copyTemplateStatus=$('platformCopyTemplateStatus');
const cardPlaceholder='{卡密}';
let copyTemplatePending=false;
let copyTemplateLoaded=false;
function showPlatformCopyPreview(){
 $('platformCopyPreview').textContent=copyTemplateInput.value.replaceAll(cardPlaceholder,'GPT-20USD-EXAMPLE');
}
function setPlatformCopyTemplatePending(pending){
 copyTemplatePending=pending;
 copyTemplateInput.disabled=copyTemplateSave.disabled=pending||!copyTemplateLoaded;
 copyTemplateReset.disabled=pending;
}
async function loadPlatformCopyTemplate(){
 if(copyTemplateLoaded||copyTemplatePending)return;
 setPlatformCopyTemplatePending(true);
 try{
  const data=await api('platform-copy-template');
  copyTemplateLoaded=true;
  copyTemplateInput.value=data.template;
  showPlatformCopyPreview();
 }finally{setPlatformCopyTemplatePending(false);}
}
async function savePlatformCopyTemplate(reset){
 if(copyTemplatePending)return;
 if(!reset&&!copyTemplateInput.value.includes(cardPlaceholder)){
  copyTemplateStatus.textContent='模板必须包含 '+cardPlaceholder;
  copyTemplateInput.focus();
  return;
 }
 setPlatformCopyTemplatePending(true);
 copyTemplateStatus.textContent='';
 try{
  const data=await api('platform-copy-template',reset?{reset:true}:{template:copyTemplateInput.value});
  copyTemplateLoaded=true;
  copyTemplateInput.value=data.template;
  showPlatformCopyPreview();
  copyTemplateStatus.textContent=reset?'已恢复默认模板':'模板已保存';
 }catch(e){copyTemplateStatus.textContent='保存失败：'+e.message;}
 finally{setPlatformCopyTemplatePending(false);}
}
copyTemplateInput.addEventListener('input',showPlatformCopyPreview);
copyTemplateForm.addEventListener('submit',event=>{event.preventDefault();savePlatformCopyTemplate(false);});
copyTemplateReset.addEventListener('click',()=>savePlatformCopyTemplate(true));

async function loadChannelNotes(){
 const rows=await api('channels');const container=$('channelNotes');container.replaceChildren();
 channelNotesByProvider.clear();
 const labels={easysub:'EasySub',liuli:'liuli',charles:'Charles',kami:'Kami',xiaoxin:'Xiaoxin'};
 for(const row of rows){
  channelNotesByProvider.set(String(row.provider).trim().toLowerCase(),String(row.note??'').trim());
  const wrap=document.createElement('div');wrap.className='channel-note-row';
  const title=document.createElement('strong');title.textContent=labels[row.provider]||row.provider;
  const input=document.createElement('input');input.type='text';input.maxLength=200;input.value=row.note||'';input.placeholder='填写渠道备注，仅管理员可见';input.setAttribute('aria-label',title.textContent+'备注');
  const save=document.createElement('button');save.className='secondary';save.textContent='保存';save.addEventListener('click',async()=>{save.disabled=true;try{await api('channels',{provider:row.provider,note:input.value});$('message').textContent='渠道备注已保存';await loadChannelNotes();if(!$('stockSection').hidden)await loadInventory();}catch(e){$('message').textContent=e.message;}finally{save.disabled=false;}});
  wrap.append(title,input,save);container.append(wrap);
  const filterOption=Array.from($('upFilters').elements.provider.options).find(o=>o.value===row.provider);
  if(filterOption)filterOption.textContent=(labels[row.provider]||row.provider)+(row.note?' · '+row.note:'');
  const option=$('importProvider').querySelector('option[value="'+row.provider+'"]');if(option)option.textContent=(labels[row.provider]||row.provider)+(row.note?' · '+row.note:'');
 }
}

async function removeInventory(ids){
 if(inventoryBatchPending)return;
 if(!ids.length){notify('请先勾选库存卡密',true);return;}
 if(!confirm('确认归档 '+ids.length+' 张上游卡？历史记录会保留。有关联订单或有效平台卡时整批拒绝。'))return;
 const reason='管理员后台归档库存';
 inventoryBatchPending = true;
 cancelInventoryBatch.disabled = true;
 const buttons=document.querySelectorAll('#inventory button,#deleteSelected');buttons.forEach(b=>b.disabled=true);notify('正在归档，请稍候…');
 try{const result=await api('inventory-delete',{ids,reason});setInventoryBatchMode(null);await load();notify('归档成功：'+result.deleted+' 张。重新导入相同卡密可恢复库存。');}
 catch(e){notify('归档失败，未完成批量操作：'+e.message,true);}
 finally{inventoryBatchPending=false;cancelInventoryBatch.disabled=false;buttons.forEach(b=>b.disabled=false);}
}
const stockActions = document.querySelector('#stockSection .panel-heading');
const batchDelete = document.createElement('button');
batchDelete.id = 'deleteSelected';
batchDelete.className = 'secondary delete-card';
batchDelete.textContent = '批量归档';
batchDelete.addEventListener('click', () => {
 if (inventoryBatchMode !== 'delete') {
  setInventoryBatchMode('delete');
  return;
 }
 removeInventory(selectedInventoryIds());
});
const cancelInventoryBatch = document.createElement('button');
cancelInventoryBatch.type = 'button';
cancelInventoryBatch.className = 'secondary';
cancelInventoryBatch.textContent = '取消批量操作';
cancelInventoryBatch.hidden = true;
cancelInventoryBatch.addEventListener('click', () => { if (!inventoryBatchPending) setInventoryBatchMode(null); });
stockActions.append(batchDelete, cancelInventoryBatch);

function selectedInventoryIds() {
 return [...document.querySelectorAll('#inventory .inventory-select:checked')].map(input => Number(input.value));
}
function setInventoryBatchMode(mode) {
 inventoryBatchMode = mode;
 document.querySelectorAll('#inventory .inventory-choice').forEach(cell => { cell.hidden = !mode; });
 document.querySelectorAll('#inventory input[type=checkbox]').forEach(input => { input.checked = false; });
 syncInventoryBatchActions();
}


const platformFilters=document.createElement('form');platformFilters.className='platform-filters';
function filterSelect(id,label,options){const wrap=document.createElement('label');wrap.textContent=label;const select=document.createElement('select');select.id=id;for(const [text,value] of options)select.append(new Option(text,value));wrap.append(select);platformFilters.append(wrap);select.addEventListener('change',()=>{listPages.platform=1;loadPlatform().catch(e=>notify(e.message,true));});return select;}
filterSelect('platformPlanFilter','套餐',[['全部套餐',''],['Plus·20$','20'],['Pro·100$','100'],['Pro·200$','200'],['Pro·500$','500']]);
filterSelect('platformStateFilter','状态',[['当前平台卡','CURRENT'],['上游异常','ISSUES'],['全部记录','ALL'],['待售','AVAILABLE'],['已售出·待兑换','SOLD'],['已发放·待兑换','ISSUED'],['充值中','PROCESSING'],['已兑换','SUCCESS'],['充值失败','FAILED'],['待核验','REVIEW'],['已禁用','DISABLED'],['已注销','REVOKED']]);
filterSelect('platformSourceFilter','发放来源',[['全部来源','ALL'],['在线售出','ONLINE'],['手动发放','MANUAL'],['未发放','NONE']]);
const searchLabel=document.createElement('label');searchLabel.className='platform-search';searchLabel.textContent='搜索';const search=document.createElement('input');search.id='platformSearch';search.type='search';search.maxLength=128;search.placeholder='完整平台卡 / 上游卡、脱敏卡号或支付订单号';searchLabel.append(search);platformFilters.append(searchLabel);const searchButton=document.createElement('button');searchButton.type='submit';searchButton.className='secondary';searchButton.textContent='查询';const reset=document.createElement('button');reset.type='button';reset.className='secondary';reset.textContent='重置';platformFilters.append(searchButton,reset);
platformFilters.addEventListener('submit',event=>{event.preventDefault();listPages.platform=1;loadPlatform().catch(e=>notify(e.message,true));});reset.addEventListener('click',()=>{$('platformPlanFilter').value='';$('platformStateFilter').value='CURRENT';$('platformSourceFilter').value='ALL';search.value='';listPages.platform=1;loadPlatform().catch(e=>notify(e.message,true));});$('platformCards').before(platformFilters);
function makePager(kind,host,loadList){const pager=document.createElement('div');pager.className='list-pager';const previous=document.createElement('button');previous.id=kind+'Previous';previous.type='button';previous.className='secondary';previous.textContent='上一页';const info=document.createElement('span');info.id=kind+'PageInfo';info.setAttribute('aria-live','polite');const next=document.createElement('button');next.id=kind+'Next';next.type='button';next.className='secondary';next.textContent='下一页';const size=document.createElement('select');size.setAttribute('aria-label','每页条数');for(const count of ([10,20,50,100]))size.append(new Option('每页 '+count+' 条',count));size.value=String(listSizes[kind]);async function change(delta){listPages[kind]=Math.max(1,listPages[kind]+delta);previous.disabled=true;next.disabled=true;try{await loadList();}catch(e){notify(e.message,true);previous.disabled=false;next.disabled=false;}}previous.addEventListener('click',()=>change(-1));next.addEventListener('click',()=>change(1));size.addEventListener('change',()=>{listSizes[kind]=Number(size.value);listPages[kind]=1;change(0);});pager.append(info,previous,next,size);$(host).after(pager);}
const orderFilters=document.createElement('form');orderFilters.className='platform-filters order-filters';
const orderStatus=$('status');orderStatus.prepend(new Option('全部状态','ALL'));orderStatus.value='ALL';
const statusLabel=document.createElement('label');statusLabel.textContent='充值状态';statusLabel.append(orderStatus);orderFilters.append(statusLabel);
function orderSelect(id,label,options){const wrap=document.createElement('label');wrap.textContent=label;const select=document.createElement('select');select.id=id;for(const [text,value] of options)select.append(new Option(text,value));wrap.append(select);orderFilters.append(wrap);return select;}
orderSelect('orderPlan','套餐',[['全部套餐',''],['Plus·20$','20'],['Pro·100$','100'],['Pro·200$','200'],['Pro·500$','500']]);
orderSelect('orderTimeField','日期依据',[['建单日期','created'],['提交日期','submitted'],['成功日期','succeeded']]);
function orderInput(id,label,type,placeholder,max){const wrap=document.createElement('label');wrap.textContent=label;const input=document.createElement('input');input.id=id;input.type=type;if(placeholder)input.placeholder=placeholder;if(max)input.maxLength=max;wrap.append(input);orderFilters.append(wrap);return input;}
orderInput('orderEmail','账号邮箱','search','完整邮箱或已知脱敏邮箱（精确匹配）',254);
orderInput('orderQuery','平台卡 / 充值订单','search','完整平台卡、脱敏卡号或订单号',128);
orderInput('orderFrom','开始日期','date');orderInput('orderTo','结束日期','date');
const orderSearch=document.createElement('button');orderSearch.type='submit';orderSearch.className='secondary';orderSearch.textContent='查询';const orderReset=document.createElement('button');orderReset.type='button';orderReset.className='secondary';orderReset.textContent='重置';orderFilters.append(orderSearch,orderReset);
function queryOrders(){if($('orderFrom').value&&$('orderTo').value&&$('orderFrom').value>$('orderTo').value){notify('结束日期不能早于开始日期',true);return;}listPages.orders=1;loadOrders().catch(e=>notify(e.message,true));}
orderFilters.addEventListener('submit',event=>{event.preventDefault();queryOrders();});orderReset.addEventListener('click',()=>{orderFilters.reset();$('status').value='ALL';queryOrders();});
const quickDates=document.createElement('div');quickDates.className='order-quick-dates';
for(const [label,days] of [['今天',1],['近 7 天',7],['近 30 天',30],['全部时间',0]]){const button=document.createElement('button');button.type='button';button.className='copy-card';button.textContent=label;button.addEventListener('click',()=>{const today=new Intl.DateTimeFormat('sv-SE',{timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit'}).format(new Date());const start=new Date(today+'T00:00:00Z');start.setUTCDate(start.getUTCDate()-days+1);$('orderFrom').value=days?start.toISOString().slice(0,10):'';$('orderTo').value=days?today:'';queryOrders();});quickDates.append(button);}
const historyNote=document.createElement('p');historyNote.className='recharge-history-note';historyNote.textContent='结束日期包含当天。提交时间为首次提交尝试，成功时间为本系统首次确认成功；旧记录未保存的时间不作推算。仅留有脱敏邮箱的历史记录，无法用完整邮箱精确匹配。';
$('orders').before(orderFilters,quickDates,historyNote);
const detailDialog=document.createElement('dialog');detailDialog.id='rechargeDetailDialog';detailDialog.className='recharge-detail-dialog';const detailHeading=document.createElement('h2');detailHeading.id='rechargeDetailTitle';detailHeading.textContent='充值记录详情';detailDialog.setAttribute('aria-labelledby','rechargeDetailTitle');const detailClose=document.createElement('button');detailClose.type='button';detailClose.className='secondary';detailClose.textContent='关闭';detailClose.addEventListener('click',()=>detailDialog.close());
function isOutsideRechargeDetails(event){
 const {left,right,top,bottom}=detailDialog.getBoundingClientRect();
 return event.target===detailDialog&&(event.clientX<left||event.clientX>=right||event.clientY<top||event.clientY>=bottom);
}
let detailPointerStartedOutside=false;
detailDialog.addEventListener('pointerdown',event=>{detailPointerStartedOutside=isOutsideRechargeDetails(event);});
detailDialog.addEventListener('click',event=>{
 const shouldClose=detailDialog.open&&detailPointerStartedOutside&&isOutsideRechargeDetails(event);
 if(shouldClose&&performance.now()-rechargeDetailsOpenedAt>=300)detailDialog.close();
 detailPointerStartedOutside=false;
});
const detailList=document.createElement('dl');detailDialog.append(detailHeading,detailList,detailClose);document.body.append(detailDialog);
makePager('platform','platformCards',loadPlatform);makePager('inventory','inventory',loadInventory);makePager('orders','orders',loadOrders);


let auditPage=1;
async function loadAudit(){const data=await api('operation-logs?page='+auditPage);const labels={STOCK_CHECK:'库存核验',CARD_EXCHANGE:'更换上游卡',FIFO_REPLACE:'异常补位',FIFO_SWAP:'先进先出换绑',MARK_MANUAL_ISSUE:'标记手动发放',CLEAR_MANUAL_ISSUE:'撤销手动发放',inventory:'添加上游卡','inventory-delete':'删除库存',ISSUE:'生成平台卡',COPY:'复制平台卡',REISSUE:'重新发卡',DISABLE:'禁用平台卡',ENABLE:'启用平台卡',REVOKE:'注销平台卡',BATCH_ISSUE:'批量生成平台卡','card-copy':'复制上游卡',channels:'修改渠道备注','platform-copy-template':'更新待售平台卡复制模板','stock-thresholds':'设置库存预警线','inventory-denomination':'设置额度',logout:'退出登录'};table('auditLogs',['时间','管理员','操作','结果与记录'],data.items.map(r=>[formatAdminTime(r.created_at),r.actor,labels[r.operation]||r.operation,r.details]));$('auditPage').textContent=String(auditPage);$('auditPrevious').disabled=auditPage<=1;$('auditNext').disabled=auditPage*100>=data.total;}
$('auditRefresh').addEventListener('click',()=>loadAudit().catch(e=>notify(e.message,true)));
$('auditPrevious').addEventListener('click',()=>{if(auditPage>1)auditPage--;loadAudit().catch(e=>notify(e.message,true));});
$('auditNext').addEventListener('click',()=>{auditPage++;loadAudit().catch(e=>notify(e.message,true));});

setupStock();
switchAdminView("overview");

// ── 在线购买管理 ──────────────────────────────────────────────────────────

const shopSection=document.createElement('div');shopSection.id='shopSection';
shopSection.innerHTML=
'<div class="page-heading"><div><h1>在线购买</h1><p>易支付配置、套餐管理与订单查看</p></div>'
+'<button id="shopRefresh" class="secondary">↻ 刷新</button></div>'
+'<div class="shop-layout">'
  +'<div class="shop-main">'
    +'<section class="panel">'
      +'<div class="panel-heading"><div><h2>支付配置</h2><p>易支付商户信息</p></div>'
      +'<span id="shopKeyState" class="shop-key-badge"></span></div>'
      +'<form id="shopSettingsForm" class="shop-form">'
        +'<div class="shop-fields">'
          +'<div class="shop-field-group">'
            +'<label class="field-label" for="shopGateway">支付平台地址（HTTPS）</label>'
            +'<input id="shopGateway" type="url" placeholder="https://pay.example.com" required>'
          +'</div>'
          +'<div class="shop-field-group">'
            +'<label class="field-label" for="shopMerchant">商户 ID</label>'
            +'<input id="shopMerchant" autocomplete="off" placeholder="数字商户ID" required>'
          +'</div>'
        +'</div>'
        +'<label class="check shop-enable-toggle"><input id="shopEnabled" type="checkbox"><span>开启在线购买</span></label>'
        +'<div class="shop-form-footer">'
          +'<button id="saveShopSettings" class="primary" type="submit">保存设置 →</button>'
          +'<p id="shopSaveMsg" role="status"></p>'
        +'</div>'
      +'</form>'
    +'</section>'
    +'<section class="panel shop-products-panel">'
      +'<div class="panel-heading"><h2>套餐管理</h2>'
      +'<div class="shop-products-actions">'
        +'<button id="addShopProduct" class="secondary" type="button">＋ 添加套餐</button>'
        +'<button id="saveShopProducts" class="primary" type="button">保存套餐</button>'
      +'</div></div>'
      +'<p id="shopProductSaveMessage" role="status"></p>'
      +'<div id="shopProducts" class="shop-products-grid"></div>'
    +'</section>'
  +'</div>'
  +'<div class="shop-side">'
    +'<section class="panel shop-info-card">'
      +'<div class="panel-heading"><div><h2>配置说明</h2></div></div>'
      +'<div class="shop-info-body">'
        +'<div class="shop-info-item"><span class="shop-info-icon">🔑</span>'
          +'<div><b>商户密钥</b><p>通过 <code>PAYMENT_MERCHANT_KEY</code> 环境变量配置，不在此界面输入</p></div>'
        +'</div>'
        +'<div class="shop-info-item"><span class="shop-info-icon">🔔</span>'
          +'<div><b>回调地址</b><p>在易支付后台将异步通知地址设为：<br><code>/api/shop/notify</code></p></div>'
        +'</div>'
        +'<div class="shop-info-item"><span class="shop-info-icon">💡</span>'
          +'<div><b>使用流程</b><p>填写配置 → 添加套餐 → 勾选开启 → 保存</p></div>'
        +'</div>'
      +'</div>'
    +'</section>'
  +'</div>'
+'</div>'
+'<section class="panel">'
  +'<div class="panel-heading"><div><h2>支付记录</h2><p>最近的在线购买记录</p></div>'
  +'<button id="shopOrdersRefresh" class="secondary" type="button">↻ 刷新订单</button></div>'
  +'<div id="shopOrders" class="scroll"></div>'
+'</section>';
$('settingsSection').prepend(shopSection);
// Show payment orders above recharge orders in the overview.
const shopOrdersPanel=shopSection.querySelector('#shopOrders').closest('section');
const shopProductsPanel=shopSection.querySelector('#shopProducts').closest('section');
const shopSettingsPanel=shopSection.querySelector('#shopSettingsForm').closest('section');
const shopLayout=shopSection.querySelector('.shop-layout');
shopOrdersPanel.id='shopOrdersSection';
document.getElementById('orderSection').before(shopOrdersPanel);
shopSection.append(shopProductsPanel);
const paymentSection=document.createElement('div');
paymentSection.id='paymentSection';
paymentSection.append(shopLayout);
$('contactSection').before(paymentSection);




let shopConfig=null,shopSaving=false;

function shopMsg2(text,err){const el=document.getElementById('shopSaveMsg');el.textContent=text;el.classList.toggle('shop-save-error',Boolean(err));}

async function loadShopSettings(){
  const v=await api('shop/settings');shopConfig=v;
  document.getElementById('shopGateway').value=v.gateway||'';
  document.getElementById('shopMerchant').value=v.merchantId||'';
  const keyBadge=document.getElementById('shopKeyState');keyBadge.textContent=v.keyConfigured?'✓ 密钥已配置':'✗ 未配置密钥';keyBadge.className='shop-key-badge '+(v.keyConfigured?'ok':'warn');
  document.getElementById('shopEnabled').checked=v.enabled;
  renderShopProducts(v.products||[]);
}

function productCard(p,idx){
 const div=document.createElement('div');div.className='shop-product-card';div.dataset.idx=idx;div.dataset.productId=p.id?String(p.id):'';
 const heading=document.createElement('div');heading.className='product-card-heading';
 const title=document.createElement('strong');title.textContent=p.id?'套餐 #'+p.id:'新套餐';
 const actions=document.createElement('div');actions.className='product-card-actions';
 const toggle=document.createElement('label');toggle.className='product-enable-row';
 const enabled=document.createElement('input');enabled.type='checkbox';enabled.dataset.field='enabled';enabled.checked=p.enabled===undefined||Boolean(p.enabled);
 const caption=document.createElement('span');caption.textContent='上架';
 toggle.append(enabled,caption);
 const remove=document.createElement('button');remove.className='product-remove';remove.type='button';remove.textContent='删除';
 remove.setAttribute('aria-label','删除'+title.textContent);
 actions.append(toggle,remove);heading.append(title,actions);div.append(heading);

 const details=document.createElement('div');details.className='product-editor-details';
 function field(label,element,parent=div){
  const wrap=document.createElement('label');wrap.className='product-editor-field';
  const text=document.createElement('span');text.textContent=label;
  wrap.append(text,element);parent.append(wrap);
 }
 function input(type,name,value,placeholder){const el=document.createElement('input');el.type=type;el.dataset.field=name;el.value=value;el.placeholder=placeholder;return el;}
 field('套餐名称',input('text','name',p.name||'','例如：ChatGPT Plus · $20'));
 const amount=document.createElement('select');amount.dataset.field='usdValue';for(const value of [20,100,200,500])amount.append(new Option(formatDenomination(value), String(value)));amount.value=String(p.usd_value??p.usdValue??20);field('平台卡额度',amount,details);
 const price=input('number','priceYuan',((p.price_cents??p.priceCents??0)/100)||'','99.00');price.min='0.01';price.step='0.01';field('售价（元）',price,details);
 const sort=input('number','sortOrder',p.sort_order??p.sortOrder??0,'0');sort.min='0';sort.step='1';sort.title='数值越小，展示越靠前';field('展示顺序',sort,details);
 div.append(details);
 const warranty=document.createElement('textarea');warranty.dataset.field='warrantyPolicy';warranty.maxLength=1000;warranty.rows=2;warranty.value=p.warranty_policy??p.warrantyPolicy??'';warranty.placeholder='填写质保范围、期限及售后说明';field('质保政策',warranty);
 remove.addEventListener('click',async()=>{if(!p.id){div.remove();return;}if(!confirm('确认删除这个套餐？'))return;remove.disabled=true;try{await apiDelete('shop/products/'+p.id);await loadShopSettings();shopMsg2('套餐已删除');}catch(e){shopMsg2(e.message,true);}finally{remove.disabled=false;}});
 return div;
}

function renderShopProducts(products){
  const box=document.getElementById('shopProducts');box.replaceChildren();
  products.forEach((p,i)=>box.append(productCard(p,i)));
}

document.getElementById('addShopProduct').addEventListener('click',()=>{
  const box=document.getElementById('shopProducts');
  const card=productCard({name:'',usd_value:'',price_cents:'',sort_order:0,enabled:true},box.children.length);
  box.append(card);
  card.querySelector('[data-field="name"]').focus();
});

function collectShopProducts(){
 return [...document.getElementById('shopProducts').children].map((card,index)=>{
 const get=field=>card.querySelector('[data-field="'+field+'"]');
 const product={id:card.dataset.productId?Number(card.dataset.productId):null,name:get('name').value.trim(),usdValue:Number(get('usdValue').value),priceCents:Math.round(Number(get('priceYuan').value)*100),enabled:get('enabled').checked,sortOrder:Number(get('sortOrder').value),warrantyPolicy:get('warrantyPolicy').value.trim()};
 if(!product.name)throw Error('第 '+(index+1)+' 个套餐：请填写产品名称');
 if(![20,100,200,500].includes(product.usdValue))throw Error('第 '+(index+1)+' 个套餐：额度请选择 20、100、200 或 500');
 if(!/^\d+(\.\d{1,2})?$/.test(get('priceYuan').value)||!Number.isSafeInteger(product.priceCents)||product.priceCents<1)throw Error('第 '+(index+1)+' 个套餐：请输入大于 0 的价格，最多两位小数');
 if(!Number.isSafeInteger(product.sortOrder)||product.sortOrder<0)throw Error('第 '+(index+1)+' 个套餐：排序须为非负整数');
 return product;
 });
}
const saveProducts=document.getElementById('saveShopProducts');
const productMessage=document.getElementById('shopProductSaveMessage');
saveProducts.addEventListener('click',async()=>{
 if(shopSaving)return;shopSaving=true;saveProducts.disabled=true;productMessage.textContent='正在保存套餐…';
 try{const products=collectShopProducts();if(!products.length)throw Error('请先添加套餐');await api('shop/products',products);await loadShopSettings();productMessage.textContent='套餐已保存，刷新页面后仍会保留。';productMessage.classList.remove('save-error');}
 catch(e){productMessage.textContent='套餐未保存：'+e.message;productMessage.classList.add('save-error');}
 finally{shopSaving=false;saveProducts.disabled=false;}
});
document.getElementById('shopSettingsForm').addEventListener('submit',async e=>{
 e.preventDefault();if(shopSaving)return;if(!shopConfig){shopMsg2('配置尚未加载，请先刷新',true);return;}
 shopSaving=true;document.getElementById('saveShopSettings').disabled=true;shopMsg2('正在保存…');
 try{
 const products=collectShopProducts();
 const v=await api('shop/settings',{gateway:document.getElementById('shopGateway').value.trim(),merchantId:document.getElementById('shopMerchant').value.trim(),enabled:document.getElementById('shopEnabled').checked,version:shopConfig.version});
 shopConfig=v;
 if(products.length)await api('shop/products',products);
 await loadShopSettings();shopMsg2('支付配置与套餐已保存。');
 }catch(e){shopMsg2('保存未完成：'+e.message,true);}
 finally{shopSaving=false;document.getElementById('saveShopSettings').disabled=false;}
});

async function loadShopOrders(signal){
  const request=++listRequests.shop;
  const params=new URLSearchParams({page:listPages.shop,pageSize:listSizes.shop});
  const v=await api('shop/orders?'+params,undefined,signal);
  if(request!==listRequests.shop)return;
  updatePager('shop',v);
  const tbody=document.getElementById('shopOrders');tbody.replaceChildren();
  const completed=v.items||[];
  if(!completed.length){const p=document.createElement('p');p.style.color='#8a99b0';p.textContent='暂无已完成的支付记录';tbody.append(p);return;}
  const tbl=document.createElement('table');tbl.className='orders';
  const thead=document.createElement('tr');
  ['套餐','金额','支付方式','状态','平台卡','创建时间'].forEach(h=>{const th=document.createElement('th');th.textContent=h;thead.append(th);});tbl.append(thead);
  for(const p of completed){
    const tr=document.createElement('tr');
    const stateText={UNPAID:'待付款',PAID_WAIT_CARD:'已付款待分卡',READY:'已完成'}[p.state]||p.state;
    [p.usd_value,'¥'+((p.price_cents||0)/100).toFixed(2),p.pay_type==='wxpay'?'微信':'支付宝',stateText].forEach((val,index)=>{const td=document.createElement('td');if(index===0)td.append(planBadge(val));else td.textContent=val??'—';tr.append(td);});
    const cardTd=document.createElement('td');
    if(p.card_masked)cardTd.textContent=p.card_masked;
    if(p.card_code){const wrap=document.createElement('span');wrap.className='card-copy-inline';const code=document.createElement('span');code.textContent=p.card_masked||'****';const btn=document.createElement('button');btn.type='button';btn.className='copy-card copy-card-icon';btn.title='复制平台卡';btn.setAttribute('aria-label','复制平台卡');btn.innerHTML='<svg xmlns="http://www.w3.org/2000/svg" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="9" y="9" width="13" height="13" rx="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/></svg>';btn.addEventListener('click',async()=>{btn.disabled=true;try{await navigator.clipboard.writeText(p.card_code);btn.title='已复制';notify('平台卡已复制');setTimeout(()=>{btn.title='复制平台卡';},1800);}catch{prompt('请手动复制平台卡',p.card_code);}finally{btn.disabled=false;}});wrap.append(code,btn);cardTd.replaceChildren(wrap);}
    tr.append(cardTd);
    const timeTd=document.createElement('td');timeTd.textContent=formatAdminTime(p.created_at);tr.append(timeTd);
    tbl.append(tr);
  }
  tbody.append(tbl);
}

document.getElementById('shopRefresh').addEventListener('click',()=>loadShopSettings().catch(e=>shopMsg2(e.message,true)));
makePager('shop','shopOrders',loadShopOrders);
async function refreshShopOrders(){
 const button=document.getElementById('shopOrdersRefresh');if(button.disabled)return;
 const original=button.textContent;button.disabled=true;button.textContent='刷新中…';button.setAttribute('aria-busy','true');
 const controller=new AbortController();const timer=setTimeout(()=>controller.abort(),20000);
 try{await loadShopOrders(controller.signal);}
 catch(e){notify(e.name==='AbortError'?'刷新订单超时，请稍后重试':'刷新订单失败：'+e.message,true);}
 finally{clearTimeout(timer);button.disabled=false;button.textContent=original;button.removeAttribute('aria-busy');}
}
document.getElementById('shopOrdersRefresh').addEventListener('click',refreshShopOrders);

async function apiDelete(path){
  const r=await fetch('/api/'+path,{method:'DELETE',headers:{'Content-Type':'application/json','X-CSRF-Token':csrf},credentials:'same-origin',cache:'no-store'});
  const d=await r.json();if(r.status===401)show(false);if(!r.ok||!d.ok)throw Error(d.error||'请求失败');return d.data;
}

function syncInventoryBatchActions() {
 const count = selectedInventoryIds().length;
 batchDelete.hidden = inventoryBatchMode === 'issue';
 batchDelete.textContent = inventoryBatchMode === 'delete' ? '归档选中（' + count + '）' : '批量归档';
 cancelInventoryBatch.hidden = !inventoryBatchMode;
}
document.getElementById('inventory').addEventListener('change',syncInventoryBatchActions);
new MutationObserver(syncInventoryBatchActions).observe(document.getElementById('inventory'),{childList:true,subtree:true});
syncInventoryBatchActions();

function clearContactDraft(){
 $('contactForm').reset();
 $('pendingQr').hidden=true;
 $('qrSave').disabled=true;
 $('qrStatus').textContent='';
}
$('qrFile').onchange=async function(){
 const file=this.files[0];
 $('qrSave').disabled=true;
 $('pendingQr').hidden=true;
 $('qrStatus').textContent='';
 if(!file)return;
 try{
  if(!['image/png','image/jpeg'].includes(file.type)||file.size>1048576)
   throw Error('请上传不超过 1 MB 的 PNG 或 JPG 图片');
  const bitmap=await createImageBitmap(file,{imageOrientation:'none'});
  try{
   if(this.files[0]!==file)return;
   if(Math.max(bitmap.width,bitmap.height)>2048)throw Error('图片宽高不能超过 2048 像素');
   const ctx=$('qrPreview').getContext('2d');
   const scale=400/Math.max(bitmap.width,bitmap.height);
   const w=bitmap.width*scale,h=bitmap.height*scale;
   ctx.clearRect(0,0,400,400);
   ctx.drawImage(bitmap,(400-w)/2,(400-h)/2,w,h);
   $('pendingQr').hidden=false;
   $('qrSave').disabled=false;
  }finally{bitmap.close();}
 }catch(e){if(this.files[0]===file)$('qrStatus').textContent=e instanceof DOMException?'无法读取图片，请重新选择':e.message;}
};
async function updateContact(reset){
 if(reset&&!confirm('恢复默认二维码将替换当前图片，确定继续吗？'))return;
 const file=$('qrFile').files[0];
 if(!reset&&(!file||$('qrSave').disabled))return;
 $('qrFile').disabled=$('qrReset').disabled=$('qrSave').disabled=true;
 $('qrStatus').textContent='正在保存…';
 try{
  if(reset)await api('contact-qr-reset',{});
  else{
   const image=await new Promise((resolve,reject)=>{
    const reader=new FileReader();
    reader.onload=()=>resolve(reader.result.split(',')[1]);
    reader.onerror=()=>reject(Error('图片读取失败'));
    reader.readAsDataURL(file);
   });
   await api('contact-qr',{image});
  }
  clearContactDraft();
  $('liveQr').src='/api/contact/wechat?v='+Date.now();
  $('qrStatus').textContent=reset?'已恢复默认二维码':'二维码已更新';
 }catch(e){$('qrStatus').textContent=e.message;}
 finally{
  $('qrFile').disabled=$('qrReset').disabled=false;
  $('qrSave').disabled=$('pendingQr').hidden;
 }
}
$('contactForm').onsubmit=e=>{e.preventDefault();updateContact(false);};
$('qrReset').onclick=()=>updateContact(true);

'use strict';
const $=id=>document.getElementById(id);let csrf='';
const names={RESERVED:'校验中',AWAITING_CONFIRMATION:'待确认',UPDATE_REQUIRED:'需换卡',SUCCESS:'充值成功',MANUAL_REVIEW:'待人工核验',SUBMIT_UNKNOWN:'结果待核验',PENDING_SUBMIT:'待提交',SUBMITTED:'已受理',PROCESSING:'充值中',FAILED:'失败'};
async function api(path,body){const r=await fetch('/api/console/'+path,{method:body===undefined?'GET':'POST',headers:{'Content-Type':'application/json','X-CSRF-Token':csrf},body:body===undefined?undefined:JSON.stringify(body),credentials:'same-origin',cache:'no-store'});const d=await r.json();if(r.status===401)show(false);if(!r.ok||!d.ok)throw Error(d.error||'请求失败');return d.data;}
function show(ok){$('authLoading').hidden=true;$('login').hidden=ok;$('dashboard').hidden=!ok;$('logout').hidden=!ok;document.title=ok?'运营工作台 · 自助充值':'管理员登录 · 自助充值';}
function table(target,headers,rows){
 const t=document.createElement('table'),thead=document.createElement('thead'),head=document.createElement('tr'),tbody=document.createElement('tbody');
 for(const h of headers){const cell=document.createElement('th');cell.textContent=h;head.append(cell);}if(target==='inventory'){const th=document.createElement('th');const all=document.createElement('input');all.type='checkbox';all.setAttribute('aria-label','全选库存');all.addEventListener('change',()=>{document.querySelectorAll('.inventory-select').forEach(c=>c.checked=all.checked);});th.append(all);head.prepend(th);}thead.append(head);t.append(thead);
 for(const row of rows){const tr=document.createElement('tr');if(target==='inventory'){const td=document.createElement('td');const check=document.createElement('input');check.type='checkbox';check.className='inventory-select';check.value=row[0];check.setAttribute('aria-label','选择库存 '+row[0]);td.append(check);tr.append(td);}for(let i=0;i<(target==='inventory'?4:row.length);i++){const td=document.createElement('td');if(target==='orders'&&i===1){const badge=document.createElement('span');badge.className='status-badge'+(row[i]==='充值成功'?' success':'');badge.textContent=row[i]??'—';td.append(badge);}else{td.textContent=row[i]??'—';}
 if(target==='inventory'&&i===1&&row[4]){
 const code=document.createElement('span');code.className='upstream-mapped-code';code.textContent=row[i];code.title='已生成平台卡密；不代表上游卡密已充值';
 const badge=document.createElement('span');badge.className='upstream-mapped-label';badge.textContent='已生成平台卡密';td.replaceChildren(code);
 }
 if(target==='inventory'&&i===1){const del=document.createElement('button');del.className='copy-card delete-card';del.textContent='删除';del.addEventListener('click',()=>removeInventory([Number(row[0])]));td.append(del);const type=document.createElement('button');type.className='copy-card';type.textContent='设置额度';type.addEventListener('click',async()=>{const raw=prompt('输入额度：20、100、200 或 500');if(raw===null)return;type.disabled=true;try{await api('inventory-denomination',{id:Number(row[0]),value:Number(raw)});notify('额度设置成功');}catch(e){notify('设置失败：'+e.message,true);}finally{type.disabled=false;}});td.append(type);const issue=document.createElement('button');issue.className='copy-card';issue.textContent='生成平台卡';issue.addEventListener('click',()=>platformAction(row[0],'ISSUE'));td.append(issue);}
 if((target==='orders'&&i===2)||(target==='inventory'&&i===1)){
  const button=document.createElement('button');button.type='button';button.className='copy-card';button.title='复制卡密';button.innerHTML='<svg xmlns="http://www.w3.org/2000/svg" width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="9" y="9" width="13" height="13" rx="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/></svg>';
  button.addEventListener('click',async()=>{button.disabled=true;try{
   const data=await api('card-copy',{kind:target==='orders'?'order':'inventory',id:String(row[0])});
   await navigator.clipboard.writeText(data.cardCode);button.title='已复制';setTimeout(()=>{button.title='复制卡密';},1800);
  }catch(e){$('message').textContent='复制失败：'+e.message;}finally{button.disabled=false;}});td.append(button);
 }tr.append(td);}tbody.append(tr);}t.append(tbody);
 if(!rows.length){const empty=document.createElement('div');empty.className='empty-state';empty.textContent=target==='orders'?'此状态下暂无订单':'还没有卡密，添加后将在这里显示';$(target).replaceChildren(t,empty);}else{$(target).replaceChildren(t);}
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
async function load(){try{await loadAudit();await loadChannelNotes();await loadPlatform();const stats=await api('stats');$('stats').replaceChildren();for(const [k,v]of Object.entries(stats)){const d=document.createElement('div');d.className='stat';d.dataset.state=k;const label=document.createElement('div');label.className='stat-label';label.textContent=names[k]||k;const marker=document.createElement('span');marker.className='stat-marker';marker.textContent='◈';label.append(marker);const value=document.createElement('div');value.className='stat-value';value.textContent=v;d.append(label,value);$('stats').append(d);}const orders=await api('orders?status='+encodeURIComponent($('status').value));table('orders',['订单号','状态','卡密','套餐','账号','更新时间（北京时间）'],orders.map(o=>[o.orderNo,names[o.status]||o.status,o.cardMasked,o.productName,o.emailMasked,formatAdminTime(o.updatedAt)]));const inventory=await api('inventory');table('inventory',['编号','卡密','渠道','添加时间（北京时间）'],inventory.map(o=>[o.id,o.masked,o.provider,formatAdminTime(o.created_at),o.platform_mapped===true||Number(o.platform_mapped)===1]));}catch(e){$('message').textContent=e.message;}}
$('loginForm').addEventListener('submit',async e=>{e.preventDefault();$('loginButton').disabled=true;try{const data=await api('login',{username:$('username').value.trim(),password:$('password').value,remember:$('remember').checked});$('password').value='';csrf=data.csrf;show(true);$('message').textContent='';await load();}catch(e){$('message').textContent=e.message;}finally{$('loginButton').disabled=false;}});
$('logout').addEventListener('click',async()=>{try{await api('logout',{});csrf='';show(false);$('cards').value='';$('orders').replaceChildren();$('inventory').replaceChildren();}catch(e){$('message').textContent=e.message;}});
$('refresh').addEventListener('click',async()=>{$('refresh').disabled=true;await load();$('refresh').disabled=false;});$('status').addEventListener('change',load);
$('importForm').addEventListener('submit',async e=>{e.preventDefault();$('add').disabled=true;try{const d=await api('inventory',{cards:$('cards').value,provider:$('importProvider').value,usdValue:Number($('usdValue').value)});$('cards').value='';$('importResult').textContent='新增 '+d.added+' 张，重复 '+d.duplicates+' 张';await load();}catch(e){$('message').textContent=e.message;}finally{$('add').disabled=false;}});
for(const opt of $('status').options){const value=opt.value;opt.value=value;opt.textContent=names[value]||value;}
api('session').then(d=>{csrf=d.csrf;show(true);load();}).catch(()=>show(false));

$('togglePassword').addEventListener('click',()=>{const show=$('password').type==='password';$('password').type=show?'text':'password';$('togglePassword').textContent=show?'隐藏':'显示';$('togglePassword').setAttribute('aria-label',show?'隐藏密码':'显示密码');});
function switchAdminView(view){
 const heading=document.getElementById('overview'),stats=document.getElementById('stats'),orders=document.getElementById('orderSection');
 const add=document.getElementById('addSection'),stock=document.getElementById('stockSection'),audit=document.getElementById('auditSection');
 const layout=add.closest('.inventory-layout');
 const mapping=document.getElementById('platformCards').closest('section');
 const notes=document.getElementById('channelNotes').closest('section');
 const container=stock.parentElement;
 container.insertBefore(mapping,stock);container.insertBefore(layout,stock.nextSibling);container.insertBefore(notes,layout.nextSibling);
 heading.hidden=view!=='overview';stats.hidden=view!=='overview';
 orders.hidden=!(view==='overview'||view==='orderSection');
 layout.hidden=view!=='cardManagement';
 stock.hidden=view!=='cardManagement';mapping.hidden=view!=='cardManagement';notes.hidden=view!=='cardManagement';
 if(audit)audit.hidden=view!=='auditSection';
 const shop=document.getElementById('shopSection');if(shop)shop.hidden=view!=='shopSection';
 const labels={overview:'运营概况',cardManagement:'卡密管理',orderSection:'订单记录',stockSection:'上游库存',mappingSection:'平台卡映射',channelSection:'渠道备注',addSection:'添加卡密',auditSection:'操作记录',shopSection:'在线购买'};
 document.querySelector('.breadcrumb').textContent='/ '+(labels[view]||'工作台');
 document.querySelectorAll('[data-section]').forEach(b=>b.classList.toggle('selected',b.dataset.section===view));
 window.scrollTo({top:0,behavior:'instant'});
 if(view==='shopSection')loadShopSettings().catch(e=>{const el=document.getElementById('shopSaveMsg');if(el){el.textContent=e.message;el.style.color='#b56a68';}});
}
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
async function platformAction(id,action,triggerBtn,withTemplate=false){
 if(action!=='COPY'&&platformBusy)return;
 const labels={COPY:'复制',ISSUE:'生成平台卡',REISSUE:'重新发卡',DISABLE:'禁用',ENABLE:'启用',VOID_TEST:'测试订单作废并注销',REVOKE:'注销'};
 const label=labels[action]||action;
 if(action==='VOID_TEST'&&!confirm('仅用于测试购买：确认作废该测试订单并永久注销平台卡密？此操作不会退款，也不会重新销售。系统会核验未产生充值订单且上游卡仍未使用。'))return;
 if(action==='REVOKE'&&!confirm('确认注销该平台卡？注销后旧卡永久失效。'))return;
 const reason='管理员后台操作：'+label;
 if(action==='COPY'){
  if(triggerBtn)triggerBtn.disabled=true;
  try{const data=await api('platform-cards',{id:Number(id),action,reason});
  const text = withTemplate ? '官方独享账号自助充值网站 recharge.gptxr.net，卡密：' + data.result : data.result;
  try{await navigator.clipboard.writeText(text);notify('已复制');}
  catch(e){prompt('请手动复制平台卡',data.result);}
  }catch(e){notify('复制失败：'+e.message,true);}
  finally{if(triggerBtn)triggerBtn.disabled=false;}
  return;
 }
 platformBusy=true;document.querySelectorAll('#platformCards button,#inventory button').forEach(b=>b.disabled=true);notify('正在'+label+'，请稍候…');
 try{const data=await api('platform-cards',{id:Number(id),action,reason});
 if(['ISSUE','REISSUE'].includes(action)){
  try{await navigator.clipboard.writeText(data.result);notify(label+'成功，完整平台卡已复制');}
  catch(e){prompt('操作成功，请手动复制平台卡',data.result);notify(label+'成功；浏览器不支持自动复制，请手动复制');}
 }else{notify(label+'成功');}
 try{await load();}catch(e){notify(label+'已成功，但刷新失败，请点击刷新映射',true);}
 }catch(e){notify(label+'失败：'+e.message,true);}
 finally{platformBusy=false;document.querySelectorAll('#platformCards button,#inventory button').forEach(b=>b.disabled=false);}
}
async function loadPlatform(){const allRows=await api('platform-cards?includeRevoked=true');const filter=document.getElementById('platformStateFilter');const mode=filter?filter.value:'CURRENT';const rows=allRows.filter(row=>mode==='ALL'||(mode==='REVOKED'?row.state==='REVOKED':row.state!=='REVOKED'));const table=document.createElement('table');const head=document.createElement('tr');for(const name of ['编号','平台卡','上游卡','使用状态','销售状态','支付订单','前卡编号','操作']){const th=document.createElement('th');th.textContent=name;head.append(th);}table.append(head);for(const row of rows){const tr=document.createElement('tr');for(const [column,value] of [row.id,row.masked,row.upstream_masked,{ACTIVE:'启用',DISABLED:'禁用',REVOKED:'已注销'}[row.state],row.sale_order_no?'已售出':'未售出',row.sale_order_no||'—',row.previous_id||'—'].entries()){const td=document.createElement('td');td.textContent=value;if(column===1){const copy=document.createElement('button');copy.type='button';copy.className='copy-card';copy.title='复制给用户（带模板）';copy.setAttribute('aria-label',copy.title);copy.innerHTML='<svg xmlns="http://www.w3.org/2000/svg" width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="9" y="9" width="13" height="13" rx="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/></svg>';copy.addEventListener('click',()=>platformAction(row.id,'COPY',copy,true));
 const copyForSelf=document.createElement('button');
 copyForSelf.type='button';
 copyForSelf.className='copy-card copy-card-self';
 copyForSelf.textContent='自用';
 copyForSelf.title='自用：仅复制卡密';
 copyForSelf.setAttribute('aria-label',copyForSelf.title);
 copyForSelf.addEventListener('click',()=>platformAction(row.id,'COPY',copyForSelf));
 td.append(copy,copyForSelf);}tr.append(td);}const actions=document.createElement('td');const options=row.state==='REVOKED'?[['REISSUE','重新发卡']]:[[row.state==='ACTIVE'?'DISABLE':'ENABLE',row.state==='ACTIVE'?'禁用':'启用'],['REVOKE','注销']];for(const [action,label]of options){const button=document.createElement('button');button.className='copy-card';button.textContent=label;if(row.sale_order_no&&(action==='REVOKE'||action==='REISSUE')){button.disabled=true;button.title='已售出卡密不可注销或重新发卡';}button.addEventListener('click',()=>platformAction(row.id,action));actions.append(button);}if(row.sale_order_no&&row.state!=='REVOKED'){const testVoid=document.createElement('button');testVoid.className='copy-card delete-card';testVoid.textContent='作废测试订单';testVoid.addEventListener('click',()=>platformAction(row.id,'VOID_TEST'));actions.append(testVoid);}tr.append(actions);table.append(tr);}$('platformCards').replaceChildren(table);}
$('refreshPlatform').addEventListener('click',()=>loadPlatform().catch(e=>$('message').textContent=e.message));

async function loadChannelNotes(){
 const rows=await api('channels');const container=$('channelNotes');container.replaceChildren();
 const labels={charles:'Charles',kami:'Kami',xiaoxin:'Xiaoxin'};
 for(const row of rows){
  const wrap=document.createElement('div');wrap.className='channel-note-row';
  const title=document.createElement('strong');title.textContent=labels[row.provider]||row.provider;
  const input=document.createElement('input');input.type='text';input.maxLength=200;input.value=row.note||'';input.placeholder='填写渠道备注，仅管理员可见';input.setAttribute('aria-label',title.textContent+'备注');
  const save=document.createElement('button');save.className='secondary';save.textContent='保存';save.addEventListener('click',async()=>{save.disabled=true;try{await api('channels',{provider:row.provider,note:input.value});$('message').textContent='渠道备注已保存';await loadChannelNotes();}catch(e){$('message').textContent=e.message;}finally{save.disabled=false;}});
  wrap.append(title,input,save);container.append(wrap);
  const option=$('importProvider').querySelector('option[value="'+row.provider+'"]');if(option)option.textContent=(labels[row.provider]||row.provider)+(row.note?' · '+row.note:'');
 }
}

async function removeInventory(ids){
 if(!ids.length){notify('请先勾选库存卡密',true);return;}
 if(!confirm('确认删除 '+ids.length+' 张库存卡密？历史记录会保留。有关联订单或有效平台卡时整批拒绝。'))return;
 const reason='管理员后台删除库存';
 const buttons=document.querySelectorAll('#inventory button,#deleteSelected');buttons.forEach(b=>b.disabled=true);notify('正在删除，请稍候…');
 try{const result=await api('inventory-delete',{ids,reason});await load();notify('删除成功：'+result.deleted+' 张。重新导入相同卡密可恢复库存。');}
 catch(e){notify('删除失败，未完成批量操作：'+e.message,true);}
 finally{buttons.forEach(b=>b.disabled=false);}
}
const batchDelete=document.createElement('button');batchDelete.id='deleteSelected';batchDelete.hidden=true;batchDelete.className='secondary delete-card';batchDelete.textContent='删除选中';batchDelete.addEventListener('click',()=>removeInventory([...document.querySelectorAll('.inventory-select:checked')].map(c=>Number(c.value))));document.querySelector('#stockSection .panel-heading').append(batchDelete);

const platformFilter=document.createElement('select');platformFilter.id='platformStateFilter';platformFilter.setAttribute('aria-label','平台卡状态筛选');
platformFilter.append(new Option('当前平台卡','CURRENT'),new Option('已注销记录','REVOKED'),new Option('全部记录','ALL'));
platformFilter.addEventListener('change',()=>loadPlatform().catch(e=>notify('加载失败：'+e.message,true)));
document.getElementById('refreshPlatform').before(platformFilter);

let auditPage=1;
async function loadAudit(){const data=await api('operation-logs?page='+auditPage);const labels={inventory:'添加卡密','inventory-delete':'删除库存',ISSUE:'生成平台卡',COPY:'复制平台卡',REISSUE:'重新发卡',DISABLE:'禁用平台卡',ENABLE:'启用平台卡',REVOKE:'注销平台卡',BATCH_ISSUE:'批量生成平台卡密','card-copy':'复制原始卡密',channels:'修改渠道备注','inventory-denomination':'设置额度',logout:'退出登录'};table('auditLogs',['时间（北京时间）','管理员','操作','结果与记录'],data.items.map(r=>[formatAdminTime(r.created_at),r.actor,labels[r.operation]||r.operation,r.details]));$('auditPage').textContent=String(auditPage);$('auditPrevious').disabled=auditPage<=1;$('auditNext').disabled=auditPage*100>=data.total;}
$('auditRefresh').addEventListener('click',()=>loadAudit().catch(e=>notify(e.message,true)));
$('auditPrevious').addEventListener('click',()=>{if(auditPage>1)auditPage--;loadAudit().catch(e=>notify(e.message,true));});
$('auditNext').addEventListener('click',()=>{auditPage++;loadAudit().catch(e=>notify(e.message,true));});

switchAdminView("overview");

const batchIssue=document.createElement('button');batchIssue.id='batchIssue';batchIssue.className='primary';batchIssue.textContent='批量生成平台卡密';document.querySelector('#stockSection .panel-heading').append(batchIssue);
const batchResult=document.createElement('div');batchResult.className='batch-issue-results';batchResult.hidden=true;document.getElementById('inventory').before(batchResult);
batchIssue.addEventListener('click',async()=>{
 const ids=[...document.querySelectorAll('.inventory-select:checked')].map(c=>Number(c.value));
 if(!ids.length){notify('请先勾选上游卡密',true);return;}
 if(ids.length>50){notify('每批最多 50 张，请减少勾选数量',true);return;}
 if(!confirm('确认对选中的 '+ids.length+' 张上游卡密生成平台卡密？已映射或不可用的卡将跳过。'))return;
 batchIssue.disabled=true;batchIssue.textContent='正在生成，请勿重复操作…';batchResult.hidden=false;batchResult.textContent='正在逐张校验上游卡密，请稍候…';
 try{const result=await api('platform-cards-batch',{ids});batchResult.replaceChildren();const summary=document.createElement('strong');summary.textContent='已生成 '+result.generated+' 张，未生成 '+result.failed+' 张';batchResult.append(summary);
 for(const item of result.items){const line=document.createElement('p');line.textContent='上游库存 #'+item.inventoryId+'：'+(item.success?'生成成功':item.message);batchResult.append(line);}
 await load();notify('批量生成完成：成功 '+result.generated+' 张，未生成 '+result.failed+' 张');
 }catch(e){batchResult.textContent='请求未获得确定结果，请刷新平台卡密列表核对；不要重复点击生成。';notify('批量生成请求异常：'+e.message,true);}
 finally{batchIssue.disabled=false;batchIssue.textContent='批量生成平台卡密';}
});

// ── 在线购买管理 ──────────────────────────────────────────────────────────
const shopNavBtn=document.createElement('button');shopNavBtn.dataset.section='shopSection';shopNavBtn.innerHTML='&#9671; <span>在线购买</span>';
document.querySelector('.side-nav').append(shopNavBtn);shopNavBtn.addEventListener('click',()=>switchAdminView('shopSection'));

const shopSection=document.createElement('div');shopSection.id='shopSection';shopSection.hidden=true;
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
    +'<section class="panel">'
      +'<div class="panel-heading"><div><h2>套餐管理</h2><p>用户可购买的充值套餐</p></div>'
      +'<button id="addShopProduct" class="secondary" type="button">＋ 添加套餐</button></div>'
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
  +'<div class="panel-heading"><div><h2>支付订单</h2><p>最近的在线购买记录</p></div>'
  +'<button id="shopOrdersRefresh" class="secondary" type="button">↻ 刷新订单</button></div>'
  +'<div id="shopOrders" class="scroll"></div>'
+'</section>';
document.getElementById('auditSection').before(shopSection);
// Keep purchase operations ordered by daily workflow.
const shopOrdersPanel=shopSection.querySelector('#shopOrders').closest('section');
const shopProductsPanel=shopSection.querySelector('#shopProducts').closest('section');
const shopSettingsPanel=shopSection.querySelector('#shopSettingsForm').closest('section');
const shopLayout=shopSection.querySelector('.shop-layout');
shopSection.insertBefore(shopOrdersPanel,shopLayout);
shopSection.insertBefore(shopProductsPanel,shopLayout);




let shopConfig=null,shopSaving=false;

function shopMsg2(text,err){const el=document.getElementById('shopSaveMsg');el.textContent=text;el.classList.toggle('shop-save-error',Boolean(err));}

async function loadShopSettings(){
  const v=await api('shop/settings');shopConfig=v;
  document.getElementById('shopGateway').value=v.gateway||'';
  document.getElementById('shopMerchant').value=v.merchantId||'';
  const keyBadge=document.getElementById('shopKeyState');keyBadge.textContent=v.keyConfigured?'✓ 密钥已配置':'✗ 未配置密钥';keyBadge.className='shop-key-badge '+(v.keyConfigured?'ok':'warn');
  document.getElementById('shopEnabled').checked=v.enabled;
  renderShopProducts(v.products||[]);
  await loadShopOrders();
}

function productCard(p,idx){
 const div=document.createElement('div');div.className='shop-product-card';div.dataset.idx=idx;div.dataset.productId=p.id?String(p.id):'';
 const heading=document.createElement('div');heading.className='product-card-heading';
 const title=document.createElement('strong');title.textContent=p.id?'套餐 #'+p.id:'新套餐';
 const remove=document.createElement('button');remove.className='product-remove';remove.type='button';remove.textContent='删除套餐';heading.append(title,remove);div.append(heading);
 function field(label,element){const wrap=document.createElement('label');wrap.className='product-editor-field';const text=document.createElement('span');text.textContent=label;wrap.append(text,element);div.append(wrap);return element;}
 function input(type,name,value,placeholder){const el=document.createElement('input');el.type=type;el.dataset.field=name;el.value=value;el.placeholder=placeholder;return el;}
 field('套餐名称',input('text','name',p.name||'','例如：ChatGPT Plus · $20'));
 const amount=document.createElement('select');amount.dataset.field='usdValue';for(const value of [20,100,200,500])amount.append(new Option((value === 20 ? 'Plus' : 'Pro') + '·' + value + '$', String(value)));amount.value=String(p.usd_value??p.usdValue??20);field('对应平台卡额度',amount);
 const price=input('number','priceYuan',((p.price_cents??p.priceCents??0)/100)||'','例如：99.00');price.min='0.01';price.step='0.01';field('销售价格（人民币元）',price);
 const sort=input('number','sortOrder',p.sort_order??p.sortOrder??0,'0');sort.min='0';sort.step='1';field('展示顺序（越小越靠前）',sort);
 const warranty=document.createElement('textarea');warranty.dataset.field='warrantyPolicy';warranty.maxLength=1000;warranty.rows=3;warranty.value=p.warranty_policy??p.warrantyPolicy??'';warranty.placeholder='填写质保范围、期限及售后说明';field('质保政策',warranty);
 const toggle=document.createElement('label');toggle.className='product-enable-row';const enabled=document.createElement('input');enabled.type='checkbox';enabled.dataset.field='enabled';enabled.checked=p.enabled===undefined||Boolean(p.enabled);const caption=document.createElement('span');caption.textContent='上架销售';toggle.append(enabled,caption);div.append(toggle);
 remove.addEventListener('click',async()=>{if(!p.id){div.remove();return;}if(!confirm('确认删除这个套餐？'))return;remove.disabled=true;try{await apiDelete('shop/products/'+p.id);await loadShopSettings();shopMsg2('套餐已删除');}catch(e){shopMsg2(e.message,true);}finally{remove.disabled=false;}});
 return div;
}

function renderShopProducts(products){
  const box=document.getElementById('shopProducts');box.replaceChildren();
  products.forEach((p,i)=>box.append(productCard(p,i)));
}

document.getElementById('addShopProduct').addEventListener('click',()=>{
  const box=document.getElementById('shopProducts');
  box.append(productCard({name:'',usd_value:'',price_cents:'',sort_order:0,enabled:true},box.children.length));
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
const saveProducts=document.createElement('button');saveProducts.type='button';saveProducts.id='saveShopProducts';saveProducts.className='primary';saveProducts.textContent='保存套餐';
document.getElementById('addShopProduct').after(saveProducts);
const productMessage=document.createElement('p');productMessage.id='shopProductSaveMessage';productMessage.setAttribute('role','status');document.getElementById('shopProducts').after(productMessage);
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

async function loadShopOrders(){
  const v=await api('shop/orders');
  const tbody=document.getElementById('shopOrders');tbody.replaceChildren();
  if(!v.items||!v.items.length){const p=document.createElement('p');p.style.color='#8a99b0';p.textContent='暂无支付订单';tbody.append(p);return;}
  const tbl=document.createElement('table');tbl.className='orders';
  const thead=document.createElement('tr');
  ['订单号','产品','金额','支付方式','状态','卡密','创建时间（北京时间）'].forEach(h=>{const th=document.createElement('th');th.textContent=h;thead.append(th);});tbl.append(thead);
  for(const p of v.items){
    const tr=document.createElement('tr');
    const stateText={UNPAID:'待付款',PAID_WAIT_CARD:'已付款待分卡',READY:'已完成'}[p.state]||p.state;
    [p.order_no,p.product_name||'—','¥'+((p.price_cents||0)/100).toFixed(2),p.pay_type==='wxpay'?'微信':'支付宝',stateText].forEach(val=>{const td=document.createElement('td');td.textContent=val??'—';tr.append(td);});
    const cardTd=document.createElement('td');
    if(p.card_masked)cardTd.textContent=p.card_masked;
    if(p.card_code){const btn=document.createElement('button');btn.type='button';btn.className='copy-card';btn.textContent='复制卡密';btn.addEventListener('click',async()=>{try{await navigator.clipboard.writeText(p.card_code);btn.textContent='已复制';}catch{prompt('请手动复制',p.card_code);}});cardTd.append(document.createElement('br'),btn);}
    tr.append(cardTd);
    const timeTd=document.createElement('td');timeTd.textContent=formatAdminTime(p.created_at);tr.append(timeTd);
    tbl.append(tr);
  }
  tbody.append(tbl);
}

document.getElementById('shopRefresh').addEventListener('click',()=>loadShopSettings().catch(e=>shopMsg2(e.message,true)));
document.getElementById('shopOrdersRefresh').addEventListener('click',()=>loadShopOrders().catch(e=>shopMsg2(e.message,true)));

async function apiDelete(path){
  const r=await fetch('/api/'+path,{method:'DELETE',headers:{'Content-Type':'application/json','X-CSRF-Token':csrf},credentials:'same-origin',cache:'no-store'});
  const d=await r.json();if(r.status===401)show(false);if(!r.ok||!d.ok)throw Error(d.error||'请求失败');return d.data;
}

function syncDeleteSelectedVisibility(){
 const button=document.getElementById('deleteSelected');if(!button)return;
 const count=document.querySelectorAll('#inventory .inventory-select:checked').length;
 button.hidden=count===0;button.textContent='\u5220\u9664\u9009\u4e2d\uff08'+count+'\uff09';
}
document.getElementById('inventory').addEventListener('change',syncDeleteSelectedVisibility);
new MutationObserver(syncDeleteSelectedVisibility).observe(document.getElementById('inventory'),{childList:true,subtree:true});
syncDeleteSelectedVisibility();

'use strict';

function createSmsAdmin(api) {
 const element=document.createElement('section');
 element.id='smsOrdersSection';
 element.className='sms-workspace';
 element.hidden=true;
 element.innerHTML=`
  <div class="sms-page-heading">
   <div><h1>Codex 手机号接码</h1><p>管理邮箱资格、接码次数与订单。</p></div>
   <button type="button" class="secondary" data-action="refresh">↻ 刷新数据</button>
  </div>
  <p class="sms-feedback" role="status" aria-live="polite"></p>
  <div class="sms-grid">
   <section class="panel sms-accounts">
    <div class="panel-heading"><div><h2>邮箱资格</h2><p>添加邮箱赠送 1 次，成功收到短信验证码后扣次。</p></div></div>
    <form class="sms-add-form">
     <label for="smsAdminEmail">添加邮箱</label>
     <div class="sms-input-action"><input id="smsAdminEmail" type="email" maxlength="254" autocomplete="off" required placeholder="name@example.com"><button class="primary">添加并赠送 1 次</button></div>
    </form>
    <form class="sms-search"><input type="search" aria-label="按完整邮箱搜索" placeholder="输入完整邮箱查找"><button class="secondary">搜索</button><button class="secondary" type="button" data-action="clear">重置</button><span class="sms-total"></span></form>
    <div class="scroll sms-email-rows"></div>
    <div class="sms-pager"><button type="button" class="secondary" data-action="previous">上一页</button><span></span><button type="button" class="secondary" data-action="next">下一页</button></div>
   </section>
   <section class="panel sms-detail">
    <div class="panel-heading"><div><h2>订单操作</h2><p>粘贴订单号，或从下方列表选择。</p></div></div>
    <form class="sms-order-form"><label for="smsAdminOrder">接码订单号</label><input id="smsAdminOrder" maxlength="36" required placeholder="输入订单号"><button class="secondary">查询最新状态</button></form>
    <div class="sms-order-detail"><p class="empty-state">选择订单后查看号码和验证码。</p></div>
    <div class="sms-order-actions">
     <button type="button" class="secondary" data-action="copy" disabled>复制验证码</button>
     <button type="button" class="secondary" data-action="finish" disabled>完成订单</button>
     <button type="button" class="secondary sms-danger" data-action="cancel" disabled>取消订单</button>
    </div>
   </section>
  </div>
  <section class="panel sms-history"><div class="panel-heading"><div><h2>接码订单</h2><p>最近 100 笔，保留已取消、失败和到期记录。</p></div></div><div class="scroll sms-order-rows"></div></section>
 `;
 const $=selector=>element.querySelector(selector);
 const states={PURCHASE_UNKNOWN:'购号待核对',WAITING:'等待短信',RECEIVED:'已收码',FINISHED:'已完成',CANCELLED:'已取消',EXPIRED:'已到期',REJECTED:'购号失败'};
 let page=1, totalPages=1, search='', selected=null, busy=false, detailSequence=0;
 const status=$('.sms-feedback');

 function message(text,error=false){status.textContent=text;status.classList.toggle('is-error',error);}
 function time(value) {
  if(!value)return '—';
  const normalized=typeof value==='string'&&!/[zZ]|[+-]\d\d:\d\d$/.test(value)?value.replace(' ','T')+'Z':value;
  const date=new Date(normalized);
  return Number.isNaN(date.getTime())?'—':date.toLocaleString('zh-CN',{timeZone:'Asia/Shanghai',hour12:false});
 }
 function empty(container,text){const p=document.createElement('p');p.className='empty-state';p.textContent=text;container.replaceChildren(p);}
 function badge(state){
  const span=document.createElement('span');span.className='sms-badge';span.dataset.state=state;
  span.textContent=states[state]||state;return span;
 }
 function makeTable(headers){
  const table=document.createElement('table'),thead=table.createTHead(),row=thead.insertRow();
  for(const title of headers){const th=document.createElement('th');th.textContent=title;row.append(th);}
  return {table,body:table.createTBody()};
 }
 function cell(row,value){const td=row.insertCell();if(value instanceof Node)td.append(value);else td.textContent=value??'—';return td;}
 function button(text,run){const b=document.createElement('button');b.type='button';b.className='copy-card';b.textContent=text;b.onclick=run;return b;}

 async function operation(run){
  if(busy)return;
  busy=true;message('处理中…');element.setAttribute('aria-busy','true');
  try{await run();}catch(error){message(error.message,true);}
  finally{busy=false;element.removeAttribute('aria-busy');}
 }
 async function emails(){
  const data=await api('sms-emails?'+new URLSearchParams({query:search,page}));
  page=data.page;totalPages=Math.max(1,Math.ceil(data.total/data.pageSize));
  $('.sms-total').textContent=data.total+' 个邮箱';
  $('.sms-pager span').textContent=page+' / '+totalPages;
  $('[data-action="previous"]').disabled=page===1;
  $('[data-action="next"]').disabled=page>=totalPages;
  if(!data.items.length){empty($('.sms-email-rows'),search?'未找到该邮箱。':'暂无邮箱资格。可以添加邮箱赠送次数，充值用户验证邮箱时会自动加入。');return;}
  const {table,body}=makeTable(['邮箱','可用 / 预占','成功收码','最近成功 · 北京时间','状态','操作']);
  for(const item of data.items){
   const row=body.insertRow(),email=document.createElement('div');
   const address=document.createElement('strong');address.textContent=item.email||'历史邮箱 · 待用户再次验证';
   const source=document.createElement('small');source.textContent=item.rechargeGranted?'含充值赠送额度':'管理员赠送';
   email.className='sms-email';email.append(address,source);cell(row,email);
   cell(row,item.remaining+' / '+item.reserved);cell(row,item.received+' 次');cell(row,time(item.lastReceived));
   const state=badge(item.enabled?'ENABLED':'DISABLED');state.textContent=item.enabled?'已启用':'已停用';cell(row,state);
   const actions=cell(row,'');actions.className='sms-row-actions';
   actions.append(button('增加 1 次',()=>operation(async()=>{
    await api('sms-emails',{hash:item.hash,action:'ADD'});await emails();message('已增加 1 次。');
   })),button(item.enabled?'停用':'启用',()=>operation(async()=>{
    await api('sms-emails',{hash:item.hash,action:item.enabled?'DISABLE':'ENABLE'});
    await emails();message(item.enabled?'已停用新的取号资格，进行中的订单继续保留。':'已启用接码资格。');
   })));
  }
  $('.sms-email-rows').replaceChildren(table);
 }
 async function orders(){
  const rows=await api('sms-orders');
  if(!rows.length){empty($('.sms-order-rows'),'暂无接码订单。用户确认取号后，订单会显示在这里。');return;}
  const {table,body}=makeTable(['订单 / 邮箱','服务 / 国家编号','号码','购号价格','状态','更新时间 · 北京时间','操作']);
  for(const item of rows){
   const row=body.insertRow(),identity=document.createElement('div');identity.className='sms-order-identity';
   const id=document.createElement('span');id.textContent=item.order_id;
   const email=document.createElement('small');email.textContent=item.email||'历史邮箱';
   identity.append(id,email);cell(row,identity);
   cell(row,(item.service_code||'—')+' / '+(item.country_id??'—'));cell(row,item.phone);
   cell(row,item.price==null?'—':String(item.price));cell(row,badge(item.state));cell(row,time(item.updated_at));
   cell(row,button('查看',()=>operation(async()=>{await detail(item.order_id,'QUERY');message('订单状态已更新。');})));
  }
  $('.sms-order-rows').replaceChildren(table);
 }
 async function detail(id,action){
  const sequence=++detailSequence;
  const data=await api('sms-order',{orderId:id,action});
  if(sequence!==detailSequence)return;
  selected=data;$('#smsAdminOrder').value=data.order_id;
  const dl=document.createElement('dl');dl.className='sms-detail-list';
  for(const [label,value] of [['状态',states[data.state]||data.state],['手机号',data.phone],['短信验证码',data.code],['上游订单号',data.activation_id],['到期时间',time(data.expires_at)]]){
   const dt=document.createElement('dt'),dd=document.createElement('dd');dt.textContent=label;dd.textContent=value||'—';dl.append(dt,dd);
  }
  $('.sms-order-detail').replaceChildren(dl);
  $('[data-action="copy"]').disabled=!data.code;
  $('[data-action="finish"]').disabled=data.state!=='RECEIVED';
  $('[data-action="cancel"]').disabled=data.state!=='WAITING';
 }
 async function load(){
  await operation(async()=>{
   empty($('.sms-email-rows'),'正在加载邮箱资格…');empty($('.sms-order-rows'),'正在加载接码订单…');
   const results=await Promise.allSettled([emails(),orders()]);
   const failed=results.filter(result=>result.status==='rejected');
   if(results[0].status==='rejected')empty($('.sms-email-rows'),'邮箱资格加载失败，请刷新重试。');
   if(results[1].status==='rejected')empty($('.sms-order-rows'),'订单加载失败，请刷新重试。');
   message(failed.length?failed.map(result=>result.reason.message).join(' '):'',failed.length>0);
  });
 }
 $('.sms-add-form').onsubmit=event=>{event.preventDefault();operation(async()=>{
  await api('sms-emails',{email:$('#smsAdminEmail').value,action:'CREATE'});
  $('#smsAdminEmail').value='';search='';$('.sms-search input').value='';page=1;
  await emails();message('邮箱已添加，赠送 1 次成功接码额度。');
 });};
 $('.sms-search').onsubmit=event=>{event.preventDefault();operation(async()=>{search=$('.sms-search input').value.trim();page=1;await emails();message('');});};
 $('[data-action="clear"]').onclick=()=>{$('.sms-search input').value='';search='';page=1;load();};
 $('[data-action="refresh"]').onclick=load;
 $('[data-action="previous"]').onclick=()=>operation(async()=>{page=Math.max(1,page-1);await emails();message('');});
 $('[data-action="next"]').onclick=()=>operation(async()=>{page=Math.min(totalPages,page+1);await emails();message('');});
 $('.sms-order-form').onsubmit=event=>{event.preventDefault();operation(async()=>{await detail($('#smsAdminOrder').value.trim(),'QUERY');await orders();await emails();message('订单状态已更新。');});};
 $('[data-action="copy"]').onclick=()=>operation(async()=>{await navigator.clipboard.writeText(selected.code);message('验证码已复制。');});
 for(const [name,action] of [['finish','FINISH'],['cancel','CANCEL']]){
  $('[data-action="'+name+'"]').onclick=()=>operation(async()=>{
   if(!selected)return;
   await detail(selected.order_id,action);await Promise.all([orders(),emails()]);
   message(action==='CANCEL'&&selected.state==='WAITING'?'正在查询短信，请稍后再取消。':'订单状态已更新。');
  });
 }
 return {element,load};
}

'use strict';
const gatewayPanel = (() => {
  const panel = document.getElementById('gatewaySection');
  panel.innerHTML = `
    <div class="gw-title"><h2>网关管理</h2><span id="gwCount"></span>
      <button id="gwRefresh">↻ 刷新</button></div>
    <div class="gw-tools"><label><input type="checkbox" id="gwAll"> 全选可用服务器</label>
      <button id="gwBatch" disabled>批量切换</button></div>
    <div class="gw-row gw-header"><span>服务器</span><span>运行中的网关</span><span>切换至</span><span></span></div>
    <div id="gwNodes"></div>
    <div class="gw-caption"><h3>共享网关</h3><span>保存地址后，手动切换才会部署</span></div>
    <div id="gwProfiles"></div>
    <dialog id="gwDialog"><form id="gwForm">
      <h3></h3><div id="gwFields"></div>
      <div class="gw-tools"><button type="button" id="gwCancel">取消</button>
      <button id="gwSubmit">确认</button></div>
    </form></dialog>`;
  const dialog = panel.querySelector('dialog');
  const selected = new Set();
  let data, timer, generation=0, action;
  const states = {idle:'尚未部署',queued:'等待领取',running:'部署中',ok:'脚本执行成功',
    config:'参数不匹配或配置校验失败',deploy:'部署失败，请检查服务',timeout:'超时，需核实',error:'执行异常，请检查服务器'};
  function add(parent,tag,text,click) {
    const el=document.createElement(tag);
    el.textContent=text;
    if(click) { el.type='button'; el.onclick=click; }
    parent.append(el);
    return el;
  }
  function open(title,submit,fn) {
    dialog.querySelector('h3').textContent=title;
    $('gwSubmit').textContent=submit;
    $('gwFields').replaceChildren();
    action=fn;
    dialog.showModal();
    return $('gwFields');
  }
  function field(box,label,value,max) {
    const input=add(add(box,'label',label),'input','');
    Object.assign(input,{required:true,maxLength:max,value});
    return input;
  }
  function eye(box,name,show) {
    let visible=false;
    const button=add(box,'button','',()=>{visible=!visible; update();});
    button.className='gw-eye';
    function update() {
      button.title=(visible?'隐藏':'显示')+name+'地址';
      button.setAttribute('aria-label',button.title);
      button.innerHTML='<svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true"><path d="M2 12Q12 -4 22 12Q12 28 2 12Z"/><circle cx="12" cy="12" r="3"/>'+
        (visible?'<path d="M3 3L21 21"/>':'')+'</svg>';
      show(visible);
    }
    update();
  }
  function address(parent,profile) {
    const line=add(parent,'div','');
    line.className='gw-address';
    const text=add(line,'span','');
    eye(line,profile.name,visible=>{text.textContent=visible?profile.value:'••••••••••••';});
  }
  function daysLeft(profile) {
    if(!profile?.expiresOn || !data?.today) return Infinity;
    return (Date.parse(profile.expiresOn)-Date.parse(data.today))/86400000;
  }
  function expiryBadge(parent,profile) {
    const days=daysLeft(profile);
    if(days>3) return;
    const label=days<0?'已过期':days===0?'今日到期':'剩余'+days+'天';
    const badge=add(parent,'small',label);
    badge.className='gw-expiry '+(days<=1?'gw-urgent':'');
    badge.title=profile.expiresOn+' 到期（北京时间）';
  }
  function edit(item,node) {
    const kind=node?'node':'profile';
    const box=open(node?'编辑服务器':'编辑共享网关','保存',()=>
      api('gateway/'+kind,{id:item.id,name:name.value.trim(),value:node?item.param:value.value.trim(),expiresOn:date?.value}));
    const name=field(box,'名称',item.name,64);
    const value=node?null:field(box,'网关地址（请勿填写密钥）',item.value,512);
    let date;
    if(value) {
      value.id='gwAddressInput';
      value.autocomplete='off';
      value.spellcheck=false;
      const label=add(box,'label','到期日期（选填，北京时间）');
      date=add(label,'input','');
      Object.assign(date,{type:'date',min:'1000-01-01',max:'9999-12-31',value:item.expiresOn||''});
      const clear=add(box,'button','清空日期',()=>{date.value='';date.focus();});
      clear.className='gw-clear';
    }
    name.focus();
  }
  function apply(nodes,id) {
    const profiles=data.profiles.filter(p=>p.value);
    if(!nodes.length || !profiles.length) return notify('请先配置网关并选择在线服务器',true);
    const box=open('确认切换网关','确认并部署',()=>api('gateway/apply',{
      nodes:nodes.map(n=>n.id),id:Number(select.value),value:chosen().value,confirmExpired:!warning.hidden
    }));
    add(box,'p',nodes.map(n=>n.name).join('、'));
    const select=add(box,'select','');
    for(const p of profiles) add(select,'option',p.name).value=p.id;
    if(id) select.value=id;
    const target=add(box,'div','');
    const chosen=()=>profiles.find(p=>p.id===Number(select.value));
    const warning=add(box,'p','');
    warning.className='gw-expired-warning';
    select.onchange=()=>{
      const profile=chosen();
      target.replaceChildren();
      address(target,profile);
      warning.hidden=daysLeft(profile)>=0;
      warning.textContent=warning.hidden?'':'此网关于 '+profile.expiresOn+' 到期，现已过期。继续切换可能导致服务不可用。';
      $('gwSubmit').textContent=warning.hidden?'确认并部署':'仍要切换并部署';
    };
    select.onchange();
    add(box,'p','将修改配置并运行 deploy.sh，服务可能短暂中断。');
  }
  function render() {
    const {profiles,nodes}=data;
    $('gwProfiles').replaceChildren();
    $('gwNodes').replaceChildren();
    $('gwCount').textContent=nodes.filter(n=>n.online).length+' / '+nodes.length+' 在线';
    for(const p of profiles) {
      const row=add($('gwProfiles'),'div','');
      row.className='gw-profile';
      add(row,'b','0'+p.id);
      add(row,'strong',p.name);
      add(row,'button',p.value?'编辑':'设置',()=>edit(p,false));
      if(p.value) address(row,p); else add(row,'span','暂未填写地址');
      if(p.expiresOn) {
        const line=add(row,'div','');
        line.className='gw-date';
        add(line,'time','到期 '+p.expiresOn).dateTime=p.expiresOn;
        expiryBadge(line,p);
      }
    }
    let available=0;
    for(const n of nodes) {
      const busy=['queued','running'].includes(n.state);
      const disabled=busy||!n.online;
      if(disabled) selected.delete(n.id); else available++;
      const card=add($('gwNodes'),'article','');
      card.className='gw-row'+(selected.has(n.id)?' gw-selected':'');
      const head=add(card,'label','');
      const cb=add(head,'input','');
      Object.assign(cb,{type:'checkbox',checked:selected.has(n.id),disabled});
      cb.onchange=()=>{if(cb.checked) selected.add(n.id); else selected.delete(n.id); render();};
      const info=add(head,'div','');
      add(info,'strong',n.name);
      const meta=add(info,'div','');
      add(meta,'small',n.online?'在线':'离线').className=n.online?'gw-on':'gw-off';
      add(meta,'span','#'+n.id);
      const live=add(card,'div','');
      live.className='gw-live';
      const snap=n.online?n.snapshot:null;
      const running=snap?.running, file=snap?.configured;
      const matches=profiles.filter(p=>running && p.value===running);
      const active=matches.length===1?matches[0]:null;
      const title=add(live,'div','');
      title.className='gw-current';
      add(title,'strong',!n.online?'—':!snap?'待同步':!running?'未读到运行值':
        active?active.name:matches.length?'多个网关同址':'未匹配共享网关');
      expiryBadge(title,active);
      if(snap && !file) add(live,'small','未读到配置值').className='gw-warn';
      if(file && running && file!==running) add(live,'small','配置与运行值不一致').className='gw-warn';
      if(n.state!=='idle') {
        const status=add(live,'small',(n.target?'#'+n.target+' · ':'')+states[n.state]);
        status.className=busy?'gw-progress':n.state==='ok'?'gw-result':'gw-warn';
      }
      const controls=add(card,'div','');
      controls.className='gw-switch';
      for(const p of profiles) {
        const current=p===active;
        const btn=add(controls,'button',(current?'✓ ':'')+p.name,()=>apply([n],p.id));
        btn.disabled=disabled||!p.value;
        if(!p.value) btn.title='请先设置共享网关';
        if(current) btn.className='gw-active';
      }
      const editBtn=add(card,'button','编辑',()=>edit(n,true));
      editBtn.disabled=busy;
      editBtn.setAttribute('aria-label','编辑 '+n.name);
    }
    $('gwAll').disabled=!available;
    $('gwAll').indeterminate=selected.size>0 && selected.size<available;
    $('gwAll').checked=available>0 && available===selected.size;
    $('gwBatch').disabled=!selected.size;
    $('gwBatch').textContent='批量切换（'+selected.size+'）';
  }
  async function refresh() {
    clearTimeout(timer);
    const version=++generation;
    if(panel.hidden || $('dashboard').hidden) return;
    try {
      const next=await api('gateway');
      if(version!==generation) return;
      $('gwCount').removeAttribute('title');
      if(JSON.stringify(next)!==JSON.stringify(data)) { data=next; render(); }
      timer=setTimeout(refresh,4000);
    } catch(e) {
      if(version!==generation) return;
      $('gwCount').textContent='同步中断 · 数据可能过期';
      $('gwCount').title=e.message;
      data=null;
      $('gwNodes').replaceChildren();
      $('gwProfiles').replaceChildren();
      $('gwBatch').disabled=$('gwAll').disabled=true;
      timer=setTimeout(refresh,8000);
    }
  }
  document.getElementById('gwForm').onsubmit=async e=>{
    e.preventDefault();
    const submit=$('gwSubmit');
    if(submit.disabled) return;
    submit.disabled=true;
    try {
      await action();
      dialog.close();
      selected.clear();
      data=null;
      notify('已提交');
    } catch(err) { notify(err.message,true); dialog.close(); }
    finally { submit.disabled=false; refresh(); }
  };
  document.getElementById('gwCancel').onclick=()=>dialog.close();
  document.getElementById('gwBatch').onclick=()=>apply(data.nodes.filter(n=>selected.has(n.id)));
  document.getElementById('gwAll').onchange=e=>{
    selected.clear();
    if(e.target.checked) for(const n of data.nodes)
      if(n.online && !['queued','running'].includes(n.state)) selected.add(n.id);
    render();
  };
  document.getElementById('gwRefresh').onclick=refresh;
  return visible=>{
    panel.hidden=!visible;
    if(!visible) {
      dialog.close(); selected.clear(); data=null;
      $('gwNodes').replaceChildren(); $('gwProfiles').replaceChildren();
      $('gwBatch').disabled=$('gwAll').disabled=true;
      $('gwCount').textContent='';
    }
    refresh();
  };
})();

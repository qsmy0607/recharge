'use strict';
const opsPanel=(()=>{
 const p=document.getElementById('opsSection');
 p.innerHTML='<div class="ops-head"><div><h2>到期管理</h2><p>到期统计仅包含服务器和证书，不含域名注册到期时间</p></div><button id="opsRefresh">↻ 刷新</button></div><div id="opsSummary" class="ops-summary"></div><div class="ops-grid"><section><div class="ops-title"><h3>服务器</h3><button id="addServer">＋ 添加服务器</button></div><div id="opsServers"></div></section><section><div class="ops-title"><h3>证书</h3><button id="addCert">＋ 添加证书</button></div><div id="opsCerts"></div></section></div><section><div class="ops-title"><h3>项目</h3><button id="addProject">＋ 添加项目</button></div><div id="opsProjects"></div></section><dialog id="opsDialog"><form id="opsForm"><h3></h3><div id="opsFields"></div><div class="ops-dialog-actions"><button type="button" id="opsCancel">取消</button><button class="ops-primary">保存</button></div></form></dialog>';
 const $=id=>document.getElementById(id);let data,kind,item;
 function status(date){if(!date)return ['未设置','ops-muted'];const n=Math.ceil((Date.parse(date)-Date.parse(data.today))/86400000);if(n<0)return ['已过期','ops-danger'];if(n<=1)return ['1天内到期','ops-danger'];if(n<=3)return ['3天内到期','ops-warn'];if(n<=7)return ['7天内到期','ops-warn'];return ['正常','ops-ok']}
 function eye(host,label,show){
  const btn=document.createElement('button');
  btn.type='button';
  btn.className='ops-eye';
  let visible=false;
  function update(){
   btn.title=(visible?'隐藏':'显示')+label;
   btn.setAttribute('aria-label',btn.title);
   btn.innerHTML='<svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true"><path d="M2 12Q12 -4 22 12Q12 28 2 12Z"/><circle cx="12" cy="12" r="3"/>'+(visible?'<path d="M3 3L21 21"/>':'')+'</svg>';
   show(visible);
  }
  btn.onclick=()=>{visible=!visible;update()};
  host.append(btn);
  update();
 }
 function masked(host,value,label){
  if(!value){host.textContent='未设置';return}
  host.className='ops-private';
  const text=document.createElement('span');
  host.append(text);
  eye(host,label,visible=>{text.textContent=visible?value:'••••••'});
 }
 function privateControl(control,label,show){
  const row=document.createElement('div');
  row.className='ops-private';
  control.parentElement.after(row);
  control.parentElement.htmlFor=control.id='ops-'+label;
  row.append(control);
  eye(row,label,show);
 }
 function privateField(label,value){
  const input=field(label,value);
  if(!value)return;
  let actual=value;
  privateControl(input,label,visible=>{
   input.readOnly=!visible;
   input.value=visible?actual:'••••••';
  });

  input.oninput=()=>{actual=input.value};
  input.originalValue=()=>actual;
 }
 function field(label,value,type){const l=document.createElement('label');l.textContent=label;const x=document.createElement('input');x.type=type||'text';x.value=value||'';l.append(x);$('opsFields').append(l);return x}
 function selectField(label,items,value){const l=document.createElement('label');l.textContent=label;const x=document.createElement('select');items.forEach(v=>{const o=document.createElement('option');o.value=v.id;o.textContent=v.name;x.append(o)});if(value)x.value=value;l.append(x);$('opsFields').append(l);
 if(items===data.certificates && items.length){
  privateControl(x,label,visible=>items.forEach((cert,i)=>{
   x.options[i].textContent=visible?cert.name:'证书 #'+cert.id;
  }));
 }
 }
 function open(k,v={}){kind=k;item=v;$('opsFields').replaceChildren();$('opsDialog').querySelector('h3').textContent=(v.id?'编辑':'添加')+({server:'服务器',certificate:'证书',project:'项目'}[k]);if(k==='server'){field('服务器名称',v.name);field('厂商名称',v.provider);field('所属地区',v.region);field('当前到期时间',v.expiresOn,'date')}if(k==='certificate'){privateField('证书名称',v.name);field('证书类型',v.type||'通用证书');privateField('覆盖域名',v.coveredDomains);field('当前到期时间',v.expiresOn,'date')}if(k==='project'){field('项目名称',v.name);privateField('项目域名',v.domain);selectField('所在服务器',data.servers,v.serverId);selectField('证书',data.certificates,v.certificateId)}$('opsDialog').showModal()}
 function card(v,k){const e=document.createElement('article'),s=status(v.expiresOn),server=data.servers.find(x=>x.id===v.serverId),cert=data.certificates.find(x=>x.id===v.certificateId);if(k==='project'){e.innerHTML='<div class="ops-project-row"><div><b></b><small>项目</small></div><div><b></b><small>域名</small></div><div><b></b><small>所在服务器</small></div><div><b></b><small>证书</small></div></div><div class="ops-actions"><button class="ops-edit">编辑</button><button class="ops-delete">删除</button></div>';const b=e.querySelectorAll('.ops-project-row b');b[0].textContent=v.name;
 masked(b[1],v.domain,'项目域名');
 b[2].textContent=server?.name||'未选择';
 masked(b[3],cert?.name,'证书名称');}else{e.innerHTML='<div class="ops-name-info"><b></b><span></span></div><small></small><div class="ops-actions"><button class="ops-edit">编辑</button><button class="ops-delete">删除</button><button class="ops-renew">'+(k==='server'?'已续费':'已更新')+'</button></div>';e.querySelector('small').innerHTML='<b>'+s[0]+'</b><span>到期：'+(v.expiresOn||'未设置')+'</span>';e.querySelector('small').className=s[1];const name=e.querySelector('.ops-name-info b');if(k==='certificate')masked(name,v.name,'证书名称');else name.textContent=v.name;e.querySelector('.ops-name-info > span').textContent=k==='server'?[v.provider,v.region].filter(Boolean).join(' · '):v.type}
 e.querySelector('.ops-edit').onclick=()=>open(k,v);e.querySelector('.ops-delete').onclick=()=>{if(confirm('确定删除这条记录吗？'))fetch('/api/console/ops/'+k+'/'+v.id,{method:'DELETE',headers:{'X-CSRF-Token':csrf},credentials:'same-origin'}).then(load)};if(k!=='project')e.querySelector('.ops-renew').onclick=()=>api('ops/renew/'+k+'/'+v.id,{}).then(load);return e}
 function render(){[['opsServers',data.servers,'server'],['opsCerts',data.certificates,'certificate'],['opsProjects',data.projects,'project']].forEach(([id,items,k])=>$(id).replaceChildren(...items.map(v=>card(v,k))));
  const groups=[['已过期','已过期'],['1天内到期','今天或明天到期'],['3天内到期','2–3 天后到期'],['7天内到期','4–7 天后到期']];
  const cards=groups.map(([key,label])=>{
   const count=items=>items.filter(v=>status(v.expiresOn)[0]===key).length;
   const servers=count(data.servers),certs=count(data.certificates);
   if(!servers&&!certs)return '';
   const parts=[];
   if(servers)parts.push('服务器 '+servers+' 台');
   if(certs)parts.push('证书 '+certs+' 张');
   return '<div class="ops-stat"><b>'+(servers+certs)+'</b><span>'+label+'</span><span>'+parts.join(' · ')+'</span></div>';
  });
  $('opsSummary').innerHTML=cards.join('');
  $('opsSummary').hidden=!$('opsSummary').childElementCount;
 }
 async function load(){data=await api('ops');render()}
 $('opsForm').onsubmit=async e=>{e.preventDefault();const v=[...$('opsFields').querySelectorAll('input,select')].map(x=>x.originalValue?x.originalValue():x.value);const body=kind==='server'?{id:item.id,name:v[0],provider:v[1],region:v[2],expiresOn:v[3],note:''}:kind==='certificate'?{id:item.id,name:v[0],type:v[1],coveredDomains:v[2],expiresOn:v[3],note:''}:{id:item.id,name:v[0],domain:v[1],serverId:+v[2],certificateId:+v[3],note:''};await api('ops/'+kind,body);$('opsDialog').close();load()};
 $('opsCancel').onclick=()=>$('opsDialog').close();$('opsRefresh').onclick=load;$('addServer').onclick=()=>open('server');$('addCert').onclick=()=>open('certificate');$('addProject').onclick=()=>open('project');return visible=>{p.hidden=!visible;if(visible)load();else{$('opsDialog').close();$('opsFields').replaceChildren();$('opsCerts').replaceChildren();$('opsProjects').replaceChildren()}}
})();

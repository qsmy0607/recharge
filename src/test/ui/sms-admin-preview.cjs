// Local-only UI fixture. It uses synthetic data and never calls HeroSMS.
const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');
const root = path.resolve(__dirname, '../../main/resources/static');
const fixture = `<!doctype html><html lang="zh-CN"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<link rel="stylesheet" href="/manage/console.css"><link rel="stylesheet" href="/manage/sms-admin.css">
<div class="workspace"><aside class="sidebar"><div class="workspace-brand">ϟ 自助充值</div><p class="nav-caption">工作空间</p><nav class="side-nav"><button>◫ <span>运营概况</span></button><button>▦ <span>卡密管理</span></button><button class="selected">✉ <span>短信接码</span></button><button>◷ <span>操作记录</span></button></nav></aside>
<main class="main-content"><header class="topbar"><span>管理中心 / 短信接码</span><a href="#">访问前台 ↗</a></header><div class="content" id="fixture"></div></main></div>
<script src="/manage/sms-admin.js"></script><script>
const items=[
 {hash:'first',email:'member@example.com',credits:2,remaining:1,reserved:0,received:1,enabled:true,rechargeGranted:true,lastReceived:'2026-12-08T02:15:00Z'},
 {hash:'second',email:'hello@example.com',credits:1,remaining:0,reserved:1,received:0,enabled:true,rechargeGranted:false},
 {hash:'third',email:'tester@example.com',credits:3,remaining:3,reserved:0,received:0,enabled:false,rechargeGranted:false}
];
const orders=[
 {order_id:'960aee29-068a-47c7-91a8-411111111111',email:'member@example.com',service_code:'dr',country_id:78,phone:'+33612345678',price:0.13,state:'RECEIVED',activation_id:'1234567',updated_at:'2026-12-08T02:15:00Z'},
 {order_id:'960aee29-068a-47c7-91a8-422222222222',email:'hello@example.com',service_code:'dr',country_id:187,phone:'+38268123456',price:0.15,state:'WAITING',activation_id:'1234568',updated_at:'2026-12-08T02:20:00Z'}
];
async function api(url,body){
 await new Promise(resolve=>setTimeout(resolve,60));
 if(url.startsWith('sms-emails?')){
  const q=new URLSearchParams(url.split('?')[1]).get('query');
  const filtered=items.filter(item=>!q||item.email===q);
  return {items:filtered,total:filtered.length,page:1,pageSize:20};
 }
 if(url==='sms-emails'){
  if(body.action==='CREATE'){
   if(items.some(item=>item.email===body.email))throw Error('该邮箱已存在，请使用增加次数');
   items.unshift({hash:body.email,email:body.email,credits:1,remaining:1,reserved:0,received:0,enabled:true});
  }else{
   const item=items.find(item=>item.hash===body.hash);
   if(body.action==='ADD'){item.remaining++;item.credits++;}
   if(body.action==='DISABLE')item.enabled=false;
   if(body.action==='ENABLE')item.enabled=true;
  }
  return {saved:true};
 }
 if(url==='sms-orders')return orders;
 if(url==='sms-order'){
  const order=orders.find(order=>order.order_id===body.orderId);
  if(!order)throw Error('订单不存在');
  if(body.action==='FINISH')order.state='FINISHED';
  if(body.action==='CANCEL')order.state='CANCELLED';
  return {...order,code:order.state==='RECEIVED'||order.state==='FINISHED'?'123456':null,expires_at:1796697600000};
 }
 throw Error('Unexpected fixture API');
}
const preview=createSmsAdmin(api);preview.element.hidden=false;
document.getElementById('fixture').append(preview.element);preview.load();
</script></html>`;
http.createServer((request,response)=>{
 const url=new URL(request.url,'http://localhost');
 if(url.pathname==='/'){response.setHeader('Content-Type','text/html; charset=utf-8');response.end(fixture);return;}
 const filename=path.resolve(root,'.'+url.pathname);
 if(!filename.startsWith(root+path.sep)){response.writeHead(403).end();return;}
 const mime={'.css':'text/css','.js':'text/javascript'};
 fs.readFile(filename,(error,contents)=>{
  if(error){response.writeHead(404).end();return;}
  response.setHeader('Content-Type',(mime[path.extname(filename)]||'text/plain')+'; charset=utf-8');
  response.end(contents);
 });
}).listen(18883,'127.0.0.1',()=>console.log('SMS admin UI fixture http://127.0.0.1:18883'));

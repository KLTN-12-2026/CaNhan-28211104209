import assert from 'node:assert/strict';
import { before, after, test } from 'node:test';
import { fileURLToPath, URL } from 'node:url';
import { act, createElement } from 'react';
import { JSDOM } from 'jsdom';
import { createServer } from 'vite';
let dom, vite, Form, client, createRoot, root, container, handler, requests, refreshes;
const globals = new Map();
const settlement={originalAmount:1950000,receivedAmount:0,waivedAmount:0,outstandingAmount:1950000,status:'UNPAID',demo:true,entries:[]};
let booking={id:'receipt/fixture',version:3,status:'RETURNED',vehicleName:'Xe giả lập',returnSettlement:settlement};
before(async () => {
  dom=new JSDOM('<!doctype html><body></body>',{url:'http://localhost'});
  for (const [key,value] of Object.entries({window:dom.window,document:dom.window.document,navigator:dom.window.navigator,HTMLElement:dom.window.HTMLElement,localStorage:dom.window.localStorage,sessionStorage:dom.window.sessionStorage,Node:dom.window.Node,Event:dom.window.Event,IS_REACT_ACT_ENVIRONMENT:true})) {
    globals.set(key,Object.getOwnPropertyDescriptor(globalThis,key));Object.defineProperty(globalThis,key,{value,configurable:true,writable:true});
  }
  ({createRoot}=await import('react-dom/client'));
  const dir=fileURLToPath(new URL('../../..',import.meta.url));
  vite=await createServer({root:dir,configFile:`${dir}/vite.config.js`,appType:'custom',logLevel:'error',optimizeDeps:{noDiscovery:true},server:{middlewareMode:true}});
  ({default:Form}=await vite.ssrLoadModule('/src/components/booking/OtherPenalties.jsx'));
  ({default:client}=await vite.ssrLoadModule('/src/api/client.js'));
});
after(async()=>{
  if(root)await act(async()=>root.unmount());await vite?.close();
  for(const[key,value]of globals){if(value)Object.defineProperty(globalThis,key,value);else delete globalThis[key];}dom?.window.close();
});

async function mount(custom, role="STAFF", extra={}){
  booking={...booking,...extra};
  if(root)await act(async()=>root.unmount());document.body.replaceChildren();requests=[];refreshes=0;
  handler=custom||(c=>c.method==='post'?{}:{booking:{...booking,returnSettlement:{...settlement,entries:[{idempotencyKey:requests.find(r=>r.method==='post').body.idempotencyKey}]}}});
  client.defaults.adapter=async config=>{const body=typeof config.data==='string'?JSON.parse(config.data):config.data;requests.push({...config,body});return {config,data:await handler({...config,body}),status:200,statusText:'OK',headers:{}};};
  container=document.createElement('div');document.body.append(container);root=createRoot(container);
  await act(async()=>root.render(createElement(Form,{booking,role,assignedReturn:extra.assignedReturn ?? true,onSaved:()=>{refreshes++;}})));
}
const button=name=>[...container.querySelectorAll('button')].find(e=>e.textContent.trim()===name);
async function click(name){await act(async()=>button(name).click());}
function failure(status){const e=Error('Fixture request failed');if(status)e.response={status,data:{message:'Cần xem trước lại'}};return e;}

async function field(label,value){await act(async()=>{const l=[...container.querySelectorAll('label')].find(x=>x.textContent.includes(label));const e=l.querySelector('input,textarea,select');const proto=e.tagName==='SELECT'?dom.window.HTMLSelectElement.prototype:e.tagName==='TEXTAREA'?dom.window.HTMLTextAreaElement.prototype:dom.window.HTMLInputElement.prototype;Object.getOwnPropertyDescriptor(proto,'value').set.call(e,value);e.dispatchEvent(new dom.window.Event('input',{bubbles:true}));e.dispatchEvent(new dom.window.Event('change',{bubbles:true}));});}

test('Staff proposal requires reason, sends server version and does not calculate late charges',async()=>{
 await mount();await field('Số tiền phạt khác','123456');await field('Lý do đề nghị','Other violation');await click('Gửi Admin duyệt');
 assert.equal(requests.length,1);assert.equal(requests[0].url,'/bookings/receipt%2Ffixture/other-penalties');
 assert.deepEqual(requests[0].body,{amountVnd:123456,reason:'Other violation',expectedVersion:3});assert.equal(refreshes,1);
 assert.equal(button('Gửi Admin duyệt').closest('fieldset').disabled,true);
});
const proposed={id:'penalty/1',amountVnd:123456,reason:'Other violation',status:'PENDING_APPROVAL'};
test('Admin approval and rejection send decision with version; rejection needs reason',async()=>{
 await mount(null,'ADMIN',{returnAssessment:{otherPenalties:[proposed]}});
 assert.match(container.textContent,/Chờ Admin duyệt/);assert.equal(button('Từ chối khoản phạt').disabled,true);
 await click('Duyệt khoản phạt');assert.equal(requests[0].url,'/bookings/receipt%2Ffixture/other-penalties/penalty%2F1/decision');
 assert.deepEqual(requests[0].body,{status:'APPROVED',expectedVersion:3});
 await mount(null,'ADMIN',{returnAssessment:{otherPenalties:[proposed]}});await field('Lý do từ chối','No evidence');await click('Từ chối khoản phạt');
 assert.deepEqual(requests[0].body,{status:'REJECTED',reason:'No evidence',expectedVersion:3});
});
test('Customer and wrong-branch Staff only read; rejected reason remains visible',async()=>{
 for(const role of ['USER','STAFF']){
  await mount(null,role,{assignedReturn:false,returnAssessment:{otherPenalties:[{...proposed,status:'REJECTED',decisionReason:'No evidence'}]}});
  assert.equal(container.querySelectorAll('button').length,0);assert.equal(container.querySelector('form'),null);
  assert.match(container.textContent,/Đã từ chối/);assert.match(container.textContent,/No evidence/);
 }
});
test('Backend errors are visible and uncertain results require reload without resubmission',async()=>{
 await mount(()=>{throw failure(409);},'STAFF',{assignedReturn:true,returnAssessment:{otherPenalties:[]}});
 await field('Số tiền phạt khác','100');await field('Lý do đề nghị','Reason');await click('Gửi Admin duyệt');
 assert.match(container.textContent,/Cần xem trước lại/);assert.equal(button('Gửi Admin duyệt').closest('fieldset').disabled,true);
 await click('Tải lại kết quả khoản phạt');assert.equal(refreshes,1);assert.equal(requests.length,1);
});
test('Approved amounts and pending proposals remain distinct in customer view',async()=>{
 await mount(null,'USER',{returnAssessment:{otherPenalties:[proposed,{...proposed,id:'2',status:'APPROVED'}]}});
 assert.match(container.textContent,/Chờ Admin duyệt/);assert.match(container.textContent,/Đã duyệt/);assert.equal(requests.length,0);
});

test('Empty reason and nonpositive amount do not send a proposal',async()=>{
 await mount(null,'STAFF',{assignedReturn:true,returnAssessment:{otherPenalties:[]}});
 await field('Số tiền phạt khác','100');await click('Gửi Admin duyệt');assert.equal(requests.length,0);
 await field('Lý do đề nghị','Reason');await field('Số tiền phạt khác','0');await click('Gửi Admin duyệt');assert.equal(requests.length,0);
});

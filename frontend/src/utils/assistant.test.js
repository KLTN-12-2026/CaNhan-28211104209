import assert from 'node:assert/strict';
import { test } from 'node:test';
import { assistantCriteria, assistantDraft, assistantQuota, assistantQuotaExhausted, assistantSearch, assistantVisible, extractedAssistantDraft } from './assistant.js';
const branches=[{id:'dn',status:'ACTIVE'},{id:'hn',status:'ACTIVE'},{id:'closed',status:'INACTIVE'}];
const valid={...assistantDraft(),start:'2100-10-20',end:'2100-10-24',pickupBranchId:'dn',returnBranchId:'hn',passengers:'4',budget:'3000000'};
test('USER assistant main routes exclude roles, auth and documents',()=>{
 for(const path of ['/','/vehicles','/vehicles/v1','/user/bookings','/user/bookings/order','/user/bookings/new','/user/profile','/ai/itinerary'])assert.equal(assistantVisible('USER',path),true,path);
 for(const role of ['ADMIN','STAFF',undefined])assert.equal(assistantVisible(role,'/'),false);
 for(const path of ['/admin','/staff/queue','/login','/register','/unauthorized','/user/bookings/id/contract','/ai/recommend','/ai/itinerary/x','/ai/itineraries'])assert.equal(assistantVisible('USER',path),false,path);
});
test('Criteria validate dates, budget, capacity and active branches; links preserve trip fields',()=>{
 const c=assistantCriteria(valid,branches);assert.equal(c.passengers,4);assert.equal(assistantCriteria({...valid,passengers:'1'},branches).passengers,1);assert.equal(c.budgetVndTotal,3000000);assert.equal(c.preferences.transmission,null);
 const params=new URLSearchParams(assistantSearch(c));assert.equal(params.get('start'),'2100-10-20');assert.equal(params.get('returnBranchId'),'hn');assert.equal(params.get('budget'),'3000000');assert.equal(params.has('ownerId'),false);
 for(const change of [{start:''},{end:'2100-10-19'},{end:'2100-02-30'},{passengers:'0'},{passengers:'4.5'},{budget:''},{budget:'3.5'},{budget:'9007199254740992'},{pickupBranchId:'closed'},{returnBranchId:'unknown'}])assert.throws(()=>assistantCriteria({...valid,...change},branches));
 assert.equal(assistantCriteria({...valid,budget:'0'},branches).budgetVndTotal,0);
 const restored=assistantDraft(new URLSearchParams('start=2100-10-20&end=2100-10-24&pickupBranchId=dn&budget=3000000'));assert.equal(restored.returnBranchId,'dn');assert.equal(restored.start,valid.start);assert.equal(assistantDraft(new URLSearchParams('start=bad')).start,'');
});

test('Extracted draft never guesses missing data or accepts unknown branches',()=>{
 const data={draft:{pickupDate:'2100-10-20',returnDate:'2100-10-24',pickupBranchId:'dn',returnBranchId:'hn',passengers:4,budgetVndTotal:3000000,transmission:'AUTO'}};
 assert.equal(extractedAssistantDraft(data,branches).budget,'3000000');
 assert.equal(extractedAssistantDraft({draft:{}},branches).passengers,'');
 for(const delta of [{pickupBranchId:'evil'},{pickupDate:'2100-02-30'},{budgetVndTotal:3.5},{passengers:12},{transmission:'EVIL'}])assert.throws(()=>extractedAssistantDraft({draft:{...data.draft,...delta}},branches));
 assert.throws(()=>extractedAssistantDraft({draft:null},branches));
});
test('C1.2 quota view trusts only a well-formed allowance and shows the reset in Vietnam time with the sample label',()=>{
 const body={limit:6,used:6,remaining:0,resetAt:'2026-11-11T17:00:00Z',hotline:{number:'10008888',sample:true}};
 const q=assistantQuota(body);assert.deepEqual(q,{limit:6,remaining:0,resetText:'00:00 12/11/2026',hotline:'10008888',sample:true});
 assert.match(assistantQuotaExhausted(q),/hết 6 lượt.*00:00 12\/11\/2026.*hotline 10008888 \(số mẫu dùng cho bản demo\)\.$/);
 assert.doesNotMatch(assistantQuotaExhausted(assistantQuota({...body,hotline:{number:'19001234',sample:false}})),/số mẫu/);
 // M2-F5: the chatbox has no criteria form any more; the notice points only to what is really there.
 assert.equal(assistantQuotaExhausted(q),'Bạn đã dùng hết 6 lượt hỏi trợ lý AI hôm nay; lượt mới có từ 00:00 12/11/2026. Bạn vẫn có thể tìm xe theo bộ lọc ở trang Tìm xe hoặc gọi hotline 10008888 (số mẫu dùng cho bản demo).');
 assert.doesNotMatch(assistantQuotaExhausted(q),/biểu mẫu/);
 for(const bad of [null,'x',{...body,remaining:7},{...body,remaining:-1},{...body,limit:1.5},{...body,resetAt:'later'},{...body,hotline:{number:'<b>',sample:true}},{...body,hotline:{number:'10008888'}}])assert.equal(assistantQuota(bad),null,JSON.stringify(bad));
});

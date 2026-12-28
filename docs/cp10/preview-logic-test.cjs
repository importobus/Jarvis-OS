// DOM fixture tests JS behavior only; not layout, accessibility tree or actual browser.
const fs=require('fs'),vm=require('vm'),assert=require('assert/strict'),path=require('path');
class Element {
 constructor(){this.children=[];this.attrs={};this.dataset={};this.style={};this.value='';this.textContent=''}
 replaceChildren(...x){this.children=x}
 append(...x){this.children.push(...x)}
 setAttribute(k,v){this.attrs[k]=v}
 focus(){}
 click(){this.onclick?.()}
}
const ids=Object.fromEntries(['main','subtitle','title','count','slot','nav','search','list','detail','notice','language'].map(x=>[x,new Element()]));
const modes=['living','minimal','spatial'].map(mode=>Object.assign(new Element(),{dataset:{mode}}));
const root=new Element(),document={documentElement:root,getElementById:id=>ids[id],createElement:()=>new Element(),querySelectorAll:()=>modes};
const html=fs.readFileSync(path.join(__dirname,'directions.html'),'utf8');
vm.runInNewContext(html.match(/<script>([\s\S]*)<\/script>/)[1],{document});
for(const mode of modes){
 mode.click();assert.equal(ids.main.className,mode.dataset.mode);
 for(let i=0;i<5;i++){
  ids.nav.children[i].click();assert.ok(ids.list.children.length);
  ids.list.children.at(-1).click();assert.ok(ids.detail.children[2].textContent);
 }
}
ids.search.oninput({target:{value:'Gemini'}});assert.ok(ids.list.children.length);
ids.language.click();assert.equal(root.dir,'ltr');
ids.language.click();assert.equal(root.dir,'rtl');
const routes=JSON.parse(fs.readFileSync(path.join(__dirname,'route-inventory.json')));
assert.equal(routes.length,32);assert.equal(new Set(routes.map(r=>r.id)).size,32);
console.log('PASS: 15 domain/detail interactions, search, 3 directions, RTL/LTR, 32 unique routes (DOM fixture only)');

<script setup lang="ts">
import {computed,ref,watch} from 'vue'
import {useI18n} from 'vue-i18n'
import {parseCatalog,destination,type Catalog} from './connectors'
const props=defineProps<{scope:string}>()
const emit=defineEmits<{invalidate:[],apply:[endpoint:string,name:string,args:string,auth:string]}>()
const {t}=useI18n()
const catalog=ref<Catalog>(),base=ref(''),name=ref(''),error=ref(false),diff=ref('')
const changes=ref<string[]>([]),fileName=ref('')
let generation=0
const entry=computed(()=>catalog.value?.items.find(i=>i.name===name.value))
const url=computed(()=>entry.value?destination(base.value,entry.value.path):'')
const compatible=computed(()=>catalog.value?.kind===props.scope.split(':')[1])
const applied=ref(false)
function invalidate(){
 if(applied.value)emit('invalidate')
 applied.value=false
}
watch([name,base],invalidate)
function apply(){
 if(!entry.value||!url.value||!compatible.value)return
 emit('apply',url.value,entry.value.name,JSON.stringify(entry.value.args),entry.value.auth)
 applied.value=true
}
async function read(event:Event){
 const input=event.target as HTMLInputElement,file=input.files?.[0]
 if(!file)return
 invalidate()
 input.value='';fileName.value=file.name;changes.value=[]
 const id=++generation,prior=catalog.value
 catalog.value=undefined;name.value=base.value=diff.value='';error.value=false
 try{
  if(file.size>1048576)throw Error()
  const next=parseCatalog(JSON.parse(await file.text()))
  if(id!==generation)return
  if(prior?.kind===next.kind){
   const old=new Map(prior.items.map(x=>[x.name,JSON.stringify(x)]))
   const added=next.items.filter(x=>!old.has(x.name)).length
   const changed=next.items.filter(x=>old.has(x.name)&&old.get(x.name)!==JSON.stringify(x)).length
   const names=new Set(next.items.map(x=>x.name))
   changes.value=[
    ...next.items.filter(x=>!old.has(x.name)).map(x=>'+ '+x.name),
    ...next.items.filter(x=>old.has(x.name)&&old.get(x.name)!==JSON.stringify(x)).map(x=>'Δ '+x.name),
    ...Array.from(old.keys()).filter(x=>!names.has(x)).map(x=>'− '+x)
   ]
   diff.value=t('cnDiff',{added,changed,removed:old.size-next.items.length+added})
  }
  catalog.value=next
 }catch{if(id===generation)error.value=true}
}
</script>
<template>
<div class="connector">
 <b>{{t('cnTitle')}}</b><p>{{t('cnHint')}}</p>
 <label class="picker"><span>{{t('cnSelect')}}</span>{{fileName||'JSON · OpenAPI / MCP'}}<input id="cnFile" type="file" accept=".json,application/json" :aria-label="t('cnTitle')" @change="read"></label>
 <p v-if="error" role="alert">{{t('cnError')}}</p>
 <template v-if="catalog">
  <p>{{catalog.kind==='api'?'OpenAPI':'MCP'}} · {{t('cnCount',{ok:catalog.items.length,skip:catalog.skipped})}} {{diff}}</p>
  <div v-if="changes.length" class="diff"><span v-for="line in changes" :key="line">{{line}}</span></div>
  <p v-if="!compatible">{{t('cnMismatch')}}</p>
  <template v-else-if="catalog.items.length">
   <label>{{t('cnOperation')}}<select id="cnName" v-model="name"><option value="">—</option><option v-for="i in catalog.items" :value="i.name" :key="i.name">{{i.name}} {{i.path}}</option></select></label>
   <label>{{t(catalog.kind==='api'?'cnBase':'obEndpoint')}}<input id="cnBase" v-model.trim="base" placeholder="https://erp.example.org"></label>
   <div v-if="entry" class="preview">
    <b>{{scope}} → {{entry.name}}</b><div>{{url||'—'}}</div>
    <div>{{entry.auth}} · SEC_UPSTREAM_{{scope.split(':')[2]}}</div>
    <div v-for="(values,key) in entry.args" :key="key">{{key}} · {{values.join(' / ')}}</div>
   </div>
   <button id="cnApply" :disabled="!url||!entry" @click="apply">{{t('cnApply')}}</button>
  </template>
 </template>
</div>
</template>
<style scoped>
.connector{margin:18px 0;padding:18px;border:1px solid #acdcd4;border-radius:14px;background:linear-gradient(115deg,#effaf7,#eef5ff);overflow-wrap:anywhere}
.connector p{font-size:13px;color:#415771;line-height:1.6}
.connector label{margin:10px 0;display:block}
.connector input,.connector select{width:100%;max-width:100%;min-width:0}
.preview{background:#12334a;color:#d5f6ff;border-radius:10px;padding:14px;font-size:13px;line-height:1.8}
.preview b{color:#57e2c7}
.connector button{margin-top:12px;background:#096b61;color:white}
.connector .picker{position:relative;display:flex;align-items:center;gap:12px;flex-wrap:wrap;padding:10px;border:1px dashed #569c9c;border-radius:10px;color:#24526b;background:#ffffffb8;font-size:13px}
.picker span{padding:7px 12px;border-radius:8px;background:#d9f5ee;color:#065c52;font-weight:600}
.picker:focus-within{outline:2px solid #10746f}
.connector .picker input{position:absolute;inset:0;height:100%;opacity:0;cursor:pointer}
.diff{display:flex;gap:6px;flex-wrap:wrap;max-height:100px;overflow:auto}
.diff span{border-radius:7px;background:#ffefd6;color:#804610;padding:5px 9px;font-size:12px}
</style>

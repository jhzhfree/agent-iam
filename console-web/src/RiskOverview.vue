<script setup lang="ts">
import {computed,ref} from 'vue'
import {useI18n} from 'vue-i18n'
const props=defineProps<{api:(path:string)=>Promise<any>}>()
defineEmits<{reviews:[]}>()
const {t,locale}=useI18n()
type Snapshot={gateway_available:boolean,gateway:Record<string,number>,iam:{sampled_at:string,denied:number,pending:number,actionable:number,urgent:number,sync_issues:number}}
const data=ref<Snapshot>(),busy=ref(false)
const gw=computed(()=>data.value?.gateway_available?data.value.gateway:null)
const kinds=['llm','mcp','agent','api']
const peak=computed(()=>Math.max(1,...kinds.map(k=>gw.value?.[k]??0)))
async function load(){
 if(busy.value)return
 busy.value=true
 try{data.value=await props.api('operations/overview')}
 catch{data.value=undefined}
 finally{busy.value=false}
}
defineExpose({load})
</script>
<template>
<div class="posture" :aria-busy="busy">
 <div class="top"><strong>{{t('riskTitle')}}</strong>
  <small role="status">{{busy?t('opLoading'):data?new Date(data.iam.sampled_at).toLocaleString(locale):t('riskOffline')}}</small>
 </div>
 <div v-if="data" class="panels">
  <div>
   <div class="top"><b>{{t('riskGateway')}}</b><span class="badge" :class="{bad:!gw}">{{gw?t('riskLive'):t('riskOffline')}}</span></div>
   <template v-if="gw">
    <div class="figures">
     <div v-for="k in ['total','critical','holds']" :key="k">{{t('risk_'+k)}}<strong :class="{hot:k==='critical'&&gw[k]}">{{gw[k]}}</strong></div>
    </div>
    <div class="channels"><div v-for="k in kinds" :key="k">{{k.toUpperCase()}} <b>{{gw[k]}}</b><i><em :style="{width:gw[k]/peak*100+'%'}"/></i></div></div>
    <small>{{t('riskScope')}}</small>
   </template>
   <p v-else>{{t('riskConnect')}}</p>
  </div>
  <div><b>{{t('riskIAM')}}</b>
   <div class="figures"><div>{{t('riskDenied')}}<strong>{{data.iam.denied}}</strong></div><div>{{t('riskPending')}}<strong>{{data.iam.pending}}</strong></div><div>{{t('riskSoon')}}<strong :class="{hot:data.iam.urgent}">{{data.iam.urgent}}</strong></div></div>
   <button @click="$emit('reviews')">{{t('riskReview')}} · {{data.iam.actionable}} →</button>
   <small>{{t('riskSync')}} · {{data.iam.sync_issues}}</small>
  </div>
 </div>
 <div v-if="gw" class="delivery"><b>Webhook · 24h</b><span v-for="k in ['sent','retry','failed']" :key="k" :class="{hot:k==='failed'&&gw[k]}">{{t('risk_'+k)}} <b>{{gw[k]}}</b></span></div>
</div>
</template>
<style scoped>
.posture{background:linear-gradient(112deg,#142b48 10%,#113952 60%,#0a504e);color:white;padding:20px 24px;border-radius:16px;box-shadow:0 6px 16px #15375314;margin-bottom:20px}
.top,.delivery{display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap}
.top strong{font-size:18px}.panels{display:grid;grid-template-columns:1.2fr 1fr;gap:24px;border-top:1px solid #ffffff29;padding-top:16px;margin-top:14px}
.panels>div+div{border-left:1px solid #ffffff29;padding-left:24px}
.figures,.channels{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:8px;margin:14px 0;color:#c8dbea;font-size:13px}
.figures strong{display:block;color:white;font-size:26px;line-height:1.45;font-variant-numeric:tabular-nums}
.channels{grid-template-columns:repeat(4,minmax(0,1fr));font-size:12px}
.channels i,.channels em{display:block;height:5px;border-radius:4px;background:#ffffff28;margin-top:6px}
.channels em{background:#57dfc4}
.posture small,.posture p{color:#c1d8e4;display:block;font-size:12px;line-height:1.5}
.posture button{display:block;background:#b6f6e7;color:#084944;border:0;font-weight:650;padding:9px 14px;border-radius:8px;margin-bottom:10px}
.posture button:hover{background:white}
.delivery{justify-content:flex-start;gap:12px 25px;margin-top:16px;padding-top:14px;border-top:1px solid #ffffff29;font-size:13px;color:#dfedf6}
.badge{font-size:12px;color:#8df3d9}.posture .bad,.posture .hot{color:#ffbf86}
@media(max-width:1020px){.panels{grid-template-columns:1fr;gap:16px}.panels>div+div{padding:16px 0 0;border-left:0;border-top:1px solid #ffffff29}.posture{padding:16px}.figures{font-size:12px}}
</style>

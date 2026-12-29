<script setup lang="ts">
import {onMounted,ref} from 'vue'
import {useI18n} from 'vue-i18n'

const props=defineProps<{api:(path:string)=>Promise<unknown>}>()
const {t,locale}=useI18n()
type Counts={pending:number,urgent:number}
const counts=ref<Counts>()
const loading=ref(false)
const updated=ref<Date>()
async function load(){
  if(loading.value)return
  loading.value=true
  counts.value=undefined
  updated.value=undefined
  try{
    const data=await props.api('operations/gateway-inbox') as {available:boolean,counts?:Counts}
    const c=data?.counts
    if(data?.available===true && c && Number.isSafeInteger(c.pending) && Number.isSafeInteger(c.urgent)
      && c.urgent>=0 && c.pending>=c.urgent){
      counts.value=c
      updated.value=new Date()
    }
  } catch {
    // Gateway connectivity is independent of IAM review permissions.
  } finally {loading.value=false}
}
onMounted(load)
defineExpose({load})
</script>

<template>
 <section class="gateway-inbox" :aria-busy="loading" :aria-label="t('gatewayInbox')">
  <div class="caption">
   <b>{{t('gatewayInbox')}}</b>
   <small>{{t('gatewayInboxScope')}}</small>
  </div>
  <div class="metric">{{t('riskPending')}}<strong>{{counts?.pending??'—'}}</strong></div>
  <div class="metric" :class="{urgent:counts?.urgent}">{{t('riskSoon')}}<strong>{{counts?.urgent??'—'}}</strong></div>
  <div class="status" role="status">
   <template v-if="loading">{{t('gatewayLoading')}}</template>
   <template v-else-if="updated">{{t('opTime')}} {{updated.toLocaleTimeString(locale)}}</template>
   <template v-else>{{t('riskOffline')}} · {{t('riskConnect')}}</template>
  </div>
 </section>
</template>

<style scoped>
.gateway-inbox{display:grid;grid-template-columns:minmax(0,1.7fr) repeat(2,minmax(0,1fr));gap:14px;padding:20px;background:var(--suite-rail);border-radius:var(--suite-radius);color:white;align-items:center}
.caption b{font-size:16px}
.caption small,.status{font-size:12px;color:#c5d9eb;display:block;line-height:1.6}
.caption small{margin-top:6px}
.metric{border-inline-start:1px solid #ffffff36;padding-inline-start:18px;color:#d8edea;font-size:13px}
.metric strong{display:block;color:#83efda;font-size:26px;margin-top:4px}
.urgent strong{color:#ffce82}
.status{grid-column:1/-1;border-top:1px solid #ffffff29;padding-top:10px}
@media(max-width:700px){
 .gateway-inbox{grid-template-columns:repeat(2,minmax(0,1fr));padding:16px}
 .caption{grid-column:1/-1}
 .metric{padding-inline-start:10px}
}
</style>

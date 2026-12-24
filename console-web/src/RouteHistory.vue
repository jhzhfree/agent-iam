<script setup lang="ts">
import {ref,onMounted} from 'vue'
import {useI18n} from 'vue-i18n'
import type {Route} from './route'
const props=defineProps<{route:Route;api:(path:string)=>Promise<any>}>()
const {t,locale}=useI18n()
type Entry={id:number;actor:string;created_at:string;event_type:string;detail:string|null}
const entries=ref<Entry[]>([]),busy=ref(false),failed=ref(false)
async function load(){
 const r=props.route
 busy.value=true
 failed.value=false
 try{
  entries.value=await props.api('operations/history?'+new URLSearchParams({app:r.app_id,agent:r.agent_id,scope:r.scope}))
 }catch{failed.value=true}
 finally{busy.value=false}
}
onMounted(load)
</script>
<template>
<section class="history">
 <h3>{{t('historyTitle')}}</h3>
 <small>{{t('historyHint')}}</small>
 <p role="status" v-if="busy">{{t('opLoading')}}</p>
 <p v-else-if="failed" role="alert">{{t('error')}} <button type="button" @click="load">{{t('refresh')}}</button></p>
 <p v-else-if="!entries.length">{{t('opEmpty')}}</p>
 <ol v-else tabindex="0" :aria-label="t('historyTitle')">
  <li v-for="e in entries" :key="e.id" :class="e.event_type">
   <b>{{t('ev'+e.event_type)}}</b>
   <time>{{new Date(e.created_at).toLocaleString(locale)}}</time>
   <div v-if="e.detail">{{e.event_type==='GATEWAY_AUTHORIZED'?t(e.detail):e.detail}} <span v-if="e.event_type==='GATEWAY_AUTHORIZED'&&route.expected_mode&&e.detail!==route.expected_mode" class="pill MODE">{{t('modeDrift')}}</span></div>
   <small>{{e.actor}}</small>
  </li>
 </ol>
</section>
</template>
<style scoped>
.history{border-top:1px solid #e4ebf4;margin-top:16px}
.history h3{margin:14px 0 3px;font-size:15px}
.history small,time{font-size:12px;color:#586b84}
ol{list-style:none;max-height:220px;overflow:auto;padding:4px 8px 0;margin:12px 0 0;background:#f7f9fc;border-radius:10px}
li{position:relative;margin-left:8px;border-left:2px solid #d6e2ed;padding:8px 0 10px 16px;font-size:13px;line-height:1.6}
li:before{content:"";position:absolute;top:14px;left:-5px;width:8px;height:8px;background:#5776d4;border-radius:50%}
.ROUTE_CLAIM:before{background:#df871d}
.ROUTE_CLOSE:before,.SCOPE_ATTESTED:before{background:#009883}
time{float:right}
li small{display:block;clear:both}
@media(max-width:600px){time{float:none;display:block}}
</style>

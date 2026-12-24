<script setup lang="ts">
import {computed,ref} from 'vue'
import {useI18n} from 'vue-i18n'
const {t}=useI18n()
const props=defineProps<{app:string,edges:Edge[]}>()
type Edge={instance?:string;user:number;octop:string;agent:string;cron:string;enabled:boolean;server:string;scope:string;issues:string[];id:string}
const query=ref(''), risks=ref(false)
const visible=computed(()=>props.edges.filter(e=>(!risks.value||e.issues.length)&&
 [e.instance,e.user,e.octop,e.agent,e.cron,e.server,e.scope,...e.issues].join(' ').toLowerCase().includes(query.value.toLowerCase())))
const tasks=computed(()=>props.edges.filter(e=>e.issues.length))
function download(){
 const data=JSON.stringify({app:props.app,tasks:tasks.value},null,2)
 const link=document.createElement('a')
 link.href=URL.createObjectURL(new Blob([data],{type:'application/json'}))
 link.download='workflow-review.json'
 link.click()
 setTimeout(()=>URL.revokeObjectURL(link.href),1000)
}
</script>
<template>
 <section id="workflow-assets">
  <h3>{{t('wfTitle')}} · {{tasks.length}} / {{edges.length}}</h3>
  <p>{{t('wfHint')}}</p>
  <div class="fields">
   <label>{{t('assetSearch')}}<input v-model.trim="query" type="search"></label>
   <label><input type="checkbox" v-model="risks">{{t('assets_gaps')}}</label>
   <button :disabled="!tasks.length" @click="download">{{t('wfExport')}}</button>
  </div>
  <div class="table"><table>
   <thead><tr><th>Octop</th><th>{{t('agent_id')}}</th><th>{{t('wfCron')}}</th><th>MCP</th><th>{{t('routeScope')}}</th><th>{{t('linkFinding')}}</th></tr></thead>
   <tbody><tr v-for="e in visible" :key="e.id">
    <td><b v-if="e.instance">{{e.instance}} · </b>#{{e.user}} → {{e.octop||'—'}}</td><td>{{e.agent||'—'}}</td>
    <td>{{e.cron||'—'}} <span v-if="e.cron">{{t(String(e.enabled))}}</span></td>
    <td>{{e.server||'—'}}</td><td>{{e.scope||'—'}}</td>
    <td :class="{error:e.issues.length}">{{e.issues.join(' · ')||'—'}}</td>
   </tr></tbody>
  </table></div>
 </section>
</template>
<style scoped>td{overflow-wrap:anywhere;max-width:220px}</style>

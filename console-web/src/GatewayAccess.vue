<script setup lang="ts">
import WorkforceApps from './WorkforceApps.vue'
import AssetInventory from './AssetInventory.vue'
import Coverage from './Coverage.vue'
import Protection from "./Protection.vue"
import Organization from "./Organization.vue"
import DirectoryLinks from './DirectoryLinks.vue'
import ApplicationGroups from './ApplicationGroups.vue'
import { ref, watch, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'

type Policy = { scope: string; enabled: boolean; require_dpop: boolean; revision: number }
const props = defineProps<{
  initial?: string
  apps: Record<string, any>[]
  api: (path: string, method?: string, data?: unknown) => Promise<any>
}>()
const { t } = useI18n()
const app = ref(''), scope = ref(''), proof = ref(true), enabled = ref(true)
const error = ref(''), busy = ref(false), rules = ref<Policy[]>([])
let generation = 0
async function load() {
  const request = ++generation
  rules.value = []
  error.value = ''
  if (!app.value) return
  try {
    const data = await props.api('applications/' + app.value + '/gateway-access')
    if (request === generation) rules.value = data
  } catch {
    if (request === generation) error.value = t('error')
  }
}
defineExpose({load})
onMounted(()=>{if(props.initial)app.value=props.initial})
watch(app, () => {
  scope.value = ''
  proof.value = enabled.value = true
  load()
})
async function save() {
  if (busy.value || !confirm(t('confirmPolicy') + ' ' + scope.value)) return
  busy.value = true
  try {
    await props.api('applications/' + app.value + '/gateway-access/' + encodeURIComponent(scope.value),
      'PUT', {enabled: enabled.value, require_dpop: proof.value})
    await load()
  } catch { error.value = t('error') }
  finally { busy.value = false }
}
function edit(row: Policy) {
  scope.value = row.scope
  proof.value = row.require_dpop
  enabled.value = row.enabled
}
</script>

<template>
  <form @submit.prevent="save">
    <div class="fields">
      <label>{{ t('applications') }}
        <select required v-model="app" :disabled="busy">
          <option disabled value="">—</option>
          <option v-for="a in apps" :key="a.id" :value="a.id">{{a.name}} · {{a.resource}}</option>
        </select>
      </label>
      <label>{{ t('routeScope') }}
        <input required pattern="proxy:(llm|mcp|agent|api):[a-z][a-z0-9_\-]{0,62}" v-model="scope" placeholder="proxy:mcp:search">
      </label>
      <label>{{ t('mode') }}
        <select v-model="proof"><option :value="true">DPoP</option><option :value="false">DPoP / API Key</option></select>
      </label>
      <label>{{ t('enabled') }}
        <select v-model="enabled"><option :value="true">{{ t('true') }}</option><option :value="false">{{t('false')}}</option></select>
      </label>
    </div>
    <p class="hint">{{t('policyHelp')}}</p>
    <button class="primary" :disabled="busy">{{t('saveRoute')}}</button>
  </form>
  <p role="alert" v-if="error">{{error}}</p>
  <section class="table" v-if="app">
    <table v-if="rules.length"><thead><tr>
      <th>{{t('routeScope')}}</th><th>{{t('mode')}}</th><th>{{t('enabled')}}</th><th>{{t('revision')}}</th><th></th>
    </tr></thead><tbody>
      <tr v-for="r in rules" :key="r.scope">
        <td>{{r.scope}}</td><td>{{r.require_dpop?'DPoP':'DPoP / API Key'}}</td>
        <td>{{t(String(r.enabled))}}</td><td>{{r.revision}}</td>
        <td><button @click="edit(r)">{{t('editRoute')}}</button></td>
      </tr>
    </tbody></table>
    <p v-else>{{t('empty')}}</p>
  </section>
  <ApplicationGroups v-if="app" :key="app" :app="app" :api="api" />
  <DirectoryLinks v-if="app" :key="'directory-'+app" :app="app" :api="api" />
  <AssetInventory :api="api" v-if="app" :key="'inventory-'+app" :app="app" />
  <Coverage v-if="app" :key="'coverage-'+app" :app="app" :api="api" />
  <Protection v-if="app" :key="'protection-'+app" :app="app" :api="api" />
  <Organization :api="api" />
  <WorkforceApps :api="api" />
</template>

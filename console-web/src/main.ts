import {createApp} from 'vue';import {createI18n} from 'vue-i18n';import Keycloak from 'keycloak-js';import App from './App.vue';import en from './en.json';import zh from './zh.json';import './style.css';
const locale=localStorage.getItem('locale')==='zh-CN'?'zh-CN':'en-US';
const i18n=createI18n({legacy:false,locale,fallbackLocale:'en-US',messages:{'en-US':en,'zh-CN':zh}});
const kc=new Keycloak({url:'http://localhost:8080',realm:'management',clientId:'agentiam-console'});
try{await kc.init({onLoad:'login-required',pkceMethod:'S256',checkLoginIframe:false});createApp(App,{kc}).use(i18n).mount('#app')}catch{document.getElementById('app')!.textContent=locale==='zh-CN'?'身份服务连接失败，请确认 Keycloak 已启动。':'Identity service unavailable. Verify Keycloak is running.'}

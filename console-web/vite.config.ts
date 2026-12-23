import {defineConfig} from 'vite';import vue from '@vitejs/plugin-vue';export default defineConfig({plugins:[vue()],build:{target:'es2022'},server:{proxy:{'/api':'http://localhost:8081'}}});

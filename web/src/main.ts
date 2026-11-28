import { createApp } from 'vue'
import App from './App.vue'
import { router } from './router'
import { store } from './lib/store'
import './style.css'

// 页面加载即初始化（claim 配对码 → 连接信令 → 健康轮询）
store.init()

createApp(App).use(router).mount('#app')

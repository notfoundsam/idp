import '@idp/ui/styles'
import './theme.css'
import { createOpsClient } from '@idp/api-client'
import { passkeysSupported } from '@idp/ui'
import { createApp } from 'vue'
import { createWebHistory } from 'vue-router'
import { takeToken } from './address'
import { createOps } from './api'
import App from './App.vue'
import { englishOnly } from './i18n'
import { createOpsRouter } from './router'

const token = takeToken(window)
const router = createOpsRouter(createWebHistory('/'))

const app = createApp(App, {
  ops: createOps(
    (hooks) => createOpsClient({ version: __APP_VERSION__, ...hooks }),
    passkeysSupported(window) ? window.navigator.credentials : null,
  ),
  token,
})
  .use(router)
  .use(englishOnly())

// The app decides between the enrolment and the login by the route, so it mounts once the first route is resolved.
void router.isReady().then(() => app.mount('#app'))

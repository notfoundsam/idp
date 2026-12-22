import '@idp/ui/styles'
import './theme.css'
import { createOpsClient } from '@idp/api-client'
import { passkeysSupported } from '@idp/ui'
import { createApp } from 'vue'
import { pageAt, takeToken } from './address'
import { createOps } from './api'
import App from './App.vue'
import { englishOnly } from './i18n'

const token = takeToken(window)

createApp(App, {
  ops: createOps(createOpsClient({ version: __APP_VERSION__ }), passkeysSupported(window) ? window.navigator.credentials : null),
  page: pageAt(window.location.pathname),
  token,
})
  .use(englishOnly())
  .mount('#app')

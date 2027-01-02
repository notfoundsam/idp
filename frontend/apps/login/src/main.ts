import '@idp/ui/styles'
import './layout.css'
import { browserPage, createAccountClient, createClient, createReloader, Release, reloadOnChunkError } from '@idp/api-client'
import { cookieStorage, createI18n, passkeysSupported } from '@idp/ui'
import { createApp, reactive } from 'vue'
import App from './App.vue'
import { browserNavigation, createLogin } from './login'
import { pageAt, reloadOnNewLink, takeLink } from './pages'
import { createPasskeyOffer, platformVerifiesUser } from './passkeyOffer'

const { token, username } = takeLink(window)
reloadOnNewLink(window)
const release = reactive(new Release(__APP_VERSION__))
const reload = createReloader(browserPage(window))
reloadOnChunkError(window, reload)

const options = {
  version: release.version,
  onAppVersion: (version: string) => release.observe(version),
  onUpgradeRequired: () => release.upgradeRequired(),
}

const credentials = passkeysSupported(window) ? window.navigator.credentials : null
const account = createAccountClient(options)
const offer = createPasskeyOffer({
  account,
  credentials,
  verifiesUser: () => platformVerifiesUser(window),
})

createApp(App, {
  login: createLogin({ client: createClient(options), release, reload, navigation: browserNavigation(window), offer, account }),
  release,
  credentials,
  host: window.location.hostname,
  reloadPage: () => window.location.reload(),
  page: pageAt(window.location.pathname),
  token,
  username,
})
  .use(createI18n({ languages: window.navigator.languages, storage: () => cookieStorage(document) }))
  .mount('#app')

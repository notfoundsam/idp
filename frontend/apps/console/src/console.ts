import { ApiError, lacksFeature, reachedUserLimit, type AccountClient, type AdminClient, type Release } from '@idp/api-client'
import { createI18n, LANDING, MATCH_MEDIA } from '@idp/ui'
import { MutationCache, QueryCache, QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { createPinia } from 'pinia'
import { createApp, type App, type Plugin } from 'vue'
import { createRouter, type RouterHistory } from 'vue-router'
import { ENTITLEMENTS } from './admin/entitlements'
import { useAdminStore } from './admin/store'
import ConsoleApp from './App.vue'
import { CONSOLE, loginPath, type Browser } from './context'
import { resettable } from './store'

export interface ConsoleDependencies {
  client: AccountClient
  admin: AdminClient
  release: Release
  browser: Browser
  history: RouterHistory
  /** Tests want a key that no dictionary has to throw. */
  strictTexts?: boolean
}

/** The pages share the layout with the logout, except the one that follows a logout. */
export const routes = [
  {
    path: '/',
    component: () => import('./AccountLayout.vue'),
    children: [
      { path: '', name: 'home', component: () => import('./views/HomeView.vue') },
      { path: 'security', name: 'security', component: () => import('./views/SecurityView.vue') },
      { path: 'sessions', name: 'sessions', component: () => import('./views/SessionsView.vue') },
      {
        path: 'admin',
        component: () => import('./admin/AdminSection.vue'),
        children: [
          { path: '', redirect: { name: 'home' } },
          { path: 'users', name: 'users', component: () => import('./admin/users/UsersView.vue') },
          { path: 'users/import', name: 'import', component: () => import('./admin/users/import/ImportView.vue') },
          { path: 'users/links', name: 'links', component: () => import('./admin/users/links/LinksView.vue') },
          { path: 'users/:id', name: 'user', component: () => import('./admin/users/UserView.vue'), props: true },
          { path: 'groups', name: 'groups', component: () => import('./admin/groups/GroupsView.vue') },
          { path: 'groups/:id', name: 'group', component: () => import('./admin/groups/GroupView.vue'), props: true },
          { path: 'directory', name: 'directory', component: () => import('./admin/directory/DirectoryView.vue') },
          { path: 'policy', name: 'policy', component: () => import('./admin/policies/PolicyView.vue') },
          {
            path: 'service-providers',
            name: 'service-providers',
            component: () => import('./admin/service-providers/ServiceProvidersView.vue'),
          },
          {
            path: 'service-providers/:id',
            name: 'service-provider',
            component: () => import('./admin/service-providers/ServiceProviderView.vue'),
            props: true,
          },
          {
            path: 'service-providers/:id/provisioning',
            name: 'provisioning',
            component: () => import('./admin/service-providers/provisioning/ProvisioningView.vue'),
            props: true,
          },
          { path: 'signing-keys', name: 'signing-keys', component: () => import('./admin/service-providers/SigningKeysView.vue') },
          { path: 'audit', name: 'audit', component: () => import('./admin/audit/AuditView.vue') },
          { path: 'plan', name: 'plan', component: () => import('./admin/plan/PlanView.vue') },
        ],
      },
    ],
  },
  { path: '/signed-out', name: 'signed-out', component: () => import('./views/SignedOutView.vue') },
  { path: '/:rest(.*)*', redirect: '/' },
]

const LEAVING_MS = 5_000

export function createConsole({ client, admin, release, browser, history, strictTexts }: ConsoleDependencies) {
  // The page sends several requests at once; a second navigation to the login would abort the first. One the user refused, to keep what the
  // page shows once, is no longer under way after a while, and the next request leads to the login again.
  let leftAt = -Infinity
  const signIn = (error: unknown) => {
    if (Date.now() - leftAt < LEAVING_MS || !(error instanceof ApiError && error.status === 401)) return
    leftAt = Date.now()
    browser.assign(loginPath(router.resolve(router.currentRoute.value.fullPath).href))
  }
  const pinia = createPinia()
  /** The plan or the count of users changed since the page read them, so the page reads them anew and hides what is gone. */
  const onError = (error: unknown) => {
    signIn(error)
    if (lacksFeature(error) || reachedUserLimit(error)) void queries.invalidateQueries({ queryKey: ENTITLEMENTS })
  }
  /** A change the plan refused also tells the admin why; the read anew above stays the only one. */
  const onChangeError = (error: unknown) => {
    onError(error)
    if (lacksFeature(error)) useAdminStore(pinia).refusal = 'feature-required'
    else if (reachedUserLimit(error)) useAdminStore(pinia).refusal = 'user-limit'
  }
  const queries = new QueryClient({
    queryCache: new QueryCache({ onError }),
    mutationCache: new MutationCache({ onError: onChangeError }),
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  })
  const resetStores = resettable(pinia)
  const router = createRouter({ history, routes })
  const i18n = createI18n(browser, { strict: strictTexts })

  // A new release loads on the next page with a full navigation, so a form being filled in is never lost.
  router.beforeEach((to, from) => {
    if (from.matched.length === 0 || !release.newer) return true
    browser.assign(router.resolve(to).href)
    return false
  })

  // The address leads to a section once. One that comes back later, such as after a change, leaves the page where the user scrolled it.
  let landed = false
  const landsOn = (anchor: string) => {
    if (landed || router.currentRoute.value.hash !== `#${anchor}`) return false
    landed = true
    return true
  }

  const plugin: Plugin = {
    install(app: App) {
      app.use(i18n)
      app.use(pinia)
      app.use(router)
      app.use(VueQueryPlugin, { queryClient: queries })
      app.provide(CONSOLE, { client, admin, release, browser, resetStores })
      app.provide(MATCH_MEDIA, browser.matchMedia)
      app.provide(LANDING, landsOn)
    },
  }
  return { plugin, router, queries, pinia, i18n }
}

export function createConsoleApp(dependencies: ConsoleDependencies) {
  return createApp(ConsoleApp).use(createConsole(dependencies).plugin)
}

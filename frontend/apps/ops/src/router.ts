import { createRouter, type RouteRecordRaw, type RouterHistory } from 'vue-router'
import { ENROL_PATH } from './address'
import CatalogChangePage from './pages/CatalogChangePage.vue'
import EnrolPage from './pages/EnrolPage.vue'
import MyPasskeysPage from './pages/MyPasskeysPage.vue'
import NewProductChangePage from './pages/NewProductChangePage.vue'
import NewTenantRequestPage from './pages/NewTenantRequestPage.vue'
import OperatorChangePage from './pages/OperatorChangePage.vue'
import OperatorsPage from './pages/OperatorsPage.vue'
import ProductPage from './pages/ProductPage.vue'
import ProductsPage from './pages/ProductsPage.vue'
import RequestPage from './pages/RequestPage.vue'
import RequestsPage from './pages/RequestsPage.vue'
import TenantPage from './pages/TenantPage.vue'
import TenantsPage from './pages/TenantsPage.vue'

/**
 * `ops` serves the app at every path outside `/api/`. The enrolment needs no session, every other page does. The app is small and
 * internal, so it ships as one bundle.
 */
export const routes: RouteRecordRaw[] = [
  { path: ENROL_PATH, name: 'enrol', component: EnrolPage },
  { path: '/', name: 'requests', component: RequestsPage },
  { path: '/requests/new', name: 'new-tenant', component: NewTenantRequestPage, props: { kind: 'CREATE' } },
  { path: '/requests/:id', name: 'request', component: RequestPage, props: true },
  { path: '/tenants', name: 'tenants', component: TenantsPage },
  { path: '/tenants/:id', name: 'tenant', component: TenantPage, props: true },
  {
    path: '/tenants/:tenantId/entitlements',
    name: 'new-entitlements',
    component: NewTenantRequestPage,
    props: (route) => ({ kind: 'ENTITLEMENTS', tenantId: route.params.tenantId }),
  },
  {
    path: '/tenants/:tenantId/admin-reinvite',
    name: 'new-reinvite',
    component: NewTenantRequestPage,
    props: (route) => ({ kind: 'REINVITE', tenantId: route.params.tenantId }),
  },
  { path: '/products', name: 'products', component: ProductsPage },
  { path: '/products/new', name: 'new-product', component: NewProductChangePage },
  { path: '/products/:id', name: 'product', component: ProductPage, props: true },
  { path: '/products/:productId/settings', name: 'change-product', component: NewProductChangePage, props: true },
  { path: '/catalog-changes/:id', name: 'catalog-change', component: CatalogChangePage, props: true },
  { path: '/operators', name: 'operators', component: OperatorsPage },
  { path: '/operator-changes/:id', name: 'operator-change', component: OperatorChangePage, props: true },
  { path: '/me/passkeys', name: 'my-passkeys', component: MyPasskeysPage },
  { path: '/:rest(.*)*', redirect: '/' },
]

export function createOpsRouter(history: RouterHistory) {
  return createRouter({ history, routes })
}

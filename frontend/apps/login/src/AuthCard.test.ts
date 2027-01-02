import { uiEn } from '@idp/ui'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, test } from 'vitest'
import AuthCard from './AuthCard.vue'
import { LOGIN_TEXTS, loginEn } from './i18n'
import { testI18n } from './testing'

afterEach(() => {
  document.documentElement.lang = ''
})

function card(props: { identity?: string | null } = {}, i18n = testI18n()) {
  return mount(AuthCard, {
    props: { host: 'acme.idp.test', title: 'Sign in', ...props },
    slots: { default: '<form data-testid="body"></form>', links: '<a href="/login/">Back</a>' },
    global: { plugins: [i18n] },
  })
}

describe('the card of the login', () => {
  test('shows the platform logo, the host and the title above the body, in a main landmark', () => {
    const wrapper = card()
    const main = wrapper.get('main')
    expect(main.get('[role="img"]').attributes('aria-label')).toBe(uiEn['logo.label'])
    expect(main.get('[data-testid="auth-host"]').text()).toBe('acme.idp.test')
    expect(main.get('h1').text()).toBe('Sign in')
    expect(main.find('[data-testid="body"]').exists()).toBe(true)
  })

  test('names the account only when there is one', () => {
    expect(card().find('[data-testid="flow-login"]').exists()).toBe(false)
    expect(card({ identity: null }).find('[data-testid="flow-login"]').exists()).toBe(false)
    const named = card({ identity: 'alice@acme.test' })
    expect(named.get('[data-testid="flow-login"]').text()).toBe('alice@acme.test')
    expect(named.text()).toContain(loginEn['flow.signingInAs'])
  })

  test('has the links of the page and the language switcher in its footer', () => {
    const footer = card().get('footer')
    expect(footer.get('a').attributes('href')).toBe('/login/')
    expect(footer.find('[data-testid="language-switcher"]').exists()).toBe(true)
  })

  test('leaves the links out when the page has none', () => {
    const wrapper = mount(AuthCard, { props: { host: 'acme.idp.test', title: 'Sign in' }, global: { plugins: [testI18n()] } })
    expect(wrapper.get('footer').find('a').exists()).toBe(false)
  })

  test('picking a language translates the card and keeps the choice', async () => {
    const i18n = testI18n()
    const wrapper = card({ identity: 'alice@acme.test' }, i18n)
    await wrapper.get('select').setValue('ja')
    await flushPromises()
    expect(wrapper.text()).toContain(LOGIN_TEXTS.ja['flow.signingInAs'])
    expect(document.documentElement.lang).toBe('ja')
    expect(i18n.stored).toEqual(new Map([['__Host-locale', 'ja']]))
  })
})

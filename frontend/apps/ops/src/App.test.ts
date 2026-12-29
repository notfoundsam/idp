import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, test } from 'vitest'
import { createMemoryHistory } from 'vue-router'
import App from './App.vue'
import { englishOnly } from './i18n'
import { createOpsRouter } from './router'
import { ENROLMENT_OPTIONS, fakeCredentials, LOGIN_OPTIONS, opsWith, refused, SESSION } from './testing'

afterEach(() => {
  document.body.replaceChildren()
})

async function mounted(setup: ReturnType<typeof opsWith>, page: 'home' | 'enrol' = 'home', token: string | null = null) {
  const router = createOpsRouter(createMemoryHistory())
  await router.push(page === 'enrol' ? '/enrol' : '/')
  await router.isReady()
  const wrapper = mount(App, { props: { ops: setup.ops, token }, global: { plugins: [router, englishOnly()] }, attachTo: document.body })
  await flushPromises()
  return wrapper
}

/** The home page of a signed-in operator lists the tenant requests, none in these tests. */
function withEnvironment(label: string | Error = 'staging', credentials?: CredentialsContainer | null) {
  const setup = opsWith(credentials)
  setup.answer('getEnvironment', label instanceof Error ? label : { label })
  setup.answer('listRequests', { requests: [], next: null }, { requests: [], next: null })
  return setup
}

describe('the environment banner', () => {
  test('names the environment on every page', async () => {
    const home = withEnvironment('staging')
    home.answer('getSession', refused(401))
    expect((await mounted(home)).get('[data-testid="environment-banner"]').text()).toBe('Environment: staging')
    const enrol = withEnvironment('staging')
    expect((await mounted(enrol, 'enrol', 't')).get('[data-testid="environment-banner"]').text()).toBe('Environment: staging')
  })

  test('is red in production alone', async () => {
    const staging = withEnvironment('staging')
    staging.answer('getSession', refused(401))
    expect((await mounted(staging)).get('[data-testid="environment-banner"]').classes()).not.toContain('environment--production')
    const production = withEnvironment('Production')
    production.answer('getSession', refused(401))
    expect((await mounted(production)).get('[data-testid="environment-banner"]').classes()).toContain('environment--production')
  })

  test('an environment that does not load reads as production', async () => {
    const setup = withEnvironment(refused(503))
    setup.answer('getSession', refused(401))
    const banner = (await mounted(setup)).get('[data-testid="environment-banner"]')
    expect(banner.classes()).toContain('environment--production')
    expect(banner.text()).toContain('unknown')
  })
})

describe('the login', () => {
  test('a browser without a session is asked to log in, and the operator shows once logged in', async () => {
    const setup = withEnvironment()
    setup.answer('getSession', refused(401))
    setup.answer('loginOptions', LOGIN_OPTIONS)
    setup.answer('login', SESSION)
    const wrapper = await mounted(setup)
    expect(wrapper.find('[data-testid="operator"]').exists()).toBe(false)
    await wrapper.get('[data-testid="login"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="operator"]').text()).toBe('Olga Operator')
    expect(wrapper.get('h1').text()).toBe('Tenant requests')
  })

  test('a live session goes straight to the home page', async () => {
    const setup = withEnvironment()
    setup.answer('getSession', SESSION)
    const wrapper = await mounted(setup)
    expect(wrapper.find('[data-testid="login"]').exists()).toBe(false)
    expect(wrapper.get('[data-testid="operator"]').text()).toBe('Olga Operator')
  })

  test('a refused passkey says so and stays on the login', async () => {
    const setup = withEnvironment()
    setup.answer('getSession', refused(401))
    setup.answer('loginOptions', LOGIN_OPTIONS)
    setup.answer('login', refused(422))
    const wrapper = await mounted(setup)
    await wrapper.get('[data-testid="login"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="login-problem"]').text()).toContain('does not log in')
    expect(wrapper.find('[data-testid="operator"]').exists()).toBe(false)
  })

  test('a browser without passkeys cannot start a login', async () => {
    const setup = withEnvironment('staging', null)
    setup.answer('getSession', refused(401))
    const wrapper = await mounted(setup)
    expect(wrapper.get('[data-testid="login"]').attributes('disabled')).toBeDefined()
    expect(wrapper.get('[data-testid="no-passkeys"]').text()).toContain('no passkeys')
  })

  test('ops out of reach is not taken for a missing session', async () => {
    const setup = withEnvironment()
    setup.answer('getSession', refused(502))
    const wrapper = await mounted(setup)
    expect(wrapper.find('[data-testid="login"]').exists()).toBe(false)
    expect(wrapper.get('[data-testid="session-failed"]').text()).toContain('cannot be reached')
  })

  test('logging out ends the session and returns to the login, also when the session had ended already', async () => {
    for (const answer of ['empty', refused(401)]) {
      const setup = withEnvironment()
      setup.answer('getSession', SESSION)
      setup.answer('logout', answer)
      const wrapper = await mounted(setup)
      await wrapper.get('[data-testid="logout"]').trigger('click')
      await flushPromises()
      expect(setup.calls.at(-1)?.operation).toBe('logout')
      expect(wrapper.find('[data-testid="operator"]').exists()).toBe(false)
      expect(wrapper.find('[data-testid="login"]').exists()).toBe(true)
    }
  })
})

describe('the enrolment', () => {
  test('creates the passkey from the token of the link, then sends the operator to log in', async () => {
    const authenticator = fakeCredentials()
    const setup = withEnvironment('staging', authenticator.credentials)
    setup.answer('enrolmentOptions', ENROLMENT_OPTIONS)
    setup.answer('enrol', 'empty')
    const wrapper = await mounted(setup, 'enrol', 'the-token')
    expect(setup.calls.map((it) => it.operation)).toEqual(['getEnvironment'])
    expect(wrapper.find('[data-testid="operator"]').exists()).toBe(false)
    await wrapper.get('#label').setValue('Laptop')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(setup.calls.at(-1)?.args[0]).toMatchObject({ token: 'the-token', label: 'Laptop' })
    expect(wrapper.get('[data-testid="enrolled"]').text()).toContain('Log in')
    expect(wrapper.get('[data-testid="to-login"]').attributes('href')).toBe('/')
  })

  test('a spent link says so and creates nothing', async () => {
    const authenticator = fakeCredentials()
    const setup = withEnvironment('staging', authenticator.credentials)
    setup.answer('enrolmentOptions', refused(422))
    const wrapper = await mounted(setup, 'enrol', 'spent')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(wrapper.get('[data-testid="enrol-problem"]').text()).toContain('no longer works')
    expect(authenticator.asked.create).toEqual([])
    expect(wrapper.find('[data-testid="enrolled"]').exists()).toBe(false)
  })

  test('a browser without passkeys says so and cannot create one', async () => {
    const wrapper = await mounted(withEnvironment('staging', null), 'enrol', 'the-token')
    expect(wrapper.get('[data-testid="no-passkeys"]').text()).toContain('no passkeys')
    expect(wrapper.get('[data-testid="enrol"]').attributes('disabled')).toBeDefined()
  })

  test('a link without its token offers nothing to submit', async () => {
    const setup = withEnvironment()
    const wrapper = await mounted(setup, 'enrol', null)
    expect(wrapper.find('form').exists()).toBe(false)
    expect(wrapper.get('[data-testid="enrol-broken-link"]').text()).toContain('incomplete')
  })
})

describe('the language', () => {
  test('is English whatever the browser prefers or another app stored', () => {
    expect(englishOnly().locale.value).toBe('en')
  })
})

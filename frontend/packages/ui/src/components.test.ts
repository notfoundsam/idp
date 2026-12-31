import { Release } from '@idp/api-client'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, test, vi } from 'vitest'
import { nextTick, reactive } from 'vue'
import CardPage from './components/CardPage.vue'
import LanguageSwitcher from './components/LanguageSwitcher.vue'
import { createI18n, LOCALE_KEY, type I18n } from './i18n'
import { en } from './i18n/en'
import NewPassword from './NewPassword.vue'
import { otpauthUri } from './otpauth'
import { qrModules } from './qr'
import QrCode from './QrCode.vue'
import RecoveryCodeList from './RecoveryCodeList.vue'
import TotpSetup from './TotpSetup.vue'
import UpdateBanner from './UpdateBanner.vue'

const global = () => ({
  plugins: [createI18n({ languages: ['en-US'], storage: () => ({ getItem: () => null, setItem: () => {} }) }, { strict: true })],
})

describe('the recovery codes', () => {
  afterEach(() => vi.unstubAllGlobals())

  test('are listed in their order, each as code, with the advice to save them', () => {
    const wrapper = mount(RecoveryCodeList, { props: { codes: ['code-2', 'code-1'] }, global: global() })
    expect(wrapper.text()).toContain(en['recoveryCodes.advice'])
    expect(wrapper.get('[data-testid="recovery-codes"]').findAll('li code').map((it) => it.text())).toEqual(['code-2', 'code-1'])
  })

  test('are copied one to a line, and the page says whether the browser allowed it', async () => {
    const writeText = vi.fn().mockResolvedValueOnce(undefined).mockRejectedValueOnce(new DOMException('denied', 'NotAllowedError'))
    vi.stubGlobal('navigator', { clipboard: { writeText } })
    const wrapper = mount(RecoveryCodeList, { props: { codes: ['code-2', 'code-1'] }, global: global() })
    expect(wrapper.get('[role="status"]').text()).toBe('')
    await wrapper.get('button').trigger('click')
    await flushPromises()
    expect(writeText).toHaveBeenCalledWith('code-2\ncode-1')
    expect(wrapper.get('[role="status"]').text()).toBe(en['recoveryCodes.copied'])
    await wrapper.get('button').trigger('click')
    await flushPromises()
    expect(wrapper.get('[role="status"]').text()).toBe(en['recoveryCodes.notCopied'])
  })
})

describe('the QR code', () => {
  test('is an SVG image named for the authenticator app that draws the modules of the value on white', () => {
    const value = 'otpauth://totp/acme.idp.test?secret=JBSWY3DPEHPK3PXP'
    const wrapper = mount(QrCode, { props: { value }, global: global() })
    const { size, path } = qrModules(value)
    expect(wrapper.get('svg').attributes()).toMatchObject({ role: 'img', 'aria-label': en['qrCode.label'], viewBox: `0 0 ${size} ${size}` })
    expect(wrapper.get('rect').attributes()).toMatchObject({ width: `${size}`, height: `${size}`, fill: '#fff' })
    expect(wrapper.get('path').attributes()).toMatchObject({ d: path, fill: '#000' })
    expect(wrapper.find('[style]').exists()).toBe(false)
  })
})

describe('the setup of an authenticator app', () => {
  test('offers the key as a QR code, as grouped text and as a link for this device', () => {
    const wrapper = mount(TotpSetup, { props: { secret: 'JBSWY3DPEHPK3PXP', host: 'acme.idp.test', account: 'alice@acme.test' }, global: global() })
    const uri = otpauthUri('JBSWY3DPEHPK3PXP', 'acme.idp.test', 'alice@acme.test')
    expect(wrapper.text()).toContain(en['totpSetup.scan'])
    expect(wrapper.get('[data-testid="qr-code"] path').attributes('d')).toBe(qrModules(uri).path)
    expect(wrapper.get('[data-testid="totp-secret"]').text()).toBe('JBSW Y3DP EHPK 3PXP')
    expect(wrapper.text()).toContain(en['totpSetup.key'])
    expect(wrapper.get('a').attributes('href')).toBe(uri)
    expect(wrapper.get('a').text()).toBe(en['totpSetup.openApp'])
    expect(wrapper.find('[style]').exists()).toBe(false)
  })
})

describe('the card page', () => {
  test('shows the logo, the host and the title in a main landmark, then the content and the footer', () => {
    const wrapper = mount(CardPage, {
      props: { host: 'acme.idp.test', title: 'Signed out' },
      slots: { header: '<p data-testid="more">more</p>', default: '<p data-testid="content">content</p>', footer: '<a href="/">Back</a>' },
      global: global(),
    })
    const main = wrapper.get('main')
    expect(main.get('[role="img"]').attributes('aria-label')).toBe(en['logo.label'])
    expect(main.get('[data-testid="auth-host"]').text()).toBe('acme.idp.test')
    expect(main.get('h1').text()).toBe('Signed out')
    expect(main.get('header [data-testid="more"]').text()).toBe('more')
    expect(main.get('[data-testid="content"]').text()).toBe('content')
    expect(main.get('footer a').attributes('href')).toBe('/')
  })

  test('has no footer when the page gives none', () => {
    const wrapper = mount(CardPage, { props: { host: 'acme.idp.test', title: 'Signed out' }, global: global() })
    expect(wrapper.find('footer').exists()).toBe(false)
  })
})

describe('the update banner', () => {
  test('is hidden while the release matches', () => {
    const wrapper = mount(UpdateBanner, { props: { release: reactive(new Release('1.0.0')), reloadPage: () => {} }, global: global() })
    expect(wrapper.find('[data-testid="update-banner"]').exists()).toBe(false)
  })

  test('names the moment a newer release loads, a step by default or a page', async () => {
    const release = reactive(new Release('1.0.0'))
    release.observe('1.1.0')
    const step = mount(UpdateBanner, { props: { release, reloadPage: () => {} }, global: global() })
    const page = mount(UpdateBanner, { props: { release, reloadPage: () => {}, next: 'page' }, global: global() })
    expect(step.text()).toBe(en['update.availableNextStep'])
    expect(page.text()).toBe(en['update.availableNextPage'])
    expect(page.find('button').exists()).toBe(false)
  })

  test('offers a reload when the server requires one', async () => {
    let reloads = 0
    const release = reactive(new Release('1.0.0'))
    release.upgradeRequired()
    const wrapper = mount(UpdateBanner, { props: { release, reloadPage: () => reloads++ }, global: global() })
    expect(wrapper.get('p').text()).toBe(en['problem.outdated'])
    expect(wrapper.get('button').text()).toBe(en['update.reload'])
    await wrapper.get('button').trigger('click')
    expect(reloads).toBe(1)
  })
})

describe('the new password', () => {
  test('is a password field that recommends 15 characters in the hint that describes it', async () => {
    const wrapper = mount(NewPassword, { props: { modelValue: '' }, global: global() })
    expect(wrapper.get('label').text()).toBe(en['newPassword.label'])
    expect(wrapper.get('input').attributes()).toMatchObject({ type: 'password', autocomplete: 'new-password', minlength: '8' })
    expect(wrapper.get(`#${wrapper.get('input').attributes('aria-describedby')}`).text()).toBe(
      'Use 8 to 128 characters, 15 or more is recommended: a few random words are long and easy to remember. ' +
        'A common password, or one that contains your name, your email address, your username or the name of this service, is refused.',
    )
    await wrapper.get('input').setValue('typed')
    expect(wrapper.emitted('update:modelValue')).toEqual([['typed']])
  })
})

describe('the language switcher', () => {
  const picker = (languages: readonly string[], stored: string | null = null) => {
    const writes: [string, string][] = []
    const i18n = createI18n({
      languages,
      storage: () => ({ getItem: () => stored, setItem: (key: string, value: string) => void writes.push([key, value]) }),
    })
    return { i18n, writes, wrapper: mount(LanguageSwitcher, { global: { plugins: [i18n] } }) }
  }

  const names = (i18n: I18n) => mount(RecoveryCodeList, { props: { codes: [] }, global: { plugins: [i18n] } })

  test('names each language in itself, in a labelled native select of the current language', () => {
    const { wrapper } = picker(['ru-RU'])
    const select = wrapper.get('select')
    expect(wrapper.get('label').text()).toBe('Язык')
    expect(wrapper.get('label').attributes('for')).toBe(select.attributes('id'))
    expect(select.findAll('option').map((it) => [it.attributes('value'), it.attributes('lang'), it.text()])).toEqual([
      ['en', 'en', 'English'],
      ['ru', 'ru', 'Русский'],
      ['ja', 'ja', '日本語'],
    ])
    expect(select.element.value).toBe('ru')
  })

  test('stores the pick and shows the texts of @idp/ui in it', async () => {
    const { i18n, writes, wrapper } = picker(['en-US'])
    const codes = names(i18n)
    expect(writes).toEqual([])
    await wrapper.get('select').setValue('ja')
    await nextTick()
    expect(writes).toEqual([[LOCALE_KEY, 'ja']])
    expect(document.documentElement.lang).toBe('ja')
    expect(wrapper.get('label').text()).toBe('言語')
    expect(codes.text()).toContain('リカバリーコード')
  })

  test('ignores a value that names no language of the pages', async () => {
    const { i18n, writes, wrapper } = picker(['en-US'])
    const select = wrapper.get('select')
    const option = document.createElement('option')
    option.value = 'de'
    select.element.append(option)
    await select.setValue('de')
    expect(writes).toEqual([])
    expect(i18n.locale.value).toBe('en')
  })
})

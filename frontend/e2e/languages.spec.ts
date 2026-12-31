import type { Page } from '@playwright/test'
import { ACME, ALICE, atConsole, BOB, enterTotp, expectLocalStorage, fitsWidth, sentToLogin } from './support/login'
import { expect, test } from './support/test'

/** The words a test of a language looks for, written out here: the specs never import the dictionaries of the apps. */
const LANGUAGES = [
  {
    locale: 'ru',
    user: ALICE,
    title: 'Вход',
    login: 'Почта или логин',
    next: 'Далее',
    password: 'Пароль',
    signIn: 'Войти',
    totp: { code: 'Код из приложения-аутентификатора', verify: 'Проверить' },
    console: 'Способы входа',
    accountMenu: 'Меню аккаунта',
    signOut: 'Выйти',
    signedOut: 'Вы вышли из аккаунта.',
  },
  {
    locale: 'ja',
    user: BOB,
    title: 'サインイン',
    login: 'メールアドレスまたはユーザー名',
    next: '次へ',
    password: 'パスワード',
    signIn: 'サインイン',
    totp: { code: '認証アプリのコード', verify: '確認' },
    console: 'サインイン方法',
    accountMenu: 'アカウントメニュー',
    signOut: 'サインアウト',
    signedOut: 'サインアウトしました。',
  },
] as const

const storage = (page: Page) => page.evaluate(() => Object.entries(localStorage))

/** Each language signs in as a user of its own, so none waits for a new TOTP code. */
test.describe('a language picked on the sign-in page', () => {
  for (const language of LANGUAGES) {
    test(`${language.locale}: the console keeps it until the logout`, async ({ page }) => {
      test.setTimeout(120_000)
      await page.goto(`${ACME}/login/`)
      await expect(page.locator('html')).toHaveAttribute('lang', 'en')
      expectLocalStorage(await storage(page), null)

      await page.getByLabel('Language').selectOption(language.locale)
      await expect(page.getByRole('heading', { name: language.title, exact: true })).toBeVisible()
      await expect(page.locator('html')).toHaveAttribute('lang', language.locale)
      expectLocalStorage(await storage(page), language.locale)
      await fitsWidth(page)
      await page.getByLabel(language.login).fill(language.user.login)
      await page.getByRole('button', { name: language.next, exact: true }).click()
      await page.getByLabel(language.password, { exact: true }).fill(language.user.password)
      await page.getByRole('button', { name: language.signIn, exact: true }).click()
      await enterTotp(page, language.user, language.totp)

      await atConsole(page, language.user.login)
      await expect(page.getByRole('heading', { level: 1 })).toHaveText(language.console)
      await expect(page.locator('html')).toHaveAttribute('lang', language.locale)
      expectLocalStorage(await storage(page), language.locale)
      await fitsWidth(page)
      await page.reload()
      await expect(page.getByRole('heading', { level: 1 })).toHaveText(language.console)

      await page.getByRole('button', { name: language.accountMenu }).click()
      await page.getByRole('menuitem', { name: language.signOut }).click()
      await expect(page.getByTestId('signed-out')).toHaveText(language.signedOut)
      await expect.poll(() => storage(page)).toEqual([])

      await sentToLogin(page)
      await expect(page.getByRole('heading', { name: 'Sign in', exact: true })).toBeVisible()
      await expect(page.locator('html')).toHaveAttribute('lang', 'en')
      expectLocalStorage(await storage(page), null)
    })
  }
})

test.describe('a browser that asks for Russian', () => {
  test.use({ locale: 'ru-RU' })

  test('gets the login and the console in Russian without a pick, and nothing is kept', async ({ page }) => {
    await page.goto(`${ACME}/login/`)
    await expect(page.getByRole('heading', { name: 'Вход', exact: true })).toBeVisible()
    await expect(page.locator('html')).toHaveAttribute('lang', 'ru')
    await expect(page.getByLabel('Язык')).toHaveValue('ru')
    expectLocalStorage(await storage(page), null)

    await page.goto(`${ACME}/console/signed-out`)
    await expect(page.getByTestId('signed-out')).toHaveText('Вы вышли из аккаунта.')
    await expect(page.locator('html')).toHaveAttribute('lang', 'ru')
    await expect(page).toHaveTitle('Ваш аккаунт')
    expectLocalStorage(await storage(page), null)
  })
})

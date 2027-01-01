import type { Browser, BrowserContextOptions, Locator, Page } from '@playwright/test'
import { randomBytes } from 'node:crypto'
import { contextApi, registerSp, uniqueSp } from './support/admin'
import { expectAccessible } from './support/axe'
import {
  acceptInvitation,
  ACME,
  atConsole,
  CONSOLE,
  enrollTotp,
  enterLogin,
  enterPassword,
  enterRecoveryCode,
  enterTotp,
  fitsWidth,
  HANDOVER_ADMIN,
  NARROW,
  newPassword,
  NO_ACCESS,
  sentToLogin,
  signIn,
  signOut,
} from './support/login'
import { linkFromMail, mailIds } from './support/mail'
import { authnRequest, responseTo, samlResponseOf, serveAcs, type TestSp } from './support/saml'
import { expect, test } from './support/test'

const CARD = /\/console\/admin\/users\/([0-9a-f-]{36})$/
const SECURITY = `${CONSOLE}security`
const PHONE = { viewport: NARROW, deviceScaleFactor: 3, isMobile: true, hasTouch: true }

/** The words the pages show, written out here: the specs never import the dictionaries of the apps. */
const ENGLISH = {
  locale: 'en-US',
  invite: 'Invite a user',
  submit: 'Invite',
  title: (user: string) => `QR code for ${user}`,
  copy: 'Copy the link',
  copied: 'Copied.',
  done: 'Done',
  again: (user: string) => `Make a new QR code for ${user}?`,
  makeNew: 'Make a new one',
  makeReset: 'New password by QR code',
  invitation: 'Accept your invitation',
  reset: 'Set a new password',
  username: 'Username',
  forgot: 'No email address in your account?',
  addEmail: 'Add an email address',
  email: 'Email address',
  removeEmail: 'Remove email',
  recoveryCode: 'Use a recovery code instead',
  notices: 'Changes to your sign-in',
  passwordReset: 'A new password was set with a QR code or a link from an administrator',
  known: 'Yes, I know about this',
  unknown: 'No, this was not me',
  advice: 'Someone else may have access to your account',
}
type Texts = typeof ENGLISH

const LANGUAGES: Texts[] = [
  ENGLISH,
  {
    locale: 'ru-RU',
    invite: 'Пригласить пользователя',
    submit: 'Пригласить',
    title: (user) => `QR-код для ${user}`,
    copy: 'Скопировать ссылку',
    copied: 'Скопировано.',
    done: 'Готово',
    again: (user) => `Создать новый QR-код для ${user}?`,
    makeNew: 'Создать новый',
    makeReset: 'Новый пароль по QR-коду',
    invitation: 'Принять приглашение',
    reset: 'Новый пароль',
    username: 'Логин',
    forgot: 'В вашем аккаунте нет почты?',
    addEmail: 'Добавить адрес почты',
    email: 'Адрес почты',
    removeEmail: 'Удалить почту',
    recoveryCode: 'Использовать код восстановления',
    notices: 'Изменения в способах входа',
    passwordReset: 'Задан новый пароль по QR-коду или ссылке от администратора',
    known: 'Да, я об этом знаю',
    unknown: 'Нет, это не я',
    advice: 'Доступ к вашему аккаунту может быть у кого-то ещё',
  },
  {
    locale: 'ja-JP',
    invite: 'ユーザーを招待',
    submit: '招待',
    title: (user) => `${user} の QR コード`,
    copy: 'リンクをコピー',
    copied: 'コピーしました。',
    done: '完了',
    again: (user) => `${user} の新しい QR コードを作成しますか？`,
    makeNew: '新しく作成',
    makeReset: 'QR コードでパスワードを再設定',
    invitation: '招待を承諾',
    reset: '新しいパスワードの設定',
    username: 'ユーザー名',
    forgot: 'アカウントにメールアドレスが登録されていない場合は',
    addEmail: 'メールアドレスを追加',
    email: 'メールアドレス',
    removeEmail: 'メールアドレスを削除',
    recoveryCode: '代わりにリカバリーコードを使う',
    notices: 'サインイン方法の変更',
    passwordReset: '管理者からの QR コードまたはリンクで、新しいパスワードが設定されました',
    known: 'はい、心当たりがあります',
    unknown: 'いいえ、心当たりがありません',
    advice: 'ほかの人がアカウントを使える状態になっている可能性があります',
  },
]

/** The dialog shows the link only as a drawing, so a test takes the one it copies, and closes the dialog. */
async function handedOver(page: Page, user: string, texts: Texts = ENGLISH): Promise<string> {
  const dialog = page.getByRole('dialog', { name: texts.title(user), exact: true })
  await expect(dialog.getByTestId('qr-code')).toBeVisible()
  await dialog.getByRole('button', { name: texts.copy, exact: true }).click()
  await expect(dialog.getByRole('status')).toHaveText(texts.copied)
  const link = await page.evaluate(() => navigator.clipboard.readText())
  await dialog.getByRole('button', { name: texts.done, exact: true }).click()
  await expect(dialog).toHaveCount(0)
  return link
}

/** From an empty page: at the path of the link itself, the browser would only change the fragment and load nothing. */
async function open(page: Page, link: string) {
  await page.goto('about:blank')
  await page.goto(link)
}

/** Into the tab that already shows the page of the link. The page takes the token out of the address once it has the new one. */
async function paste(page: Page, link: string) {
  await page.goto(link)
  await expect(page).toHaveURL(link.split('#')[0] ?? '')
}

/** Waits for [shown], which tells that the page has read what it shows, and checks the page with [dialog] open on it. */
async function checked(page: Page, shown: Locator, dialog?: Locator) {
  await expect(shown).toBeVisible()
  await fitsWidth(page, dialog)
  await expectAccessible(page)
}

/** The page after a login that tells [changes], the newest first. */
async function noticed(page: Page, changes: string[], texts: Texts = ENGLISH) {
  await expect(page.getByRole('heading', { name: texts.notices, exact: true })).toBeVisible()
  const listed = page.getByTestId('notices').getByRole('listitem')
  await expect(listed).toHaveCount(changes.length)
  for (const [index, change] of changes.entries()) await expect(listed.nth(index)).toContainText(change)
}

/** An admin at a desk and an employee with a phone, who has a staff number and no mailbox. */
test.describe('a user without an email', () => {
  test.describe.configure({ mode: 'serial', timeout: 150_000 })

  const username = `E2E-${randomBytes(6).toString('hex')}`
  const created: string[] = []
  const { name: serviceName, entityId } = uniqueSp()
  const sp: TestSp = { entityId, acs: `${entityId}/acs` }
  let service = ''
  let admin: Page
  let phone: Page
  let codes: string[] = []
  let password = ''

  async function newPage(browser: Browser, options: BrowserContextOptions = {}): Promise<Page> {
    const context = await browser.newContext(options)
    await context.grantPermissions(['clipboard-read', 'clipboard-write'], { origin: ACME })
    return context.newPage()
  }

  /** Creates a user with [login] alone from the dialog of the users page, whom the test erases in the end, and waits for the card. */
  async function create(page: Page, login: string, texts: Texts = ENGLISH) {
    const dialog = page.getByRole('dialog', { name: texts.invite })
    await dialog.getByLabel(texts.username, { exact: true }).fill(login)
    await dialog.getByRole('button', { name: texts.submit, exact: true }).click()
    await expect(page).toHaveURL(CARD)
    created.push(CARD.exec(page.url())?.[1] ?? '')
  }

  const card = () => `${CONSOLE}admin/users/${created[0]}`

  test.beforeAll(async ({ browser }) => {
    admin = await newPage(browser)
    phone = await newPage(browser, PHONE)
  })

  test.afterAll(async () => {
    const context = admin.context()
    // Asserting here would hide the failure of a test behind one of the cleanup.
    for (const user of created) await contextApi(context, 'DELETE', `/api/admin/users/${user}`).catch(() => undefined)
    if (service !== '') await contextApi(context, 'DELETE', `/api/admin/service-providers/${service}`).catch(() => undefined)
    await phone.context().close()
    await context.close()
  })

  test('gets in by the QR code of the admin, signs in with the username, sets a new password by another QR code, and reads of each change', async ({ request }) => {
    await acceptInvitation(admin, request, HANDOVER_ADMIN)
    await enrollTotp(admin)
    await atConsole(admin, HANDOVER_ADMIN)

    await admin.getByTestId('admin-nav').getByRole('link', { name: 'Users' }).click()
    await admin.getByRole('button', { name: ENGLISH.invite }).click()
    const inviting = admin.getByRole('dialog', { name: ENGLISH.invite })
    await inviting.getByRole('button', { name: ENGLISH.submit, exact: true }).click()
    await expect(inviting).toContainText('Enter an email or a username.')
    await create(admin, username)
    const invitation = await handedOver(admin, username)
    expect(invitation).toMatch(new RegExp(`^${ACME}/invite#token=[A-Za-z0-9_-]{43}&login=${username}$`))
    await expect(admin.getByTestId('user-login')).toHaveText(username)
    await expect(admin.getByTestId('profile-username')).toHaveText(username)
    await expect(admin.getByRole('button', { name: 'Send the invitation again' })).toHaveCount(0)

    await phone.goto(`${ACME}/invite`)
    await expect(phone.getByRole('alert')).toContainText('This link is incomplete.')
    await paste(phone, invitation)
    await expect(phone.getByRole('heading', { name: ENGLISH.invitation })).toBeVisible()
    await expect(phone.getByLabel('Username')).toHaveValue(username)
    password = newPassword()
    await phone.getByLabel('New password').fill(password)
    await phone.getByRole('button', { name: 'Set password' }).tap()
    const enrolled = await enrollTotp(phone)
    codes = enrolled.codes
    await atConsole(phone, username)
    await signOut(phone)

    await open(phone, invitation)
    await phone.getByLabel('New password').fill(newPassword())
    await phone.getByRole('button', { name: 'Set password' }).tap()
    await expect(phone.getByRole('alert')).toContainText('ask your administrator for a new invitation')

    await phone.goto(`${ACME}/login/`)
    await enterLogin(phone, username.toLowerCase())
    await enterPassword(phone, password)
    await enterTotp(phone, enrolled.secret)
    await noticed(phone, ['An authenticator app was added'])
    await phone.getByRole('button', { name: ENGLISH.known }).tap()
    await atConsole(phone, username)

    await phone.goto(`${ACME}/login/?reauthenticate`)
    await enterLogin(phone, username)
    await phone.getByRole('link', { name: 'Forgot your password?' }).tap()
    await expect(phone.getByTestId('no-email')).toContainText('Ask your administrator for a QR code')

    await admin.goto(card())
    await expect(admin.getByTestId('user-status')).toHaveText('Active')
    await admin.getByRole('button', { name: ENGLISH.makeReset }).click()
    const voided = await handedOver(admin, username)
    await expect(admin.getByTestId('link-until')).toBeVisible()
    await admin.getByRole('button', { name: ENGLISH.makeReset }).click()
    const question = admin.getByRole('alertdialog', { name: ENGLISH.again(username) })
    await expect(question).toContainText('The QR code and the link made before stop working.')
    await question.getByRole('button', { name: ENGLISH.makeNew }).click()
    const reset = await handedOver(admin, username)
    expect(reset).toMatch(new RegExp(`^${ACME}/reset-password#token=[A-Za-z0-9_-]{43}&login=${username}$`))

    password = newPassword()
    await open(phone, voided)
    await phone.getByLabel('New password').fill(password)
    await phone.getByRole('button', { name: 'Set password' }).tap()
    await expect(phone.getByRole('alert')).toContainText('ask your administrator for a new QR code')
    await paste(phone, reset)
    await expect(phone.getByRole('heading', { name: ENGLISH.reset })).toBeVisible()
    await expect(phone.getByRole('alert')).toHaveCount(0)
    await expect(phone.getByLabel('Username')).toHaveValue(username)
    await phone.getByLabel('New password').fill(password)
    await phone.getByRole('button', { name: 'Set password' }).tap()
    await expect(phone.getByTestId('password-changed')).toBeVisible()

    await sentToLogin(phone)
    await enterLogin(phone, username)
    await enterPassword(phone, password)
    await enterRecoveryCode(phone, codes[0] ?? '')
    await noticed(phone, [ENGLISH.passwordReset])
    await phone.getByRole('button', { name: ENGLISH.unknown }).tap()
    await expect(phone.getByRole('heading', { name: ENGLISH.advice })).toBeFocused()
    const [methods] = await Promise.all([phone.waitForEvent('popup'), phone.getByRole('link', { name: 'Open “Sign-in methods” in a new tab' }).tap()])
    await expect(methods).toHaveURL(SECURITY)
    await expect(methods.getByTestId('totp-status')).toBeVisible()
    await methods.close()
    await phone.getByRole('button', { name: 'Continue without confirming' }).tap()
    await atConsole(phone, username)
  })

  test('is told why a service that needs an email refuses, and led to where one is added', async () => {
    service = await registerSp(admin, serviceName, entityId)
    await admin.goto(`${CONSOLE}admin/service-providers/${service}`)
    await admin.getByLabel('NameID').selectOption('EMAIL')
    await admin.getByRole('button', { name: 'Save settings' }).click()
    await expect(admin.getByTestId('settings-saved')).toBeVisible()
    await admin.goto(card())
    await admin.getByLabel('Service', { exact: true }).selectOption({ label: serviceName })
    await admin.getByRole('button', { name: 'Let them in' }).click()
    await expect(admin.getByTestId('service-provider').filter({ hasText: serviceName }).getByTestId('lacks-email')).toBeVisible()
    await admin.goto(`${CONSOLE}admin/users?service=${service}`)
    await expect(admin.getByTestId('listed-user').filter({ hasText: username }).getByTestId('lacks-email')).toBeVisible()

    await phone.goto(authnRequest(ACME, sp).url)
    await expect(phone).toHaveURL(NO_ACCESS)
    await expect(phone.getByTestId('no-access')).toContainText(`${serviceName} needs an email address, and your account has none.`)
    await expect(phone.getByTestId('refusal')).toContainText(username)
    await phone.getByRole('link', { name: ENGLISH.addEmail }).tap()
    await expect(phone).toHaveURL(`${SECURITY}#email`)
    await expect(phone.getByRole('region', { name: 'Email', exact: true })).toBeInViewport()
  })

  for (const [index, texts] of LANGUAGES.entries()) {
    test(`${texts.locale}: the QR codes and every page they lead to fit a phone of 360px, and axe finds nothing serious`, async ({ browser }) => {
      const locale = { ...PHONE, locale: texts.locale }
      const desk = await newPage(browser, { ...locale, storageState: await admin.context().storageState() })
      const newcomer = `E2E-${randomBytes(6).toString('hex')}`
      await desk.goto(`${CONSOLE}admin/users`)
      await desk.getByRole('button', { name: texts.invite }).tap()
      const inviting = desk.getByRole('dialog', { name: texts.invite })
      await inviting.getByRole('button', { name: texts.submit, exact: true }).tap()
      await checked(desk, inviting.locator('[aria-invalid="true"]'), inviting)
      await create(desk, newcomer, texts)
      const issued = desk.getByRole('dialog', { name: texts.title(newcomer), exact: true })
      await checked(desk, issued.getByTestId('qr-code'), issued)
      const invitation = await handedOver(desk, newcomer, texts)
      await checked(desk, desk.getByTestId('link-until'))

      expect((await contextApi(admin.context(), 'POST', `/api/admin/users/${created[0]}/reset-link`)).status).toBe(200)
      await desk.goto(card())
      await desk.getByRole('button', { name: texts.makeReset }).tap()
      const question = desk.getByRole('alertdialog', { name: texts.again(username) })
      await checked(desk, question, question)
      await question.getByRole('button', { name: texts.makeNew, exact: true }).tap()
      const reissued = desk.getByRole('dialog', { name: texts.title(username), exact: true })
      await checked(desk, reissued.getByTestId('qr-code'), reissued)
      const reset = await handedOver(desk, username, texts)
      await checked(desk, desk.getByTestId('lacks-email'))
      await desk.goto(`${CONSOLE}admin/users?service=${service}`)
      await checked(desk, desk.getByTestId('lacks-email'))
      await desk.context().close()

      const guest = await newPage(browser, locale)
      await guest.goto(invitation)
      await expect(guest.getByRole('heading', { name: texts.invitation })).toBeVisible()
      await checked(guest, guest.getByLabel(texts.username, { exact: true }))
      await open(guest, reset)
      await expect(guest.getByRole('heading', { name: texts.reset })).toBeVisible()
      await checked(guest, guest.getByLabel(texts.username, { exact: true }))
      await guest.goto(`${ACME}/login/forgot-password`)
      await expect(guest.getByTestId('no-email')).toContainText(texts.forgot)
      await checked(guest, guest.getByTestId('no-email'))
      await guest.context().close()

      const back = await newPage(browser, locale)
      await back.goto(`${ACME}/login/`)
      await back.locator('#login').fill(username)
      await back.locator('#login').press('Enter')
      await back.locator('#password').fill(password)
      await back.locator('#password').press('Enter')
      await back.getByRole('button', { name: texts.recoveryCode }).tap()
      await back.locator('#recovery-code').fill(codes[index + 2] ?? '')
      await back.locator('#recovery-code').press('Enter')
      await noticed(back, [texts.passwordReset], texts)
      await checked(back, back.getByRole('button', { name: texts.known }))
      await back.getByRole('button', { name: texts.unknown }).tap()
      await checked(back, back.getByRole('heading', { name: texts.advice }))
      await back.reload()
      await atConsole(back, username)
      await back.context().close()

      const own = await newPage(browser, { ...locale, storageState: await phone.context().storageState() })
      await own.goto(authnRequest(ACME, sp).url)
      await checked(own, own.getByRole('link', { name: texts.addEmail }))
      await own.goto(SECURITY)
      await checked(own, own.getByRole('textbox', { name: texts.email, exact: true }))
      await own.context().close()
    })
  }

  test('adds an email and gets into the service with it, and no admin makes a QR code for the account any more', async ({ request }) => {
    const email = `${username.toLowerCase()}@acme.test`
    await phone.goto(SECURITY)
    await phone.getByRole('textbox', { name: ENGLISH.email, exact: true }).fill(email)
    await phone.getByRole('button', { name: 'Send a link to confirm' }).tap()
    await expect(phone.getByTestId('email-requested')).toContainText(email)
    await phone.goto(await linkFromMail(request, { to: email, subject: 'Confirm your new', path: '/confirm-email' }))
    await phone.getByRole('button', { name: 'Confirm the address' }).tap()
    await expect(phone.getByTestId('email-changed')).toBeVisible()

    await phone.goto(CONSOLE)
    await atConsole(phone, email)
    await phone.goto(SECURITY)
    await expect(phone.getByTestId('totp-status')).toBeVisible()
    await expect(phone.getByTestId('email-form')).toHaveCount(0)
    await serveAcs(phone, sp)
    expect(await responseTo(phone, ACME, sp)).toContain(`>${email}</`)
    await phone.goto(CONSOLE)
    await atConsole(phone, email)
    await signOut(phone)

    await phone.goto(authnRequest(ACME, sp).url)
    await enterLogin(phone, email)
    await enterPassword(phone, password)
    await enterRecoveryCode(phone, codes[1] ?? '')
    await noticed(phone, ['An email address was added to your account', ENGLISH.passwordReset])
    const [posted] = await Promise.all([phone.waitForRequest(sp.acs), phone.getByRole('button', { name: ENGLISH.known }).tap()])
    await phone.waitForURL(sp.acs)
    expect(samlResponseOf(posted)).toContain(`>${email}</`)

    await phone.goto(CONSOLE)
    await atConsole(phone, email)
    await signOut(phone)
    await signIn(phone, email, password, (it) => enterRecoveryCode(it, codes[5] ?? ''))

    await admin.goto(card())
    await expect(admin.getByTestId('profile-email')).toHaveText(email)
    await expect(admin.getByRole('button', { name: ENGLISH.makeReset })).toHaveCount(0)
    await expect(admin.getByTestId('lacks-email')).toHaveCount(0)
  })

  test('loses the email once an admin removes it, with everything its owner may know, and comes back by another QR code', async ({ browser, request }) => {
    const email = `${username.toLowerCase()}@acme.test`
    for (const texts of LANGUAGES) {
      const desk = await newPage(browser, { ...PHONE, locale: texts.locale, storageState: await admin.context().storageState() })
      await desk.goto(card())
      const remove = desk.getByRole('button', { name: texts.removeEmail, exact: true })
      await checked(desk, remove)
      await remove.tap()
      const question = desk.getByRole('alertdialog')
      await expect(question).toContainText(email)
      await checked(desk, question, question)
      await desk.context().close()
    }

    await admin.getByRole('button', { name: ENGLISH.removeEmail, exact: true }).click()
    await admin.getByRole('alertdialog').getByRole('button', { name: ENGLISH.removeEmail, exact: true }).click()
    await expect(admin.getByTestId('admin-notice')).toContainText('The email is removed')
    await expect(admin.getByRole('heading', { level: 1, name: username })).toBeFocused()
    await expect.poll(async () => (await mailIds(request, email, 'Your email was removed from your')).length, { timeout: 30_000 }).toBe(1)

    await sentToLogin(phone)
    await enterLogin(phone, username)
    await enterPassword(phone, password)
    await expect(phone.getByRole('alert')).toBeVisible()

    await admin.getByRole('button', { name: ENGLISH.makeReset }).click()
    await open(phone, await handedOver(admin, username))
    password = newPassword()
    await phone.getByLabel('New password').fill(password)
    await phone.getByRole('button', { name: 'Set password' }).tap()
    await expect(phone.getByTestId('password-changed')).toBeVisible()
    await sentToLogin(phone)
    await enterLogin(phone, username)
    await enterPassword(phone, password)
    await enrollTotp(phone)
    await noticed(phone, [ENGLISH.passwordReset])
    await phone.getByRole('button', { name: ENGLISH.known }).tap()
    await atConsole(phone, username)
  })
})

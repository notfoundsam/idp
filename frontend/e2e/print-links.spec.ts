import type { Browser, BrowserContextOptions, Page } from '@playwright/test'
import { randomBytes } from 'node:crypto'
import { api, contextApi } from './support/admin'
import { expectAccessible } from './support/axe'
import { acceptInvitation, ACME, atConsole, CONSOLE, enrollTotp, fitsWidth, NARROW, newPassword, PRINTING_ADMIN, signOut } from './support/login'
import { expect, test } from './support/test'

const LINKS = `${CONSOLE}admin/users/links`
const PHONE = { viewport: NARROW, deviceScaleFactor: 3, isMobile: true, hasTouch: true }
const FORMATS = ['A4', 'Letter'] as const
/** The narrowest QR code a phone still reads from paper with ease, in pixels of CSS. */
const FOUR_CENTIMETRES = (40 / 25.4) * 96

/** The words the pages show, written out here: the specs never import the dictionaries of the apps. */
const LANGUAGES = [
  { locale: 'en-US', make: /^Make \d+ QR codes?$/, print: 'Print', done: 'All sheets are printed', leave: 'Leave without these QR codes?', cancel: 'Cancel' },
  { locale: 'ru-RU', make: /^Создать \d+ QR-код/, print: 'Печать', done: 'Все листы напечатаны', leave: 'Уйти без этих QR-кодов?', cancel: 'Отмена' },
  { locale: 'ja-JP', make: /人分の QR コードを作成$/, print: '印刷', done: '全員分を印刷しました', leave: 'QR コードを残さずにページを離れますか？', cancel: 'キャンセル' },
]

interface Link {
  username: string
  token: string
}

const pagesOf = (pdf: Buffer) => pdf.toString('latin1').match(/\/Type\s*\/Page\b/g)?.length ?? 0

test.describe('the sheets of users without an email', () => {
  test.describe.configure({ mode: 'serial', timeout: 150_000 })

  const created: string[] = []
  let admin: Page

  /** Users with a username alone, whom the test erases in the end. */
  async function add(...names: (string | undefined)[]): Promise<string[]> {
    const usernames: string[] = []
    for (const name of names) {
      const username = `P-${randomBytes(5).toString('hex')}`
      const answer = await api(admin, 'POST', '/api/admin/users', { username, name, role: 'USER' })
      expect(answer.status).toBe(201)
      created.push((JSON.parse(answer.body) as { id: string }).id)
      usernames.push(username)
    }
    return usernames
  }

  /** Presses [name], whose answer alone tells the links, since the page only draws them. */
  async function linksOf(page: Page, press: () => Promise<void>): Promise<Link[]> {
    const [response] = await Promise.all([page.waitForResponse((it) => it.url().endsWith('/activation-links')), press()])
    expect(response.status()).toBe(200)
    return ((await response.json()) as { links: Link[] }).links
  }

  const sheetOf = (page: Page, username: string) => page.getByTestId('access-sheet').filter({ hasText: username })

  async function onPhone(browser: Browser, options: BrowserContextOptions = {}) {
    const context = await browser.newContext({ ...PHONE, ...options })
    return context.newPage()
  }

  test.beforeAll(async ({ browser }) => {
    admin = await (await browser.newContext()).newPage()
  })

  test.afterAll(async () => {
    const context = admin.context()
    // Asserting here would hide the failure of a test behind one of the cleanup.
    for (const user of created) await contextApi(context, 'DELETE', `/api/admin/users/${user}`).catch(() => undefined)
    await context.close()
  })

  test('are made for everybody who waits, printed three to a page, and let their users in', async ({ request, browser }) => {
    await acceptInvitation(admin, request, PRINTING_ADMIN)
    await enrollTotp(admin)
    await atConsole(admin, PRINTING_ADMIN)
    const [ada = '', bob = '', eve = '', dan = ''] = await add('Ada Lovelace', undefined, 'Eve Example', 'Dan Doe')

    await admin.getByTestId('admin-nav').getByRole('link', { name: 'Users' }).click()
    await admin.getByTestId('awaiting-link').getByRole('link', { name: 'Make and print QR codes' }).click()
    await expect(admin).toHaveURL(LINKS)
    for (const username of [ada, bob, eve, dan]) await expect(admin.getByTestId('link-user').filter({ hasText: username })).toBeVisible()

    const links = await linksOf(admin, () => admin.getByRole('button', { name: /^Make \d+ QR codes$/ }).click())
    await expect(admin.getByTestId('access-sheet')).toHaveCount(links.length)
    await expect(sheetOf(admin, ada)).toContainText('Ada Lovelace')
    await expect(sheetOf(admin, ada).getByTestId('sheet-address')).toHaveText(ACME)
    expect(await admin.evaluate(() => JSON.stringify([location.href, { ...localStorage }, { ...sessionStorage }]))).not.toContain(links[0]?.token)

    await admin.getByTestId('admin-nav').getByRole('link', { name: 'Groups' }).click()
    const question = admin.getByRole('alertdialog', { name: 'Leave without these QR codes?' })
    await expect(question).toContainText('They cannot be shown again.')
    await question.getByRole('button', { name: 'Cancel' }).click()
    await expect(admin).toHaveURL(LINKS)

    await expect(admin.getByRole('button', { name: 'All sheets are printed' })).toHaveCount(0)
    await admin.emulateMedia({ media: 'print' })
    for (const frame of [admin.getByRole('banner'), admin.getByRole('navigation'), admin.getByRole('heading', { level: 1 }), admin.getByRole('button')]) {
      await expect(frame.filter({ visible: true })).toHaveCount(0)
    }
    for (const sheet of await admin.getByTestId('access-sheet').all()) {
      await expect(sheet).toBeVisible()
      await expect(sheet).toHaveCSS('break-inside', 'avoid')
      expect((await sheet.getByTestId('qr-code').boundingBox())?.width).toBeGreaterThan(FOUR_CENTIMETRES)
    }
    for (const format of FORMATS) expect(pagesOf(await admin.pdf({ format })), format).toBe(Math.ceil(links.length / 3))
    await admin.emulateMedia({ media: 'screen' })

    await expect(admin.getByTestId('links-check')).toBeVisible()
    await admin.getByRole('button', { name: 'Print again' }).click()
    await admin.getByRole('button', { name: 'All sheets are printed' }).click()
    await expect(admin.getByTestId('access-sheet')).toHaveCount(0)
    await expect(admin.getByTestId('no-link-users')).toBeVisible()

    await admin.getByRole('link', { name: 'QR codes that were lost or not printed' }).click()
    await admin.getByRole('checkbox', { name: `Select ${bob}` }).check()
    await admin.getByRole('button', { name: 'Make new QR codes' }).click()
    const again = admin.getByRole('alertdialog', { name: 'Make a new QR code for 1 user?' })
    const [renewed] = await linksOf(admin, () => again.getByRole('button', { name: 'Make them' }).click())
    await expect(admin.getByTestId('access-sheet')).toHaveCount(1)

    const phone = await onPhone(browser)
    const opened = async (link: Link | undefined) => {
      await phone.goto('about:blank')
      await phone.goto(`${ACME}/invite#${new URLSearchParams({ token: link?.token ?? '', login: link?.username ?? '' })}`)
      await expect(phone.getByLabel('Username')).toHaveValue(link?.username ?? '')
      await phone.getByLabel('New password').fill(newPassword())
      await phone.getByRole('button', { name: 'Set password' }).tap()
    }
    await opened(links.find((it) => it.username === bob))
    await expect(phone.getByRole('alert')).toContainText('ask your administrator for a new invitation')
    await opened(renewed)
    await enrollTotp(phone)
    await atConsole(phone, bob)
    await signOut(phone)
    await phone.goto((await sheetOf(admin, bob).getByTestId('sheet-address').innerText()).trim())
    await expect(phone).toHaveURL(/\/login\//)
    await phone.context().close()
    await admin.getByRole('button', { name: 'Print', exact: true }).click()
    await admin.getByRole('button', { name: 'All sheets are printed' }).click()
  })

  for (const { locale, make, print, done, leave, cancel } of LANGUAGES) {
    test(`${locale}: fit a phone of 360px from the list to the question, and axe finds nothing serious`, async ({ browser }) => {
      const [username = ''] = await add('Wolfeschlegelsteinhausenbergerdorff Example')
      const phone = await onPhone(browser, { locale, storageState: await admin.context().storageState() })
      await phone.goto(`${CONSOLE}admin/users`)
      await expect(phone.getByTestId('awaiting-link')).toBeVisible()
      await fitsWidth(phone)
      await expectAccessible(phone)
      await phone.getByTestId('to-links').tap()
      await expect(phone.getByTestId('link-user').filter({ hasText: username })).toBeVisible()
      await fitsWidth(phone)
      await expectAccessible(phone)
      await phone.getByRole('button', { name: make }).tap()
      await expect(sheetOf(phone, username)).toBeVisible()
      await fitsWidth(phone)
      await expectAccessible(phone)
      await phone.goBack()
      const question = phone.getByRole('alertdialog', { name: leave })
      await expect(question).toBeVisible()
      await fitsWidth(phone, question)
      await expectAccessible(phone)
      await question.getByRole('button', { name: cancel }).tap()
      await phone.getByRole('button', { name: print, exact: true }).tap()
      await phone.getByRole('button', { name: done }).tap()
      await expect(phone.getByTestId('access-sheet')).toHaveCount(0)
      await phone.goto(`${LINKS}?again`)
      await expect(phone.getByTestId('link-user').filter({ hasText: username })).toBeVisible()
      await fitsWidth(phone)
      await expectAccessible(phone)
      await phone.context().close()
    })
  }
})

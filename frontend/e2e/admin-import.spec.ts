import { randomBytes } from 'node:crypto'
import { api, contextApi, issuedLinks, setFirstPassword } from './support/admin'
import {
  acceptInvitation,
  ACME,
  atConsole,
  CONSOLE,
  enrollTotp,
  enterLogin,
  enterPassword,
  enterRecoveryCode,
  IMPORT_ADMIN,
  newBrowser,
  newPassword,
  sentToLogin,
  signOut,
} from './support/login'
import { expect, test } from './support/test'

const idOf = (body: string) => (JSON.parse(body) as { users: { id: string }[] }).users[0]?.id ?? ''

test('a file with bad rows brings in the others, who get in by their mail or a printed QR code, and are in their groups', async ({ page, request, browser, context }) => {
  test.setTimeout(180_000)
  await acceptInvitation(page, request, IMPORT_ADMIN)
  await enrollTotp(page)
  await atConsole(page, IMPORT_ADMIN)
  const suffix = randomBytes(4).toString('hex')
  const email = `imported-${suffix}@acme.test`
  const username = `00-${suffix}`
  const group = `Import ${suffix}`
  const file = (rows: string) => ({ name: 'users.csv', mimeType: 'text/csv', buffer: Buffer.from(`\uFEFFemail;username;name;groups\r\n${rows}`) })
  let user = ''
  let worker = ''

  try {
    await page.getByTestId('admin-nav').getByRole('link', { name: 'Users' }).click()
    await page.getByRole('link', { name: 'Import from a file' }).click()
    await page.getByLabel('File', { exact: true }).setInputFiles({ ...file(''), buffer: Buffer.from('mail\nada@acme.test\n') })
    await page.getByRole('button', { name: 'Check the file' }).click()
    await expect(page.getByTestId('import-status')).toHaveAttribute('data-status', 'REFUSED', { timeout: 20_000 })
    await expect(page.getByTestId('import-status')).toContainText('The first row has to name the columns')

    await page.getByLabel('File', { exact: true }).setInputFiles(file(`${email};;Ida Imported;${group}\r\nnobody;;;\r\n${IMPORT_ADMIN};;;\r\n;${username};Fay Factory;${group}\r\n;${username.toUpperCase()};;\r\n`))
    await page.getByRole('button', { name: 'Check the file' }).click()
    await expect(page.getByTestId('import-status')).toHaveAttribute('data-status', 'READY', { timeout: 20_000 })
    await expect(page.getByTestId('import-new')).toHaveText('2')
    await expect(page.getByTestId('import-known')).toHaveText('1')
    await expect(page.getByTestId('import-groups')).toHaveText(group)
    await expect(page.getByTestId('import-without-email')).toContainText('1 new user has no email')
    await expect(page.getByTestId('import-issue')).toHaveCount(2)
    await expect(page.getByTestId('import-issue').first()).toContainText('The email address is missing or not valid')
    await expect(page.getByTestId('import-issue').last()).toContainText('Keep one row for each user')

    await page.reload()
    await page.getByRole('button', { name: 'Start the import' }).click()
    await page.getByRole('alertdialog').getByRole('button', { name: 'Start now' }).click()
    await expect(page.getByTestId('import-status')).toHaveAttribute('data-status', 'DONE', { timeout: 30_000 })
    await expect(page.getByTestId('import-refused')).toHaveText('2')
    await expect(page.getByTestId('import-without-email')).toContainText('1 user without an email was added')
    await page.getByTestId('import-without-email').getByRole('link', { name: 'Make and print QR codes' }).click()
    await expect(page.getByTestId('link-user').filter({ hasText: username })).toContainText('Fay Factory')
    worker = idOf((await api(page, 'POST', '/api/admin/users/search', { login: username })).body)

    const links = await issuedLinks(page, () => page.getByRole('button', { name: /^Make \d+ QR codes?$/ }).click())
    await expect(page.getByTestId('access-sheet').filter({ hasText: username })).toContainText('Fay Factory')
    await page.getByRole('button', { name: 'Print', exact: true }).click()
    await page.getByRole('button', { name: 'All sheets are printed' }).click()
    await expect(page.getByTestId('access-sheet')).toHaveCount(0)

    const imported = await newBrowser(browser)
    await acceptInvitation(imported.page, request, email)
    await enrollTotp(imported.page)
    await atConsole(imported.page, email)
    await imported.context.close()

    user = idOf((await api(page, 'POST', '/api/admin/users/search', { login: email })).body)
    await page.goto(`${CONSOLE}admin/users/${user}`)
    await expect(page.getByText('Ida Imported')).toBeVisible()
    await expect(page.getByRole('link', { name: group })).toBeVisible()
    expect((await api(page, 'GET', `/api/admin/audit?targetType=USER&targetId=${user}`)).body).toContain('user.created')

    const { page: phone, context: phoneContext } = await newBrowser(browser)
    const password = newPassword()
    await setFirstPassword(
      phone,
      links.find((it) => it.username === username),
      password,
    )
    const { codes } = await enrollTotp(phone)
    await atConsole(phone, username)
    await signOut(phone)
    await phone.goto(`${ACME}/login/`)
    await enterLogin(phone, username)
    await enterPassword(phone, password)
    await enterRecoveryCode(phone, codes[0] ?? '')
    await phone.getByRole('button', { name: 'Yes, I know about this' }).click()
    await atConsole(phone, username)

    await page.goto(`${CONSOLE}admin/users/${worker}`)
    await expect(page.getByTestId('user-login')).toHaveText(username)
    await expect(page.getByTestId('user-status')).toHaveText('Active')
    await expect(page.getByRole('link', { name: group })).toBeVisible()
    await page.getByRole('button', { name: 'Reset MFA' }).click()
    await page.getByRole('alertdialog').getByRole('button', { name: 'Remove their factors' }).click()
    await expect(page.getByTestId('admin-notice')).toBeVisible()

    await sentToLogin(phone)
    await enterLogin(phone, username)
    await enterPassword(phone, password)
    await enrollTotp(phone)
    const told = phone.getByTestId('notices').getByRole('listitem')
    await expect(told).toHaveCount(1)
    await expect(told).toContainText('An administrator reset your passkeys and authenticator app')
    await phone.getByRole('button', { name: 'Yes, I know about this' }).click()
    await atConsole(phone, username)
    await phoneContext.close()
  } finally {
    // Asserting here would hide the failure of the test behind one of the cleanup.
    for (const id of [user, worker].filter((it) => it !== '')) await contextApi(context, 'DELETE', `/api/admin/users/${id}`).catch(() => undefined)
    const groups = await contextApi(context, 'GET', '/api/admin/groups').catch(() => null)
    const made = groups?.status === 200 ? (JSON.parse(groups.body) as { groups: { id: string; name: string }[] }).groups.find((it) => it.name === group) : undefined
    if (made !== undefined) await contextApi(context, 'DELETE', `/api/admin/groups/${made.id}`).catch(() => undefined)
  }
})

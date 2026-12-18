import { describe, expect, test } from 'vitest'
import { en, FREE, HUB, textsIn } from '../testing'
import {
  actorOf,
  attributeOf,
  metadataTooLarge,
  nameIdFormatOf,
  roleOf,
  signatureAlgorithmOf,
  signedPartOf,
  statusOf,
  targetTypeOf,
  timeoutsRefused,
  userCountOf,
} from './admin'
import { noticeText } from './store'

const ru = textsIn('ru')
const USER = '5d2c8a90-7b1e-4f43-9c55-0e6a3b1f2d47'

describe('the labels of the admin pages', () => {
  test('name roles and statuses in English and Russian', () => {
    expect([roleOf(en, 'USER'), roleOf(en, 'TENANT_ADMIN')]).toEqual(['User', 'Admin'])
    expect([roleOf(ru, 'USER'), roleOf(ru, 'TENANT_ADMIN')]).toEqual(['Пользователь', 'Администратор'])
    expect([statusOf(en, 'INVITED'), statusOf(en, 'ACTIVE'), statusOf(en, 'BLOCKED')]).toEqual([
      'Invited, has not accepted yet',
      'Active',
      'Blocked',
    ])
    expect([statusOf(ru, 'INVITED'), statusOf(ru, 'ACTIVE'), statusOf(ru, 'BLOCKED')]).toEqual([
      'Приглашён, ещё не принял приглашение',
      'Активен',
      'Заблокирован',
    ])
  })

  test('tell the user themselves apart from someone else who acted, and a user no longer known', () => {
    const by = (actorType: 'SYSTEM' | 'ANONYMOUS' | 'USER', actorId: string | null = null) => ({ actorType, actorId })
    expect(actorOf(en, by('SYSTEM'))).toBe('the system')
    expect(actorOf(en, by('ANONYMOUS'))).toBe('someone not signed in')
    expect(actorOf(en, by('USER', USER), USER)).toBe('the user')
    expect(actorOf(en, by('USER', 'other'), USER)).toBe('the user other')
    expect(actorOf(en, by('USER'))).toBe('a user no longer known')
    expect(actorOf(ru, by('SYSTEM'))).toBe('система')
    expect(actorOf(ru, by('USER', USER), USER)).toBe('сам пользователь')
    expect(actorOf(ru, by('USER', 'other'))).toBe('пользователь other')
  })

  test('name the settings of a service and the targets of the journal in both languages', () => {
    expect([nameIdFormatOf(en, 'EMAIL'), signedPartOf(en, 'BOTH'), signatureAlgorithmOf(en, 'RSA_PSS_SHA256')]).toEqual([
      'Email address',
      'Both',
      'RSA-PSS with SHA-256',
    ])
    expect([attributeOf(en, 'DISPLAY_NAME'), targetTypeOf(en, 'TENANT')]).toEqual(['Display name', 'Organisation'])
    expect([nameIdFormatOf(ru, 'EMAIL'), signedPartOf(ru, 'BOTH'), signatureAlgorithmOf(ru, 'RSA_PSS_SHA256')]).toEqual([
      'Адрес электронной почты',
      'Оба',
      'RSA-PSS с SHA-256',
    ])
    expect([attributeOf(ru, 'DISPLAY_NAME'), targetTypeOf(ru, 'SERVICE_PROVIDER')]).toEqual(['Отображаемое имя', 'Сервис'])
  })

  test('count users with the plural of each language', () => {
    const counted = (used: number, limit: number | null = null) => ({ ...HUB, limits: { MAX_USERS: limit }, usage: { MAX_USERS: used } })
    expect([0, 1, 2].map((used) => userCountOf(en, counted(used)))).toEqual(['0 users', '1 user', '2 users'])
    expect(userCountOf(en, counted(2, 1))).toBe('2 of 1 users')
    expect([1, 2, 5, 21].map((used) => userCountOf(ru, counted(used)))).toEqual([
      '1 пользователь',
      '2 пользователя',
      '5 пользователей',
      '21 пользователь',
    ])
    expect(userCountOf(ru, { ...FREE, usage: { MAX_USERS: 12 } })).toBe('12 из 100 пользователей')
    expect(userCountOf(ru, counted(1, 21))).toBe('1 из 21 пользователя')
  })

  test('fill the bounds into the refusals', () => {
    expect(timeoutsRefused(en)).toBe(
      'The idle timeout is from 5 to 60 minutes, and the session lifetime from the idle timeout to 1440 minutes, that is 24 hours.',
    )
    expect(timeoutsRefused(ru)).toContain('от 5 до 60 минут')
    expect(timeoutsRefused(ru)).toContain('до 1440 минут')
    expect(metadataTooLarge(en)).toBe('The file is over 128 KiB, the largest metadata accepted.')
    expect(metadataTooLarge(ru)).toContain('128 КиБ')
  })
})

describe('the notices of the admin pages', () => {
  test('are rendered from their key and values in the language of the page', () => {
    expect(noticeText(en, { key: 'notice.blocked' })).toBe('The user is blocked, and their sessions are ended.')
    expect(noticeText(ru, { key: 'notice.blocked' })).toBe('Пользователь заблокирован, его сеансы завершены.')
    expect(noticeText(en, { key: 'notice.erased', name: 'carol@acme.test' })).toBe('carol@acme.test is erased.')
    expect(noticeText(ru, { key: 'notice.invited', name: 'carol@acme.test' })).toBe('Приглашение отправлено на carol@acme.test.')
  })

  test('name a count with the plural of each language', () => {
    expect([1, 2].map((count) => noticeText(en, { key: 'notice.assigned', count }))).toEqual([
      '1 user can sign in to it now.',
      '2 users can sign in to it now.',
    ])
    expect([1, 3, 5].map((count) => noticeText(ru, { key: 'notice.assigned', count }))).toEqual([
      '1 пользователь теперь может в него входить.',
      '3 пользователя теперь могут в него входить.',
      '5 пользователей теперь могут в него входить.',
    ])
    expect(noticeText(en, { key: 'notice.revoked', count: 1 })).toContain('1 user can no longer sign in to it.')
  })
})

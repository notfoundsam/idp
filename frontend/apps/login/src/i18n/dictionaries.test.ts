import { parityProblems, type Plural } from '@idp/ui'
import { describe, expect, test } from 'vitest'
import { LOGIN_TEXTS } from '.'

describe('the dictionaries of the login', () => {
  test('have the keys, the plural texts and the placeholders of the English one in every language', () => {
    expect(parityProblems(LOGIN_TEXTS)).toEqual([])
  })

  test('have no text left empty, and no English left in another language', () => {
    for (const dictionary of [LOGIN_TEXTS.en, LOGIN_TEXTS.ru, LOGIN_TEXTS.ja]) {
      for (const text of Object.values<string | Plural>(dictionary)) {
        for (const form of typeof text === 'string' ? [text] : Object.values(text)) expect(form.trim()).not.toBe('')
      }
    }
    for (const other of [LOGIN_TEXTS.ru, LOGIN_TEXTS.ja]) {
      const english = Object.entries(LOGIN_TEXTS.en).filter(([key, text]) => Object.entries(other).some(([k, t]) => k === key && t === text))
      expect(english).toEqual([])
    }
  })
})

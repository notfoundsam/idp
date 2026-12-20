import { emptyTexts, parityProblems, untranslated } from '@idp/ui/parity'
import { describe, expect, test } from 'vitest'
import { LOGIN_TEXTS } from '.'

describe('the dictionaries of the login', () => {
  test('have the keys, the plural texts and the placeholders of the English one in every language', () => {
    expect(parityProblems(LOGIN_TEXTS)).toEqual([])
  })

  test('have no text left empty, and no English left in another language', () => {
    expect(emptyTexts(LOGIN_TEXTS)).toEqual([])
    expect(untranslated(LOGIN_TEXTS)).toEqual([])
  })
})

import { parityProblems, type Plural } from '@idp/ui'
import { describe, expect, test } from 'vitest'
import { CONSOLE_TEXTS } from '.'

/** The name of the paid plan and the terms of SAML are names, the same in every language. */
const NAMES = new Set(['plan.HUB', 'hub.badge', 'services.entityId', 'service.nameId'])

describe('the dictionaries of the console', () => {
  test('have the keys, the plural texts and the placeholders of the English one in every language', () => {
    expect(parityProblems(CONSOLE_TEXTS)).toEqual([])
  })

  test('have no text left empty, and no English left in another language', () => {
    for (const dictionary of [CONSOLE_TEXTS.en, CONSOLE_TEXTS.ru, CONSOLE_TEXTS.ja]) {
      for (const text of Object.values<string | Plural>(dictionary)) {
        for (const form of typeof text === 'string' ? [text] : Object.values(text)) expect(form.trim()).not.toBe('')
      }
    }
    for (const other of [CONSOLE_TEXTS.ru, CONSOLE_TEXTS.ja]) {
      const english = Object.entries(CONSOLE_TEXTS.en).filter(
        ([key, text]) => !NAMES.has(key) && Object.entries(other).some(([k, t]) => k === key && t === text),
      )
      expect(english).toEqual([])
    }
  })
})

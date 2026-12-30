import { emptyTexts, parityProblems, untranslated } from '@idp/ui/parity'
import { describe, expect, test } from 'vitest'
import { CONSOLE_TEXTS } from '.'

/** The name of the paid plan and the terms of SAML are names, the same in every language. */
const NAMES = new Set(['plan.HUB', 'hub.badge', 'services.entityId', 'service.nameId', 'detail.entity_id'])

describe('the dictionaries of the console', () => {
  test('have the keys, the plural texts and the placeholders of the English one in every language', () => {
    expect(parityProblems(CONSOLE_TEXTS)).toEqual([])
  })

  test('have no text left empty, and no English left in another language', () => {
    expect(emptyTexts(CONSOLE_TEXTS)).toEqual([])
    expect(untranslated(CONSOLE_TEXTS, NAMES)).toEqual([])
  })
})

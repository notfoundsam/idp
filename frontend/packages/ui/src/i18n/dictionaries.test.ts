import { describe, expect, test } from 'vitest'
import { UI_TEXTS, type Dictionaries, type Plural } from '.'
import { parityProblems } from './parity'

describe('the dictionaries of @idp/ui', () => {
  test('have the keys, the plural texts and the placeholders of the English one in every language', () => {
    expect(parityProblems(UI_TEXTS)).toEqual([])
  })

  test('have no text left empty', () => {
    for (const dictionary of [UI_TEXTS.en, UI_TEXTS.ru, UI_TEXTS.ja]) {
      for (const text of Object.values<string | Plural>(dictionary)) {
        for (const form of typeof text === 'string' ? [text] : Object.values(text)) expect(form.trim()).not.toBe('')
      }
    }
  })
})

describe('the types of the dictionaries', () => {
  const english = { name: 'Name {first}', count: { one: '{count} item', other: '{count} items' } } as const

  test('refuse a dictionary that lacks a key, has another one, or makes a plural text plain', () => {
    const texts: Dictionaries<typeof english> = {
      en: english,
      // @ts-expect-error a key of the English dictionary is missing
      ru: { name: 'Имя {first}' },
      // @ts-expect-error a key that the English dictionary does not have
      ja: { ...english, more: 'more' },
    }
    const plain: Dictionaries<typeof english> = {
      en: english,
      ru: english,
      // @ts-expect-error a plural text needs its forms
      ja: { name: 'Name {first}', count: '{count}' },
    }
    expect([texts, plain]).toHaveLength(2)
  })

  test('refuse an English text that is not one literal, whose placeholders the types could not see', () => {
    const concatenated = { name: ['Name', '{first}'].join(' ') } as const
    // @ts-expect-error a concatenation is a mere string
    const texts: Dictionaries<typeof concatenated> = { en: concatenated, ru: concatenated, ja: concatenated }
    expect(texts.en.name).toBe('Name {first}')
  })
})

describe('the parity check', () => {
  const english = { name: 'Name {first}', count: { one: '{count} item', other: '{count} items' } } as const

  test('finds a placeholder that another language lacks or adds', () => {
    const texts: Dictionaries<typeof english> = {
      en: english,
      ru: { name: 'Имя', count: { other: '{count} {extra}' } },
      ja: english,
    }
    expect(parityProblems(texts)).toEqual(['ru: count has {count, extra}, in en {count}', 'ru: name has {}, in en {first}'])
  })

  test('finds a text that is plural in one language only', () => {
    const texts = { en: english, ru: english, ja: { name: 'Name {first}', count: '{count}' } } as unknown as Dictionaries<typeof english>
    expect(parityProblems(texts)).toEqual(['ja: count is text, in en plural'])
  })

  test('finds a key that is missing or not in English, which the types alone would catch', () => {
    const texts = { en: english, ru: { name: 'Имя {first}' }, ja: { ...english, more: 'more' } } as unknown as Dictionaries<typeof english>
    expect(parityProblems(texts)).toEqual(['ru: count is missing', 'ja: more is not in en'])
  })
})

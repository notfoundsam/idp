import { LOCALES, type Dictionaries, type Plural, type Texts } from '.'

const placeholdersOf = (text: string | Plural) =>
  [...new Set((typeof text === 'string' ? [text] : Object.values(text)).flatMap((it) => [...it.matchAll(/\{(\w+)\}/g)].map((match) => match[1])))]
    .sort()
    .join(', ')

const kindOf = (text: string | Plural) => (typeof text === 'string' ? 'text' : 'plural')

/** How the dictionaries differ from the English one in their keys, in which texts are plural and in their placeholders. */
export function parityProblems<T extends Texts<T>>(dictionaries: Dictionaries<T>): string[] {
  const english = new Map<string, string | Plural>(Object.entries(dictionaries.en))
  return LOCALES.filter((locale) => locale !== 'en').flatMap((locale) => {
    const other = new Map<string, string | Plural>(Object.entries(dictionaries[locale]))
    const keys = [...new Set([...english.keys(), ...other.keys()])].sort()
    return keys.flatMap((key) => {
      const expected = english.get(key)
      const actual = other.get(key)
      if (expected === undefined) return [`${locale}: ${key} is not in en`]
      if (actual === undefined) return [`${locale}: ${key} is missing`]
      if (kindOf(expected) !== kindOf(actual)) return [`${locale}: ${key} is ${kindOf(actual)}, in en ${kindOf(expected)}`]
      if (placeholdersOf(expected) !== placeholdersOf(actual)) {
        return [`${locale}: ${key} has {${placeholdersOf(actual)}}, in en {${placeholdersOf(expected)}}`]
      }
      return []
    })
  })
}

const formsOf = (text: string | Plural): string[] => (typeof text === 'string' ? [text] : Object.values(text))

/** Whether [text] repeats [english], form by form for a plural text, where English stands in with `other` for a form it lacks. */
function repeats(text: string | Plural, english: string | Plural): boolean {
  if (typeof text === 'string' || typeof english === 'string') return text === english
  const forms = new Map(Object.entries(english))
  return Object.entries(text).some(([form, value]) => value === (forms.get(form) ?? english.other))
}

/** The keys whose text, or a plural form of it, another language left as in English, except the [names] that every language shares. */
export function untranslated<T extends Texts<T>>(dictionaries: Dictionaries<T>, names: ReadonlySet<string> = new Set()): string[] {
  const english = new Map<string, string | Plural>(Object.entries(dictionaries.en))
  return LOCALES.filter((locale) => locale !== 'en').flatMap((locale) =>
    Object.entries<string | Plural>(dictionaries[locale])
      .filter(([key, text]) => {
        const expected = english.get(key)
        return !names.has(key) && expected !== undefined && repeats(text, expected)
      })
      .map(([key]) => `${locale}: ${key}`),
  )
}

/** The keys of a text or a plural form left empty, in any language. */
export function emptyTexts<T extends Texts<T>>(dictionaries: Dictionaries<T>): string[] {
  return LOCALES.flatMap((locale) =>
    Object.entries<string | Plural>(dictionaries[locale])
      .filter(([, text]) => formsOf(text).some((form) => form.trim() === ''))
      .map(([key]) => `${locale}: ${key}`),
  )
}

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

import { createI18n } from '@idp/ui'

/** ops speaks English alone, so the components of @idp/ui do too, whatever the browser prefers or the other apps stored. */
export function englishOnly() {
  return createI18n({ languages: ['en'], storage: () => ({ getItem: () => null, setItem: () => undefined }) })
}

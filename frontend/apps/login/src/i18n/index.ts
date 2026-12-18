import type { Dictionaries, Translate } from '@idp/ui'
import { en } from './en'
import { ja } from './ja'
import { ru } from './ru'

export type LoginTexts = typeof en

export type LoginTranslate = Translate<LoginTexts>

export const LOGIN_TEXTS: Dictionaries<LoginTexts> = { en, ru, ja }

export { en as loginEn }

import type { Dictionaries, Translate } from '@idp/ui'
import { en } from './en'
import { ja } from './ja'
import { ru } from './ru'

export type ConsoleTexts = typeof en

export type ConsoleTranslate = Translate<ConsoleTexts>

export const CONSOLE_TEXTS: Dictionaries<ConsoleTexts> = { en, ru, ja }

export { en as consoleEn }

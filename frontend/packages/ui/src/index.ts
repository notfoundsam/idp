export { default as LanguageSwitcher } from './components/LanguageSwitcher.vue'
export {
  createI18n,
  detectLocale,
  isLocale,
  LOCALE_KEY,
  LOCALES,
  translator,
  UI_TEXTS,
  uiEn,
  useI18n,
  type Dictionaries,
  type I18n,
  type Locale,
  type LocaleWindow,
  type Messages,
  type Plural,
  type Texts,
  type Translate,
  type UiTexts,
  type UiTranslate,
} from './i18n'
export { parityProblems } from './i18n/parity'
export { default as NewPassword } from './NewPassword.vue'
export { default as QrCode } from './QrCode.vue'
export { default as RecoveryCodeList } from './RecoveryCodeList.vue'
export { default as UpdateBanner } from './UpdateBanner.vue'
export * from './messages'
export * from './otpauth'
export * from './password'
export * from './qr'
export * from './webauthn'

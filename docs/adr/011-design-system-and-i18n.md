# ADR-011: Design system and i18n

## Status

Accepted

## Decision

The pages are Vue apps, see [ADR-020](020-vue-for-the-pages.md).

- **Own tokens and components:** `@idp/ui` holds the design tokens as CSS custom properties in `src/styles/tokens.css`, a short base in `base.css`, and the components of both apps in single-file components with scoped CSS that uses the tokens. One neutral look for every tenant, light only, mobile first with breakpoints at 640px and 1024px. Icons come from `@lucide/vue`. There is no Tailwind and no styled component library.
- **Reka UI for overlays only:** the headless Reka UI gives Dialog, AlertDialog and DropdownMenu, on which `Dialog`, `ConfirmDialog`, `Drawer`, `Menu` and `UserMenu` are built. Every other part is forbidden, among them Select, Combobox, ScrollArea, Splitter and every part with a Viewport. A choice of a value is a native `<select>`, except the language in the account menu of the console, which is a radio group of DropdownMenu. ESLint refuses another import of `reka-ui` and a static `style` attribute.
- **Own i18n:** `@idp/ui/src/i18n` is a typed layer of its own, not `vue-i18n`. `@idp/ui`, `login` and `console` each keep dictionaries `en`, `ru` and `ja`. The other languages are typed from the English one, so a missing key fails `vue-tsc`, and a test compares their plural forms and placeholders. Plurals, numbers and dates go through `Intl`. Rich text is not supported: a text with a link is split into separate keys, never put through `v-html`. Mails stay English.
- **The language is kept only when picked:** a page takes the language from the cookie `__Host-locale`, else the first language of the browser it speaks, else English, and writes nothing. Picking a language writes the cookie for a year and sets `<html lang>`, and every page renews a pick. It outlives the logout, because the sign-in page cannot know who comes back, and a language names nobody.

## Rationale

The CSP of the pages allows scripts and styles only from their own files: it blocks `<style>` elements made at runtime, `style` attributes and `new Function`. Styled libraries inject their styles at runtime, and the Reka parts outside the list create `<style>` elements too. Dialog, AlertDialog and DropdownMenu set styles only through the CSSOM, which the CSP allows, and bring the focus trap and keyboard handling that are easy to get wrong by hand. Tailwind would build static CSS too, but would spread the look over class lists in every template, where a few tokens and components keep it in one place. `vue-i18n` compiles its messages with `new Function` unless a build plugin compiles them first, and its types do not see a text missing in one language; a layer of its own is small, types every key and placeholder, and lets each app bundle only its own texts. Writing the language only on a pick keeps local storage empty until the user chooses, as ASVS V14.3.3 in `docs/security/asvs-l2.md` records.

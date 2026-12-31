import type { InjectionKey } from 'vue'

/** The `anchor` of the section a component stands in, also when the component shows in a dialog that the section opened. */
export const SECTION_ANCHOR: InjectionKey<string> = Symbol('sectionAnchor')

/** Asked by each section with an anchor once it is on the page: whether the address of the page leads to it, so it scrolls into view. */
export const LANDING: InjectionKey<(anchor: string) => boolean> = Symbol('landing')

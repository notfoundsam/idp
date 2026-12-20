import type { Ref } from 'vue'
import type { MenuItem } from './Menu.vue'

/**
 * Runs a chosen item once its menu has closed and the focus is back on the button of [trigger]. A dialog that the item opens then gives
 * the focus back to the button, not to the item that is gone.
 */
export function useSelectAfterClose(trigger: Readonly<Ref<{ $el?: unknown } | null>>) {
  let chosen: MenuItem | null = null
  return {
    choose(item: MenuItem) {
      chosen = item
    },
    closed(event: Event) {
      const item = chosen
      chosen = null
      if (item === null) return
      event.preventDefault()
      const button = trigger.value?.$el
      if (button instanceof HTMLElement) button.focus()
      item.select()
    },
  }
}

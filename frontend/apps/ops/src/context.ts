import type { OpsSession } from '@idp/api-client'
import { inject, type InjectionKey, type Ref } from 'vue'
import type { Ops } from './api'

export interface OpsContext {
  ops: Ops
  /** The operator of the session, who never approves their own request or a change about themselves. */
  session: Ref<OpsSession>
}

export const OPS_CONTEXT: InjectionKey<OpsContext> = Symbol('ops')

/** The pages render only inside the signed-in layout of `App.vue`, which provides this. */
export function useOps(): OpsContext {
  const context = inject(OPS_CONTEXT)
  if (context === undefined) throw new Error('A page of ops renders outside its app')
  return context
}

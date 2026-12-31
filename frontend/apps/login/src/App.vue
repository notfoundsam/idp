<script setup lang="ts">
import type { Release } from '@idp/api-client'
import { Banner, UI_TEXTS, UpdateBanner, useI18n } from '@idp/ui'
import { computed, defineAsyncComponent, onMounted, watchEffect } from 'vue'
import AuthCard from './AuthCard.vue'
import { LOGIN_TEXTS } from './i18n'
import type { Login } from './login'
import { LOGIN_PATH, refusalOf, type Page } from './pages'
import { messageOf } from './problems'

const props = defineProps<{
  login: Login
  release: Release
  credentials: CredentialsContainer | null
  host: string
  reloadPage: () => void
  page?: Page
  token?: string | null
  username?: string | null
}>()

const IdentifyStep = defineAsyncComponent(() => import('./steps/IdentifyStep.vue'))
const PasswordStep = defineAsyncComponent(() => import('./steps/PasswordStep.vue'))
const SecondFactorStep = defineAsyncComponent(() => import('./steps/SecondFactorStep.vue'))
const EnrollMfaStep = defineAsyncComponent(() => import('./steps/EnrollMfaStep.vue'))
const RecoveryCodes = defineAsyncComponent(() => import('./steps/RecoveryCodes.vue'))
const NoticesStep = defineAsyncComponent(() => import('./steps/NoticesStep.vue'))
const PasskeyOffer = defineAsyncComponent(() => import('./steps/PasskeyOffer.vue'))
const InvitationStep = defineAsyncComponent(() => import('./steps/InvitationStep.vue'))
const ForgotPassword = defineAsyncComponent(() => import('./views/ForgotPassword.vue'))
const ResetPassword = defineAsyncComponent(() => import('./views/ResetPassword.vue'))
const ConfirmEmail = defineAsyncComponent(() => import('./views/ConfirmEmail.vue'))
const AddDevice = defineAsyncComponent(() => import('./views/AddDevice.vue'))
const NoAccess = defineAsyncComponent(() => import('./views/NoAccess.vue'))
const LoginFailed = defineAsyncComponent(() => import('./views/LoginFailed.vue'))

const ui = useI18n(UI_TEXTS).t
const { t } = useI18n(LOGIN_TEXTS)
const page = props.page ?? 'login'
const token = props.token ?? null
const username = props.username ?? null
const state = props.login.state
const refusal = refusalOf(props.login.navigation.search)

function titleOfLogin(): string {
  if (state.phase === 'notices') return t('title.notices')
  return state.phase === 'passkey-offer' ? t('title.passkeyOffer') : t('title.signIn')
}

function titleOf(): string {
  switch (page) {
    case 'forgot-password':
      return t('title.forgotPassword')
    case 'reset-password':
      return t('title.resetPassword')
    case 'confirm-email':
      return t('title.confirmEmail')
    case 'add-device':
      return t('title.addDevice')
    case 'no-access':
      return t('title.noAccess')
    case 'failed':
      return t('title.failed')
    case 'invite':
      return state.phase === 'invitation' ? t('title.invitation') : titleOfLogin()
    case 'login':
      return titleOfLogin()
  }
}

const title = computed(() => titleOf())

/**
 * The first step asks for the login, so only the steps after it name the account. The flow does not tell it, so after a reload, a
 * passkey or an invitation no step names it.
 */
const identity = computed(() => {
  if (state.phase === 'recovery-codes' || state.phase === 'notices' || state.phase === 'passkey-offer') return state.login
  return state.phase === 'step' && state.flow?.step !== 'IDENTIFY' ? state.login : null
})

watchEffect(() => {
  document.title = title.value
})

onMounted(async () => {
  if (page === 'invite') props.login.beginInvitation(token)
  else if (page === 'login') await props.login.begin()
})
</script>

<template>
  <AuthCard :host="host" :title="title" :identity="identity">
    <UpdateBanner :release="release" :reload-page="reloadPage" />
    <ForgotPassword v-if="page === 'forgot-password'" :client="login.client" />
    <ResetPassword v-else-if="page === 'reset-password'" :client="login.client" :token="token" :username="username" />
    <ConfirmEmail v-else-if="page === 'confirm-email'" :client="login.client" :token="token" />
    <AddDevice v-else-if="page === 'add-device'" :client="login.client" :token="token" :credentials="credentials" />
    <NoAccess v-else-if="page === 'no-access'" :client="login.client" :refusal="refusal" :leave="login.navigation.assign" />
    <LoginFailed v-else-if="page === 'failed'" :reference="refusal.reference" />
    <template v-else>
      <Banner v-if="state.phase === 'loading' || state.phase === 'leaving'">{{ t('flow.loading') }}</Banner>
      <InvitationStep v-else-if="state.phase === 'invitation'" :login="login" :username="username" />
      <template v-else-if="state.phase === 'step' && state.flow">
        <IdentifyStep v-if="state.flow.step === 'IDENTIFY'" :login="login" :credentials="credentials" />
        <PasswordStep v-else-if="state.flow.step === 'PASSWORD'" :login="login" />
        <SecondFactorStep v-else-if="state.flow.step === 'SECOND_FACTOR'" :login="login" :credentials="credentials" />
        <EnrollMfaStep v-else-if="state.flow.step === 'ENROLL_MFA'" :login="login" :credentials="credentials" :host="host" />
      </template>
      <RecoveryCodes v-else-if="state.phase === 'recovery-codes'" :login="login" />
      <NoticesStep v-else-if="state.phase === 'notices'" :login="login" />
      <PasskeyOffer v-else-if="state.phase === 'passkey-offer'" :login="login" />
      <Banner v-else-if="state.phase === 'expired'" variant="danger" data-testid="flow-expired">
        {{ t('flow.expired') }}
        <template #actions>
          <a :href="login.restartPath">{{ t('flow.restart') }}</a>
        </template>
      </Banner>
      <Banner v-else-if="state.phase === 'failed'" variant="danger" data-testid="flow-failed">
        {{ messageOf(t, ui, state.problem ?? 'unexpected', state.retryAfter) }}
      </Banner>
    </template>
    <template v-if="page === 'forgot-password'" #links>
      <a :href="LOGIN_PATH">{{ t('forgot.back') }}</a>
    </template>
  </AuthCard>
</template>

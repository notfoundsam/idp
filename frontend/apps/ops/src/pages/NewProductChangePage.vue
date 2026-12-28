<script setup lang="ts">
import type { OpsProduct, OpsProductSettings } from '@idp/api-client'
import { Banner, Button, Field, PageHeader } from '@idp/ui'
import { computed, onMounted, ref } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import { problemOf } from '../api'
import { certificatesIn, pemOf } from '../certificates'
import { useOps } from '../context'

/** One form for a new product and for other settings of one. A change names every setting, so it starts from those of now. */
const props = defineProps<{ productId?: string }>()
const { ops, open } = useOps()
const router = useRouter()

const ATTRIBUTES: readonly OpsProductSettings['attributes'][number][] = ['EMAIL', 'DISPLAY_NAME', 'PHONE']
const PARTS: readonly OpsProductSettings['signedPart'][] = ['ASSERTION', 'RESPONSE', 'BOTH']
const ALGORITHMS: readonly OpsProductSettings['signatureAlgorithm'][] = ['RSA_PSS_SHA256', 'RSA_SHA256']

const name = ref('')
const entityId = ref('')
const acsUrl = ref('')
const scimUrl = ref('')
const attributes = ref<OpsProductSettings['attributes']>([])
const signedPart = ref<OpsProductSettings['signedPart']>('ASSERTION')
const signatureAlgorithm = ref<OpsProductSettings['signatureAlgorithm']>('RSA_PSS_SHA256')
const certificates = ref('')
const authnRequestsSigned = ref(false)
const publicKey = ref('')
const resume = ref(false)

const product = ref<OpsProduct | null>(null)
const busy = ref(false)
const problem = ref<string | null>(null)

const parsed = computed(() => certificatesIn(certificates.value))
const loading = computed(() => props.productId !== undefined && product.value === null)

async function submit() {
  if (parsed.value === null) return
  busy.value = true
  problem.value = null
  const settings: OpsProductSettings = {
    name: name.value.trim(),
    acsUrl: acsUrl.value.trim(),
    signingCertificates: parsed.value,
    authnRequestsSigned: authnRequestsSigned.value,
    attributes: [...attributes.value],
    signedPart: signedPart.value,
    signatureAlgorithm: signatureAlgorithm.value,
    scimUrl: scimUrl.value.trim() || null,
  }
  const key = publicKey.value.trim()
  try {
    const created = await ops.client.submitCatalogChange(
      props.productId === undefined
        ? { kind: 'REGISTER', entityId: entityId.value.trim(), settings, publicKey: key === '' ? null : key }
        : { kind: 'UPDATE', productId: props.productId, settings, resume: resume.value },
    )
    await router.push({ name: 'catalog-change', params: { id: created.id } })
  } catch (error) {
    problem.value = problemOf(error, 'submit')
  } finally {
    busy.value = false
  }
}

onMounted(async () => {
  if (props.productId === undefined) return
  try {
    const now = await ops.client.getProduct(props.productId)
    name.value = now.settings.name
    acsUrl.value = now.settings.acsUrl
    scimUrl.value = now.settings.scimUrl ?? ''
    attributes.value = [...now.settings.attributes]
    signedPart.value = now.settings.signedPart
    signatureAlgorithm.value = now.settings.signatureAlgorithm
    certificates.value = now.settings.signingCertificates.map(pemOf).join('\n')
    authnRequestsSigned.value = now.settings.authnRequestsSigned
    product.value = now
  } catch (error) {
    problem.value = problemOf(error, 'load')
  }
})
</script>

<template>
  <p v-if="productId">
    <RouterLink :to="{ name: 'product', params: { id: productId } }">← {{ product?.settings.name ?? 'Product' }}</RouterLink>
  </p>
  <p v-else><RouterLink :to="{ name: 'products' }">← Products</RouterLink></p>
  <PageHeader
    :title="productId ? 'Request other settings' : 'Register a product'"
    description="It reaches every tenant that holds the product, after the approvals of other operators and a delay in which any operator may veto it."
  />
  <form class="form" data-testid="product-form" @submit.prevent="submit">
    <Banner v-if="problem" variant="danger" data-testid="submit-problem">{{ problem }}</Banner>
    <Field id="name" v-model="name" label="Name" maxlength="200" required autocomplete="off" />
    <Field
      v-if="!productId"
      id="entity-id"
      v-model="entityId"
      label="Entity ID"
      hint="Never changes: another one is another product"
      maxlength="1024"
      required
      autocomplete="off"
    />
    <Field
      id="acs-url"
      v-model="acsUrl"
      label="ACS URL"
      hint="Whoever answers there receives the logins of every tenant"
      type="url"
      pattern="https://.+"
      maxlength="2048"
      required
      autocomplete="off"
    />
    <Field
      id="scim-url"
      v-model="scimUrl"
      label="SCIM URL"
      hint="Whoever answers there learns of the users of every tenant that turns it on. Another address starts from no accounts. Optional"
      type="url"
      maxlength="2048"
      autocomplete="off"
    />
    <fieldset class="choices">
      <legend>What it learns of a user</legend>
      <label v-for="attribute in ATTRIBUTES" :key="attribute" class="choice">
        <input v-model="attributes" type="checkbox" :value="attribute" :data-testid="`attribute-${attribute}`" />
        <span class="mono">{{ attribute }}</span>
      </label>
    </fieldset>
    <div class="form__row">
      <Field id="signed-part" label="Signed part">
        <template #default="{ control }">
          <select v-bind="control" v-model="signedPart"><option v-for="it in PARTS" :key="it" :value="it">{{ it }}</option></select>
        </template>
      </Field>
      <Field id="algorithm" label="Signature" hint="RSA_SHA256 only for a library that knows nothing else">
        <template #default="{ control }">
          <select v-bind="control" v-model="signatureAlgorithm"><option v-for="it in ALGORITHMS" :key="it" :value="it">{{ it }}</option></select>
        </template>
      </Field>
    </div>
    <Field id="certificates" label="Signing certificates" hint="What it signs its requests with, as PEM, two at most, optional" :error="parsed === null ? 'Only certificates as PEM' : null">
      <template #default="{ control }"><textarea v-bind="control" v-model="certificates" class="mono" rows="5" /></template>
    </Field>
    <label class="choice">
      <input v-model="authnRequestsSigned" type="checkbox" data-testid="requests-signed" />
      Refuse its unsigned requests
    </label>
    <Field v-if="!productId" id="public-key" label="First public key" hint="ECDSA P-256 as PEM, for its calls to the API, optional">
      <template #default="{ control }"><textarea v-bind="control" v-model="publicKey" class="mono" rows="5" /></template>
    </Field>
    <label v-if="product?.suspendedAt" class="choice">
      <input v-model="resume" type="checkbox" data-testid="resume-product" />
      Let the product run again with these settings
    </label>
    <div class="actions">
      <Button type="submit" variant="primary" :loading="busy" :disabled="!open || loading" data-testid="submit-product">Submit for approval</Button>
    </div>
  </form>
</template>

<style scoped src="./page.css"></style>

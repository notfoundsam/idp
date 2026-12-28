<script setup lang="ts">
import type { OpsProductSettings } from '@idp/api-client'
import { computed, ref, watch } from 'vue'
import { fingerprintOf } from '../certificates'
import ComparisonTable from './ComparisonTable.vue'

/** Every setting of a product, alone or side by side with what a change asks for. */
const props = defineProps<{ columns: readonly { label: string; settings: OpsProductSettings }[] }>()

/** By certificate, once computed. Until then the certificate itself stands in, so a change of it never looks like none. */
const fingerprints = ref(new Map<string, string>())

watch(
  () => props.columns.flatMap((it) => it.settings.signingCertificates),
  async (certificates) => {
    fingerprints.value = new Map(await Promise.all(certificates.map(async (it) => [it, await fingerprintOf(it)] as const)))
  },
  { immediate: true },
)

const listed = (values: readonly string[]) => (values.length === 0 ? 'none' : values.join(', '))

const rows = computed(() =>
  [
    { key: 'name', label: 'Name', value: (it: OpsProductSettings) => it.name },
    { key: 'acs', label: 'ACS URL', value: (it: OpsProductSettings) => it.acsUrl },
    { key: 'scim', label: 'SCIM URL', value: (it: OpsProductSettings) => it.scimUrl ?? 'none' },
    { key: 'attributes', label: 'Attributes it gets', value: (it: OpsProductSettings) => listed(it.attributes) },
    { key: 'signed-part', label: 'Signed part', value: (it: OpsProductSettings) => it.signedPart },
    { key: 'algorithm', label: 'Signature', value: (it: OpsProductSettings) => it.signatureAlgorithm },
    { key: 'requests', label: 'Requests', value: (it: OpsProductSettings) => (it.authnRequestsSigned ? 'must be signed' : 'may be unsigned') },
    {
      key: 'certificates',
      label: 'Certificates, SHA-256',
      value: (it: OpsProductSettings) => listed(it.signingCertificates.map((one) => fingerprints.value.get(one) ?? one)),
    },
  ].map(({ key, label, value }) => ({ key, label, cells: props.columns.map((it) => value(it.settings)) })),
)
</script>

<template>
  <ComparisonTable name="settings" corner="Setting" :labels="columns.map((it) => it.label)" :rows="rows" />
</template>

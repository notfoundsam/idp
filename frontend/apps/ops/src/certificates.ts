const PEM = /-----BEGIN CERTIFICATE-----([\s\S]+?)-----END CERTIFICATE-----/g
const LINE = /.{1,64}/g

/** Each certificate of [text] as the Base64 of its DER, or null when anything but certificates in PEM is there. */
export function certificatesIn(text: string): string[] | null {
  if (text.replace(PEM, '').trim() !== '') return null
  return [...text.matchAll(PEM)].map((it) => (it[1] ?? '').replace(/\s/g, ''))
}

export const pemOf = (certificate: string) =>
  `-----BEGIN CERTIFICATE-----\n${(certificate.match(LINE) ?? []).join('\n')}\n-----END CERTIFICATE-----`

/** The SHA-256 of a certificate as `openssl x509 -fingerprint -sha256` prints it, which an approver compares with the product team. */
export async function fingerprintOf(certificate: string): Promise<string> {
  const der = Uint8Array.from(atob(certificate), (it) => it.charCodeAt(0))
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', der))
  return [...digest].map((it) => it.toString(16).padStart(2, '0').toUpperCase()).join(':')
}

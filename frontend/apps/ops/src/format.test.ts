import { describe, expect, test } from 'vitest'
import { changeSubjectOf, requestSubjectOf } from './format'
import { changeOf, requestOf, TENANT_ID } from './testing'

describe('the subject', () => {
  test('of a request is its company, else its subdomain, else its tenant', () => {
    expect(requestSubjectOf(requestOf())).toBe('Acme Corp')
    expect(requestSubjectOf(requestOf({ companyName: null }))).toBe('acme')
    expect(requestSubjectOf(requestOf({ companyName: null, subdomain: null, tenantId: TENANT_ID }))).toBe(TENANT_ID)
    expect(requestSubjectOf(requestOf({ companyName: null, subdomain: null }))).toBe('—')
  })

  test('of a change is its operator, else the name it adds, else the id it targets', () => {
    expect(changeSubjectOf(changeOf())).toBe('Nina New')
    expect(changeSubjectOf(changeOf({ operatorId: 'o1', operatorName: 'Olga', displayName: null }))).toBe('Olga')
    expect(changeSubjectOf(changeOf({ operatorId: 'o1', displayName: null }))).toBe('o1')
    expect(changeSubjectOf(changeOf({ displayName: null }))).toBe('—')
  })
})

import { describe, expect, test } from 'vitest'
import { changeKindOf, changeSubjectOf, pendingFirst, progressOf, requestSubjectOf, statusVariant, timeInZoneOf, workingHoursOf, zonedTimeOf } from './format'
import { CLOSED_HOURS, changeOf, OPEN_HOURS, requestOf, TENANT_ID } from './testing'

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

describe('the kind of a change', () => {
  test('names the changes of approvers too', () => {
    expect(changeKindOf('GRANT_APPROVER')).toBe('Make approver')
    expect(changeKindOf('REVOKE_APPROVER')).toBe('Revoke approver')
  })
})

describe('the status of a change', () => {
  test('puts scheduled changes with the pending ones, before the others, keeping the order within each', () => {
    const changes = [
      changeOf({ id: 'approved', status: 'APPROVED' }),
      changeOf({ id: 'scheduled', status: 'SCHEDULED' }),
      changeOf({ id: 'failed', status: 'FAILED' }),
      changeOf({ id: 'pending', status: 'PENDING' }),
    ]

    expect(pendingFirst(changes).map((it) => it.id)).toEqual(['scheduled', 'pending', 'approved', 'failed'])
  })

  test('tells a scheduled change from a pending one and a failed one from an applied one', () => {
    expect(statusVariant('SCHEDULED')).toBe('accent')
    expect(statusVariant('PENDING')).toBe('warning')
    expect(statusVariant('FAILED')).toBe('danger')
    expect(statusVariant('APPROVED')).toBe('success')
    expect(statusVariant('VETOED')).toBe('danger')
  })

  test('of a scheduled one is the time it takes effect, of a waiting one its approvals', () => {
    expect(progressOf(changeOf({ status: 'SCHEDULED', effectiveAt: '2026-12-24T10:00:00Z' }))).toBe('Takes effect 2026-12-24 10:00 UTC')
    expect(progressOf(changeOf({ requiredApprovals: 3 }))).toBe('0 of 3')
  })
})

describe('the times of the working hours', () => {
  test('read in UTC and on the clock of their zone, which follows its summer time', () => {
    expect(timeInZoneOf('2026-12-24T10:00:00Z', 'Europe/Berlin')).toBe('2026-12-24 10:00 UTC (2026-12-24 11:00 Europe/Berlin)')
    expect(timeInZoneOf('2026-07-01T10:00:00Z', 'Europe/Berlin')).toBe('2026-07-01 10:00 UTC (2026-07-01 12:00 Europe/Berlin)')
    expect(timeInZoneOf('2026-12-24T23:30:00Z', 'Asia/Tokyo')).toBe('2026-12-24 23:30 UTC (2026-12-25 08:30 Asia/Tokyo)')
  })

  test('read in UTC alone for a window in UTC, for a zone the browser does not know, or for no time', () => {
    expect(timeInZoneOf('2026-12-24T10:00:00Z', 'UTC')).toBe('2026-12-24 10:00 UTC')
    expect(timeInZoneOf('2026-12-24T10:00:00Z', 'Mars/Olympus')).toBe('2026-12-24 10:00 UTC')
    expect(timeInZoneOf(null, 'Europe/Berlin')).toBe('—')
    expect(zonedTimeOf('not a time', 'Europe/Berlin')).toBeNull()
  })

  test('name the window with a run of days as its ends', () => {
    expect(workingHoursOf(CLOSED_HOURS)).toBe('10:00–15:00, MON–FRI, Europe/Berlin')
    expect(workingHoursOf(OPEN_HOURS)).toBe('00:00–24:00, every day, UTC')
    expect(workingHoursOf({ ...CLOSED_HOURS, days: ['FRI', 'MON', 'WED'] })).toBe('10:00–15:00, MON, WED, FRI, Europe/Berlin')
    expect(workingHoursOf({ ...CLOSED_HOURS, days: ['MON', 'TUE'] })).toBe('10:00–15:00, MON, TUE, Europe/Berlin')
  })
})

# ADR-020: Vue for the pages

## Status

Accepted

## Decision

- **Vue everywhere:** `login`, `console` and `ops` are Vue 3 apps over the JSON APIs of their audiences. No page of theirs is rendered on the server.
- **HTMX is not used:** server-rendered pages, with HTMX or with plain forms, were considered in December 2026, before the first release, and turned down.
- **When to look again:** when npm dependencies become a burden or a risk we no longer accept, or when `ops` needs to run with as little foreign code as possible. `ops` would go first: it is the smaller of the two admin apps, speaks English only and is already served by its own service.

## Rationale

The admin pages are visited rarely and need little interactivity, so HTMX would suit them. It would keep pages, permissions and logic together in Kotlin, need fewer npm packages, drop the JSON API of the pages, and make a tab left open across a release a smaller problem.

It would not remove JavaScript: passkeys, dialogs and the pickers still need it. The login depends on scripts most and is the riskiest to rewrite, so Vue would stay there and the project would carry two ways to build a page. The typed dictionaries in three languages would need a new home on the server, and the CSP would have to allow forms. Parts of HTMX use `new Function`, which the CSP blocks, so they would have to stay off.

The Vue apps work and are tested, and their bundles are cached by the browser, so speed gives no reason to move.

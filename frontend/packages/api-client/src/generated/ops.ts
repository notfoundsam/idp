// Generated from contracts/openapi/ops.yaml by `pnpm generate`. Do not edit.

export interface paths {
    "/api/session/options": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        get?: never;
        put?: never;
        /**
         * Start a passkey login
         * @description The challenge stays in the HTTP session for 5 minutes and works once; a second call replaces it. No `allowCredentials`: the passkey is discoverable. A session that ended is dropped, and the login starts without it.
         */
        post: operations["loginOptions"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/session": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** Read the operator of the session */
        get: operations["getSession"];
        put?: never;
        /**
         * Log in with the assertion of the passkey
         * @description Answers the challenge of the session, which is spent either way. The session moves to a new id and gets a new CSRF token. In a live session of the same operator this is the step-up: it refreshes the login time that a call needing a fresh login checks, and keeps the absolute end. A login of another operator starts a new session.
         */
        post: operations["login"];
        /**
         * End the session
         * @description Answers the same without a session, or with one that ended.
         */
        delete: operations["logout"];
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/enrolment/options": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        get?: never;
        put?: never;
        /**
         * Start enrolling the first passkey with the token of a mailed link
         * @description The challenge stays in the HTTP session, and a session that ended is dropped, as for a login.
         */
        post: operations["enrolmentOptions"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/enrolment": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        get?: never;
        put?: never;
        /**
         * Enrol the first passkey
         * @description The operator can log in from now on, and every link mailed for this invitation is spent. Opens no session: the operator logs in with the new passkey next.
         */
        post: operations["enrol"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/environment": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /**
         * Name the environment, for the banner of every page
         * @description Open without a session.
         */
        get: operations["getEnvironment"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/me/passkeys": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** List the passkeys of the operator of the session */
        get: operations["listOwnPasskeys"];
        put?: never;
        /**
         * Add a passkey to the operator of the session
         * @description Answers the challenge of `POST /api/me/passkeys/options`, which is spent either way. Needs a login at most 10 minutes old, as the options do.
         */
        post: operations["addOwnPasskey"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/me/passkeys/options": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        get?: never;
        put?: never;
        /**
         * Start adding a passkey
         * @description Needs a login at most 10 minutes old: otherwise the answer is 403 with `reauthentication_required`, and the client logs in again in the same session, which is the step-up, then repeats the call. The challenge stays in the HTTP session as for a login, and the passkeys the operator holds are excluded.
         */
        post: operations["ownPasskeyOptions"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/me/passkeys/{id}": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        post?: never;
        /**
         * Remove a passkey of the operator of the session
         * @description Never the last one. Every other session of the operator ends, since it may run on the passkey that goes; the session of this call moves to a new id and lives on.
         */
        delete: operations["removeOwnPasskey"];
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/operators": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** List every operator, removed ones included, the oldest first */
        get: operations["listOperators"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/operator-changes": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** List every pending or scheduled operator change and the newest 100 others, of one status or of all */
        get: operations["listOperatorChanges"];
        put?: never;
        /**
         * Ask to add an operator, re-enrol one who lost their passkeys, or remove one
         * @description Nothing changes until the last approval by approvers other than the author and the target schedules the change, and `worker` applies it at its `effectiveAt`, `idp.ops.change-delay` later. An added or re-enrolled operator then gets an enrolment link by email, valid for 72 hours, so the author never sees it. A re-enrolment or a removal takes the passkeys of the operator and ends its sessions. `GRANT_APPROVER` makes an active operator an approver, within the cap of approvers of `ops`, which counts every approver not removed and the grant that waits, and only once the cooldown since the last grant took effect ran out. `REVOKE_APPROVER` takes the flag and keeps the operator logged in. One change waits per operator, one per email or display name to add, and one `GRANT_APPROVER` at a time, pending or scheduled.
         */
        post: operations["submitOperatorChange"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/operator-changes/{id}": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        /** Read an operator change */
        get: operations["getOperatorChange"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/operator-changes/{id}/approve": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        /**
         * Approve a waiting operator change
         * @description Each approver but the author and the target approves once, as for a tenant request. An approval counts while its operator is an active approver who approved after becoming one. The approval that reaches the number the change needs now schedules the change for `idp.ops.change-delay` later, and is refused if the change could not apply now; a `GRANT_APPROVER` checks the cap and the cooldown of approvers again. At its time `worker` checks everything again, approvals included, and the change becomes `APPROVED` or `FAILED`. Of two operators approving at the same moment one gets 409 and tries again.
         */
        post: operations["approveOperatorChange"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/operator-changes/{id}/reject": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        /**
         * Reject a pending operator change
         * @description Neither the author nor the target rejects. The reason stays in the change and never goes into the journal. A scheduled change is no longer pending: it is vetoed instead.
         */
        post: operations["rejectOperatorChange"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/operator-changes/{id}/veto": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        /**
         * Stop a scheduled operator change before it takes effect
         * @description Any active operator but the target vetoes a `SCHEDULED` change at any hour, the author and its approvers included, until `worker` applies it. The change becomes `VETOED` for good, and its author submits it again if it is still wanted; its target, email and display name are free again. The reason stays in the change and never goes into the journal. Of a veto and the apply at the same moment only the first wins.
         */
        post: operations["vetoOperatorChange"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/operator-changes/{id}/cancel": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        /** Withdraw an own pending operator change */
        post: operations["cancelOperatorChange"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/products": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** List the products of the platform by name */
        get: operations["listProducts"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/products/{id}": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        /** Read a product */
        get: operations["getProduct"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/products/{id}/suspend": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        /**
         * Stop a product for every tenant at once
         * @description Any active operator, at any hour. Nobody signs in to the product and its backend calls no API until an `UPDATE` with `resume` takes effect. A change that waits already still applies, so one that would resume the product is vetoed. Repeating it changes nothing. Every active operator and the security address get a mail.
         */
        post: operations["suspendProduct"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/products/{id}/keys/{kid}": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
                kid: string;
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        post?: never;
        /**
         * Take a key from a product at once
         * @description Any active operator, at any hour, the last key too: the product then calls no API and still takes logins. Every active operator and the security address get a mail.
         */
        delete: operations["revokeProductKey"];
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/catalog-changes": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** List every pending or scheduled change of the catalog and the newest 100 others, of one status or of all */
        get: operations["listCatalogChanges"];
        put?: never;
        /**
         * Ask to register a product, change its settings or add a key to it
         * @description Nothing changes until the last approval by approvers other than the author schedules the change, and `worker` applies it at its `effectiveAt`, `idp.ops.change-delay` later, for every tenant that holds the product. An `UPDATE` names every setting, and with `resume` ends a suspension as well. The entity ID of a product never changes. One change of each kind waits per product, and one `REGISTER` per name and entity ID.
         */
        post: operations["submitCatalogChange"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/catalog-changes/{id}": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        /** Read a change of the catalog */
        get: operations["getCatalogChange"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/catalog-changes/{id}/approve": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        /**
         * Approve a waiting change of the catalog
         * @description Each approver but the author approves once, and an approval counts as for an operator change. The one that reaches the number of `ops` schedules the change, and is refused if the change could not apply now.
         */
        post: operations["approveCatalogChange"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/catalog-changes/{id}/reject": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        /** Reject a pending change of the catalog */
        post: operations["rejectCatalogChange"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/catalog-changes/{id}/veto": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        /**
         * Stop a scheduled change of the catalog before it takes effect
         * @description Any active operator at any hour, the author and its approvers included, until `worker` applies it.
         */
        post: operations["vetoCatalogChange"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/catalog-changes/{id}/cancel": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        /** Withdraw an own pending change of the catalog */
        post: operations["cancelCatalogChange"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/requests/tenants": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        get?: never;
        put?: never;
        /**
         * Request a new tenant on behalf of a customer
         * @description Nothing of the tenant exists until the last approval, which creates it with the plan, grants and overrides of the request and starts provisioning. Only a target with `CUSTOM_SUBDOMAIN` chooses its subdomain, and must; any other tenant gets a generated one. The subdomain must be free now and still free at the last approval.
         */
        post: operations["requestTenant"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/tenants/{id}/requests/entitlements": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        /**
         * Request another plan, other grants or other limit overrides for an active or suspended tenant
         * @description The body is the whole target: a grant or an override it leaves out goes. The request keeps the entitlements of now, and its approval answers 409 if they changed in between. One such request waits per tenant. Each `app` instance serves the change once its cached tenant expires, within 30 seconds.
         */
        post: operations["requestTenantEntitlements"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/tenants/{id}/requests/admin-reinvite": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        /**
         * Request a new admin invitation to an address the customer proved outside the system
         * @description The tenant must be active now and at the last approval. The address is sealed for `worker`, which alone can reach the tenant, so the answer says nothing about whether the tenant knows it. A holder of that address starts over as an invited admin. See the runbook first.
         */
        post: operations["requestAdminReinvite"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/requests": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /**
         * List the requests of one status or of all, the newest first
         * @description Every request that waits, `PENDING` or `SCHEDULED`, is on the first page, since each can still be decided or vetoed. The decided ones go on from `next`, and no later page repeats a waiting one.
         */
        get: operations["listRequests"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/requests/{id}": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        /** Read a request */
        get: operations["getRequest"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/requests/{id}/approve": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        /**
         * Approve a waiting request of another operator
         * @description Each approver but the author approves once, and an approval cannot be taken back. An approval counts while its operator is an active approver who approved after becoming one. The approval that reaches the number the `ops` setting asks for now applies a `CREATE` or `ENTITLEMENTS` request at once. It schedules a `REINVITE` instead, which `worker` applies at its `effectiveAt`, `idp.ops.change-delay` later, unless an operator vetoes it first; at that time its approvals must still count and its tenant must still be active, or it becomes `FAILED`. Of two operators approving at the same moment one gets 409 and tries again.
         */
        post: operations["approveRequest"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/requests/{id}/reject": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        /**
         * Reject a waiting request of another operator
         * @description The reason stays in the request and never goes into the journal.
         */
        post: operations["rejectRequest"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/requests/{id}/veto": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        /**
         * Stop a scheduled re-invite before it takes effect
         * @description Any active operator vetoes a `SCHEDULED` request at any hour, its author and approvers included, until `worker` applies it. The request becomes `VETOED` for good and its contact is erased; its author submits it again if it is still wanted. The reason stays in the request and never goes into the journal. Of a veto and the apply at the same moment only the first wins.
         */
        post: operations["vetoRequest"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/requests/{id}/cancel": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        /** Withdraw an own waiting request */
        post: operations["cancelRequest"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/tenants": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** List the tenants, the newest first */
        get: operations["listTenants"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/tenants/{id}": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        /** Read a tenant */
        get: operations["getTenant"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/tenants/{id}/suspend": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        /** Suspend an active tenant */
        post: operations["suspendTenant"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/tenants/{id}/resume": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        /** Resume a suspended tenant */
        post: operations["resumeTenant"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/tenants/{id}/offboarding": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        put?: never;
        /**
         * Start offboarding a suspended tenant
         * @description After the waiting period `worker` destroys the KEK of the tenant, which makes every copy of its data unreadable, backups included, and drops its schema. Until then the operator can cancel. The subdomain stays taken.
         */
        post: operations["offboardTenant"];
        /**
         * Cancel offboarding before the end of the waiting period
         * @description The tenant stays suspended, resuming it is a separate action.
         */
        delete: operations["cancelOffboarding"];
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
}
export type webhooks = Record<string, never>;
export interface components {
    schemas: {
        LoginOptions: {
            challenge: string;
            /** @description The host of `ops` */
            rpId: string;
            /** @enum {string} */
            userVerification: "required";
        };
        PasskeyAssertion: {
            credentialId: string;
            /** @description Always sent by a discoverable passkey, and refused without */
            userHandle?: string | null;
            authenticatorData: string;
            clientDataJson: string;
            signature: string;
        };
        Session: {
            /** Format: uuid */
            id: string;
            displayName: string;
            workingHours: components["schemas"]["WorkingHours"];
        };
        /** @description The window in which operators submit and approve tenant requests and operator changes, from the UI and the CLI alike. Rejecting, cancelling, vetoing and the break-glass work at any hour */
        WorkingHours: {
            /** @description The time zone of the window, such as Europe/Berlin */
            zone: string;
            start: string;
            /** @description Exclusive; `24:00` is midnight at the end of the day */
            end: string;
            days: ("MON" | "TUE" | "WED" | "THU" | "FRI" | "SAT" | "SUN")[];
            openNow: boolean;
            /**
             * Format: date-time
             * @description Null while the window is open
             */
            nextOpening: string | null;
        };
        EnrolmentToken: {
            /** @description From the fragment of the mailed link */
            token: string;
        };
        EnrolmentOptions: {
            challenge: string;
            rpId: string;
            /** @description Random, the id of the operator and nothing personal */
            userHandle: string;
            /** @description The address of the operator */
            name: string;
            displayName: string;
            algorithms: number[];
            excludeCredentials: string[];
            /** @enum {string} */
            residentKey: "required";
            /** @enum {string} */
            userVerification: "required";
            /** @enum {string} */
            attestation: "none";
        };
        Enrolment: {
            token: string;
            attestationObject: string;
            clientDataJson: string;
            /** @description A name for the passkey, of printable characters */
            label?: string | null;
        };
        Environment: {
            label: string;
        };
        ReauthenticationRequired: {
            /** @enum {string} */
            error: "reauthentication_required";
        };
        OutsideWorkingHoursError: {
            /** @enum {string} */
            error: "outside_working_hours";
            /** Format: date-time */
            nextOpening: string;
        };
        ApproverCapReachedError: {
            /** @enum {string} */
            error: "approver_cap_reached";
        };
        ApproverCooldownError: {
            /** @enum {string} */
            error: "approver_cooldown";
            /** Format: date-time */
            earliest: string;
        };
        ApproverRequiredError: {
            /** @enum {string} */
            error: "approver_required";
        };
        OperatorChangeError: {
            /** @enum {string} */
            error: "operator_email_domain";
        };
        PasskeyList: {
            passkeys: components["schemas"]["Passkey"][];
        };
        Passkey: {
            /** Format: uuid */
            id: string;
            label: string | null;
            /** Format: date-time */
            createdAt: string;
            /** Format: date-time */
            lastUsedAt: string | null;
            /** @description Whether the authenticator said the passkey is synced elsewhere at its last use */
            backedUp: boolean;
        };
        PasskeyAttestation: {
            attestationObject: string;
            clientDataJson: string;
            /** @description A name for the passkey, of printable characters */
            label?: string | null;
        };
        PasskeyCreated: {
            /** Format: uuid */
            id: string;
        };
        OperatorList: {
            operators: components["schemas"]["Operator"][];
        };
        Operator: {
            /** Format: uuid */
            id: string;
            displayName: string;
            /** @description In full, so approvers see where an enrolment link goes */
            email: string;
            status: components["schemas"]["OperatorStatus"];
            /**
             * Format: date-time
             * @description The end of the invitation of an operator who has not enrolled yet
             */
            invitedUntil: string | null;
            /** @enum {string} */
            addedVia: "BREAK_GLASS" | "REQUEST";
            /** Format: date-time */
            createdAt: string;
            /** @description Whether the operator approves tenant requests and operator changes. A re-enrolment keeps it, a removal takes it */
            approver: boolean;
            /**
             * Format: date-time
             * @description Since when the operator is an approver. Only an approval made after it counts
             */
            approverSince: string | null;
        };
        /**
         * @description Only an active operator logs in; an invited one enrols first
         * @enum {string}
         */
        OperatorStatus: "INVITED" | "ACTIVE" | "REMOVED";
        OperatorChangeBody: {
            kind: components["schemas"]["OperatorChangeKind"];
            /** @description Required for `ADD` */
            displayName?: string | null;
            /**
             * Format: email
             * @description Required for `ADD`, where the enrolment link goes
             */
            email?: string | null;
            /**
             * Format: uuid
             * @description Required for every kind but `ADD`
             */
            operatorId?: string | null;
        };
        OperatorChangeCreated: {
            /** Format: uuid */
            id: string;
        };
        /** @enum {string} */
        OperatorChangeKind: "ADD" | "REENROL" | "REMOVE" | "GRANT_APPROVER" | "REVOKE_APPROVER";
        /**
         * @description `SCHEDULED` reached its approvals and waits for its `effectiveAt`. `APPROVED` took effect. `VETOED` was stopped before its time. `FAILED` no longer applied at its time, see `failure`.
         * @enum {string}
         */
        OperatorChangeStatus: "PENDING" | "SCHEDULED" | "APPROVED" | "REJECTED" | "CANCELLED" | "VETOED" | "FAILED";
        OperatorChangeList: {
            /** @description The newest 100 decided, and every `PENDING` and `SCHEDULED` change besides, since each can still be decided or vetoed */
            changes: components["schemas"]["OperatorChange"][];
        };
        OperatorChange: {
            /** Format: uuid */
            id: string;
            kind: components["schemas"]["OperatorChangeKind"];
            status: components["schemas"]["OperatorChangeStatus"];
            /** Format: uuid */
            author: string;
            authorName: string | null;
            /**
             * Format: uuid
             * @description The operator every kind but `ADD` targets
             */
            operatorId: string | null;
            operatorName: string | null;
            /** @description The name an `ADD` asks for */
            displayName: string | null;
            /** @description The address an `ADD` asks for, in full */
            email: string | null;
            /** @description While it is pending or scheduled, only the approvals that count, by approvers still active. Once decided, every approval */
            approvals: components["schemas"]["Approval"][];
            /** @description The approvals the change needs now, not when it was decided: the setting of `ops`, or for a `GRANT_APPROVER` every active approver but its author and its target if they are more */
            requiredApprovals: number;
            /** Format: uuid */
            decidedBy: string | null;
            decidedByName: string | null;
            /** Format: date-time */
            decidedAt: string | null;
            /** @description Why the change was rejected */
            reason: string | null;
            /** Format: date-time */
            createdAt: string;
            /**
             * Format: date-time
             * @description When `worker` applies a change scheduled by its last approval
             */
            effectiveAt: string | null;
            /** @description Why a `FAILED` change no longer applied at its time */
            failure: string | null;
            /**
             * Format: uuid
             * @description The operator who vetoed a `VETOED` change
             */
            vetoedBy: string | null;
            vetoedByName: string | null;
            /** Format: date-time */
            vetoedAt: string | null;
            /** @description Why the change was vetoed */
            vetoReason: string | null;
        };
        ProductSettings: {
            name: string;
            /**
             * Format: uri
             * @description Where the browser carries the assertion, `https` alone
             */
            acsUrl: string;
            /** @description What the product signs its requests with. Taken as PEM or as the Base64 of the DER, given back as the latter */
            signingCertificates: string[];
            /** @description Whether an unsigned request is refused, which needs a certificate */
            authnRequestsSigned: boolean;
            attributes: ("EMAIL" | "DISPLAY_NAME" | "PHONE")[];
            /** @enum {string} */
            signedPart: "ASSERTION" | "RESPONSE" | "BOTH";
            /** @enum {string} */
            signatureAlgorithm: "RSA_PSS_SHA256" | "RSA_SHA256";
            /**
             * Format: uri
             * @description Where the product takes the accounts of its users from the IdP, see `docs/product-scim.md`. `https` with a public name on port 443, without a query. Null for a product that takes none
             */
            scimUrl: string | null;
        };
        Product: {
            /** Format: uuid */
            id: string;
            entityId: string;
            settings: components["schemas"]["ProductSettings"];
            keys: {
                kid: string;
                /** Format: date-time */
                addedAt: string;
            }[];
            /** Format: date-time */
            suspendedAt: string | null;
            /** Format: date-time */
            createdAt: string;
        };
        ProductList: {
            products: components["schemas"]["Product"][];
        };
        /** @enum {string} */
        CatalogChangeKind: "REGISTER" | "UPDATE" | "ADD_KEY";
        CatalogChangeBody: {
            kind: components["schemas"]["CatalogChangeKind"];
            /**
             * Format: uuid
             * @description Required for every kind but `REGISTER`
             */
            productId?: string | null;
            /** @description Required for `REGISTER` */
            entityId?: string | null;
            /** @description Required for `REGISTER` and `UPDATE` */
            settings?: components["schemas"]["ProductSettings"] | null;
            /** @description An ECDSA P-256 public key as PEM. Required for `ADD_KEY`, and a first key for `REGISTER` */
            publicKey?: string | null;
            /** @description For an `UPDATE`, whether it ends a suspension */
            resume?: boolean | null;
        };
        CatalogChangeList: {
            changes: components["schemas"]["CatalogChange"][];
        };
        CatalogChange: {
            /** Format: uuid */
            id: string;
            kind: components["schemas"]["CatalogChangeKind"];
            status: components["schemas"]["OperatorChangeStatus"];
            /** Format: uuid */
            author: string;
            authorName: string | null;
            /**
             * Format: uuid
             * @description The product every kind but `REGISTER` is about
             */
            productId: string | null;
            /** @description The entity ID a `REGISTER` asks for */
            entityId: string | null;
            /** @description The settings when the change was submitted, which must still hold when it applies. Null for a `REGISTER` */
            from: components["schemas"]["ProductSettings"] | null;
            /** @description The settings a `REGISTER` or an `UPDATE` asks for */
            to: components["schemas"]["ProductSettings"] | null;
            /** @description The key a `REGISTER` or an `ADD_KEY` brings, by its thumbprint of RFC 7638 */
            kid: string | null;
            /** @description Whether an `UPDATE` ends the suspension of the product */
            resume: boolean;
            /** @description While it is pending or scheduled, only the approvals that count, by approvers still active. Once decided, every approval */
            approvals: components["schemas"]["Approval"][];
            /** @description The approvals the change needs by the setting of now, not when it was decided */
            requiredApprovals: number;
            /** Format: uuid */
            decidedBy: string | null;
            decidedByName: string | null;
            /** Format: date-time */
            decidedAt: string | null;
            /** @description Why the change was rejected */
            reason: string | null;
            /** Format: date-time */
            createdAt: string;
            /**
             * Format: date-time
             * @description When `worker` applies a change scheduled by its last approval
             */
            effectiveAt: string | null;
            /** @description Why a `FAILED` change no longer applied at its time */
            failure: string | null;
            /**
             * Format: uuid
             * @description The operator who vetoed a `VETOED` change
             */
            vetoedBy: string | null;
            vetoedByName: string | null;
            /** Format: date-time */
            vetoedAt: string | null;
            /** @description Why the change was vetoed */
            vetoReason: string | null;
        };
        TenantRequestBody: {
            companyName: string;
            /** @description The CRM id or contract number of the customer */
            customerRef?: string | null;
            /** @description Required with `CUSTOM_SUBDOMAIN` in the target and refused without it. Neither `--` nor the prefix `t-` of generated subdomains, and no reserved name */
            subdomain?: string | null;
            /**
             * Format: email
             * @description The first admin
             */
            contact: string;
            plan: components["schemas"]["Plan"];
            grants?: components["schemas"]["Grants"];
            overrides?: components["schemas"]["Overrides"];
            /** @description The products the tenant starts with, by id */
            products?: string[];
        };
        EntitlementsRequestBody: {
            plan: components["schemas"]["Plan"];
            grants?: components["schemas"]["Grants"];
            overrides?: components["schemas"]["Overrides"];
            /** @description Every product the tenant holds afterwards, by id. Left out, it keeps those it holds */
            products?: string[] | null;
        };
        ReinviteAdminRequest: {
            /** Format: email */
            contact: string;
        };
        RejectRequestBody: {
            reason: string;
        };
        VetoBody: {
            reason: string;
        };
        RequestCreated: {
            /** Format: uuid */
            id: string;
        };
        RequestList: {
            requests: components["schemas"]["Request"][];
            /** @description The query parameters of the next page, null on the last one */
            next: components["schemas"]["PageCursor"] | null;
        };
        PageCursor: {
            /** Format: date-time */
            before: string;
            /** Format: uuid */
            beforeId: string;
        };
        Request: {
            /** Format: uuid */
            id: string;
            /** @enum {string} */
            kind: "CREATE" | "ENTITLEMENTS" | "REINVITE";
            status: components["schemas"]["RequestStatus"];
            /** @description The id of the operator, or the IAM name of a run of the CLI */
            author: string;
            /** @description The display name of the operator, null for a run of the CLI */
            authorName: string | null;
            /**
             * Format: uuid
             * @description Null for a tenant request until its last approval creates the tenant
             */
            tenantId: string | null;
            companyName: string | null;
            customerRef: string | null;
            subdomain: string | null;
            /** @description The domain of the contact as `***@domain`, null for an entitlement request and once the contact is erased: by `worker` after the invitation, or with a rejection, cancellation, veto or failure */
            contactMask: string | null;
            /** @description The entitlements of the tenant when an entitlement request was submitted */
            from: components["schemas"]["RequestedEntitlements"] | null;
            /** @description The entitlements a tenant or entitlement request asks for */
            to: components["schemas"]["RequestedEntitlements"] | null;
            /** @description While it waits, only the approvals that count, by operators still active. Once decided, every approval */
            approvals: components["schemas"]["Approval"][];
            /** @description The approvals the setting of `ops` asks for now, not when the request was decided */
            requiredApprovals: number;
            decidedBy: string | null;
            decidedByName: string | null;
            /** Format: date-time */
            decidedAt: string | null;
            /** @description Why the request was rejected */
            reason: string | null;
            /** Format: date-time */
            createdAt: string;
            /**
             * Format: date-time
             * @description When `worker` applies a `REINVITE` scheduled by its last approval
             */
            effectiveAt: string | null;
            /** @description Why a `FAILED` request no longer applied at its time */
            failure: string | null;
            /** @description The id of the operator who vetoed a `VETOED` request */
            vetoedBy: string | null;
            vetoedByName: string | null;
            /** Format: date-time */
            vetoedAt: string | null;
            /** @description Why the request was vetoed */
            vetoReason: string | null;
        };
        /**
         * @description `APPROVED` took effect. Only a `REINVITE` waits for its time: `SCHEDULED` reached its approvals and waits for its `effectiveAt`, `VETOED` was stopped before it, `FAILED` no longer applied at its time, see `failure`.
         * @enum {string}
         */
        RequestStatus: "PENDING" | "SCHEDULED" | "APPROVED" | "REJECTED" | "CANCELLED" | "VETOED" | "FAILED";
        RequestedEntitlements: {
            plan: components["schemas"]["Plan"];
            grants: components["schemas"]["Grants"];
            overrides: components["schemas"]["Overrides"];
            /** @description The products the tenant holds, by their names of now */
            products: {
                /** Format: uuid */
                id: string;
                name: string;
            }[];
        };
        Approval: {
            /** @description The id of the operator */
            operator: string;
            /** @description The display name, followed by ` (removed)` for an operator removed since */
            operatorName: string | null;
            /** Format: date-time */
            approvedAt: string;
        };
        /** @description Features granted on top of the plan, none of them already in it */
        Grants: components["schemas"]["Feature"][];
        /** @description Limits set in place of the plan's, by limit name */
        Overrides: {
            [key: string]: number;
        };
        /** @enum {string} */
        TenantStatus: "REQUESTED" | "APPROVED" | "PROVISIONING" | "ACTIVE" | "SUSPENDED" | "OFFBOARDING" | "DELETED";
        /** @description The domain of the tenant, null while it has none */
        TenantAddress: string | null;
        TenantList: {
            tenants: {
                /** Format: uuid */
                id: string;
                name: string;
                address: components["schemas"]["TenantAddress"];
                status: components["schemas"]["TenantStatus"];
                plan: components["schemas"]["Plan"];
                /** @description The names of the products the tenant holds */
                products: string[];
                /** Format: date-time */
                createdAt: string;
            }[];
            /** @description The query parameters of the next page, null on the last one */
            next: components["schemas"]["PageCursor"] | null;
        };
        Tenant: {
            /** Format: uuid */
            id: string;
            name: string;
            address: components["schemas"]["TenantAddress"];
            status: components["schemas"]["TenantStatus"];
            provisioningStep: string | null;
            /**
             * Format: date-time
             * @description The end of the waiting period while the tenant is offboarding
             */
            offboardingAfter: string | null;
            plan: components["schemas"]["Plan"];
            /** @description Features the operator granted on top of the plan */
            grants: components["schemas"]["Feature"][];
            /** @description Limits the operator set in place of the plan's, by limit name */
            overrides: {
                [key: string]: number;
            };
            entitlements: components["schemas"]["Entitlements"];
            products: {
                /** Format: uuid */
                id: string;
                name: string;
                /**
                 * @description `PENDING` until `worker` brought the Service Provider of the product to the tenant, `CONFLICT` while the tenant has one of its own under the same entity ID
                 * @enum {string}
                 */
                state: "PENDING" | "READY" | "CONFLICT";
                /** @description Whether the product is stopped for every tenant */
                suspended: boolean;
            }[];
        };
        Offboarding: {
            /** Format: date-time */
            deletionAfter: string;
        };
        /** @description What the tenant holds in effect, the plan with the grants and overrides applied */
        Entitlements: {
            features: components["schemas"]["Feature"][];
            limits: components["schemas"]["Limits"];
        };
        Limits: {
            /**
             * Format: int64
             * @description Invited and active users together, null when unlimited
             */
            MAX_USERS: number | null;
        };
        /** @enum {string} */
        Plan: "FREE" | "HUB";
        /** @enum {string} */
        Feature: "CONSOLE_USERS" | "CUSTOM_POLICY" | "CUSTOM_APPS" | "GROUPS" | "OUTBOUND_SCIM" | "DIRECTORY_IMPORT" | "CUSTOM_SUBDOMAIN";
        /** @enum {string} */
        Limit: "MAX_USERS";
    };
    responses: {
        /** @description The call is malformed, or names a plan, feature or limit the IdP does not know */
        BadRequest: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
        /** @description The request has no live operator session */
        Unauthorized: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
        /** @description The session ended: its operator was removed or re-enrolled, lost a passkey, or the session is past its absolute end. The session is gone, and the call can be repeated without it */
        SessionEnded: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
        /** @description The link is unknown, spent or expired, its operator may no longer enrol, or the passkey does not answer the challenge. The answer is the same for each */
        EnrolmentRefused: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
        /** @description The role of the operator does not allow this action, or the CSRF token is missing */
        Forbidden: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
        /** @description As `Forbidden`, with no body; or the operator is no approver, with `approver_required` in the body: any operator submits, rejects and cancels, but only an approver approves */
        ApproverRequired: {
            headers: {
                [name: string]: unknown;
            };
            content: {
                "application/json": components["schemas"]["ApproverRequiredError"];
            };
        };
        /** @description No such tenant or request */
        NotFound: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
        /** @description The CSRF token is missing, with no body, or the login is more than 10 minutes old, with `reauthentication_required` in the body */
        Refused: {
            headers: {
                [name: string]: unknown;
            };
            content: {
                "application/json": components["schemas"]["ReauthenticationRequired"];
            };
        };
        /** @description Someone changed the same change first, or a concurrent change of the operators got in the way, so the action can be repeated; another change of the operator or another `GRANT_APPROVER` waits; an operator or a waiting change holds the email or the display name; or what the change asks for no longer applies, as when its operator was removed, the name was taken or the operator became an approver in between, so it has to be rejected or cancelled */
        OperatorConflict: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
        /** @description The change or request is not scheduled: it still waits for approvals, took effect, failed, or was vetoed first; or someone changed it first */
        NotScheduled: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
        /** @description As `OperatorConflict`, with no body; or the working hours of `ops` are closed, with `outside_working_hours` and the next opening in the body; or a `GRANT_APPROVER` would pass the cap of approvers, with `approver_cap_reached`; or the last grant that applied is younger than the cooldown of approvers, with `approver_cooldown` and the earliest moment of the next grant */
        OperatorChangeConflict: {
            headers: {
                [name: string]: unknown;
            };
            content: {
                "application/json": components["schemas"]["OutsideWorkingHoursError"] | components["schemas"]["ApproverCapReachedError"] | components["schemas"]["ApproverCooldownError"];
            };
        };
        /** @description A product or a waiting change holds the name, the entity ID or the product, or somebody else decided meanwhile, with no body; or the working hours of `ops` are closed, with `outside_working_hours` and the next opening in the body */
        CatalogConflict: {
            headers: {
                [name: string]: unknown;
            };
            content: {
                "application/json": components["schemas"]["OutsideWorkingHoursError"];
            };
        };
        /** @description The action breaks a rule: the caller is not an active operator, the author or the target approves or rejects, the target vetoes, an operator approves twice, the change is decided already, the target is removed, the kind lacks its fields, or a field is invalid */
        OperatorRuleViolated: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
        /** @description The action breaks a rule, with no body: the caller is not an active operator, the author or the target approves, an operator approves twice, the change is decided already, the target is removed, the kind lacks its fields, or a field is invalid. Or the email of the operator to add is outside the corporate domains of `ops`, matched exactly, when it is submitted or when the last approval would apply it, with `operator_email_domain` in the body */
        OperatorChangeRefused: {
            headers: {
                [name: string]: unknown;
            };
            content: {
                "application/json": components["schemas"]["OperatorChangeError"];
            };
        };
        /** @description Someone changed the same record first, so the action can be repeated; or another entitlement request of the tenant waits; or the entitlements of the tenant changed since the request was submitted, which then has to be rejected or cancelled */
        Conflict: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
        /** @description As `Conflict`, with no body; or the working hours of `ops` are closed, with `outside_working_hours` and the next opening in the body */
        RequestConflict: {
            headers: {
                [name: string]: unknown;
            };
            content: {
                "application/json": components["schemas"]["OutsideWorkingHoursError"];
            };
        };
        /** @description The working hours of `ops` are closed, so nothing is submitted until they open */
        OutsideWorkingHours: {
            headers: {
                [name: string]: unknown;
            };
            content: {
                "application/json": components["schemas"]["OutsideWorkingHoursError"];
            };
        };
        /** @description The action breaks a domain rule, for example the author approves or rejects their own request, an operator approves twice, the request is decided already, the subdomain is missing, not allowed or taken, the entitlements of a tenant that is neither active nor suspended change, a limit is negative, or a field is invalid */
        RuleViolated: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
    };
    parameters: {
        Id: string;
        /** @description The `before` of the page before. Comes only with `beforeId` */
        Before: string;
        /** @description The `beforeId` of the page before. Comes only with `before` */
        BeforeId: string;
    };
    requestBodies: never;
    headers: never;
    pathItems: never;
}
export type $defs = Record<string, never>;
export interface operations {
    loginOptions: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The options of `navigator.credentials.get` */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["LoginOptions"];
                };
            };
            403: components["responses"]["Forbidden"];
        };
    };
    getSession: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The operator */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Session"];
                };
            };
            401: components["responses"]["Unauthorized"];
        };
    };
    login: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["PasskeyAssertion"];
            };
        };
        responses: {
            /** @description Logged in */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Session"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["SessionEnded"];
            403: components["responses"]["Forbidden"];
            /** @description The passkey is unknown, of an operator who cannot log in, does not answer the challenge, or its counter went back. The answer is the same for each, and the journal records which */
            422: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
        };
    };
    logout: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description Logged out */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            403: components["responses"]["Forbidden"];
        };
    };
    enrolmentOptions: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["EnrolmentToken"];
            };
        };
        responses: {
            /** @description The options of `navigator.credentials.create` */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["EnrolmentOptions"];
                };
            };
            400: components["responses"]["BadRequest"];
            403: components["responses"]["Forbidden"];
            422: components["responses"]["EnrolmentRefused"];
        };
    };
    enrol: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["Enrolment"];
            };
        };
        responses: {
            /** @description Enrolled */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["SessionEnded"];
            403: components["responses"]["Forbidden"];
            422: components["responses"]["EnrolmentRefused"];
        };
    };
    getEnvironment: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The environment */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Environment"];
                };
            };
            401: components["responses"]["SessionEnded"];
        };
    };
    listOwnPasskeys: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The passkeys, the oldest first */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["PasskeyList"];
                };
            };
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
        };
    };
    addOwnPasskey: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["PasskeyAttestation"];
            };
        };
        responses: {
            /** @description Added */
            201: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["PasskeyCreated"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["SessionEnded"];
            403: components["responses"]["Refused"];
            /** @description The passkey does not answer the challenge, or is registered already */
            422: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
        };
    };
    ownPasskeyOptions: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The options of `navigator.credentials.create` */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["EnrolmentOptions"];
                };
            };
            401: components["responses"]["SessionEnded"];
            403: components["responses"]["Refused"];
        };
    };
    removeOwnPasskey: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description Removed */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["SessionEnded"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["NotFound"];
            /** @description It is the last passkey of the operator */
            422: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
        };
    };
    listOperators: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The operators */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["OperatorList"];
                };
            };
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
        };
    };
    listOperatorChanges: {
        parameters: {
            query?: {
                status?: components["schemas"]["OperatorChangeStatus"];
            };
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The changes, newest first */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["OperatorChangeList"];
                };
            };
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            422: components["responses"]["RuleViolated"];
        };
    };
    submitOperatorChange: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["OperatorChangeBody"];
            };
        };
        responses: {
            /** @description The change waits for approvals */
            201: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["OperatorChangeCreated"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            /** @description No such operator */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            409: components["responses"]["OperatorChangeConflict"];
            422: components["responses"]["OperatorChangeRefused"];
        };
    };
    getOperatorChange: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The change */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["OperatorChange"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            /** @description No such change */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
        };
    };
    approveOperatorChange: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description Approved, and scheduled if it was the last approval */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["ApproverRequired"];
            /** @description No such change */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            409: components["responses"]["OperatorChangeConflict"];
            422: components["responses"]["OperatorChangeRefused"];
        };
    };
    rejectOperatorChange: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["RejectRequestBody"];
            };
        };
        responses: {
            /** @description Rejected */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            /** @description No such change */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            409: components["responses"]["OperatorConflict"];
            422: components["responses"]["OperatorRuleViolated"];
        };
    };
    vetoOperatorChange: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["VetoBody"];
            };
        };
        responses: {
            /** @description Vetoed */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            /** @description No such change */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            409: components["responses"]["NotScheduled"];
            422: components["responses"]["OperatorRuleViolated"];
        };
    };
    cancelOperatorChange: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description Cancelled */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            /** @description No such change */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            409: components["responses"]["OperatorConflict"];
            422: components["responses"]["OperatorRuleViolated"];
        };
    };
    listProducts: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The products */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["ProductList"];
                };
            };
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
        };
    };
    getProduct: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The product */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Product"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            /** @description No such product */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
        };
    };
    suspendProduct: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description Suspended */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            /** @description No such product */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
        };
    };
    revokeProductKey: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
                kid: string;
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description Revoked */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            /** @description No such product or key */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
        };
    };
    listCatalogChanges: {
        parameters: {
            query?: {
                status?: components["schemas"]["OperatorChangeStatus"];
            };
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The changes, newest first */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["CatalogChangeList"];
                };
            };
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            422: components["responses"]["RuleViolated"];
        };
    };
    submitCatalogChange: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["CatalogChangeBody"];
            };
        };
        responses: {
            /** @description The change waits for approvals */
            201: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["OperatorChangeCreated"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            /** @description No such product */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            409: components["responses"]["CatalogConflict"];
            422: components["responses"]["OperatorRuleViolated"];
        };
    };
    getCatalogChange: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The change */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["CatalogChange"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            /** @description No such change */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
        };
    };
    approveCatalogChange: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description Approved, and scheduled if it was the last approval */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["ApproverRequired"];
            /** @description No such change */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            409: components["responses"]["CatalogConflict"];
            422: components["responses"]["OperatorRuleViolated"];
        };
    };
    rejectCatalogChange: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["RejectRequestBody"];
            };
        };
        responses: {
            /** @description Rejected */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            /** @description No such change */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            409: components["responses"]["OperatorConflict"];
            422: components["responses"]["OperatorRuleViolated"];
        };
    };
    vetoCatalogChange: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["VetoBody"];
            };
        };
        responses: {
            /** @description Vetoed */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            /** @description No such change */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            409: components["responses"]["NotScheduled"];
            422: components["responses"]["OperatorRuleViolated"];
        };
    };
    cancelCatalogChange: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description Cancelled */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            /** @description No such change */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            409: components["responses"]["OperatorConflict"];
            422: components["responses"]["OperatorRuleViolated"];
        };
    };
    requestTenant: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["TenantRequestBody"];
            };
        };
        responses: {
            /** @description The request waits for approvals */
            201: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["RequestCreated"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            409: components["responses"]["OutsideWorkingHours"];
            422: components["responses"]["RuleViolated"];
        };
    };
    requestTenantEntitlements: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["EntitlementsRequestBody"];
            };
        };
        responses: {
            /** @description The request waits for approvals */
            201: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["RequestCreated"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["NotFound"];
            409: components["responses"]["RequestConflict"];
            422: components["responses"]["RuleViolated"];
        };
    };
    requestAdminReinvite: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["ReinviteAdminRequest"];
            };
        };
        responses: {
            /** @description The request waits for approvals */
            201: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["RequestCreated"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["NotFound"];
            409: components["responses"]["OutsideWorkingHours"];
            422: components["responses"]["RuleViolated"];
        };
    };
    listRequests: {
        parameters: {
            query?: {
                status?: components["schemas"]["RequestStatus"];
                /** @description The most decided requests of the page */
                limit?: number;
                /** @description The `before` of the page before. Comes only with `beforeId` */
                before?: components["parameters"]["Before"];
                /** @description The `beforeId` of the page before. Comes only with `before` */
                beforeId?: components["parameters"]["BeforeId"];
            };
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The requests, newest first */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["RequestList"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            422: components["responses"]["RuleViolated"];
        };
    };
    getRequest: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The request, with the domain of its contact alone */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Request"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["NotFound"];
        };
    };
    approveRequest: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description Approved, and applied or scheduled if it was the last approval */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["ApproverRequired"];
            404: components["responses"]["NotFound"];
            409: components["responses"]["RequestConflict"];
            422: components["responses"]["RuleViolated"];
        };
    };
    rejectRequest: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["RejectRequestBody"];
            };
        };
        responses: {
            /** @description Rejected */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["NotFound"];
            409: components["responses"]["Conflict"];
            422: components["responses"]["RuleViolated"];
        };
    };
    vetoRequest: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["VetoBody"];
            };
        };
        responses: {
            /** @description Vetoed */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["NotFound"];
            409: components["responses"]["NotScheduled"];
            422: components["responses"]["RuleViolated"];
        };
    };
    cancelRequest: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description Cancelled */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["NotFound"];
            409: components["responses"]["Conflict"];
            422: components["responses"]["RuleViolated"];
        };
    };
    listTenants: {
        parameters: {
            query?: {
                /** @description A part of the name or of the subdomain in any case, or the address of the tenant */
                search?: string;
                /** @description Each wanted status as a parameter of its own. Without one, tenants of every status */
                status?: components["schemas"]["TenantStatus"][];
                plan?: components["schemas"]["Plan"];
                limit?: number;
                /** @description The `before` of the page before. Comes only with `beforeId` */
                before?: components["parameters"]["Before"];
                /** @description The `beforeId` of the page before. Comes only with `before` */
                beforeId?: components["parameters"]["BeforeId"];
            };
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description A page of tenants */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["TenantList"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            422: components["responses"]["RuleViolated"];
        };
    };
    getTenant: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The tenant */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Tenant"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["NotFound"];
        };
    };
    suspendTenant: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description Suspended */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["NotFound"];
            409: components["responses"]["Conflict"];
            422: components["responses"]["RuleViolated"];
        };
    };
    resumeTenant: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description Resumed */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["NotFound"];
            409: components["responses"]["Conflict"];
            422: components["responses"]["RuleViolated"];
        };
    };
    offboardTenant: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The deletion waits for the end of the period */
            202: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Offboarding"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["NotFound"];
            409: components["responses"]["Conflict"];
            422: components["responses"]["RuleViolated"];
        };
    };
    cancelOffboarding: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description Cancelled */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["Unauthorized"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["NotFound"];
            409: components["responses"]["Conflict"];
            422: components["responses"]["RuleViolated"];
        };
    };
}

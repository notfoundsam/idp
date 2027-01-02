// Generated from contracts/openapi/admin.yaml by `pnpm generate`. Do not edit.

export interface paths {
    "/api/admin/users": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** The users of the tenant, the newest first, with email, username and name. All are sealed, so nothing sorts or searches by them, see `searchUsers`. `total` counts everybody the filters keep. The journal keeps that an admin read a list, once an hour */
        get: operations["listUsers"];
        put?: never;
        /** Create a user who waits for the invitation that is mailed to them. Without an email no mail leaves, and `issueActivationLinks` gives the link to hand over */
        post: operations["inviteUser"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/users/search": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        get?: never;
        put?: never;
        /** Find the user with an email or a username. Only the whole of it finds them, in any case, and a part of one finds nobody. It goes in the body, so it stays out of URLs and logs */
        post: operations["searchUsers"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/users/activation-links": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        get?: never;
        put?: never;
        /**
         * Issue the links that let invited users without an email in, for the admin to hand over. The answer alone holds the tokens and is `no-store`
         * @description Each link works once, for 72 hours, and voids the one before of the same user. The client puts the token into the fragment of the page that accepts an invitation. One user who may not have a link refuses all of them. Free on every plan.
         */
        post: operations["issueActivationLinks"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/users/{id}/reset-link": {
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
         * Issue the link that lets an active user without an email choose a new password, for the admin to hand over. The answer alone holds the token and is `no-store`
         * @description The link works once, for 24 hours, and voids the one before. The client puts the token into the fragment of the page that resets a password. The second factors stay, and the sessions of the user end once the password is set. Free on every plan.
         */
        post: operations["issueResetLink"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/users/{id}/username": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        /** Give a user a username, change it or take it away. Sessions and the password stay */
        put: operations["changeUsername"];
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/users/{id}/email": {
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
        /** Take the email away that came to an account without one, such as an address somebody else added. The password and every factor go too, and the sessions and logins in progress end in the same step. The user comes back by a reset link of an admin. The address gets a mail about it */
        delete: operations["removeUserEmail"];
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/users/{id}/invitation": {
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
        /** Mail a new invitation, which voids the link of the one before */
        post: operations["resendInvitation"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/users/{id}/role": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        /**
         * Change the role of a user, which a live session of theirs follows on its next request
         * @description Making a user an admin needs `CONSOLE_USERS`. Taking the admin role away is free on every plan, so a downgraded tenant can still take it from a co-admin.
         */
        put: operations["changeRole"];
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/users/{id}/block": {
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
        /** Block an active user. Their sessions and logins in progress end in the same step */
        post: operations["blockUser"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/users/{id}/unblock": {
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
        /** Let a blocked user log in again */
        post: operations["unblockUser"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/users/{id}/mfa-reset": {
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
        /** Remove every TOTP, passkey and recovery code of a user who lost them, so the next login enrolls again. Their sessions and logins in progress end in the same step */
        post: operations["resetMfa"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/users/{id}": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        /** The card of a user: who they are, the Service Providers they are assigned to and the newest records of the journal about them */
        get: operations["getUser"];
        put?: never;
        post?: never;
        /** Erase a user with their data and sessions. The ID is never given out again */
        delete: operations["eraseUser"];
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/users/{id}/sessions": {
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
        /** End every session of a user and their logins in progress. An admin who names themselves keeps the session of the request */
        delete: operations["endUserSessions"];
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/entitlements": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** What the plan of the tenant gives in effect, with the grants and limits of the operator applied, and how much of each limit is taken. A plan change reaches it within 30 seconds */
        get: operations["getEntitlements"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/overview": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** What an admin sees first: what needs them, how many users, groups and services the tenant has, and the last changes of the organisation without the routine */
        get: operations["getOverview"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/policy": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** The login and session policy of the tenant. MFA for `TENANT_ADMIN` is always on, so the policy has no switch for it */
        get: operations["getPolicy"];
        /** Replace the policy read with the `ETag` sent back in `If-Match`. A policy saved meanwhile by someone else gets 412, so the client reads it again. A tighter timeout reaches the sessions already open on their next request */
        put: operations["savePolicy"];
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/policy/reset": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        get?: never;
        put?: never;
        /** Replace the policy read with the `ETag` sent back in `If-Match` with the defaults of a new tenant, on every plan. A policy saved meanwhile by someone else gets 412 */
        post: operations["resetPolicy"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/sessions": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        get?: never;
        put?: never;
        post?: never;
        /** End every session of the tenant, the one of the request too */
        delete: operations["endAllSessions"];
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/service-providers": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** The Service Providers of the tenant, by name */
        get: operations["listServiceProviders"];
        put?: never;
        /** Register a Service Provider from its metadata file. The file name of the upload is never read. The SP starts with the default settings and nobody assigned */
        post: operations["registerServiceProvider"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/service-providers/{id}": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        /** A Service Provider with what its metadata said and its settings */
        get: operations["getServiceProvider"];
        put?: never;
        post?: never;
        /** Remove a Service Provider with every assignment to it. Its users can no longer log in to it */
        delete: operations["removeServiceProvider"];
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/service-providers/{id}/settings": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        get?: never;
        /** Replace the settings read with the `ETag` sent back in `If-Match`. Settings saved meanwhile by someone else get 412, so the client reads them again */
        put: operations["saveServiceProviderSettings"];
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/service-providers/{id}/users": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        /** The users assigned to a Service Provider themselves, 100 at a time and by ID. Who gets in through a group is not among them */
        get: operations["listAssignedUsers"];
        put?: never;
        /** Let the users log in to the Service Provider. A user assigned already stays so. A user the tenant does not have leaves everyone of the list unassigned */
        post: operations["assignUsers"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/service-providers/{id}/users/removal": {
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
        /** Stop the users from logging in to the Service Provider. A user who was not assigned changes nothing. A session already open at the SP is the SP's own and lasts as it decides */
        post: operations["unassignUsers"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/groups": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** The groups of users of the tenant, by name, each with the number of its members */
        get: operations["listGroups"];
        put?: never;
        /** Create a group. It opens nothing until it has members and a Service Provider */
        post: operations["createGroup"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/groups/{id}": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        /** A group with the Service Providers its members get into */
        get: operations["getGroup"];
        /** Change the name and the description. No access changes with them */
        put: operations["changeGroup"];
        post?: never;
        /** Delete the group. Its members stay users of the tenant and lose what only the group gave them */
        delete: operations["deleteGroup"];
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/groups/{id}/members": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        /** The members of a group, 100 at a time and by ID */
        get: operations["listGroupMembers"];
        put?: never;
        /** Add users to the group, which lets them into its Service Providers. A member already stays one. A user the tenant does not have leaves everyone of the list out */
        post: operations["addGroupMembers"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/groups/{id}/members/removal": {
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
        /** Take users out of the group. Who was no member changes nothing */
        post: operations["removeGroupMembers"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/service-providers/{id}/groups": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        /** The groups whose members get into a Service Provider */
        get: operations["listAssignedGroups"];
        put?: never;
        /** Let every member of the groups log in to the Service Provider, those who join later too. A group the tenant does not have leaves every group of the list out */
        post: operations["assignGroups"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/service-providers/{id}/groups/removal": {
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
        /** Stop the groups from opening the Service Provider. A user assigned directly or through another group still gets in */
        post: operations["unassignGroups"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/service-providers/{id}/provisioning": {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        /** The connection over which the IdP keeps the accounts of users in the service, and how far it is */
        get: operations["getProvisioning"];
        /** Set the SCIM 2.0 address of the service and the token it takes. Both are tried in the background. Another address stops the sync and forgets the accounts, so the admin turns it on again */
        put: operations["connectProvisioning"];
        post?: never;
        /** Remove the connection. The accounts stay in the service as they are, and the IdP forgets them */
        delete: operations["removeProvisioning"];
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/service-providers/{id}/provisioning/check": {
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
        /** Try the address and the token once more, in the background */
        post: operations["checkProvisioning"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/service-providers/{id}/provisioning/activation": {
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
        /** Turn the sync on. From here on everybody with access to the service has an account in it */
        post: operations["activateProvisioning"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/service-providers/{id}/provisioning/pause": {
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
        /** Turn the sync off. The accounts stay in the service as they are, also those of users who leave meanwhile */
        post: operations["pauseProvisioning"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/service-providers/{id}/provisioning/sync": {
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
        /** Send every account again */
        post: operations["syncProvisioning"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/directory": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** The tokens the directory of the tenant calls the SCIM API with, and how many users and groups it manages */
        get: operations["getDirectory"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/directory/tokens": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        get?: never;
        put?: never;
        /** Create a token for the directory. The answer alone holds its value */
        post: operations["createDirectoryToken"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/directory/tokens/{id}": {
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
        /** Revoke a token. A directory that calls with it is refused at once */
        delete: operations["revokeDirectoryToken"];
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/directory/disconnection": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        get?: never;
        put?: never;
        /** Leave the directory. Every token ends, and users and groups are free to change again. Whom the directory blocked stays blocked, and an admin may bring them back */
        post: operations["disconnectDirectory"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/user-imports": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** The latest import of users from a file, with what it would do or did */
        get: operations["getLatestUserImport"];
        put?: never;
        /** Upload a file of users. It is checked in the background and changes nobody until an admin confirms it. The file name of the upload is never read */
        post: operations["uploadUserImport"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/user-imports/{id}/confirmation": {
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
        /** Apply an import that was checked. Up to 100 rows are applied every 10 seconds in the background. New users with an email are invited by mail, those without one wait for an activation link */
        post: operations["startUserImport"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/user-imports/{id}/cancellation": {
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
        /** End an import. What it did before stays */
        post: operations["cancelUserImport"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/signing-keys": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** The keys the tenant signs SAML Responses with, as its metadata publishes them: the active one first, and during a rotation the next one */
        get: operations["listSigningKeys"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/signing-keys/rotation": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        get?: never;
        put?: never;
        /** Create the next key and publish it in metadata beside the active one. It signs nothing until the rotation completes, so the Service Providers have time to read it */
        post: operations["startKeyRotation"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/signing-keys/rotation/completion": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        get?: never;
        put?: never;
        /** Delete the active key and let the next one sign. A Service Provider that has not read the next key fails every login until it does */
        post: operations["completeKeyRotation"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/admin/audit": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** The journal of the tenant, the newest record first, with the IP and the details. A record whose actor was erased keeps the fact and loses the IP and the details. The next page starts from `next`. Reading it shows the logins of users, so the journal keeps that an admin did, once an hour */
        get: operations["readAuditJournal"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
}
export type webhooks = Record<string, never>;
export interface components {
    schemas: {
        /** @enum {string} */
        Role: "TENANT_ADMIN" | "USER";
        /** @description Names an email, a username or both. A `TENANT_ADMIN` needs an email */
        InvitationRequest: {
            email?: string | null;
            username?: components["schemas"]["Username"];
            /** @description 1 to 200 characters after trimming */
            name?: string | null;
            role: components["schemas"]["Role"];
            /** @description Groups the user is in from the start. Needs `GROUPS` */
            groupIds?: string[] | null;
        };
        /** @description 1 to 64 of the letters A to Z, digits, `.`, `_` and `-` after trimming, the first a letter or a digit. Unique in the tenant whatever its case, and full-width characters count as the plain ones */
        Username: string | null;
        /** @description Null takes the username away from a user who has an email */
        UsernameRequest: {
            username: components["schemas"]["Username"];
        };
        ActivationLinksRequest: {
            userIds: string[];
        };
        AccessLinks: {
            links: components["schemas"]["AccessLink"][];
        };
        AccessLink: {
            /** Format: uuid */
            userId: string;
            username: string;
            name: string | null;
            /** @description Opens the account to whoever holds it, so it belongs into the fragment of a link and never into a log */
            token: string;
            /** Format: date-time */
            expiresAt: string;
        };
        RoleChangeRequest: {
            role: components["schemas"]["Role"];
        };
        UserSearchRequest: {
            /** @description The email or the username */
            login: string;
        };
        UserSearch: {
            users: components["schemas"]["FoundUser"][];
        };
        FoundUser: {
            /** Format: uuid */
            id: string;
            role: components["schemas"]["Role"];
            status: components["schemas"]["UserStatus"];
        };
        /** @enum {string} */
        UserStatus: "INVITED" | "ACTIVE" | "BLOCKED";
        /** @enum {string} */
        ActivationLinkState: "MISSING" | "LIVE";
        /** @description The user has an email, a username or both */
        UserCard: {
            /** Format: uuid */
            id: string;
            email: string | null;
            username: string | null;
            /** @description Whether the email came to an account that began without one. Only such an email can be removed */
            emailAdded: boolean;
            /**
             * Format: date-time
             * @description Until when the link works that an admin issued last for a user without an email. Null without one that works
             */
            linkUntil: string | null;
            name: string | null;
            role: components["schemas"]["Role"];
            status: components["schemas"]["UserStatus"];
            /** @description The Service Providers the user gets into, by name */
            serviceProviders: components["schemas"]["ReachedServiceProvider"][];
            groups: components["schemas"]["GroupOfUser"][];
            /** @description What the directory of the tenant says of a user it manages, null for anybody else. An admin cannot unblock an `INACTIVE` one */
            directory: ("ACTIVE" | "INACTIVE") | null;
            /** @description The newest records of the journal whose target is the user, the newest first. The IP and the details stay out */
            events: components["schemas"]["UserEvent"][];
        };
        AssignedServiceProvider: {
            /** Format: uuid */
            id: string;
            entityId: string;
            name: string;
        };
        UserEvent: {
            /** Format: uuid */
            id: string;
            /** Format: date-time */
            occurredAt: string;
            action: components["schemas"]["AuditAction"];
            /** @enum {string} */
            actorType: "USER" | "PRODUCT" | "DIRECTORY" | "SYSTEM" | "ANONYMOUS";
            /**
             * Format: uuid
             * @description The user, product or directory token that acted, null for `SYSTEM` and `ANONYMOUS`
             */
            actorId: string | null;
            /** @description The email or else the username of the user, or the name of the product or directory token that acted. Null for `SYSTEM`, `ANONYMOUS` and whoever is gone */
            actorName: string | null;
        };
        Policy: {
            /** @description Whether the `USER` role logs in with a second factor. An admin always does */
            mfaForUsers: boolean;
            /** @description Whether every role logs in with a passkey */
            passkeyRequired: boolean;
            /** Format: int64 */
            sessionIdleSeconds: number;
            /**
             * Format: int64
             * @description At least `sessionIdleSeconds`
             */
            sessionAbsoluteSeconds: number;
        };
        InvitedUser: {
            /** Format: uuid */
            id: string;
        };
        Created: {
            /** Format: uuid */
            id: string;
        };
        ServiceProviderUpload: {
            name: string;
            /**
             * Format: binary
             * @description The metadata file of the SP, at most 128 KiB. Only its content is read
             */
            metadata: string;
        };
        ServiceProviderList: {
            serviceProviders: components["schemas"]["ServiceProviderSummary"][];
        };
        UserImportUpload: {
            /**
             * Format: binary
             * @description CSV in UTF-8, at most 2 MiB and 10,000 rows. The header names the columns: `email`, `username` or both, and if wanted `name` and `groups`, which holds names separated by `;`. Each row has an email, a username or both
             */
            file: string;
        };
        ProvisioningConnection: {
            /** @description Where the service takes SCIM 2.0 calls, such as `https://api.example.com/scim/v2` */
            url: string;
            /** @description The bearer token of the service. No answer ever holds it */
            token: string;
        };
        Provisioning: {
            /**
             * @description Who says where the accounts go. `ADMIN` gives an address and a token, `PRODUCT` is one of our products, which is turned on without either, and `NONE` a product that takes no accounts, at least now
             * @enum {string}
             */
            address: "ADMIN" | "PRODUCT" | "NONE";
            connection: components["schemas"]["ProvisioningState"] | null;
            /** @description How many users have access to the service and are not blocked, so they have an account in it while the sync is on */
            people: number;
        };
        ProvisioningState: {
            /** @description Null for a product until its first sync */
            url: string | null;
            enabled: boolean;
            /**
             * Format: date-time
             * @description When the service answered to this address and token. Null together with `problem` while they are being tried
             */
            checkedAt: string | null;
            /**
             * @description Why the last call of the service failed. `UNREACHABLE` for no connection or no answer in time, `TLS` for a certificate that does not hold, `NOT_ALLOWED` for an address in a private network, `UNAUTHORIZED` for the token, `NOT_FOUND` for the path, `THROTTLED` and `SERVER_ERROR` as the service says, `NOT_SCIM` for an answer that is none of SCIM, `REFUSED` when it refuses one account after another
             * @enum {string|null}
             */
            problem: "UNREACHABLE" | "TLS" | "NOT_ALLOWED" | "UNAUTHORIZED" | "NOT_FOUND" | "THROTTLED" | "SERVER_ERROR" | "NOT_SCIM" | "REFUSED" | "CONFLICT" | "NO_EMAIL" | "NOT_DELETED" | null;
            /** Format: date-time */
            problemSince: string | null;
            /**
             * Format: date-time
             * @description When everything was last as wanted
             */
            syncedAt: string | null;
            /** @description A sync runs or waits for its next try */
            working: boolean;
            /** @description The active accounts the IdP keeps in the service */
            accounts: number;
            problemCount: number;
            /** @description The first 100 accounts that are not as wanted, those of users without an email last */
            problems: components["schemas"]["AccountProblem"][];
        };
        AccountProblem: {
            /**
             * Format: uuid
             * @description The user may be erased since
             */
            userId: string;
            /**
             * @description As for the connection. `REFUSED` when the service takes this account not, `CONFLICT` when the address belongs to an account that cannot be taken over, `NO_EMAIL` when the user has none, which the service knows people by, `NOT_DELETED` when the service only deactivated the account of an erased user
             * @enum {string}
             */
            problem: "UNREACHABLE" | "TLS" | "NOT_ALLOWED" | "UNAUTHORIZED" | "NOT_FOUND" | "THROTTLED" | "SERVER_ERROR" | "NOT_SCIM" | "REFUSED" | "CONFLICT" | "NO_EMAIL" | "NOT_DELETED";
        };
        LatestUserImport: {
            latest: components["schemas"]["UserImport"] | null;
        };
        UserImport: {
            /** Format: uuid */
            id: string;
            /**
             * @description `CHECKING` before anybody can see what it would do, `READY` while it waits for an admin for a day, `APPLYING`, then `DONE`. `REFUSED` for a file nobody can read, `CANCELLED` when it ended early
             * @enum {string}
             */
            status: "CHECKING" | "READY" | "APPLYING" | "DONE" | "REFUSED" | "CANCELLED";
            /**
             * @description Why the file was refused, or why the import ended without an admin: `UNAVAILABLE` when the tenant may not import any more, `EXPIRED` when nobody confirmed it in time
             * @enum {string|null}
             */
            reason: "ENCODING" | "QUOTES" | "HEADER" | "EMPTY" | "TOO_MANY_ROWS" | "UNAVAILABLE" | "EXPIRED" | null;
            /** Format: date-time */
            createdAt: string;
            /** @description Null until the file is checked, and for a refused one */
            report: components["schemas"]["UserImportReport"] | null;
        };
        /** @description What the import would do while it is `READY`, and what it did once it was started. One that ended before its start keeps what it would have done, and its `done` is 0: nobody was added or changed */
        UserImportReport: {
            rows: number;
            /** @description The rows applied or refused so far */
            done: number;
            newUsers: number;
            /** @description How many of the new users have no email, so no invitation is mailed to them. Those the user limit leaves out are not counted */
            newWithoutEmail: number;
            /** @description Rows about users the tenant has, who get the name, a username when they had none, and join the groups */
            knownUsers: number;
            /** @description Rows that change nothing */
            refused: number;
            /** @description How many of the new users the user limit leaves out. 0 once the import runs */
            overLimit: number;
            /** @description How many groups the import would create. 0 once it runs */
            newGroups: number;
            /** @description The first 100 of the groups to create */
            groupNames: string[];
            issueCount: number;
            /** @description The first 1,000 issues */
            issues: components["schemas"]["UserImportIssue"][];
        };
        UserImportIssue: {
            /** @description The row in a spreadsheet, the header being the first */
            row: number;
            /**
             * @description Why the row changes nothing. With `MANAGED_GROUP` and `GROUP_LIMIT` only the group is left out and the rest of the row counts. `REPEATED` when a row above names the same login or the same user, `LOGIN_CONFLICT` when the email and the username are not those of one user, or the row brings an email for a user who has none
             * @enum {string}
             */
            problem: "COLUMNS" | "EMAIL" | "USERNAME" | "NAME" | "GROUPS" | "REPEATED" | "LOGIN_CONFLICT" | "MANAGED_USER" | "USER_LIMIT" | "MANAGED_GROUP" | "GROUP_LIMIT";
            group: string | null;
        };
        DirectoryToken: {
            /** Format: uuid */
            id: string;
            name: string;
            /** Format: date-time */
            createdAt: string;
            /** Format: date-time */
            expiresAt: string;
            /**
             * Format: date-time
             * @description Noted once in some minutes, null before the first call
             */
            lastUsedAt: string | null;
        };
        Directory: {
            /** @description Those not revoked, the newest first, those that ran out among them */
            tokens: components["schemas"]["DirectoryToken"][];
            /** @description How many users the directory manages */
            users: number;
            /** @description How many groups the directory manages */
            groups: number;
        };
        DirectoryTokenRequest: {
            /** @description 1 to 100 characters after trimming */
            name: string;
            days: number;
        };
        CreatedDirectoryToken: {
            /** Format: uuid */
            id: string;
            token: string;
            /** Format: date-time */
            expiresAt: string;
        };
        GroupRequest: {
            /** @description 1 to 200 characters after trimming, unique in the tenant whatever its case */
            name: string;
            /** @description At most 500 characters */
            description?: string | null;
        };
        GroupList: {
            groupIds: string[];
        };
        GroupSummary: {
            /** Format: uuid */
            id: string;
            name: string;
            description: string | null;
            members: number;
            /** @description Whether the directory of the tenant decides the name and the members */
            managed: boolean;
        };
        Groups: {
            groups: components["schemas"]["GroupSummary"][];
        };
        Group: {
            /** Format: uuid */
            id: string;
            name: string;
            description: string | null;
            members: number;
            /** @description Whether the directory of the tenant decides the name and the members */
            managed: boolean;
            serviceProviders: components["schemas"]["AssignedServiceProvider"][];
        };
        GroupMembers: {
            users: components["schemas"]["ListedUser"][];
            /**
             * Format: uuid
             * @description Asks for the next page as `after`, null on the last
             */
            next: string | null;
        };
        ReachedServiceProvider: {
            /** Format: uuid */
            id: string;
            entityId: string;
            name: string;
            /** @description Whether the user is assigned themselves */
            direct: boolean;
            /** @description The names of the groups that let the user in */
            groups: string[];
            /** @description Whether the Service Provider knows its users by the email, so it refuses one without it */
            needsEmail: boolean;
        };
        GroupOfUser: {
            /** Format: uuid */
            id: string;
            name: string;
        };
        ServiceProviderSummary: {
            /** Format: uuid */
            id: string;
            entityId: string;
            name: string;
            /** @description Whether it belongs to a product of the platform, whose settings no admin changes and which no admin removes */
            product: boolean;
            /** @description False while the product is stopped or the tenant no longer holds it, so nobody signs in to it */
            enabled: boolean;
        };
        ServiceProvider: {
            /** Format: uuid */
            id: string;
            entityId: string;
            name: string;
            /** @description The HTTP-POST endpoints of the metadata, in the order of their index */
            acs: components["schemas"]["AcsEndpoint"][];
            /** @description Whether the SP signs its requests, so an unsigned one is refused */
            authnRequestsSigned: boolean;
            /** @description The certificates the requests of the SP are checked with */
            signingCertificates: components["schemas"]["Certificate"][];
            settings: components["schemas"]["SpSettings"];
            /** @description Whether it belongs to a product of the platform, whose settings no admin changes and which no admin removes */
            product: boolean;
            /** @description False while the product is stopped or the tenant no longer holds it, so nobody signs in to it */
            enabled: boolean;
        };
        AcsEndpoint: {
            index: number;
            url: string;
            isDefault: boolean;
        };
        Certificate: {
            /** @description SHA-256 of the DER certificate in uppercase hex pairs joined by colons */
            sha256Fingerprint: string;
            /** Format: date-time */
            notAfter: string;
        };
        SpSettings: {
            /**
             * @description A persistent NameID means nothing outside the SP. The email is sent only when an admin picks it
             * @enum {string}
             */
            nameIdFormat: "PERSISTENT" | "EMAIL";
            /** @enum {string} */
            signedPart: "ASSERTION" | "RESPONSE" | "BOTH";
            /**
             * @description RSA-PSS with SHA-256 unless the SP verifies nothing else. SHA-1 is never offered
             * @enum {string}
             */
            signatureAlgorithm: "RSA_PSS_SHA256" | "RSA_SHA256";
            /** @description The attributes the Response carries. None by default */
            attributes: ("EMAIL" | "DISPLAY_NAME" | "PHONE")[];
        };
        UserList: {
            userIds: string[];
        };
        AssignedUsers: {
            users: components["schemas"]["ListedUser"][];
            /**
             * Format: uuid
             * @description Asks for the next page as `after`, null on the last
             */
            next: string | null;
        };
        Users: {
            users: components["schemas"]["ListedUser"][];
            /**
             * Format: int32
             * @description Everybody the filters keep, on whatever page
             */
            total: number;
        };
        /** @description The user has an email, a username or both */
        ListedUser: {
            /** Format: uuid */
            id: string;
            email: string | null;
            username: string | null;
            name: string | null;
            role: components["schemas"]["Role"];
            status: components["schemas"]["UserStatus"];
        };
        SigningKeys: {
            keys: components["schemas"]["SigningKey"][];
        };
        SigningKey: {
            /** Format: uuid */
            id: string;
            /**
             * @description The active key signs, the next one is published until the rotation completes
             * @enum {string}
             */
            status: "ACTIVE" | "NEXT";
            /** @description SHA-256 of the DER certificate in uppercase hex pairs joined by colons */
            sha256Fingerprint: string;
            /** Format: date-time */
            notAfter: string;
            /** Format: date-time */
            createdAt: string;
        };
        /** @enum {string} */
        AuditTargetType: "USER" | "TENANT" | "SERVICE_PROVIDER" | "SIGNING_KEY" | "GROUP" | "DIRECTORY_TOKEN" | "USER_IMPORT";
        Overview: {
            users: {
                /** Format: int64 */
                INVITED: number;
                /** Format: int64 */
                ACTIVE: number;
                /** Format: int64 */
                BLOCKED: number;
            };
            /**
             * Format: int32
             * @description The invited users without an email who hold no link that works, and wait for an admin to hand them one
             */
            awaitingLink: number;
            /** Format: int32 */
            activeAdmins: number;
            /** Format: int32 */
            groups: number;
            /** Format: int32 */
            serviceProviders: number;
            /** @description Whether a service is open to any user or group */
            accessGiven: boolean;
            /** @description The tokens of the directory that end within 14 days or have ended, not revoked yet */
            expiringTokens: components["schemas"]["ExpiringToken"][];
            /** @description The services that refuse the accounts they are given now */
            failingServices: components["schemas"]["FailingService"][];
            /** @description Whether a rotation of the signing keys waits to be completed */
            rotationStarted: boolean;
            events: components["schemas"]["AuditEntry"][];
            /** @description The names of what the events point at, as in `AuditJournal` */
            names: {
                [key: string]: string;
            };
        };
        ExpiringToken: {
            /** Format: uuid */
            id: string;
            name: string;
            /** Format: date-time */
            expiresAt: string;
        };
        FailingService: {
            /** Format: uuid */
            id: string;
            name: string;
        };
        AuditJournal: {
            entries: components["schemas"]["AuditEntry"][];
            /** @description By ID, the email or else the username of each user and the name of each group, service, product and directory token that the records point at, in the target and in the `sp_id` and `group_id` of the details. What is gone has none */
            names: {
                [key: string]: string;
            };
            /** @description The query parameters of the next page, null on the last one */
            next: components["schemas"]["AuditCursor"] | null;
        };
        AuditCursor: {
            /** Format: date-time */
            before: string;
            /** Format: uuid */
            beforeId: string;
        };
        /** @enum {string} */
        JournalKind: "SIGN_INS" | "SIGN_IN_METHODS" | "USERS" | "GROUPS" | "SERVICES" | "DIRECTORY" | "ORGANISATION" | "REFUSALS";
        /** @enum {string} */
        AuditAction: "login.succeeded" | "login.failed" | "login.pressure" | "session.opened" | "session.logged_out" | "session.revoked" | "session.revoked_for_user" | "session.revoked_for_tenant" | "device.revoked" | "sp.login" | "sp.login_denied" | "sp.login_failed" | "user.password_set" | "user.password_reset_requested" | "user.password_reset_issued" | "user.password_reset" | "user.totp_enrolled" | "user.totp_removed" | "user.recovery_codes_issued" | "user.recovery_code_used" | "user.passkey_registered" | "user.passkey_removed" | "user.passkey_counter_regressed" | "user.device_code_issued" | "user.mfa_reset" | "user.notices_confirmed" | "account.credential_refused" | "recovery.token_refused" | "user.created" | "user.reinvited" | "user.invitation_issued" | "user.invitation_resent" | "user.invitation_accepted" | "user.email_change_requested" | "user.email_change_issued" | "user.email_changed" | "user.email_removed" | "user.profile_updated" | "user.role_changed" | "user.username_changed" | "user.blocked" | "user.unblocked" | "user.erased" | "users.listed" | "user_import.uploaded" | "user_import.started" | "user_import.finished" | "user_import.stopped" | "user_import.cancelled" | "group.created" | "group.changed" | "group.deleted" | "group.member_added" | "group.member_removed" | "sp.registered" | "sp.settings_changed" | "sp.removed" | "sp.product_changed" | "sp.product_disabled" | "sp.user_assigned" | "sp.user_unassigned" | "sp.group_assigned" | "sp.group_unassigned" | "provisioning.connected" | "provisioning.enabled" | "provisioning.paused" | "provisioning.removed" | "provisioning.sync_requested" | "provisioning.account_created" | "provisioning.account_linked" | "provisioning.account_activated" | "provisioning.account_deactivated" | "provisioning.account_deleted" | "saml.signing_key_created" | "saml.key_rotation_started" | "saml.key_rotation_completed" | "directory.token_created" | "directory.token_revoked" | "directory.disconnected" | "user.directory_managed" | "user.directory_changed" | "user.directory_released" | "policy.changed" | "tenant.kek_replaced" | "tenant.previous_kek_destroyed" | "access.denied" | "access.feature_required" | "access.reauthentication_required" | "access.csrf_rejected";
        AuditEntry: {
            /** Format: uuid */
            id: string;
            /** Format: date-time */
            occurredAt: string;
            action: components["schemas"]["AuditAction"];
            /** @enum {string} */
            actorType: "USER" | "PRODUCT" | "DIRECTORY" | "SYSTEM" | "ANONYMOUS";
            /**
             * Format: uuid
             * @description The user, product or directory token that acted, null for `SYSTEM` and `ANONYMOUS`
             */
            actorId: string | null;
            /** @description The email or else the username of the user, or the name of the product or directory token that acted. Null for `SYSTEM`, `ANONYMOUS` and whoever is gone */
            actorName: string | null;
            targetType: components["schemas"]["AuditTargetType"] | null;
            /** Format: uuid */
            targetId: string | null;
            /** @description The address of the actor, null when the record has none or the actor was erased */
            ip: string | null;
            /** @description What the page of a refused or failed login showed the user, null for every other record */
            reference: string | null;
            /** @description What the action changed, never personal data of anyone but the actor. Null once the actor was erased */
            details: {
                [key: string]: string;
            } | null;
        };
        FeatureRequired: {
            /** @enum {string} */
            error: "feature_required";
            feature: components["schemas"]["Feature"];
        };
        Entitlements: {
            /** @enum {string} */
            plan: "FREE" | "HUB";
            /** @description The features of the plan and those granted on top of it */
            features: components["schemas"]["Feature"][];
            limits: {
                /**
                 * Format: int64
                 * @description Invited and active users together, null when unlimited
                 */
                MAX_USERS: number | null;
            };
            usage: {
                /**
                 * Format: int64
                 * @description The invited and active users the tenant has, which may be over a limit lowered since
                 */
                MAX_USERS: number;
            };
            /** @description An https or mailto link to the sales team of the platform, null when none is configured */
            salesContact: string | null;
        };
        /**
         * @description A feature of a plan, or one granted on top of it
         * @enum {string}
         */
        Feature: "CONSOLE_USERS" | "CUSTOM_POLICY" | "CUSTOM_APPS" | "GROUPS" | "OUTBOUND_SCIM" | "DIRECTORY_IMPORT" | "CUSTOM_SUBDOMAIN";
        UserLimitReached: {
            /** @enum {string} */
            error: "user_limit_reached";
        };
        ReauthenticationRequired: {
            /** @enum {string} */
            error: "reauthentication_required";
        };
    };
    responses: {
        /** @description The request is malformed or names an unknown field */
        BadRequest: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
        /** @description The request has no live session of this tenant */
        NoSession: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
        /** @description The user of the session is not an admin, or the CSRF token is missing */
        Forbidden: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
        /** @description The user of the session is not an admin or the CSRF token is missing, with no body, or the login is too old, with `reauthentication_required` in the body */
        Refused: {
            headers: {
                [name: string]: unknown;
            };
            content: {
                "application/json": components["schemas"]["ReauthenticationRequired"];
            };
        };
        /** @description The user of the session is not an admin or the CSRF token is missing, with no body. Or the plan of the tenant lacks the feature, with `feature_required` in the body, or the login is too old, with `reauthentication_required` */
        PaidRefused: {
            headers: {
                [name: string]: unknown;
            };
            content: {
                "application/json": components["schemas"]["FeatureRequired"] | components["schemas"]["ReauthenticationRequired"];
            };
        };
        /** @description The tenant has no such user */
        UserNotFound: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
        /** @description The tenant has no such group */
        GroupNotFound: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
        /** @description The tenant has no such Service Provider */
        ServiceProviderNotFound: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
        /** @description The user is the last admin who can act, so the tenant would be left without one */
        LastAdmin: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
        /** @description The tenant already has as many invited and active users as its plan allows. Blocked users do not count, so blocking or erasing one makes room */
        UserLimit: {
            headers: {
                [name: string]: unknown;
            };
            content: {
                "application/json": components["schemas"]["UserLimitReached"];
            };
        };
        /** @description The request is over the size limit */
        TooLarge: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
        /** @description The client is older than the minimum version, so it has to reload */
        UpgradeRequired: {
            headers: {
                [name: string]: unknown;
            };
            content?: never;
        };
        /** @description Over a limit */
        TooManyRequests: {
            headers: {
                /** @description Seconds to wait */
                "Retry-After"?: number;
                [name: string]: unknown;
            };
            content?: never;
        };
    };
    parameters: {
        Id: string;
    };
    requestBodies: never;
    headers: {
        /** @description The version of the policy or of the settings of a Service Provider, to send back in `If-Match` */
        ETag: string;
    };
    pathItems: never;
}
export type $defs = Record<string, never>;
export interface operations {
    listUsers: {
        parameters: {
            query?: {
                limit?: number;
                /** @description How many users the pages before hold */
                offset?: number;
                role?: components["schemas"]["Role"];
                status?: components["schemas"]["UserStatus"];
                /** @description Only the members of the group */
                groupId?: string;
                /** @description Only who gets into the Service Provider, directly or through a group */
                serviceProviderId?: string;
                /** @description Only the invited without an email: with `MISSING` who holds no activation link that works, with `LIVE` who holds one, such as one that was lost and needs another */
                activationLink?: components["schemas"]["ActivationLinkState"];
            };
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description A page of users */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Users"];
                };
            };
            /** @description A limit or an offset out of range, or a malformed value */
            400: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            /** @description The tenant has no such group or no such Service Provider */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    inviteUser: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["InvitationRequest"];
            };
        };
        responses: {
            /** @description The user is created, and the mail is on its way to the email if there is one */
            201: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["InvitedUser"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["PaidRefused"];
            /** @description The tenant has no such group. Nobody is invited */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description With `user_limit_reached` the tenant has as many invited and active users as its plan allows. Without a body the directory of the tenant manages one of the groups. Nobody is invited */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["UserLimitReached"];
                };
            };
            413: components["responses"]["TooLarge"];
            /** @description The email, the username or the name is not valid, the tenant already has a user with one of the logins, there is no login at all, or an admin would have no email. The answer does not say which */
            422: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    searchUsers: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["UserSearchRequest"];
            };
        };
        responses: {
            /** @description The user with the login, or none */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["UserSearch"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            413: components["responses"]["TooLarge"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    issueActivationLinks: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["ActivationLinksRequest"];
            };
        };
        responses: {
            /** @description A link for each of the users */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["AccessLinks"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Refused"];
            /** @description The tenant lacks one of the users. Nobody gets a link */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            /** @description One of the users has an email or waits for no invitation. Nobody gets a link */
            422: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    issueResetLink: {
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
            /** @description The link */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["AccessLink"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Refused"];
            404: components["responses"]["UserNotFound"];
            413: components["responses"]["TooLarge"];
            /** @description The user has an email or is not active */
            422: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    changeUsername: {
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
                "application/json": components["schemas"]["UsernameRequest"];
            };
        };
        responses: {
            /** @description The user signs in with the username from now on, or has none */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["PaidRefused"];
            404: components["responses"]["UserNotFound"];
            /** @description The directory of the tenant manages the user */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            /** @description The username is not valid, the tenant already has a user with it, or it is the only login of the user and cannot go. The answer does not say which */
            422: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    removeUserEmail: {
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
            /** @description The user has no email and signs in with the username */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Refused"];
            404: components["responses"]["UserNotFound"];
            /** @description The directory of the tenant manages the user */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            /** @description The account began with its email or has none, the user has no username to sign in with, or is an admin */
            422: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    resendInvitation: {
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
            /** @description The mail is on its way */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["UserNotFound"];
            413: components["responses"]["TooLarge"];
            /** @description The user has already accepted an invitation, or has no email to mail it to */
            422: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    changeRole: {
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
                "application/json": components["schemas"]["RoleChangeRequest"];
            };
        };
        responses: {
            /** @description The user has the role */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["PaidRefused"];
            404: components["responses"]["UserNotFound"];
            413: components["responses"]["TooLarge"];
            422: components["responses"]["LastAdmin"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    blockUser: {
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
            /** @description The user is blocked */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["UserNotFound"];
            413: components["responses"]["TooLarge"];
            /** @description The user is not active, or is the last admin who can act */
            422: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    unblockUser: {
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
            /** @description The user is active */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["UserNotFound"];
            409: components["responses"]["UserLimit"];
            413: components["responses"]["TooLarge"];
            /** @description The user is not blocked */
            422: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    resetMfa: {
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
            /** @description The factors are gone */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Refused"];
            404: components["responses"]["UserNotFound"];
            413: components["responses"]["TooLarge"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    getUser: {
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
            /** @description The card */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["UserCard"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["UserNotFound"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    eraseUser: {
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
            /** @description The user is erased */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Refused"];
            404: components["responses"]["UserNotFound"];
            422: components["responses"]["LastAdmin"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    endUserSessions: {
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
            /** @description The sessions are ended */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["UserNotFound"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    getEntitlements: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The entitlements */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Entitlements"];
                };
            };
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    getOverview: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The overview */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Overview"];
                };
            };
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    getPolicy: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The policy, with its version in `ETag` */
            200: {
                headers: {
                    ETag: components["headers"]["ETag"];
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Policy"];
                };
            };
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    savePolicy: {
        parameters: {
            query?: never;
            header: {
                "If-Match": string;
            };
            path?: never;
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["Policy"];
            };
        };
        responses: {
            /** @description The policy is saved, with its new version in `ETag` */
            204: {
                headers: {
                    ETag: components["headers"]["ETag"];
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["PaidRefused"];
            /** @description The policy changed since the client read it, or `If-Match` names no version of it */
            412: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            /** @description A timeout is out of bounds. The idle one is from 300 to 3600 seconds, the absolute one from the idle one to 86400 seconds */
            422: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            /** @description The request has no `If-Match` */
            428: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            429: components["responses"]["TooManyRequests"];
        };
    };
    resetPolicy: {
        parameters: {
            query?: never;
            header: {
                "If-Match": string;
            };
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The policy is at the defaults, with its new version in `ETag`, or with the same one when it was there already */
            204: {
                headers: {
                    ETag: components["headers"]["ETag"];
                    [name: string]: unknown;
                };
                content?: never;
            };
            401: components["responses"]["NoSession"];
            403: components["responses"]["Refused"];
            /** @description The policy changed since the client read it, or `If-Match` names no version of it */
            412: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            /** @description The request has no `If-Match` */
            428: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            429: components["responses"]["TooManyRequests"];
        };
    };
    endAllSessions: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The sessions are ended */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    listServiceProviders: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The Service Providers */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["ServiceProviderList"];
                };
            };
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    registerServiceProvider: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody: {
            content: {
                "multipart/form-data": components["schemas"]["ServiceProviderUpload"];
            };
        };
        responses: {
            /** @description The Service Provider is registered */
            201: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Created"];
                };
            };
            /** @description The form has no name or no file */
            400: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            401: components["responses"]["NoSession"];
            403: components["responses"]["PaidRefused"];
            /** @description The tenant already has a Service Provider with this EntityID */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description The request is over 160 KiB */
            413: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description The body is not `multipart/form-data` */
            415: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description The name is empty or longer than 200 characters, or the file is over 128 KiB or is not valid SAML metadata of one Service Provider with https endpoints. The answer does not say which */
            422: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    getServiceProvider: {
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
            /** @description The Service Provider, with the version of its settings in `ETag` */
            200: {
                headers: {
                    ETag: components["headers"]["ETag"];
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["ServiceProvider"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["ServiceProviderNotFound"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    removeServiceProvider: {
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
            /** @description The Service Provider is removed */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Refused"];
            404: components["responses"]["ServiceProviderNotFound"];
            /** @description It belongs to a product, which only the platform changes */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    saveServiceProviderSettings: {
        parameters: {
            query?: never;
            header: {
                "If-Match": string;
            };
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["SpSettings"];
            };
        };
        responses: {
            /** @description The settings are saved, with their new version in `ETag` */
            204: {
                headers: {
                    ETag: components["headers"]["ETag"];
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["PaidRefused"];
            404: components["responses"]["ServiceProviderNotFound"];
            /** @description It belongs to a product, which only the platform changes */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description The settings changed since the client read them, or `If-Match` names no version of them */
            412: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            426: components["responses"]["UpgradeRequired"];
            /** @description The request has no `If-Match` */
            428: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            429: components["responses"]["TooManyRequests"];
        };
    };
    listAssignedUsers: {
        parameters: {
            query?: {
                /** @description The `next` of the page before */
                after?: string;
            };
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description A page of assigned users */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["AssignedUsers"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["ServiceProviderNotFound"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    assignUsers: {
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
                "application/json": components["schemas"]["UserList"];
            };
        };
        responses: {
            /** @description The users are assigned */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["PaidRefused"];
            /** @description The tenant has no such Service Provider or no such user */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    unassignUsers: {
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
                "application/json": components["schemas"]["UserList"];
            };
        };
        responses: {
            /** @description The users are no longer assigned */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["ServiceProviderNotFound"];
            413: components["responses"]["TooLarge"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    listGroups: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The groups */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Groups"];
                };
            };
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    createGroup: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["GroupRequest"];
            };
        };
        responses: {
            /** @description The group is created */
            201: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Created"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["PaidRefused"];
            /** @description The tenant already has a group with this name, whatever its case */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            /** @description The name or the description is not valid, or the tenant has 1,000 groups */
            422: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    getGroup: {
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
            /** @description The group. The `ETag` is the version a change sends back */
            200: {
                headers: {
                    ETag?: string;
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Group"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["GroupNotFound"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    changeGroup: {
        parameters: {
            query?: never;
            header: {
                "If-Match": string;
            };
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["GroupRequest"];
            };
        };
        responses: {
            /** @description The group is changed, and the `ETag` is its new version */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["PaidRefused"];
            404: components["responses"]["GroupNotFound"];
            /** @description The tenant already has a group with this name, whatever its case, or the directory manages this one */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description Someone changed the group since it was read */
            412: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            /** @description The name or the description is not valid */
            422: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            /** @description The request has no `If-Match` */
            428: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            429: components["responses"]["TooManyRequests"];
        };
    };
    deleteGroup: {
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
            /** @description The group is deleted */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Refused"];
            404: components["responses"]["GroupNotFound"];
            /** @description The directory of the tenant manages the group */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    listGroupMembers: {
        parameters: {
            query?: {
                /** @description The `next` of the page before */
                after?: string;
            };
            header?: never;
            path: {
                id: components["parameters"]["Id"];
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description A page of members */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["GroupMembers"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["GroupNotFound"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    addGroupMembers: {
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
                "application/json": components["schemas"]["UserList"];
            };
        };
        responses: {
            /** @description The users are members */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["PaidRefused"];
            /** @description The tenant has no such group or no such user */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description The directory of the tenant manages the group */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    removeGroupMembers: {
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
                "application/json": components["schemas"]["UserList"];
            };
        };
        responses: {
            /** @description The users are no members */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["GroupNotFound"];
            /** @description The directory of the tenant manages the group */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    listAssignedGroups: {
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
            /** @description The assigned groups */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Groups"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["ServiceProviderNotFound"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    assignGroups: {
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
                "application/json": components["schemas"]["GroupList"];
            };
        };
        responses: {
            /** @description The groups are assigned */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["PaidRefused"];
            /** @description The tenant has no such Service Provider or no such group */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    unassignGroups: {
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
                "application/json": components["schemas"]["GroupList"];
            };
        };
        responses: {
            /** @description The groups are no longer assigned */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["ServiceProviderNotFound"];
            413: components["responses"]["TooLarge"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    getProvisioning: {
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
            /** @description The connection, null without one */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Provisioning"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            404: components["responses"]["ServiceProviderNotFound"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    connectProvisioning: {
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
                "application/json": components["schemas"]["ProvisioningConnection"];
            };
        };
        responses: {
            /** @description The address is stored and will be tried */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["PaidRefused"];
            404: components["responses"]["ServiceProviderNotFound"];
            /** @description The Service Provider belongs to a product */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            /** @description The address is no `https` address with a public name on port 443, or the token holds spaces or is too long */
            422: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    removeProvisioning: {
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
            /** @description The connection is gone */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Refused"];
            /** @description The tenant has no such Service Provider, or it has no connection */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    checkProvisioning: {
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
            /** @description They will be tried */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["PaidRefused"];
            /** @description The tenant has no such Service Provider, or it has no connection */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description The Service Provider belongs to a product, which every sync tries */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    activateProvisioning: {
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
            /** @description The sync is on */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["PaidRefused"];
            /** @description The tenant has no such Service Provider, or it has no connection */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description The service did not answer to its token yet, or the product takes no accounts */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    pauseProvisioning: {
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
            /** @description The sync is off */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Refused"];
            /** @description The tenant has no such Service Provider, or it has no connection */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    syncProvisioning: {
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
            /** @description A full sync runs in the background */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["PaidRefused"];
            /** @description The tenant has no such Service Provider, or it has no connection */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description The sync is off */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    getDirectory: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The directory */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Directory"];
                };
            };
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    createDirectoryToken: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["DirectoryTokenRequest"];
            };
        };
        responses: {
            /** @description The token is created */
            201: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["CreatedDirectoryToken"];
                };
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["PaidRefused"];
            413: components["responses"]["TooLarge"];
            /** @description The name or the number of days is not valid, or the tenant has 5 tokens */
            422: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    revokeDirectoryToken: {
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
            /** @description The token is revoked */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            /** @description The tenant has no such token */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    disconnectDirectory: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The directory is disconnected */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            401: components["responses"]["NoSession"];
            403: components["responses"]["Refused"];
            413: components["responses"]["TooLarge"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    getLatestUserImport: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The import, null when the tenant had none in the last 30 days */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["LatestUserImport"];
                };
            };
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    uploadUserImport: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody: {
            content: {
                "multipart/form-data": components["schemas"]["UserImportUpload"];
            };
        };
        responses: {
            /** @description The file waits for its check */
            201: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Created"];
                };
            };
            /** @description The form has no file */
            400: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            401: components["responses"]["NoSession"];
            403: components["responses"]["PaidRefused"];
            /** @description Another import of the tenant did not end yet */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description The request is over 2 MiB and 16 KiB */
            413: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description The body is not `multipart/form-data` */
            415: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description The file is empty or over 2 MiB */
            422: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    startUserImport: {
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
            /** @description The import runs */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["PaidRefused"];
            /** @description The tenant has no such import */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description The import does not wait for a confirmation */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    cancelUserImport: {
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
            /** @description The import ended */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            400: components["responses"]["BadRequest"];
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            /** @description The tenant has no such import */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description The import ended before */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    listSigningKeys: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The keys */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["SigningKeys"];
                };
            };
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    startKeyRotation: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The next key is published */
            201: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Created"];
                };
            };
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            /** @description A rotation is in progress already */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    completeKeyRotation: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description The next key is the active one */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            401: components["responses"]["NoSession"];
            403: components["responses"]["Refused"];
            /** @description No rotation is in progress */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            413: components["responses"]["TooLarge"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
    readAuditJournal: {
        parameters: {
            query?: {
                limit?: number;
                /** @description The time of the last record already read. Comes only with `beforeId` */
                before?: string;
                /** @description The ID of the last record already read. Comes only with `before` */
                beforeId?: string;
                /** @description Only the records about one target. Comes only with `targetId` */
                targetType?: components["schemas"]["AuditTargetType"];
                /** @description Comes only with `targetType` */
                targetId?: string;
                /** @description Only what this user did and what was done to them */
                personId?: string;
                kind?: components["schemas"]["JournalKind"];
                /** @description Only the records from this time on */
                from?: string;
                /** @description Only the records before this time, which is later than `from` */
                until?: string;
                /** @description Only the record of the refused or failed login whose page showed this reference, such as `K7QM-3XRD` */
                reference?: string;
            };
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description A page of the journal */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["AuditJournal"];
                };
            };
            /** @description A limit out of range, a malformed value, one of `before` and `beforeId` or of `targetType` and `targetId` without the other, or a `from` that is not before `until` */
            400: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            401: components["responses"]["NoSession"];
            403: components["responses"]["Forbidden"];
            426: components["responses"]["UpgradeRequired"];
            429: components["responses"]["TooManyRequests"];
        };
    };
}

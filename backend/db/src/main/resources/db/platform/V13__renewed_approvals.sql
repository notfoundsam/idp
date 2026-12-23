-- An approval made before its operator's sessions last ended is void, and that operator approves again in its place.
GRANT UPDATE (approved_at) ON operator_change_approvals, tenant_request_approvals TO ops_runtime;

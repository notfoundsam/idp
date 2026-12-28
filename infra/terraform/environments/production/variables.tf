variable "region" {
  description = "AWS region of the environment."
  type        = string
}

variable "account_id" {
  description = "AWS account of the environment. The provider refuses any other."
  type        = string

  validation {
    condition     = can(regex("^[0-9]{12}$", var.account_id))
    error_message = "An AWS account ID has 12 digits."
  }
}

variable "domain" {
  description = "Domain of the product. Tenants live at <subdomain>.<domain>, and passkeys are bound to it, so it never changes."
  type        = string

  validation {
    condition     = can(regex("^([a-z0-9]([a-z0-9-]*[a-z0-9])?\\.)+[a-z]{2,}$", var.domain))
    error_message = "A lowercase DNS name such as idp.example.com."
  }
}

variable "vpc_cidr" {
  description = "Address range of the VPC, a /16."
  type        = string
  default     = "10.30.0.0/16"
}

variable "availability_zones" {
  description = "Number of availability zones."
  type        = number
  default     = 2
}

variable "infra_image_tag" {
  description = "Tag of the db-bootstrap, otel-collector and egress-proxy images, which a release builds from infra/ and pushes to ECR."
  type        = string
}

variable "db_instance_class" {
  description = "Class of the writer and of the reader of Aurora."
  type        = string
  default     = "db.r8g.large"
}

# Aurora PostgreSQL sets max_connections to LEAST(DBInstanceClassMemory / 9531392, 5000): at most 450 for the 4 GiB of
# db.t4g.medium and 1802 for the 16 GiB of db.r8g.large.
variable "db_connections_threshold" {
  description = "Connections of an instance above which its alarm warns, about 80% of max_connections of db_instance_class. Change both together."
  type        = number
  default     = 1400
}

variable "db_engine_version" {
  description = "Postgres of Aurora as major.minor, such as 18.7. Raising it upgrades the cluster, see \"Upgrading Postgres\" in infra/terraform/README.md."
  type        = string
}

variable "release" {
  description = "Tag of the images of app, worker, ops and migrator, which a release builds from backend/ and pushes to ECR."
  type        = string
}

variable "min_client_version" {
  description = "Oldest frontend that app accepts, MIN_CLIENT_VERSION. Empty accepts every one."
  type        = string
  default     = ""
}

variable "ops_client_cidrs" {
  description = "Address ranges of the VPN clients, the only ones that reach ops. Empty until the VPN exists."
  type        = list(string)
  default     = []
}

variable "ops_required_approvals" {
  description = "Distinct approvers who approve a tenant request, such as a new tenant or a plan change, or an operator change before it applies. The break-glass of the CLI acts only below this number plus one."
  type        = number
  default     = 3
}

variable "ops_max_approvers" {
  description = "The most operators who are approvers at once, invited ones included. At least ops_required_approvals + 1."
  type        = number
  default     = 5
}

variable "ops_approver_grant_cooldown" {
  description = "How long after an operator change made someone an approver the next one may join, such as P30D, so a colluding quorum cannot fill the set of approvers at once."
  type        = string
  default     = "P30D"
}

variable "ops_change_delay" {
  description = "How long after its last approval an operator change takes effect, such as PT24H, so any other operator can still veto it."
  type        = string
  default     = "PT24H"
}

variable "ops_operator_email_domains" {
  description = "Domains of the company's mailboxes. An operator's email must be in one of them, matched exactly, so an enrolment link never leaves the company."
  type        = list(string)
}

variable "sales_contact" {
  description = "Where the console sends a tenant admin who wants Hub, an https: or mailto: link. Empty offers none."
  type        = string
  default     = ""
}

variable "ops_security_alert_email" {
  description = "A mailbox outside the operators' control, such as a shared security inbox or a ticket system, that gets an alert of every scheduled, vetoed, applied or failed operator change or re-invite of a tenant admin and of every break-glass run. It need not be in ops_operator_email_domains."
  type        = string
}

variable "ops_working_hours" {
  description = "When operators submit and approve tenant requests and operator changes: the time zone of the operators, required, and the start, the exclusive end and the days, 10:00 to 15:00 from Monday to Friday unless set, such as { zone = \"Europe/Berlin\", start = \"09:00\", end = \"17:00\", days = \"MON-FRI\" }."
  type = object({
    zone  = string
    start = optional(string, "10:00")
    end   = optional(string, "15:00")
    days  = optional(string, "MON-FRI")
  })
}

variable "desired_counts" {
  description = "Tasks of app, worker and ops. Each one left out keeps the default of modules/app."
  type = object({
    app    = optional(number)
    worker = optional(number)
    ops    = optional(number)
  })
  default = {}
}

variable "valkey_node_type" {
  description = "Node type of ElastiCache."
  type        = string
  default     = "cache.m7g.large"
}

variable "signing_keys" {
  description = "Names of the keys the IdP signs its calls to our products with. The first signs, all are published."
  type        = list(string)
  default     = ["1"]
}

variable "credential_versions" {
  description = "Version of each generated credential: valkey_auth_token, throttle_ip_hmac_key and origin_header. Raising one replaces it."
  type        = map(number)
  default     = {}

  validation {
    condition     = alltrue([for name in keys(var.credential_versions) : contains(["valkey_auth_token", "throttle_ip_hmac_key", "origin_header"], name)])
    error_message = "Only valkey_auth_token, throttle_ip_hmac_key and origin_header have versions."
  }
}

variable "alarm_endpoints" {
  description = "Whom the alarms notify, as { protocol = \"email\" or \"https\", endpoint }. Each endpoint confirms its subscription."
  type = list(object({
    protocol = string
    endpoint = string
  }))
  default = []
}

variable "canary_enabled" {
  description = "Runs the canary and its alarm. Set it after the canary user and its secret exist and a release shipped the code, see docs/release.md."
  type        = bool
  default     = false
}

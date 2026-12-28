variable "name" {
  description = "Prefix of every name, such as idp-staging."
  type        = string
}

variable "platform_kek_policy" {
  description = "Key policy of the platform KEK, the output platform_kek_policy of modules/iam."
  type        = string

  validation {
    condition     = try(jsondecode(var.platform_kek_policy).Version == "2012-10-17" && length(jsondecode(var.platform_kek_policy).Statement) > 0, false)
    error_message = "A JSON policy of version 2012-10-17 with statements."
  }
}

variable "signing_key_policy" {
  description = "Key policy of the signing keys, the output signing_key_policy of modules/iam."
  type        = string

  validation {
    condition     = try(jsondecode(var.signing_key_policy).Version == "2012-10-17" && length(jsondecode(var.signing_key_policy).Statement) > 0, false)
    error_message = "A JSON policy of version 2012-10-17 with statements."
  }
}

variable "signing_keys" {
  description = "Names of the signing keys. The first signs, all are published. The rotation is in docs/security/crypto-inventory.md."
  type        = list(string)
  default     = ["1"]

  validation {
    condition     = length(var.signing_keys) > 0 && length(distinct(var.signing_keys)) == length(var.signing_keys) && alltrue([for name in var.signing_keys : can(regex("^[0-9]+$", name))])
    error_message = "At least one number, each once."
  }
}

variable "throttle_ip_hmac_key_version" {
  description = "Version of the generated HMAC key of Throttle. Raising it writes a new key, and the counters start over."
  type        = number
  default     = 1
}

variable "valkey_auth_token_version" {
  description = "Version of the generated AUTH token of Valkey. Raising it writes a new token, see infra/terraform/README.md."
  type        = number
  default     = 1
}

variable "origin_header_version" {
  description = "Version of the generated header that CloudFront sends the public ALB. Raising it writes a new value."
  type        = number
  default     = 1
}

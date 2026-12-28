variable "name" {
  description = "Prefix of every name, such as idp-staging."
  type        = string
}

variable "platform_kek_arn" {
  description = "The platform KEK from modules/keys: ops and the CLI encrypt with it, worker decrypts."
  type        = string

  validation {
    condition     = can(regex("^arn:aws[a-z-]*:kms:[a-z0-9-]+:[0-9]{12}:key/(mrk-)?[0-9a-f-]+$", var.platform_kek_arn))
    error_message = "The ARN of a KMS key, not of an alias."
  }
}

variable "signing_key_arns" {
  description = "The signing keys from modules/keys: worker signs with them, app reads the public ones."
  type        = list(string)

  validation {
    condition = length(var.signing_key_arns) > 0 && alltrue([
      for arn in var.signing_key_arns : can(regex("^arn:aws[a-z-]*:kms:[a-z0-9-]+:[0-9]{12}:key/(mrk-)?[0-9a-f-]+$", arn))
    ])
    error_message = "At least one ARN of a KMS key, not of an alias."
  }
}

variable "erasure_journal_bucket_arn" {
  description = "Bucket of the erasure journal from modules/erasure-journal: worker puts entries, the recovery task lists them."
  type        = string

  validation {
    condition     = can(regex("^arn:aws[a-z-]*:s3:::[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$", var.erasure_journal_bucket_arn))
    error_message = "The ARN of an S3 bucket."
  }
}

variable "mail" {
  description = "Identity of SES and the one sender from modules/mail: worker sends from it alone."
  type = object({
    identity_arn = string
    from         = string
  })

  validation {
    condition     = can(regex("^arn:aws[a-z-]*:ses:[a-z0-9-]+:[0-9]{12}:identity/[^*]+$", var.mail.identity_arn))
    error_message = "The ARN of one identity of SES."
  }
}

variable "database_resource_id" {
  description = "ID of the database from modules/data that the tasks log in to."
  type        = string

  validation {
    condition     = can(regex("^(db|cluster)-[A-Z0-9]+$", var.database_resource_id))
    error_message = "The resource ID of one instance or cluster, not its name or a wildcard."
  }
}

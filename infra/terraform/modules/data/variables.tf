variable "name" {
  description = "Prefix of every name, such as idp-staging."
  type        = string
}

variable "database_subnet_ids" {
  description = "Subnets of Aurora, in at least two availability zones."
  type        = list(string)
}

variable "availability_zones" {
  description = "Zones of the database subnets. The writer and the reader take the first two."
  type        = list(string)

  validation {
    condition     = length(distinct(var.availability_zones)) >= 2
    error_message = "Two zones, since the reader takes over when the zone of the writer is lost."
  }
}

variable "security_group_ids" {
  description = "Security groups from the network module, by workload. The module adds every rule of a connection to the database."
  type        = map(string)

  validation {
    condition = alltrue([
      for name in ["database", "db-bootstrap", "migrator", "app", "worker", "ops"] : contains(keys(var.security_group_ids), name)
    ])
    error_message = "Groups for database, db-bootstrap, migrator, app, worker and ops are needed."
  }
}

variable "db_bootstrap_image" {
  description = "Image built from infra/db-bootstrap, with its tag."
  type        = string
}

variable "engine_version" {
  description = "Version of Postgres as major.minor, such as 18.7. Aurora upgrades nothing on its own, see infra/terraform/README.md."
  type        = string

  validation {
    condition     = can(regex("^[0-9]+\\.[0-9]+$", var.engine_version))
    error_message = "A full minor version such as 18.7: a major version alone leaves the minor to Aurora."
  }
}

variable "instance_class" {
  description = "Class of the writer and of the reader, which has to carry the load of the writer after a failover."
  type        = string
  default     = "db.r8g.large"
}

variable "master_username" {
  description = "Master user of Aurora. Its password lives in a secret RDS manages, which only the bootstrap task reads and which RDS stops taking once that ran."
  type        = string
  default     = "idp_master"
}

variable "ca_cert_identifier" {
  description = "RDS CA of the server certificate. Direct clients trust the root of this CA alone."
  type        = string
  default     = "rds-ca-rsa2048-g1"

  validation {
    condition     = contains(["rds-ca-rsa2048-g1", "rds-ca-rsa4096-g1", "rds-ca-ecc384-g1"], var.ca_cert_identifier)
    error_message = "One of the RDS CAs rds-ca-rsa2048-g1, rds-ca-rsa4096-g1 or rds-ca-ecc384-g1."
  }
}

variable "deletion_protection" {
  description = "Protects the cluster from deletion."
  type        = bool
  default     = true
}

variable "log_retention_days" {
  description = "Days CloudWatch keeps the console lines of the bootstrap task and the refused logins."
  type        = number
  default     = 90
}

variable "log_tampering_actions" {
  description = "Calls of CloudWatch Logs that the execution role denies, the output log_tampering_actions of modules/telemetry."
  type        = list(string)
}

variable "name" {
  description = "Prefix of every name, such as idp-staging."
  type        = string
}

variable "host" {
  description = "Host of the synthetic tenant that the canary signs in to, set up as docs/release.md describes."
  type        = string

  validation {
    condition     = can(regex("^([a-z0-9]([a-z0-9-]*[a-z0-9])?\\.)+[a-z]{2,}$", var.host))
    error_message = "A lowercase DNS name such as release-smoke.idp.example.com."
  }
}

variable "enabled" {
  description = "Whether the schedule runs and the alarm exists. False until the canary user, its secret and the code of a release exist."
  type        = bool
}

variable "alarm_topic_arn" {
  description = "Topic that the alarm notifies, in the region of the environment, from modules/alarms."
  type        = string
}

variable "log_tampering_actions" {
  description = "Calls of CloudWatch Logs that the role of the function denies, the output log_tampering_actions of modules/telemetry."
  type        = list(string)

  validation {
    condition     = alltrue([for action in ["logs:Delete*", "logs:PutRetentionPolicy", "logs:Get*"] : contains(var.log_tampering_actions, action)])
    error_message = "The function reads, shortens and deletes no stored line."
  }
}

variable "log_retention_days" {
  description = "Days the log group of the function keeps a line, like the console of the tasks."
  type        = number
  default     = 90

  validation {
    condition     = contains([1, 3, 5, 7, 14, 30, 60, 90, 120, 150, 180, 365, 400, 545, 731, 1096, 1827, 2192, 2557, 2922, 3288, 3653], var.log_retention_days)
    error_message = "A retention that CloudWatch Logs offers, so that no line is kept for ever."
  }
}

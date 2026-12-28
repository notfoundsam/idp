variable "name" {
  description = "Prefix of every name, such as idp-staging."
  type        = string
}

variable "trail_bucket" {
  description = "Name of the bucket where CloudTrail delivers the management events of the account."
  type        = string
}

variable "trail_retention_days" {
  description = "Days the trail keeps an event, in its log group and its bucket."
  type        = number
  default     = 365

  validation {
    condition     = var.trail_retention_days >= 365
    error_message = "An investigation needs the actions of the last year."
  }
}

variable "metrics_namespace" {
  description = "CloudWatch namespace of the metrics idp.* of the services, from modules/telemetry."
  type        = string
}

variable "security_log_group" {
  description = "Log group of the lines of idp.security, from modules/telemetry. The refusals of Throttle are counted there."
  type        = string
}

variable "task_role_arns" {
  description = "Task role of each task from modules/iam. Only app, worker and recovery may decrypt with a KMS key."
  type        = map(string)

  validation {
    condition     = alltrue([for task in ["app", "worker", "recovery"] : contains(keys(var.task_role_arns), task)])
    error_message = "The roles of app, worker and recovery are needed."
  }

  validation {
    condition     = alltrue([for arn in values(var.task_role_arns) : can(regex("^arn:aws[a-z-]*:iam::[0-9]{12}:role/[A-Za-z0-9+=,.@_-]+$", arn))])
    error_message = "CloudTrail names a task by the ARN of its role without a path, so each value is one."
  }
}

variable "log_tampering_actions" {
  description = "Calls of CloudWatch Logs that read, change or delete stored lines, from modules/telemetry. The role of the trail denies them."
  type        = list(string)
}

variable "waf" {
  description = "Metric names of the web ACL of modules/edge and of its rate-based rules, whose blocks CloudWatch counts in us-east-1."
  type = object({
    web_acl = string
    rules   = list(string)
  })

  validation {
    condition     = length(var.waf.rules) > 0
    error_message = "The web ACL has rules that block."
  }
}

variable "cluster_name" {
  description = "ECS cluster of the services, with Container Insights, from modules/cluster."
  type        = string
}

variable "services" {
  description = "Name and desired count of each ECS service, from the modules that create them."
  type = map(object({
    name          = string
    desired_count = number
  }))

  validation {
    condition     = toset(keys(var.services)) == toset(["app", "worker", "ops", "otel-collector", "egress-proxy"])
    error_message = "The services are app, worker, ops, otel-collector and egress-proxy, and a service left out has no alarm."
  }
}

variable "alb_arn_suffixes" {
  description = "ARN suffixes of the public ALB and of the internal ALB of ops from modules/network, the dimension LoadBalancer."
  type = object({
    public = string
    ops    = string
  })
}

variable "target_group_arn_suffixes" {
  description = "ARN suffixes of the target groups of app and ops from modules/app, the dimension TargetGroup."
  type = object({
    app = string
    ops = string
  })
}

variable "database_cluster_identifier" {
  description = "Identifier of the Aurora cluster from modules/data, which reports its failovers."
  type        = string
}

variable "database_instance_identifiers" {
  description = "Identifiers of the writer and the reader from modules/data, the dimension DBInstanceIdentifier."
  type        = list(string)

  validation {
    condition     = length(var.database_instance_identifiers) >= 2 && alltrue([for identifier in var.database_instance_identifiers : startswith(identifier, "${var.name}-")])
    error_message = "The instances are a writer and a reader named after the environment, and one left out has no alarm."
  }
}

variable "database_connections_threshold" {
  description = "Connections of an instance above which the alarm fires, 80% of max_connections of the instance class."
  type        = number

  validation {
    condition     = var.database_connections_threshold > 0
    error_message = "A threshold of connections is above zero."
  }
}

variable "valkey_node_ids" {
  description = "Node ids of ElastiCache from modules/valkey, each the dimension CacheClusterId of its own metrics."
  type        = list(string)

  validation {
    condition     = length(var.valkey_node_ids) > 0
    error_message = "ElastiCache publishes its metrics per node, so a node left out has no alarm."
  }
}

variable "collector_certificate_end" {
  description = "End of the server certificate of the collector in seconds since the epoch, from modules/pki."
  type        = number
}

variable "notification_endpoints" {
  description = "Who the alarms notify: e-mail addresses or HTTPS URLs of the on-call engineers. Each one confirms its subscription."
  type = list(object({
    protocol = string
    endpoint = string
  }))
  default = []

  validation {
    condition = alltrue([
      for subscriber in var.notification_endpoints :
      (subscriber.protocol == "email" && can(regex("^[^@\\s]+@[^@\\s]+$", subscriber.endpoint))) ||
      (subscriber.protocol == "https" && startswith(subscriber.endpoint, "https://"))
    ])
    error_message = "An endpoint is an e-mail address or an HTTPS URL."
  }
}

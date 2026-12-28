variable "name" {
  description = "Prefix of every name, such as idp-staging."
  type        = string
}

variable "cluster_arn" {
  description = "ECS cluster of the proxy."
  type        = string
}

variable "namespace_id" {
  description = "Private DNS namespace where the proxy registers."
  type        = string
}

variable "namespace" {
  description = "Name of that namespace. The proxy answers at egress-proxy.<namespace>."
  type        = string
}

variable "public_subnet_ids" {
  description = "Subnets with a route to the internet."
  type        = list(string)
}

variable "security_group_ids" {
  description = "Security groups from the network module, by workload. The module adds the rules between worker, the proxy and the internet."
  type        = map(string)

  validation {
    condition     = alltrue([for name in ["egress-proxy", "worker"] : contains(keys(var.security_group_ids), name)])
    error_message = "Groups for egress-proxy and worker are needed."
  }
}

variable "image" {
  description = "Image built from infra/egress-proxy, with its tag."
  type        = string
}

variable "log_tampering_actions" {
  description = "Calls of CloudWatch Logs that read, change or delete stored lines, from modules/telemetry."
  type        = list(string)
}

variable "desired_count" {
  description = "Tasks of the proxy."
  type        = number
  default     = 2
}

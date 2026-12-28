output "url" {
  description = "EGRESS_PROXY of worker."
  value       = "http://${aws_service_discovery_service.this.name}.${var.namespace}:${local.port}"
}

output "service" {
  description = "Name and desired count of the ECS service of the proxy, for the alarms."
  value       = { name = aws_ecs_service.this.name, desired_count = aws_ecs_service.this.desired_count }
}

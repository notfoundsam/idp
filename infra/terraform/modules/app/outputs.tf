output "one_off_tasks" {
  description = "Task definition family and awsvpcConfiguration of each one-off run: migrator, its recovery run after a restore and the operator CLI. The latest revision of a family is that of the live release."
  value = {
    for name in ["migrator", "recovery", "cli"] : name => {
      task_definition = aws_ecs_task_definition.this[name].family
      network = {
        subnets        = var.private_subnet_ids
        securityGroups = [var.security_group_ids[local.security_group[name]]]
        assignPublicIp = "DISABLED"
      }
    }
  }
}

output "task_families" {
  description = "Task definition family of each task. A release registers a revision of each, so a one-off run takes the family, whose latest revision is that of the live release."
  value       = { for name, definition in aws_ecs_task_definition.this : name => definition.family }
}

output "services" {
  description = "Name of each ECS service."
  value       = { for name, service in aws_ecs_service.this : name => service.name }
}

output "desired_counts" {
  description = "Tasks that each ECS service should run."
  value       = { for name, service in aws_ecs_service.this : name => service.desired_count }
}

output "target_group_arn_suffixes" {
  description = "Target group of app and ops in the dimension TargetGroup of CloudWatch."
  value       = { for name, group in aws_lb_target_group.this : name => group.arn_suffix }
}

output "execution_role_arns" {
  description = "Execution role of each task, which pulls its image and reads its secrets."
  value       = { for name, role in aws_iam_role.execution : name => role.arn }
}

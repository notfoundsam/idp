# The availability of each tier, from the metrics of AWS. The thresholds are provisional like those of metrics.tf, until a load
# test on staging measures normal traffic.
locals {
  # The ALB counts the answers it makes itself apart from those of its targets, and a sum without responses has no value.
  alb_5xx_alarms = {
    for key, alarm in {
      "elb-5xx" = {
        metric      = "HTTPCode_ELB_5XX_Count"
        description = "The public ALB answered more than 10 requests with 5xx by itself in 5 minutes: app has no healthy target, or does not answer in time."
      }
      "target-5xx" = {
        metric      = "HTTPCode_Target_5XX_Count"
        description = "app answered more than 10 requests with 5xx in 5 minutes. The lines event=failure name the causes."
      }
      } : key => {
      description = alarm.description
      severity    = "critical"
      namespace   = "AWS/ApplicationELB"
      metric      = alarm.metric
      dimensions  = { LoadBalancer = var.alb_arn_suffixes.public }
      statistic   = "Sum"
      period      = 300
      periods     = 1
      threshold   = 10
      comparison  = "GreaterThanThreshold"
      missing     = "notBreaching"
    }
  }

  # A target group without targets reports nothing, so no value is no healthy target.
  healthy_target_alarms = {
    for service, alarm in {
      app = {
        severity     = "critical"
        loadbalancer = var.alb_arn_suffixes.public
        description  = "The public ALB has no healthy target of app, so nobody can log in."
      }
      ops = {
        severity     = "warning"
        loadbalancer = var.alb_arn_suffixes.ops
        description  = "The internal ALB has no healthy target of ops, so operators cannot work."
      }
      } : "${service}-no-healthy-target" => {
      description = alarm.description
      severity    = alarm.severity
      namespace   = "AWS/ApplicationELB"
      metric      = "HealthyHostCount"
      dimensions  = { TargetGroup = var.target_group_arn_suffixes[service], LoadBalancer = alarm.loadbalancer }
      statistic   = "Minimum"
      period      = 60
      periods     = 2
      threshold   = 1
      comparison  = "LessThanThreshold"
      missing     = "breaching"
    }
  }

  unhealthy_target_alarms = {
    "app-unhealthy-target" = {
      description = "A task of app fails the health check of the public ALB for 5 minutes."
      severity    = "warning"
      namespace   = "AWS/ApplicationELB"
      metric      = "UnHealthyHostCount"
      dimensions  = { TargetGroup = var.target_group_arn_suffixes.app, LoadBalancer = var.alb_arn_suffixes.public }
      statistic   = "Maximum"
      period      = 60
      periods     = 5
      threshold   = 0
      comparison  = "GreaterThanThreshold"
      missing     = "notBreaching"
    }
  }

  # app and ops have a load balancer that counts their healthy tasks, the other services are counted by Container Insights.
  unbalanced_services = ["otel-collector", "pgbouncer", "worker"]

  no_task_alarms = {
    for service in local.unbalanced_services : "${service}-no-task" => {
      description = "No task of ${service} runs."
      severity    = "critical"
      namespace   = "ECS/ContainerInsights"
      metric      = "RunningTaskCount"
      dimensions  = { ClusterName = var.cluster_name, ServiceName = var.services[service].name }
      statistic   = "Minimum"
      period      = 60
      periods     = 3
      threshold   = 1
      comparison  = "LessThanThreshold"
      missing     = "breaching"
    }
  }

  # No value is left to the alarm on no task.
  below_desired_alarms = {
    for service in local.unbalanced_services : "${service}-below-desired" => {
      description = "Fewer tasks of ${service} run than the ${var.services[service].desired_count} it should have, for 5 minutes. The events of the ECS service name the cause."
      severity    = "warning"
      namespace   = "ECS/ContainerInsights"
      metric      = "RunningTaskCount"
      dimensions  = { ClusterName = var.cluster_name, ServiceName = var.services[service].name }
      statistic   = "Minimum"
      period      = 60
      periods     = 5
      threshold   = var.services[service].desired_count
      comparison  = "LessThanThreshold"
      missing     = "notBreaching"
    }
  }

  cpu_alarms = {
    for key, service in var.services : "${key}-cpu" => {
      description = "The tasks of ${key} use more than 80% of their CPU for 15 minutes."
      severity    = "warning"
      namespace   = "AWS/ECS"
      metric      = "CPUUtilization"
      dimensions  = { ClusterName = var.cluster_name, ServiceName = service.name }
      statistic   = "Average"
      period      = 300
      periods     = 3
      threshold   = 80
      comparison  = "GreaterThanThreshold"
      missing     = "notBreaching"
    }
  }

  availability_alarms = merge(
    local.alb_5xx_alarms,
    local.healthy_target_alarms,
    local.unhealthy_target_alarms,
    local.no_task_alarms,
    local.below_desired_alarms,
    local.cpu_alarms,
  )
}

resource "aws_cloudwatch_metric_alarm" "availability" {
  for_each = local.availability_alarms

  alarm_name          = "${var.name}-${each.key}"
  alarm_description   = each.value.description
  namespace           = each.value.namespace
  metric_name         = each.value.metric
  dimensions          = each.value.dimensions
  statistic           = each.value.statistic
  period              = each.value.period
  evaluation_periods  = each.value.periods
  datapoints_to_alarm = each.value.periods
  comparison_operator = each.value.comparison
  threshold           = each.value.threshold
  treat_missing_data  = each.value.missing
  alarm_actions       = [aws_sns_topic.alarms.arn]
  ok_actions          = [aws_sns_topic.alarms.arn]

  tags = {
    Severity = each.value.severity
  }
}

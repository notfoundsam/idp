# What AWS itself reports, beside the alarms on its metrics.
resource "aws_db_event_subscription" "database" {
  for_each = {
    cluster  = { ids = [var.database_cluster_identifier], categories = ["failover", "failure", "maintenance"] }
    instance = { ids = var.database_instance_identifiers, categories = ["availability", "failure", "low storage", "maintenance"] }
  }

  name             = "${var.name}-database-${each.key}"
  sns_topic        = aws_sns_topic.alarms.arn
  source_type      = "db-${each.key}"
  source_ids       = each.value.ids
  event_categories = each.value.categories

  # RDS checks that it may publish when it creates the subscription.
  depends_on = [aws_sns_topic_policy.alarms]
}

resource "aws_cloudwatch_event_rule" "health" {
  name          = "${var.name}-health"
  description   = "Events of AWS Health for the account in ${local.region}."
  event_pattern = jsonencode({ source = ["aws.health"] })
}

resource "aws_cloudwatch_event_target" "health" {
  rule = aws_cloudwatch_event_rule.health.name
  arn  = aws_sns_topic.alarms.arn
}

# AWS Health reports global services, CloudFront and its WAF among them, in us-east-1.
resource "aws_cloudwatch_event_rule" "health_us_east_1" {
  provider = aws.us_east_1

  name          = "${var.name}-health-global"
  description   = "Events of AWS Health for the account in us-east-1, those of global services included."
  event_pattern = jsonencode({ source = ["aws.health"] })
}

resource "aws_cloudwatch_event_target" "health_us_east_1" {
  provider = aws.us_east_1

  rule = aws_cloudwatch_event_rule.health_us_east_1.name
  arn  = aws_sns_topic.alarms_us_east_1.arn
}

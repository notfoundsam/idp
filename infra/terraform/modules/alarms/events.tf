# What AWS itself reports, beside the alarms on its metrics.
resource "aws_db_event_subscription" "database" {
  name             = "${var.name}-database"
  sns_topic        = aws_sns_topic.alarms.arn
  source_type      = "db-instance"
  source_ids       = [var.database_identifier]
  event_categories = ["failover", "failure", "low storage", "maintenance"]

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

# ElastiCache publishes to no encrypted topic, whatever the key policy grants, so its events have a topic of their own without a
# key. They name the replication group and its nodes, and nothing that it stores.
resource "aws_sns_topic" "valkey_events" {
  name = "${var.name}-valkey-events"
}

resource "aws_sns_topic_subscription" "valkey_events" {
  for_each = local.subscriptions

  topic_arn = aws_sns_topic.valkey_events.arn
  protocol  = each.value.protocol
  endpoint  = each.value.endpoint
}

data "aws_iam_policy_document" "valkey_events" {
  statement {
    sid       = "Account"
    effect    = "Allow"
    actions   = local.topic_owner_actions
    resources = [aws_sns_topic.valkey_events.arn]

    principals {
      type        = "AWS"
      identifiers = ["arn:${local.partition}:iam::${local.account}:root"]
    }
  }

  statement {
    sid       = "CacheEventsPublish"
    effect    = "Allow"
    actions   = ["sns:Publish"]
    resources = [aws_sns_topic.valkey_events.arn]

    principals {
      type        = "Service"
      identifiers = ["elasticache.amazonaws.com"]
    }

    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [local.account]
    }
  }
}

resource "aws_sns_topic_policy" "valkey_events" {
  arn    = aws_sns_topic.valkey_events.arn
  policy = data.aws_iam_policy_document.valkey_events.json
}

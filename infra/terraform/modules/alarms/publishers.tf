locals {
  # The calls of a service for a resource of this account alone.
  alarm_sources = {
    for key, region in local.regions : key => [
      { test = "StringEquals", variable = "aws:SourceAccount", values = [local.account] },
      { test = "ArnLike", variable = "aws:SourceArn", values = ["arn:${local.partition}:cloudwatch:${region}:${local.account}:alarm:*"] },
    ]
  }

  database_sources = [
    { test = "StringEquals", variable = "aws:SourceAccount", values = [local.account] },
    {
      test     = "ArnLike"
      variable = "aws:SourceArn"
      values = concat(
        ["arn:${local.partition}:rds:${local.region}:${local.account}:cluster:${var.database_cluster_identifier}"],
        [for identifier in var.database_instance_identifiers : "arn:${local.partition}:rds:${local.region}:${local.account}:db:${identifier}"],
      )
    },
  ]

  # Publishers to the topic of the region of the environment alone.
  home_publishers = {
    DatabaseEventsPublish = {
      service          = "events.rds.amazonaws.com"
      topic_conditions = local.database_sources
      key_conditions   = local.database_sources
    }
  }

  health_rule_arns = {
    home      = aws_cloudwatch_event_rule.health.arn
    us_east_1 = aws_cloudwatch_event_rule.health_us_east_1.arn
  }

  # Who publishes to the encrypted topic of each region, under which conditions of the topic and of its key. AWS supports no
  # condition on the source in the key policy for EventBridge, so there the topic policy alone names the rule.
  publishers = {
    for key, region in local.regions : key => merge(
      {
        AlarmsPublish = {
          service          = "cloudwatch.amazonaws.com"
          topic_conditions = local.alarm_sources[key]
          key_conditions   = local.alarm_sources[key]
        }
        HealthPublish = {
          service          = "events.amazonaws.com"
          topic_conditions = [{ test = "ArnEquals", variable = "aws:SourceArn", values = [local.health_rule_arns[key]] }]
          key_conditions   = []
        }
      },
      { for sid, publisher in local.home_publishers : sid => publisher if key == "home" },
    )
  }

  topic_arns = {
    home      = aws_sns_topic.alarms.arn
    us_east_1 = aws_sns_topic.alarms_us_east_1.arn
  }

  # What the default policy of a topic lets the account do, which a policy of our own replaces.
  topic_owner_actions = [
    "sns:AddPermission", "sns:DeleteTopic", "sns:GetTopicAttributes", "sns:ListSubscriptionsByTopic", "sns:Publish",
    "sns:RemovePermission", "sns:SetTopicAttributes", "sns:Subscribe",
  ]
}

# Without the statement of CloudWatch every alarm stops notifying, and no plan against a mocked provider would notice.
data "aws_iam_policy_document" "topic" {
  for_each = local.regions

  statement {
    sid       = "Account"
    effect    = "Allow"
    actions   = local.topic_owner_actions
    resources = [local.topic_arns[each.key]]

    principals {
      type        = "AWS"
      identifiers = ["arn:${local.partition}:iam::${local.account}:root"]
    }
  }

  dynamic "statement" {
    for_each = local.publishers[each.key]

    content {
      sid       = statement.key
      effect    = "Allow"
      actions   = ["sns:Publish"]
      resources = [local.topic_arns[each.key]]

      principals {
        type        = "Service"
        identifiers = [statement.value.service]
      }

      dynamic "condition" {
        for_each = statement.value.topic_conditions

        content {
          test     = condition.value.test
          variable = condition.value.variable
          values   = condition.value.values
        }
      }
    }
  }
}

resource "aws_sns_topic_policy" "alarms" {
  arn    = aws_sns_topic.alarms.arn
  policy = data.aws_iam_policy_document.topic["home"].json
}

resource "aws_sns_topic_policy" "alarms_us_east_1" {
  provider = aws.us_east_1

  arn    = aws_sns_topic.alarms_us_east_1.arn
  policy = data.aws_iam_policy_document.topic["us_east_1"].json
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

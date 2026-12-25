locals {
  # The calls of a service for a resource of this account alone.
  own_sources = {
    for key, arn in merge(
      { for key, region in local.regions : key => "arn:${local.partition}:cloudwatch:${region}:${local.account}:alarm:*" },
      { database = "arn:${local.partition}:rds:${local.region}:${local.account}:db:${var.database_identifier}" },
      ) : key => [
      { test = "StringEquals", variable = "aws:SourceAccount", values = [local.account] },
      { test = "ArnLike", variable = "aws:SourceArn", values = [arn] },
    ]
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
          topic_conditions = local.own_sources[key]
          key_conditions   = local.own_sources[key]
        }
        HealthPublish = {
          service          = "events.amazonaws.com"
          topic_conditions = [{ test = "ArnEquals", variable = "aws:SourceArn", values = [local.health_rule_arns[key]] }]
          key_conditions   = []
        }
      },
      {
        for sid, publisher in {
          DatabaseEventsPublish = {
            service          = "events.rds.amazonaws.com"
            topic_conditions = local.own_sources.database
            key_conditions   = local.own_sources.database
          }
        } : sid => publisher if key == "home"
      },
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

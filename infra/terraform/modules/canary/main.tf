# Signs in to the synthetic tenant from outside every 5 minutes, through CloudFront, the WAF, the ALB and app, so that an outage
# that no metric shows still raises an alarm. The handler is infra/deploy/canary.mjs.

data "aws_caller_identity" "current" {}

data "aws_partition" "current" {}

data "aws_region" "current" {}

locals {
  function = "${var.name}-canary"
  account  = data.aws_caller_identity.current.account_id
  # A role names the group of its schedules, never one schedule, against a confused deputy.
  schedule_group = "arn:${data.aws_partition.current.partition}:scheduler:${data.aws_region.current.region}:${local.account}:schedule-group/default"
}

# A person writes the login of the canary user here, see docs/release.md, so its password never reaches the state.
resource "aws_secretsmanager_secret" "login" {
  name                    = "${var.name}/canary/login"
  description             = "Login, password and TOTP secret of the synthetic user that the canary signs in as"
  recovery_window_in_days = 7
}

resource "aws_cloudwatch_log_group" "this" {
  name                        = "/${var.name}/canary"
  retention_in_days           = var.log_retention_days
  deletion_protection_enabled = true
}

data "aws_iam_policy_document" "lambda" {
  statement {
    actions = ["sts:AssumeRole"]

    principals {
      type        = "Service"
      identifiers = ["lambda.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "function" {
  name               = local.function
  assume_role_policy = data.aws_iam_policy_document.lambda.json
}

data "aws_iam_policy_document" "function" {
  statement {
    sid       = "ReadLogin"
    effect    = "Allow"
    actions   = ["secretsmanager:GetSecretValue"]
    resources = [aws_secretsmanager_secret.login.arn]
  }

  statement {
    sid       = "AppendLogs"
    effect    = "Allow"
    actions   = ["logs:CreateLogStream", "logs:PutLogEvents"]
    resources = ["${aws_cloudwatch_log_group.this.arn}:*"]
  }

  # Lambda appends the lines with this role, and whatever is granted later reads, changes or deletes none of them.
  statement {
    sid       = "NoLogReadOrChange"
    effect    = "Deny"
    actions   = var.log_tampering_actions
    resources = ["*"]
  }
}

resource "aws_iam_role_policy" "function" {
  name   = "canary"
  role   = aws_iam_role.function.id
  policy = data.aws_iam_policy_document.function.json
}

# No VPC, so a run takes the way of a browser. Terraform creates the function with code that only throws, and a release ships the
# real one, which a later apply leaves in place.
resource "aws_lambda_function" "this" {
  function_name = local.function
  description   = "Signs in to the synthetic tenant as a browser and an SP do"
  role          = aws_iam_role.function.arn
  runtime       = "nodejs24.x"
  architectures = ["arm64"]
  handler       = "canary.handler"
  filename      = "${path.module}/placeholder.zip"
  # A run makes about 9 requests and may wait 31 s for the next TOTP window. It ends before the next one starts.
  timeout     = 150
  memory_size = 512

  environment {
    variables = {
      CANARY_HOST         = var.host
      CANARY_LOGIN_SECRET = aws_secretsmanager_secret.login.arn
    }
  }

  logging_config {
    log_format = "Text"
    log_group  = aws_cloudwatch_log_group.this.name
  }

  lifecycle {
    ignore_changes = [filename, source_code_hash]
  }

  depends_on = [aws_iam_role_policy.function]
}

# A run that failed is not repeated: it would overlap the next one and add to the delay of the account twice. A throttled event
# waits in the queue of Lambda, so it is dropped before the next one.
resource "aws_lambda_function_event_invoke_config" "this" {
  function_name                = aws_lambda_function.this.function_name
  maximum_retry_attempts       = 0
  maximum_event_age_in_seconds = 60
}

data "aws_iam_policy_document" "scheduler" {
  statement {
    actions = ["sts:AssumeRole"]

    principals {
      type        = "Service"
      identifiers = ["scheduler.amazonaws.com"]
    }

    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [local.account]
    }

    condition {
      test     = "ArnEquals"
      variable = "aws:SourceArn"
      values   = [local.schedule_group]
    }
  }
}

resource "aws_iam_role" "schedule" {
  name               = "${local.function}-schedule"
  assume_role_policy = data.aws_iam_policy_document.scheduler.json
}

data "aws_iam_policy_document" "schedule" {
  statement {
    sid       = "Invoke"
    effect    = "Allow"
    actions   = ["lambda:InvokeFunction"]
    resources = [aws_lambda_function.this.arn]
  }
}

resource "aws_iam_role_policy" "schedule" {
  name   = "invoke"
  role   = aws_iam_role.schedule.id
  policy = data.aws_iam_policy_document.schedule.json
}

resource "aws_scheduler_schedule" "this" {
  name                = local.function
  description         = "Runs the canary"
  schedule_expression = "rate(5 minutes)"
  state               = var.enabled ? "ENABLED" : "DISABLED"

  flexible_time_window {
    mode = "OFF"
  }

  target {
    arn      = aws_lambda_function.this.arn
    role_arn = aws_iam_role.schedule.arn

    retry_policy {
      maximum_retry_attempts       = 0
      maximum_event_age_in_seconds = 60
    }
  }

  depends_on = [aws_iam_role_policy.schedule]
}

# Two failures in three periods, so that one lost request wakes nobody and the jitter of the schedule leaves no empty period. No
# run at all breaches as well. Out of release_alarms: a release is what ships the code of the function.
resource "aws_cloudwatch_metric_alarm" "this" {
  count = var.enabled ? 1 : 0

  alarm_name          = local.function
  alarm_description   = "The canary failed to sign in to the synthetic tenant, or did not run, in 2 of the last 3 periods of 5 minutes. The log group ${aws_cloudwatch_log_group.this.name} names the step that failed."
  comparison_operator = "GreaterThanThreshold"
  threshold           = 0
  evaluation_periods  = 3
  datapoints_to_alarm = 2
  treat_missing_data  = "breaching"
  alarm_actions       = [var.alarm_topic_arn]
  ok_actions          = [var.alarm_topic_arn]

  metric_query {
    id          = "failed"
    expression  = "errors / invocations"
    label       = "Failed share of the runs"
    return_data = true
  }

  dynamic "metric_query" {
    for_each = { errors = "Errors", invocations = "Invocations" }

    content {
      id = metric_query.key

      metric {
        namespace   = "AWS/Lambda"
        metric_name = metric_query.value
        dimensions  = { FunctionName = aws_lambda_function.this.function_name }
        period      = 300
        stat        = "Sum"
      }
    }
  }

  tags = {
    Severity = "critical"
  }
}

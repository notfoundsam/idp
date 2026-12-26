mock_provider "aws" {
  override_during = plan

  mock_data "aws_iam_policy_document" {
    defaults = {
      json = "{\"Version\":\"2012-10-17\",\"Statement\":[]}"
    }
  }
}

override_data {
  target = data.aws_region.current
  values = {
    region = "eu-central-1"
  }
}

override_data {
  target = data.aws_partition.current
  values = {
    partition = "aws"
  }
}

override_data {
  target = data.aws_caller_identity.current
  values = {
    account_id = "111111111111"
  }
}

override_resource {
  target          = aws_secretsmanager_secret.login
  override_during = plan
  values = {
    arn = "arn:aws:secretsmanager:eu-central-1:111111111111:secret:idp-test/canary/login-AbCdEf"
  }
}

override_resource {
  target          = aws_cloudwatch_log_group.this
  override_during = plan
  values = {
    arn = "arn:aws:logs:eu-central-1:111111111111:log-group:/idp-test/canary"
  }
}

override_resource {
  target          = aws_lambda_function.this
  override_during = plan
  values = {
    arn = "arn:aws:lambda:eu-central-1:111111111111:function:idp-test-canary"
  }
}

override_resource {
  target          = aws_iam_role.function
  override_during = plan
  values = {
    id  = "idp-test-canary"
    arn = "arn:aws:iam::111111111111:role/idp-test-canary"
  }
}

override_resource {
  target          = aws_iam_role.schedule
  override_during = plan
  values = {
    id  = "idp-test-canary-schedule"
    arn = "arn:aws:iam::111111111111:role/idp-test-canary-schedule"
  }
}

variables {
  name                  = "idp-test"
  host                  = "release-smoke.idp.example.com"
  enabled               = true
  alarm_topic_arn       = "arn:aws:sns:eu-central-1:111111111111:idp-test-alarms"
  log_tampering_actions = ["logs:Delete*", "logs:PutRetentionPolicy", "logs:Get*"]
}

run "the_function_signs_in_from_outside_the_vpc" {
  command = plan

  assert {
    condition = (aws_lambda_function.this.function_name == "idp-test-canary" && aws_lambda_function.this.runtime == "nodejs24.x"
    && aws_lambda_function.this.architectures == tolist(["arm64"]) && aws_lambda_function.this.handler == "canary.handler")
    error_message = "The function runs the handler of infra/deploy on Node 24 and ARM64"
  }

  assert {
    condition     = aws_lambda_function.this.timeout == 150 && aws_lambda_function.this.memory_size == 512
    error_message = "A run waits for a TOTP window and ends before the next one"
  }

  assert {
    condition     = length(aws_lambda_function.this.vpc_config) == 0
    error_message = "A run takes the way of a browser, through CloudFront"
  }

  assert {
    condition     = aws_lambda_function.this.reserved_concurrent_executions == null || aws_lambda_function.this.reserved_concurrent_executions == -1
    error_message = "A new account cannot reserve concurrency"
  }

  assert {
    condition     = endswith(aws_lambda_function.this.filename, "/placeholder.zip")
    error_message = "Terraform ships only the code that throws"
  }

  assert {
    condition = aws_lambda_function.this.environment[0].variables == tomap({
      CANARY_HOST         = "release-smoke.idp.example.com"
      CANARY_LOGIN_SECRET = "arn:aws:secretsmanager:eu-central-1:111111111111:secret:idp-test/canary/login-AbCdEf"
    })
    error_message = "The handler reads the host and the secret from its environment, and nothing else"
  }

  assert {
    condition = (aws_lambda_function.this.logging_config[0].log_group == "/idp-test/canary"
      && aws_cloudwatch_log_group.this.name == "/idp-test/canary" && aws_cloudwatch_log_group.this.retention_in_days == 90
    && aws_cloudwatch_log_group.this.deletion_protection_enabled)
    error_message = "The lines stay as long as those of the tasks, in a group under deletion protection"
  }

  assert {
    condition     = aws_secretsmanager_secret.login.name == "idp-test/canary/login" && aws_secretsmanager_secret.login.recovery_window_in_days == 7
    error_message = "The login of the canary has a secret of its own, apart from that of the release smoke test"
  }

  assert {
    condition     = output.function_name == "idp-test-canary" && output.login_secret == "idp-test/canary/login"
    error_message = "A release and the operator learn the function and the secret"
  }
}

run "a_failed_run_is_not_repeated" {
  command = plan

  assert {
    condition = (aws_lambda_function_event_invoke_config.this.function_name == "idp-test-canary"
      && aws_lambda_function_event_invoke_config.this.maximum_retry_attempts == 0
    && aws_lambda_function_event_invoke_config.this.maximum_event_age_in_seconds == 60)
    error_message = "Lambda retries nothing and drops a throttled event before the next run"
  }

  assert {
    condition = (aws_scheduler_schedule.this.target[0].retry_policy[0].maximum_retry_attempts == 0
    && aws_scheduler_schedule.this.target[0].retry_policy[0].maximum_event_age_in_seconds == 60)
    error_message = "The Scheduler retries nothing"
  }
}

run "the_function_reads_its_secret_and_appends_its_lines_alone" {
  command = plan

  assert {
    condition = (length(data.aws_iam_policy_document.lambda.statement) == 1
      && toset(data.aws_iam_policy_document.lambda.statement[0].actions) == toset(["sts:AssumeRole"])
    && one(data.aws_iam_policy_document.lambda.statement[0].principals).identifiers == toset(["lambda.amazonaws.com"]))
    error_message = "Only Lambda assumes the role of the function"
  }

  assert {
    condition     = length(data.aws_iam_policy_document.function.statement) == 3
    error_message = "The function reads its secret, appends its lines and denies the rest, and nothing else"
  }

  assert {
    condition = (data.aws_iam_policy_document.function.statement[0].effect == "Allow"
      && toset(data.aws_iam_policy_document.function.statement[0].actions) == toset(["secretsmanager:GetSecretValue"])
    && toset(data.aws_iam_policy_document.function.statement[0].resources) == toset([aws_secretsmanager_secret.login.arn]))
    error_message = "The function reads the login of the canary alone"
  }

  assert {
    condition = (data.aws_iam_policy_document.function.statement[1].effect == "Allow"
      && toset(data.aws_iam_policy_document.function.statement[1].actions) == toset(["logs:CreateLogStream", "logs:PutLogEvents"])
    && toset(data.aws_iam_policy_document.function.statement[1].resources) == toset(["arn:aws:logs:eu-central-1:111111111111:log-group:/idp-test/canary:*"]))
    error_message = "The function appends to its log group alone"
  }

  assert {
    condition = (data.aws_iam_policy_document.function.statement[2].effect == "Deny"
      && toset(data.aws_iam_policy_document.function.statement[2].actions) == toset(var.log_tampering_actions)
    && toset(data.aws_iam_policy_document.function.statement[2].resources) == toset(["*"]))
    error_message = "The function reads, shortens and deletes no line"
  }
}

run "the_schedule_may_only_invoke_the_function" {
  command = plan

  assert {
    condition = (length(data.aws_iam_policy_document.scheduler.statement) == 1
    && one(data.aws_iam_policy_document.scheduler.statement[0].principals).identifiers == toset(["scheduler.amazonaws.com"]))
    error_message = "Only the Scheduler assumes the role of the schedule"
  }

  assert {
    condition = { for condition in data.aws_iam_policy_document.scheduler.statement[0].condition : condition.variable => one(condition.values) } == {
      "aws:SourceAccount" = "111111111111"
      "aws:SourceArn"     = "arn:aws:scheduler:eu-central-1:111111111111:schedule-group/default"
    }
    error_message = "Only a schedule of this account assumes it"
  }

  assert {
    condition = (length(data.aws_iam_policy_document.schedule.statement) == 1
      && toset(data.aws_iam_policy_document.schedule.statement[0].actions) == toset(["lambda:InvokeFunction"])
    && toset(data.aws_iam_policy_document.schedule.statement[0].resources) == toset([aws_lambda_function.this.arn]))
    error_message = "The schedule invokes the canary and nothing else"
  }

  assert {
    condition = (aws_scheduler_schedule.this.schedule_expression == "rate(5 minutes)"
      && aws_scheduler_schedule.this.flexible_time_window[0].mode == "OFF"
      && aws_scheduler_schedule.this.target[0].arn == aws_lambda_function.this.arn
    && aws_scheduler_schedule.this.target[0].role_arn == "arn:aws:iam::111111111111:role/idp-test-canary-schedule")
    error_message = "The schedule invokes the canary every 5 minutes"
  }
}

run "an_enabled_canary_runs_and_alarms" {
  command = plan

  assert {
    condition     = aws_scheduler_schedule.this.state == "ENABLED" && length(aws_cloudwatch_metric_alarm.this) == 1
    error_message = "An enabled canary runs on its schedule and has an alarm"
  }

  assert {
    condition = (aws_cloudwatch_metric_alarm.this[0].alarm_name == "idp-test-canary" && aws_cloudwatch_metric_alarm.this[0].threshold == 0
      && aws_cloudwatch_metric_alarm.this[0].comparison_operator == "GreaterThanThreshold"
      && aws_cloudwatch_metric_alarm.this[0].evaluation_periods == 3 && aws_cloudwatch_metric_alarm.this[0].datapoints_to_alarm == 2
    && aws_cloudwatch_metric_alarm.this[0].treat_missing_data == "breaching")
    error_message = "A failed or missing run in 2 of 3 periods fires"
  }

  assert {
    condition = (aws_cloudwatch_metric_alarm.this[0].tags.Severity == "critical"
      && aws_cloudwatch_metric_alarm.this[0].alarm_actions == toset([var.alarm_topic_arn])
    && aws_cloudwatch_metric_alarm.this[0].ok_actions == toset([var.alarm_topic_arn]))
    error_message = "The alarm is critical and notifies the alarm topic"
  }

  assert {
    condition     = [for query in aws_cloudwatch_metric_alarm.this[0].metric_query : query.expression if coalesce(query.return_data, false)] == ["errors / invocations"]
    error_message = "The alarm compares the failed share of the runs"
  }

  assert {
    condition = { for query in aws_cloudwatch_metric_alarm.this[0].metric_query : query.id => [
      query.metric[0].namespace, query.metric[0].metric_name, query.metric[0].stat, tostring(query.metric[0].period),
      query.metric[0].dimensions.FunctionName,
      ] if length(query.metric) == 1 } == {
      errors      = ["AWS/Lambda", "Errors", "Sum", "300", "idp-test-canary"]
      invocations = ["AWS/Lambda", "Invocations", "Sum", "300", "idp-test-canary"]
    }
    error_message = "The alarm reads the errors and invocations of the canary over 300 seconds"
  }
}

run "a_disabled_canary_neither_runs_nor_alarms" {
  command = plan

  variables {
    enabled = false
  }

  assert {
    condition     = aws_scheduler_schedule.this.state == "DISABLED" && length(aws_cloudwatch_metric_alarm.this) == 0
    error_message = "Until enabled the schedule is off and no alarm fires on a canary that never ran"
  }

  assert {
    condition     = aws_lambda_function.this.function_name == "idp-test-canary" && aws_secretsmanager_secret.login.name == "idp-test/canary/login"
    error_message = "The function and the secret exist before the canary is enabled, for a release and a person to fill"
  }
}

run "a_host_with_a_scheme_refused" {
  command = plan

  variables {
    host = "https://release-smoke.idp.example.com"
  }

  expect_failures = [var.host]
}

run "a_role_that_reads_logs_refused" {
  command = plan

  variables {
    log_tampering_actions = ["logs:Delete*", "logs:PutRetentionPolicy"]
  }

  expect_failures = [var.log_tampering_actions]
}

run "a_retention_for_ever_refused" {
  command = plan

  variables {
    log_retention_days = 0
  }

  expect_failures = [var.log_retention_days]
}

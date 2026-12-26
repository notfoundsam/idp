# Which policy each role gets. The rendered documents are known only after an apply, which a mock provider allows only without
# override_during, so these runs live apart from canary.tftest.hcl, which reads the statements of the documents.

mock_provider "aws" {
  mock_data "aws_iam_policy_document" {
    defaults = {
      json = "{\"Version\":\"2012-10-17\",\"Statement\":[]}"
    }
  }
}

# A document of its own for each policy, so that a test tells which one a role got.
override_data {
  target = data.aws_iam_policy_document.lambda
  values = {
    json = "{\"Version\":\"2012-10-17\",\"Id\":\"lambda\",\"Statement\":[]}"
  }
}

override_data {
  target = data.aws_iam_policy_document.function
  values = {
    json = "{\"Version\":\"2012-10-17\",\"Id\":\"function\",\"Statement\":[]}"
  }
}

override_data {
  target = data.aws_iam_policy_document.scheduler
  values = {
    json = "{\"Version\":\"2012-10-17\",\"Id\":\"scheduler\",\"Statement\":[]}"
  }
}

override_data {
  target = data.aws_iam_policy_document.schedule
  values = {
    json = "{\"Version\":\"2012-10-17\",\"Id\":\"schedule\",\"Statement\":[]}"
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
  target = aws_secretsmanager_secret.login
  values = {
    arn = "arn:aws:secretsmanager:eu-central-1:111111111111:secret:idp-test/canary/login-AbCdEf"
  }
}

override_resource {
  target = aws_lambda_function.this
  values = {
    arn = "arn:aws:lambda:eu-central-1:111111111111:function:idp-test-canary"
  }
}

override_resource {
  target = aws_iam_role.function
  values = {
    id  = "idp-test-canary"
    arn = "arn:aws:iam::111111111111:role/idp-test-canary"
  }
}

override_resource {
  target = aws_iam_role.schedule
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

run "each_role_gets_its_own_policy" {
  command = apply

  assert {
    condition = (aws_iam_role.function.assume_role_policy == data.aws_iam_policy_document.lambda.json
      && aws_iam_role_policy.function.role == aws_iam_role.function.id
      && aws_iam_role_policy.function.policy == data.aws_iam_policy_document.function.json
    && aws_lambda_function.this.role == aws_iam_role.function.arn)
    error_message = "The function runs as the role that reads its secret and appends its lines"
  }

  assert {
    condition = (aws_iam_role.schedule.assume_role_policy == data.aws_iam_policy_document.scheduler.json
      && aws_iam_role_policy.schedule.role == aws_iam_role.schedule.id
      && aws_iam_role_policy.schedule.policy == data.aws_iam_policy_document.schedule.json
    && aws_scheduler_schedule.this.target[0].role_arn == aws_iam_role.schedule.arn)
    error_message = "The Scheduler runs as the role that may only invoke the function"
  }
}

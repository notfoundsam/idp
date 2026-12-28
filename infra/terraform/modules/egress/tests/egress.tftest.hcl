mock_provider "aws" {
  override_during = plan

  mock_data "aws_iam_policy_document" {
    defaults = {
      json = "{\"Version\":\"2012-10-17\",\"Statement\":[]}"
    }
  }
}

override_data {
  target = data.aws_caller_identity.current
  values = {
    account_id = "111111111111"
  }
}

override_data {
  target = data.aws_partition.current
  values = {
    partition = "aws"
  }
}

override_data {
  target = data.aws_region.current
  values = {
    region = "eu-central-1"
  }
}

variables {
  name              = "idp-test"
  cluster_arn       = "arn:aws:ecs:eu-central-1:111111111111:cluster/idp-test"
  namespace_id      = "ns-0a1b2c3d4e5f6071"
  namespace         = "idp.internal"
  public_subnet_ids = ["subnet-0a1b2c3d4e5f60701", "subnet-0a1b2c3d4e5f60702"]
  security_group_ids = {
    "egress-proxy" = "sg-0000000000000e0e0"
    app            = "sg-0000000000000a1b2"
    worker         = "sg-0000000000000a1b3"
    ops            = "sg-0000000000000a1b4"
    migrator       = "sg-0000000000000a1b5"
  }
  image                 = "111111111111.dkr.ecr.eu-central-1.amazonaws.com/idp-test/egress-proxy:1.0.0"
  log_tampering_actions = ["logs:Delete*", "logs:Get*"]
}

run "worker_alone_reaches_the_proxy" {
  command = plan

  assert {
    condition = (
      aws_vpc_security_group_ingress_rule.worker.security_group_id == var.security_group_ids["egress-proxy"] &&
      aws_vpc_security_group_ingress_rule.worker.referenced_security_group_id == var.security_group_ids["worker"] &&
      aws_vpc_security_group_ingress_rule.worker.cidr_ipv4 == null &&
      aws_vpc_security_group_ingress_rule.worker.from_port == 4750 && aws_vpc_security_group_ingress_rule.worker.to_port == 4750
    )
    error_message = "The proxy takes traffic from others than worker, or on another port."
  }

  assert {
    condition = (
      aws_vpc_security_group_egress_rule.worker.security_group_id == var.security_group_ids["worker"] &&
      aws_vpc_security_group_egress_rule.worker.referenced_security_group_id == var.security_group_ids["egress-proxy"] &&
      aws_vpc_security_group_egress_rule.worker.cidr_ipv4 == null &&
      aws_vpc_security_group_egress_rule.worker.from_port == 4750 && aws_vpc_security_group_egress_rule.worker.to_port == 4750
    )
    error_message = "worker gets another way out than the port of the proxy."
  }
}

run "the_proxy_alone_leaves_the_vpc_and_on_https_alone" {
  command = plan

  assert {
    condition = (
      aws_vpc_security_group_egress_rule.internet.security_group_id == var.security_group_ids["egress-proxy"] &&
      aws_vpc_security_group_egress_rule.internet.cidr_ipv4 == "0.0.0.0/0" &&
      aws_vpc_security_group_egress_rule.internet.ip_protocol == "tcp" &&
      aws_vpc_security_group_egress_rule.internet.from_port == 443 && aws_vpc_security_group_egress_rule.internet.to_port == 443
    )
    error_message = "The rule to the internet belongs to another group, or opens more than port 443."
  }
}

run "the_proxy_holds_no_rights_and_no_shell" {
  command = plan

  assert {
    condition     = aws_ecs_task_definition.this.task_role_arn == null
    error_message = "The proxy has credentials of AWS, which a flaw in it would give away."
  }

  assert {
    condition = (
      jsondecode(aws_ecs_task_definition.this.container_definitions)[0].readonlyRootFilesystem &&
      jsondecode(aws_ecs_task_definition.this.container_definitions)[0].portMappings == [{ containerPort = 4750, protocol = "tcp" }] &&
      jsondecode(aws_ecs_task_definition.this.container_definitions)[0].image == var.image &&
      !contains(keys(jsondecode(aws_ecs_task_definition.this.container_definitions)[0]), "command")
    )
    error_message = "The proxy can write to its image, publishes another port, or runs with other flags than those of infra/egress-proxy, which its test proves."
  }

  assert {
    condition = (
      !aws_ecs_service.this.enable_execute_command && aws_ecs_service.this.desired_count == 2 &&
      one(aws_ecs_service.this.network_configuration).security_groups == toset([var.security_group_ids["egress-proxy"]]) &&
      one(aws_ecs_service.this.network_configuration).subnets == toset(var.public_subnet_ids)
    )
    error_message = "The proxy runs with ECS Exec, alone, or in another group."
  }

  assert {
    condition = (
      aws_cloudwatch_log_group.this.name == "/idp-test/egress-proxy" && aws_cloudwatch_log_group.this.deletion_protection_enabled &&
      one([for statement in data.aws_iam_policy_document.execution.statement : statement.effect]) == "Deny" &&
      one(data.aws_iam_policy_document.execution.statement).actions == toset(var.log_tampering_actions)
    )
    error_message = "What the proxy connected to is not kept, or its role may change it."
  }
}

run "worker_and_the_alarms_get_what_they_need" {
  command = plan

  assert {
    condition     = output.url == "http://egress-proxy.idp.internal:4750" && output.service.name == "egress-proxy" && output.service.desired_count == 2
    error_message = "worker looks for the proxy elsewhere, or the alarms watch another service."
  }
}

run "a_missing_security_group_refused" {
  command = plan

  variables {
    security_group_ids = { worker = "sg-0000000000000a1b3" }
  }

  expect_failures = [var.security_group_ids]
}

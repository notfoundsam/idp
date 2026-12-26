mock_provider "aws" {
  override_during = plan

  mock_data "aws_iam_policy_document" {
    defaults = {
      json = "{\"Version\":\"2012-10-17\",\"Statement\":[]}"
    }
  }
}

mock_provider "http" {
  mock_data "http" {
    defaults = {
      status_code   = 200
      response_body = "bundle of the RDS roots"
    }
  }
}

mock_provider "tls" {
  mock_data "tls_certificate" {
    defaults = {
      certificates = [{
        is_ca    = true
        subject  = "CN=Amazon RDS eu-central-1 Root CA RSA2048 G1,OU=Amazon RDS,O=Amazon Web Services\\, Inc.,ST=WA,L=Seattle,C=US"
        cert_pem = "-----BEGIN CERTIFICATE-----\nrsa2048 root\n-----END CERTIFICATE-----\n"
      }]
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

override_resource {
  target          = aws_rds_cluster.this
  override_during = plan
  values = {
    id                  = "idp-test"
    endpoint            = "idp-test.cluster-abcdefghijkl.eu-central-1.rds.amazonaws.com"
    port                = 5432
    cluster_resource_id = "cluster-ABCDEFGHIJKL01234"
    master_user_secret  = [{ secret_arn = "arn:aws:secretsmanager:eu-central-1:111111111111:secret:rds!cluster-master-AbCdEf", kms_key_id = "", secret_status = "active" }]
  }
}

variables {
  name                = "idp-test"
  engine_version      = "18.1"
  database_subnet_ids = ["subnet-0a1b2c3d4e5f60721", "subnet-0a1b2c3d4e5f60722"]
  availability_zones  = ["eu-central-1a", "eu-central-1b", "eu-central-1c"]
  security_group_ids = {
    for name in ["database", "db-bootstrap", "migrator", "app", "worker", "ops"] : name => "sg-${name}"
  }
  db_bootstrap_image    = "111111111111.dkr.ecr.eu-central-1.amazonaws.com/idp-test/db-bootstrap:0.1.0"
  log_tampering_actions = ["logs:Delete*", "logs:PutRetentionPolicy"]
}

run "postgres_takes_tls_and_scram_alone" {
  command = plan

  assert {
    condition = {
      for parameter in aws_rds_cluster_parameter_group.this.parameter : parameter.name => parameter.value
      } == {
      "rds.force_ssl"            = "1"
      "ssl_min_protocol_version" = "TLSv1.2"
      "password_encryption"      = "scram-sha-256"
    }
    error_message = "RDS takes connections without TLS or below TLS 1.2, or stores passwords as MD5."
  }

  assert {
    condition     = aws_rds_cluster_parameter_group.this.family == "aurora-postgresql18" && alltrue([for instance in aws_rds_cluster_instance.this : instance.ca_cert_identifier == "rds-ca-rsa2048-g1"])
    error_message = "The parameters belong to another major version than the instance runs, or an instance has another CA than direct clients trust."
  }

  assert {
    condition     = output.tls_ca_pem == "-----BEGIN CERTIFICATE-----\nrsa2048 root\n-----END CERTIFICATE-----\n"
    error_message = "Clients trust another certificate than the root of ca_cert_identifier."
  }

  assert {
    condition = alltrue([
      for url in [output.runtime_jdbc_url, output.jdbc_url, output.provisioner_jdbc_url] :
      startswith(url, "jdbc:postgresql://idp-test.cluster-abcdefghijkl.eu-central-1.rds.amazonaws.com:5432/idp?") &&
      strcontains(url, "sslmode=verify-full") && strcontains(url, "sslfactoryarg=env:DB_TLS_CA") && strcontains(url, "targetServerType=primary")
    ])
    error_message = "A client connects without checking the certificate and the name of the server, or keeps a reader for the writer."
  }

  assert {
    condition     = output.master_user_secret_arn == "arn:aws:secretsmanager:eu-central-1:111111111111:secret:rds!cluster-master-AbCdEf"
    error_message = "The owner bootstrap has no master password to read."
  }

  assert {
    condition     = strcontains(output.runtime_jdbc_url, "prepareThreshold=0")
    error_message = "Postgres prepares statements on connections that every tenant shares."
  }

  assert {
    condition     = output.database_cluster_identifier == "idp-test" && output.database_instance_identifiers == ["idp-test-1", "idp-test-2"]
    error_message = "The alarms and events of Aurora would watch another cluster or instance."
  }

  assert {
    condition     = endswith(output.provisioner_jdbc_url, "&connectTimeout=5&socketTimeout=300")
    error_message = "The provisioner, which has no pool, waits for a dead connection until TCP gives up."
  }
}

run "the_database_and_its_backups_stay_encrypted_private_and_protected" {
  command = plan

  assert {
    condition = (
      aws_rds_cluster.this.storage_encrypted &&
      aws_kms_key.database.enable_key_rotation &&
      alltrue([for instance in aws_rds_cluster_instance.this : instance.performance_insights_enabled])
    )
    error_message = "The storage or the snapshots are not encrypted with the rotating key of the database, or nothing names a slow query."
  }

  assert {
    condition = (
      aws_rds_cluster.this.vpc_security_group_ids == toset(["sg-database"]) &&
      alltrue([for instance in aws_rds_cluster_instance.this : !instance.publicly_accessible])
    )
    error_message = "The database is reachable from outside the VPC or by another group."
  }

  assert {
    condition     = aws_rds_cluster.this.iam_database_authentication_enabled && output.database_resource_id == "cluster-ABCDEFGHIJKL01234"
    error_message = "The database takes no tokens of IAM, or the rights to log in name another one."
  }

  assert {
    condition = (
      aws_rds_cluster.this.deletion_protection &&
      !aws_rds_cluster.this.skip_final_snapshot &&
      !aws_rds_cluster.this.delete_automated_backups &&
      aws_rds_cluster.this.backup_retention_period == 30
    )
    error_message = "The database can be deleted without a snapshot, or keeps backups for less than 30 days."
  }

  assert {
    condition     = aws_rds_cluster.this.manage_master_user_password && !aws_rds_cluster.this.allow_major_version_upgrade
    error_message = "The master password lives in the state, or a major version arrives without a migration test."
  }

  assert {
    condition = (
      aws_rds_cluster.this.enabled_cloudwatch_logs_exports == toset(["iam-db-auth-error"]) &&
      aws_cloudwatch_log_group.refused_logins.name == "/aws/rds/cluster/idp-test/iam-db-auth-error" &&
      aws_cloudwatch_log_group.refused_logins.deletion_protection_enabled
    )
    error_message = "Nothing tells why the database refused a login, or the group of its lines is another one or can be deleted."
  }
}

run "a_reader_in_another_zone_takes_over" {
  command = plan

  assert {
    condition     = [for instance in aws_rds_cluster_instance.this : instance.availability_zone] == ["eu-central-1a", "eu-central-1b"]
    error_message = "The loss of one zone takes the writer and the reader."
  }

  assert {
    condition     = length(distinct([for instance in aws_rds_cluster_instance.this : instance.instance_class])) == 1
    error_message = "The reader is smaller than the writer whose load it takes over."
  }
}

run "one_zone_refused" {
  command = plan

  variables {
    availability_zones = ["eu-central-1a", "eu-central-1a"]
  }

  expect_failures = [var.availability_zones]
}

run "postgres_upgrades_only_by_an_apply_and_at_once" {
  command = plan

  assert {
    condition     = aws_rds_cluster.this.engine == "aurora-postgresql" && aws_rds_cluster.this.engine_version == "18.1" && aws_rds_cluster.this.apply_immediately
    error_message = "A new version waits for the maintenance window, where nobody watches it."
  }

  assert {
    condition     = alltrue([for instance in aws_rds_cluster_instance.this : !instance.auto_minor_version_upgrade])
    error_message = "Aurora upgrades a minor version on its own."
  }

  assert {
    condition     = aws_rds_cluster_parameter_group.this.name_prefix == "idp-test-aurora-postgresql18-"
    error_message = "A minor upgrade replaces the parameter group."
  }

  assert {
    condition = (
      aws_rds_cluster.this.preferred_maintenance_window == "sat:18:00-sat:19:00" && aws_rds_cluster.this.preferred_backup_window == "16:30-17:30" &&
      alltrue([for instance in aws_rds_cluster_instance.this : instance.preferred_maintenance_window == "sat:18:00-sat:19:00"])
    )
    error_message = "Maintenance leaves the night of Saturday to Sunday in Japan, or the backup no longer comes before it."
  }
}

run "a_major_version_alone_refused" {
  command = plan

  variables {
    engine_version = "18"
  }

  expect_failures = [var.engine_version]
}

run "another_form_of_a_version_refused" {
  command = plan

  variables {
    engine_version = "18.1.2"
  }

  expect_failures = [var.engine_version]
}

run "only_the_programs_and_the_bootstrap_reach_postgres" {
  command = plan

  assert {
    condition     = toset([for rule in aws_vpc_security_group_ingress_rule.database : rule.referenced_security_group_id]) == toset(["sg-db-bootstrap", "sg-migrator", "sg-app", "sg-worker", "sg-ops"])
    error_message = "Another workload than the programs and the bootstrap reaches Postgres, or one of them cannot."
  }

  assert {
    condition     = toset([for rule in aws_vpc_security_group_egress_rule.database : rule.security_group_id]) == toset(["sg-db-bootstrap", "sg-migrator", "sg-app", "sg-worker", "sg-ops"])
    error_message = "A client of Postgres has no way out to it."
  }
}

run "the_bootstrap_reads_the_master_password_alone" {
  command = plan

  assert {
    condition = one(jsondecode(aws_ecs_task_definition.bootstrap.container_definitions)).secrets == [
      { name = "PGPASSWORD", valueFrom = "arn:aws:secretsmanager:eu-central-1:111111111111:secret:rds!cluster-master-AbCdEf:password::" }
    ]
    error_message = "The bootstrap gets another secret than the master password, or a role gets a password again."
  }

  assert {
    condition = one([
      for statement in data.aws_iam_policy_document.bootstrap_execution.statement : statement.resources if statement.actions == toset(["secretsmanager:GetSecretValue"])
    ]) == toset(["arn:aws:secretsmanager:eu-central-1:111111111111:secret:rds!cluster-master-AbCdEf"])
    error_message = "The execution role of the bootstrap reads another secret."
  }

  assert {
    condition     = one(jsondecode(aws_ecs_task_definition.bootstrap.container_definitions)).readonlyRootFilesystem
    error_message = "The bootstrap can write its root file system."
  }
}

run "another_rds_ca_than_the_known_ones_refused" {
  command = plan

  variables {
    ca_cert_identifier = "rds-ca-2019"
  }

  expect_failures = [var.ca_cert_identifier]
}

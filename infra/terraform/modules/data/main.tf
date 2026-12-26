data "aws_region" "current" {}

data "aws_partition" "current" {}

# The roots of RDS in the region, of which a client trusts only the one of ca_cert_identifier.
data "http" "rds_ca" {
  url = "https://truststore.pki.rds.amazonaws.com/${data.aws_region.current.region}/${data.aws_region.current.region}-bundle.pem"

  lifecycle {
    postcondition {
      condition     = self.status_code == 200
      error_message = "The RDS truststore has no bundle for this region."
    }
  }
}

data "tls_certificate" "rds_ca" {
  content = data.http.rds_ca.response_body
}

locals {
  # rds-ca-rsa2048-g1 is issued by "Amazon RDS <region> Root CA RSA2048 G1".
  rds_root_name = "Root CA ${upper(replace(trimprefix(var.ca_cert_identifier, "rds-ca-"), "-", " "))}"
  rds_root_pem  = one([for certificate in data.tls_certificate.rds_ca.certificates : certificate.cert_pem if strcontains(certificate.subject, local.rds_root_name)])

  tls_factory = "sslmode=verify-full&sslfactory=org.postgresql.ssl.SingleCertValidatingFactory&sslfactoryarg=env:DB_TLS_CA"
}

resource "aws_kms_key" "database" {
  description             = "${var.name} database storage, snapshots and Performance Insights"
  enable_key_rotation     = true
  rotation_period_in_days = 365
  deletion_window_in_days = 30
}

resource "aws_kms_alias" "database" {
  name          = "alias/${var.name}-database"
  target_key_id = aws_kms_key.database.key_id
}

resource "aws_db_subnet_group" "this" {
  name       = var.name
  subnet_ids = var.database_subnet_ids
}

# A family belongs to a major version, and a minor upgrade keeps the group.
locals {
  major_version = split(".", var.engine_version)[0]
}

resource "aws_db_parameter_group" "this" {
  name_prefix = "${var.name}-postgres${local.major_version}-"
  family      = "postgres${local.major_version}"

  parameter {
    name  = "rds.force_ssl"
    value = "1"
  }

  parameter {
    name  = "ssl_min_protocol_version"
    value = "TLSv1.2"
  }

  parameter {
    name  = "password_encryption"
    value = "scram-sha-256"
  }

  # A Blue/Green deployment of a new major version replicates logically. Static, so an instance takes it with a reboot.
  parameter {
    name         = "rds.logical_replication"
    value        = "1"
    apply_method = "pending-reboot"
  }

  lifecycle {
    create_before_destroy = true
  }
}

# Encryption cannot be turned on later, so the instance is encrypted with its own key from the start.
resource "aws_db_instance" "this" {
  identifier                            = var.name
  engine                                = "postgres"
  engine_version                        = var.engine_version
  instance_class                        = var.instance_class
  allocated_storage                     = var.allocated_storage
  max_allocated_storage                 = var.max_allocated_storage
  storage_type                          = "gp3"
  storage_encrypted                     = true
  kms_key_id                            = aws_kms_key.database.arn
  db_name                               = "idp"
  username                              = var.master_username
  manage_master_user_password           = true
  multi_az                              = true
  db_subnet_group_name                  = aws_db_subnet_group.this.name
  vpc_security_group_ids                = [var.security_group_ids["database"]]
  parameter_group_name                  = aws_db_parameter_group.this.name
  ca_cert_identifier                    = var.ca_cert_identifier
  publicly_accessible                   = false
  iam_database_authentication_enabled   = true
  backup_retention_period               = 30
  backup_window                         = "16:30-17:30"
  maintenance_window                    = "sat:18:00-sat:19:00"
  copy_tags_to_snapshot                 = true
  delete_automated_backups              = false
  deletion_protection                   = var.deletion_protection
  skip_final_snapshot                   = false
  final_snapshot_identifier             = "${var.name}-final"
  auto_minor_version_upgrade            = false
  allow_major_version_upgrade           = false
  performance_insights_enabled          = true
  performance_insights_kms_key_id       = aws_kms_key.database.arn
  performance_insights_retention_period = 7

  # RDS refuses a Blue/Green deployment while it manages the master password, so every change of the instance but
  # deletion_protection and tags follows "Upgrading Postgres" in infra/terraform/README.md.
  blue_green_update {
    enabled = true
  }

  lifecycle {
    precondition {
      condition     = local.rds_root_pem != null
      error_message = "The RDS bundle of the region holds no ${local.rds_root_name}."
    }
  }
}

resource "aws_cloudwatch_log_group" "bootstrap" {
  name                        = "/${var.name}/db-bootstrap"
  retention_in_days           = var.log_retention_days
  deletion_protection_enabled = true
}

data "aws_iam_policy_document" "ecs_tasks" {
  statement {
    actions = ["sts:AssumeRole"]

    principals {
      type        = "Service"
      identifiers = ["ecs-tasks.amazonaws.com"]
    }
  }
}

# The bootstrap calls no AWS API itself, so it has an execution role alone, which reads only the master password.
resource "aws_iam_role" "bootstrap_execution" {
  name               = "${var.name}-db-bootstrap-execution"
  assume_role_policy = data.aws_iam_policy_document.ecs_tasks.json
}

resource "aws_iam_role_policy_attachment" "bootstrap_execution" {
  role       = aws_iam_role.bootstrap_execution.name
  policy_arn = "arn:${data.aws_partition.current.partition}:iam::aws:policy/service-role/AmazonECSTaskExecutionRolePolicy"
}

data "aws_iam_policy_document" "bootstrap_execution" {
  statement {
    actions   = ["secretsmanager:GetSecretValue"]
    resources = [aws_db_instance.this.master_user_secret[0].secret_arn]
  }

  # ECS appends the console lines with this role, and whatever is granted later reads, changes or deletes none of them.
  statement {
    sid       = "NoLogReadOrChange"
    effect    = "Deny"
    actions   = var.log_tampering_actions
    resources = ["*"]
  }
}

resource "aws_iam_role_policy" "bootstrap_execution" {
  name   = "secrets"
  role   = aws_iam_role.bootstrap_execution.id
  policy = data.aws_iam_policy_document.bootstrap_execution.json
}

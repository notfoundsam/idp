output "database_address" {
  description = "Host name of RDS, which its certificate names."
  value       = aws_db_instance.this.address
}

output "database_identifier" {
  description = "Identifier of the RDS instance, which its metrics and events name."
  value       = aws_db_instance.this.identifier
}

output "database_kms_key_arn" {
  description = "Key of the database storage and its snapshots."
  value       = aws_kms_key.database.arn
}

output "backup_retention_days" {
  description = "Days RDS keeps automated backups. The erasure journal keeps its entries longer."
  value       = aws_db_instance.this.backup_retention_period
}

output "master_user_secret_arn" {
  description = "Secret that RDS keeps the master password in. Only the owner bootstrap reads it."
  # Null while an upgrade has the management by RDS off, so that its targeted apply still evaluates.
  value = one(aws_db_instance.this.master_user_secret[*].secret_arn)
}

output "pooled_jdbc_url" {
  description = "DB_URL of app, worker and ops: PgBouncer with verify-full against the certificate in DB_TLS_CA."
  value       = "jdbc:postgresql://pgbouncer.${var.namespace}:5432/${aws_db_instance.this.db_name}?prepareThreshold=0&${local.tls_factory}&sslfactoryarg=env:DB_TLS_CA"
}

output "pooled_tls_ca_pem" {
  description = "DB_TLS_CA of app, worker and ops: the internal CA."
  value       = var.internal_ca_pem
}

output "direct_jdbc_url" {
  description = "DB_URL of migrator: RDS with verify-full against the certificate in DB_TLS_CA."
  value       = "jdbc:postgresql://${aws_db_instance.this.endpoint}/${aws_db_instance.this.db_name}?${local.tls_factory}&sslfactoryarg=env:DB_TLS_CA"
}

output "provisioner_jdbc_url" {
  description = "PROVISIONER_DB_URL of worker: RDS as idp_owner with verify-full against the certificate in PROVISIONER_DB_TLS_CA."
  value       = "jdbc:postgresql://${aws_db_instance.this.endpoint}/${aws_db_instance.this.db_name}?options=-c%20role%3Didp_owner&${local.tls_factory}&sslfactoryarg=env:PROVISIONER_DB_TLS_CA&connectTimeout=5&socketTimeout=300"
}

output "direct_tls_ca_pem" {
  description = "DB_TLS_CA of migrator and PROVISIONER_DB_TLS_CA of worker: the one RDS root of ca_cert_identifier."
  value       = local.rds_root_pem
}

output "bootstrap_task_definitions" {
  description = "Task definitions of the owner bootstrap and of the role passwords, see infra/terraform/README.md."
  value       = { for name, definition in aws_ecs_task_definition.bootstrap : name => definition.arn }
}

output "bootstrap_execution_role_arn" {
  description = "Execution role of the bootstrap tasks, which whoever runs one passes to ECS."
  value       = aws_iam_role.execution["db-bootstrap"].arn
}

output "pgbouncer_service" {
  description = "Name and desired count of the ECS service of PgBouncer."
  value       = { name = aws_ecs_service.pgbouncer.name, desired_count = aws_ecs_service.pgbouncer.desired_count }
}

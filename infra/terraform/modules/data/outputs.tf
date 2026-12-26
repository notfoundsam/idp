output "database_address" {
  description = "Host name of RDS, which its certificate names."
  value       = aws_db_instance.this.address
}

output "database_identifier" {
  description = "Identifier of the RDS instance, which its metrics and events name."
  value       = aws_db_instance.this.identifier
}

output "database_resource_id" {
  description = "ID that IAM names the database by in the rights to log in."
  value       = aws_db_instance.this.resource_id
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

output "runtime_jdbc_url" {
  description = "DB_URL of app, worker and ops, with verify-full against the certificate in DB_TLS_CA. A connection serves every tenant, so Postgres prepares no statement for it."
  value       = "jdbc:postgresql://${aws_db_instance.this.endpoint}/${aws_db_instance.this.db_name}?prepareThreshold=0&${local.tls_factory}"
}

output "jdbc_url" {
  description = "DB_URL of migrator, with verify-full against the certificate in DB_TLS_CA."
  value       = "jdbc:postgresql://${aws_db_instance.this.endpoint}/${aws_db_instance.this.db_name}?${local.tls_factory}"
}

output "provisioner_jdbc_url" {
  description = "PROVISIONER_DB_URL of worker, as idp_owner and with verify-full against the certificate in DB_TLS_CA."
  value       = "jdbc:postgresql://${aws_db_instance.this.endpoint}/${aws_db_instance.this.db_name}?options=-c%20role%3Didp_owner&${local.tls_factory}&connectTimeout=5&socketTimeout=300"
}

output "tls_ca_pem" {
  description = "DB_TLS_CA of every client: the one RDS root of ca_cert_identifier."
  value       = local.rds_root_pem
}

output "bootstrap_task_definition" {
  description = "Task definition of the owner bootstrap, see infra/terraform/README.md."
  value       = aws_ecs_task_definition.bootstrap.arn
}

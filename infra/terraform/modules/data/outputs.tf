locals {
  # The endpoint of the cluster, which names the writer. After a failover an address may still lead to the old one, now a reader,
  # which targetServerType refuses instead of failing the first write.
  jdbc_url = "jdbc:postgresql://${aws_rds_cluster.this.endpoint}:${aws_rds_cluster.this.port}/${aws_rds_cluster.this.database_name}"
  settings = "${local.tls_factory}&targetServerType=primary"
}

output "database_instance_identifiers" {
  description = "Identifiers of the instances of Aurora, which its metrics and events name."
  value       = [for instance in aws_rds_cluster_instance.this : instance.identifier]
}

output "database_cluster_identifier" {
  description = "Identifier of the cluster, which its events name."
  value       = aws_rds_cluster.this.cluster_identifier
}

output "database_resource_id" {
  description = "ID that IAM names the database by in the rights to log in."
  value       = aws_rds_cluster.this.cluster_resource_id
}

output "database_kms_key_arn" {
  description = "Key of the database storage and its snapshots."
  value       = aws_kms_key.database.arn
}

output "backup_retention_days" {
  description = "Days RDS keeps automated backups. The erasure journal keeps its entries longer."
  value       = aws_rds_cluster.this.backup_retention_period
}

output "master_user_secret_arn" {
  description = "Secret that RDS keeps the master password in. Only the owner bootstrap reads it."
  value       = aws_rds_cluster.this.master_user_secret[0].secret_arn
}

output "runtime_jdbc_url" {
  description = "DB_URL of app, worker and ops, with verify-full against the certificate in DB_TLS_CA. A connection serves every tenant, so Postgres prepares no statement for it."
  value       = "${local.jdbc_url}?prepareThreshold=0&${local.settings}"
}

output "jdbc_url" {
  description = "DB_URL of migrator, with verify-full against the certificate in DB_TLS_CA."
  value       = "${local.jdbc_url}?${local.settings}"
}

output "provisioner_jdbc_url" {
  description = "PROVISIONER_DB_URL of worker, as idp_owner and with verify-full against the certificate in DB_TLS_CA."
  value       = "${local.jdbc_url}?options=-c%20role%3Didp_owner&${local.settings}&connectTimeout=5&socketTimeout=300"
}

output "tls_ca_pem" {
  description = "DB_TLS_CA of every client: the one RDS root of ca_cert_identifier."
  value       = local.rds_root_pem
}

output "bootstrap_task_definition" {
  description = "Task definition of the owner bootstrap, see infra/terraform/README.md."
  value       = aws_ecs_task_definition.bootstrap.arn
}

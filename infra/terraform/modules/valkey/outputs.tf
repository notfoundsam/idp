output "url" {
  description = "VALKEY_URL of app: the primary endpoint over TLS."
  value       = "rediss://${aws_elasticache_replication_group.this.primary_endpoint_address}:${aws_elasticache_replication_group.this.port}"
}

output "tls_ca_pem" {
  description = "VALKEY_TLS_CA of app: the roots of Amazon Trust Services, the only CAs app trusts for Valkey."
  value       = local.tls_ca_pem
}

output "node_ids" {
  description = "Cache cluster of each node, the dimension CacheClusterId of its metrics."
  value       = [for index in range(var.nodes) : format("%s-%03d", aws_elasticache_replication_group.this.replication_group_id, index + 1)]
}

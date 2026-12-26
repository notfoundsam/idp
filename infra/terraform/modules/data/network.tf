locals {
  database_clients = ["db-bootstrap", "migrator", "app", "worker", "ops"]
}

resource "aws_vpc_security_group_ingress_rule" "database" {
  for_each = toset(local.database_clients)

  security_group_id            = var.security_group_ids["database"]
  description                  = "Postgres from ${each.key}"
  referenced_security_group_id = var.security_group_ids[each.key]
  ip_protocol                  = "tcp"
  from_port                    = aws_rds_cluster.this.port
  to_port                      = aws_rds_cluster.this.port
}

resource "aws_vpc_security_group_egress_rule" "database" {
  for_each = toset(local.database_clients)

  security_group_id            = var.security_group_ids[each.key]
  description                  = "Postgres on Aurora"
  referenced_security_group_id = var.security_group_ids["database"]
  ip_protocol                  = "tcp"
  from_port                    = aws_rds_cluster.this.port
  to_port                      = aws_rds_cluster.this.port
}

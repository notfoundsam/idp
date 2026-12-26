# Runs once as the master user, before the first migration. From then on every role logs in with a token of IAM.
resource "aws_ecs_task_definition" "bootstrap" {
  family                   = "${var.name}-db-owner"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = 256
  memory                   = 512
  execution_role_arn       = aws_iam_role.bootstrap_execution.arn

  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "ARM64"
  }

  volume {
    name = "run"
  }

  container_definitions = jsonencode([
    {
      name                   = "db-bootstrap"
      image                  = var.db_bootstrap_image
      essential              = true
      command                = ["/usr/local/lib/idp/bootstrap-owner.sh"]
      readonlyRootFilesystem = true
      mountPoints            = [{ sourceVolume = "run", containerPath = "/run/idp" }]
      environment = [
        { name = "PGHOST", value = aws_rds_cluster.this.endpoint },
        { name = "PGPORT", value = tostring(aws_rds_cluster.this.port) },
        { name = "PGDATABASE", value = aws_rds_cluster.this.database_name },
        { name = "PGUSER", value = var.master_username },
        { name = "DB_TLS_CA", value = local.rds_root_pem },
      ]
      secrets = [{ name = "PGPASSWORD", valueFrom = "${aws_rds_cluster.this.master_user_secret[0].secret_arn}:password::" }]
      logConfiguration = {
        logDriver = "awslogs"
        options = {
          awslogs-group         = aws_cloudwatch_log_group.bootstrap.name
          awslogs-region        = data.aws_region.current.region
          awslogs-stream-prefix = "owner"
        }
      }
    },
  ])
}

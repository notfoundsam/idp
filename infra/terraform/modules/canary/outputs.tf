output "function_name" {
  description = "Name of the function, whose code a release ships."
  value       = aws_lambda_function.this.function_name
}

output "function_arn" {
  description = "ARN of the function, the one a release may update."
  value       = aws_lambda_function.this.arn
}

output "login_secret" {
  description = "Secret that holds the login of the synthetic user of the canary, written by a person, see docs/release.md."
  value       = aws_secretsmanager_secret.login.name
}

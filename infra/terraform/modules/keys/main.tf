# Rotated as AwsKeyManagementService rotates the KEKs of tenants: KMS keeps every backing key, so nothing is wrapped again.
# Multi-Region like the KEKs of tenants, which a key becomes only at its creation, see ADR-009.
resource "aws_kms_key" "platform" {
  description             = "${var.name} platform KEK: contacts of tenant requests"
  multi_region            = true
  enable_key_rotation     = true
  rotation_period_in_days = 365
  deletion_window_in_days = 30
  policy                  = var.platform_kek_policy
}

resource "aws_kms_alias" "platform" {
  name          = "alias/${var.name}-platform"
  target_key_id = aws_kms_key.platform.key_id
}

# What the IdP signs its calls to our products with. KMS rotates no asymmetric key, so a rotation adds one to var.signing_keys.
resource "aws_kms_key" "signing" {
  for_each = toset(var.signing_keys)

  description              = "${var.name} signing key ${each.key}: tokens for the calls to our products"
  customer_master_key_spec = "ECC_NIST_P256"
  key_usage                = "SIGN_VERIFY"
  multi_region             = true
  deletion_window_in_days  = 30
  policy                   = var.signing_key_policy
}

resource "aws_kms_alias" "signing" {
  for_each = aws_kms_key.signing

  name          = "alias/${var.name}-signing-${each.key}"
  target_key_id = each.value.key_id
}

resource "aws_secretsmanager_secret" "throttle_ip_hmac_key" {
  name                    = "${var.name}/app/throttle-ip-hmac-key"
  description             = "HMAC key of client IPs in Valkey counter names, THROTTLE_IP_HMAC_KEY of app"
  recovery_window_in_days = 7
}

ephemeral "aws_secretsmanager_random_password" "throttle_ip_hmac_key" {
  password_length     = 64
  exclude_punctuation = true
}

resource "aws_secretsmanager_secret_version" "throttle_ip_hmac_key" {
  secret_id                = aws_secretsmanager_secret.throttle_ip_hmac_key.id
  secret_string_wo         = ephemeral.aws_secretsmanager_random_password.throttle_ip_hmac_key.random_password
  secret_string_wo_version = var.throttle_ip_hmac_key_version
}

resource "aws_secretsmanager_secret" "origin_header" {
  name                    = "${var.name}/edge/origin-header"
  description             = "Value of the header that CloudFront sends the public ALB, which refuses a request without it"
  recovery_window_in_days = 7
}

# Letters and digits alone, as a rule of the ALB reads * and ? as wildcards.
ephemeral "aws_secretsmanager_random_password" "origin_header" {
  password_length     = 64
  exclude_punctuation = true
}

resource "aws_secretsmanager_secret_version" "origin_header" {
  secret_id                = aws_secretsmanager_secret.origin_header.id
  secret_string_wo         = ephemeral.aws_secretsmanager_random_password.origin_header.random_password
  secret_string_wo_version = var.origin_header_version
}

resource "aws_secretsmanager_secret" "valkey_auth_token" {
  name                    = "${var.name}/valkey/auth-token"
  description             = "AUTH token of Valkey, VALKEY_PASSWORD of app"
  recovery_window_in_days = 7
}

ephemeral "aws_secretsmanager_random_password" "valkey_auth_token" {
  password_length     = 64
  exclude_punctuation = true
}

resource "aws_secretsmanager_secret_version" "valkey_auth_token" {
  secret_id                = aws_secretsmanager_secret.valkey_auth_token.id
  secret_string_wo         = ephemeral.aws_secretsmanager_random_password.valkey_auth_token.random_password
  secret_string_wo_version = var.valkey_auth_token_version
}

# ElastiCache takes the token from the secret, so a replaced group and the secret never disagree.
ephemeral "aws_secretsmanager_secret_version" "valkey_auth_token" {
  secret_id  = aws_secretsmanager_secret_version.valkey_auth_token.secret_id
  version_id = aws_secretsmanager_secret_version.valkey_auth_token.version_id
}

# CloudFront and the ALB keep the value in their configuration, so it reaches the state through them in any case.
data "aws_secretsmanager_secret_version" "origin_header" {
  secret_id  = aws_secretsmanager_secret.origin_header.id
  version_id = aws_secretsmanager_secret_version.origin_header.version_id
}
